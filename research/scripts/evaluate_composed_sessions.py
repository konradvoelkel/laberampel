"""DEVELOPMENT_PLAN.md §29.4 W0.5 -- score the app's own pipeline on the composed 5-6 speaker
sessions, which is the first time any number in this project describes the group size Laberampel
is actually built for.

Four things are compared on identical audio and identical embeddings:

  1. `cap K`      -- the shipped hard-cap clusterer, told the true speaker count. Best case.
  2. `cap 3`      -- the same, left at the app's default of 3. The realistic case: nobody changes
                     a default, and a 5-person room with the stepper on 3 is exactly the failure
                     §29.4 W2 set out to fix.
  3. `prior K/3`  -- the same two, with the count as a prior instead (OnlineClusterer's shipped
                     behaviour since §29.4 W2, margin 0.15).
  4. `pyannote`   -- sherpa-onnx's offline pyannote-segmentation pipeline, the §29.4 W1.1 ceiling.

Everything is scored the way the user experiences it: the app's 2 s display filter is applied
first, percentages renormalised over what's left, then share error measured against ground truth
by identity (share_error.py), plus DER for continuity with earlier results.
"""

from __future__ import annotations

import csv
import json
from pathlib import Path

import numpy as np
import sherpa_onnx
import simpleder
import soundfile as sf

from laberampel_research.diarize_baseline import split_into_chunks
from laberampel_research.share_error import matched_share_error
from laberampel_research.speaker_embedding import SpeakerEmbedder
from laberampel_research.vad_pipeline import SAMPLE_RATE, compute_speech_frames, speech_intervals

RESEARCH_DIR = Path(__file__).resolve().parents[1]
COMPOSED_DIR = RESEARCH_DIR / "data" / "composed"
CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "composed_embeddings"
MODELS_DIR = RESEARCH_DIR / "models"
RESULTS_DIR = RESEARCH_DIR / "results"

BASE_THRESHOLD = 0.4  # OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD
OVERFLOW_MARGIN = 0.15  # OnlineClusterer.DEFAULT_OVERFLOW_MARGIN
HARD_MAX = 8  # OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS
APP_DEFAULT_HINT = 3  # AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS
MIN_DISPLAYED_S = 2.0  # MainActivity.MIN_DISPLAYED_DURATION_MS


def cosine(a: np.ndarray, b: np.ndarray) -> float:
    denom = float(np.linalg.norm(a) * np.linalg.norm(b))
    return 0.0 if denom == 0 else float(np.dot(a, b) / denom)


def cluster(embeddings: np.ndarray, hint: int, margin: float | None) -> np.ndarray:
    """Mirrors OnlineClusterer.assign exactly; margin=None is the pre-§29.4 hard cap."""
    centroids: list[np.ndarray] = []
    counts: list[int] = []
    labels = []
    for emb in embeddings:
        if not centroids:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(0)
            continue
        similarities = [cosine(emb, c) for c in centroids]
        best = int(np.argmax(similarities))
        found = len(centroids)
        if margin is None:
            threshold, limit = BASE_THRESHOLD, hint
        else:
            threshold = BASE_THRESHOLD - margin * max(0, found - hint + 1)
            limit = HARD_MAX
        if similarities[best] >= threshold or found >= limit:
            n = counts[best]
            centroids[best] = (centroids[best] * n + emb) / (n + 1)
            counts[best] = n + 1
            labels.append(best)
        else:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(len(centroids) - 1)
    return np.array(labels)


def app_embeddings(session: str) -> tuple[np.ndarray, np.ndarray]:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    cache = CACHE_DIR / f"{session}.npz"
    if cache.exists():
        z = np.load(cache)
        return z["chunks"], z["emb"]
    detected, frames = compute_speech_frames(COMPOSED_DIR / f"{session}.wav", MODELS_DIR / "silero_vad.onnx")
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
    return chunks_arr, emb_arr


def pyannote_hypothesis(session: str, num_clusters: int) -> list[tuple[str, float, float]]:
    config = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(
                model=str(MODELS_DIR / "sherpa-onnx-pyannote-segmentation-3-0" / "model.onnx"),
            ),
        ),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(MODELS_DIR / "nemo_en_titanet_small.onnx")),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=num_clusters),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    diarizer = sherpa_onnx.OfflineSpeakerDiarization(config)
    samples, _ = sf.read(COMPOSED_DIR / f"{session}.wav", dtype="float32")
    return [(f"S{s.speaker}", s.start, s.end) for s in diarizer.process(samples).sort_by_start_time()]


def score(hypothesis, reference) -> dict:
    durations: dict[str, float] = {}
    for label, start, end in hypothesis:
        durations[label] = durations.get(label, 0.0) + (end - start)
    displayed = {label for label, d in durations.items() if d >= MIN_DISPLAYED_S}
    shown = [h for h in hypothesis if h[0] in displayed]
    mean_err, worst_err = matched_share_error(shown, reference) if shown else (1.0, 1.0)
    return {
        "shown_speakers": len(displayed),
        "der_collar_0.25": simpleder.DER(reference, shown, collar=0.25) if shown else 1.0,
        "share_err_mean": mean_err,
        "share_err_worst": worst_err,
    }


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    index = json.loads((COMPOSED_DIR / "index.json").read_text())
    rows = []
    for session, stats in index.items():
        reference_data = json.loads((COMPOSED_DIR / f"{session}.reference.json").read_text())
        reference = [(label, float(s), float(e)) for label, s, e in reference_data["reference"]]
        k = stats["num_speakers"]
        chunks, embeddings = app_embeddings(session)

        # Policy names deliberately carry no speaker count: sessions have different true counts
        # (5 and 6), and embedding K in the label would split one policy across several rows and
        # silently average each over a different subset of sessions.
        variants = {
            "cap, told the true count": lambda: cluster(embeddings, k, None),
            "cap, left at the app default of 3": lambda: cluster(embeddings, APP_DEFAULT_HINT, None),
            "prior, told the true count": lambda: cluster(embeddings, k, OVERFLOW_MARGIN),
            "prior, left at the app default of 3": lambda: cluster(embeddings, APP_DEFAULT_HINT, OVERFLOW_MARGIN),
        }
        for name, make_labels in variants.items():
            labels = make_labels()
            hypothesis = [(f"S{int(l)}", float(s), float(e)) for l, (s, e) in zip(labels, chunks)]
            rows.append({"session": session, "true_speakers": k, "policy": name, **score(hypothesis, reference)})

        rows.append(
            {
                "session": session,
                "true_speakers": k,
                "policy": "pyannote segmentation, offline (ceiling)",
                **score(pyannote_hypothesis(session, k), reference),
            }
        )
        print(f"{session} done", flush=True)

    csv_path = RESULTS_DIR / "composed_sessions.csv"
    with csv_path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    policies = list(dict.fromkeys(r["policy"] for r in rows))
    lines = [
        "# The app's pipeline on 5-6 speaker sessions",
        "",
        "Generated by `research/scripts/evaluate_composed_sessions.py` (2026-09-07,",
        "DEVELOPMENT_PLAN.md §29.4 W0.5). Four ~10-minute sessions composed from AMI's individual",
        "close-talk headset channels (`scripts/build_multispeaker_set.py`), ground truth exact by",
        "construction. **These are close-talk, not phone-on-a-table** -- far-field is W0.3.",
        "",
        "Scored as the user sees it: the app's 2 s display filter applied first, then identity-",
        "matched per-speaker share error in percentage points. `shown` is how many speakers the UI",
        "would list.",
        "",
        "Every row averages all four sessions (true counts 5, 5, 5 and 6).",
        "",
        "| policy | shown (avg) | share mean pp | share worst pp | DER |",
        "|---|---|---|---|---|",
    ]
    for policy in policies:
        sub = [r for r in rows if r["policy"] == policy]
        avg = lambda key: sum(r[key] for r in sub) / len(sub)
        lines.append(
            f"| {policy} | {avg('shown_speakers'):.1f} | {100*avg('share_err_mean'):.1f} | "
            f"{100*avg('share_err_worst'):.1f} | {avg('der_collar_0.25'):.3f} |"
        )
    lines += [
        "",
        "Per-session numbers, including the deliberately-hard all-male set: `composed_sessions.csv`.",
        "",
        "## What actually ships",
        "",
        "This script measures the *clustering policy* in isolation and stops at the incremental",
        "prior. The shipped configuration adds periodic whole-session re-clustering on top; it is",
        "measured on these same four sessions by `evaluate_session_reclustering.py`",
        "(`session_reclustering.md`). Read the two together.",
    ]
    (RESULTS_DIR / "composed_sessions.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
