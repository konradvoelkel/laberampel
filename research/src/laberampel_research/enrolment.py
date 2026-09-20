"""Session-only enrolment ("say your name"), DEVELOPMENT_PLAN.md §34.4, mirrored for the harness.

The app lets each expected speaker record a few seconds before the session starts, embeds that
speech in ≤ 2 s chunks exactly as the session pipeline does, averages the chunk embeddings and
seeds the clusterer with one centroid per tile (`OnlineClusterer.seed`, slots 0..K-1, count 1
each, in tile order). This module reproduces those mechanics so `scripts/evaluate_enrolment_
seeding.py` can ask how much the seeds buy and how long an enrolment needs to be.

Corpus "enrolment" is the first N seconds of a speaker's *own, solo* ground-truth speech inside
the session; real enrolment is a read sentence before the session starts. The difference matters
in both directions (a read sentence is cleaner and closer to the microphone; in-session speech is
the same acoustic condition the seed later has to match) and the results file says so.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

from laberampel_research.diarize_baseline import split_into_chunks

Interval = tuple[float, float]
Reference = list[tuple[str, float, float]]

BASE_THRESHOLD = 0.4  # OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD
OVERFLOW_MARGIN = 0.15  # OnlineClusterer.DEFAULT_OVERFLOW_MARGIN
HARD_MAX = 8  # OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS


def speakers_in_order_of_first_appearance(reference: Reference) -> list[str]:
    """Tile order for the seeds: the order in which people first speak. The app's tiles are in
    whatever order the person filled them; first appearance is the deterministic stand-in."""
    first: dict[str, float] = {}
    for speaker, start, _ in reference:
        first[speaker] = min(first.get(speaker, np.inf), start)
    return sorted(first, key=lambda s: (first[s], s))


def _subtract(intervals: list[Interval], others: list[Interval]) -> list[Interval]:
    """`intervals` minus the union of `others`, both sorted-or-not lists of (start, end)."""
    others = sorted(others)
    out = []
    for start, end in sorted(intervals):
        cursor = start
        for o_start, o_end in others:
            if o_end <= cursor:
                continue
            if o_start >= end:
                break
            if o_start > cursor:
                out.append((cursor, o_start))
            cursor = max(cursor, o_end)
            if cursor >= end:
                break
        if cursor < end:
            out.append((cursor, end))
    return out


def enrolment_intervals(reference: Reference, speaker: str, seconds: float, *, solo_only: bool = True) -> list[Interval]:
    """The first `seconds` of `speaker`'s ground-truth speech, in time order, the last piece
    clipped so the total is exactly `seconds` (or everything they have, if less).

    `solo_only` removes any part where someone else is also speaking per the reference. A read
    sentence before the session is by definition solo, and a seed averaged over overlapped
    speech would be a blend of two people, which is the failure the seed exists to prevent.
    """
    own = [(s, e) for label, s, e in reference if label == speaker]
    if solo_only:
        own = _subtract(own, [(s, e) for label, s, e in reference if label != speaker])
    picked, remaining = [], float(seconds)
    for start, end in sorted(own):
        if remaining <= 0:
            break
        take = min(end - start, remaining)
        if take > 0:
            picked.append((start, start + take))
            remaining -= take
    return picked


def seed_from_chunk_embeddings(chunk_embeddings: list[np.ndarray] | np.ndarray) -> np.ndarray | None:
    """The tile's seed: the plain mean of its chunk embeddings (§34.4). Not re-normalised, since
    `OnlineClusterer` compares by cosine and updates the running mean in the same raw space."""
    stacked = np.asarray(chunk_embeddings, dtype=np.float32)
    if stacked.ndim != 2 or len(stacked) == 0:
        return None
    return stacked.mean(axis=0)


def embed_enrolment(audio_int16: np.ndarray, intervals: list[Interval], embedder, sample_rate: int) -> tuple[np.ndarray | None, int]:
    """Embeds `intervals` of `audio_int16` in ≤ 2 s chunks exactly as the session pipeline does
    (`split_into_chunks`) and returns (seed, number of chunks that produced an embedding)."""
    vectors = []
    for start, end in split_into_chunks(intervals):
        segment = audio_int16[int(round(start * sample_rate)) : int(round(end * sample_rate))]
        embedding = embedder.embed(segment, sample_rate)
        if embedding is not None:
            vectors.append(embedding)
    return seed_from_chunk_embeddings(vectors), len(vectors)


@dataclass
class SeededOnlineClusterer:
    """`OnlineClusterer.kt` with its `seed()` entry point, mirrored exactly: the count prior with
    the overflow margin, the hard maximum, running-mean centroids -- plus one switch the app does
    not have yet, `freeze_seeds`, which leaves seeded centroids untouched by later segments so the
    two policies §34.9 asks about can be compared on the same audio.
    """

    expected_speakers: int
    similarity_threshold: float = BASE_THRESHOLD
    hard_max_speakers: int = HARD_MAX
    overflow_margin: float = OVERFLOW_MARGIN
    freeze_seeds: bool = False
    _centroids: list[np.ndarray] = field(default_factory=list)
    _counts: list[int] = field(default_factory=list)
    _seeded: int = 0

    def seed(self, seed_centroids: list[np.ndarray]) -> int:
        if self._centroids:
            raise RuntimeError("seed() must be called before any assign()")
        to_seed = list(seed_centroids)[: self.hard_max_speakers]
        for centroid in to_seed:
            self._new_cluster(centroid)
        self._seeded = len(to_seed)
        return self._seeded

    @property
    def num_seeded(self) -> int:
        return self._seeded

    @property
    def num_speakers_found(self) -> int:
        return len(self._centroids)

    @property
    def centroids(self) -> list[np.ndarray]:
        return [c.copy() for c in self._centroids]

    def match_threshold_at(self, speakers_found: int) -> float:
        overflow = speakers_found - self.expected_speakers + 1
        if overflow <= 0:
            return self.similarity_threshold
        return self.similarity_threshold - self.overflow_margin * overflow

    def assign(self, embedding: np.ndarray) -> int:
        if not self._centroids:
            return self._new_cluster(embedding)
        similarities = [_cosine(embedding, c) for c in self._centroids]
        best = int(np.argmax(similarities))
        if similarities[best] >= self.match_threshold_at(len(self._centroids)):
            self._update(best, embedding)
            return best
        if len(self._centroids) < self.hard_max_speakers:
            return self._new_cluster(embedding)
        self._update(best, embedding)
        return best

    def _new_cluster(self, embedding: np.ndarray) -> int:
        self._centroids.append(np.array(embedding, dtype=np.float32, copy=True))
        self._counts.append(1)
        return len(self._centroids) - 1

    def _update(self, idx: int, embedding: np.ndarray) -> None:
        if self.freeze_seeds and idx < self._seeded:
            return
        n = self._counts[idx]
        self._centroids[idx] = (self._centroids[idx] * n + embedding) / (n + 1)
        self._counts[idx] = n + 1


def _cosine(a: np.ndarray, b: np.ndarray) -> float:
    denom = float(np.linalg.norm(a) * np.linalg.norm(b))
    return 0.0 if denom == 0 else float(np.dot(a, b) / denom)
