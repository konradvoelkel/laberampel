#!/usr/bin/env bash
# Reproduces the TitaNet-small model pull documented in research/models/PROVENANCE_titanet.md.
# Downloads ~40MB from k2-fsa/sherpa-onnx's GitHub releases (CC-BY-4.0, per NVIDIA's NeMo
# model card). Safe to re-run: verifies the checksum after downloading.
set -euo pipefail

cd "$(dirname "$0")/.."  # research/

OUT="models/nemo_en_titanet_small.onnx"
EXPECTED_SHA256="ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e"

if [[ -f "$OUT" ]]; then
  echo "skip (exists): $OUT"
else
  echo "fetching TitaNet-small ONNX model..."
  curl -fsSL -o "$OUT" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/nemo_en_titanet_small.onnx"
fi

actual_sha256=$(sha256sum "$OUT" | cut -d' ' -f1)
if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "CHECKSUM MISMATCH: expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi
echo "checksum OK."
