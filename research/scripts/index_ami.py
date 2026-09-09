"""Describe the already-fetched AMI corpus in the shared `index.json` format (DEVELOPMENT_PLAN.md §30).

AMI predates `corpus_index.py` by six days, so it has audio and annotations on disk but none of
the uniform metadata the new corpora carry. Without this, `evaluate_external_corpora.py` could
score ICSI, AISHELL-4 and LibriCSS but not the corpus every earlier number came from -- and a new
result is only interesting next to the old baseline *measured the same way*. The existing AMI
tables in `results/` were produced by scripts that do not all apply the app's 2 s display filter
(§29.7 says so explicitly), so they are not directly comparable to the new ones.

Downloads nothing: it reads what `scripts/fetch_ami_pilot.sh` / `fetch_ami_extended.sh` already
placed under `data/ami/`, and writes `data/ami/index.json` plus RTTM conversions of the NXT
annotations.

Both microphone conditions are indexed as separate sessions, because they are separate problems:
`Mix-Headset` is the close-talk mixdown and `Array1-01` one channel of the room's ceiling array.

Run:  PYTHONPATH=src .venv/bin/python scripts/index_ami.py
"""

from __future__ import annotations

import soundfile as sf

from laberampel_research.corpus_index import DATA_DIR, write_index, write_rttm
from laberampel_research.evaluate_diarization import reference_tuples

MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]
CONDITIONS = {
    "Mix-Headset": "close-talk headset mixdown",
    "Array1-01": "far-field ceiling-mounted array, one channel",
}


def main() -> None:
    root = DATA_DIR / "ami"
    entries = []
    for meeting in MEETINGS:
        reference = reference_tuples(meeting)
        speakers = {label for label, _, _ in reference}
        rttm_path = root / "rttm" / f"{meeting}.rttm"
        write_rttm(reference, meeting, rttm_path)
        for stream, condition in CONDITIONS.items():
            wav = root / "audio" / f"{meeting}.{stream}.wav"
            if not wav.exists():
                print(f"skip {wav.name}: not fetched")
                continue
            info = sf.info(wav)
            entries.append(
                {
                    "session": f"{meeting}.{stream}",
                    "wav": f"audio/{wav.name}",
                    "rttm": f"rttm/{rttm_path.name}",
                    "num_speakers": len(speakers),
                    "duration_s": round(info.duration, 3),
                    "condition": condition,
                    "notes": stream,
                }
            )
            print(f"{wav.name}: {len(speakers)} speakers, {info.duration/60:.1f} min")

    index = write_index(
        "ami",
        condition="mixed: close-talk mixdown and ceiling-array channel, indexed separately",
        language="eng",
        sessions=entries,
        source="https://groups.inf.ed.ac.uk/ami/corpus/ , CC BY 4.0 (see data/ami/PROVENANCE.md)",
    )
    print(f"\nwrote {index}: {len(entries)} sessions")


if __name__ == "__main__":
    main()
