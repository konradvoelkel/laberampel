"""Ad-hoc follow-up to real usage feedback (2026-09-04): the owner reported two people's voices
conflated into one, and separately, short noise blips getting tracked as spurious extra speakers
that then never accumulate real time but still show up in the UI.

The second symptom is a known failure mode of neural speaker embeddings fed too little audio: a
sub-second blip produces a noisy, low-information embedding that doesn't cleanly match anyone,
so OnlineClusterer creates a new cluster for it. `SegmentAccumulator.MIN_SEGMENT_S` (the shipped
Kotlin app's minimum segment length before a segment is even handed to the embedder) is 0.3s --
but that number was carried over unchanged from candidate B's MFCC-based chunking (`diarize_baseline.py`,
"too short for a stable MFCC estimate"), then deliberately reused as-is for candidate C
(`diarize_embedding.py`) for a fair B-vs-C comparison, not because 0.3s was independently
validated as right for TitaNet specifically. This script actually checks that, rather than
assuming 0.3s carries over cleanly to a neural embedding, or guessing a "better" number.

Sweeps MIN_SEGMENT_S at the app's real default similarity_threshold=0.4, scoring DER and,
separately, how many found-speaker clusters show up per file (a proxy for the "phantom speaker"
symptom -- a file with 4 true speakers but 6+ found clusters likely has some of those extras being
short-lived noise/mis-clustered slivers, since MAX_SPEAKERS_VALUES already caps discovery at the
true count in evaluate_known_speaker_count.py's setup, but this sweep intentionally does NOT cap
it, so over-fragmentation is visible rather than hidden by the cap).
"""

from __future__ import annotations

import csv
from pathlib import Path

import simpleder

from laberampel_research.clustering import OnlineClusterer
from laberampel_research.evaluate_diarization import MEETINGS, STREAMS, reference_tuples
from laberampel_research.titanet_embedding import TitaNetEmbedder
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals

RESEARCH_DIR = Path(__file__).resolve().parents[1]
DATA_DIR = RESEARCH_DIR / "data" / "ami"
RESULTS_DIR = RESEARCH_DIR / "results"

SIMILARITY_THRESHOLD = 0.4  # the app's actual shipped default (OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD)
MAX_SPEAKERS = 8  # the app's own stepper cap -- deliberately NOT capped to the true count here,
# so over-fragmentation from short/noisy segments is visible rather than hidden
MAX_SEGMENT_S = 2.0
SEGMENT_TARGET_S = 1.5
MIN_SEGMENT_S_VALUES = [0.3, 0.5, 0.8, 1.0, 1.3]
COLLARS = [0.25, 0.0]


def split_into_chunks(intervals: list[tuple[float, float]], min_segment_s: float) -> list[tuple[float, float]]:
    """Same shape as diarize_baseline.split_into_chunks, parameterized on MIN_SEGMENT_S instead of
    reading it as a fixed module-level constant, so this sweep doesn't have to monkeypatch or
    duplicate-and-drift the shared module."""
    chunks = []
    for start, end in intervals:
        duration = end - start
        if duration <= MAX_SEGMENT_S:
            if duration >= min_segment_s:
                chunks.append((start, end))
            continue
        n_chunks = max(1, round(duration / SEGMENT_TARGET_S))
        chunk_len = duration / n_chunks
        for i in range(n_chunks):
            c_start = start + i * chunk_len
            c_end = start + (i + 1) * chunk_len
            if c_end - c_start >= min_segment_s:
                chunks.append((c_start, c_end))
    return chunks


def diarize(wav_path: Path, vad_model_path: Path, embedder: TitaNetEmbedder, min_segment_s: float) -> list[tuple[str, float, float]]:
    detected, frames = compute_speech_frames(wav_path, vad_model_path)
    frame_size = frames.shape[1] if frames.size else 0
    intervals = speech_intervals(detected, frame_size or 1, SAMPLE_RATE.value)
    chunks = split_into_chunks(intervals, min_segment_s)

    flat_audio = frames.reshape(-1)
    clusterer = OnlineClusterer(similarity_threshold=SIMILARITY_THRESHOLD, max_speakers=MAX_SPEAKERS)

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


def run_one(meeting: str, stream: str, min_segment_s: float, embedder: TitaNetEmbedder) -> dict:
    wav_path = DATA_DIR / "audio" / f"{meeting}.{stream}.wav"
    vad_model_path = RESEARCH_DIR / "models" / "silero_vad.onnx"
    hypothesis = diarize(wav_path, vad_model_path, embedder, min_segment_s)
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
    for min_segment_s in MIN_SEGMENT_S_VALUES:
        for meeting in MEETINGS:
            for stream in STREAMS:
                print(f"min_segment_s={min_segment_s} {meeting} {stream}...")
                r = run_one(meeting, stream, min_segment_s, embedder)
                rows.append({"min_segment_s": min_segment_s, "meeting": meeting, "stream": stream, **r})

    csv_path = RESULTS_DIR / "min_segment_s_sweep.csv"
    with csv_path.open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)
    print(f"wrote {csv_path}")

    # Summary averaged across all 6 (meeting, stream) files per min_segment_s value.
    summary_path = RESULTS_DIR / "min_segment_s_sweep_summary.md"
    lines = [
        "# MIN_SEGMENT_S sweep for candidate C (TitaNet), similarity_threshold=0.4, max_speakers=8",
        "",
        "Generated by `research/scripts/sweep_min_segment_s.py`, prompted by real usage feedback",
        "2026-09-04 (short noise blips tracked as spurious extra speakers). Averaged across all 6",
        "(meeting, stream) AMI pilot files -- max_speakers=8 (not capped to the true count of 4),",
        "so `excess_clusters` shows over-fragmentation that a tighter cap would otherwise hide.",
        "",
        "| min_segment_s | avg DER (0.25s collar) | avg DER (0s collar) | avg found speakers | avg excess clusters |",
        "|---|---|---|---|---|",
    ]
    for min_segment_s in MIN_SEGMENT_S_VALUES:
        subset = [r for r in rows if r["min_segment_s"] == min_segment_s]
        n = len(subset)
        avg_der_25 = sum(r["der_collar_0.25"] for r in subset) / n
        avg_der_0 = sum(r["der_collar_0.0"] for r in subset) / n
        avg_found = sum(r["num_speakers_found"] for r in subset) / n
        avg_excess = sum(r["excess_clusters"] for r in subset) / n
        lines.append(
            f"| {min_segment_s} | {avg_der_25:.3f} | {avg_der_0:.3f} | {avg_found:.1f} | {avg_excess:.1f} |"
        )
    summary_path.write_text("\n".join(lines) + "\n")
    print(f"wrote {summary_path}")


if __name__ == "__main__":
    main()
