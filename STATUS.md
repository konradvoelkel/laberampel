# Laberampel — Project Status

_Last reviewed: 2026-09-07. This file documents where the project actually stands, based on the
code in this repository — not on what's planned or discussed elsewhere. See `DEVELOPMENT_PLAN.md`
for the full roadmap, architecture, and decisions log; this file is the current-state snapshot._

## Bottom line

Phases 0–2 are done and on-device verified, including a real multi-person live test session on
the owner's physical device (2026-09-04, reported successful). Phase 3 (aggregation + UI), a
first pass of Phase 4 (privacy hardening), and a first pass of Phase 5 (settings, accessibility,
release-signing scaffolding) are now also done — see `DEVELOPMENT_PLAN.md` §4 for full detail on
each, including exactly what's still open. The UI has since been rebuilt around idiomatic
Material 3 components (§10.2, also 2026-09-04) — the "settings, accessibility" work above still
stands functionally, but its *visuals* are now the redesigned ones, not what's described in git
history before this rebuild. A real launcher icon (§10.3, replacing the unedited Android Studio
template) was also added the same day. Also 2026-09-04: the long-deferred AGP/Kotlin/Gradle
version bump (AGP 9.3.0, Kotlin 2.4.10, Gradle 9.7.1, compileSdk 37/targetSdk 36) is done — see
§12 — which surfaced a genuinely serious finding (the vendored ONNX Runtime/sherpa-onnx native
libraries failing a real 16KB-page-size compatibility check on the physical device, a current
Google Play submission requirement) that was then **fixed the same day** (§13): `onnxruntime-android`
bumped to 1.28.0, chosen empirically over the newer 1.29.0 after that version turned out to
introduce its own real regression (a Microsoft telemetry SDK writing a log file to the cache dir,
caught by `PrivacyStorageAuditTest`). Editable speaker labels (§11.1) were also added the same
day, then fixed again per owner feedback after testing: names no longer get wiped on a Stop →
Start cycle.

**Later the same day, a second wave of work** closed out the "suggested next steps" list this file
used to end with: the rest of automated UI/screenshot testing (§10.1), a labeled diarization-
accuracy regression test against real AMI meeting audio (§6), the `strings.xml` locale-mix fix
(§10.2), and — after a design discussion with the owner, not a silent build — cross-session
speaker re-identification (§11.2). Battery/thermal profiling and the release keystore/Play Console
work were deliberately held back at the owner's request; ready-to-run prep for both is in
`DEVELOPMENT_PLAN.md` §14. See that file's §10.1/§11.2/§14 for full detail — this section is a
summary, not the record.

**2026-09-05**: a research task (scheduled, cloud-run) on whether stereo/multi-mic positional
tracking could improve speaker disambiguation — answer was no, not with a phone's own mics,
recorded in `DEVELOPMENT_PLAN.md` §18. Then a larger owner-requested pass, all in
`DEVELOPMENT_PLAN.md` §19–§23: the clustering threshold is now adjustable **live** during a
running session via a new hand-drawn rotary-knob control (§19), per-speaker **color** is now
configurable the same way names already are and persists forever once a speaker is remembered
(§19, via a new off-the-shelf Material color-picker dependency), a genuinely stale doc comment and
a real gap were fixed alongside that (a remembered speaker's name wasn't actually being restored
automatically on re-match, despite §11.2 having shipped the feature that made it possible), a
debug-build-only battery/thermal field-test logger was added with a structural (source-set, not
just flag) guarantee it can't ship in release (§20), a real alignment bug in the launcher icon's
speech-bubble tail was found, fixed, and visually re-verified, with the dependent store-listing
PNGs regenerated (§21), a test-data calibration plan was prepared (fetch script + threshold-sweep
script) but deliberately **not run** (§22), and an open, unresolved discussion about a possible
bespoke small speaker-embedding model was recorded as exactly that — an open question, not a
decision (§23). **Later the same day**: an emulator was actually spun up in this environment to
verify §19/§20's new code rather than leave it checked in against only a read-through — found and
fixed one real pre-existing break in the process (`MainActivityUiTest` still referenced the
removed `Slider`'s id) and added 3 new instrumented + 6 new unit tests specifically for the
knob/color/profiler features; all 18 instrumented and 32 unit tests pass (§24).

**Still 2026-09-05, a further pass**: fixed a real bug the owner found on-device (a noise/echo
blip could permanently occupy a speaker slot, §25, 41 unit tests now); ran the previously-prepared
test-data calibration sweep (§22) at the owner's go-ahead — a useful negative result, not a new
recommended threshold (see §22); reviewed two of the owner's own old student theses for prior art
(§26), surfacing a real external benchmark (pyannote's own pipeline: ~15.9% DER vs. Laberampel's
measured 28.9%) and a documented PyTorch/TorchScript export dead end worth not rediscovering; and,
after digging into *why* that gap exists, wrote a full ordered implementation plan (§27, nothing
built yet) for closing part of it — three threads (embedding swap, joint segmentation model,
distillation), cheapest/most-certain first, each with explicit stop/go gates.

**2026-09-07**: an `/architecture` review of the whole project flagged two things, both remedied
same-day (`DEVELOPMENT_PLAN.md` §28): a real drift risk where the "Remember this speaker" consent
dialog's "5 days" retention wording was a separate literal from `SpeakerProfileStore`'s actual
retention constant (fixed structurally — the string is now formatted from
`SpeakerProfileStore.RETENTION_DAYS` at display time, so it can no longer say something false about
the policy); and a consolidated cross-reference table for the diarization/slot-behavior tunables
that were scattered across `OnlineClusterer`/`SegmentAccumulator`/`AudioCaptureService`/
`MainActivity` with only per-constant documentation and no single place tying together what's
empirically known about how they interact (the recurring "clusterer fills whatever capacity
`max_speakers` gives it" pattern from §3.2/§17/§22). No defaults changed, no behavior changed
beyond the consent-string fix — this was a documentation/drift-risk pass, not new tuning.

**2026-09-07, later**: the owner asked what it would take to reach an *actually working product*
(near-accurate shares for ~5 people, an "Apple-style clear" screen). Answered with a full
product plan, `DEVELOPMENT_PLAN.md` §29, which **supersedes §27's ordering**. It rests on one new
measurement made the same day (§29.2, `research/scripts/compare_clustering_policies.py`,
`research/results/clustering_policy_global_vs_online.md`): re-assigning the *same* TitaNet
embeddings with global re-clustering instead of the shipped commit-instantly `OnlineClusterer`
helps the product metric only modestly (identity-matched per-speaker share error 8.6 -> 6.0-6.6
pp mean; DER 0.437 -> 0.42-0.43), while naive average-linkage AHC is a trap (21 pp). The table-mic
condition stays at DER ~0.50 whatever the clusterer -- so segmentation/input quality, not
clustering, is the lever, reversing §27's A-before-B order. Also new: `share_error.py`, the
per-speaker share-error metric §1 always asked for but nothing computed until now (unit-tested,
3 tests), and `research/data/cache/` (gitignored) for per-file embedding caches. No app code
changed.

**2026-09-07, third pass -- §29 execution begins** (`DEVELOPMENT_PLAN.md` §29.7 is the full log).
At the owner's explicit go-ahead on four items (pyannote model download, AMI headset-channel fetch,
keystore generation, speaker count as a prior) and explicit refusal of two (recording a consented
group session; hiding the rotary knob and VAD sensitivity under "Advanced"):

- **The speaker count is now a prior, not a cap.** `OnlineClusterer` takes `expectedSpeakers` plus a
  separate `hardMaxSpeakers`; past the estimate, each further speaker is progressively harder to
  create (margin 0.15, swept and measured, not guessed). This finally addresses the "clusterer
  fills whatever capacity it is given" pattern §3.2/§17/§22/§28 kept rediscovering. On the new
  5-6 speaker sessions, a five-person conversation left at the app's default of 3 improves from
  **14.5 pp to 9.1 pp** mean per-speaker share error, and shows 4.2 speakers instead of 3.
  On-device, `DiarizationAccuracyTest`'s overlap against AMI ground truth rose **0.731 -> 0.893**.
- **First evaluation data at the right group size.** Four ~10-minute 5-6 speaker sessions composed
  from AMI's individual headset channels, ground truth exact by construction, including a
  deliberately-hard same-gender set standing in for §17's conflation case.
- **The pyannote-segmentation ceiling was measured** (§29.4 W1.1): it cuts DER by about a third
  (0.437 -> 0.295; table mic 0.503 -> 0.344) but is **not** better on the metric the product
  displays, per-speaker share, on the table-mic condition (10.0 pp vs the shipped 9.8 pp). Gate
  recorded as "not yet", and the large Android port deliberately **not** started.
- **Two silent capture failures fixed** (§29.4 W4.2): a negative `AudioRecord.read` used to spin
  the loop forever while the UI said "Listening -- silence", and Android 10+ mic-silencing (a call
  or another app taking the mic) was invisible. Both now surface as explicit states, with the mic
  problem outranking the speech/silence line. Screen also stays on during a session.
- **Release keystore generated and verified** (§14.2) -- outside the repo, gitignored properties,
  confirmed by building a signed release APK and checking `apksigner` against `keytool`'s
  fingerprint. **The owner still needs to back up the `.jks` and its password.**
- **The research harness moved to Python 3.13** (owner's preference); the 3.11 pin had outlived its
  reason. VAD parity re-confirmed exact (0/625 mismatches) before trusting anything on it.

- **Periodic whole-session re-clustering shipped** (`SessionClusterer`): the session's embeddings
  are kept in memory (never on disk) and every assignment is re-derived every 10 s, so an early
  mistake stops being permanent. Fresh clusters are matched onto `OnlineClusterer`'s slot ids, so
  remembered speakers, names and colours are untouched. On the composed 5-6 speaker sessions at the
  app's default estimate this improves 9.1 pp to 6.1 pp; on the real-audio on-device fixture the
  chain now reads 0.731 (old hard cap) -> 0.893 (prior) -> 0.947 (prior + re-clustering).
- **The speaker list no longer flickers**, plus an honest "Learning voices…" warm-up state and a
  highlight on whoever is speaking now; the screen stays on during a session.

**2026-09-09 -- three new evaluation corpora, and the first numbers that are not AMI's**
(`DEVELOPMENT_PLAN.md` §30). Every accuracy claim in this project's history came from AMI, which
has four participants in every scenario meeting and a *ceiling-mounted* array standing in for a
phone on a table -- a proxy §29.7 itself flagged as possibly wrong. Three corpora were fetched with
Python-only scripts (`research/scripts/fetch_{icsi,aishell4,libricss}.py`), normalised into one
index format, and scored by one script alongside a re-indexed AMI so the comparison is like for
like: **ICSI** (6 real 5-7 person meetings, CC BY 4.0), **AISHELL-4** (6 sessions of a real 8-mic
array *on a meeting table*, 5-7 speakers, CC BY-SA 4.0) and **LibriCSS** (8 sessions of
loudspeaker replay into a real room, 8 speakers, exact labels -- §29.4 W0.3's experiment already
performed by someone else). 38 sessions, 17.7 h.

The headline is reassuring and specific: on a *real* table array with 5-7 people, told the count,
the app scores **4.9 pp** mean per-speaker share error against AMI's ceiling-array **5.2 pp** with
only four people -- so the far-field penalty earlier numbers kept measuring is not a general
property of far-field audio. Room size, not clustering, is the strongest predictor on that set
(1.0-2.6 pp in small rooms, 4.8-8.8 pp in medium and large ones). Overlap moves DER but barely
moves the product metric (LibriCSS 0-40 % overlap: 1.9-3.5 pp share error, DER 0.144 -> 0.294),
which is the second independent piece of evidence against §29.4 W1.2's premise. Periodic
re-clustering earns its place most where the group is largest (LibriCSS at the default estimate:
12.1 pp -> 7.5 pp). Full tables, caveats and the per-corpus provenance are in §30 --
**the caveats matter**: ICSI is a clean close-talk mixdown, AISHELL-4 is Mandarin scored with an
English embedding model, and LibriCSS is replayed read speech, not conversation.

The fetch layer is standard library only (no `requests`, no `huggingface_hub`, no `curl`), with
resumable checksummed downloads and a remote-zip reader that pulls 8 LibriCSS sessions out of a
6 GB archive over HTTP range requests. Its own tests caught a real defect on the first run:
`download()` renamed a **truncated** file into place when a connection closed early, which would
have shown up only as slightly worse accuracy numbers, forever.

**2026-09-09, second pass -- working the backlog the corpora unblocked** (`DEVELOPMENT_PLAN.md`
§30.8). Four questions that were unanswerable with AMI alone, plus the two §29.4 W3/W0.5 items
that were still open:

- **The VAD, not the clusterer, is where far-field speech is lost.** Speech recall on AISHELL-4's
  real table array is **71.2 %** against 95.9 % on close-talk -- nearly three seconds in ten never
  reach the embedder, which is share error no clustering change can recover. The "filter more
  background noise" modes make it much worse (54 %, 36 %), so they are now described as noisy-room
  trades with a stated cost, and nothing defaults to them. The on-device half of that comparison
  (VOICE_RECOGNITION vs UNPROCESSED vs MIC) is now runnable: the capture source is a debug-build
  setting, so one room can be recorded three times without three builds.
- **A better embedding model exists and is 12 MB smaller.** 3D-Speaker's ERes2Net beats the
  shipped TitaNet-small on both far-field sets (LibriCSS 2.6 -> 1.5 pp mean share error, DER
  0.222 -> 0.143) and on all three corpora in the realistic case where nobody changes the default
  count. **Not shipped, and it is the owner's call**: swapping the model invalidates every
  remembered speaker profile, which needs an explicit migration and touches §11.2's consent
  design. Two WeSpeaker models were tried and rejected.
- **Accuracy does not decay over a long session** (12 sessions, both policies, flat or improving
  from 10 minutes to the end), so §29.4 W4's 45-minute field run is not threatened by drift. What
  §30.5 called a long-session outlier is really a **re-clustering failure** that shows up in the
  first 15 minutes on some sessions (17.6 pp against the incremental pass's 2.8) -- an open
  question, not a closed finding.
- **An on-device accuracy test at five speakers, asserting share error** rather than the old
  purity proxy: a 120 s composed fixture, slots matched to speakers by time overlap. Measured
  6.4 pp mean / 8.0 pp worst on the emulator, showing exactly 5 speakers for a true 5.
- **W3's remainder shipped**: count chips under "Who's in the conversation?" instead of a +/-
  stepper, genuinely distinct before/during/after states with a "New session" way out, a landscape
  layout for a phone lying sideways on a table, screen dimming after three minutes (any touch
  restores it, switchable in Settings), and a copy pass that removed the last internal vocabulary
  from the product UI.

**2026-09-09, third pass -- the embedding model was swapped** at the owner's go-ahead
(`DEVELOPMENT_PLAN.md` §30.9). The app now bundles 3D-Speaker's ERes2Net instead of NeMo's
TitaNet-small. On-device, the five-speaker share error improved from 6.4 to **5.4 pp** mean (worst
8.0 -> 6.9), the AMI four-speaker overlap from 0.893 to **0.915**, and the release APK shrank from
238 MB to **215 MB**. Four things the swap dragged in, all of them worth knowing:

- **Licensing (§27 Phase 0) passes.** 3D-Speaker is Apache 2.0; the checkpoint is VoxCeleb2-trained,
  which is not new exposure -- NVIDIA's own card lists VoxCeleb1+2 among TitaNet's training data, so
  the app has shipped a VoxCeleb-trained model since Phase 2. Attribution updated in the in-app
  licences screen, `THIRD_PARTY_PROVENANCE.md` and the vendored-deps fetch script.
- **Remembered speakers migrate rather than break.** Profiles now carry the model that produced
  them; ones from another model are deleted at launch and the person is told once, because keeping
  them would eventually match a stranger *under a remembered name*. Two new instrumented tests.
- **A model difference that would have been a real bug**: ERes2Net returns 192 NaNs for a
  too-short segment where TitaNet refused outright, and one NaN embedding would have collapsed
  every speaker into slot 0 for the rest of a session. Caught by the harness's own test on the
  first run; both wrappers now reject non-finite vectors.
- **Whole-session re-clustering is off by default now**, reversing part of §29.4 W2: an on-device
  test failed, and 20 sessions of follow-up measurement showed re-clustering roughly doubles share
  error on 5-7 speaker table-mic audio with the new model, while still winning at eight speakers.
  `RECLUSTER_WHOLE_SESSION = false` is a default, not a deletion -- **this is the part the owner
  should sanity-check.**

**2026-09-10 -- field report: two ten-year-olds counted as one person** (`DEVELOPMENT_PLAN.md`
§30.10). The owner ran a session with their ten-year-old twins, one boy and one girl, and the app
merged them, "even with very low threshold values."

- **A copy bug of this project's own making pointed the wrong way.** §30.8's plain-language hint
  under the threshold knob said "Turn up if one person is being split into two. Turn down if two
  people are being merged into one" -- backwards. The threshold is the bar to *join* an existing
  speaker, so turning it **up** splits and **down** merges. Fixed and reinstalled on the device.
- **The substantive cause is children, not twins.** Measured on speechocean762 (CC BY 4.0, 250
  speakers, ages 6-43, none of them twins): two *unrelated* nine-to-eleven-year-olds are about
  three times more likely to merge at the shipped threshold than two unrelated adults (17 % of
  pairs vs 6 %). Mixed gender does not help at that age (0.288 vs 0.293 cross-similarity) -- the
  voice differences adults rely on mostly arrive at puberty.
- **A threshold does exist**: no pair was unseparable, and 0.5-0.55 is the band for a room of
  children against 0.4 for adults. The cost is quantified too -- at 0.55, 11 % of a child's own
  utterance pairs also fall below the bar, so pushing further starts splitting one child in two.
- Incidentally this re-validates the ERes2Net swap from another angle: it merges 48 child pairs
  where TitaNet merged 89.

The 0.4 default is unchanged (it is right for adults). Left as an open design question for the
owner, not built unilaterally: the app could *detect* this signature -- best-match similarities
sitting just above the threshold -- and say so, or adapt.

**2026-09-10, second pass -- the app now says when a row is probably two people**
(`DEVELOPMENT_PLAN.md` §30.11), at the owner's request following the twins field report. A row whose
segments fall into two internally-tight groups that don't resemble each other gets a line: *"Might
be two people. If so, turn 'Telling voices apart' up in Settings."* The bar was measured against 134
genuinely-merged pairs and 73 genuinely-single slots -- **79 % caught, 1 % false alarms** -- and the
detector is advisory only: nothing in the pipeline reacts to it, and a flag is never withdrawn
mid-session so the warning can't blink. Worth knowing: the first version of that measurement assumed
every slot the pipeline produced was correct, which filed true positives as false alarms and made a
working detector look useless (41 % / 16 %); using the ground truth that was already on disk turned
it into 79 % / 1 %.

Test counts: **60 unit**, **24 instrumented** (all passing on the API 36 emulator), **45
research-harness**.

**2026-09-15 -- APK size** (`DEVELOPMENT_PLAN.md` §30.12): per-ABI splits and R8 take the APK a
Pixel actually installs from 215 MB to **78 MB** (release) / 91 MB (debug); the App Bundle is
96 MB. The R8-minified release was verified by driving it on the emulator (session, model load
through JNI, Settings), not just by the debug-variant test suite. Install the `app-arm64-v8a-*`
slice on a phone; the universal APK still exists as the fallback.

## What exists in the app

`app/src/main/java/com/example/laberampel/`:

- **`AudioCaptureService`** — foreground service, continuous 16kHz capture, Silero VAD gate
  (parity-confirmed against the Python port, 625/625 frames exact match, re-verified on physical
  hardware 2026-09-04 — see `research/README.md` "Cross-platform parity"). Speech frames feed
  `SegmentAccumulator` → `TitaNetEmbedder` → `OnlineClusterer` → `SpeakerTimeAggregator`, exposing
  both `isSpeechDetected` and `speakerDurationsMs` as `StateFlow`s.
- **`SegmentAccumulator`**, **`OnlineClusterer`**, **`TitaNetEmbedder`**, **`SpeakerTimeAggregator`**
  — the segmentation/embedding/clustering/aggregation pipeline. `OnlineClusterer` gained
  `seed()`/`currentCentroids()` 2026-09-04 (§11.2, pre-populated slots for remembered speakers) and
  an `evictableSlot` parameter on `assign()` 2026-09-05 (§25) so a noise/echo blip that claimed a
  slot can be reclaimed by a genuinely new speaker once every slot is full, instead of blocking
  that speaker out for the rest of the session — `AudioCaptureService.findEvictableSlot` decides
  which slot (if any) qualifies, `OnlineClusterer` itself stays agnostic about why.
- **`SpeakerProfileStore`** (2026-09-04, §11.2) — the one deliberate, opt-in exception to
  "nothing survives closing the app": on-device, `EncryptedFile`-encrypted (Keystore-backed AES256-
  GCM), capped at 8 profiles, 5-day rolling retention swept once per launch. Nothing in the
  ordinary pipeline calls it; it's only ever written to via `MainActivity`'s explicit "Remember
  this speaker" + consent-dialog flow. `SpeakerProfile` gained an optional `preferredColor` field
  and the store a `updateColor()` method 2026-09-05 (§19) — the "attach my favourite color to this
  speaker forever" feature; null-safe for any profile saved before this field existed.
- **`MainActivity`** — speaker-count stepper (default 3), start/stop, live speech/silence status,
  proportional per-speaker cards with duration + percentage, an empty-state placeholder when
  nobody's spoken yet, a "speaker cap reached" hint once the found-speaker count hits what the
  user was asked for, and a frozen "Session summary" view after stop instead of the list being
  cleared. A persistent in-app privacy note is always visible. Fairness-indicator styling
  decision: per-speaker distinguishing colors, not a literal red/yellow/green traffic light — see
  `DEVELOPMENT_PLAN.md` §9 decision 5. Also has a Settings dialog for VAD sensitivity and the
  clustering similarity threshold, and a fixed accessibility bug (the record/stop button's
  `contentDescription` was static, so TalkBack always announced "record" even while the button
  read "Stop"). **Rebuilt around idiomatic Material 3 components 2026-09-04** (§10.2 below): a
  `MaterialToolbar` top app bar (settings moved there from a floating button that used to overlap
  the speaker-count row — that bug is now structurally impossible, not just patched), an
  `ExtendedFloatingActionButton` for record/stop, `MaterialCardView` + `LinearProgressIndicator`
  per speaker row, `MaterialAlertDialogBuilder` + a real `Slider` for settings, and M3 outlined
  icon buttons for the stepper. Verified on-device end-to-end (screenshots sent to the owner):
  launch → live session with real multi-speaker data → stop → session summary → settings dialog —
  no crashes throughout. **Cross-session remember/forget (new, 2026-09-04, §11.2)**: the
  rename-speaker dialog gained a fingerprint-icon button ("Remember this speaker" / "Forget this
  speaker" depending on state), leading to a consent dialog before any save; Settings gained a
  "Remembered speakers" count and a "Wipe remembered speakers" control. `onSaveInstanceState`/
  `restoreInstanceState` also added 2026-09-04 (§10.1) — fixes a real bug rotation testing found:
  the speaker count, speaker names, and frozen session summary all used to silently reset on any
  config-change recreation (now also covers `speakerColors`, added 2026-09-05).
  **2026-09-05 (§19)**: Settings is reachable at any time now, not disabled while a session runs —
  the clustering threshold is `RotaryKnobView`-driven and applies live to a running session, while
  VAD sensitivity's `RadioGroup` is disabled inside the dialog while running (unchanged behavior,
  just relocated from the outer menu-item-disable). The rename-speaker dialog gained a "Speaker
  color" button opening an off-the-shelf Material color-picker dialog
  (`com.github.Dhaval2404:ColorPicker`); a remembered speaker's name is now also actually restored
  automatically on re-match in a new session, fixing a real gap a stale doc comment had
  incorrectly described as still blocked on a feature that had, in fact, already shipped.
- **`AppSettings`** (Phase 5) — SharedPreferences-backed VAD mode, clustering threshold, and (new
  2026-09-05) a debug-build-only `profilingEnabled` flag. VAD mode is still read once at session
  start; the clustering threshold is read at session start **and** can now be pushed live into a
  running session (see `AudioCaptureService.updateClusteringThreshold` below).
- **`RotaryKnobView`** (new, 2026-09-05) — a hand-drawn (`onDraw`/`onTouchEvent`) rotary
  potentiometer-style dial, the first custom-drawn View in this codebase, replacing the flat
  `Slider` for the clustering-threshold control per the owner's explicit ask. 270-degree sweep,
  absolute-angle touch mapping with a dead-zone snap, and a custom `AccessibilityDelegateCompat`
  exposing range info + scroll actions for TalkBack.
- **`BatteryThermalProfiler`** (new, 2026-09-05) — debug-build-only battery/thermal CSV logger for
  field testing, opt-in via a debug-only Settings checkbox (default off). Structurally excluded
  from release: the real implementation lives only under `app/src/debug/java/...`, a no-op stub
  only under `app/src/release/java/...` — verified by inspecting each variant's own compiled
  classes, not just asserted.
- **Editable speaker labels** (new, 2026-09-04, §11.1; fixed same day per owner feedback) — tap
  any speaker card to rename it via a `MaterialAlertDialogBuilder` + `TextInputLayout` dialog,
  with a "Clear name" option to revert to the default "Speaker N". Works in both the live view and
  the frozen session summary. Names (`MainActivity.speakerNames`) are in-memory and, after owner
  testing surfaced this as surprising, now persist across a Stop → Start cycle within the same
  app-open lifetime — only `lastKnownDurations` resets on a new session, not the names. Still lost
  on a full app restart (nothing written to disk). A name is attached to a slot index, which
  `OnlineClusterer` cold-starts every session — a heuristic, not a guaranteed identity match if
  the speaking order changes between restarts; true cross-session re-identification is the
  separate, deliberately-deferred §11.2.

**App launcher icon** (2026-09-04, §10.3; tail-seam fix 2026-09-05, §21) — a real design replacing
the unedited Android Studio template (green grid background, robot silhouette): a white speech
bubble holding three stacked dots in the app's own `speaker_1`/`speaker_2`/`speaker_3` colors,
tapering largest-to-smallest. A proper adaptive icon (background/foreground/monochrome layers),
with the legacy raster fallback icons deleted as genuinely dead weight given `minSdk 29`. The
bubble's tail was redrawn 2026-09-05 as a single continuous polygon (a V-notch in the bottom edge)
instead of a separately-overlapping triangle, fixing a real visible seam the owner spotted; the
dependent `store_listing/assets/ic_launcher_hires_512.png` and `feature_graphic_1024x500.png` were
regenerated/patched to match. Still open: a live on-device check with Android 13+ "themed icons"
actually toggled on (STATUS.md's own "not yet verified" list below).

**Build tooling** (bumped 2026-09-04, §12) — AGP 9.3.0, Kotlin 2.4.10 (built-in-Kotlin, no
separate Kotlin Gradle plugin), Gradle 9.7.1, compileSdk 37/targetSdk 36, Java/Kotlin target 21.
Also: `packaging.jniLibs.useLegacyPackaging = false` (native libs uncompressed/`mmap`-able), which
alone dropped the debug APK from ~207MB to 172MB; `bundleRelease` now produces a working 88MB
`.aab`, from which a real `arm64-v8a` device would download roughly 39MB of native libraries via
Play's Dynamic Delivery instead of the ~122MB all four bundled ABIs total.

**16KB page-size compatibility** (fixed 2026-09-04, §13) — `onnxruntime-android` bumped from
1.16.3 (4KB-aligned, confirmed via `readelf`) to **1.28.0**, chosen empirically over the newer
1.29.0: 1.29.0 is also 16KB-aligned but bundles Microsoft's `cpp_client_telemetry` SDK, which
writes a `mat-debug-<pid>.log` file to the app's cache dir on init — a real regression caught by
`PrivacyStorageAuditTest`, confirmed on the physical device that the public `setTelemetry(false)`
API does *not* prevent it. 1.28.0 is 16KB-aligned and predates that telemetry integration
entirely. sherpa-onnx's own `libsherpa-onnx-jni.so` (still v1.13.7) was directly confirmed already
16KB-aligned — no change needed there. Verified on the physical Pixel 10 Pro with a `pm
clear`-fresh install: all three native libraries 16KB-aligned in the actually-installed APK, a
real live session starts and stops cleanly with zero new files anywhere in app data.

Unit tests (JVM, no device): **32 tests**, up from 25 at the start of 2026-09-05's work —
`SegmentAccumulator`/`SpeakerTimeAggregator` (8, unchanged), `OnlineClusterer` (11, up from 10 —
live-mutable `similarityThreshold` coverage, §19), `ScreenshotLightTest`/`ScreenshotDarkTest` (6,
Paparazzi screenshot matrix, §10.1; goldens re-recorded 2026-09-05 for the new `RotaryKnobView`
and "Speaker color" button), and new `RotaryKnobViewTest` (6 — value clamping, change-notification
firing/de-duplication, and both accessibility scroll actions actually stepping/clamping the value,
via Paparazzi's real `Context`, no device needed) — all passing, including `verifyPaparazziDebug`.

Instrumented tests (on-device): **18 total, up from 14, and actually re-run this pass** — an
emulator (`Pixel_9_Pro_XL`, API 36, already existed from an earlier session) was spun up in this
environment specifically to verify 2026-09-05's new code rather than leave it checked in
unverified; see `DEVELOPMENT_PLAN.md` §24 for the full test-coverage writeup. Doing so caught one
real pre-existing break: `MainActivityUiTest` still referenced the removed `Slider`'s
`R.id.sliderThreshold` — fixed to `R.id.knobThreshold`. New: 2 `SpeakerProfileStoreTest` color
cases (§19), `BatteryThermalProfilerTest` (§20, confirms the CSV file and header actually get
written under `noBackupFilesDir`), and
`MainActivitySessionTest.settingsIsReachableWhileRunningAndTheThresholdKnobAppliesImmediately`
(§19's single most load-bearing behavior — Settings openable while running, threshold applied live
— confirmed against the real service binding). All 18 pass on the emulator.
`VadSileroParityTest`/`PrivacyStorageAuditTest` were also previously confirmed on the owner's
physical Pixel 10 Pro (not re-run there this pass).

## What's NOT yet verified

- **Battery/thermal profiling** across a full (~45 min) session — deliberately held back this pass
  at the owner's request (not a gap that was missed); a ready-to-run procedure is now in
  `DEVELOPMENT_PLAN.md` §14.1.
- **x86 (32-bit) has no embedding extraction** — deliberately not vendored for that one ABI (see
  `app/THIRD_PARTY_PROVENANCE.md`); VAD and everything else still works there.
- **A friend/family test session beyond the owner's own test** — Phase 3's stated exit criterion
  is technically met by the owner's 2026-09-04 test, but an independent tester hasn't tried it yet.
- ~~No release keystore exists yet~~ — **done 2026-09-07** (`DEVELOPMENT_PLAN.md` §29.7/§14.2):
  the keystore was generated outside the repo, its properties file is gitignored, and it was
  verified by building a signed release APK and checking `apksigner`'s certificate fingerprint
  against `keytool`'s. **What is still outstanding is the owner backing up the `.jks` file and its
  password** — losing them means never being able to update the app under that identity again.
  (This bullet said "no keystore exists" for two days after one did; that is exactly the drift
  `CLAUDE.md` warns about.)
- **Store listing / Play Console** — as of 2026-09-16 the owner has a developer account, the
  repo side is ready (`applicationId` `de.konradvoelkel.laberampel`, signed AAB, Play-conformant
  screenshots, `store_listing/LISTING.md` text incl. a corrected data-safety answer,
  `PRIVACY_POLICY.md` owner-reviewed 2026-09-15). Still owner-side: back up the keystore, host the
  policy at `laberampel.konradvoelkel.de/privacy`, create the app and the closed-testing track in
  Play Console, upload, invite testers. Screenshots should be retaken against the current UI
  first (they show the pre-W3 slider). Details: `DEVELOPMENT_PLAN.md` §14.2's 2026-09-16 block.
- **The on-device remember/forget tap-through for §11.2** — the owner's own quick check on the
  physical device already caught one real bug (Settings' "Wipe remembered speakers" left the old
  name showing, "looks like wiping didn't work" — fixed same day, see `DEVELOPMENT_PLAN.md` §11.2's
  "Real bug found" note), but the full interactive flow still hasn't been systematically verified:
  tap a card, rename it, tap "Remember this speaker", confirm the consent dialog, confirm the
  name/button state survives a Stop → Start cycle, a full app restart correctly re-recognizes the
  same voice, and forget/wipe both correctly revert the name (just-fixed, worth double-checking).
  Same "emulator has no mic" limitation §11.1's own rename-dialog interaction already had.
- **Launcher icon's monochrome/themed variant** — the regular icon is confirmed on both the
  emulator and the physical Pixel 10 Pro (rounded-square mask there, showing even more of the
  bubble than the emulator's circular mask). The tail/bubble seam bug both variants shared is
  fixed (`DEVELOPMENT_PLAN.md` §21, 2026-09-05), but the monochrome variant still hasn't been
  checked with a live "themed icons" toggle actually enabled on either device — that's a
  device-interaction gap the fix itself can't close. (The 512×512 Play Store PNG this bullet used
  to also flag as missing was actually produced in the 2026-09-04 alpha-launch prep pass below;
  this bullet just hadn't been updated to say so until now.)
- **The knob/color-picker's on-device *feel* from §19 (2026-09-05)** — narrowed, not closed: an
  emulator run (`Pixel_9_Pro_XL`, API 36) confirmed the actual mechanism works on real Android
  (Settings opens while a session runs, the threshold change applies immediately, all 18
  instrumented tests pass, `DEVELOPMENT_PLAN.md` §24) — but `RotaryKnobView`'s real finger-drag
  feel and the Material color-picker dialog's own on-device rendering/interaction still haven't
  been tried by an actual person, since the instrumented test sets the knob's value directly
  rather than simulating a drag gesture, and doesn't open the third-party color-picker dialog at
  all. Worth doing together with §11.1/§11.2's still-open interaction checks in one real session.
- **The debug-only battery/thermal logger's own field-test run (§20, 2026-09-05)** — the logging
  *mechanism* itself is now verified on-device (`BatteryThermalProfilerTest`, confirms the CSV file
  and header actually get written), and its release-exclusion was verified by inspecting compiled
  classes — but no actual field-test session has been logged and analyzed yet. That's still the
  separately-tracked §14.1 item, now just actually possible to run when picked up.

**2026-09-04, condensed** (full detail in `DEVELOPMENT_PLAN.md` §14.2/§15/§16/§17): Play Store prep
that didn't need the physical device got done (`store_listing/` listing text, screenshots, hi-res
icon, feature graphic, a published privacy-policy page) — the release keystore and the Play
Developer account itself are still real, owner-only actions, not done. A pre-publication audit
came back clean (two small real gaps fixed: a CI missing-deps step, a fixture's attribution not
living next to the binary); owner chose MIT + an in-app licenses screen. Repo pushed to
`https://github.com/konradvoelkel/laberampel`, released as `v0.1.0-alpha` — **still private**
(confirmed via `gh api`, not just `git ls-remote` succeeding, which only proves local credentials
work). That push also produced this project's first real CI run ever, which found and fixed two
real bugs in `android-ci.yml` (`sdkmanager` not on `PATH`; wrong package name for compileSdk 37).
First real mixed-use feedback the same day: worked with 2 people, but two voices got conflated and
a noise blip got tracked as a phantom speaker — root-caused and partly fixed, §17.

## Suggested next steps

1. ~~Re-check the phantom-speaker display fix and the clustering-threshold trade-off live~~ —
   **partly done, 2026-09-05**: owner confirmed the new rotary knob "feels good" and the color
   picker "works" on the physical device. The specific colleague/wife re-conflation scenario
   itself (§17) still hasn't been deliberately re-tried.
2. **Make the repo public, or add specific friends as collaborators** — it's still private (owner's
   explicit choice, 2026-09-04); either move actually gets `v0.1.0-alpha` in front of anyone besides
   the owner.
3. ~~Generate the release keystore~~ — **done 2026-09-07**, with the owner's go-ahead
   (`DEVELOPMENT_PLAN.md` §29.7). Signed release APKs build and verify. **Still owner-only: back
   up the `.jks` and its password somewhere safe.**
4. The live multi-speaker screenshot for the store listing, the on-device remember/forget flow +
   rename-dialog interaction check (§11.1/§11.2) — physical device is available, just not done yet
   — and, separately, ~~a Google Play Developer account~~ (exists since 2026-09-16), hosting
   `PRIVACY_POLICY.md` at `laberampel.konradvoelkel.de/privacy`, and the actual Play Console
   submission (repo side done 2026-09-16: `applicationId`, signed AAB, screenshots; §14.2).
5. A friend/family test session beyond the owner's own test — still needs #2 above.
6. Battery/thermal profiling across a full real session (`DEVELOPMENT_PLAN.md` §14.1) — the
   logging mechanism itself now works and is verified (§20); the actual field-test pass is still
   the owner's to run.
7. ~~Launcher icon's monochrome/themed-icon variant~~ — **owner confirmed 2026-09-05 "the icon
   looks good enough now."** The specific Android 13+ "themed icons" toggle wasn't separately
   called out as tested, but treated as closed unless it comes up again.
8. ~~Run the test-data calibration plan~~ — **done 2026-09-05**, per the owner's explicit
   go-ahead: `fetch_ami_extended.sh` ran (9 meetings, 674MB total, up from 3), and
   `sweep_clustering_threshold.py` ran across all of them (126 runs). **Result: a genuinely useful
   negative finding, not a new recommended threshold** — every single run found exactly 8 speakers
   (the cap) regardless of threshold (0.3–0.6), and aggregate DER was flat (0.412–0.425, noise not
   a trend) — see `DEVELOPMENT_PLAN.md` §22. Independently confirms, at 3x the data, that the
   `similarity_threshold` isn't the real lever for over-fragmentation — which is exactly what §25's
   same-day slot-eviction fix targets instead. Along the way, also bumped the Python research
   harness's `onnxruntime` pin from a stale 1.16.3 to the app's actual current 1.28.0 (owner's
   explicit preference), re-confirming VAD parity exact (625/625 frames) first.
9. ~~Re-run instrumented tests on a real device/emulator~~ **done**: an emulator (`Pixel_9_Pro_XL`,
   API 36) was spun up in this environment; found and fixed one real pre-existing break
   (`MainActivityUiTest` referenced the removed `Slider`'s id), added tests for §19/§20's new code
   (`DEVELOPMENT_PLAN.md` §24). What's genuinely still open is real-*person* interaction (knob-drag
   feel — now partly addressed by #1's owner confirmation — the color-picker dialog, the
   remembered-speaker real-voice round-trip) — not missing automated coverage.
10. ~~Noise permanently occupying a speaker slot~~ — **fixed 2026-09-05** (`DEVELOPMENT_PLAN.md`
    §25): a slot with under 2s of speech can now be reclaimed by a genuinely new voice once every
    slot is full, instead of blocking that new speaker into someone else's slot forever. Thoroughly
    unit-tested; not yet confirmed in a real noisy-room session (needs a real device + real people).
11. **Default speaker names as a curated cutesy list instead of "Speaker 1", "Speaker 2"** — owner's
    idea, explicitly deferred ("a todo for later, not now"). Not designed or implemented; open
    questions for whenever this is picked up: where the name list lives, how names are assigned to
    slots (fixed order vs. random per session), whether they should be able to repeat across
    sessions or feel fresh each time, and whether this interacts at all with the already-existing
    "editable speaker labels" (§11.1) — presumably just changes the *default* shown before a real
    name is typed, nothing else about that feature.
12. ~~**Start executing `DEVELOPMENT_PLAN.md` §27**~~ -- **superseded by item 13 / §29 on
    2026-09-07**; §27's threads survive inside §29.4 W1/W2 with their gates. Original text kept: — a full, ordered implementation plan (written
    2026-09-05, nothing implemented yet) for closing part of the gap between Laberampel's own
    measured 28.9% DER and pyannote's published ~15.9%, informed by §26's thesis review and a
    same-day deep-dive into *why* that gap exists. Three threads, cheapest/most-certain first: (A)
    swap the TitaNet embedding for ECAPA-TDNN — Python-only research first, Android only if it
    clearly wins; (B) a joint local segmentation model replacing Silero VAD's naive chunking — the
    architecturally biggest change and the one most likely to actually matter, but gated on a real
    streaming-compatible design (not just "port pyannote's offline approach"); (C) logit-based
    distillation from TitaNet's own already-vendored 16,681-class logits head — explicitly the
    lowest priority, literature/cost-estimate only, no training without the owner's separate
    go-ahead. §27 also has a Phase 0 (licensing checks for the two candidate models — both look
    promising: `pyannote/segmentation-3.0` is MIT with an un-gated ONNX mirror available, WeSpeaker
    ECAPA-TDNN has a pre-converted ONNX candidate too) and a Phase 1 (check whether `sherpa-onnx`,
    already a dependency, already offers a diarization primitive that shortcuts much of thread B) —
    **read §27 in full and start at Phase 0** before writing any code. §23's original open question
    (bespoke model economics/monetization) is now folded into §27's Thread C, not a separate item.
13. **Execute `DEVELOPMENT_PLAN.md` §29 (2026-09-07), the product plan** -- it supersedes item
    12's ordering: W0 (trustworthy evaluation: 5-speaker composed set, phone-mic replay
    recordings, the new share-error metric everywhere), then a decision point on W1.1's
    pyannote-segmentation ceiling measurement (one ~6 MB model download, owner go-ahead needed),
    with W2 (periodic global re-clustering with stable identities, justified by §29.2) and W3
    (clarity redesign: count chips, stable glowing rows, warm-up state, tuning knobs under
    "Advanced", keep-screen-on) running in parallel; W4 reliability (45-min instrumented run,
    audio focus, read-error handling, second device) and W5 release/testers last. Six owner
    decisions are listed in §29.6.

    **Status as of 2026-09-09** (§29.7 is the execution log, §30 the corpora pass): W0 done except
    the owner's own far-field replay recordings and the composed-fixture assertion in
    `DiarizationAccuracyTest`; **W1.1's gate is closed, not deferred** — three corpora and two
    microphone geometries agree that pyannote segmentation wins on DER and loses on per-speaker
    share, so the Android segmentation port is *not* happening for the share metric (§30.6), and
    W1.4 (audio-source comparison) is what remains of W1; W2 shipped (count as a prior, plus
    periodic global re-clustering); W3 partly shipped (stable rows, warm-up state, current-speaker
    cue, keep-screen-on) with the before/after screen structure, count chips, landscape, dimmed
    mode and the `strings.xml` copy pass still open; W4 has audio-focus/mic-loss/read-error
    handling and a memory bound, and still needs the owner's 45-minute instrumented run and a
    second device; W5 has the keystore and needs the Play Console.

    Read item 12's §27 threads through that lens: Thread B (joint segmentation model) is what
    §30.6 just closed, Thread C stays parked, and Thread A (embedding-model swap) is the one still
    worth an afternoon.
