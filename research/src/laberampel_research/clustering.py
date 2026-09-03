"""Incremental ("online") speaker clustering -- candidate B's assignment tier, per
DEVELOPMENT_PLAN.md §3.1 candidate B and §3.3's target architecture.

Deliberately simple: leader-follower / online agglomerative clustering on a running mean
centroid per speaker slot, using cosine similarity. Processes segments strictly in time order
(no lookahead), matching the streaming/online constraint the real app has to operate under --
this is not k-means or any other batch method that would need to see the whole recording first.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np


@dataclass
class OnlineClusterer:
    similarity_threshold: float
    max_speakers: int
    _centroids: list[np.ndarray] = field(default_factory=list)
    _counts: list[int] = field(default_factory=list)

    def assign(self, feature_vector: np.ndarray) -> int:
        """Returns a 0-based speaker slot index for this segment's feature vector, updating that
        slot's running-mean centroid. Creates a new slot if nothing existing matches closely
        enough and the speaker cap hasn't been reached; otherwise assigns to the nearest existing
        slot regardless of similarity (the app's own "fold overflow into an existing slot rather
        than crash or misattribute silently" policy, DEVELOPMENT_PLAN.md §2).
        """
        if not self._centroids:
            return self._new_cluster(feature_vector)

        similarities = [self._cosine_similarity(feature_vector, c) for c in self._centroids]
        best_idx = int(np.argmax(similarities))
        best_similarity = similarities[best_idx]

        if best_similarity >= self.similarity_threshold:
            self._update(best_idx, feature_vector)
            return best_idx

        if len(self._centroids) < self.max_speakers:
            return self._new_cluster(feature_vector)

        self._update(best_idx, feature_vector)
        return best_idx

    def _new_cluster(self, feature_vector: np.ndarray) -> int:
        self._centroids.append(feature_vector.copy())
        self._counts.append(1)
        return len(self._centroids) - 1

    def _update(self, idx: int, feature_vector: np.ndarray) -> None:
        n = self._counts[idx]
        self._centroids[idx] = (self._centroids[idx] * n + feature_vector) / (n + 1)
        self._counts[idx] = n + 1

    @staticmethod
    def _cosine_similarity(a: np.ndarray, b: np.ndarray) -> float:
        denom = np.linalg.norm(a) * np.linalg.norm(b)
        if denom == 0:
            return 0.0
        return float(np.dot(a, b) / denom)

    @property
    def num_speakers_found(self) -> int:
        return len(self._centroids)

    @property
    def centroids(self) -> list[np.ndarray]:
        return list(self._centroids)


def merge_similar_clusters(
    centroids: list[np.ndarray], merge_threshold: float
) -> dict[int, int]:
    """Post-hoc consolidation pass: merges cluster slots whose centroids are more similar to
    each other than `merge_threshold`, via union-find. Returns a mapping from every original
    slot index to its merged representative (the smallest index in its merged group).

    This is a batch/offline pass over the *finished* set of centroids, not an online policy --
    it exists to test whether OnlineClusterer's incremental, never-revisited assignments are
    leaving behind spurious near-duplicate clusters (see research/README.md "Clustering policy
    tuning" for why this was worth trying: both candidate B and C hit the speaker cap almost
    everywhere despite far fewer true speakers, a pattern consistent with over-fragmentation
    rather than a feature-quality problem).
    """
    n = len(centroids)
    parent = list(range(n))

    def find(i: int) -> int:
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    def union(i: int, j: int) -> None:
        ri, rj = find(i), find(j)
        if ri != rj:
            parent[max(ri, rj)] = min(ri, rj)

    for i in range(n):
        for j in range(i + 1, n):
            if OnlineClusterer._cosine_similarity(centroids[i], centroids[j]) >= merge_threshold:
                union(i, j)

    return {i: find(i) for i in range(n)}


def relabel_with_merge(
    hypothesis: list[tuple[str, float, float]],
    clusterer: OnlineClusterer,
    merge_threshold: float | None,
) -> list[tuple[str, float, float]]:
    """Applies merge_similar_clusters to a diarize()-style hypothesis list, relabeling
    `spk{idx}` speaker tags to their merged representative. A no-op if merge_threshold is None.
    """
    if merge_threshold is None:
        return hypothesis
    mapping = merge_similar_clusters(clusterer.centroids, merge_threshold)
    return [
        (f"spk{mapping[int(label.removeprefix('spk'))]}", start, end)
        for label, start, end in hypothesis
    ]
