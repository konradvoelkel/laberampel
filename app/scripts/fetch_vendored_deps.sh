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
# Repinned 2026-11-22 (DEVELOPMENT_PLAN.md §64): upstream re-uploaded this file under the same name
# on 2026-11-19. Compared byte by byte with the copy pinned until then
# (c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5, 26,485,263 bytes): only the
# producer_version string in the header differs ("2.4.1" -> "2.14.1", one byte longer); graph and
# weights are identical. A mismatch here is an incident to look at, never a line to regenerate.
EMBEDDING_SHA256="c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee"
EMBEDDING_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"

# The static-link-onnxruntime variant, NOT the plain "android" one: the plain variant ships its
# own libonnxruntime.so per ABI, which collides (same filename) with the libonnxruntime.so already
# pulled in by com.microsoft.onnxruntime:onnxruntime-android (used by Silero VAD) -- AGP silently
# picks one at merge time, which breaks whichever consumer didn't get its expected version/ABI.
# The static variant bakes onnxruntime into libsherpa-onnx-jni.so itself, avoiding the collision
# entirely. See app/THIRD_PARTY_PROVENANCE.md for the full explanation.
# v2.0.4 since 2026-12-10 (DEVELOPMENT_PLAN.md §72; v2.0.1 from 2026-11-16, §61; v1.13.7 before). The reason was the licence:
# v2.0.0 removed espeak-ng and piper-phonemize, GPL code that the one-library-for-every-feature
# prebuilt of 1.13.7 contained although this app never called it.
SHERPA_VERSION="2.0.4"
SHERPA_TARBALL_SHA256="f2959b88ede92654116c19da10b0acc25022bbe399c289c257e080be3b15d77b"
SHERPA_TARBALL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-v${SHERPA_VERSION}-android-static-link-onnxruntime.tar.bz2"
SHERPA_LIB=libsherpa-onnx-jni.so
# x86 excluded: this release's x86 build under the static-link tarball is NOT actually statically
# linked (ships a separate libonnxruntime.so, unlike the other 3 ABIs; still so in v2.0.4) -- the
# same collision this variant exists to avoid. x86 (32-bit) has no real modern devices; embedding
# extraction simply isn't available if the app ever runs there (VAD and everything else still
# works).
#
# One checksum per library, checked on the skip path too. Before §61 the skip path asked only
# whether the files existed, so a checkout that already had libraries would have kept the old
# version through a bump of the URL above, built an APK around it and said "skip (exists)".
declare -A SHERPA_LIB_SHA256=(
  [arm64-v8a]="98d8000a40d5593fe0d1d9f513d6ef383c10a912a000a2158fd0869058d981bd"
  [armeabi-v7a]="b0a7362fcb2b2f79a039ec2a772d15de560ba164012d9a550352864b3e1cea5f"
  [x86_64]="65f8f33f2631888a35a740fed1fb7f1ef561eca5e40288d0fcc799f77be91a61"
)

mkdir -p src/main/assets
embedding_ok() {  # present and the pinned bytes
  [[ -f "$EMBEDDING_ONNX" ]] &&
    [[ "$(sha256sum "$EMBEDDING_ONNX" | cut -d' ' -f1)" == "$EMBEDDING_SHA256" ]]
}
if embedding_ok; then
  echo "skip (exists): $EMBEDDING_ONNX"
else
  # A copy that fails the pin is refetched, like the sherpa libraries below (§61): after a repin
  # every existing checkout holds the previous file, and "exists" must not mean "is the pinned one".
  # The old copy stays in place until the download has passed its checksum.
  [[ -f "$EMBEDDING_ONNX" ]] && echo "checksum differs from the pin, refetching: $EMBEDDING_ONNX"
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

sherpa_lib_ok() {  # sherpa_lib_ok <abi>: present and the pinned bytes
  local f="src/main/jniLibs/$1/$SHERPA_LIB"
  [[ -f "$f" ]] && [[ "$(sha256sum "$f" | cut -d' ' -f1)" == "${SHERPA_LIB_SHA256[$1]}" ]]
}

already_have_all_libs=true
for abi in "${!SHERPA_LIB_SHA256[@]}"; do
  sherpa_lib_ok "$abi" || already_have_all_libs=false
done

if [[ "$already_have_all_libs" == true ]]; then
  echo "skip (exists): sherpa-onnx v${SHERPA_VERSION} native libs"
else
  # Also the path a version bump takes on a checkout that has the previous libraries: they fail
  # the checksum above and are replaced here, each moved into place only once it holds.
  echo "fetching sherpa-onnx v${SHERPA_VERSION} Android native libs..."
  "${CURL[@]}" -o "$tmp_dir/sherpa.tar.bz2" "$SHERPA_TARBALL_URL"
  actual=$(sha256sum "$tmp_dir/sherpa.tar.bz2" | cut -d' ' -f1)
  [[ "$actual" == "$SHERPA_TARBALL_SHA256" ]] || {
    echo "CHECKSUM MISMATCH for sherpa-onnx tarball" >&2; exit 1;
  }
  tar xjf "$tmp_dir/sherpa.tar.bz2" -C "$tmp_dir"
  for abi in "${!SHERPA_LIB_SHA256[@]}"; do
    actual=$(sha256sum "$tmp_dir/jniLibs/$abi/$SHERPA_LIB" | cut -d' ' -f1)
    [[ "$actual" == "${SHERPA_LIB_SHA256[$abi]}" ]] || {
      echo "CHECKSUM MISMATCH for $abi/$SHERPA_LIB inside the tarball" >&2; exit 1;
    }
    mkdir -p "src/main/jniLibs/$abi"
    cp "$tmp_dir/jniLibs/$abi/$SHERPA_LIB" "src/main/jniLibs/$abi/$SHERPA_LIB.part"
    mv -v "src/main/jniLibs/$abi/$SHERPA_LIB.part" "src/main/jniLibs/$abi/$SHERPA_LIB"
  done
fi
for abi in "${!SHERPA_LIB_SHA256[@]}"; do
  sherpa_lib_ok "$abi" || { echo "CHECKSUM MISMATCH for $abi/$SHERPA_LIB" >&2; exit 1; }
  echo "checksum OK: src/main/jniLibs/$abi/$SHERPA_LIB"
done

echo "done."
