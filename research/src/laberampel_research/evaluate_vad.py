"""Evaluate the Silero VAD port against the AMI pilot audio.

Scope: this evaluates VAD only (is anyone speaking, frame by frame) -- NOT diarization (who).
DER (Diarization Error Rate) needs speaker attribution, which the app doesn't have yet (no
embedding/clustering model chosen -- DEVELOPMENT_PLAN.md §3.1/Phase 2 is unstarted). The
reference used here is deliberately the union of all speakers' segments per frame, matching what
AudioCaptureService's isSpeechDetected actually represents on-device.

Two VAD configs are run per file:
  - "production": speech_duration_ms=50, silence_duration_ms=300 -- exactly what
    AudioCaptureService uses. This is what actually ships.
  - "raw": speech_duration_ms=0, silence_duration_ms=0 -- disables the hang-time hysteresis,
    giving the model's frame-by-frame decision with no smoothing. Included to separate "is the
    model right" from "does the hysteresis help or hurt," not because raw is a candidate config.
"""

from __future__ import annotations

import csv
import time
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.ami_labels import load_meeting_segments, speech_frame_reference, write_rttm
from laberampel_research.vad_silero import FrameSize, Mode, SampleRate, VadSilero

RESEARCH_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = RESEARCH_DIR / "data" / "ami"
RESULTS_DIR = RESEARCH_DIR / "results"

MEETINGS = ["ES2002a", "IS1000a", "TS3003a"]
STREAMS = ["Mix-Headset", "Array1-01"]

FRAME_SIZE = FrameSize.FRAME_SIZE_512
SAMPLE_RATE = SampleRate.SAMPLE_RATE_16K

CONFIGS = {
    "production": dict(speech_duration_ms=50, silence_duration_ms=300),
    "raw": dict(speech_duration_ms=0, silence_duration_ms=0),
}


@dataclass
class RunResult:
    meeting: str
    stream: str
    config: str
    duration_s: float
    num_frames: int
    tp: int
    fp: int
    tn: int
    fn: int
    reference_speech_s: float
    detected_speech_s: float
    inference_wall_s: float

    @property
    def precision(self) -> float:
        return self.tp / (self.tp + self.fp) if (self.tp + self.fp) else float("nan")

    @property
    def recall(self) -> float:
        return self.tp / (self.tp + self.fn) if (self.tp + self.fn) else float("nan")

    @property
    def f1(self) -> float:
        p, r = self.precision, self.recall
        return 2 * p * r / (p + r) if (p + r) and not (np.isnan(p) or np.isnan(r)) else float("nan")

    @property
    def accuracy(self) -> float:
        total = self.tp + self.fp + self.tn + self.fn
        return (self.tp + self.tn) / total if total else float("nan")

    @property
    def proportion_error_pp(self) -> float:
        """Absolute error in speech-time proportion, in percentage points of file duration --
        the metric closest to what the app's UI actually needs to get right (DEVELOPMENT_PLAN.md
        §1: aggregate proportions, not frame-perfect accuracy)."""
        ref_pct = 100 * self.reference_speech_s / self.duration_s
        det_pct = 100 * self.detected_speech_s / self.duration_s
        return abs(det_pct - ref_pct)


def frame_audio(audio: np.ndarray, frame_size: int) -> np.ndarray:
    n_frames = len(audio) // frame_size
    return audio[: n_frames * frame_size].reshape(n_frames, frame_size)


def run_one(meeting: str, stream: str, config_name: str) -> RunResult:
    wav_path = DATA_DIR / "audio" / f"{meeting}.{stream}.wav"
    audio, sr = sf.read(wav_path, dtype="int16")
    assert sr == SAMPLE_RATE.value, f"expected {SAMPLE_RATE.value}Hz, got {sr}Hz for {wav_path}"

    frames = frame_audio(audio, FRAME_SIZE.value)
    num_frames = len(frames)
    duration_s = len(audio) / sr

    segments = load_meeting_segments(DATA_DIR / "annotations" / "extracted", meeting)
    reference = speech_frame_reference(segments, num_frames, FRAME_SIZE.value, SAMPLE_RATE.value)

    vad = VadSilero(
        sample_rate=SAMPLE_RATE,
        frame_size=FRAME_SIZE,
        mode=Mode.NORMAL,
        model_path=RESEARCH_DIR / "models" / "silero_vad.onnx",
        **CONFIGS[config_name],
    )
    detected = np.zeros(num_frames, dtype=bool)
    t0 = time.perf_counter()
    try:
        for i in range(num_frames):
            detected[i] = vad.is_speech(frames[i])
    finally:
        vad.close()
    inference_wall_s = time.perf_counter() - t0

    tp = int(np.sum(detected & reference))
    fp = int(np.sum(detected & ~reference))
    tn = int(np.sum(~detected & ~reference))
    fn = int(np.sum(~detected & reference))
    frame_duration = FRAME_SIZE.value / SAMPLE_RATE.value

    return RunResult(
        meeting=meeting,
        stream=stream,
        config=config_name,
        duration_s=duration_s,
        num_frames=num_frames,
        tp=tp,
        fp=fp,
        tn=tn,
        fn=fn,
        reference_speech_s=float(np.sum(reference)) * frame_duration,
        detected_speech_s=float(np.sum(detected)) * frame_duration,
        inference_wall_s=inference_wall_s,
    )


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    rttm_dir = RESULTS_DIR / "rttm"
    rttm_dir.mkdir(exist_ok=True)
    for meeting in MEETINGS:
        segments = load_meeting_segments(DATA_DIR / "annotations" / "extracted", meeting)
        write_rttm(segments, meeting, rttm_dir / f"{meeting}.rttm")
    print(f"wrote reference RTTM files to {rttm_dir}")

    results: list[RunResult] = []
    for meeting in MEETINGS:
        for stream in STREAMS:
            for config_name in CONFIGS:
                print(f"running {meeting} {stream} [{config_name}]...")
                results.append(run_one(meeting, stream, config_name))

    csv_path = RESULTS_DIR / "vad_pilot_results.csv"
    with csv_path.open("w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(
            [
                "meeting", "stream", "config", "duration_s", "num_frames",
                "tp", "fp", "tn", "fn",
                "precision", "recall", "f1", "accuracy",
                "reference_speech_s", "detected_speech_s", "proportion_error_pp",
                "inference_wall_s",
            ]
        )
        for r in results:
            writer.writerow(
                [
                    r.meeting, r.stream, r.config, f"{r.duration_s:.2f}", r.num_frames,
                    r.tp, r.fp, r.tn, r.fn,
                    f"{r.precision:.4f}", f"{r.recall:.4f}", f"{r.f1:.4f}", f"{r.accuracy:.4f}",
                    f"{r.reference_speech_s:.2f}", f"{r.detected_speech_s:.2f}",
                    f"{r.proportion_error_pp:.2f}",
                    f"{r.inference_wall_s:.3f}",
                ]
            )
    print(f"wrote {csv_path}")

    md_path = RESULTS_DIR / "vad_pilot_results.md"
    lines = [
        "# AMI pilot VAD evaluation results",
        "",
        "Generated by `research/src/laberampel_research/evaluate_vad.py`. See that file's",
        "docstring for scope (VAD only, not diarization) and `data/ami/PROVENANCE.md` for the",
        "audio/label source. `inference_wall_s` is Python/desktop wall-clock time, NOT",
        "representative of on-device latency -- it's only useful for relative comparison across",
        "these runs.",
        "",
        "| Meeting | Stream | Config | Precision | Recall | F1 | Accuracy | Ref speech (s) | Detected speech (s) | Proportion error (pp) |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in results:
        lines.append(
            f"| {r.meeting} | {r.stream} | {r.config} | {r.precision:.3f} | {r.recall:.3f} | "
            f"{r.f1:.3f} | {r.accuracy:.3f} | {r.reference_speech_s:.1f} | "
            f"{r.detected_speech_s:.1f} | {r.proportion_error_pp:.1f} |"
        )
    md_path.write_text("\n".join(lines) + "\n")
    print(f"wrote {md_path}")


if __name__ == "__main__":
    main()
