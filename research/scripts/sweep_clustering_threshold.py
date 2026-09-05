"""Run 2026-09-05 (fetch_ami_extended.sh was actually run first, per the owner's explicit
go-ahead): the counterpart to sweep_min_segment_s.py's negative finding on segment length -- this
sweeps OnlineClusterer.similarity_threshold instead, the other candidate lever for the two
real-usage symptoms found 2026-09-04 (two people conflated into one slot; phantom clusters). Real
per-file DER/conflation numbers across a range of thresholds are what turns "0.4 is the shipped
default because a small pilot sweep once suggested it" into an actually-calibrated choice, or
reveals it needs to differ by scenario (this app's own owner already found one real pair of voices
where 0.4 was too permissive).

Runs against all 9 AMI meetings now on disk (the original 3-meeting pilot plus the 6
`fetch_ami_extended.sh` added), not the original small MEETINGS from evaluate_diarization.py --
still a modest sample, not a claim of statistical rigor, but 3x the base the 0.4 default was
originally set from.

Deliberately does not implement any of the "which voices actually got conflated" analysis the
real usage report needed -- that needs new fixture recordings of genuinely similar-sounding voices
(with explicit consent from whoever's voice is used, same posture as the app's own "everyone in
the room should know" requirement, DEVELOPMENT_PLAN.md §7), which AMI's real-meeting audio doesn't
happen to contain in a controlled, labeled way. This script only re-derives the DER/fragmentation
trade-off curve across thresholds on the data already on hand.
"""

from __future__ import annotations

import csv
from pathlib import Path

import simpleder

from laberampel_research.clustering import OnlineClusterer
from laberampel_research.evaluate_diarization import STREAMS, reference_tuples
from laberampel_research.titanet_embedding import TitaNetEmbedder
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals

RESEARCH_DIR = Path(__file__).resolve().parents[1]
DATA_DIR = RESEARCH_DIR / "data" / "ami"
RESULTS_DIR = RESEARCH_DIR / "results"

# The original 3-meeting pilot plus the 6 fetch_ami_extended.sh added (2026-09-05, owner's
# go-ahead) -- 2 more per AMI scenario category (ES/IS/TS) alongside the original pilot's one each.
MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]

MIN_SEGMENT_S = 0.3  # the app's shipped default (SegmentAccumulator.MIN_SEGMENT_S) -- §17's own
# sweep already showed this constant doesn't meaningfully affect fragmentation, so it's held fixed
# here rather than swept a second time.
MAX_SEGMENT_S = 2.0
SEGMENT_TARGET_S = 1.5
MAX_SPEAKERS = 8  # deliberately not capped to the true count -- see sweep_min_segment_s.py's
# same reasoning: a tighter cap would hide over-fragmentation rather than reveal it.
SIMILARITY_THRESHOLD_VALUES = [0.3, 0.35, 0.4, 0.45, 0.5, 0.55, 0.6]
COLLARS = [0.25, 0.0]


def split_into_chunks(intervals: list[tuple[float, float]]) -> list[tuple[float, float]]:
    """Same shape as diarize_baseline.split_into_chunks / sweep_min_segment_s.split_into_chunks,
    with MIN_SEGMENT_S held at the module constant above since this sweep varies the clustering
    threshold, not segment length."""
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
    vad_model_path: Path,
    embedder: TitaNetEmbedder,
    similarity_threshold: float,
) -> list[tuple[str, float, float]]:
    detected, frames = compute_speech_frames(wav_path, vad_model_path)
    frame_size = frames.shape[1] if frames.size else 0
    intervals = speech_intervals(detected, frame_size or 1, SAMPLE_RATE.value)
    chunks = split_into_chunks(intervals)

    flat_audio = frames.reshape(-1)
    clusterer = OnlineClusterer(similarity_threshold=similarity_threshold, max_speakers=MAX_SPEAKERS)

    hypothesis = []
    for start_s, end_s in chunks:
        start_sample = int(round(start_s * SAMPLE_RATE.value))
        end_sample = int(round(end_s * SAMPLE_RATE.value))
        segment_audio = flat_audio[start_sample:end_sample]
        embedding = embedder.embed(segment_audio, SAMPLE_RATE.value)
        if embedding is None:
            continue
        speaker_idx = clusterer.assign(embedding)
        hypothesis.append((f"S{speaker_idx}", start_s, end_s))
    return hypothesis


def run_one(meeting: str, stream: str, similarity_threshold: float, embedder: TitaNetEmbedder) -> dict:
    wav_path = DATA_DIR / "audio" / f"{meeting}.{stream}.wav"
    vad_model_path = RESEARCH_DIR / "models" / "silero_vad.onnx"
    hypothesis = diarize(wav_path, vad_model_path, embedder, similarity_threshold)
    reference = reference_tuples(meeting)

    num_speakers_true = len({r[0] for r in reference})
    num_speakers_found = len({h[0] for h in hypothesis})
    row = {
        "num_speakers_true": num_speakers_true,
        "num_speakers_found": num_speakers_found,
        "excess_clusters": max(0, num_speakers_found - num_speakers_true),
        "num_segments": len(hypothesis),
    }
    for collar in COLLARS:
        der = simpleder.DER(reference, hypothesis, collar=collar) if hypothesis else 1.0
        row[f"der_collar_{collar}"] = der
    return row


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    embedder = TitaNetEmbedder()
    rows = []
    for similarity_threshold in SIMILARITY_THRESHOLD_VALUES:
        for meeting in MEETINGS:
            for stream in STREAMS:
                print(f"similarity_threshold={similarity_threshold} {meeting} {stream}...")
                r = run_one(meeting, stream, similarity_threshold, embedder)
                rows.append({"similarity_threshold": similarity_threshold, "meeting": meeting, "stream": stream, **r})

    csv_path = RESULTS_DIR / "clustering_threshold_sweep.csv"
    with csv_path.open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)
    print(f"wrote {csv_path}")

    summary_path = RESULTS_DIR / "clustering_threshold_sweep_summary.md"
    lines = [
        "# similarity_threshold sweep for candidate C (TitaNet), MIN_SEGMENT_S=0.3, max_speakers=8",
        "",
        "Generated by `research/scripts/sweep_clustering_threshold.py`, prompted by real usage",
        "feedback 2026-09-04 (two people's voices conflated into one slot at the shipped default",
        "0.4). Averaged across all (meeting, stream) files in MEETINGS/STREAMS -- max_speakers=8",
        "(not capped to the true count), so `excess_clusters` reflects over-fragmentation risk at",
        "each threshold, not just conflation risk.",
        "",
        "| similarity_threshold | avg DER (0.25s collar) | avg DER (0s collar) | avg found speakers | avg excess clusters |",
        "|---|---|---|---|---|",
    ]
    for similarity_threshold in SIMILARITY_THRESHOLD_VALUES:
        subset = [r for r in rows if r["similarity_threshold"] == similarity_threshold]
        n = len(subset)
        avg_der_25 = sum(r["der_collar_0.25"] for r in subset) / n
        avg_der_0 = sum(r["der_collar_0.0"] for r in subset) / n
        avg_found = sum(r["num_speakers_found"] for r in subset) / n
        avg_excess = sum(r["excess_clusters"] for r in subset) / n
        lines.append(
            f"| {similarity_threshold} | {avg_der_25:.3f} | {avg_der_0:.3f} | {avg_found:.1f} | {avg_excess:.1f} |"
        )
    summary_path.write_text("\n".join(lines) + "\n")
    print(f"wrote {summary_path}")


if __name__ == "__main__":
    main()
