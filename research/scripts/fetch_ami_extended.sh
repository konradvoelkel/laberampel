#!/usr/bin/env bash
# NOT YET RUN (prepared 2026-09-05, see DEVELOPMENT_PLAN.md): pulls a larger AMI subset than the
# original 3-meeting pilot (fetch_ami_pilot.sh), specifically to give sweep_clustering_threshold.py
# and any future MIN_SEGMENT_S re-sweep more than 3 meetings/6 files to average over -- the current
# pilot is enough to catch a gross regression, not enough to confidently retune a default like
# similarity_threshold=0.4 that was set from that same small pilot in the first place.
#
# Adds 2 more meetings per AMI scenario category (ES/IS/TS) alongside the original pilot's one
# each, so 9 meetings total, still deliberately modest -- the full AMI corpus has 100+ meetings;
# this is not an attempt to pull all of it, just enough for a less anecdotal threshold sweep.
# Same two streams (Mix-Headset, Array1-01) as the original pilot, for the same reason that
# comparison mattered there.
#
# Rough size: ~260MB got 3 meetings x 2 streams in the original pilot, so expect roughly 3x that
# for the 6 new meetings here (~800MB-1GB) -- worth knowing before running this on a metered
# connection or a small disk.
#
# Does NOT verify checksums against data/ami/SHA256SUMS.txt the way fetch_ami_pilot.sh does,
# because those entries don't exist yet for these new files -- after actually running this script,
# append `sha256sum data/ami/audio/<new files>.wav` output to that file so future re-runs of this
# script (and the existing pilot fetch) both stay checksum-verified, matching this project's
# existing standard (DEVELOPMENT_PLAN.md §5's "verify, don't just assert" habit).
set -euo pipefail

cd "$(dirname "$0")/.."  # research/

NEW_MEETINGS=(ES2003a ES2004a IS1001a IS1003a TS3004a TS3005a)
STREAMS=(Mix-Headset Array1-01)

mkdir -p data/ami/audio data/ami/annotations

for m in "${NEW_MEETINGS[@]}"; do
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
if [[ ! -f "$annotations_zip" ]]; then
  echo "fetching manual annotations zip"
  curl -fsS -L -o "$annotations_zip" \
    "https://groups.inf.ed.ac.uk/ami/AMICorpusAnnotations/ami_public_manual_1.6.2.zip"
fi

echo "extracting segment annotations for the new meetings"
patterns=()
for m in "${NEW_MEETINGS[@]}"; do
  patterns+=("segments/${m}.*")
done
unzip -o -q "$annotations_zip" "${patterns[@]}" "corpusResources/*" -d data/ami/annotations/extracted

echo "done. Remember to append sha256sums for the new files to data/ami/SHA256SUMS.txt."
