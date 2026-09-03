from __future__ import annotations

import numpy as np

from laberampel_research.mfcc import mfcc

SAMPLE_RATE = 16000


def sine(freq: float, duration_s: float, amplitude: int = 8000) -> np.ndarray:
    t = np.arange(int(duration_s * SAMPLE_RATE)) / SAMPLE_RATE
    return (np.sin(2 * np.pi * freq * t) * amplitude).astype(np.int16)


def test_output_shape():
    audio = sine(200, 1.0)
    coeffs = mfcc(audio, SAMPLE_RATE, num_ceps=13)
    assert coeffs.shape[1] == 13
    # 1s at 25ms frame / 10ms hop -> (1000-25)/10 + 1 = 98 frames
    assert coeffs.shape[0] == 98


def test_empty_input_returns_empty():
    coeffs = mfcc(np.array([], dtype=np.int16), SAMPLE_RATE)
    assert coeffs.shape == (0, 13)


def test_too_short_input_returns_empty():
    coeffs = mfcc(np.zeros(10, dtype=np.int16), SAMPLE_RATE)
    assert coeffs.shape == (0, 13)


def test_silence_produces_finite_values():
    audio = np.zeros(SAMPLE_RATE, dtype=np.int16)
    coeffs = mfcc(audio, SAMPLE_RATE)
    assert np.all(np.isfinite(coeffs))


def test_different_tones_produce_different_features():
    low = mfcc(sine(150, 1.0), SAMPLE_RATE).mean(axis=0)
    high = mfcc(sine(2000, 1.0), SAMPLE_RATE).mean(axis=0)
    # Different spectral content must not collapse to (near-)identical cepstra.
    assert np.linalg.norm(low - high) > 1.0


def test_same_tone_is_deterministic():
    audio = sine(300, 0.5)
    a = mfcc(audio, SAMPLE_RATE)
    b = mfcc(audio, SAMPLE_RATE)
    np.testing.assert_array_equal(a, b)
