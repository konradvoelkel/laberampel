"""Builds the 5-6 speaker evaluation set (DEVELOPMENT_PLAN.md §29.4 W0.2) and writes it to
research/data/composed/ (gitignored -- regenerable from the AMI headset channels, same policy as
every other derived artifact here).

Four sessions, ~10 minutes each, chosen to cover the cases the existing AMI-only evaluation
cannot:

| session      | speakers | why |
|---|---|---|
| `mixed5`     | 5, mixed gender, 2 meetings | the headline target case: "a group of ~5" |
| `mixed6`     | 6, mixed gender, 3 meetings | one past the target, and past the app's default |
| `male5`      | 5, all male, 3 meetings     | similar-sounding voices, the §17 conflation case |
| `dominant5`  | 5, mixed, very unequal talk | one person takes ~55%: the "who's dominating?" use case |

Only 3 of the 12 available AMI participants across these meetings are female (FEE005, FIE081),
so "mixed" here means "not deliberately single-gender" rather than balanced -- worth knowing
before reading `male5` vs the others as a clean gender comparison.

Talk-share targets are deliberately unequal in every session -- a set where everyone speaks
equally cannot tell a good share estimate apart from a lazy one that always answers "about the
same for everyone".

Run: PYTHONPATH=src .venv/bin/python scripts/build_multispeaker_set.py
"""

from __future__ import annotations

import json
from pathlib import Path

import soundfile as sf

from laberampel_research.compose_sessions import SAMPLE_RATE, compose, load_participants

RESEARCH_DIR = Path(__file__).resolve().parents[1]
AUDIO_DIR = RESEARCH_DIR / "data" / "ami" / "audio"
ANNOTATIONS_DIR = RESEARCH_DIR / "data" / "ami" / "annotations" / "extracted"
OUT_DIR = RESEARCH_DIR / "data" / "composed"
SOURCE_MEETINGS = ["ES2002a", "IS1000a", "TS3003a"]
TARGET_DURATION_S = 600.0


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    everyone = []
    for meeting in SOURCE_MEETINGS:
        everyone.extend(load_participants(ANNOTATIONS_DIR, meeting))
    missing = [s.wav_name for s in everyone if not (AUDIO_DIR / s.wav_name).exists()]
    if missing:
        raise SystemExit(f"missing headset channels: {missing[:3]}... -- run scripts/fetch_ami_headsets.sh")

    by_label = {s.label: s for s in everyone}
    males = [s for s in everyone if s.gender == "M"]

    sessions = {
        "mixed5": (
            [by_label[l] for l in ["ES2002a_A", "ES2002a_B", "ES2002a_C", "IS1000a_A", "IS1000a_B"]],
            [0.30, 0.25, 0.20, 0.15, 0.10],
        ),
        "mixed6": (
            [by_label[l] for l in ["ES2002a_A", "ES2002a_B", "IS1000a_A", "IS1000a_C", "TS3003a_A", "TS3003a_B"]],
            [0.28, 0.22, 0.18, 0.14, 0.10, 0.08],
        ),
        "male5": (males[:5], [0.28, 0.24, 0.20, 0.16, 0.12]),
        "dominant5": (
            [by_label[l] for l in ["ES2002a_A", "ES2002a_B", "IS1000a_A", "TS3003a_A", "TS3003a_C"]],
            [0.55, 0.18, 0.12, 0.09, 0.06],
        ),
    }

    index = {}
    for name, (speakers, shares) in sessions.items():
        if len(speakers) < len(shares):
            raise SystemExit(f"{name}: only {len(speakers)} source speakers available")
        audio, reference, stats = compose(
            speakers=speakers,
            shares=shares,
            audio_dir=AUDIO_DIR,
            annotations_dir=ANNOTATIONS_DIR,
            target_duration_s=TARGET_DURATION_S,
            seed=abs(hash(name)) % 10_000,
        )
        sf.write(OUT_DIR / f"{name}.wav", audio, SAMPLE_RATE, subtype="PCM_16")
        (OUT_DIR / f"{name}.reference.json").write_text(
            json.dumps({"session": name, "stats": stats, "reference": reference}, indent=1)
        )
        index[name] = stats
        genders = "".join(sorted(s["gender"] for s in stats["speakers"]))
        print(
            f"{name:10s} {stats['num_speakers']}spk {stats['duration_s']:6.1f}s "
            f"{stats['num_turns']:4d} turns genders={genders} "
            f"shares={[s['actual_share'] for s in stats['speakers']]}"
        )

    (OUT_DIR / "index.json").write_text(json.dumps(index, indent=1))
    print(f"\nwrote {len(index)} sessions to {OUT_DIR}")


if __name__ == "__main__":
    main()
