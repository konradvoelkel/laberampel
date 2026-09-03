"""Generates the cross-platform parity oracle: runs the Python VadSilero port (production
config, matching AudioCaptureService exactly) over app/src/androidTest/assets/vad_parity_fixture.wav
and writes the resulting per-frame boolean sequence to research/results/vad_parity_reference.json.

The Android instrumented test (app/src/androidTest/.../VadSileroParityTest.kt) runs the SAME
fixture through the real on-device Kotlin VadSilero and its output is diffed against this file
by research/scripts/check_parity_result.py. See research/README.md "Cross-platform parity" for
the full procedure and how to interpret a mismatch.
"""

from __future__ import annotations

import json
from pathlib import Path

import soundfile as sf

from laberampel_research.vad_silero import FrameSize, Mode, SampleRate, VadSilero

REPO_ROOT = Path(__file__).resolve().parents[2]
FIXTURE = REPO_ROOT / "app" / "src" / "androidTest" / "assets" / "vad_parity_fixture.wav"
OUT = Path(__file__).resolve().parents[1] / "results" / "vad_parity_reference.json"


def main() -> None:
    audio, sr = sf.read(FIXTURE, dtype="int16")
    assert sr == SampleRate.SAMPLE_RATE_16K.value, f"expected 16kHz fixture, got {sr}Hz"

    frame_size = FrameSize.FRAME_SIZE_512.value
    n_frames = len(audio) // frame_size

    vad = VadSilero(
        sample_rate=SampleRate.SAMPLE_RATE_16K,
        frame_size=FrameSize.FRAME_SIZE_512,
        mode=Mode.NORMAL,
        speech_duration_ms=50,
        silence_duration_ms=300,
        model_path=REPO_ROOT / "research" / "models" / "silero_vad.onnx",
    )
    results = []
    try:
        for i in range(n_frames):
            frame = audio[i * frame_size : (i + 1) * frame_size]
            results.append(bool(vad.is_speech(frame)))
    finally:
        vad.close()

    OUT.parent.mkdir(exist_ok=True)
    OUT.write_text(json.dumps({
        "fixture": FIXTURE.name,
        "sample_rate": sr,
        "frame_size": frame_size,
        "mode": "NORMAL",
        "speech_duration_ms": 50,
        "silence_duration_ms": 300,
        "num_frames": n_frames,
        "results": results,
    }, indent=2))
    print(f"wrote {OUT} ({n_frames} frames, {sum(results)} speech)")


if __name__ == "__main__":
    main()
