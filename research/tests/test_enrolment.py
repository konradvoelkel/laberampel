from __future__ import annotations

import numpy as np

from laberampel_research.enrolment import (
    SeededOnlineClusterer,
    enrolment_intervals,
    seed_from_chunk_embeddings,
    speakers_in_order_of_first_appearance,
)


class _StubEmbedder:
    """Returns the segment's mean sample as a 2-d vector, so the mean of chunks is checkable."""

    def embed(self, audio, sample_rate):
        if len(audio) < sample_rate // 10:
            return None
        return np.array([float(audio.mean()), 1.0], dtype=np.float32)


def test_seed_is_the_mean_of_chunk_embeddings():
    chunks = [np.array([1.0, 0.0, 0.0]), np.array([0.0, 1.0, 0.0]), np.array([0.0, 0.0, 4.0])]
    seed = seed_from_chunk_embeddings(chunks)
    np.testing.assert_allclose(seed, [1 / 3, 1 / 3, 4 / 3])
    assert seed.dtype == np.float32


def test_seed_from_nothing_is_none():
    assert seed_from_chunk_embeddings([]) is None


def test_embed_enrolment_chunks_like_the_pipeline_and_averages():
    from laberampel_research.enrolment import embed_enrolment

    rate = 16000
    audio = np.zeros(rate * 10, dtype=np.int16)
    audio[rate * 2 : rate * 5] = 100  # 3 s of "speech" at level 100 -> two 1.5 s chunks
    seed, n_chunks = embed_enrolment(audio, [(2.0, 5.0)], _StubEmbedder(), rate)
    assert n_chunks == 2  # 3 s > MAX_SEGMENT_S, split into round(3/1.5) = 2 chunks
    np.testing.assert_allclose(seed, [100.0, 1.0])


def test_enrolment_intervals_take_the_first_n_seconds_and_clip():
    reference = [("A", 0.0, 1.0), ("B", 1.0, 5.0), ("A", 5.0, 9.0), ("A", 20.0, 30.0)]
    picked = enrolment_intervals(reference, "A", 3.0)
    assert picked == [(0.0, 1.0), (5.0, 7.0)]
    assert sum(e - s for s, e in picked) == 3.0


def test_enrolment_intervals_skip_overlapped_speech():
    reference = [("A", 0.0, 4.0), ("B", 1.0, 2.0)]
    assert enrolment_intervals(reference, "A", 10.0) == [(0.0, 1.0), (2.0, 4.0)]
    assert enrolment_intervals(reference, "A", 10.0, solo_only=False) == [(0.0, 4.0)]


def test_enrolment_intervals_return_less_when_the_speaker_has_less():
    reference = [("A", 0.0, 1.5), ("B", 2.0, 9.0)]
    assert enrolment_intervals(reference, "A", 5.0) == [(0.0, 1.5)]


def test_first_appearance_order():
    reference = [("C", 5.0, 6.0), ("A", 0.5, 1.0), ("B", 0.5, 2.0), ("A", 9.0, 10.0)]
    assert speakers_in_order_of_first_appearance(reference) == ["A", "B", "C"]


def test_seeds_occupy_slots_zero_to_k_minus_one_in_order():
    clusterer = SeededOnlineClusterer(expected_speakers=3, similarity_threshold=0.9)
    seeds = [np.array([1.0, 0.0, 0.0]), np.array([0.0, 1.0, 0.0]), np.array([0.0, 0.0, 1.0])]
    assert clusterer.seed(seeds) == 3
    assert clusterer.num_speakers_found == 3
    assert clusterer.num_seeded == 3
    # A voice matching seed 1 goes to slot 1, first assignment or not.
    assert clusterer.assign(np.array([0.05, 0.99, 0.0])) == 1
    assert clusterer.assign(np.array([0.0, 0.02, 0.98])) == 2
    assert clusterer.assign(np.array([0.97, 0.1, 0.0])) == 0


def test_seed_after_assign_is_refused():
    clusterer = SeededOnlineClusterer(expected_speakers=2)
    clusterer.assign(np.array([1.0, 0.0]))
    try:
        clusterer.seed([np.array([0.0, 1.0])])
    except RuntimeError:
        return
    raise AssertionError("seeding after the first segment must be refused, as in OnlineClusterer.kt")


def test_seeds_truncate_at_hard_max_not_at_the_prior():
    clusterer = SeededOnlineClusterer(expected_speakers=2, hard_max_speakers=3)
    seeded = clusterer.seed([np.eye(4)[i] for i in range(4)])
    assert seeded == 3
    assert clusterer.num_speakers_found == 3


def test_running_mean_seeds_adapt_and_frozen_seeds_do_not():
    seed = np.array([1.0, 0.0])
    adapting = SeededOnlineClusterer(expected_speakers=1, similarity_threshold=0.5)
    adapting.seed([seed])
    adapting.assign(np.array([0.6, 0.8]))
    np.testing.assert_allclose(adapting.centroids[0], [0.8, 0.4])  # count 1 seed + 1 segment

    frozen = SeededOnlineClusterer(expected_speakers=1, similarity_threshold=0.5, freeze_seeds=True)
    frozen.seed([seed])
    frozen.assign(np.array([0.6, 0.8]))
    np.testing.assert_allclose(frozen.centroids[0], seed)
    # Slots created *after* the seeds still adapt in frozen mode.
    frozen.assign(np.array([0.0, 1.0]))  # too far from the seed -> new slot 1 (hard max 8)
    frozen.assign(np.array([0.2, 1.0]))
    assert frozen.num_speakers_found == 2
    np.testing.assert_allclose(frozen.centroids[1], [0.1, 1.0])


def test_prior_schedule_matches_the_app():
    clusterer = SeededOnlineClusterer(expected_speakers=3, similarity_threshold=0.4, overflow_margin=0.15)
    assert clusterer.match_threshold_at(2) == 0.4
    assert abs(clusterer.match_threshold_at(3) - 0.25) < 1e-9
    assert abs(clusterer.match_threshold_at(4) - 0.10) < 1e-9
