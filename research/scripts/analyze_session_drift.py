"""Does per-speaker share error grow as a session runs on? (DEVELOPMENT_PLAN.md §30.5's outlier.)

§30.5 flagged ICSI's `Bns002` -- 11.5 pp mean share error where the other five ICSI meetings score
0.8-2.8 pp -- and noted that it is also by far the longest session in the whole set, at 102
minutes. Long-session degradation was offered there as a *hypothesis*, explicitly not a finding,
because one session is not evidence. This script is the check, and it matters beyond one outlier:
§29.4 W4 wants a 45-minute instrumented field run, and §29.3's accuracy target is stated "after 10
minutes". If accuracy decays with elapsed time, both of those need rethinking.

What it measures: the number the UI actually shows at time T is the *cumulative* share of talk
time so far, so the reference is truncated to [0, T] and the hypothesis is what the clusterer
would have committed to by then. Two policies, for the same reason `evaluate_external_corpora.py`
reports both -- the incremental prior is a single streaming pass, so it can be checkpointed
cheaply and densely; the shipped re-clustering pass is re-run from scratch at each (coarser)
checkpoint, because that is genuinely what the app does every 10 s.

Run:  PYTHONPATH=src .venv/bin/python scripts/analyze_session_drift.py [corpus ...]
"""

from __future__ import annotations

import argparse
import csv
import os
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np

RESEARCH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

import evaluate_session_reclustering as shipped  # noqa: E402

from laberampel_research.corpus_index import load_corpus  # noqa: E402

CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "external_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"
INCREMENTAL_CHECKPOINT_S = 300.0  # every 5 minutes
RECLUSTER_CHECKPOINT_S = 900.0  # every 15, since each one re-clusters everything so far


def truncate(reference: list[tuple[str, float, float]], end_s: float) -> list[tuple[str, float, float]]:
    """Ground truth as it stood at time `end_s`: segments clipped, not dropped, so a turn that
    straddles the checkpoint still contributes the part that had happened."""
    clipped = [(label, start, min(end, end_s)) for label, start, end in reference if start < end_s]
    return [segment for segment in clipped if segment[2] > segment[1]]


def _run_session(session) -> list[dict]:
    cache = CACHE_DIR / session.corpus / f"{session.session}.npz"
    stored = np.load(cache)
    chunks, embeddings = stored["chunks"], stored["emb"]
    reference = session.reference()
    duration = session.duration_s

    rows = []
    incremental_labels = shipped.incremental_prior(embeddings, session.num_speakers)
    checkpoint = INCREMENTAL_CHECKPOINT_S
    while checkpoint < duration + INCREMENTAL_CHECKPOINT_S:
        upto = chunks[:, 1] <= checkpoint
        if upto.sum() >= 3:
            rows.append(
                {
                    "corpus": session.corpus,
                    "session": session.session,
                    "true_speakers": session.num_speakers,
                    "policy": "incremental, told the true count",
                    "elapsed_min": round(min(checkpoint, duration) / 60, 1),
                    **shipped.score(incremental_labels[upto], chunks[upto], truncate(reference, checkpoint)),
                }
            )
        checkpoint += INCREMENTAL_CHECKPOINT_S

    checkpoint = RECLUSTER_CHECKPOINT_S
    while checkpoint < duration + RECLUSTER_CHECKPOINT_S:
        upto = chunks[:, 1] <= checkpoint
        if upto.sum() >= 3:
            labels, _ = shipped.periodic_reclustering(chunks[upto], embeddings[upto], session.num_speakers)
            rows.append(
                {
                    "corpus": session.corpus,
                    "session": session.session,
                    "true_speakers": session.num_speakers,
                    "policy": "shipped (re-clustered), told the true count",
                    "elapsed_min": round(min(checkpoint, duration) / 60, 1),
                    **shipped.score(labels, chunks[upto], truncate(reference, checkpoint)),
                }
            )
        checkpoint += RECLUSTER_CHECKPOINT_S

    print(f"  {session.corpus}/{session.session} done", flush=True)
    return rows


def trend(rows: list[dict], policy: str, every_s: float) -> list[str]:
    """Share error against elapsed time, per session, at the policy's *own* checkpoints.

    An earlier version of this table forced both policies onto one set of column headings, which
    silently printed the same 15-minute re-clustering measurement under both a "10 min" and a
    "20 min" column -- two columns, one number, and a reader would reasonably assume otherwise.
    Each policy now gets the columns it actually has.
    """
    buckets = [int(every_s / 60 * n) for n in range(1, 9)]
    lines = [
        "",
        f"### {policy}",
        "",
        f"Mean per-speaker share error (pp), measured every {int(every_s / 60)} minutes of elapsed",
        "session time. `--` means the session had already ended.",
        "",
        "| session | true | " + " | ".join(f"{b} min" for b in buckets) + " |",
        "|---" * (len(buckets) + 2) + "|",
    ]
    for session in dict.fromkeys(r["session"] for r in rows):
        per_session = [r for r in rows if r["session"] == session and r["policy"] == policy]
        if not per_session:
            continue
        cells = []
        for bucket in buckets:
            match = [r for r in per_session if abs(r["elapsed_min"] - bucket) <= every_s / 120]
            cells.append(f"{100 * match[0]['share_err_mean']:.1f}" if match else "--")
        lines.append(f"| {session} | {per_session[0]['true_speakers']} | " + " | ".join(cells) + " |")
    return lines


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpora", nargs="*", default=None)
    parser.add_argument("--from-csv", action="store_true", help="re-render the tables from the last run's CSV")
    parser.add_argument("--workers", type=int, default=max(1, min(8, (os.cpu_count() or 2) // 2)))
    args = parser.parse_args()

    names = args.corpora or ["icsi", "aishell4"]

    if args.from_csv:
        # Re-render the tables from a previous run's rows: the measurement is expensive and the
        # presentation of it is not, so a presentation bug should not cost hours to fix.
        with (RESULTS_DIR / "session_drift.csv").open() as handle:
            rows = [
                {**row, "elapsed_min": float(row["elapsed_min"]), "share_err_mean": float(row["share_err_mean"])}
                for row in csv.DictReader(handle)
            ]
        write_report(rows)
        return

    sessions = [session for name in names for session in load_corpus(name)]
    print(f"{len(sessions)} sessions", flush=True)

    rows: list[dict] = []
    os.environ.setdefault("OMP_NUM_THREADS", "1")
    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        for result in pool.map(_run_session, sessions):
            rows.extend(result)
    rows.sort(key=lambda r: (r["corpus"], r["session"], r["policy"], r["elapsed_min"]))

    RESULTS_DIR.mkdir(exist_ok=True)
    with (RESULTS_DIR / "session_drift.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)
    write_report(rows)


def write_report(rows: list[dict]) -> None:
    lines = [
        "# Does accuracy decay over a long session?",
        "",
        "Generated by `research/scripts/analyze_session_drift.py` (DEVELOPMENT_PLAN.md §30.5's",
        "outlier check). Scored the way the UI displays it: cumulative shares at time T against",
        "ground truth truncated to [0, T], after the app's 2 s display filter.",
        *trend(rows, "incremental, told the true count", INCREMENTAL_CHECKPOINT_S),
        *trend(rows, "shipped (re-clustered), told the true count", RECLUSTER_CHECKPOINT_S),
        "",
        "Per-checkpoint numbers, including worst-speaker error and DER: `session_drift.csv`.",
    ]
    (RESULTS_DIR / "session_drift.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
