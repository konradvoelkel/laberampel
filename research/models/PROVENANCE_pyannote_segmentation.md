# `sherpa-onnx-pyannote-segmentation-3-0/` provenance

Recorded 2026-09-07 (`DEVELOPMENT_PLAN.md` §29.4 W1.1). Same format/rigor as
`PROVENANCE_titanet.md`.

## What this file is

`pyannote/segmentation-3.0` — the joint *local* segmentation model behind pyannote's
`speaker-diarization-3.1` pipeline (§26/§27): a small (~1.5M parameter) SincNet frontend →
BiLSTM → 7-class "powerset" head that does speech/non-speech, speaker-change **and** overlap
detection in one pass over a 10-second window. This is the piece Laberampel currently
approximates with two cruder separate steps (Silero VAD for speech/silence, then fixed-length
chunking in `SegmentAccumulator` with no speaker-change or overlap awareness at all).

Obtained as k2-fsa/sherpa-onnx's own ONNX conversion, **not** from the gated HuggingFace original
and **not** from an arbitrary third-party mirror. §27 Phase 0 flagged "verify a mirror is a
faithful conversion" as a real risk; using sherpa-onnx's conversion resolves it differently and
better — sherpa-onnx is already this project's inference dependency (`TitaNetEmbedder`, and the
vendored `libsherpa-onnx-jni.so`), and this is the exact artifact their own
`OfflineSpeakerDiarization` API is built and tested against. The tarball also ships the
`export-onnx.py` that produced it, so the conversion is inspectable rather than opaque.

## License

**MIT** — the extracted `LICENSE` file reads "MIT License / Copyright (c) 2022 CNRS", and the
ONNX graph's own embedded metadata points at
`https://huggingface.co/pyannote/segmentation-3.0/blob/main/LICENSE`. Compatible with this
project's MIT licensing and with public/commercial redistribution (§9 decision 4, §15's bar).
Attribution goes in `app/THIRD_PARTY_PROVENANCE.md` and
`app/src/main/assets/open_source_notices.txt` if and when this model actually ships in the APK —
it does not yet (research-harness only, pending §29.4 W1's gates).

## Source and checksums

| | |
|---|---|
| Downloaded from | `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2` |
| Tarball SHA-256 | `24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488` |
| Tarball size | 6,958,444 bytes |
| `model.onnx` SHA-256 | `220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079` |
| `model.onnx` size | 5,992,913 bytes (a `model.int8.onnx`, 1.5MB, ships alongside — not used yet) |
| Re-fetch with | `research/scripts/fetch_pyannote_segmentation.sh` |
| Upstream original | https://huggingface.co/pyannote/segmentation-3.0 |

Not committed to git, same policy as `nemo_en_titanet_small.onnx` and the AMI corpus — see
`research/.gitignore`.

## Model I/O contract (read from the ONNX graph directly, not assumed)

```
inputs:
  x: (N, 1, T) float32        -- RAW 16 kHz waveform, not features
outputs:
  y: (N, frames, 7) float32   -- per-frame powerset logits

embedded metadata: model_type=pyannote-segmentation-3.0, sample_rate=16000,
  window_size=160000 (= 10.0 s), num_speakers=3, powerset_max_classes=2, num_classes=7,
  receptive_field_size=991, receptive_field_shift=270 (= 16.875 ms per output frame),
  maintainer=k2-fsa, model_author=pyannote
```

Two consequences worth stating explicitly, because they shape §29.4 W1's design:

1. **Raw waveform in.** The "don't hand-roll feature extraction" argument that forced TitaNet
   through sherpa-onnx (`PROVENANCE_titanet.md`) simply does not apply here — there is no
   mel-filterbank/CMVN step to get subtly wrong. An Android port could therefore drive this model
   through `onnxruntime-android` (already a dependency, for Silero VAD) directly, without needing
   any new native library.
2. **7 classes = the powerset of ≤2 simultaneous speakers out of 3 local ones**: `{}`, `{a}`,
   `{b}`, `{c}`, `{a,b}`, `{a,c}`, `{b,c}`. "Local" means *within this 10 s window only* — the
   model does not identify speakers across windows, which is exactly why window stitching (§29.4
   W1.2) is the real design problem and not an implementation detail.
