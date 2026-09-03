"""Thin wrapper around sherpa_onnx.SpeakerEmbeddingExtractor for the TitaNet-small model.

See research/models/PROVENANCE_titanet.md for exact model source/checksum and why feature
extraction is delegated to sherpa_onnx rather than hand-rolled (the model expects NeMo's exact
80-bin log-mel-filterbank + per-feature CMVN preprocessing, not something to approximate).
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import sherpa_onnx

DEFAULT_MODEL_PATH = Path(__file__).resolve().parents[2] / "models" / "nemo_en_titanet_small.onnx"


class TitaNetEmbedder:
    def __init__(self, model_path: Path = DEFAULT_MODEL_PATH, num_threads: int = 1):
        config = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
            model=str(model_path), num_threads=num_threads, provider="cpu"
        )
        self._extractor = sherpa_onnx.SpeakerEmbeddingExtractor(config)

    @property
    def dim(self) -> int:
        return self._extractor.dim

    def embed(self, audio_int16: np.ndarray, sample_rate: int) -> np.ndarray | None:
        """Returns a 1-D float32 embedding, or None if the segment is too short for the model
        to produce one (see `is_ready`)."""
        waveform = audio_int16.astype(np.float32) / 32768.0
        stream = self._extractor.create_stream()
        stream.accept_waveform(sample_rate=sample_rate, waveform=waveform)
        stream.input_finished()
        if not self._extractor.is_ready(stream):
            return None
        return np.array(self._extractor.compute(stream), dtype=np.float32)
