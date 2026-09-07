#!/usr/bin/env bash
# DEVELOPMENT_PLAN.md §29.4 W0.2: individual close-talk headset channels for the three original
# pilot meetings, one file per participant (Headset-0..3 == participants A..D).
#
# Why: every AMI scenario meeting has exactly 4 participants, so no single AMI recording can test
# the 5-6 speaker case Laberampel is actually being built for. Per-speaker channels can be
# *composed* into synthetic 5-6 speaker sessions (scripts/compose_multispeaker_set.py) whose
# ground-truth labels are exact by construction -- no hand-labelling, no consent question (public
# CC BY 4.0 corpus), and no pretending a 4-speaker DER number generalises to 6.
#
# Three meetings from three different recording sites (Edinburgh/IDIAP/TNO, same rationale as the
# original pilot) = 12 distinct real speakers to draw from. ~530MB total.
#
# These are close-talk channels: a composed session from them is a *clean* condition, deliberately.
# The far-field/phone-on-a-table realism is a separate step (§29.4 W0.3, replay + re-record).
set -euo pipefail

cd "$(dirname "$0")/.."  # research/

MEETINGS=(ES2002a IS1000a TS3003a)
HEADSETS=(0 1 2 3)

mkdir -p data/ami/audio

for m in "${MEETINGS[@]}"; do
  for h in "${HEADSETS[@]}"; do
    out="data/ami/audio/${m}.Headset-${h}.wav"
    if [[ -f "$out" ]]; then
      echo "skip (exists): $out"
      continue
    fi
    url="https://groups.inf.ed.ac.uk/ami/AMICorpusMirror/amicorpus/${m}/audio/${m}.Headset-${h}.wav"
    echo "fetching $url"
    curl -fsS -L -o "$out" "$url"
  done
done

echo "done. Append sha256sums for the new files to data/ami/SHA256SUMS.txt (same standard the"
echo "pilot fetch already follows)."
