#!/usr/bin/env bash
# Fetches the large/binary dependencies documented in app/THIRD_PARTY_PROVENANCE.md that are
# deliberately not committed to git. Safe to re-run: skips files that already exist and verifies
# checksums. Run this once before building the app module for the first time (or after a clean
# checkout).
set -euo pipefail

cd "$(dirname "$0")/.."  # app/

TITANET_ONNX="src/main/assets/nemo_en_titanet_small.onnx"
TITANET_SHA256="ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e"
TITANET_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/nemo_en_titanet_small.onnx"

# The static-link-onnxruntime variant, NOT the plain "android" one: the plain variant ships its
# own libonnxruntime.so per ABI, which collides (same filename) with the libonnxruntime.so already
# pulled in by com.microsoft.onnxruntime:onnxruntime-android (used by Silero VAD) -- AGP silently
# picks one at merge time, which breaks whichever consumer didn't get its expected version/ABI.
# The static variant bakes onnxruntime into libsherpa-onnx-jni.so itself, avoiding the collision
# entirely. See app/THIRD_PARTY_PROVENANCE.md for the full explanation.
SHERPA_TARBALL_SHA256="3250cc5cea341c9a3b85b2612a7c231dbae839b4a2973216efeca100770362e9"
SHERPA_TARBALL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.7/sherpa-onnx-v1.13.7-android-static-link-onnxruntime.tar.bz2"
SHERPA_LIBS=(libsherpa-onnx-jni.so)
# x86 excluded: this release's x86 build under the static-link tarball is NOT actually statically
# linked (ships a separate libonnxruntime.so, unlike the other 3 ABIs) -- the same collision this
# variant exists to avoid. x86 (32-bit) has no real modern devices; TitaNet/embedding extraction
# simply isn't available if the app ever runs there (VAD and everything else still works).
SHERPA_ABIS=(arm64-v8a armeabi-v7a x86_64)

mkdir -p src/main/assets
if [[ -f "$TITANET_ONNX" ]]; then
  echo "skip (exists): $TITANET_ONNX"
else
  echo "fetching TitaNet-small ONNX model..."
  curl -fsSL -o "$TITANET_ONNX" "$TITANET_URL"
fi
actual=$(sha256sum "$TITANET_ONNX" | cut -d' ' -f1)
[[ "$actual" == "$TITANET_SHA256" ]] || { echo "CHECKSUM MISMATCH for $TITANET_ONNX" >&2; exit 1; }
echo "checksum OK: $TITANET_ONNX"

already_have_all_libs=true
for abi in "${SHERPA_ABIS[@]}"; do
  for lib in "${SHERPA_LIBS[@]}"; do
    [[ -f "src/main/jniLibs/$abi/$lib" ]] || already_have_all_libs=false
  done
done

if [[ "$already_have_all_libs" == true ]]; then
  echo "skip (exists): sherpa-onnx native libs"
else
  echo "fetching sherpa-onnx v1.13.7 Android native libs..."
  tmp_dir=$(mktemp -d)
  trap 'rm -rf "$tmp_dir"' EXIT
  curl -fsSL -o "$tmp_dir/sherpa.tar.bz2" "$SHERPA_TARBALL_URL"
  actual=$(sha256sum "$tmp_dir/sherpa.tar.bz2" | cut -d' ' -f1)
  [[ "$actual" == "$SHERPA_TARBALL_SHA256" ]] || {
    echo "CHECKSUM MISMATCH for sherpa-onnx tarball" >&2; exit 1;
  }
  tar xjf "$tmp_dir/sherpa.tar.bz2" -C "$tmp_dir"
  for abi in "${SHERPA_ABIS[@]}"; do
    mkdir -p "src/main/jniLibs/$abi"
    for lib in "${SHERPA_LIBS[@]}"; do
      cp -v "$tmp_dir/jniLibs/$abi/$lib" "src/main/jniLibs/$abi/$lib"
    done
  done
  echo "checksum OK: sherpa-onnx native libs"
fi

echo "done."
