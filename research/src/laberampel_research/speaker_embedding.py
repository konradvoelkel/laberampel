"""Thin wrapper around sherpa_onnx.SpeakerEmbeddingExtractor for the app's embedding model.

Feature extraction is delegated to sherpa_onnx rather than hand-rolled, because these models
expect an exact log-mel-filterbank + CMVN front end and approximating one fails silently (see
research/README.md "Candidate B" for what that looked like the one time this project tried).

`DEFAULT_MODEL_PATH` deliberately tracks **whatever the app currently bundles**, since the whole
point of this harness is to mirror the app rather than to measure something adjacent to it. That
is 3D-Speaker's ERes2Net since 2026-09-09 (DEVELOPMENT_PLAN.md §30.9); it was NeMo's TitaNet-small
before, which is still in `models/` so older result files stay reproducible. Provenance:
`models/PROVENANCE_embedding_candidates.md` and `models/PROVENANCE_titanet.md`.

Embeddings from different models are not comparable, so anything that *caches* embeddings must key
the cache by model -- `scripts/evaluate_external_corpora.py` does, and that is not optional.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import sherpa_onnx

MODEL_FILENAME = "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"  # == SpeakerEmbedder.MODEL_ASSET_NAME
DEFAULT_MODEL_PATH = Path(__file__).resolve().parents[2] / "models" / MODEL_FILENAME


class SpeakerEmbedder:
    def __init__(self, model_path: Path = DEFAULT_MODEL_PATH, num_threads: int = 1):
        config = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
            model=str(model_path), num_threads=num_threads, provider="cpu"
        )
        self._extractor = sherpa_onnx.SpeakerEmbeddingExtractor(config)

    @property
    def dim(self) -> int:
        return self._extractor.dim

    def embed(self, audio_int16: np.ndarray, sample_rate: int) -> np.ndarray | None:
        """Returns a 1-D float32 embedding, or None if the segment is unusable.

        Unusable means either "too short for the model to produce one" (`is_ready` says so) or
        "the model produced a non-finite vector". The second case is not hypothetical and is not
        the same across models: TitaNet-small refused a 10 ms segment via `is_ready`, while
        ERes2Net happily returns 192 NaNs for one (its mean normalisation divides by a variance
        that a near-empty frame count makes zero). A NaN embedding is far worse than no embedding:
        cosine similarity against it is NaN, `argmax` over NaNs picks slot 0, and every later
        speaker collapses into that slot for the rest of the session. Caught by
        `tests/test_speaker_embedding.py` on the 2026-09-09 model swap (DEVELOPMENT_PLAN.md §30.9).
        """
        waveform = audio_int16.astype(np.float32) / 32768.0
        stream = self._extractor.create_stream()
        stream.accept_waveform(sample_rate=sample_rate, waveform=waveform)
        stream.input_finished()
        if not self._extractor.is_ready(stream):
            return None
        embedding = np.array(self._extractor.compute(stream), dtype=np.float32)
        return embedding if np.isfinite(embedding).all() else None
