"""Shared helper: run the production-config Silero VAD port over a WAV file and return both the
per-frame boolean decisions and the raw audio, frame-aligned. Used by evaluate_vad.py and
diarize_baseline.py so both start from the exact same VAD behavior (parity-confirmed against
on-device Kotlin, see research/README.md "Cross-platform parity") rather than two copies that
could quietly drift apart.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.vad_silero import FrameSize, Mode, SampleRate, VadSilero

FRAME_SIZE = FrameSize.FRAME_SIZE_512
SAMPLE_RATE = SampleRate.SAMPLE_RATE_16K

# Matches AudioCaptureService exactly (Mode.NORMAL, speechDurationMs=50, silenceDurationMs=300).
PRODUCTION_CONFIG = dict(mode=Mode.NORMAL, speech_duration_ms=50, silence_duration_ms=300)


def frame_audio(audio: np.ndarray, frame_size: int) -> np.ndarray:
    n_frames = len(audio) // frame_size
    return audio[: n_frames * frame_size].reshape(n_frames, frame_size)


def compute_speech_frames(
    wav_path: Path, model_path: Path, vad_config: dict | None = None
) -> tuple[np.ndarray, np.ndarray]:
    """Returns (detected: bool[num_frames], frames: int16[num_frames, frame_size]).

    `vad_config` overrides PRODUCTION_CONFIG entries (e.g. for evaluate_vad.py's "raw"/no-
    hysteresis comparison config) -- defaults to exactly what AudioCaptureService uses.
    """
    config = {**PRODUCTION_CONFIG, **(vad_config or {})}
    audio, sr = sf.read(wav_path, dtype="int16")
    assert sr == SAMPLE_RATE.value, f"expected {SAMPLE_RATE.value}Hz, got {sr}Hz for {wav_path}"

    frames = frame_audio(audio, FRAME_SIZE.value)
    num_frames = len(frames)

    vad = VadSilero(
        sample_rate=SAMPLE_RATE,
        frame_size=FRAME_SIZE,
        model_path=model_path,
        **config,
    )
    detected = np.zeros(num_frames, dtype=bool)
    try:
        for i in range(num_frames):
            detected[i] = vad.is_speech(frames[i])
    finally:
        vad.close()

    return detected, frames


def speech_intervals(detected: np.ndarray, frame_size: int, sample_rate: int) -> list[tuple[float, float]]:
    """Groups consecutive True frames into (start_s, end_s) intervals."""
    frame_duration = frame_size / sample_rate
    intervals = []
    start = None
    for i, is_speech in enumerate(detected):
        if is_speech and start is None:
            start = i
        elif not is_speech and start is not None:
            intervals.append((start * frame_duration, i * frame_duration))
            start = None
    if start is not None:
        intervals.append((start * frame_duration, len(detected) * frame_duration))
    return intervals
