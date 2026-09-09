"""DEVELOPMENT_PLAN.md §30: run the shipped pipeline over the newly-fetched corpora, one yardstick.

Every number this project has published came from AMI plus four sessions composed out of AMI. This
script scores the same shipped configuration on data AMI cannot provide: real 5-7 person meetings
(ICSI), a real device-on-the-table array with 5-7 people (AISHELL-4), and a real room's far-field
acoustics with exactly-known labels (LibriCSS). Any corpus with a `data/<name>/index.json` is
scored the same way, so adding a fourth costs a fetcher and nothing here.

Policies, mirroring what actually ships (`evaluate_session_reclustering.py` is imported rather than
re-implemented, so there is one copy of the shipped behaviour in the harness, not three):

  * `shipped, told the true count`  -- OnlineClusterer's prior + periodic global re-clustering,
    given the real number of people. The optimistic case.
  * `shipped, left at the app default of 3` -- the same with the stepper untouched. The realistic
    case, and the one §29.7 showed matters most.
  * `incremental only, default of 3` -- the prior without re-clustering, to keep the two halves of
    §29.4 W2 separable on new data.
  * `pyannote segmentation, offline (ceiling)` -- only with `--ceiling`, since it is by far the
    slowest and its gate is already recorded as "not yet" (§29.7).

Scoring is the user's view, exactly as in `evaluate_composed_sessions.py`: the app's 2 s display
filter first, then identity-matched per-speaker share error, plus DER for continuity.

Run:  PYTHONPATH=src .venv/bin/python scripts/evaluate_external_corpora.py [--ceiling] [corpus ...]
"""

from __future__ import annotations

import argparse
import csv
import os
import sys
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np

RESEARCH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

from evaluate_session_reclustering import incremental_prior, periodic_reclustering, score  # noqa: E402

from laberampel_research.corpus_index import CorpusSession, available_corpora, load_corpus  # noqa: E402
from laberampel_research.diarize_baseline import split_into_chunks  # noqa: E402
from laberampel_research.speaker_embedding import DEFAULT_MODEL_PATH, SpeakerEmbedder  # noqa: E402
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals  # noqa: E402

CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "external_embeddings"
MODELS_DIR = RESEARCH_DIR / "models"
RESULTS_DIR = RESEARCH_DIR / "results"
APP_DEFAULT_HINT = 3  # AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS


def embeddings_for(session: CorpusSession) -> tuple[np.ndarray, np.ndarray]:
    """VAD -> segment -> embedding, cached per session; the app's own front end, unchanged.

    The cache path includes the model name: embeddings from two models are not comparable, so a
    flat cache would silently serve the previous model's vectors after a swap and every number
    downstream would be quietly wrong (DEVELOPMENT_PLAN.md §30.9).
    """
    cache = CACHE_DIR / DEFAULT_MODEL_PATH.stem / session.corpus / f"{session.session}.npz"
    if cache.exists():
        stored = np.load(cache)
        return stored["chunks"], stored["emb"]
    cache.parent.mkdir(parents=True, exist_ok=True)

    started = time.monotonic()
    detected, frames = compute_speech_frames(session.wav, MODELS_DIR / "silero_vad.onnx")
    intervals = speech_intervals(detected, frames.shape[1], SAMPLE_RATE.value)
    flat = frames.reshape(-1)
    embedder = SpeakerEmbedder()
    chunks, embs = [], []
    for start_s, end_s in split_into_chunks(intervals):
        audio = flat[int(round(start_s * SAMPLE_RATE.value)) : int(round(end_s * SAMPLE_RATE.value))]
        emb = embedder.embed(audio, SAMPLE_RATE.value)
        if emb is not None:
            chunks.append((start_s, end_s))
            embs.append(emb)
    chunks_arr, emb_arr = np.array(chunks), np.array(embs)
    np.savez(cache, chunks=chunks_arr, emb=emb_arr)
    print(
        f"    embedded {len(chunks_arr)} segments in {time.monotonic() - started:.0f}s "
        f"({session.duration_s / 60:.0f} min audio)",
        flush=True,
    )
    return chunks_arr, emb_arr


def pyannote_hypothesis(session: CorpusSession) -> list[tuple[str, float, float]]:
    import sherpa_onnx
    import soundfile as sf

    config = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(
                model=str(MODELS_DIR / "sherpa-onnx-pyannote-segmentation-3-0" / "model.onnx"),
            ),
        ),
        # The same embedding model the app ships, so this measures what better *segmentation*
        # would buy on top of the shipped front end. §30.6's published table predates the
        # 2026-09-09 model swap and was measured with TitaNet-small.
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(DEFAULT_MODEL_PATH)),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=session.num_speakers),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    diarizer = sherpa_onnx.OfflineSpeakerDiarization(config)
    samples, _ = sf.read(session.wav, dtype="float32")
    return [(f"S{s.speaker}", s.start, s.end) for s in diarizer.process(samples).sort_by_start_time()]


def evaluate(session: CorpusSession, with_ceiling: bool) -> list[dict]:
    reference = session.reference()
    chunks, embeddings = embeddings_for(session)
    if len(chunks) < 3:
        raise RuntimeError(f"{session.session}: only {len(chunks)} speech segments -- check the audio")

    common = {
        "corpus": session.corpus,
        "session": session.session,
        "condition": session.condition,
        "true_speakers": session.num_speakers,
        "duration_min": round(session.duration_s / 60, 1),
    }
    rows = []
    for name, hint in [
        ("shipped, told the true count", session.num_speakers),
        ("shipped, left at the app default of 3", APP_DEFAULT_HINT),
    ]:
        labels, stability = periodic_reclustering(chunks, embeddings, hint)
        rows.append({**common, "policy": name, **score(labels, chunks, reference), "label_stability": round(stability, 3)})
    rows.append(
        {
            **common,
            "policy": "incremental only, default of 3",
            **score(incremental_prior(embeddings, APP_DEFAULT_HINT), chunks, reference),
            "label_stability": 1.0,
        }
    )
    if with_ceiling:
        # `score` takes (labels, chunks, reference); pyannote returns named segments, so relabel
        # them into the same shape rather than repeating the display-filter and metric logic here.
        hypothesis = pyannote_hypothesis(session)
        ceiling_labels = np.array([int(label[1:]) for label, _, _ in hypothesis])
        ceiling_chunks = np.array([(start, end) for _, start, end in hypothesis])
        rows.append(
            {
                **common,
                "policy": "pyannote segmentation, offline (ceiling)",
                **score(ceiling_labels, ceiling_chunks, reference),
                "label_stability": 1.0,  # offline and one-shot: nothing is ever relabelled
            }
        )
    return rows


def _evaluate_one(args: tuple[CorpusSession, bool]) -> list[dict]:
    """Worker entry point: one session is a natural unit of work -- its embeddings are cached per
    session and its policies share nothing with any other session's."""
    session, with_ceiling = args
    started = time.monotonic()
    rows = evaluate(session, with_ceiling)
    print(f"  {session.corpus}/{session.session}: {time.monotonic() - started:.0f}s", flush=True)
    return rows


def summarise(rows: list[dict]) -> list[str]:
    corpora = list(dict.fromkeys(r["corpus"] for r in rows))
    policies = list(dict.fromkeys(r["policy"] for r in rows))
    lines = []
    for corpus in corpora:
        subset = [r for r in rows if r["corpus"] == corpus]
        sessions = {r["session"] for r in subset}
        counts = sorted({r["true_speakers"] for r in subset})
        lines += [
            "",
            f"### {corpus} -- {subset[0]['condition']}",
            "",
            f"{len(sessions)} sessions, {sum(r['duration_min'] for r in subset if r['policy'] == policies[0])/60:.1f} h,"
            f" {counts[0]}-{counts[-1]} speakers.",
            "",
            "| policy | shown (avg) | true (avg) | share mean pp | share worst pp | DER |",
            "|---|---|---|---|---|---|",
        ]
        for policy in policies:
            rows_for = [r for r in subset if r["policy"] == policy]
            if not rows_for:
                continue
            avg = lambda key: sum(r[key] for r in rows_for) / len(rows_for)  # noqa: E731
            lines.append(
                f"| {policy} | {avg('shown_speakers'):.1f} | {avg('true_speakers'):.1f} | "
                f"{100 * avg('share_err_mean'):.1f} | {100 * avg('share_err_worst'):.1f} | "
                f"{avg('der_collar_0.25'):.3f} |"
            )
    return lines


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpora", nargs="*", default=None, help="corpus names; default: every fetched one")
    parser.add_argument("--ceiling", action="store_true", help="also run the offline pyannote pipeline (slow)")
    parser.add_argument(
        "--cache-only",
        action="store_true",
        help="only compute and cache embeddings, scoring nothing -- useful while a fetch of another corpus is "
        "still running, since the embedding pass is the part that does not depend on the policies",
    )
    parser.add_argument(
        "--out",
        default="external_corpora",
        help="results basename under results/ (default: external_corpora). The ceiling pass writes "
        "its own file rather than overwriting the main table, since it is run over a subset",
    )
    parser.add_argument(
        "--workers",
        type=int,
        default=max(1, min(8, (os.cpu_count() or 2) // 2)),
        help="sessions scored in parallel (default: half the cores, capped at 8); 1 to run serially",
    )
    args = parser.parse_args()

    names = args.corpora or [c for c in available_corpora()]
    if not names:
        raise SystemExit("no corpora fetched yet -- run one of research/scripts/fetch_*.py first")

    sessions = [session for name in names for session in load_corpus(name)]
    print(f"{len(sessions)} sessions, {sum(s.duration_s for s in sessions)/3600:.1f} h of audio", flush=True)

    if args.cache_only:
        for session in sessions:
            embeddings_for(session)
        print("embeddings cached; re-run without --cache-only to score")
        return

    rows: list[dict] = []
    if args.workers == 1:
        for session in sessions:
            rows.extend(_evaluate_one((session, args.ceiling)))
    else:
        # Sessions are independent, so this is embarrassingly parallel; without it a full sweep of
        # four corpora is hours of one core doing k-means while fifteen others idle. Each worker
        # is held to one BLAS thread so the pool does not oversubscribe the machine.
        os.environ.setdefault("OMP_NUM_THREADS", "1")
        os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
        os.environ.setdefault("MKL_NUM_THREADS", "1")
        with ProcessPoolExecutor(max_workers=args.workers) as pool:
            for result in pool.map(_evaluate_one, [(session, args.ceiling) for session in sessions]):
                rows.extend(result)

    RESULTS_DIR.mkdir(exist_ok=True)
    csv_path = RESULTS_DIR / f"{args.out}.csv"
    with csv_path.open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)

    lines = [
        "# The shipped pipeline on corpora that are not AMI",
        "",
        "Generated by `research/scripts/evaluate_external_corpora.py` (DEVELOPMENT_PLAN.md §30).",
        "Scored as the user sees it: the app's 2 s display filter first, then identity-matched",
        "per-speaker share error in percentage points, plus DER (collar 0.25) for continuity with",
        "earlier result files. `shown` is how many speakers the UI would list.",
        "",
        "**Read `condition` before comparing rows across corpora.** A close-talk headset mixdown",
        "and a microphone on a table are different problems; §29.7's whole finding was that a",
        "result on one does not transfer to the other.",
        *summarise(rows),
        "",
        f"Per-session numbers: `{csv_path.name}`.",
    ]
    (RESULTS_DIR / f"{args.out}.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
