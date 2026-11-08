#!/usr/bin/env bash
# Fetches the large/binary dependencies documented in app/THIRD_PARTY_PROVENANCE.md that are
# deliberately not committed to git. Safe to re-run: skips files that already exist and verifies
# checksums. Run this once before building the app module for the first time (or after a clean
# checkout).
set -euo pipefail

cd "$(dirname "$0")/.."  # app/

# One scratch directory for every download, removed on any exit. Two `trap ... EXIT` lines would
# not do: the second replaces the first, and the first directory would leak.
tmp_dir=$(mktemp -d)
trap 'rm -rf "$tmp_dir"' EXIT

# Retries, because this script gates both CI jobs and the asset host is not always there: on
# 2026-11-08 it answered 503 twice to the owner's runner and 504 once to GitHub's within five
# minutes, while succeeding in between (DEVELOPMENT_PLAN.md §55.1). `--retry` alone already covers
# 503/504; `--retry-all-errors` adds the connection that dies without an HTTP status, which is the
# case that leaves a part-file behind (curl >= 7.71, and both CI images carry 8.x).
CURL=(curl -fsSL --retry 5 --retry-delay 2 --retry-all-errors)

# The speaker-embedding model. 3D-Speaker's ERes2Net since 2026-09-09 (DEVELOPMENT_PLAN.md §30.9):
# measurably better than the TitaNet-small it replaced on far-field audio, and 12MB smaller. Old
# checkouts will still have the TitaNet file sitting in assets/ -- delete it, or the APK carries a
# 40MB model nothing loads.
EMBEDDING_ONNX="src/main/assets/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"
EMBEDDING_SHA256="c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5"
EMBEDDING_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"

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
if [[ -f "$EMBEDDING_ONNX" ]]; then
  echo "skip (exists): $EMBEDDING_ONNX"
else
  echo "fetching ERes2Net speaker-embedding ONNX model..."
  # Beside the target and moved into place only once the checksum holds -- the same discipline the
  # tarball below has always had, and this path lacked. A transfer that dies mid-stream would
  # otherwise leave a part-file at the final path, the next run would take the "skip (exists)"
  # branch and fail the checksum, and on the persistent runner nothing would clear it: §55's
  # cleanup keeps exactly this file on purpose. The job would stay red until someone deleted it by
  # hand.
  "${CURL[@]}" -o "$tmp_dir/embedding.onnx" "$EMBEDDING_URL"
  actual=$(sha256sum "$tmp_dir/embedding.onnx" | cut -d' ' -f1)
  [[ "$actual" == "$EMBEDDING_SHA256" ]] || {
    echo "CHECKSUM MISMATCH for the downloaded embedding model" >&2; exit 1;
  }
  mv "$tmp_dir/embedding.onnx" "$EMBEDDING_ONNX"
fi
# Also on the skip path, and that is the point: it is the only thing standing between a damaged
# or truncated file left by an earlier run and an APK built around it.
actual=$(sha256sum "$EMBEDDING_ONNX" | cut -d' ' -f1)
[[ "$actual" == "$EMBEDDING_SHA256" ]] || { echo "CHECKSUM MISMATCH for $EMBEDDING_ONNX" >&2; exit 1; }
echo "checksum OK: $EMBEDDING_ONNX"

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
  "${CURL[@]}" -o "$tmp_dir/sherpa.tar.bz2" "$SHERPA_TARBALL_URL"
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
