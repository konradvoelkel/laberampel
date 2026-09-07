"""DEVELOPMENT_PLAN.md §29.4 W0.3, second half: align a phone recording of a replayed session back
onto the original timeline, so the exact ground truth survives the acoustic round trip.

Input:  data/replay/<session>.<condition>.wav  -- whatever the phone's recorder produced
Output: data/replay/<session>.<condition>.aligned.wav -- 16 kHz mono, trimmed so t=0 matches the
        composed session's own t=0, i.e. scorable directly against
        data/composed/<session>.reference.json

Alignment is by cross-correlation against the 1 kHz burst `prepare_replay_set.py` puts in front of
every replay file. That is deliberately not "trust the person to start the recorder at the right
moment": a few hundred milliseconds of drift would quietly corrupt every share number downstream,
and this is exactly the sort of silent-wrongness this project keeps choosing to design out rather
than warn about.

Usage:
    PYTHONPATH=src .venv/bin/python scripts/align_replay_recording.py           # all recordings
    PYTHONPATH=src .venv/bin/python scripts/align_replay_recording.py mixed5.table1m.wav
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import soundfile as sf
from scipy.signal import correlate, resample_poly

RESEARCH_DIR = Path(__file__).resolve().parents[1]
COMPOSED_DIR = RESEARCH_DIR / "data" / "composed"
REPLAY_DIR = RESEARCH_DIR / "data" / "replay"
SAMPLE_RATE = 16000
# Normalised cross-correlation (a cosine similarity in [0, 1] between the reference tone and the
# window it sits in), NOT a peak-over-median ratio. The ratio version was tried first and rejected
# because tests/test_replay_alignment.py showed pure noise clearing it comfortably -- random noise
# correlated against a 250 ms sine produces a peak well above its own median, so that statistic
# could not tell "found the tone" from "found nothing". A real tone scores ~0.5-0.9 here even at
# low level with noise on top; noise alone scores ~0.05.
MIN_CORRELATION = 0.30


def to_mono_16k(audio: np.ndarray, sample_rate: int) -> np.ndarray:
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sample_rate != SAMPLE_RATE:
        from math import gcd

        divisor = gcd(int(sample_rate), SAMPLE_RATE)
        audio = resample_poly(audio, SAMPLE_RATE // divisor, int(sample_rate) // divisor)
    return audio.astype(np.float32)


def find_tone_onset(audio: np.ndarray, manifest: dict) -> tuple[int, float]:
    """Returns (sample index of the tone's onset, normalised correlation in [0, 1] at that point)."""
    duration = manifest["tone_s"]
    t = np.arange(int(duration * SAMPLE_RATE), dtype=np.float32) / SAMPLE_RATE
    reference = np.sin(2 * np.pi * manifest["tone_hz"] * t).astype(np.float32)
    reference = reference - reference.mean()
    window = reference.size

    # Only the first 60 s can plausibly contain the burst; correlating the whole recording would
    # be slower for no benefit.
    search = audio[: SAMPLE_RATE * 60].astype(np.float64)
    if search.size < window:
        return 0, 0.0

    correlation = correlate(search, reference.astype(np.float64), mode="valid")
    # Sliding-window energy via cumulative sums, so the score is a true normalised correlation
    # rather than something that just grows with how loud that part of the recording happens to be.
    squared = np.concatenate([[0.0], np.cumsum(search**2)])
    windowed = np.concatenate([[0.0], np.cumsum(search)])
    sums = windowed[window:] - windowed[:-window]
    energies = (squared[window:] - squared[:-window]) - (sums**2) / window  # mean-removed energy
    norms = np.sqrt(np.maximum(energies, 1e-12)) * np.linalg.norm(reference)
    normalised = np.abs(correlation) / norms

    peak = int(np.argmax(normalised))
    return peak, float(normalised[peak])


def align_one(path: Path, manifest: dict) -> None:
    session = path.name.split(".")[0]
    reference_path = COMPOSED_DIR / f"{session}.reference.json"
    if not reference_path.exists():
        print(f"skip {path.name}: no reference for session '{session}'")
        return

    raw, sample_rate = sf.read(path, dtype="float32")
    audio = to_mono_16k(raw, sample_rate)
    onset, confidence = find_tone_onset(audio, manifest)
    if confidence < MIN_CORRELATION:
        print(
            f"FAILED {path.name}: alignment tone not found (correlation {confidence:.2f} < "
            f"{MIN_CORRELATION}). Was the replay file played from the start, loud enough?"
        )
        return

    session_start = onset + int(manifest["session_offset_after_tone_onset_s"] * SAMPLE_RATE)
    if session_start >= len(audio):
        print(f"FAILED {path.name}: recording ends before the session would start")
        return

    aligned = audio[session_start:]
    out = path.parent / f"{path.stem}.aligned.wav"
    sf.write(out, aligned, SAMPLE_RATE, subtype="PCM_16")

    expected_s = json.loads(reference_path.read_text())["stats"]["duration_s"]
    actual_s = len(aligned) / SAMPLE_RATE
    note = "" if abs(actual_s - expected_s) < 5.0 else "  <-- length differs from the reference, check the recording"
    print(
        f"{path.name}: tone at {onset / SAMPLE_RATE:.2f}s (correlation {confidence:.2f}), "
        f"aligned {actual_s:.1f}s vs reference {expected_s:.1f}s -> {out.name}{note}"
    )


def main() -> None:
    manifest_path = COMPOSED_DIR / "replay_manifest.json"
    if not manifest_path.exists():
        raise SystemExit("no replay manifest -- run scripts/prepare_replay_set.py first")
    manifest = json.loads(manifest_path.read_text())

    REPLAY_DIR.mkdir(parents=True, exist_ok=True)
    if len(sys.argv) > 1:
        targets = [REPLAY_DIR / name for name in sys.argv[1:]]
    else:
        targets = sorted(p for p in REPLAY_DIR.glob("*.wav") if not p.name.endswith(".aligned.wav"))
    if not targets:
        raise SystemExit(
            f"no recordings in {REPLAY_DIR} -- see scripts/prepare_replay_set.py's docstring for "
            "the recording procedure"
        )
    for path in targets:
        align_one(path, manifest)


if __name__ == "__main__":
    main()
