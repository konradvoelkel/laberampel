"""Verifies the replay alignment round trip (DEVELOPMENT_PLAN.md §29.4 W0.3) without needing a
phone, a speaker or a room: synthesise what a recorder would produce -- unknown start offset,
a different sample rate, added noise, reduced level -- and check the tone is still found at the
right place. This is the step that keeps the composed sessions' exact ground truth valid after
the acoustic round trip, so a silent few-hundred-millisecond drift here would corrupt every
share number downstream.
"""

import importlib.util
from pathlib import Path

import numpy as np
from scipy.signal import resample_poly

SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"


def _load(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


prepare = _load("prepare_replay_set")
align = _load("align_replay_recording")

MANIFEST = {
    "tone_hz": prepare.TONE_HZ,
    "tone_s": prepare.TONE_S,
    "gap_after_tone_s": prepare.GAP_AFTER_TONE_S,
    "session_offset_after_tone_onset_s": prepare.SESSION_OFFSET_AFTER_TONE_ONSET_S,
}


def _fake_recording(lead_s: float, rng, sample_rate=48000, level=0.25, noise=0.02):
    """What a phone recorder plausibly hands back: the replay played into a room, started at an
    arbitrary moment, captured at the device's own rate, quieter, with background noise."""
    tone = prepare.alignment_tone()
    body = rng.normal(0, 0.05, int(8 * prepare.SAMPLE_RATE)).astype(np.float32)  # stand-in speech
    clean = np.concatenate(
        [
            np.zeros(int(lead_s * prepare.SAMPLE_RATE), dtype=np.float32),
            tone,
            np.zeros(int(prepare.GAP_AFTER_TONE_S * prepare.SAMPLE_RATE), dtype=np.float32),
            body,
        ]
    )
    noisy = clean * level + rng.normal(0, noise, clean.size).astype(np.float32)
    return resample_poly(noisy, sample_rate // 1000, prepare.SAMPLE_RATE // 1000), sample_rate


def test_tone_is_found_within_a_few_milliseconds_at_various_offsets():
    rng = np.random.default_rng(0)
    for lead_s in (0.0, 1.0, 3.7, 12.25):
        audio, sample_rate = _fake_recording(lead_s, rng)
        mono = align.to_mono_16k(audio, sample_rate)
        onset, confidence = align.find_tone_onset(mono, MANIFEST)
        assert confidence >= align.MIN_CORRELATION, (lead_s, confidence)
        error_s = abs(onset / prepare.SAMPLE_RATE - lead_s)
        # 20 ms is far below the 300 ms VAD hangover and the 2 s display filter, so an error this
        # size cannot move a share number meaningfully.
        assert error_s < 0.02, (lead_s, error_s)


def test_a_recording_without_the_tone_is_rejected_rather_than_guessed():
    rng = np.random.default_rng(1)
    noise_only = rng.normal(0, 0.05, 20 * prepare.SAMPLE_RATE).astype(np.float32)
    _, confidence = align.find_tone_onset(noise_only, MANIFEST)
    assert confidence < align.MIN_CORRELATION
