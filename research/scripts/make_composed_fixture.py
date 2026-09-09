"""Cut an on-device test fixture out of a composed 5-speaker session (§29.4 W0.5's last piece).

`DiarizationAccuracyTest` has scored the same 75 s four-speaker AMI clip since 2026-09-04, with a
purity-style proportion-overlap metric. §29.4 W0.5 asked for two things it never got: a fixture at
the group size the product targets, and an assertion on **per-speaker share error** -- the number
the app displays -- rather than the proxy.

This writes both, from `data/composed/mixed5.wav` (§29.4 W0.2's composed set: real AMI close-talk
utterances from five real people on one timeline, ground truth exact by construction). The window
is chosen the same way the AMI fixture's was: search every candidate start for the one where all
five speakers are present and the talk shares are most balanced, so the fixture exercises matching
rather than "one person talks, four are rounding errors".

Emits, next to the existing fixture in the instrumented-test assets:
  composed5_fixture.wav                -- mono 16 kHz PCM16, the app's own capture format
  composed5_fixture_reference.json     -- per-speaker segments relative to the window, shares, count
  composed5_fixture_ATTRIBUTION.md     -- CC BY 4.0 notice, kept beside the binary

Run:  PYTHONPATH=src .venv/bin/python scripts/make_composed_fixture.py
"""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np
import soundfile as sf

RESEARCH_DIR = Path(__file__).resolve().parents[1]
COMPOSED_DIR = RESEARCH_DIR / "data" / "composed"
ASSETS_DIR = RESEARCH_DIR.parent / "app" / "src" / "androidTest" / "assets"
SESSION = "mixed5"
WINDOW_S = 120.0
STEP_S = 5.0
SAMPLE_RATE = 16000


def load_reference() -> tuple[list[tuple[str, float, float]], dict]:
    data = json.loads((COMPOSED_DIR / f"{SESSION}.reference.json").read_text())
    reference = [(label, float(start), float(end)) for label, start, end in data["reference"]]
    return sorted(reference, key=lambda s: s[1]), data["stats"]


def window_score(reference: list[tuple[str, float, float]], start: float, speakers: list[str]) -> tuple[float, dict]:
    """Balance of the window's talk shares: 1.0 when every speaker holds an equal share, 0 when
    anyone is missing. Same idea as the AMI fixture's window search."""
    end = start + WINDOW_S
    totals = {speaker: 0.0 for speaker in speakers}
    for label, seg_start, seg_end in reference:
        overlap = min(seg_end, end) - max(seg_start, start)
        if overlap > 0:
            totals[label] += overlap
    total = sum(totals.values())
    if total <= 0 or min(totals.values()) <= 0:
        return 0.0, totals
    shares = np.array([totals[s] / total for s in speakers])
    # Normalised entropy: 1.0 for a perfectly even split, lower as one speaker dominates.
    balance = float(-(shares * np.log(shares)).sum() / np.log(len(speakers)))
    return balance, totals


def main() -> None:
    reference, stats = load_reference()
    speakers = sorted({label for label, _, _ in reference})
    audio, rate = sf.read(COMPOSED_DIR / f"{SESSION}.wav", dtype="int16")
    assert rate == SAMPLE_RATE, f"expected 16 kHz, got {rate}"
    duration = len(audio) / rate

    best_start, best_balance, best_totals = 0.0, -1.0, {}
    start = 0.0
    while start + WINDOW_S <= duration:
        balance, totals = window_score(reference, start, speakers)
        if balance > best_balance:
            best_start, best_balance, best_totals = start, balance, totals
        start += STEP_S
    if best_balance <= 0:
        raise RuntimeError("no window contains all five speakers")

    end = best_start + WINDOW_S
    clip = audio[int(best_start * rate) : int(end * rate)]
    segments = [
        (label, round(max(seg_start, best_start) - best_start, 3), round(min(seg_end, end) - best_start, 3))
        for label, seg_start, seg_end in reference
        if min(seg_end, end) - max(seg_start, best_start) > 0
    ]
    total = sum(best_totals.values())
    proportions = {speaker: round(best_totals[speaker] / total, 6) for speaker in speakers}

    ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    sf.write(ASSETS_DIR / "composed5_fixture.wav", clip, rate, subtype="PCM_16")
    (ASSETS_DIR / "composed5_fixture_reference.json").write_text(
        json.dumps(
            {
                "source_session": SESSION,
                "window_start_s": round(best_start, 3),
                "window_length_s": WINDOW_S,
                "balance": round(best_balance, 4),
                "num_true_speakers": len(speakers),
                "speaker_proportion": proportions,
                "segments": [{"speaker": s, "start_s": a, "end_s": b} for s, a, b in segments],
            },
            indent=1,
        )
        + "\n"
    )
    (ASSETS_DIR / "composed5_fixture_ATTRIBUTION.md").write_text(
        "# composed5_fixture.wav -- attribution and provenance\n\n"
        "Derived from **The AMI Meeting Corpus** (https://groups.inf.ed.ac.uk/ami/corpus/),\n"
        "University of Edinburgh, licensed **CC BY 4.0**. Citation: J. Carletta et al., \"The AMI\n"
        "Meeting Corpus: A Pre-announcement,\" *Machine Learning for Multimodal Interaction*, 2005.\n\n"
        f"Specifically: a {WINDOW_S:.0f} s window (starting {best_start:.1f} s) of the composed session\n"
        f"`{SESSION}`, which `research/src/laberampel_research/compose_sessions.py` builds by scheduling\n"
        "real utterances from five different real AMI participants -- taken from their individual\n"
        "close-talk headset channels across two meetings -- onto a single timeline\n"
        "(DEVELOPMENT_PLAN.md §29.4 W0.2). The ground truth is therefore exact by construction, not\n"
        "annotated.\n\n"
        "Speakers and their share of this window's speech:\n\n"
        + "".join(f"- `{s}` -- {100 * proportions[s]:.1f}%\n" for s in speakers)
        + "\nRegenerate with `research/scripts/make_composed_fixture.py`. This notice lives beside the\n"
        "binary so it travels with the file if it is ever extracted on its own.\n"
    )

    print(f"window {best_start:.1f}-{end:.1f}s, balance {best_balance:.4f}")
    for speaker in speakers:
        print(f"  {speaker}: {100 * proportions[speaker]:5.1f}%  ({best_totals[speaker]:.1f}s)")
    print(f"wrote {len(segments)} segments and {len(clip)/rate:.1f}s of audio to {ASSETS_DIR}")


if __name__ == "__main__":
    main()
