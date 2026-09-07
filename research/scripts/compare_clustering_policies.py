"""Run 2026-09-07 (DEVELOPMENT_PLAN.md §29.2): does *global* re-clustering of a session's
embeddings beat the shipped commit-instantly OnlineClusterer, on identical inputs?

Motivation: §27's analysis named pyannote's whole-recording clustering as "very likely the
single biggest driver" of the DER gap and assumed it wasn't adoptable in a live product. The
second half isn't actually true: the app only displays cumulative totals, so it could keep the
session's per-segment embeddings in RAM and periodically re-cluster everything so far, then
re-derive the totals -- retroactive relabelling is invisible to a user watching percentages.
Whether that would *help* is an empirical question, answered here before designing anything.

Same VAD, same chunking (split_into_chunks with the shipped constants), same TitaNet-small
embeddings for every policy; only the assignment step differs. Speaker count K is given to every
policy (the app's own contract, §9 decision 1). Embeddings are cached per file under
data/cache/ (gitignored) so re-running with new policies is instant.

Reports DER (0.25 s collar) and the identity-matched share error (share_error.py), the product
metric §1 asked for.
"""

from __future__ import annotations

import csv
from pathlib import Path

import numpy as np
import simpleder
from scipy.cluster.hierarchy import fcluster, linkage
from scipy.spatial.distance import pdist

from laberampel_research.clustering import OnlineClusterer
from laberampel_research.diarize_baseline import split_into_chunks
from laberampel_research.evaluate_diarization import STREAMS, reference_tuples
from laberampel_research.share_error import matched_share_error
from laberampel_research.titanet_embedding import TitaNetEmbedder
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals

RESEARCH_DIR = Path(__file__).resolve().parents[1]
DATA_DIR = RESEARCH_DIR / "data" / "ami"
CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "titanet_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"
MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]
SIMILARITY_THRESHOLD = 0.4  # the shipped default


def _unit(x: np.ndarray) -> np.ndarray:
    return x / np.linalg.norm(x, axis=1, keepdims=True)


def online(emb: np.ndarray, k: int) -> np.ndarray:
    c = OnlineClusterer(similarity_threshold=SIMILARITY_THRESHOLD, max_speakers=k)
    return np.array([c.assign(e) for e in emb])


def ahc(emb: np.ndarray, k: int, method: str) -> np.ndarray:
    if len(emb) <= k:
        return np.arange(len(emb))
    if method == "ward":  # Ward needs Euclidean; on unit vectors that's monotone in cosine
        z = linkage(pdist(_unit(emb), metric="euclidean"), method="ward")
    else:
        z = linkage(pdist(emb, metric="cosine"), method=method)
    return fcluster(z, t=k, criterion="maxclust") - 1


def spherical_kmeans(emb: np.ndarray, k: int, n_init: int = 10, iters: int = 50, seed: int = 0) -> np.ndarray:
    x = _unit(emb)
    rng = np.random.default_rng(seed)
    best, best_score = None, -np.inf
    for _ in range(n_init):
        centroids = x[rng.choice(len(x), k, replace=False)]
        for _ in range(iters):
            labels = np.argmax(x @ centroids.T, axis=1)
            updated = np.array([x[labels == j].mean(0) if np.any(labels == j) else centroids[j] for j in range(k)])
            updated = _unit(updated)
            if np.allclose(updated, centroids):
                break
            centroids = updated
        score = (x * centroids[labels]).sum()
        if score > best_score:
            best, best_score = labels, score
    return best


POLICIES = {
    "online (shipped)": online,
    "ahc average": lambda e, k: ahc(e, k, "average"),
    "ahc complete": lambda e, k: ahc(e, k, "complete"),
    "ward (unit vectors)": lambda e, k: ahc(e, k, "ward"),
    "spherical k-means": spherical_kmeans,
}


def embeddings_for(meeting: str, stream: str, embedder: TitaNetEmbedder) -> tuple[np.ndarray, np.ndarray]:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    cache = CACHE_DIR / f"{meeting}.{stream}.npz"
    if cache.exists():
        z = np.load(cache)
        return z["chunks"], z["emb"]
    detected, frames = compute_speech_frames(DATA_DIR / "audio" / f"{meeting}.{stream}.wav", RESEARCH_DIR / "models" / "silero_vad.onnx")
    intervals = speech_intervals(detected, frames.shape[1], SAMPLE_RATE.value)
    flat = frames.reshape(-1)
    chunks, embs = [], []
    for start_s, end_s in split_into_chunks(intervals):
        audio = flat[int(round(start_s * SAMPLE_RATE.value)) : int(round(end_s * SAMPLE_RATE.value))]
        emb = embedder.embed(audio, SAMPLE_RATE.value)
        if emb is not None:
            chunks.append((start_s, end_s))
            embs.append(emb)
    chunks_arr, emb_arr = np.array(chunks), np.array(embs)
    np.savez(cache, chunks=chunks_arr, emb=emb_arr)
    return chunks_arr, emb_arr


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    embedder = TitaNetEmbedder()
    rows = []
    for meeting in MEETINGS:
        reference = reference_tuples(meeting)
        k = len({r[0] for r in reference})
        for stream in STREAMS:
            chunks, emb = embeddings_for(meeting, stream, embedder)
            for name, policy in POLICIES.items():
                labels = policy(emb, k)
                hypothesis = [(f"S{int(l)}", float(s), float(e)) for l, (s, e) in zip(labels, chunks)]
                mean_err, worst_err = matched_share_error(hypothesis, reference)
                rows.append(
                    {
                        "policy": name,
                        "meeting": meeting,
                        "stream": stream,
                        "num_segments": len(emb),
                        "k": k,
                        "der_collar_0.25": simpleder.DER(reference, hypothesis, collar=0.25),
                        "share_err_mean": mean_err,
                        "share_err_worst": worst_err,
                    }
                )
            print(f"{meeting} {stream} done", flush=True)

    csv_path = RESULTS_DIR / "clustering_policy_global_vs_online.csv"
    with csv_path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    def avg(policy: str, key: str, stream: str | None = None) -> float:
        sub = [r for r in rows if r["policy"] == policy and (stream is None or r["stream"] == stream)]
        return sum(r[key] for r in sub) / len(sub)

    lines = [
        "# Global re-clustering vs. the shipped online clusterer (TitaNet-small, K given)",
        "",
        "Generated by `research/scripts/compare_clustering_policies.py` (2026-09-07, DEVELOPMENT_PLAN.md",
        "§29.2). Same VAD, chunking (0.3-2.0 s), and embeddings for every row; only the assignment",
        "policy differs. K = true speaker count (4 for every AMI meeting). 9 meetings x 2 streams.",
        "Share error = identity-matched per-speaker share error (`share_error.py`), in percentage",
        "points; 'worst' is the single worst speaker. Mix-Headset ~ close-talk; Array1-01 ~ a table",
        "mic, the condition closest to a phone on a table.",
        "",
        "| policy | DER all | share mean pp | share worst pp | DER headset | share mean headset | DER table mic | share mean table mic |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for name in POLICIES:
        lines.append(
            f"| {name} | {avg(name, 'der_collar_0.25'):.3f} | {100*avg(name, 'share_err_mean'):.1f} | "
            f"{100*avg(name, 'share_err_worst'):.1f} | {avg(name, 'der_collar_0.25', 'Mix-Headset'):.3f} | "
            f"{100*avg(name, 'share_err_mean', 'Mix-Headset'):.1f} | {avg(name, 'der_collar_0.25', 'Array1-01'):.3f} | "
            f"{100*avg(name, 'share_err_mean', 'Array1-01'):.1f} |"
        )
    (RESULTS_DIR / "clustering_policy_global_vs_online.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
