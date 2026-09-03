"""Smoke + sanity tests for the VadSilero Python port.

These do not (yet) prove parity with the actual Kotlin/on-device output -- they prove the port
runs, is deterministic, and behaves sanely on synthetic signals. Cross-platform parity against
real device output is tracked as follow-up work (see research/README.md).
"""

from __future__ import annotations

import numpy as np
import pytest

from laberampel_research.vad_silero import (
    FrameSize,
    Mode,
    SampleRate,
    VadSilero,
    get_frames_count,
    to_float_array,
)


def make_vad(**overrides) -> VadSilero:
    params = dict(
        sample_rate=SampleRate.SAMPLE_RATE_16K,
        frame_size=FrameSize.FRAME_SIZE_512,
        mode=Mode.NORMAL,
        speech_duration_ms=50,
        silence_duration_ms=300,
    )
    params.update(overrides)
    return VadSilero(**params)


def test_to_float_array_matches_kotlin_formula():
    audio = np.array([0, 32767, -32768, -1], dtype=np.int16)
    result = to_float_array(audio)
    expected = np.array([0.0, 1.0, -32768 / 32767.0, -1 / 32767.0], dtype=np.float32)
    np.testing.assert_allclose(result, expected, rtol=1e-6)


def test_get_frames_count_matches_kotlin_formula():
    # 16kHz, 512-sample frames -> 32ms/frame. 50ms -> 1 frame, 300ms -> 9 frames (floor).
    assert get_frames_count(16000, 512, 50) == 1
    assert get_frames_count(16000, 512, 300) == 9
    assert get_frames_count(16000, 512, 0) == 0


def test_rejects_unsupported_frame_size_for_sample_rate():
    with pytest.raises(ValueError):
        make_vad(frame_size=FrameSize.FRAME_SIZE_256)  # only valid at 8kHz


def test_model_loads_and_silence_frame_is_not_speech():
    vad = make_vad()
    try:
        silence = np.zeros(512, dtype=np.int16)
        # Several silent frames in a row must never report speech.
        for _ in range(10):
            assert vad.is_speech(silence) is False
    finally:
        vad.close()


def test_is_deterministic_for_a_fixed_input():
    frame = (np.sin(2 * np.pi * 200 * np.arange(512) / 16000) * 5000).astype(np.int16)

    results_a = []
    vad_a = make_vad()
    try:
        for _ in range(20):
            results_a.append(vad_a.is_speech(frame))
    finally:
        vad_a.close()

    results_b = []
    vad_b = make_vad()
    try:
        for _ in range(20):
            results_b.append(vad_b.is_speech(frame))
    finally:
        vad_b.close()

    assert results_a == results_b


def test_use_after_close_raises():
    vad = make_vad()
    vad.close()
    with pytest.raises(RuntimeError):
        vad.is_speech(np.zeros(512, dtype=np.int16))
