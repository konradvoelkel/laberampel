# Laberampel research harness

Offline, Android-independent benchmarking for the on-device VAD/diarization pipeline — the
methodology `DEVELOPMENT_PLAN.md` §3.2 calls for ("build a tiny offline benchmark harness in
Python first"). Deliberately kept separate from the shipped Android app (`../app`); nothing here
ships in the APK.

**Chosen approach (2026-09-03, per the project owner — see "Known speaker count" below):**
candidate C — Silero VAD (already shipping) + TitaNet-small speaker embeddings + online
clustering, with a user-provided expected speaker count (default 3) rather than auto-discovery
up to a loose cap. Further B/C/D comparison was deliberately stopped in favor of moving forward
with what's already been measured; the sections below document how that conclusion was reached,
kept for the eventual technical report, not as an invitation to keep re-litigating it.

## Why a Python port instead of just calling upstream Silero VAD

`src/laberampel_research/vad_silero.py` is a line-by-line behavioral port of
`VadSilero.kt` + `AudioUtils.kt` from `com.github.gkonovalov.android-vad:silero:2.0.6` — the
*exact* dependency the app used when the port was written, not a generic Silero VAD wrapper. (The
app resolves 2.0.10 since 2026-10-07, `DEVELOPMENT_PLAN.md` §48: `VadSileroParityTest` still shows
0 of 625 frames differing against this port, and the 2.0.10 AAR carries the same
`silero_vad.onnx` bytes, see `models/PROVENANCE.md`.) It reproduces implementation details that a clean-room VAD would not,
because the point is to test what the app actually does, not "Silero VAD in general":

- int16→float32 normalization by `/ 32767.0` (not the more common `/ 32768.0`)
- the exact hang-time/hysteresis state machine in `isContinuousSpeech`, including its handling of
  a silence frame arriving mid-hangover
- the same fixed frame sizes, sample rates, and per-`Mode` confidence thresholds

The model file itself (`models/silero_vad.onnx`) is extracted byte-for-byte from that same Android
dependency, not re-downloaded from upstream Silero — see `models/PROVENANCE.md` for exact
checksums and how to reproduce the extraction. The Python `onnxruntime` version is pinned to match
the on-device `onnxruntime-android` version for the same reason (see `requirements.txt`).

This matters for the reproducibility standard a later technical report needs: every number this
harness produces should be traceable to a specific model file (checksummed), a specific runtime
version (pinned), and a specific piece of ported logic (cited against the Kotlin source it mirrors).

## Cross-platform parity

Confirmed exact (see checklist above). To re-verify after any change to `vad_silero.py`, the
model, or `VadSilero.kt`'s pinned version:

```bash
# 1. Regenerate the Python reference for the fixed fixture
PYTHONPATH=src .venv/bin/python scripts/gen_parity_reference.py

# 2. Build, install, and run the on-device half (targets whichever single device/emulator you pick)
cd .. && JAVA_HOME=<jdk17> ./gradlew assembleDebug assembleDebugAndroidTest
adb -s <device> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <device> install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <device> shell am instrument -w -e class com.example.laberampel.VadSileroParityTest \
    de.konradvoelkel.laberampel.test/androidx.test.runner.AndroidJUnitRunner

# 3. Pull the on-device result and diff
adb -s <device> pull /sdcard/Android/data/de.konradvoelkel.laberampel/files/vad_parity_android_result.json \
    research/results/vad_parity_android_result.json
cd research && PYTHONPATH=src .venv/bin/python scripts/check_parity_result.py
```

Deliberately run via `adb shell am instrument` rather than `./gradlew connectedDebugAndroidTest`:
the Gradle task auto-uninstalls both APKs after the run (wiping the external-files-dir result
before it can be pulled) unless `-Pandroid.injected.androidTest.leaveApksInstalled=true` is
passed — the manual `am instrument` route avoids that footgun entirely.

## Setup

**Python 3.13**, with the pins in `requirements.txt` -- `onnxruntime==1.32.0` to match the app
exactly (`DEVELOPMENT_PLAN.md` §13, §59), `sherpa-onnx==2.0.1` (with the app since §61; its wheel brings its own onnxruntime, 1.28.2,
without telemetry), `scipy`, `simpleder`.

**onnxruntime's telemetry is on by default in this wheel** (since 1.29.0), and this machine has a
network. Importing `laberampel_research` sets `ORT_DISABLE_TELEMETRY=1`, which is why every script
here imports the package before it builds a session, and `tests/test_telemetry_switch.py` checks
it. Running onnxruntime any other way -- a one-off `python -c`, a notebook -- needs the variable
set by hand; without it the runtime creates `~/.cache/Microsoft/DeveloperTools/.onnxruntime/`
with a device identifier and an upload queue (§59).

Moved off Python 3.11 on 2026-09-07 (owner's preference for a current interpreter). The old pin
existed only because onnxruntime 1.16.3 had no 3.12+ wheel; that version was replaced by 1.28.0 on
2026-09-05, so the constraint had outlived its reason. Two earlier notes here are now **wrong and
have been removed**: "needs 3.10 or 3.11", and "numpy must stay below 2.0 or it segfaults
`session.run`" -- the latter was specific to onnxruntime 1.16.3; numpy 2.5.3 is what runs now.
The move was verified the way this project verifies anything (§13's "measure, don't assume"): the
full test suite passes, and the VAD parity check still reports **0 mismatches across all 625
frames** against the real on-device Kotlin output, with a regenerated
`results/vad_parity_reference.json` byte-identical to the 3.11-generated one.

```bash
uv venv --python 3.13 .venv        # or: python3.13 -m venv .venv
uv pip install --python .venv/bin/python -r requirements.txt
PYTHONPATH=src .venv/bin/python -m pytest tests/ -v
```

`.venv/` is gitignored. Every script below assumes `PYTHONPATH=src .venv/bin/python`.

## Status

- [x] Python VAD harness runs the exact bundled model, with sanity/determinism tests passing.
- [x] Labeled multi-speaker test data — AMI Corpus, 9 meetings x 2 mic conditions (CC BY 4.0,
      674MB, not committed to git): the original 3-meeting pilot (`scripts/fetch_ami_pilot.sh`)
      plus 6 more via `scripts/fetch_ami_extended.sh` (2026-09-05). See `data/ami/PROVENANCE.md`
      for exact sourcing/checksums. Self-recorded pilot sessions still need this project's own
      consent process, separate from AMI's.
- [x] **Three further corpora, chosen to break AMI's two structural limits** — always four
      speakers, and a *ceiling* array standing in for a phone on a table (2026-09-09, see
      "Corpora beyond AMI" below and `DEVELOPMENT_PLAN.md` §30): ICSI (real 5–7 person meetings),
      AISHELL-4 (real far-field table array, 5–7 speakers) and LibriCSS (loudspeaker replay into a
      real room, exact labels). All three are fetched by Python-only scripts, converted to one
      uniform index, and scored by one script with the AMI baseline alongside them.
- [x] AMI's NXT-XML segment annotations converted to RTTM (`results/rttm/`) and a frame-level
      speech/silence reference array, via `src/laberampel_research/ami_labels.py`.
- [x] First VAD evaluation run against the AMI pilot: `src/laberampel_research/evaluate_vad.py`,
      results in `results/vad_pilot_results.{csv,md}`. Scope note: this scores VAD only (is
      anyone speaking), not diarization (who) — speaker-attributed scoring came later, see the
      candidate B/C sections below. See "First results" below.
- [x] **Cross-platform parity confirmed exactly.** `app/src/androidTest/.../VadSileroParityTest.kt`
      runs the real on-device `VadSilero` over a fixed 20s fixture
      (`app/src/androidTest/assets/vad_parity_fixture.wav`, a real-speech excerpt from the AMI
      pilot spanning a silence→speech transition) and writes its frame-by-frame output to the
      app's external files dir. `research/scripts/gen_parity_reference.py` runs the Python port
      over the identical fixture bytes. `research/scripts/check_parity_result.py` diffed the two:
      **0 mismatches across all 625 frames** — the Python port is not just "believed equivalent
      by source-reading," it's byte-for-byte behaviorally identical to production on real device
      hardware, on this run.
- [x] Diarization (speaker-attributed) scoring — done (candidates B/C below, DER via simpleder),
      and since 2026-09-07 also the per-speaker share-error metric the app actually needs
      (`share_error.py`, last section of this file).

## First results (2026-09-03, AMI pilot, n=3 meetings — read as directional, not conclusive)

Full table in `results/vad_pilot_results.md`. Headline pattern:

- **The far-field/table-mic condition (`Array1-01`) is meaningfully harder than the clean
  headset mix** — e.g. TS3003a drops from F1=0.885 (Mix-Headset) to F1=0.622 (Array1-01),
  missing more than half the actual speech (recall 0.457). This is the condition closest to
  Laberampel's real use case (phone lying on a table), so it's the one that matters most, and
  right now it's clearly the weakest.
- **The VAD under-detects more than it over-detects** across every file — recall is
  consistently lower than precision, and detected speech-time is consistently *less* than
  reference speech-time. If this generalizes, the app is more likely to undercount total
  speaking time than to fabricate speech from noise.
- **The production hysteresis config (50ms speech / 300ms silence) helps** — F1 is higher than
  the no-hysteresis "raw" config in every single row, confirming those aren't just cosmetic
  defaults copied from the library's README.
- One outlier worth a closer look before trusting the pattern too far: TS3003a/Array1-01's
  37 percentage-point proportion error is much worse than every other cell — worth checking
  whether that's a genuinely harder recording or something specific to that one channel/session
  (mic placement, gain) before generalizing "far-field is ~2x worse" from it.

Caveats: n=3 meetings is a small pilot, not a statistically robust benchmark; frame-level
accuracy is reported for completeness but the proportion-error column is the one that matches
what the app's UI actually needs to get right (`DEVELOPMENT_PLAN.md` §1); `inference_wall_s` in
the CSV is Python/desktop wall-clock time and says nothing about on-device latency.

## Candidate B: MFCC + online clustering (2026-09-03)

First diarization candidate from `DEVELOPMENT_PLAN.md` §3.1 — `src/laberampel_research/mfcc.py`
(a from-scratch, checkable-by-formula MFCC implementation, not a third-party speech-features
dependency), `clustering.py` (online leader-follower clustering on cosine similarity, matching
the streaming constraint the real app has to operate under), and `diarize_baseline.py` (ties the
already-parity-confirmed VAD gate to segmentation, feature extraction, and clustering). Scored
with [simpleder](https://github.com/wq2012/SimpleDER), a standard DER implementation, rather than
a hand-rolled scorer.

**A real bug was caught and fixed before trusting any number**, worth recording because it's
exactly the kind of thing that would otherwise quietly invalidate a result: the first run fed the
clusterer the full 13-coefficient MFCC mean vector, including c0. c0 is ~log-energy (loudness),
not spectral shape, and its magnitude (~10–60) dwarfs c1–c12 (~O(1)) — left in, it dominates
cosine similarity so completely that *every* segment looks ~0.99+ similar regardless of speaker,
and the clusterer collapses almost everything into one cluster. This was caught by printing a
pairwise similarity matrix over real segments (see the diagnostic in the commit that fixed this),
not by DER alone — the first (buggy) DER numbers looked plausible (0.3–0.75) purely because
"everyone is one cluster" happens to score tolerably on meetings with one dominant talker, which
is a trap worth flagging for future work on this codebase: **a DER score alone doesn't prove the
clustering is doing anything — check `num_speakers_found` and a similarity matrix too.**

After dropping c0 (`feature_vector = coeffs[:, 1:].mean(axis=0)`) and rescaling the similarity-
threshold sweep to match the corrected range, results (full table in
`results/diarization_baseline_results.md`, `max_speakers=6` per the app's default cap):

- **DER is uniformly poor: 0.53–0.88 across every meeting/stream/threshold combination.** No
  threshold in the swept range (0.3–0.85) gets close to a usable diarization result.
- The clusterer now over-fragments instead of under-fragmenting — it hits the 6-speaker cap in
  most cells despite only 4 true speakers, meaning short-term MFCC similarity varies more with
  *what's being said* (phonetic content) than *who's* saying it, at least with this simple a
  feature (a single mean-pooled vector per ~1.5–2s chunk, no delta features, no per-session
  normalization).
- This is consistent with — and now empirically confirms rather than just assumes —
  `DEVELOPMENT_PLAN.md` §3.1's own prediction that candidate B is "noticeably worse than modern
  embeddings, especially with more than 2-3 speakers." It was expected to be beaten; it's useful
  as a measured floor, not as a candidate worth further tuning.

**Conclusion: candidate B is not viable as-is.** Further hyperparameter search on this feature
representation is deprioritized — the plan's own comparison table already predicts this ceiling,
and the more productive next step is candidate C (VAD + a real speaker-embedding model), which
needs its own model-sourcing/licensing decision before implementation, similar to the VAD library
choice earlier in this project.

## Candidate C: TitaNet-small embeddings + online clustering (2026-09-03)

Model: NVIDIA NeMo TitaNet-small (192-dim embeddings, CC-BY-4.0, ~40.3MB), obtained as a
pre-converted ONNX file from
[k2-fsa/sherpa-onnx's model releases](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models)
rather than converted in-house — full provenance and the model's actual I/O contract (read
directly from the ONNX graph, not assumed) in `research/models/PROVENANCE_titanet.md`. Feature
extraction (an 80-bin log-mel-filterbank with NeMo-specific per-feature normalization) is
delegated to the `sherpa_onnx` Python package rather than hand-rolled, specifically because
candidate B's c0 bug demonstrated how easy it is to get audio feature preprocessing subtly wrong
without an obvious symptom.

Same pipeline shape as candidate B (`diarize_embedding.py` mirrors `diarize_baseline.py`: same
VAD gate, same segmentation, same `OnlineClusterer`) so any DER difference is attributable to the
feature representation, not incidental pipeline differences. Checked the embedding
similarity spread empirically before picking a threshold sweep range (same discipline as
candidate B, after getting burned once) — TitaNet embeddings occupy a much lower, more spread-out
cosine-similarity range (~0.0–0.5) than either version of the MFCC features did.

Results (full table in `results/diarization_embedding_results.md`, same `max_speakers=6`,
`similarity_threshold` swept over 0.2–0.5):

- **Best DER: 0.289** (TS3003a, Mix-Headset, threshold=0.4) — a real, measured improvement over
  candidate B's best of 0.53. Most Mix-Headset conditions land in the 0.29–0.37 range.
- **Still hits the 6-speaker cap in nearly every cell**, same over-fragmentation pattern as
  candidate B — but DER is much better despite it, meaning the spurious extra clusters are more
  often genuine same-speaker sub-splits than random noise. The clustering *policy* (not just the
  features) looks like a real opportunity for further improvement, independent of which feature
  representation is used.
- **TS3003a/Array1-01 is still clearly the hardest condition** (DER 0.59–0.76) — consistent with
  it being the outlier in the VAD-only benchmark too. Not investigated further per instruction to
  deprioritize that specific outlier, but it's worth noting the same file keeps being the hardest
  across two independent evaluations, not just noise in one run.

**Conclusion: candidate C clearly beats candidate B and is the more promising direction**, though
neither is close to a shippable DER yet, and the shared over-fragmentation issue suggests the
clustering policy itself (not just B vs. C's feature choice) is a real lever left untried.

## Clustering policy tuning: a post-hoc merge pass (2026-09-03)

Both B and C hit the 6-speaker cap in nearly every file despite 4 true speakers. Tested one fix:
`clustering.merge_similar_clusters` (`evaluate_clustering_policy.py`), a batch/offline
consolidation pass run *after* each file finishes — union-find over the found clusters'
centroids, merging any pair above `merge_threshold`. `similarity_threshold` held fixed per
candidate (B=0.5, C=0.4, representative values from the earlier sweeps) so only the merge pass's
effect is isolated. `merge_threshold` ranges (B: 0.6/0.7/0.8, C: 0.4/0.5/0.6) were picked after
inspecting real pairwise centroid similarities on an over-fragmenting file per candidate, not
guessed — full table in `results/clustering_policy_results.md`.

**Caveat applied before reading any of this as "improvement":** merging can trivially collapse
many clusters down to 1 or 2, and per the lesson from candidate B's c0 bug, a near-single-cluster
hypothesis can score deceptively well on DER for files with one dominant talker. So results below
are reported two ways: the raw DER change, and the DER change restricted to rows where the merged
cluster count landed within 1 of the true count (4) — i.e., excluding degenerate collapses to
distinguish genuine consolidation from accidentally-lucky trivialization.

- **Candidate B: merging helps, genuinely, not just via degenerate collapse.** At
  `merge_threshold=0.6-0.7`, even restricted to the "found count within 1 of true" rows, DER
  improved on every file checked: ES2002a/Array1-01 0.876→0.697, IS1000a/Mix-Headset
  0.735→0.593, TS3003a/Mix-Headset 0.672→0.563, TS3003a/Array1-01 0.774→0.767 (marginal). Some of
  the *largest*-looking gains in the raw table (e.g. ES2002a/Mix-Headset 0.674→0.609, IS1000a/
  Array1-01 0.630→0.539) come from collapsing to 1 cluster — real DER improvements per the
  metric, but not evidence the clustering itself got smarter, so weighted less here.
- **Candidate C: merging is a mixed bag, not a clear win**, at the thresholds tried. Restricted to
  plausible cluster counts: TS3003a/Mix-Headset and ES2002a/Mix-Headset improved slightly
  (0.289→0.285, 0.331→0.301), but IS1000a/Mix-Headset and IS1000a/Array1-01 got *worse*
  (0.370→0.467, 0.405→0.475). TitaNet embeddings already occupy a lower, more separated
  similarity range than MFCC means did (see "Candidate C" above); the merge thresholds tried here
  may simply be too aggressive for that scale and worth a lower range in a future pass, rather
  than concluding merging doesn't help C at all.

**Conclusion: the merge pass is a genuine, low-cost win for candidate B, and an open question
(not yet a win) for candidate C** — different enough behavior between the two that the "right"
clustering policy is not a single fixed answer independent of the feature representation. Not
pursued further this round: a proper per-candidate merge-threshold sweep (rather than the 3
values tried per candidate here) and combining merge tuning with a re-sweep of
`similarity_threshold` (both were held fixed here to isolate the merge effect, which leaves the
two-parameter joint optimum unexplored).

## Known speaker count (2026-09-03)

Project decision (`DEVELOPMENT_PLAN.md` §9, decision 1, revised): the app will ask the user for
an expected speaker count at session start (default 3) instead of silently auto-discovering
speakers up to a loose cap of ~6. Per the owner's explicit direction, this closed out further
B/C/D comparison — candidate C (TitaNet embeddings) is the chosen approach going forward, at
whatever tuning level was already reached, not a further-optimized one.

Before locking in the reasoning, checked one thing empirically rather than assuming it:
does giving the clusterer the *right* speaker count (instead of the old loose cap) also fix the
over-fragmentation problem from "Candidate C" above, on its own? `evaluate_known_speaker_count.py`
ran candidate C (similarity_threshold=0.4, no merge pass) with `max_speakers` set to the AMI
pilot's true count (4, every meeting here), the app's actual default (3 — a deliberate
under-estimate for these particular files, a realistic case since real users will sometimes guess
wrong), and the old cap (6), for comparison. Full table in `results/known_speaker_count_results.md`.

**It mostly doesn't fix accuracy — average DER across the 6 files is essentially unchanged:
0.416 (true count 4) vs. 0.416 (default 3) vs. 0.417 (old cap 6).** Per-file results are mixed,
not uniformly better: most files improve slightly with a tighter count (e.g. ES2002a/Array1-01
0.518→0.509), but not all (TS3003a/Mix-Headset gets slightly *worse*, 0.289→0.305). This is
consistent with the clustering-policy finding above — merely limiting the cluster count doesn't
reliably improve clustering quality on its own; it just controls how many labels the system is
allowed to invent.

**The decision to ask for a speaker count still stands, on different grounds than accuracy:**
it makes the number of speakers *shown* to the user reliably match what they were told to expect,
which matters for a usable UI independent of the underlying per-frame DER, and it sets up the
planned speaker-naming feature. Worth being explicit that this is a product/UX justification, not
an accuracy one — the DER hope didn't pan out on this pilot, and pretending otherwise would
misrepresent what was actually measured.

## Global re-clustering vs. the shipped online clusterer, and a product metric (2026-09-07)

`DEVELOPMENT_PLAN.md` §29.2. Two additions: `src/laberampel_research/share_error.py` -- the
identity-matched per-speaker *share* error the plan's §1 always named as the product metric but
nothing had computed (Hungarian-matched on overlap, so a slot with the right amount of time but the
wrong person scores as wrong; unit-tested in `tests/test_share_error.py`) -- and
`scripts/compare_clustering_policies.py`, which re-assigns the *same* cached TitaNet embeddings
(same VAD/chunking, K = true count) with the shipped `OnlineClusterer` vs. global re-clustering
policies. Result (`results/clustering_policy_global_vs_online.md`): balanced global methods
(complete linkage, spherical k-means) improve share error modestly (8.6 -> 6.0-6.6 pp mean) and
DER barely (0.437 -> 0.42-0.43); average-linkage AHC is a trap (21 pp, degenerate partitions);
and the table-mic condition stays at DER ~0.50 regardless of policy -- segmentation and input
quality, not clustering, are the lever. Embedding caches land in `data/cache/` (gitignored).

## 5-6 speaker evaluation set, composed from AMI headset channels (2026-09-07)

`DEVELOPMENT_PLAN.md` §29.4 W0.2. Every AMI scenario meeting has exactly 4 participants, so no
amount of extra AMI meetings can test the group size this app is built for. AMI does ship one
close-talk channel *per participant* plus exact turn annotations, so
`src/laberampel_research/compose_sessions.py` + `scripts/build_multispeaker_set.py` schedule real
utterances from different people onto one timeline: four ~10-minute sessions (`mixed5`, `mixed6`,
`male5`, `dominant5`) with ground truth exact by construction, deliberately unequal talk shares,
and one deliberately-hard all-male session standing in for the similar-voices conflation case §17
hit in real use. Audio comes from `scripts/fetch_ami_headsets.sh` (12 channels, ~530MB);
everything derived lands in the gitignored `data/composed/`.

Honest limits: these are close-talk channels, so a composed session is a *clean* condition, and
cross-meeting speakers each carry their own room acoustic. That is precisely why the far-field
step (replay through a speaker, re-record with the phone on a table) is separate and still open.

## Speaker count: cap vs. prior (2026-09-07)

`scripts/evaluate_speaker_count_prior.py` (results: `results/speaker_count_prior.md`) swept the
overflow margin that turns the user's speaker count from a hard ceiling into a prior the clusterer
may overrule. Scored the way the app displays it (2 s minimum before a speaker row is shown,
percentages renormalised over what's visible). The shipped 0.15 was chosen from that table.

## Ceiling measurement: pyannote segmentation (2026-09-07)

`scripts/measure_pyannote_ceiling.py` (results: `results/pyannote_segmentation_ceiling.md`) runs
sherpa-onnx's own offline `OfflineSpeakerDiarization` -- pyannote segmentation-3.0 plus the same
TitaNet embedding model the app already ships -- as an upper bound on what better *segmentation*
could buy. Offline and whole-recording, so it is a ceiling, not a shippable design. Model
provenance: `models/PROVENANCE_pyannote_segmentation.md`, fetched by
`scripts/fetch_pyannote_segmentation.sh`.

## Corpora beyond AMI, and a Python-only way to fetch them (2026-09-09)

`DEVELOPMENT_PLAN.md` §30. AMI carried every number this project ever published, and it has two
structural limits no amount of extra AMI meetings can fix: **every scenario meeting has exactly
four participants**, and its far-field condition is a *ceiling-mounted* array in a purpose-built
instrumented room, which §29.7 already suspected might be the wrong proxy for a phone lying on a
table. Three corpora were added to break both limits, each covering a different axis:

| corpus | what it adds | condition | speakers | pulled |
|---|---|---|---|---|
| **ICSI** | real conversation at the target group size | close-talk headset mixdown | 5–7 | 6 meetings, 6.5 h |
| **AISHELL-4** | a real microphone array *on a meeting table* | far-field, 3 room sizes | 5–7 | 6 sessions, 3.8 h |
| **LibriCSS** | §29.4 W0.3's replay experiment, already done | far-field, loudspeaker replay in a real room | 8 | 8 sessions, 1.3 h |

Each has a `data/<corpus>/PROVENANCE.md` recording source, licence (CC BY 4.0 for ICSI and
LibriCSS's LibriSpeech lineage, CC BY-SA 4.0 for AISHELL-4), what was pulled and why, and — the
part worth reading before quoting any number — the caveats. In short: ICSI is *clean*, so an ICSI
number says nothing about far-field; AISHELL-4 is *Mandarin*, and TitaNet-small is an English
model; LibriCSS is *replayed read speech*, an acoustic test rather than a behavioural one.

### Fetching, with Python and nothing else

`src/laberampel_research/dataset_fetch.py` is standard library only — no `requests`, no
`huggingface_hub`, no `curl` subprocess — so every corpus is obtainable on a machine that has this
repo and a network connection:

```bash
PYTHONPATH=src .venv/bin/python scripts/fetch_icsi.py       # ~750 MB
PYTHONPATH=src .venv/bin/python scripts/fetch_aishell4.py   # ~1.5 GB
PYTHONPATH=src .venv/bin/python scripts/fetch_libricss.py   # ~470 MB transferred out of a 6 GB archive
PYTHONPATH=src .venv/bin/python scripts/index_ami.py        # no download; describes AMI the same way
```

Downloads resume, are checksummed into `SHA256SUMS.txt`, and **fail loudly on a short read** —
that last one is not decoration: the first version of `download()` renamed a truncated file into
place without complaint, which `tests/test_dataset_fetch.py` caught by cutting a response off
mid-transfer. A truncated WAV does not crash anything; it just quietly scores as a worse pipeline.

`HttpFile`/`open_remote_zip` make a remote zip seekable over HTTP range requests, so
`fetch_libricss.py` pulls 8 sessions out of a 6 GB archive by transferring the members it wants
plus bounded read-ahead. The test asserts on bytes actually served, not just on correctness.

### One index, one scorer

Each fetcher writes `data/<corpus>/index.json` (session, wav, rttm, speaker count, duration,
**condition**), with audio normalised to the app's own format — mono, 16 kHz, 16-bit — and ground
truth normalised to RTTM from whatever the corpus shipped (AISHELL-4 already RTTM, ICSI's NXT XML
via `icsi_labels.py`, LibriCSS's TSV via the fetcher). `corpus_index.py` reads that, so
`scripts/evaluate_external_corpora.py` scores AMI, ICSI, AISHELL-4 and LibriCSS identically —
the app's 2 s display filter, then identity-matched per-speaker share error, plus DER. Adding a
fifth corpus (VoxConverse and DiPCo were checked and are usable) costs a fetcher and nothing else.

Multi-channel corpora keep **one channel**, never a mix: a phone has one microphone, and averaging
an array is a crude beamformer that would flatter exactly the condition this data exists to
measure honestly.

Results: `results/external_corpora.md` (all four corpora, the shipped policies) and
`results/external_corpora_ceiling.md` (the offline pyannote-segmentation ceiling on the two
far-field corpora — run separately because it costs roughly twenty times as much compute as
everything else in the sweep, and see `DEVELOPMENT_PLAN.md` §30.6 for what it settled).

## Backlog the corpora made answerable (2026-09-09)

Four scripts, all reading `data/<corpus>/index.json` so they work on any corpus that has been
fetched. Full discussion in `DEVELOPMENT_PLAN.md` §30.8.

| script | question | result file |
|---|---|---|
| `compare_vad_modes_far_field.py` | Does the VAD lose far-field speech? (§29.4 W1.4, offline half) | `vad_modes_far_field.md` |
| `compare_embedding_models.py` | Is TitaNet-small the right embedding model? (§27 Thread A) | `embedding_model_sweep.md`, `embedding_model_confirmation.csv` |
| `analyze_session_drift.py` | Does accuracy decay over a long session? | `session_drift.md` |
| `make_composed_fixture.py` | (no question — cuts the 5-speaker on-device test fixture) | `app/src/androidTest/assets/composed5_fixture.*` |

Three findings worth knowing before reading any of them:

- **The VAD, not the clusterer, is where far-field speech is lost**: 71.2 % speech recall on
  AISHELL-4's real table array, against 95.9 % on close-talk. The "filter more noise" modes make
  it far worse (54 %, 36 %), so they are a noisy-room trade, never a default.
- **3D-Speaker's ERes2Net beats the shipped TitaNet-small** on both far-field sets (LibriCSS
  2.6 → 1.5 pp, DER 0.222 → 0.143) while being 12 MB smaller, and wins on all three corpora in the
  realistic "nobody changed the default count" case. Not shipped: it would invalidate every
  remembered speaker profile, which is an owner decision — see
  `models/PROVENANCE_embedding_candidates.md`.
- **Accuracy does not decay with session length** (12 sessions, both policies, flat or improving
  from 10 minutes on). What looked like long-session drift in §30.5 is a *re-clustering* failure
  that arrives in the first 15 minutes on some sessions and can persist — an open question, not a
  closed finding.

`compare_embedding_models.py` downloads its candidates on first run (~80 MB, gitignored,
provenance in `models/PROVENANCE_embedding_candidates.md`). `analyze_session_drift.py --from-csv`
re-renders its tables without recomputing hours of clustering.

## The embedding model changed (2026-09-09)

The app and this harness both use **3D-Speaker's ERes2Net** now, not TitaNet-small
(`DEVELOPMENT_PLAN.md` §30.9). Practical consequences for anyone running these scripts:

- `laberampel_research.speaker_embedding` (was `titanet_embedding`) defaults to the shipped model.
  `models/nemo_en_titanet_small.onnx` stays so pre-swap results remain reproducible.
- **Embedding caches are keyed by model name.** `data/cache/external_embeddings/<model>/...` --
  a flat cache would silently serve the previous model's vectors after a swap, and every number
  downstream would be quietly wrong.
- Every result file written before 2026-09-09 was measured with TitaNet-small. That includes
  `external_corpora.md`, `external_corpora_ceiling.md`, `session_drift.md` and everything older.
  `reclustering_windows.md` and `embedding_model_confirmation.csv` are the ERes2Net ones.
- `compare_reclustering_windows.py` is why `RECLUSTER_WHOLE_SESSION` is now off by default: with
  this model, whole-session re-clustering roughly doubles share error at 5-7 speakers, while still
  winning at eight.
