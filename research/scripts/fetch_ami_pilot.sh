#!/usr/bin/env bash
# Reproduces the AMI pilot dataset pull documented in research/data/ami/PROVENANCE.md.
# Downloads ~260MB from the official AMI corpus mirror (groups.inf.ed.ac.uk, CC BY 4.0).
# Safe to re-run: verifies checksums after downloading and fails loudly on mismatch.
set -euo pipefail

cd "$(dirname "$0")/.."  # research/

MEETINGS=(ES2002a IS1000a TS3003a)
STREAMS=(Mix-Headset Array1-01)

mkdir -p data/ami/audio data/ami/annotations

for m in "${MEETINGS[@]}"; do
  for stream in "${STREAMS[@]}"; do
    url="https://groups.inf.ed.ac.uk/ami/AMICorpusMirror/amicorpus/${m}/audio/${m}.${stream}.wav"
    out="data/ami/audio/${m}.${stream}.wav"
    if [[ -f "$out" ]]; then
      echo "skip (exists): $out"
    else
      echo "fetching $url"
      curl -fsS -L -o "$out" "$url"
    fi
  done
done

annotations_zip="data/ami/annotations/ami_public_manual_1.6.2.zip"
if [[ -f "$annotations_zip" ]]; then
  echo "skip (exists): $annotations_zip"
else
  echo "fetching manual annotations zip"
  curl -fsS -L -o "$annotations_zip" \
    "https://groups.inf.ed.ac.uk/ami/AMICorpusAnnotations/ami_public_manual_1.6.2.zip"
fi

echo "extracting segment annotations for pilot meetings"
unzip -o -q "$annotations_zip" \
  "segments/ES2002a.*" "segments/IS1000a.*" "segments/TS3003a.*" "corpusResources/*" \
  -d data/ami/annotations/extracted

echo "verifying checksums against data/ami/SHA256SUMS.txt"
(cd data/ami && sha256sum -c SHA256SUMS.txt)

echo "done."
