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
