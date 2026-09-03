"""Candidate B (DEVELOPMENT_PLAN.md §3.1): VAD-gated segmentation + MFCC + online clustering.

Pipeline, matching the two-tier target architecture in §3.3:
  1. Fast tier: the (parity-confirmed, production-config) Silero VAD gate decides speech vs
     silence per 32ms frame -- reused via vad_pipeline.compute_speech_frames, not reimplemented.
  2. Consecutive speech frames are grouped into intervals, then any interval longer than
     MAX_SEGMENT_S is split into ~SEGMENT_TARGET_S chunks -- "runs once per ~1-2s segment, not
     per frame."
  3. Assignment tier: each segment's mean 13-coefficient MFCC vector is fed to an
     OnlineClusterer (cosine similarity, running-mean centroids, processed strictly in time
     order -- no batch/offline clustering, matching the streaming constraint the real app has).

This is deliberately the *cheapest* candidate to implement (no pretrained embedding model, no
new licensing question) -- see DEVELOPMENT_PLAN.md §3.1 candidate B. It is expected to be beaten
by candidate C (neural speaker embeddings); the point of running it first is to have a real,
measured floor to compare candidate C against, rather than assuming C is better because the
literature says so.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np

from laberampel_research.clustering import OnlineClusterer, relabel_with_merge
from laberampel_research.mfcc import mfcc
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals

MAX_SEGMENT_S = 2.0
SEGMENT_TARGET_S = 1.5
MIN_SEGMENT_S = 0.3


def split_into_chunks(intervals: list[tuple[float, float]]) -> list[tuple[float, float]]:
    """Splits any interval longer than MAX_SEGMENT_S into ~SEGMENT_TARGET_S chunks; drops
    leftover slivers shorter than MIN_SEGMENT_S (too short for a stable MFCC estimate)."""
    chunks = []
    for start, end in intervals:
        duration = end - start
        if duration <= MAX_SEGMENT_S:
            if duration >= MIN_SEGMENT_S:
                chunks.append((start, end))
            continue
        n_chunks = max(1, round(duration / SEGMENT_TARGET_S))
        chunk_len = duration / n_chunks
        for i in range(n_chunks):
            c_start = start + i * chunk_len
            c_end = start + (i + 1) * chunk_len
            if c_end - c_start >= MIN_SEGMENT_S:
                chunks.append((c_start, c_end))
    return chunks


def diarize(
    wav_path: Path,
    model_path: Path,
    similarity_threshold: float,
    max_speakers: int,
    merge_threshold: float | None = None,
) -> list[tuple[str, float, float]]:
    """Returns hypothesis segments as (speaker_label, start_s, end_s) tuples, sorted by start.

    `merge_threshold`, if given, applies a post-hoc consolidation pass (clustering.merge_similar_
    clusters) over the found cluster centroids before returning -- see research/README.md
    "Clustering policy tuning" for why this was added (both B and C were over-fragmenting).
    """
    detected, frames = compute_speech_frames(wav_path, model_path)
    frame_size = frames.shape[1] if frames.size else 0
    intervals = speech_intervals(detected, frame_size or 1, SAMPLE_RATE.value)
    chunks = split_into_chunks(intervals)

    flat_audio = frames.reshape(-1)
    clusterer = OnlineClusterer(similarity_threshold=similarity_threshold, max_speakers=max_speakers)

    hypothesis = []
    for start_s, end_s in chunks:
        start_sample = int(round(start_s * SAMPLE_RATE.value))
        end_sample = int(round(end_s * SAMPLE_RATE.value))
        segment_audio = flat_audio[start_sample:end_sample]
        coeffs = mfcc(segment_audio, SAMPLE_RATE.value)
        if len(coeffs) == 0:
            continue
        # Drop c0: it's ~log-energy (loudness), not spectral shape, and its magnitude (~10-60)
        # dwarfs c1..c12 (~O(1)) -- left in, it dominates cosine similarity and makes every
        # segment look near-identical regardless of speaker (verified empirically, not assumed;
        # see research/README.md "Candidate B" for the diagnostic that caught this).
        feature_vector = coeffs[:, 1:].mean(axis=0)
        speaker_idx = clusterer.assign(feature_vector)
        hypothesis.append((f"spk{speaker_idx}", start_s, end_s))

    return relabel_with_merge(hypothesis, clusterer, merge_threshold)
