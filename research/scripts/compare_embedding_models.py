"""DEVELOPMENT_PLAN.md §27 Thread A / §29.4 W2.4: is TitaNet-small the right embedding model?

Thread A named ECAPA-TDNN as the candidate. sherpa-onnx's model zoo does not ship one, so the
comparison is against what it *does* ship and what could therefore be swapped in without touching
the native layer at all (`SpeakerEmbeddingExtractor` already loads any of these). All three
challengers are **smaller** than the incumbent, which matters for a phone:

  nemo_en_titanet_small           38.4 MB   incumbent
  wespeaker_en_voxceleb_CAM++_LM  27.9 MB
  wespeaker_en_voxceleb_resnet34_LM 25.3 MB
  3dspeaker_speech_eres2net_sv_en_voxceleb_16k 25.3 MB

Method, and why it is built this way:

* **Identical segmentation.** The chunk boundaries come from the caches
  `evaluate_external_corpora.py` already wrote, so every model is asked to embed exactly the same
  pieces of audio. §29.4 W2.4 warned that a model comparison depends on segment length; holding
  segmentation fixed is what makes the comparison about the model.
* **Threshold swept per model.** `OnlineClusterer`'s 0.4 was tuned against TitaNet's cosine
  similarity distribution. Scoring a different model at 0.4 would measure how well it imitates
  TitaNet, not how good it is, so each model gets the same small grid and is reported both at the
  shipped 0.4 and at its own best.
* **Incremental prior only, by default.** The shipped configuration adds periodic global
  re-clustering, which costs minutes per session; running it across 4 models x 4 thresholds x 2
  hints would cost days for an answer that the cheap version already ranks. `--full` re-runs the
  full shipped policy for whichever models are named, which is how the winner (if any) gets
  confirmed.

Run:  PYTHONPATH=src .venv/bin/python scripts/compare_embedding_models.py [--full] [corpus ...]
"""

from __future__ import annotations

import argparse
import csv
import os
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import soundfile as sf

RESEARCH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

import evaluate_session_reclustering as shipped  # noqa: E402

from laberampel_research.corpus_index import load_corpus  # noqa: E402
from laberampel_research.dataset_fetch import download  # noqa: E402
from laberampel_research.speaker_embedding import SpeakerEmbedder  # noqa: E402

MODELS_DIR = RESEARCH_DIR / "models"
CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "embedding_models"
SEGMENT_CACHE = RESEARCH_DIR / "data" / "cache" / "external_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"
ZOO = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/"

MODELS = {
    "titanet_small (shipped)": "nemo_en_titanet_small.onnx",
    "wespeaker_cam++_lm": "wespeaker_en_voxceleb_CAM++_LM.onnx",
    "wespeaker_resnet34_lm": "wespeaker_en_voxceleb_resnet34_LM.onnx",
    "3dspeaker_eres2net_en": "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx",
}
THRESHOLDS = [0.3, 0.4, 0.5, 0.6]
SHIPPED_THRESHOLD = 0.4
APP_DEFAULT_HINT = 3


def model_path(filename: str) -> Path:
    return MODELS_DIR / filename


def ensure_models() -> None:
    for label, filename in MODELS.items():
        path = model_path(filename)
        if not path.exists():
            print(f"{label}:")
            download(ZOO + filename, path)


def embeddings_for(session, label: str) -> tuple[np.ndarray, np.ndarray]:
    """Same chunks as the main sweep, embedded by `label`'s model."""
    cache = CACHE_DIR / label.split()[0] / session.corpus / f"{session.session}.npz"
    if cache.exists():
        stored = np.load(cache)
        return stored["chunks"], stored["emb"]
    segments = SEGMENT_CACHE / session.corpus / f"{session.session}.npz"
    if not segments.exists():
        raise FileNotFoundError(f"{segments} missing -- run evaluate_external_corpora.py first")
    chunks = np.load(segments)["chunks"]

    audio, rate = sf.read(session.wav, dtype="int16")
    embedder = SpeakerEmbedder(model_path(MODELS[label]))
    kept, embs = [], []
    for start_s, end_s in chunks:
        emb = embedder.embed(audio[int(round(start_s * rate)) : int(round(end_s * rate))], rate)
        if emb is not None:
            kept.append((start_s, end_s))
            embs.append(emb)
    chunks_arr, emb_arr = np.array(kept), np.array(embs)
    cache.parent.mkdir(parents=True, exist_ok=True)
    np.savez(cache, chunks=chunks_arr, emb=emb_arr)
    return chunks_arr, emb_arr


def incremental_prior(embeddings: np.ndarray, hint: int, threshold: float) -> np.ndarray:
    """`shipped.incremental_prior` with the base threshold made a parameter -- see the module
    docstring for why a fixed 0.4 would be an unfair comparison."""
    original = shipped.BASE_THRESHOLD
    shipped.BASE_THRESHOLD = threshold
    try:
        return shipped.incremental_prior(embeddings, hint)
    finally:
        shipped.BASE_THRESHOLD = original


def _run_session(args) -> list[dict]:
    session, full = args
    reference = session.reference()
    rows = []
    for label in MODELS:
        chunks, embeddings = embeddings_for(session, label)
        common = {
            "corpus": session.corpus,
            "session": session.session,
            "true_speakers": session.num_speakers,
            "model": label,
            "dim": int(embeddings.shape[1]),
        }
        for threshold in THRESHOLDS:
            for hint_name, hint in [("true count", session.num_speakers), ("default 3", APP_DEFAULT_HINT)]:
                labels = incremental_prior(embeddings, hint, threshold)
                rows.append(
                    {
                        **common,
                        "policy": f"incremental, {hint_name}",
                        "threshold": threshold,
                        **shipped.score(labels, chunks, reference),
                    }
                )
        if full:
            for hint_name, hint in [("true count", session.num_speakers), ("default 3", APP_DEFAULT_HINT)]:
                labels, _ = shipped.periodic_reclustering(chunks, embeddings, hint)
                rows.append(
                    {
                        **common,
                        "policy": f"shipped (re-clustered), {hint_name}",
                        "threshold": SHIPPED_THRESHOLD,
                        **shipped.score(labels, chunks, reference),
                    }
                )
    print(f"  {session.corpus}/{session.session} done", flush=True)
    return rows


def summarise(rows: list[dict]) -> list[str]:
    lines = []
    for corpus in dict.fromkeys(r["corpus"] for r in rows):
        subset = [r for r in rows if r["corpus"] == corpus]
        lines += [
            "",
            f"### {corpus}",
            "",
            "| model | dim | best threshold | share mean @best | share mean @0.4 | share mean, default 3 @best | DER @best |",
            "|---|---|---|---|---|---|---|",
        ]
        for model in MODELS:
            per_model = [r for r in subset if r["model"] == model and r["policy"] == "incremental, true count"]
            if not per_model:
                continue
            by_threshold = {}
            for threshold in THRESHOLDS:
                at = [r for r in per_model if r["threshold"] == threshold]
                by_threshold[threshold] = sum(r["share_err_mean"] for r in at) / len(at)
            best = min(by_threshold, key=by_threshold.get)
            at_best = [r for r in per_model if r["threshold"] == best]
            hint3 = [
                r
                for r in subset
                if r["model"] == model and r["policy"] == "incremental, default 3" and r["threshold"] == best
            ]
            der = sum(r["der_collar_0.25"] for r in at_best) / len(at_best)
            lines.append(
                f"| {model} | {per_model[0]['dim']} | {best} | **{100*by_threshold[best]:.1f} pp** | "
                f"{100*by_threshold[SHIPPED_THRESHOLD]:.1f} pp | "
                f"{100*sum(r['share_err_mean'] for r in hint3)/len(hint3):.1f} pp | {der:.3f} |"
            )
    return lines


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpora", nargs="*", default=None)
    parser.add_argument("--full", action="store_true", help="also run the shipped re-clustering policy (slow)")
    parser.add_argument(
        "--models",
        nargs="*",
        default=None,
        help="restrict to these model labels (substring match); the confirmation run only needs the "
        "incumbent and whichever challenger the cheap sweep favoured",
    )
    parser.add_argument("--out", default="embedding_model_sweep", help="results basename under results/")
    parser.add_argument(
        "--thresholds",
        nargs="*",
        type=float,
        default=None,
        help="override the threshold grid; used to zoom in on a chosen model's optimum once the "
        "coarse sweep has picked a winner",
    )
    parser.add_argument("--workers", type=int, default=max(1, min(8, (os.cpu_count() or 2) // 2)))
    args = parser.parse_args()

    if args.models:
        selected = {
            label: filename
            for label, filename in MODELS.items()
            if any(fragment in label for fragment in args.models)
        }
        if not selected:
            raise SystemExit(f"no model label matches {args.models}; known: {list(MODELS)}")
        MODELS.clear()
        MODELS.update(selected)
    if args.thresholds:
        THRESHOLDS.clear()
        THRESHOLDS.extend(args.thresholds)
    ensure_models()
    names = args.corpora or ["aishell4", "icsi", "libricss"]
    sessions = [session for name in names for session in load_corpus(name)]
    print(f"{len(sessions)} sessions x {len(MODELS)} models x {len(THRESHOLDS)} thresholds", flush=True)

    rows: list[dict] = []
    os.environ.setdefault("OMP_NUM_THREADS", "1")
    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        for result in pool.map(_run_session, [(session, args.full) for session in sessions]):
            rows.extend(result)

    RESULTS_DIR.mkdir(exist_ok=True)
    with (RESULTS_DIR / f"{args.out}.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)

    lines = [
        "# Embedding model comparison (§27 Thread A)",
        "",
        "Generated by `research/scripts/compare_embedding_models.py`. Every model embeds the",
        "*identical* VAD segments (chunk boundaries reused from the main sweep's caches), and each",
        "is scored across the same threshold grid, since `OnlineClusterer`'s shipped 0.4 was tuned",
        "for TitaNet's own similarity distribution. Metric is the app's: 2 s display filter, then",
        "identity-matched per-speaker share error.",
        *summarise(rows),
        "",
        "Per-session numbers: `embedding_model_sweep.csv`.",
    ]
    (RESULTS_DIR / f"{args.out}.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
