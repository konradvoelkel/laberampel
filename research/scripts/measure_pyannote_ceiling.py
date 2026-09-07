"""DEVELOPMENT_PLAN.md §29.4 W1.1 -- the ceiling measurement, run before designing anything.

Question: if Laberampel's crude "Silero VAD + fixed-length chunking" segmentation were replaced by
pyannote's joint segmentation model (speech + speaker-change + overlap in one pass), how much
better could it get on the *product* metric, on the *table-mic* condition that actually matters?

This measures the **offline ceiling**, not a shippable design: sherpa-onnx's own
`OfflineSpeakerDiarization` sees the whole recording at once and clusters globally, which the live
app cannot do for segmentation-window stitching (§29.4 W1.2 is where a causal equivalent gets
designed, and only if this gate passes). Everything else is held identical to §29.2's comparison:
same 9 AMI meetings x 2 streams, same TitaNet-small embedding model, same K = true speaker count,
same two metrics (simpleder DER at 0.25 s collar, and share_error.py's identity-matched
per-speaker share error).

Gate (§29.4 W1.1): if this does *not* clearly beat §29.2's best online/global numbers on the
Array1-01 (table mic) files, segmentation is not the lever either, and W1 collapses to the
audio-source work in W1.4.
"""

from __future__ import annotations

import csv
import time
from pathlib import Path

import numpy as np
import sherpa_onnx
import simpleder
import soundfile as sf

from laberampel_research.evaluate_diarization import STREAMS, reference_tuples
from laberampel_research.share_error import matched_share_error

RESEARCH_DIR = Path(__file__).resolve().parents[1]
DATA_DIR = RESEARCH_DIR / "data" / "ami"
MODELS_DIR = RESEARCH_DIR / "models"
RESULTS_DIR = RESEARCH_DIR / "results"
MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]

SEGMENTATION_MODEL = MODELS_DIR / "sherpa-onnx-pyannote-segmentation-3-0" / "model.onnx"
EMBEDDING_MODEL = MODELS_DIR / "nemo_en_titanet_small.onnx"  # identical to what the app ships


def build(num_clusters: int) -> sherpa_onnx.OfflineSpeakerDiarization:
    config = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(model=str(SEGMENTATION_MODEL)),
        ),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(EMBEDDING_MODEL)),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=num_clusters),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    if not config.validate():
        raise RuntimeError("sherpa-onnx rejected the diarization config; check both model paths")
    return sherpa_onnx.OfflineSpeakerDiarization(config)


def run_one(meeting: str, stream: str) -> dict:
    reference = reference_tuples(meeting)
    k = len({r[0] for r in reference})
    samples, sample_rate = sf.read(DATA_DIR / "audio" / f"{meeting}.{stream}.wav", dtype="float32", always_2d=False)
    diarizer = build(num_clusters=k)
    assert sample_rate == diarizer.sample_rate, f"{sample_rate} != {diarizer.sample_rate}"

    started = time.time()
    result = diarizer.process(samples).sort_by_start_time()
    wall_s = time.time() - started

    hypothesis = [(f"S{seg.speaker}", seg.start, seg.end) for seg in result]
    mean_err, worst_err = matched_share_error(hypothesis, reference)
    return {
        "meeting": meeting,
        "stream": stream,
        "num_speakers_true": k,
        "num_speakers_found": len({h[0] for h in hypothesis}),
        "num_segments": len(hypothesis),
        "audio_s": round(len(samples) / sample_rate, 1),
        "wall_s": round(wall_s, 1),
        "rtf": round(wall_s / (len(samples) / sample_rate), 3),
        "der_collar_0.25": simpleder.DER(reference, hypothesis, collar=0.25) if hypothesis else 1.0,
        "share_err_mean": mean_err,
        "share_err_worst": worst_err,
    }


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    if not SEGMENTATION_MODEL.exists():
        raise SystemExit(f"missing {SEGMENTATION_MODEL} -- run scripts/fetch_pyannote_segmentation.sh")

    rows = []
    for meeting in MEETINGS:
        for stream in STREAMS:
            row = run_one(meeting, stream)
            rows.append(row)
            print(
                f"{meeting} {stream:12s} DER {row['der_collar_0.25']:.3f} "
                f"share {100*row['share_err_mean']:.1f}/{100*row['share_err_worst']:.1f} pp "
                f"found {row['num_speakers_found']} RTF {row['rtf']}",
                flush=True,
            )

    csv_path = RESULTS_DIR / "pyannote_segmentation_ceiling.csv"
    with csv_path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    def avg(key: str, stream: str | None = None) -> float:
        sub = [r for r in rows if stream is None or r["stream"] == stream]
        return sum(r[key] for r in sub) / len(sub)

    lines = [
        "# Ceiling measurement: pyannote segmentation-3.0 + TitaNet + offline clustering",
        "",
        "Generated by `research/scripts/measure_pyannote_ceiling.py` (2026-09-07,",
        "DEVELOPMENT_PLAN.md §29.4 W1.1), via sherpa-onnx's own `OfflineSpeakerDiarization`.",
        "**Offline, whole-recording** -- an upper bound on what better segmentation could buy, not a",
        "shippable streaming design. Same 9 AMI meetings x 2 streams, same TitaNet-small embedding",
        "model, same K = true speaker count, same metrics as",
        "`clustering_policy_global_vs_online.md`, so the two tables are directly comparable.",
        "",
        "| condition | DER | share mean pp | share worst pp | avg speakers found | RTF (desktop) |",
        "|---|---|---|---|---|---|",
    ]
    for label, stream in (("all 18 files", None), ("Mix-Headset (close-talk)", "Mix-Headset"), ("Array1-01 (table mic)", "Array1-01")):
        lines.append(
            f"| {label} | {avg('der_collar_0.25', stream):.3f} | {100*avg('share_err_mean', stream):.1f} | "
            f"{100*avg('share_err_worst', stream):.1f} | {avg('num_speakers_found', stream):.1f} | "
            f"{avg('rtf', stream):.3f} |"
        )
    lines += ["", "Per-file numbers: `pyannote_segmentation_ceiling.csv`."]
    (RESULTS_DIR / "pyannote_segmentation_ceiling.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
