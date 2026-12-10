#!/usr/bin/env bash
# Fetches the binary dependencies of the browser app that are deliberately not committed to git
# (web/vendor/ is gitignored), mirroring app/scripts/fetch_vendored_deps.sh. Every file, URL and
# checksum is recorded in web/THIRD_PARTY_PROVENANCE.md; keep the two in step. Safe to re-run:
# skips files that already exist and verifies checksums either way. Needs curl, tar, unzip,
# sha256sum. Run once before serving web/ for the first time (or after a clean checkout).
set -euo pipefail

cd "$(dirname "$0")/.."  # web/
VENDOR=vendor
mkdir -p "$VENDOR/onnxruntime-web" "$VENDOR/models"

# ---------------------------------------------------------------------------------------------
# onnxruntime-web 1.31.1 (MIT). Runs both ONNX models in the browser (and in the node tests).
# Why 1.31.1 (since 2026-12-10, DEVELOPMENT_PLAN.md §70): the newest stable on npm; 1.32.0 exists
# for Android and PyPI only. Before, 1.29.0 -- chosen as the nearest stable release above the
# Android app's then-1.28.0, which was never published to npm (only a 1.28.0-dev build exists
# between 1.27.0 and 1.29.0). The wasm build has no filesystem and the CSP blocks every network request,
# so the §13 telemetry-file concern on Android does not carry over.
# Only the wasm-only ES-module entry and the single-threaded-capable SIMD wasm are vendored:
# no WebGPU/WebGL/JSEP, no threads (numThreads=1 avoids needing COOP/COEP headers).
# ---------------------------------------------------------------------------------------------
ORT_VERSION="1.31.1"
ORT_TGZ_URL="https://registry.npmjs.org/onnxruntime-web/-/onnxruntime-web-${ORT_VERSION}.tgz"
ORT_TGZ_SHA256="bdccdb9fbb9ab537247c0c734e9b1d2b1b338b4f2a09faa58f0dc1cfa27c312c"
declare -A ORT_FILES=(
  [ort.wasm.min.mjs]="c21d9c326d453a4a61398270c804d5979e118540597cb0c07f7b3d64e6098234"
  [ort-wasm-simd-threaded.mjs]="30ed0b5cd1182ede931fea448afb567d4dc705ec957af09f108a2be5f770dac3"
  [ort-wasm-simd-threaded.wasm]="4b884c203b0fa48d057be3332c65513ff85aa3c5bddd6946acc0fab7ecda001d"
)

# ---------------------------------------------------------------------------------------------
# Silero VAD ONNX (MIT). The exact bytes the Android app runs: extracted from the android-vad
# 2.0.6 AAR on JitPack, the same way research/models/PROVENANCE.md documents. The VAD parity
# test (test/vad_parity.test.mjs) only means something against this exact file.
# The app resolves android-vad 2.0.10 since 2026-10-07 (DEVELOPMENT_PLAN.md §48); the model inside
# that AAR has the same SHA-256 as SILERO_ONNX_SHA256 below (compared 2026-11-15), so this still
# fetches the 2.0.6 AAR and the checksum on the extracted file is what holds the two together.
# ---------------------------------------------------------------------------------------------
SILERO_AAR_URL="https://jitpack.io/com/github/gkonovalov/android-vad/silero/2.0.6/silero-2.0.6.aar"
SILERO_AAR_SHA256="4a771f0f332562d008209ff32ebc2e0eb270e517889dec82109fa7758790f24d"
SILERO_ONNX="$VENDOR/models/silero_vad.onnx"
SILERO_ONNX_SHA256="a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28"

# ---------------------------------------------------------------------------------------------
# 3D-Speaker ERes2Net speaker-embedding model (Apache-2.0 repository licence; the checkpoint's
# model card is still unread, see STATUS.md). Same file and checksum as the Android app vendors.
# ---------------------------------------------------------------------------------------------
EMBEDDING_ONNX="$VENDOR/models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"
# Repinned 2026-11-22 with the Android app (DEVELOPMENT_PLAN.md §64): upstream re-uploaded the
# file on 2026-11-19; only the producer_version string in its header changed.
EMBEDDING_SHA256="c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee"
EMBEDDING_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"

check() {  # check <file> <sha256>
  local actual
  actual=$(sha256sum "$1" | cut -d' ' -f1)
  [[ "$actual" == "$2" ]] || { echo "CHECKSUM MISMATCH for $1: $actual" >&2; exit 1; }
  echo "checksum OK: $1"
}

tmp_dir=$(mktemp -d)
trap 'rm -rf "$tmp_dir"' EXIT

# --- onnxruntime-web ---
need_ort=false
# Missing, or not the pinned bytes (a pin bump must refetch, not fail on the old copy; §64's rule).
for f in "${!ORT_FILES[@]}"; do
  [[ -f "$VENDOR/onnxruntime-web/$f" ]] &&
    [[ "$(sha256sum "$VENDOR/onnxruntime-web/$f" | cut -d' ' -f1)" == "${ORT_FILES[$f]}" ]] || need_ort=true
done
if [[ "$need_ort" == true ]]; then
  echo "fetching onnxruntime-web ${ORT_VERSION} from npm..."
  curl -fsSL -o "$tmp_dir/ort.tgz" "$ORT_TGZ_URL"
  check "$tmp_dir/ort.tgz" "$ORT_TGZ_SHA256"
  tar xzf "$tmp_dir/ort.tgz" -C "$tmp_dir"
  for f in "${!ORT_FILES[@]}"; do cp -v "$tmp_dir/package/dist/$f" "$VENDOR/onnxruntime-web/$f"; done
  cp "$tmp_dir/package/README.md" "$VENDOR/onnxruntime-web/README.md" 2>/dev/null || true
else
  echo "skip (exists): onnxruntime-web"
fi
for f in "${!ORT_FILES[@]}"; do check "$VENDOR/onnxruntime-web/$f" "${ORT_FILES[$f]}"; done
echo "$ORT_VERSION" > "$VENDOR/onnxruntime-web/VERSION"

# --- Silero VAD ---
if [[ -f "$SILERO_ONNX" ]]; then
  echo "skip (exists): $SILERO_ONNX"
else
  echo "fetching android-vad silero 2.0.6 AAR (for its silero_vad.onnx)..."
  curl -fsSL -o "$tmp_dir/silero.aar" "$SILERO_AAR_URL"
  check "$tmp_dir/silero.aar" "$SILERO_AAR_SHA256"
  unzip -p "$tmp_dir/silero.aar" assets/silero_vad.onnx > "$SILERO_ONNX"
fi
check "$SILERO_ONNX" "$SILERO_ONNX_SHA256"

# --- ERes2Net ---
if [[ -f "$EMBEDDING_ONNX" ]] &&
  [[ "$(sha256sum "$EMBEDDING_ONNX" | cut -d' ' -f1)" == "$EMBEDDING_SHA256" ]]; then
  echo "skip (exists): $EMBEDDING_ONNX"
else
  # A copy that fails the pin is refetched (§64): after a repin every existing checkout holds the
  # previous file. Downloaded beside the target and moved only once the checksum holds, so the old
  # copy survives a failed transfer.
  [[ -f "$EMBEDDING_ONNX" ]] && echo "checksum differs from the pin, refetching: $EMBEDDING_ONNX"
  echo "fetching ERes2Net speaker-embedding ONNX model..."
  curl -fsSL -o "$tmp_dir/embedding.onnx" "$EMBEDDING_URL"
  check "$tmp_dir/embedding.onnx" "$EMBEDDING_SHA256"
  mv "$tmp_dir/embedding.onnx" "$EMBEDDING_ONNX"
fi
check "$EMBEDDING_ONNX" "$EMBEDDING_SHA256"

# --- adult/child classifier weights (§34.6) ---
# Not a download and not vendored: research/models/adult_child_logreg.json is small and is
# committed as web/models/adult_child_logreg.json. This step only refreshes the copy when the
# harness has produced a newer file, so the two cannot drift silently.
LOGREG_SRC="../research/models/adult_child_logreg.json"
LOGREG_DST="models/adult_child_logreg.json"
if [[ -f "$LOGREG_SRC" ]] && ! cmp -s "$LOGREG_SRC" "$LOGREG_DST"; then
  mkdir -p models
  cp -v "$LOGREG_SRC" "$LOGREG_DST"
  echo "note: $LOGREG_DST refreshed from the harness; commit it"
fi

echo "done."
