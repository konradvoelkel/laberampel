from __future__ import annotations

import numpy as np

from laberampel_research.clustering import OnlineClusterer


def test_first_segment_creates_cluster_zero():
    clusterer = OnlineClusterer(similarity_threshold=0.9, max_speakers=6)
    idx = clusterer.assign(np.array([1.0, 0.0, 0.0]))
    assert idx == 0
    assert clusterer.num_speakers_found == 1


def test_similar_vector_reuses_existing_cluster():
    clusterer = OnlineClusterer(similarity_threshold=0.9, max_speakers=6)
    clusterer.assign(np.array([1.0, 0.0, 0.0]))
    idx = clusterer.assign(np.array([0.99, 0.01, 0.0]))
    assert idx == 0
    assert clusterer.num_speakers_found == 1


def test_dissimilar_vector_creates_new_cluster():
    clusterer = OnlineClusterer(similarity_threshold=0.9, max_speakers=6)
    clusterer.assign(np.array([1.0, 0.0, 0.0]))
    idx = clusterer.assign(np.array([0.0, 1.0, 0.0]))
    assert idx == 1
    assert clusterer.num_speakers_found == 2


def test_overflow_beyond_max_speakers_assigns_nearest_existing():
    clusterer = OnlineClusterer(similarity_threshold=0.99, max_speakers=2)
    clusterer.assign(np.array([1.0, 0.0, 0.0]))
    clusterer.assign(np.array([0.0, 1.0, 0.0]))
    # Cap reached at 2; a third, dissimilar vector must NOT create a third cluster.
    idx = clusterer.assign(np.array([0.0, 0.0, 1.0]))
    assert idx in (0, 1)
    assert clusterer.num_speakers_found == 2


def test_centroid_updates_as_running_mean():
    clusterer = OnlineClusterer(similarity_threshold=0.5, max_speakers=6)
    clusterer.assign(np.array([1.0, 0.0]))
    clusterer.assign(np.array([0.0, 1.0]))  # similarity 0.0 < 0.5 -> new cluster, not a merge
    assert clusterer.num_speakers_found == 2
    # A vector closer to the running mean of cluster 0 than to cluster 1 should rejoin cluster 0.
    idx = clusterer.assign(np.array([0.9, 0.1]))
    assert idx == 0
