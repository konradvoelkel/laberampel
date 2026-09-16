"""Diffs the on-device VadSilero output (pulled from an Android device/emulator after running
VadSileroParityTest) against the Python port's reference sequence for the same fixture.

Usage:
  adb pull /sdcard/Android/data/de.konradvoelkel.laberampel/files/vad_parity_android_result.json \
      research/results/vad_parity_android_result.json
  PYTHONPATH=src .venv/bin/python research/scripts/check_parity_result.py
"""

from __future__ import annotations

import json
from pathlib import Path

RESULTS_DIR = Path(__file__).resolve().parents[1] / "results"


def main() -> None:
    reference = json.loads((RESULTS_DIR / "vad_parity_reference.json").read_text())
    android = json.loads((RESULTS_DIR / "vad_parity_android_result.json").read_text())

    for key in ("sample_rate", "frame_size", "mode", "speech_duration_ms", "silence_duration_ms"):
        if reference[key] != android[key]:
            raise SystemExit(f"config mismatch on {key}: python={reference[key]} android={android[key]}")

    ref_results = reference["results"]
    and_results = android["results"]
    if len(ref_results) != len(and_results):
        raise SystemExit(
            f"frame count mismatch: python={len(ref_results)} android={len(and_results)}"
        )

    mismatches = [i for i, (r, a) in enumerate(zip(ref_results, and_results)) if r != a]

    print(f"frames compared: {len(ref_results)}")
    print(f"mismatches: {len(mismatches)}")
    if mismatches:
        print(f"first mismatch at frame {mismatches[0]}: python={ref_results[mismatches[0]]} "
              f"android={and_results[mismatches[0]]}")
        print(f"all mismatch frame indices: {mismatches}")
        raise SystemExit(1)
    print("PARITY CONFIRMED: Python port matches on-device Kotlin output exactly, "
          f"frame-for-frame, across all {len(ref_results)} frames.")


if __name__ == "__main__":
    main()
