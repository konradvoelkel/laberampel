"""Candidate C (DEVELOPMENT_PLAN.md §3.1): VAD-gated segmentation + TitaNet-small speaker
embeddings + the same online clustering used by candidate B.

Identical pipeline shape to diarize_baseline.py (candidate B) -- same VAD gate, same segmentation
(split_into_chunks), same OnlineClusterer -- with only the feature extraction step swapped from
MFCC to a neural speaker embedding. Deliberately structured this way so any DER difference
between B and C is attributable to the feature representation, not to incidental pipeline
differences.
"""

from __future__ import annotations

from pathlib import Path

from laberampel_research.clustering import OnlineClusterer, relabel_with_merge
from laberampel_research.diarize_baseline import split_into_chunks
from laberampel_research.speaker_embedding import SpeakerEmbedder
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals


def diarize(
    wav_path: Path,
    vad_model_path: Path,
    embedder: SpeakerEmbedder,
    similarity_threshold: float,
    max_speakers: int,
    merge_threshold: float | None = None,
) -> list[tuple[str, float, float]]:
    """Returns hypothesis segments as (speaker_label, start_s, end_s) tuples, sorted by start.

    `merge_threshold`, if given, applies a post-hoc consolidation pass over the found cluster
    centroids before returning -- see research/README.md "Clustering policy tuning".
    """
    detected, frames = compute_speech_frames(wav_path, vad_model_path)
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
        embedding = embedder.embed(segment_audio, SAMPLE_RATE.value)
        if embedding is None:
            continue
        speaker_idx = clusterer.assign(embedding)
        hypothesis.append((f"spk{speaker_idx}", start_s, end_s))

    return relabel_with_merge(hypothesis, clusterer, merge_threshold)
