"""Python port of VadSilero.kt from com.github.gkonovalov.android-vad:silero:2.0.6.

This is a *behavioral* port, not a reimplementation: every formula here is copied from the
Kotlin source (pinned commit tag 2.0.6) so that results are comparable to what actually runs
on-device in AudioCaptureService, including quirks that a clean-room VAD implementation would
not reproduce (the asymmetric int16->float normalization by 32767 rather than 32768, and the
exact hang-time state machine in `_continuous_speech`). See research/models/PROVENANCE.md for
exact source commit/checksums, and research/README.md for why this port exists instead of just
calling `snakers4/silero-vad` directly.

Kotlin sources ported:
  - silero/src/main/java/com/konovalov/vad/silero/VadSilero.kt
  - utils/src/main/java/com/konovalov/vad/utils/AudioUtils.kt (toFloatArray, getFramesCount)
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path

import numpy as np
import onnxruntime as ort


class SampleRate(Enum):
    SAMPLE_RATE_8K = 8000
    SAMPLE_RATE_16K = 16000


class FrameSize(Enum):
    FRAME_SIZE_256 = 256
    FRAME_SIZE_512 = 512
    FRAME_SIZE_768 = 768
    FRAME_SIZE_1024 = 1024
    FRAME_SIZE_1536 = 1536


class Mode(Enum):
    NORMAL = "NORMAL"
    AGGRESSIVE = "AGGRESSIVE"
    VERY_AGGRESSIVE = "VERY_AGGRESSIVE"


# VadSilero.supportedParameters
_SUPPORTED_FRAME_SIZES: dict[SampleRate, set[FrameSize]] = {
    SampleRate.SAMPLE_RATE_8K: {
        FrameSize.FRAME_SIZE_256,
        FrameSize.FRAME_SIZE_512,
        FrameSize.FRAME_SIZE_768,
    },
    SampleRate.SAMPLE_RATE_16K: {
        FrameSize.FRAME_SIZE_512,
        FrameSize.FRAME_SIZE_1024,
        FrameSize.FRAME_SIZE_1536,
    },
}

# VadSilero.threshold()
_THRESHOLDS: dict[Mode, float] = {
    Mode.NORMAL: 0.5,
    Mode.AGGRESSIVE: 0.8,
    Mode.VERY_AGGRESSIVE: 0.95,
}

_DEFAULT_MODEL_PATH = Path(__file__).resolve().parents[2] / "models" / "silero_vad.onnx"


def to_float_array(audio_int16: np.ndarray) -> np.ndarray:
    """AudioUtils.toFloatArray(ShortArray): audio[i] / 32767.0f -- not 32768."""
    return (audio_int16.astype(np.float32)) / 32767.0


def get_frames_count(sample_rate: int, frame_size: int, duration_ms: int) -> int:
    """AudioUtils.getFramesCount: durationMs / (frameSize / (sampleRate / 1000)).

    Kotlin Int division truncates toward zero at each step; replicated with // here since all
    operands are non-negative in this codebase's usage.
    """
    return duration_ms // (frame_size // (sample_rate // 1000))


@dataclass
class VadSilero:
    """Faithful port of VadSilero.kt. Call `is_speech(frame)` once per fixed-size int16 frame,
    in order -- state (h, c, and the hysteresis frame counters) carries across calls, exactly
    like the stateful Kotlin object it mirrors.
    """

    sample_rate: SampleRate
    frame_size: FrameSize
    mode: Mode
    speech_duration_ms: int = 0
    silence_duration_ms: int = 0
    model_path: Path = _DEFAULT_MODEL_PATH

    _session: ort.InferenceSession = field(init=False, repr=False)
    _h: np.ndarray = field(init=False, repr=False)
    _c: np.ndarray = field(init=False, repr=False)
    _speech_frames_count: int = field(init=False, default=0)
    _silence_frames_count: int = field(init=False, default=0)
    _max_speech_frames_count: int = field(init=False, default=0)
    _max_silence_frames_count: int = field(init=False, default=0)
    _closed: bool = field(init=False, default=False)

    def __post_init__(self) -> None:
        if self.frame_size not in _SUPPORTED_FRAME_SIZES[self.sample_rate]:
            raise ValueError(
                f"VAD doesn't support Sample rate:{self.sample_rate} and "
                f"Frame Size:{self.frame_size}!"
            )
        if not (0 <= self.speech_duration_ms <= 300_000):
            raise ValueError("speechDurationMs must be 0..300000")
        if not (0 <= self.silence_duration_ms <= 300_000):
            raise ValueError("silenceDurationMs must be 0..300000")

        self._max_speech_frames_count = get_frames_count(
            self.sample_rate.value, self.frame_size.value, self.speech_duration_ms
        )
        self._max_silence_frames_count = get_frames_count(
            self.sample_rate.value, self.frame_size.value, self.silence_duration_ms
        )

        self._h = np.zeros((2, 1, 64), dtype=np.float32)
        self._c = np.zeros((2, 1, 64), dtype=np.float32)

        so = ort.SessionOptions()
        so.intra_op_num_threads = 1
        so.inter_op_num_threads = 1
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        self._session = ort.InferenceSession(str(self.model_path), sess_options=so)

    def is_speech(self, frame_int16: np.ndarray) -> bool:
        """frame_int16: 1-D int16 array of exactly `frame_size.value` samples."""
        if self._closed:
            raise RuntimeError("You can't use Vad after closing session!")
        if frame_int16.shape != (self.frame_size.value,):
            raise ValueError(
                f"expected a ({self.frame_size.value},) int16 frame, got {frame_int16.shape}"
            )
        audio = to_float_array(frame_int16)
        return self._is_continuous_speech(self._predict(audio))

    def close(self) -> None:
        self._closed = True
        del self._session

    def _predict(self, audio: np.ndarray) -> bool:
        inputs = {
            "input": audio.reshape(1, self.frame_size.value).astype(np.float32),
            "sr": np.array([self.sample_rate.value], dtype=np.int64),
            "h": self._h,
            "c": self._c,
        }
        output, hn, cn = self._session.run(None, inputs)
        self._h = hn
        self._c = cn
        confidence = float(output[0][0])
        return confidence > _THRESHOLDS[self.mode]

    def _is_continuous_speech(self, is_speech: bool) -> bool:
        """Direct port of VadSilero.isContinuousSpeech -- including the branch where a still-
        within-hangover silence frame after speech was already confirmed returns True again.
        """
        if is_speech:
            if self._speech_frames_count <= self._max_speech_frames_count:
                self._speech_frames_count += 1
            if self._speech_frames_count > self._max_speech_frames_count:
                self._silence_frames_count = 0
                return True
        else:
            if self._silence_frames_count <= self._max_silence_frames_count:
                self._silence_frames_count += 1
            if self._silence_frames_count > self._max_silence_frames_count:
                self._speech_frames_count = 0
                return False
            elif self._speech_frames_count > self._max_speech_frames_count:
                return True
        return False
