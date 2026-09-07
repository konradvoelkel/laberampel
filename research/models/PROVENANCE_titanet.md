# `nemo_en_titanet_small.onnx` provenance

Recorded 2026-09-03.

## What this file is

NVIDIA NeMo's TitaNet-small speaker-embedding model (1D depth-wise separable convolutions +
global context, 192-dim output embedding), exported to ONNX and hosted as a pre-converted,
ready-to-use artifact by the [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) project
— not converted by this project, and not downloaded from NVIDIA/NGC/HuggingFace directly (the
HuggingFace page for this specific checkpoint is gated behind an account; the sherpa-onnx GitHub
release is not).

## License

**CC-BY-4.0**, per NVIDIA's own model card for the TitaNet family (confirmed explicitly for
`titanet_large` at [huggingface.co/nvidia/speakerverification_en_titanet_large](https://huggingface.co/nvidia/speakerverification_en_titanet_large) —
"License to use this model is covered by the CC-BY-4.0... by downloading the public and release
version of the model, you accept the terms and conditions of the CC-BY-4.0 license." The small
variant is not independently confirmed by a directly-fetched page (gated), but NeMo speaker-
verification checkpoints are consistently released under this same license family, and the ONNX
file's own embedded metadata (see below) points at the matching NGC catalog entry.

## Source and checksum

| | |
|---|---|
| Downloaded from | `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/nemo_en_titanet_small.onnx` |
| SHA-256 | `ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e` |
| Size | 40,257,283 bytes (~40.3MB) |
| Original model card | https://catalog.ngc.nvidia.com/orgs/nvidia/teams/nemo/models/titanet_small |

## Model I/O contract (read from the ONNX graph directly, not assumed)

```
$ .venv/bin/python -c "import onnxruntime as ort; s=ort.InferenceSession('models/nemo_en_titanet_small.onnx'); ..."

inputs:
  audio_signal: (batch, 80, T) float32   -- 80-dim log-mel-filterbank features, NOT raw waveform
  length: (batch,) int64                 -- valid frame count per batch item

outputs:
  logits: (batch, 16681) float32         -- training-set speaker classification head, unused here
  embs:   (batch, 192) float32           -- the actual speaker embedding, what this project uses

embedded metadata: window_size_ms=25, window_stride_ms=10, feat_dim=80,
  feature_normalize_type=per_feature, sample_rate=16000, window_type=hann, framework=nemo
```

## Why sherpa-onnx's Python package, not a hand-rolled 80-bin mel-filterbank

The model expects NeMo's exact preprocessing (specific mel-filterbank construction, per-feature
CMVN normalization, dithering) — reimplementing that by hand risks subtly-wrong features that
degrade embedding quality without an obvious error. Candidate B's MFCC bug (see
`research/README.md` "Candidate B") is a concrete example of how easy that is to get wrong
silently. `sherpa_onnx.SpeakerEmbeddingExtractor` (the same project that converted and hosts this
ONNX file) handles feature extraction internally and matches what the model was actually trained
against — used instead of a custom implementation for exactly that reason. `pip install
sherpa-onnx==1.13.7` (Apache-2.0 licensed) added to `requirements.txt`.
