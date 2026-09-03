from __future__ import annotations

import numpy as np

from laberampel_research.titanet_embedding import TitaNetEmbedder

SAMPLE_RATE = 16000


def test_embedding_shape_and_determinism():
    embedder = TitaNetEmbedder()
    assert embedder.dim == 192

    t = np.arange(SAMPLE_RATE * 2) / SAMPLE_RATE  # 2s, comfortably above the model's min length
    audio = (np.sin(2 * np.pi * 200 * t) * 8000).astype(np.int16)

    a = embedder.embed(audio, SAMPLE_RATE)
    b = embedder.embed(audio, SAMPLE_RATE)

    assert a is not None
    assert a.shape == (192,)
    np.testing.assert_array_equal(a, b)


def test_too_short_segment_returns_none():
    embedder = TitaNetEmbedder()
    audio = np.zeros(160, dtype=np.int16)  # 10ms, far below what the model needs
    assert embedder.embed(audio, SAMPLE_RATE) is None
