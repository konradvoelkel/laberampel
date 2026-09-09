"""Is whole-session re-clustering still worth it after the embedding-model swap? (§30.9)

`DEVELOPMENT_PLAN.md` §29.4 W2 shipped periodic whole-session re-clustering because it fixed early
clustering mistakes that the incremental prior made permanent. That case was measured with
TitaNet-small embeddings. The 2026-09-09 swap to ERes2Net makes fewer of those early mistakes, so
the case has to be re-made rather than inherited -- and this script is how it was re-made, after an
on-device test (`DiarizationAccuracyTest`) failed by noticing re-clustering had become the worse of
the two paths on a real fixture.

It compares the two policies at several *elapsed-time windows*, not just at full session length,
because the app displays cumulative shares live: being right only after 40 minutes is not the same
product as being right after five. Per corpus, since the answer differs by group size -- which is
the whole finding.

Run:  PYTHONPATH=src .venv/bin/python scripts/compare_reclustering_windows.py [corpus ...]
"""

from __future__ import annotations

import argparse
import collections
import csv
import sys
from pathlib import Path

import numpy as np

RESEARCH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

import evaluate_session_reclustering as shipped  # noqa: E402

from laberampel_research.corpus_index import load_corpus  # noqa: E402
from laberampel_research.share_error import matched_share_error  # noqa: E402
from laberampel_research.speaker_embedding import DEFAULT_MODEL_PATH  # noqa: E402

CACHE_DIR = RESEARCH_DIR / "data" / "cache"
RESULTS_DIR = RESEARCH_DIR / "results"
WINDOWS_S = [75, 150, 300, 600]
MIN_DISPLAYED_S = 2.0
MIN_SEGMENTS = 8


def displayed_share_error(labels, chunks, reference) -> tuple[int, float]:
    """The app's view: hide slots under the display threshold, then identity-matched share error."""
    hypothesis = [(f"S{int(label)}", float(start), float(end)) for label, (start, end) in zip(labels, chunks)]
    durations: dict[str, float] = collections.defaultdict(float)
    for label, start, end in hypothesis:
        durations[label] += end - start
    displayed = {label for label, total in durations.items() if total >= MIN_DISPLAYED_S}
    shown = [segment for segment in hypothesis if segment[0] in displayed]
    if not shown:
        return 0, 1.0
    return len(displayed), matched_share_error(shown, reference)[0]


def cached_embeddings(corpus: str, session: str) -> tuple[np.ndarray, np.ndarray] | None:
    """Embeddings for the *current* model, from whichever cache holds them.

    `compare_embedding_models.py` writes per-model caches; `evaluate_external_corpora.py` writes
    one keyed by model name. Either is fine as long as it is the model the app now ships -- reading
    a stale TitaNet cache here would compare the new policy against the old model's vectors and
    quietly answer a different question.
    """
    for candidate in (
        CACHE_DIR / "embedding_models" / "3dspeaker_eres2net_en" / corpus / f"{session}.npz",
        CACHE_DIR / "external_embeddings" / DEFAULT_MODEL_PATH.stem / corpus / f"{session}.npz",
    ):
        if candidate.exists():
            stored = np.load(candidate)
            return stored["chunks"], stored["emb"]
    return None


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpora", nargs="*", default=None)
    args = parser.parse_args()
    names = args.corpora or ["aishell4", "icsi", "libricss"]

    rows = []
    for corpus in names:
        for session in load_corpus(corpus):
            cached = cached_embeddings(corpus, session.session)
            if cached is None:
                print(f"skip {corpus}/{session.session}: no cache for the current model")
                continue
            chunks, embeddings = cached
            full_reference = session.reference()
            for window in WINDOWS_S:
                mask = chunks[:, 1] <= window
                if mask.sum() < MIN_SEGMENTS or chunks[-1][1] < window * 0.9:
                    continue  # session shorter than this window: it would flatter the average
                reference = [
                    (label, float(start), float(min(end, window)))
                    for label, start, end in full_reference
                    if start < window and min(end, window) > start
                ]
                incremental_shown, incremental_error = displayed_share_error(
                    shipped.incremental_prior(embeddings[mask], session.num_speakers), chunks[mask], reference
                )
                labels, _ = shipped.periodic_reclustering(chunks[mask], embeddings[mask], session.num_speakers)
                reclustered_shown, reclustered_error = displayed_share_error(labels, chunks[mask], reference)
                rows.append(
                    {
                        "corpus": corpus,
                        "session": session.session,
                        "true_speakers": session.num_speakers,
                        "window_s": window,
                        "segments": int(mask.sum()),
                        "incremental_shown": incremental_shown,
                        "incremental_share_err": incremental_error,
                        "reclustered_shown": reclustered_shown,
                        "reclustered_share_err": reclustered_error,
                    }
                )
            print(f"  {corpus}/{session.session} done", flush=True)

    RESULTS_DIR.mkdir(exist_ok=True)
    with (RESULTS_DIR / "reclustering_windows.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)

    lines = [
        "# Whole-session re-clustering, after the ERes2Net swap (§30.9)",
        "",
        "Generated by `research/scripts/compare_reclustering_windows.py`. Mean per-speaker share",
        "error (pp) after the app's 2 s display filter, told the true speaker count, at each",
        "elapsed-time window -- because the app shows cumulative shares *while* a session runs.",
        "",
        "| corpus | window | sessions | segments | incremental | re-clustered |",
        "|---|---|---|---|---|---|",
    ]
    for corpus in names:
        for window in WINDOWS_S:
            subset = [r for r in rows if r["corpus"] == corpus and r["window_s"] == window]
            if not subset:
                continue
            avg = lambda key: sum(r[key] for r in subset) / len(subset)  # noqa: E731
            incremental = 100 * avg("incremental_share_err")
            reclustered = 100 * avg("reclustered_share_err")
            # Bold whichever actually won: bolding one column unconditionally is how a table starts
            # arguing for a conclusion instead of showing one.
            cells = (
                (f"**{incremental:.1f}**", f"{reclustered:.1f}")
                if incremental <= reclustered
                else (f"{incremental:.1f}", f"**{reclustered:.1f}**")
            )
            lines.append(f"| {corpus} | {window} s | {len(subset)} | {int(avg('segments'))} | {cells[0]} | {cells[1]} |")
    lines += [
        "",
        "Read it by group size, which is the finding: on the 5-7 speaker corpora the incremental",
        "prior wins at every window (AISHELL-4 by roughly a factor of two; ICSI from 150 s on, its",
        "first 75 s being the one exception), while on LibriCSS's eight-speaker sessions",
        "re-clustering wins from 150 s on. §29.4 W2's case for re-clustering",
        "was made with TitaNet embeddings and does not survive the model change at the group sizes",
        "this app targets, which is why `AudioCaptureService.RECLUSTER_WHOLE_SESSION` now defaults",
        "to false. The code and its tests stay: this is a default, not a deletion.",
        "",
        "Per-session numbers: `reclustering_windows.csv`.",
    ]
    (RESULTS_DIR / "reclustering_windows.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
