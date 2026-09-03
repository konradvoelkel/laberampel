"""Standard MFCC feature extraction (pure numpy/scipy, no third-party speech-features library).

Implements the textbook pipeline: pre-emphasis -> framing -> Hamming window -> power spectrum ->
mel filterbank -> log -> DCT-II, keeping the first `num_ceps` coefficients (including c0). This
is deliberately a well-known, checkable-by-formula implementation rather than a dependency on an
unmaintained third-party MFCC package -- see research/README.md "Candidate B: MFCC + clustering"
for why, and the module-level tests in tests/test_mfcc.py for the checks run against it.

Standard parameter choices (not tuned, not claimed optimal): 25ms frames, 10ms hop, 0.97
pre-emphasis, 26 mel filters, 13 cepstral coefficients, no liftering.
"""

from __future__ import annotations

import numpy as np
from scipy.fftpack import dct


def _hz_to_mel(hz: np.ndarray) -> np.ndarray:
    return 2595.0 * np.log10(1.0 + hz / 700.0)


def _mel_to_hz(mel: np.ndarray) -> np.ndarray:
    return 700.0 * (10.0 ** (mel / 2595.0) - 1.0)


def _mel_filterbank(num_filters: int, nfft: int, sample_rate: int) -> np.ndarray:
    low_mel = _hz_to_mel(np.array(0.0))
    high_mel = _hz_to_mel(np.array(sample_rate / 2.0))
    mel_points = np.linspace(low_mel, high_mel, num_filters + 2)
    hz_points = _mel_to_hz(mel_points)
    bins = np.floor((nfft + 1) * hz_points / sample_rate).astype(int)

    filterbank = np.zeros((num_filters, nfft // 2 + 1))
    for m in range(1, num_filters + 1):
        left, center, right = bins[m - 1], bins[m], bins[m + 1]
        for k in range(left, center):
            if center > left:
                filterbank[m - 1, k] = (k - left) / (center - left)
        for k in range(center, right):
            if right > center:
                filterbank[m - 1, k] = (right - k) / (right - center)
    return filterbank


def mfcc(
    audio_int16: np.ndarray,
    sample_rate: int,
    num_ceps: int = 13,
    num_filters: int = 26,
    frame_length_ms: float = 25.0,
    frame_step_ms: float = 10.0,
    pre_emphasis: float = 0.97,
) -> np.ndarray:
    """Returns an array of shape (num_frames, num_ceps). Empty input -> shape (0, num_ceps)."""
    signal = audio_int16.astype(np.float64) / 32768.0
    if len(signal) == 0:
        return np.zeros((0, num_ceps))

    emphasized = np.append(signal[0], signal[1:] - pre_emphasis * signal[:-1])

    frame_length = int(round(frame_length_ms / 1000 * sample_rate))
    frame_step = int(round(frame_step_ms / 1000 * sample_rate))
    if len(emphasized) < frame_length:
        return np.zeros((0, num_ceps))
    num_frames = 1 + (len(emphasized) - frame_length) // frame_step

    indices = (
        np.tile(np.arange(frame_length), (num_frames, 1))
        + np.tile(np.arange(0, num_frames * frame_step, frame_step), (frame_length, 1)).T
    )
    frames = emphasized[indices] * np.hamming(frame_length)

    nfft = 1
    while nfft < frame_length:
        nfft *= 2
    power_spectrum = (np.abs(np.fft.rfft(frames, nfft)) ** 2) / nfft

    filterbank = _mel_filterbank(num_filters, nfft, sample_rate)
    filter_energy = power_spectrum @ filterbank.T
    filter_energy = np.where(filter_energy == 0, np.finfo(float).eps, filter_energy)
    log_energy = np.log(filter_energy)

    coeffs = dct(log_energy, type=2, axis=1, norm="ortho")[:, :num_ceps]
    return coeffs
