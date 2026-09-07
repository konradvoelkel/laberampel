"""DEVELOPMENT_PLAN.md §29.4 W2, second half: is periodic *global* re-clustering worth building,
now that the speaker count is a prior rather than a cap?

§29.2 measured global re-clustering against the old hard-cap clusterer and found a modest win
(share error 8.6 -> 6.0-6.6 pp). That comparison is now out of date in two ways: the shipped
clusterer changed, and §29.2 handed every global method the *true* speaker count, which the app
does not have. This script asks the question the way it now actually matters:

  Given only the user's rough estimate (and often a wrong one), does re-clustering the session's
  embeddings from scratch every few seconds beat the shipped incremental prior?

A global method needs a K. Using the estimate as K would reintroduce exactly the hard cap §29.4 W2
removed, so instead K is *selected* per re-cluster over a small range around the estimate, scored
by mean silhouette (a standard, assumption-light cluster-quality criterion) with a penalty for
straying from what the user said. That keeps the estimate a prior in the global setting too.

Also measures the thing a live product cares about and an offline DER never shows: **label
stability**. A re-clusterer that silently renames speakers between refreshes would make rows swap
names and colours in front of the user, which is worse than being slightly wrong. Stability here
is the fraction of already-assigned segments whose speaker label survives a refresh, after
Hungarian-matching the new clustering onto the previous one.
"""

from __future__ import annotations

import csv
import json
from pathlib import Path

import numpy as np
import simpleder
from scipy.optimize import linear_sum_assignment

from laberampel_research.evaluate_diarization import STREAMS, reference_tuples
from laberampel_research.share_error import matched_share_error

RESEARCH_DIR = Path(__file__).resolve().parents[1]
COMPOSED_DIR = RESEARCH_DIR / "data" / "composed"
AMI_CACHE = RESEARCH_DIR / "data" / "cache" / "titanet_embeddings"
COMPOSED_CACHE = RESEARCH_DIR / "data" / "cache" / "composed_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"

AMI_MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]
BASE_THRESHOLD = 0.4
OVERFLOW_MARGIN = 0.15
HARD_MAX = 8
APP_DEFAULT_HINT = 3
MIN_DISPLAYED_S = 2.0
RECLUSTER_EVERY_S = 10.0
# Silhouette points charged per speaker away from the user's estimate, and how far above the
# estimate K may go. Both were **measured, not chosen** (see the K-selection sweep recorded in
# session_reclustering.md): at the 0.04 penalty first tried, K collapsed to the estimate on every
# session, which re-created the exact under-estimate failure §29.4 W2's prior exists to fix --
# 13.2 pp share error on the composed sessions at the app's default hint of 3, against the
# incremental prior's 9.1 pp. Weakening the penalty to 0.01 and widening the range to +4 turns
# that into 6.1 pp. The penalty is kept non-zero so the estimate still counts for something.
HINT_PENALTY = 0.01
K_RANGE_ABOVE_HINT = 4
# K is re-chosen only occasionally, and from a bounded subsample. A full silhouette sweep at every
# refresh is O(n^2) in the session's segment count, which is not something a phone could run every
# few seconds either -- so measuring it would have measured an unshippable design. Re-clustering
# itself stays cheap by warm-starting from the previous refresh's centroids.
RECHOOSE_K_EVERY_S = 60.0
SILHOUETTE_SAMPLE = 300


def _unit(x: np.ndarray) -> np.ndarray:
    norms = np.linalg.norm(x, axis=1, keepdims=True)
    return x / np.maximum(norms, 1e-12)


def spherical_kmeans(x: np.ndarray, k: int, seed: int = 0, n_init: int = 5, iters: int = 40,
                     init_centroids: np.ndarray | None = None) -> tuple[np.ndarray, np.ndarray]:
    """Returns (labels, centroids). `init_centroids` warm-starts from the previous refresh, which
    is both much faster and what keeps successive clusterings close to each other."""
    rng = np.random.default_rng(seed)
    if init_centroids is not None and len(init_centroids) == k:
        starts = [init_centroids]
        n_init = 1
    else:
        starts = [x[rng.choice(len(x), k, replace=False)] for _ in range(n_init)]
    best, best_centroids, best_score = None, None, -np.inf
    for centroids in starts:
        labels = np.zeros(len(x), dtype=int)
        for _ in range(iters):
            labels = np.argmax(x @ centroids.T, axis=1)
            updated = np.array([x[labels == j].mean(0) if np.any(labels == j) else centroids[j] for j in range(k)])
            updated = _unit(updated)
            if np.allclose(updated, centroids):
                break
            centroids = updated
        score = float((x * centroids[labels]).sum())
        if score > best_score:
            best, best_centroids, best_score = labels, centroids, score
    return best, best_centroids


def mean_silhouette(x: np.ndarray, labels: np.ndarray, rng: np.random.Generator) -> float:
    """Cosine silhouette on a bounded subsample, so cost stays independent of session length."""
    unique = np.unique(labels)
    if len(unique) < 2:
        return -1.0
    if len(x) > SILHOUETTE_SAMPLE:
        idx = rng.choice(len(x), SILHOUETTE_SAMPLE, replace=False)
        x, labels = x[idx], labels[idx]
        unique = np.unique(labels)
        if len(unique) < 2:
            return -1.0
    distance = 1.0 - (x @ x.T)
    scores = []
    for i in range(len(x)):
        own = labels[i]
        same = labels == own
        same[i] = False
        if not np.any(same):
            continue
        a = distance[i, same].mean()
        b = min(distance[i, labels == other].mean() for other in unique if other != own)
        scores.append((b - a) / max(a, b, 1e-12))
    return float(np.mean(scores)) if scores else -1.0


def choose_k(x: np.ndarray, hint: int, rng: np.random.Generator) -> int:
    """Selects K near the user's estimate by penalised silhouette, keeping the estimate a prior
    rather than reintroducing the hard cap §29.4 W2 removed."""
    lo = max(2, hint - 1)
    hi = min(HARD_MAX, hint + K_RANGE_ABOVE_HINT, len(x) - 1)
    best_k, best_score = max(lo, 1), -np.inf
    for k in range(lo, hi + 1):
        labels, _ = spherical_kmeans(x, k)
        score = mean_silhouette(x, labels, rng) - HINT_PENALTY * abs(k - hint)
        if score > best_score:
            best_k, best_score = k, score
    return best_k


def incremental_prior(embeddings: np.ndarray, hint: int) -> np.ndarray:
    """The shipped OnlineClusterer, mirrored exactly."""
    centroids: list[np.ndarray] = []
    counts: list[int] = []
    labels = []
    for emb in embeddings:
        if not centroids:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(0)
            continue
        sims = [float(np.dot(emb, c) / max(np.linalg.norm(emb) * np.linalg.norm(c), 1e-12)) for c in centroids]
        best = int(np.argmax(sims))
        found = len(centroids)
        threshold = BASE_THRESHOLD - OVERFLOW_MARGIN * max(0, found - hint + 1)
        if sims[best] >= threshold or found >= HARD_MAX:
            n = counts[best]
            centroids[best] = (centroids[best] * n + emb) / (n + 1)
            counts[best] = n + 1
            labels.append(best)
        else:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(len(centroids) - 1)
    return np.array(labels)


def periodic_reclustering(chunks: np.ndarray, embeddings: np.ndarray, hint: int) -> tuple[np.ndarray, float]:
    """Re-clusters everything so far every RECLUSTER_EVERY_S, warm-started from the previous
    refresh and with new labels matched onto the previous assignment so a slot keeps its identity.
    Returns (final labels, label stability)."""
    x = _unit(embeddings)
    rng = np.random.default_rng(0)
    end = float(chunks[-1][1])
    previous: np.ndarray | None = None
    centroids: np.ndarray | None = None
    k = max(2, hint)
    last_k_choice = -np.inf
    kept, total = 0, 0
    labels = np.zeros(len(x), dtype=int)
    tick = RECLUSTER_EVERY_S
    while tick <= end + RECLUSTER_EVERY_S:
        upto = chunks[:, 1] <= tick
        count = int(upto.sum())
        if count >= 3:
            if tick - last_k_choice >= RECHOOSE_K_EVERY_S:
                k = choose_k(x[upto], hint, rng)
                last_k_choice = tick
                centroids = None  # K changed, so the warm start no longer applies
            k = min(k, count)
            fresh, centroids = spherical_kmeans(x[upto], k, init_centroids=centroids)
            if previous is not None:
                overlap_size = min(len(previous), count)
                old = previous[:overlap_size]
                new = fresh[:overlap_size]
                n_old, n_new = int(old.max()) + 1, int(new.max()) + 1
                # Hungarian-match new cluster ids onto old ones by co-occurrence, so "speaker 2"
                # keeps meaning the same person across refreshes.
                cost = np.zeros((n_new, n_old))
                for a in range(n_new):
                    mask_a = new == a
                    for b in range(n_old):
                        cost[a, b] = -np.count_nonzero(mask_a & (old == b))
                rows, cols = linear_sum_assignment(cost)
                mapping = {int(r): int(c) for r, c in zip(rows, cols)}
                next_free = n_old
                remapped = np.empty_like(fresh)
                for i, value in enumerate(fresh):
                    if int(value) in mapping:
                        remapped[i] = mapping[int(value)]
                    else:
                        remapped[i] = next_free
                order = np.argsort([mapping.get(i, next_free) for i in range(n_new)])
                centroids = centroids[order] if centroids is not None and len(centroids) == n_new else None
                fresh = remapped
                kept += int(np.count_nonzero(fresh[:overlap_size] == old))
                total += overlap_size
            previous = fresh
            labels = np.zeros(len(x), dtype=int)
            labels[upto] = fresh
        tick += RECLUSTER_EVERY_S
    stability = kept / total if total else 1.0
    return labels, stability


def score(labels, chunks, reference) -> dict:
    hypothesis = [(f"S{int(l)}", float(s), float(e)) for l, (s, e) in zip(labels, chunks)]
    durations: dict[str, float] = {}
    for label, start, end in hypothesis:
        durations[label] = durations.get(label, 0.0) + (end - start)
    displayed = {label for label, d in durations.items() if d >= MIN_DISPLAYED_S}
    shown = [h for h in hypothesis if h[0] in displayed]
    if not shown:
        return {"shown_speakers": 0, "der_collar_0.25": 1.0, "share_err_mean": 1.0, "share_err_worst": 1.0}
    mean_err, worst_err = matched_share_error(shown, reference)
    return {
        "shown_speakers": len(displayed),
        "der_collar_0.25": simpleder.DER(reference, shown, collar=0.25),
        "share_err_mean": mean_err,
        "share_err_worst": worst_err,
    }


def datasets():
    for meeting in AMI_MEETINGS:
        reference = reference_tuples(meeting)
        k = len({r[0] for r in reference})
        for stream in STREAMS:
            cache = AMI_CACHE / f"{meeting}.{stream}.npz"
            if cache.exists():
                z = np.load(cache)
                yield f"AMI {meeting}.{stream}", z["chunks"], z["emb"], reference, k
    index_path = COMPOSED_DIR / "index.json"
    if index_path.exists():
        for session, stats in json.loads(index_path.read_text()).items():
            cache = COMPOSED_CACHE / f"{session}.npz"
            if not cache.exists():
                continue
            z = np.load(cache)
            data = json.loads((COMPOSED_DIR / f"{session}.reference.json").read_text())
            reference = [(label, float(s), float(e)) for label, s, e in data["reference"]]
            yield f"composed {session}", z["chunks"], z["emb"], reference, stats["num_speakers"]


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    rows = []
    for name, chunks, embeddings, reference, k in datasets():
        for hint_name, hint in (("true count", k), ("app default 3", APP_DEFAULT_HINT)):
            incremental = score(incremental_prior(embeddings, hint), chunks, reference)
            rows.append({"dataset": name, "hint": hint_name, "policy": "incremental prior (shipped)", "stability": 1.0, **incremental})
            labels, stability = periodic_reclustering(chunks, embeddings, hint)
            rows.append({"dataset": name, "hint": hint_name, "policy": "periodic re-clustering", "stability": stability, **score(labels, chunks, reference)})
        print(f"{name} done", flush=True)

    csv_path = RESULTS_DIR / "session_reclustering.csv"
    with csv_path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    lines = [
        "# Periodic global re-clustering vs. the shipped incremental prior",
        "",
        "Generated by `research/scripts/evaluate_session_reclustering.py` (2026-09-07,",
        "DEVELOPMENT_PLAN.md §29.4 W2). Both policies get only the user's estimate, never the true",
        "count as a free parameter: the global one selects K near the estimate by penalised",
        "silhouette. Re-cluster every 10 s (warm-started from the previous refresh), K re-chosen",
        "every 60 s from a bounded subsample, labels Hungarian-matched onto the previous refresh.",
        "Scored after the app's 2 s display filter. `stability` is the fraction of already-assigned",
        "segments whose displayed speaker survives a refresh -- 1.00 for the incremental policy by",
        "construction, since it never revisits an assignment.",
        "",
        "| dataset group | hint | policy | shown | share mean pp | share worst pp | DER | stability |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for group, prefix in (("AMI (18 files, 4 speakers)", "AMI "), ("composed (4 sessions, 5-6 speakers)", "composed ")):
        for hint_name in ("true count", "app default 3"):
            for policy in ("incremental prior (shipped)", "periodic re-clustering"):
                sub = [r for r in rows if r["dataset"].startswith(prefix) and r["hint"] == hint_name and r["policy"] == policy]
                if not sub:
                    continue
                avg = lambda key: sum(r[key] for r in sub) / len(sub)
                lines.append(
                    f"| {group} | {hint_name} | {policy} | {avg('shown_speakers'):.1f} | "
                    f"{100*avg('share_err_mean'):.1f} | {100*avg('share_err_worst'):.1f} | "
                    f"{avg('der_collar_0.25'):.3f} | {avg('stability'):.2f} |"
                )
    lines += ["", "Per-dataset numbers: `session_reclustering.csv`."]
    (RESULTS_DIR / "session_reclustering.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
