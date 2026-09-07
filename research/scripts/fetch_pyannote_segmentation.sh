#!/usr/bin/env bash
# Reproduces the pyannote segmentation-3.0 model pull documented in
# research/models/PROVENANCE_pyannote_segmentation.md (DEVELOPMENT_PLAN.md §29.4 W1.1).
# ~7MB from k2-fsa/sherpa-onnx's GitHub releases -- their own ONNX conversion of
# pyannote/segmentation-3.0 (MIT). Deliberately not the gated HuggingFace original, and not an
# arbitrary third-party mirror: sherpa-onnx is already this project's inference dependency, and
# their conversion is the one their OfflineSpeakerDiarization API is built against.
# Safe to re-run: verifies the checksum after downloading.
set -euo pipefail

cd "$(dirname "$0")/.."  # research/

TARBALL="models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2"
OUT_DIR="models/sherpa-onnx-pyannote-segmentation-3-0"
EXPECTED_TARBALL_SHA256="24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488"
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2"

if [[ -d "$OUT_DIR" ]]; then
  echo "skip (exists): $OUT_DIR"
  exit 0
fi

echo "fetching pyannote segmentation-3.0 (sherpa-onnx conversion)..."
curl -fsSL -o "$TARBALL" "$URL"

actual_sha256=$(sha256sum "$TARBALL" | cut -d' ' -f1)
if [[ "$actual_sha256" != "$EXPECTED_TARBALL_SHA256" ]]; then
  echo "CHECKSUM MISMATCH: expected $EXPECTED_TARBALL_SHA256, got $actual_sha256" >&2
  echo "Refusing to extract. Update PROVENANCE_pyannote_segmentation.md if upstream re-released." >&2
  exit 1
fi
echo "checksum OK."

tar xjf "$TARBALL" -C models/
rm -f "$TARBALL"
echo "extracted to $OUT_DIR"
