# Laberampel — Development Plan

_Written 2026-09-03. Companion to `STATUS.md`, which documents the current (near-empty) state of the repo. This plan starts from that baseline and lays out how to get to a working product._

## 1. Vision and success criteria

Laberampel gives moderators and families live, on-device feedback on how speaking time is distributed among the people in a room — without ever storing audio or transcripts. The device (a phone) sits on the table, listens, and shows something like "Person A: 62%, Person B: 23%, Person C: 15%" updating continuously during a conversation, the digital equivalent of a Lärmampel.

The project succeeds when:

- It runs a live session of at least 30–45 minutes (a typical debate/meal) without crashing, overheating, or draining the battery unreasonably.
- It distinguishes 2–5 recurring voices in a normal room (some background noise, people not always facing the mic) with **diarization error rate (DER) low enough that the *proportions* it reports are trustworthy** — exact turn-by-turn accuracy matters less than the aggregate percentages being right, which is a materially easier bar and should be exploited in the design.
- All processing happens on-device; no audio, embeddings, or transcript ever leaves the phone or touches disk, and this is verifiable (not just asserted) via tests and a runtime audit.
- Everyone in the room can tell the app is listening (Android's mic indicator plus an explicit in-app/foreground-service notification) and can stop it instantly.

Non-goals for now: identifying speakers *by name* or persisting a voice profile across sessions, transcription, multi-device/networked use, and iOS.

## 2. Requirements

### Functional
- Start/stop a session from the UI; show live per-speaker time and percentage while running.
- **User provides (or accepts a default) expected speaker count at session start — default 3 —
  rather than the system silently auto-discovering speakers up to a loose cap.** *(Revised
  2026-09-03, supersedes the original "auto-detect up to a configurable cap" framing — see §9
  decision 1 for the reasoning. Checked whether this would also fix §3.2's over-fragmentation
  problem on its own: it mostly doesn't, average DER is essentially unchanged — the decision
  stands on usability grounds, not a measured accuracy win.)* New speakers beyond that
  count still fold into the nearest existing slot rather than spawning new ones without limit —
  same overflow mechanism as before, just driven by a real user estimate instead of a generous
  fixed upper bound.
- Reset a session; optionally see a short end-of-session summary (in memory only — gone when the app is closed or the session is reset).
- Graceful behavior when only one person has spoken so far, when everyone is silent, and when the speaker cap is exceeded (fold overflow into "other" rather than crashing or silently misattributing).

### Non-functional
- **Privacy**: no raw audio, features, or embeddings written to persistent storage at any point, including crash logs, caches, or `Log.*` calls in release builds. This needs to be an explicit, tested property, not an accident of "we haven't added storage yet" (which is the current state, per `STATUS.md`).
- **Latency**: the *displayed* per-speaker time should update within roughly 1–2 seconds of a speaker turn ending — tight enough to feel "live" without requiring frame-accurate diarization.
- **Compute budget**: sustained inference on the audio stream must leave the phone usable (not pegged at 100% CPU, no thermal throttling within a session) on a mid-range device, not just the developer's own phone.
- **Battery**: a 45-minute session should not be dramatically worse than 45 minutes of any other continuous-microphone app (e.g. a voice recorder).
- **Robustness to device diversity**: must be validated on more than one SoC/Android version — the current `minSdk 29 / targetSdk 36` range spans hardware from 2019–2025 phones.

## 3. Technical approach: what has to be evaluated, and how

This is the open question the project brief explicitly flags, and it's the highest-risk part of the plan — get this wrong and nothing downstream matters. The task is **online (streaming) speaker diarization**: continuously deciding "who is speaking now" from a live mic feed, using only on-device compute, with no enrollment step and no cloud fallback.

### 3.1 Candidate pipelines

| # | Approach | How it works | On-device cost | Expected accuracy | Notes |
|---|---|---|---|---|---|
| A | Energy/pitch heuristic (current code's ancestor) | RMS loudness ± pitch tracking to distinguish "someone is talking" from silence; no actual speaker distinction | Negligible | Can barely do VAD, can't do diarization at all | Useful only as a fallback gate or first prototype; **not sufficient on its own**, must be superseded |
| B | Classic VAD + short-term spectral features (MFCC) + online clustering | WebRTC VAD or Silero VAD gates speech segments; MFCC or similar hand-crafted features per segment; incremental clustering (e.g. leader-follower / online agglomerative with a cosine or Euclidean threshold) assigns segments to speaker slots | Low — no heavy neural embedding model, runs comfortably in real time on any phone in this SDK range | Moderate; classic MFCC-based speaker separation is noticeably worse than modern embeddings, especially with more than 2–3 speakers or noisy rooms | Good **baseline** to get an end-to-end pipeline and UI working fast; may end up being "good enough" given the plan only needs proportions, not perfect turn boundaries |
| C | Neural VAD (Silero, ONNX) + lightweight speaker-embedding model (e.g. a small ECAPA-TDNN or TitaNet-small variant, ONNX/TFLite) + online clustering on embeddings | Silero VAD is small and CPU-cheap and has existing ONNX Runtime Android integrations ([RealTimeCutVADLibraryForAndroid](https://github.com/helloooideeeeea/RealTimeCutVADLibraryForAndroid)); the embedding model runs on short speech segments (~1–2s) to produce a fixed-size vector, then the same incremental clustering as (B) but on much more speaker-discriminative features | Moderate — one small neural forward pass per segment rather than per frame; the practical question this plan needs to answer empirically is whether that pass fits the latency/battery budget on mid-range hardware | Meaningfully better than (B), this is the likely production approach | This is squarely where **on-device speed needs to be measured, not assumed** — see the benchmarking plan below |
| D | Full neural diarization pipeline via [sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/index.html) (VAD + segmentation + embedding + clustering, with existing Kotlin/Android bindings) | Ready-made toolkit, offline-first design (processes a chunk and outputs speaker-labeled segments); real-time/streaming use needs to be verified against the current release rather than assumed from the docs | Higher — a more complete pipeline than rolling a custom one, cost depends on the specific bundled models | Likely the best out-of-the-box accuracy | Worth prototyping early precisely *because* it removes weeks of "does an embedding+clustering pipeline even work" risk — even if it's later replaced by a hand-tuned (C) for latency, it's a fast way to get a working reference implementation and an accuracy ceiling to benchmark (B)/(C) against |
| E | End-to-end neural diarization (EEND-style, e.g. overlap-aware low-latency online diarization) | A single model directly outputs "who is speaking" per frame, handling overlapping speech natively, which (B)/(C)/(D)'s cluster-after-embed approach cannot | Highest — these models are the current research state of the art for *accuracy* (see the [2024 evaluation of online diarization latency](https://arxiv.org/html/2407.04293) and [overlap-aware EEND work](https://ar5iv.labs.arxiv.org/html/2109.06483)) but are not designed with phone-class inference budgets in mind | Best, especially with overlapping speech (people talking over each other — common at a kitchen table or in a heated debate) | Track as a **future direction**, not part of the initial build: worth a spike only after (B)–(D) have established a working, benchmarked baseline and overlap handling is shown to be a real problem in pilot recordings |

### 3.2 Evaluation methodology (do this before committing to an approach)

*(Done 2026-09-03, see `research/README.md` for full numbers — condensed here since the decision
this evaluation led to is what's now shipping, tracked in §9 decision 1. Candidate B (MFCC +
online clustering) scored uniformly poor DER (0.53–0.88) after fixing a real feature-normalization
bug found along the way. Candidate C (VAD + NeMo TitaNet-small embeddings) scored meaningfully
better (best DER 0.289) — the clear winner, and what shipped. Both shared the same
over-fragmentation pattern (hitting the speaker cap almost everywhere), which a tested post-hoc
cluster-merge pass only partially fixed (helped B, mixed for C) — not adopted; this is the same
"`Found == max_speakers`" pattern §17 later re-encountered and root-caused properly. Cross-platform
VAD parity between the Python port and on-device Kotlin was confirmed exact (0 mismatches, 625
frames) and re-confirmed 2026-09-05 after bumping the Python `onnxruntime` pin to match the app's
current 1.28.0, §22.)*

1. **Build a tiny offline benchmark harness in Python first**, not in the app. The user's own background makes this the natural place to prototype: implement (B), (C), and (D) against a fixed set of short labeled recordings, and compute Diarization Error Rate (DER = (false alarm + missed speech + speaker confusion) / total speech time) plus a simpler "aggregate proportion error" metric that reflects what the app actually needs (how far off is the reported 62/23/15% split from ground truth). This produces a hard accuracy number per approach before any Kotlin/ONNX porting work happens.
2. **Use a small mix of public and self-recorded audio.** Public meeting-diarization datasets (e.g. AMI Meeting Corpus, VoxConverse) are a reasonable starting point but don't match the target scenario (a single phone mic on a table, close-talking, 2–4 people, possibly children's voices). Record and hand-label a handful of short (~5 minute) pilot sessions in the actual target settings — with the consent of everyone recorded, and delete the raw files once labeled/converted to features, consistent with the project's own privacy stance. This step matters: a model tuned on studio-quality meeting audio can fail badly on a phone mic across a kitchen table.
3. **Port only the winning approach's model(s) to ONNX Runtime Mobile or TensorFlow Lite** and re-measure *on an actual Android device* — inference-graph latency in Python/desktop is not a reliable predictor of on-device latency, and this is exactly the "evaluate whether on-device processing is fast enough" step the project brief calls out as a risk. Measure on at least one mid-range device in addition to the primary development phone.
4. **Decide the production approach from measured numbers**, not from which paper sounds best. If (C) or (D) can't hit the latency/battery budget on mid-range hardware, fall back to (B) rather than over-engineering; the aggregate-proportion framing in §1 means a "good enough" cheaper approach may well be the right production call even if a heavier model scores better on paper.

### 3.3 Recommended target architecture (pending §3.2 results)

A two-tier design, regardless of which candidate wins:

- **Fast tier (always running)**: VAD gates the stream so the expensive path only runs on actual speech, not silence/background noise. This alone is a big cost saving over the current code's "always sampling" loop.
- **Assignment tier (runs per detected speech segment, not per frame)**: feature/embedding extraction + incremental clustering assigns the segment to a speaker slot and updates that slot's running duration. Because this only needs to run once per ~1–2 second segment rather than continuously, it has a much easier latency budget than a naive "classify every frame" design.
- **Aggregation**: a simple in-memory map of `speakerSlot → totalDurationMs`, updated as segments are assigned, feeding the UI directly. No raw audio or embeddings are retained past the segment that produced them — only the running totals persist for the session, in memory.

```mermaid
flowchart LR
    Mic[AudioRecord stream] --> RingBuf[Small in-memory ring buffer]
    RingBuf --> VAD[VAD: Silero/WebRTC]
    VAD -- silence --> Discard[Drop, nothing stored]
    VAD -- speech segment --> Feat[Embedding / feature extraction]
    Feat --> Cluster[Incremental speaker clustering]
    Cluster --> Agg[Per-speaker duration aggregator]
    Agg --> UI[Live UI: bars + percentages]
```

## 4. Phased roadmap

Each phase ends with something runnable and a clear go/no-go before the next one. Rough effort is for a solo developer working part-time; treat it as ordering, not a promise.

### Phase 0 — Foundations (repo hygiene, not features)
- `git init`, initial commit of the current state, `.gitignore` review, push to a remote for backup.
- Set up basic CI (build + unit tests) even though there's almost nothing to test yet — cheap now, painful to retrofit later.
- Fix the two known bugs in `MainActivity.kt`: implement `onRequestPermissionsResult`/Activity Result API properly, and move recording off a raw `Thread`. *(Done 2026-09-03 — see commit; permission handling now uses `registerForActivityResult`, and the recording thread is tracked and interrupted on `onDestroy()` instead of leaking. Both fixes stay within already-declared dependencies since this session had no way to build-verify a new dependency resolving cleanly.)*
- Bump `compileSdk`/`targetSdk`/AGP/Kotlin versions if they've fallen behind current stable releases (they're pinned to early-2024 versions: AGP 8.3.0, Kotlin 1.9.0, compileSdk 34). *(Done 2026-09-04, once real SDK/shell access made a build-verified bump possible — see §12 for the full writeup: AGP 9.3.0, Kotlin 2.4.10, Gradle 9.7.1, compileSdk 37/targetSdk 36, JVM 21, all real builds and both on-device instrumented-test suites green.)*
- **Exit criteria**: clean `git log`, CI green, permission flow handles grant/deny correctly. *(CI workflow drafted 2026-09-03 but parked at `ci/android-ci.yml` — the remote bridge that wrote it refused direct writes into `.github/workflows/` (blocked path); move it to `.github/workflows/android-ci.yml` locally and delete the `ci/` folder. The `git log` half needs `git init` run locally too — this session had no shell access to the development machine at all. Both are now step 1–2 in `CLAUDE.md` for whoever picks this up next with real SDK/shell access.)*

### Phase 1 — Continuous capture backbone
- Replace the 5-second one-shot recorder with a proper **foreground service** (required on modern Android for any sustained microphone use): declare `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, and `RECORD_AUDIO`, set `android:foregroundServiceType="microphone"`, call `startForeground()` with `FOREGROUND_SERVICE_TYPE_MICROPHONE`, and show a persistent notification while listening (also the honest, user-visible "yes, this is recording" signal the privacy goal implies). Note the platform restriction that this service cannot be started while the app is backgrounded — session start must happen from the foreground UI. *(Done 2026-09-03 — `AudioCaptureService` implements this; `MainActivity` starts/stops it and rebinds to reflect real service state after e.g. rotation.)*
- Implement a bounded in-memory ring buffer for raw audio (bounded specifically so "no persistent storage" is a structural guarantee, not a policy). *(Done 2026-09-03 — `AudioRingBuffer`, a fixed-capacity circular buffer, currently sized to 2s of audio. Nothing consumes it yet; that starts in Phase 2.)*
- Wire VAD (start with the cheapest workable option — WebRTC VAD or Silero VAD via ONNX Runtime Mobile) onto the buffer; show live "is anyone talking" state in the UI as the first visible milestone. *(Done 2026-09-03 — real Silero VAD wired in via `com.github.gkonovalov.android-vad:silero`, replacing the earlier RMS energy-heuristic placeholder. Chose Silero over WebRTC VAD (owner decision) for the accuracy, accepting the `onnxruntime-android` weight now instead of at Phase 2. Notable integration details, worth knowing before touching this again:*
  - *Distributed via **JitPack** (builds the AAR from GitHub source on request), not Maven Central — added as a repo in `settings.gradle.kts`. Supply-chain trust is weaker than a vetted registry; the WebRTC-VAD module's source is small enough to skim if ever swapped in, Silero's is a compiled ONNX model that can't be meaningfully audited beyond "it's the well-known upstream Silero checkpoint" (MIT-licensed, confirmed).*
  - ***Pinned to v2.0.6, not the latest v2.0.10.*** *v2.0.10 is compiled with Kotlin 2.2.0, which our Kotlin 1.9.0 compiler cannot read ("compiled with an incompatible version of Kotlin") — confirmed by an actual failed build, not guessed. v2.0.6 is compiled with Kotlin 1.8.21 and `compileSdk 34` (matching this project's pin exactly, at the time) and has an identical `VadSilero` API, so it was the safe choice **without** reopening the AGP/Kotlin version-bump decision that was explicitly deferred earlier the same session. If that version bump ever happens, revisit pinning to a newer android-vad release then. **Update 2026-09-04**: that bump happened (§12, Kotlin now 2.4.10) — the original reason for this pin no longer technically applies, but revisiting it was deliberately not bundled into the same pass as the bump itself, to avoid re-validating VAD parity against a different upstream release at the same time as everything else changed. Still pinned to v2.0.6 as of this writing; upgrading it is unblocked whenever wanted.*
  - *Silero VAD requires **16kHz mono 16-bit PCM** input in fixed frame sizes (512/1024/1536 samples) — `AudioCaptureService` now records at 16kHz (was 44.1kHz), and reads exactly `FrameSize.FRAME_SIZE_512`-sized chunks per VAD call. This also happens to be what Phase 2's embedding models are likely to want.*
  - *The debug APK is now ~72MB, almost entirely `onnxruntime-android`'s native libraries for all 4 ABIs, unstripped. Expected to shrink substantially in a release build via per-ABI APK splits or an Android App Bundle (required for Play Store anyway, per the distribution-scope decision in §9) — not yet configured, worth doing before Phase 5 release prep at the latest.)* **(Historical figure — Phase 2 added TitaNet on top of this, and §12's 2026-09-04 work is the actual current APK-size story; see there for real numbers.)*
- **Exit criteria**: app can run a 10+ minute session in the background/screen-off state without being killed, with correct VAD-driven silence/speech indication and zero disk writes (verified, see §5). *(Partially verified 2026-09-03 on a running Pixel 9 Pro XL emulator, API 36: installs and launches cleanly, foreground service starts with the correct notification, Silero's ONNX model loads and runs, the UI live-updates to "Listening — silence" end-to-end, service survives ~10s backgrounded, Stop tears everything down cleanly with no crashes throughout. **Not yet verified**: the full 10+ minute duration (only tested for ~20s), actual speech detection (the emulator has no real audio routed to its virtual mic, so only the silence branch was exercised), and the zero-disk-writes claim (no storage audit run yet, see §5). Worth re-checking on a physical device too, not just this emulator.)*

### Phase 2 — Speaker distinction (the core research phase)
- Execute the offline benchmark methodology from §3.2: implement and score approaches (B), (C), and ideally a quick (D) prototype in Python against labeled pilot recordings.
- Port the winning approach's model(s) to ONNX Runtime Mobile/TFLite and integrate into the Phase 1 pipeline behind the VAD gate.
- Build the incremental clustering / speaker-slot assignment logic, including: cold-start behavior (first speaker(s) heard), new-speaker detection threshold, and the speaker-cap overflow behavior from §2.
- **Exit criteria**: a documented on-device latency and (rough) DER number for the chosen approach on at least two physical devices, and a pipeline that assigns live speech segments to speaker slots end-to-end (still no polished UI — console/log output is fine at this stage, gated behind a debug build flag). *(Done 2026-09-04 — §3.2's benchmarking done in `research/` (candidates B and C implemented and scored, D not attempted, deprioritized per owner direction to stop comparing and ship what's measured); candidate C ported into the app (`AudioCaptureService`, `SegmentAccumulator`, `OnlineClusterer`, `TitaNetEmbedder`, `SpeakerTimeAggregator` — see `STATUS.md` for the full list and `app/THIRD_PARTY_PROVENANCE.md` for the vendored sherpa-onnx dependency this needed). Verified on one emulator only, not yet "at least two physical devices" as originally scoped — and pulled forward a slice of Phase 3 below (aggregator + a basic, unstyled live UI) rather than staying at console/log output, per the owner's explicit UI-scope decision made when this was planned.)*

### Phase 3 — Aggregation and UI
- Per-speaker running-duration aggregator wired to the assignment output. *(Done 2026-09-04, pulled forward into the Phase 2 pass — `SpeakerTimeAggregator`.)*
- Live UI: per-speaker bars/percentages, updating on the ~1–2s cadence from §2, start/stop/reset controls, and a simple end-of-session view. *(Done 2026-09-04 — `MainActivity` now renders proportional colored bars per speaker (`buildSpeakerRow`), each with a duration + percentage label, sorted by speaking time. The fairness-indicator styling question from §3.3's closing note is resolved: per-speaker distinguishing colors, not a literal red/yellow/green traffic light — see the comment in `colors.xml` for the reasoning (this app shows relative proportions among several people, which doesn't map onto a single-value 3-color signal). Stopping a session now freezes the last-seen durations as a "Session summary" instead of clearing them (previously a real bug: `stopSession()` cleared `speakerListContainer` immediately, discarding the very thing an end-of-session view needs to show).)*
- Handle edge cases visibly: nobody has spoken yet, one dominant speaker, speaker cap exceeded. *(Done 2026-09-04 — an empty-state placeholder ("Nobody has spoken yet") covers both the not-yet-spoken case and an all-silent stopped session; one dominant speaker is handled implicitly by the proportional bars (no special-case code needed); speaker-cap-exceeded shows an explicit hint once the found-speaker count reaches what the user was asked for, so a plateau in the list reads as expected behavior, not a bug — see DEVELOPMENT_PLAN.md §2's overflow-folds-into-nearest-slot behavior, unchanged, just now surfaced in the UI.)*
- **Exit criteria**: a friend/family test session (not just the developer) runs end-to-end and the reported percentages match their own honest impression of who talked most. *(Owner ran a live multi-person test session 2026-09-04 on the physical device and reported it successful — this exit criterion is met, though no independent friend/family session beyond the owner's own test has been run yet.)*

### Phase 4 — Privacy hardening and testing
- Explicit audit (see §5) that no audio/features/embeddings touch disk anywhere, including third-party library defaults (ONNX Runtime/TFLite temp files, crash reporters if any are ever added, `Log` calls stripped in release). *(Done 2026-09-04 — `PrivacyStorageAuditTest` (instrumented) runs the real production pipeline — `VadSilero` → `SegmentAccumulator` → `TitaNetEmbedder` → `OnlineClusterer` → `SpeakerTimeAggregator`, not a mock — over a bundled 20s speech fixture, snapshots every private storage directory (`filesDir`, `cacheDir`, `noBackupFilesDir`, external files/cache dirs) before and after by absolute path and size, and asserts no new file appeared and no existing file grew. Passed on the physical Pixel 10 Pro, confirming (not just asserting) that neither `onnxruntime-android` nor sherpa-onnx's asset-based model loading write anything to disk as a side effect of real inference. Code-level review of `AudioCaptureService`/`TitaNetEmbedder`/`OnlineClusterer`/`SegmentAccumulator`: no `File`/`SharedPreferences`/database writes anywhere in the audio/feature/embedding path; the four `Log.e`/`Log.w` calls that exist are static diagnostic messages (buffer-size failures, permission errors) with no audio, embedding, or transcript content — safe to keep even though `isMinifyEnabled = false` in the release build type means they aren't stripped. No crash reporter is integrated. A short in-app privacy note ("Processed on-device only. Nothing is recorded, saved, or sent anywhere.") is now always visible in `MainActivity`, alongside the existing notification text.)*
- Instrumented tests feeding pre-recorded WAV fixtures through the full pipeline (see §6) to make VAD/clustering behavior regression-testable without a live mic. *(Done 2026-09-04 — `PrivacyStorageAuditTest` exercises the full pipeline against a bundled fixture and asserts real work happened (`segmentsWithEmbeddings > 0`, non-empty aggregator output) as a precondition for the storage audit to be meaningful. `DiarizationAccuracyTest` (new) closes the output-accuracy gap this note used to flag: a 75s clip cut from real AMI meeting audio (`ES2002a.Mix-Headset`, 230s-305s, all 4 AMI speakers present, the best-balanced window found across the three downloaded AMI pilot meetings), with ground truth from AMI's own NXT-XML segment annotations, bundled as `diarization_accuracy_fixture.wav` + `diarization_accuracy_fixture_reference.json` (`app/src/androidTest/assets/`). Scores the real on-device pipeline's output via best-permutation speaker-proportion overlap against ground truth (a purity-style metric, not full DER — the aggregator only exposes total duration per slot, not a timestamped hypothesis, so a real DER/Hungarian-matching score the way `research/`'s Python harness computes it with simpleder isn't available on-device) — `MIN_OVERLAP = 0.55`, empirically set from a real run (found all 4 slots, overlap 0.731), not guessed, same "measure first" approach as §13. `VadSileroParityTest` remains the only *exact*-match regression test, and it's VAD-only — `DiarizationAccuracyTest` is intentionally tolerant, since clustering output isn't deterministically exact the way VAD gating is.)*
- Battery/thermal profiling across a full session length on at least a mid-range device. *(Not done — needs a real ~45-minute session with profiling attached (e.g. Android Studio's Profiler or `adb shell dumpsys batterystats`/`thermalservice`), which wasn't run this pass. Still open.)*
- **Exit criteria**: privacy claims in the project brief are backed by an automated check, not just code review. *(Met for the storage/disk half — `PrivacyStorageAuditTest` is that automated check, and it passed on real hardware. Battery/thermal claims in §2's non-functional requirements remain unverified.)*

### Phase 5 — Polish and release prep
- Settings: sensitivity/threshold tuning, speaker-count cap, accessible (not purely color-based) fairness indicator given the "Lärmampel" inspiration is a literal traffic light. *(Done 2026-09-04 — new `AppSettings` (SharedPreferences-backed) plus a Settings dialog (`MainActivity.showSettingsDialog`, `dialog_settings.xml`) exposing VAD sensitivity (Normal/Aggressive/Very aggressive — `Mode.OFF` excluded, it disables VAD entirely and isn't a meaningful "sensitivity" choice) and the clustering similarity threshold (0.0–1.0, default 0.4). Both are read once at session start and passed to `AudioCaptureService` via intent extras (`EXTRA_VAD_MODE`, `EXTRA_CLUSTERING_THRESHOLD`), same pattern as `EXTRA_MAX_SPEAKERS`; the settings button is disabled while a session is running so it's clear mid-session changes wouldn't apply. Speaker-count cap: already covered by Phase 3's stepper (1–8, default 3). The accessible-fairness-indicator requirement was already met by Phase 3's bars-with-text-labels design (§9 decision 5) — never purely color-based.)*
- Accessibility pass (contrast, TalkBack labels, touch target sizes). *(Done 2026-09-04 — fixed a real bug: `btnRecord`'s `contentDescription` was static ("record") even after the button's visible text changed to "Stop", so TalkBack always announced the wrong action; now updated alongside the text in `updateUiForRunningState()`. Explicit 48dp minimum touch targets added to the speaker-count stepper buttons and (at the time) a standalone settings button — that button was later removed entirely by §10.2's Material 3 redesign in favor of a `MaterialToolbar` action icon, which has its own adequate touch target by construction; the underlying fix (contentDescription updates, stepper touch targets) still stands. Contrast: left as-is — the app already uses system default text/background colors and Material component styling rather than custom low-contrast choices, so no changes were needed; a full WCAG-level audit wasn't run.)*
- Store listing / release build signing, if the intent is to distribute beyond personal/family use. *(Scaffolded, not completed 2026-09-04 — owner's explicit choice: `app/build.gradle.kts` now reads a local, gitignored `app/keystore.properties` for the release `signingConfig` if present, falling back to an unsigned release build otherwise (verified: `./gradlew assembleRelease` succeeds either way). `app/keystore.properties.example` documents the exact `keytool` command and the format. No real keystore has been generated — deliberately deferred to closer to actual Play Store submission, per the owner's answer when asked. Store listing itself (screenshots, privacy policy hosting, Play Console account) is entirely unstarted and needs the owner's own Play Console access, which isn't something this session has.)*

## 5. Verifying the privacy guarantee (concrete, not aspirational)

"No audio is stored" needs to be something you can point to, given it's the app's core promise.
**Updated 2026-09-04 (§11.2)**: the guarantee is now "no *audio* is ever persisted, full stop; a
speaker's voice *embedding* is persisted only if a person using the app explicitly taps "remember
this speaker" and confirms the consent dialog" — narrower than the original blanket statement, by
deliberate owner decision (§9 decision 6), not a relaxation snuck in under the same wording. The
checklist below still describes the *default* pipeline (VAD → embedding → clustering →
aggregation), which is unchanged and still writes nothing to disk ever; `SpeakerProfileStore` is
the one, single, explicit exception, verified separately (`SpeakerProfileStoreTest`, §11.2).

- Code review checklist item: nothing in the audio/feature/embedding path is ever passed to a `File`, `SharedPreferences`, a database, or a logging call that survives in release builds.
- An instrumented test that runs a session against the app's own private storage directories before/after and asserts no new or growing files appear there.
- Explicit check of what ONNX Runtime/TFLite do with model *inputs* at runtime (as opposed to the model file itself, which is bundled app data, not user data) — some inference runtimes memory-map or cache intermediate tensors; confirm none of that lands on disk.
- A short privacy note in-app (and in the README once one exists) stating exactly what is processed, for how long, and where it goes (nowhere) — this also gets ahead of the legal wrinkle in §7.

## 6. Testing and validation strategy

- **Unit tests**: clustering/assignment logic (given a sequence of synthetic embeddings, does it produce the expected speaker-slot assignments and correctly detect a "new speaker"?), aggregator math, overflow/edge-case handling from §2 — all pure-Kotlin, no device needed.
- **Instrumented/on-device tests**: feed fixed WAV fixtures (a handful of labeled short multi-speaker clips, checked into the repo as test assets) through `AudioRecord`-shaped mocks or directly through the VAD → embedding → clustering pipeline, and assert against known-good outputs. This is what makes Phase 2's model swap-in/swap-out safe to iterate on.
- **Accuracy tracking**: keep the DER/proportion-error numbers from §3.2 as a small tracked benchmark (even a checked-in CSV/markdown table) so future model or threshold changes can be compared against a baseline instead of "it felt better."
- **Device matrix**: at minimum, the primary development phone plus one noticeably lower-spec device, across at least two Android versions within the `minSdk 29`–current range, given foreground-service and background-mic behavior has changed release to release.
- **Manual scenario testing**: overlapping speech, a quiet speaker vs. a loud one, someone leaving/re-joining mid-session, phone in a pocket vs. on the table.

## 7. Risks

| Risk | Why it matters | Mitigation |
|---|---|---|
| On-device inference too slow/battery-hungry for the chosen model | This is the exact risk flagged in the project brief | §3.2's device-measured benchmarking before committing; two-tier architecture keeps the expensive path off the silence-heavy majority of a session |
| Overlapping speech (people talking over each other) | Cluster-after-embed approaches (B/C/D) don't natively handle overlap; a debate or family dinner has plenty of it | Start by measuring how often it actually occurs in pilot recordings and how much it skews the *aggregate* proportions (may matter less than turn-level accuracy would suggest); track EEND-style approaches (E) as a later option if it turns out to matter a lot |
| Cold start / few-speakers-heard ambiguity | Clustering has nothing to compare against for the first speaker(s) | Explicit, tested cold-start policy (first N segments seed initial slots) rather than leaving it as emergent behavior |
| Processing other people's voices without robust consent handling | Even with nothing stored, live processing of others' speech (and, transiently, voice-biometric-like embeddings) is worth treating carefully — this is a room full of non-users, not just the app's owner | Visible recording indicator (the foreground-service notification is mandatory anyway), a simple in-app statement of what happens to the audio, and treating "everyone in the room should know" as a product requirement, not just a legal footnote |
| Model licensing | Pretrained speaker-embedding/VAD models often carry non-commercial or attribution terms | Check the license of whichever specific model checkpoint is bundled (Silero, ECAPA-TDNN variants, sherpa-onnx's bundled models) before any distribution beyond personal use |
| Foreground-service/background-mic platform changes | Android has tightened background microphone access release over release, and `targetSdk` (36 as of the 2026-09-04 bump, §12) will need to keep moving | Track Android release notes as part of each targetSdk bump; test the exact "cannot start a microphone foreground service from the background" restriction explicitly (see Phase 1) |
| Device fragmentation | A pipeline tuned/benchmarked only on the developer's own phone can silently fail on the hardware real users have | §6's device matrix, not skipped as "we'll deal with it later" |

## 8. Tooling and dependencies to add

Nothing beyond the Phase-0 default template exists yet (`gradle/libs.versions.toml` currently has no audio/ML libraries at all — see `STATUS.md`). Expect to add, roughly in the order they're needed:

- Kotlin coroutines (`kotlinx-coroutines-android`) for the capture/processing pipeline, replacing the raw `Thread` usage.
- An ONNX Runtime Mobile (`onnxruntime-android`) or TensorFlow Lite dependency, depending on which format the chosen VAD/embedding models ship in.
- Test dependencies for instrumented audio-fixture tests (the existing `androidx.test`/Espresso deps are already present but unused beyond the template stub).
- A Python environment (outside the Android project, e.g. a `research/` subfolder with its own `requirements.txt`) for the offline benchmarking harness in §3.2 — kept clearly separate from the shipped app.
- Basic CI config (GitHub Actions or equivalent) once the repo has a remote (Phase 0).

## 9. Decisions log

Resolved with the project owner on 2026-09-03 (superseding the original "open questions" list):

1. **Speaker count**: ~~configurable cap, default ~6, auto-discovered~~ **REVISED 2026-09-03: user
   provides (or accepts a default of) the expected speaker count at session start, default 3.**
   Checked empirically whether this would also fix §3.2's over-fragmentation problem on its own —
   it mostly doesn't: average DER across the AMI pilot is essentially unchanged (0.416 vs. the old
   cap's 0.417), a wash, not a fix (see `research/README.md` "Known speaker count" for the
   per-file numbers, which are similarly mixed — small gains on some files, small regressions on
   others). **The decision stands on its own merits, not on a DER improvement that didn't
   materialize**: it makes the *found* speaker count reliably match what the user was told to
   expect (3, or whatever they set) instead of an arbitrary number up to 6, which matters for
   usability even when the underlying per-frame accuracy is similar, and it sets up cleanly for a
   planned future feature — letting users name speakers, which already requires asking who's in
   the room, so asking for a count upfront isn't a new UX burden. Overflow beyond the estimate
   still folds into the nearest existing slot (unchanged from the original decision) rather than
   spawning unlimited new slots.
2. **Minimum device tier**: 2023+ mid-range phone floor. Phase 2's model choice can lean on this rather than over-constraining for very old hardware — still validated on more than one device per §6, just not the oldest end of the `minSdk 29` range.
3. **Data export**: strict — nothing survives closing the app. No export feature, opt-in or otherwise, for the initial build. This is the simplest stance to build and to honestly explain to everyone in the room, and it's a strict subset of "allow opt-in export" so it doesn't foreclose adding that later if wanted.
4. **Distribution scope**: public distribution (e.g. Play Store) is a goal, not just personal/family use. Consequences:
   - The model-licensing check in §7 (whichever VAD/embedding model Phase 2 selects) needs to happen *before* that model ships, not deferred to a hypothetical future release.
   - Phase 5's release-signing setup is real work to schedule, not a maybe.
   - The privacy story (§5) and the in-app disclosure of what's processed (§7) need to be solid enough to stand up to Play Store review and to strangers' scrutiny, not just to people who already trust the developer.
   - Everyone-in-the-room consent handling (§7) matters more once "everyone in the room" might not know the developer at all.

5. **Fairness-indicator styling** (resolved 2026-09-04, when Phase 3's UI was actually built):
   bars-only, with a distinguishable color per speaker slot — not a literal red/yellow/green
   traffic light. A single-value 3-color signal fits a single continuous quantity (e.g. room
   noise level, the original Lärmampel's actual use case); this app tracks relative proportions
   *among several people*, which doesn't collapse onto three semantic buckets. See `colors.xml`.
6. **Cross-session speaker re-identification scope** (resolved 2026-09-04, unblocking §11.2):
   *anyone's* voice can be remembered, not just the phone owner's — decided against the narrower
   "self-only" alternative that would have sidestepped most of the GDPR/third-party-biometric
   concerns §11.2 raises, because the useful case (a recurring meeting group, a classroom, a
   family) needs everyone recognized, not just the operator. This is *not* the same as blessing
   passive fingerprinting: the concrete design that makes this acceptable is exactly what §11.2
   now documents as built — a per-speaker opt-in action (never automatic), a consent dialog that
   states this is only appropriate with that person's actual agreement and explicitly recommends
   *against* remembering anyone but yourself or any child, on-device-only storage encrypted under
   a hardware-backed Keystore key, a hard cap of 8 profiles, and a 5-day-since-last-seen rolling
   expiry so nothing lingers indefinitely just because it was never explicitly deleted. The
   consent dialog's wording and the retention/cap numbers came directly from the owner, not
   inferred.

## 10. UI testing, Material 3 redesign, launcher icon (2026-09-04, condensed 2026-09-05)

Fully done; condensed here since the implementation detail is now just "read the current code."
Partly guided by owner-provided `HOW-TO-ANDROID-ONNX.md` (project root) — read that directly for
Android/ONNX app patterns in general, not reproduced here.

**UI testing**: `MainActivityUiTest` + `MainActivitySessionTest` (instrumented) and
`ScreenshotLightTest`/`ScreenshotDarkTest` (Paparazzi, JVM-only, goldens under
`app/src/test/snapshots/`, verify via `./gradlew verifyPaparazziDebug`). Espresso's accessibility
scanner (`AccessibilityChecks.enable()`) runs on every `MainActivityUiTest` case. Found a real bug
while adding rotation-survival coverage: `MainActivity` has no `configChanges` override, so a
rotation fully recreates it, and `speakerCount`/`speakerNames`/the frozen session summary used to
silently reset — fixed via `onSaveInstanceState`/`restoreInstanceState`, which is why that exists.

**Material 3 redesign**: replaced a hand-positioned settings button (which overlapped other
content) and hand-built views throughout with idiomatic M3 components (`MaterialToolbar`,
`CoordinatorLayout`+`AppBarLayout`, `ExtendedFloatingActionButton`, `MaterialCardView`+
`LinearProgressIndicator`, `MaterialAlertDialogBuilder`). Owner explicitly chose to stay
View-based rather than migrate to Compose, for lower risk and to keep Espresso as the test tool —
revisit that choice explicitly if a Compose migration ever comes up, don't assume it's settled
forever.

**Locale fix**: `strings.xml` used to mix English with one untranslated colloquial German string
(`record` = "Losi los") despite no `values-de` existing. Now all-English; `app_name`
("Laberampel") deliberately stays German — it's the product's name, not a string to translate.

**Launcher icon** (redrawn 2026-09-05 for a real bug, §21 — this describes only the still-current
design intent): a white speech bubble holding three stacked dots in the app's own
`speaker_1`/`speaker_2`/`speaker_3` colors, tapering largest-to-smallest — a nod to "-ampel"
(traffic light) without literally reproducing a red/yellow/green semaphore (§9 decision 5: this
app tracks relative proportions among several people, not one value). Proper adaptive icon
(background/foreground/monochrome); monochrome cuts the three dots as `evenOdd` holes since a
single system-chosen tint would otherwise make same-color dots vanish into a same-color bubble.

**One standing landmine, still unaddressed**: no ProGuard/R8 keep rules exist yet for
`ai.onnxruntime.**`/`com.k2fsa.sherpa.onnx.**` (`app/proguard-rules.pro` is still the empty
default). Harmless while `isMinifyEnabled = false` on release, but turning that on later will
silently strip these classes and crash with `NoClassDefFoundError`/`UnsatisfiedLinkError` — add
the keep rules in the same change that ever flips `isMinifyEnabled` to true.

## 11. Speaker naming and cross-session re-identification (2026-09-04, condensed 2026-09-05)

### 11.1 Editable speaker labels ("Speaker 1" → a real name)
Tapping a speaker's card opens a rename dialog (`dialog_rename_speaker.xml`,
`MainActivity.showRenameSpeakerDialog`). Names live in a plain in-memory
`speakerNames: MutableMap<Int, String>`, session-only unless §11.2's remember flow is used —
naming something already computed for the current session only was assessed as no bigger a
privacy step than picking the speaker count already is.

### 11.2 Persisting speaker embeddings + names across sessions
This directly touched the project's core privacy posture and needed the owner's explicit sign-off
before any code — not just a green light to build a feature. §9 decision 6 is the scope call that
unblocked it: *anyone's* voice may be remembered (not just the owner's), but only via an explicit
opt-in action with a consent step, never passively.

**Design, exactly as the owner specified** (`SpeakerProfileStore.kt`):
- **Entry point**: a fingerprint-icon button in the rename dialog ("Remember this speaker" /
  "Forget this speaker"), deliberately not a generic Save icon — this saves a voice biometric, a
  materially different action from saving a typed name.
- **Consent dialog** before any save: on-device only, never sent anywhere (the app has no
  `INTERNET` permission at all — a structural guarantee, not just a policy promise, true even in
  airplane mode); only do this with the person's actual agreement; auto-deleted if unseen for 5
  days, or wipeable immediately from Settings; explicit recommendation to only remember your own
  voice, never a child's. A confirmation checkbox gates the save — no checkbox, no save.
- **Storage**: `{id, name, embedding, preferredColor?, createdAtMs, lastSeenAtMs}` in
  `context.noBackupFilesDir` (platform-excluded from backup, not just an XML rule) as a single
  `EncryptedFile` (AES256-GCM under a hardware-backed Keystore `MasterKey`) — the ciphertext alone,
  even pulled off a rooted device, isn't decryptable without also compromising the device's secure
  hardware.
- **Retention**: capped at `MAX_PROFILES = 8` ("enough for a friends group" — a larger cap is
  explicitly left for a not-yet-built commercial tier), swept once per launch for anything unseen
  in 5 days. `AudioCaptureService` seeds `OnlineClusterer` from stored profiles at session start
  (most-recently-seen first, so a cap-truncation drops the least-recently-seen), and calls
  `markSeen` for any seeded slot that gets real speech, resetting its 5-day clock.
- **Settings**: a "Remembered speakers" count + a "Wipe remembered speakers" control.
- **Privacy guarantee, rewritten not relaxed**: no *audio* is ever persisted, full stop; a
  speaker's voice embedding is persisted only through this one explicit, consent-gated path — see
  `CLAUDE.md` for the exact current wording. `PrivacyStorageAuditTest` is unchanged and still
  valid: the ordinary pipeline never calls `SpeakerProfileStore`, so "no new files" still holds
  for any session that doesn't explicitly remember someone.

**A real bug found via the owner's own on-device check, fixed same day**: after "Wipe remembered
speakers," a previously-remembered speaker's *name* kept showing — the wipe itself worked, but
`MainActivity`'s own bookkeeping (`speakerProfileIdsBySlot`, `speakerNames`) wasn't cleared
alongside it, so nothing visibly changed. Fixed in both the Settings-wipe and per-speaker-forget
paths. Worth remembering as a pattern: clearing a backing store isn't enough if the UI layer keeps
its own derived state that doesn't get told about it.

## 12. AGP/Kotlin/Gradle version bump + APK size mitigation (done 2026-09-04, condensed 2026-09-05)

AGP 8.3.0→9.3.0, Kotlin 1.9.0→2.4.10, Gradle 8.4→9.7.1, compileSdk 34→37, targetSdk 34→36,
Java/Kotlin target 1.8→21. `minSdk` unchanged (29).

**Load-bearing gotchas from this bump** (see CLAUDE.md for the still-current summary of these):
AGP 9's built-in Kotlin support rejects the old separate `org.jetbrains.kotlin.android` plugin
outright — removed; the Kotlin version is now pinned via a `buildscript` classpath entry in the
root `build.gradle.kts` instead, with `gradle/libs.versions.toml`'s `kotlin` entry still the
single source of truth. Building needs a full JDK (`javac`, not just a JRE) — this machine's
`java-17`/`java-21` were JRE-only; `java-25-openjdk-amd64` worked. The `android-vad` JitPack pin
stayed at v2.0.6 deliberately in this same pass (v2.0.10 needing Kotlin 2.2.0+ is no longer a
blocker now that Kotlin is 2.4.10, but re-validating VAD parity against a different upstream
release wasn't worth bundling into an already-risky tooling bump) — upgrading it is unblocked
whenever wanted, just not done here.

**Verified**: full build/test matrix passed, including a real live session on the physical Pixel
10 Pro with logcat confirming both native libraries (`libonnxruntime4j_jni.so`,
`libsherpa-onnx-jni.so`) actually loading under the new toolchain — the area with the most
bump-related risk.

**APK size**: `packaging.jniLibs.useLegacyPackaging = false` added (native libs uncompressed/
`mmap`-able), dropping the debug APK from ~207MB to 172MB. The real fix for Play Store users is
the Android App Bundle (`bundleRelease`, 88MB `.aab`): Play's Dynamic Delivery serves only the one
ABI slice a device needs, so an `arm64-v8a` phone downloads ~39MB of native libs instead of the
~122MB all four bundled ABIs total — confirmed via the `.aab`'s actual per-ABI entries, not
estimated.

**Surfaced a genuinely serious, separate finding while re-verifying on-device**: a real "Android
App Compatibility" warning naming the vendored native libraries as **not 16KB-page-size
compatible** — a real, current Play Store submission requirement. Not fixed in this section; see
§13 for the fix (`onnxruntime-android` bumped to 1.28.0, chosen empirically).

## 13. 16KB page-size compatibility — fixed (2026-09-04)

Resolves the finding flagged at the end of §12, per explicit owner request ("fix the 16KB
thingy"). Root cause and fix, isolated per file, verified empirically throughout rather than
trusting version numbers or public API claims:

- **`libonnxruntime.so` / `libonnxruntime4j_jni.so`** (from `onnxruntime-android`, pulled in
  transitively by Silero VAD via `android-vad`): confirmed via direct `readelf -lW` inspection
  that `onnxruntime-android:1.16.3` (the version this project had pinned since Phase 1, March
  2024) ships LOAD segments aligned to `0x1000` (4KB), not `0x4000` (16KB) — genuinely
  non-compliant, not a checker false positive. Fixed with an explicit direct dependency on a
  newer version in `app/build.gradle.kts` (`libs.onnxruntime.android`), which Gradle resolves
  app-wide over the older transitive one (highest-requested-version-wins is standard Gradle
  conflict resolution).
- **Which version, chosen empirically**: downloaded and `readelf`/`strings`-inspected
  `onnxruntime-android` 1.18.0 through 1.29.0 directly from Maven Central rather than trusting
  release notes.
  - 1.18.0: still 4KB-aligned.
  - 1.20.0 through 1.28.0: 16KB-aligned, and clean of the issue below.
  - 1.29.0 (latest, and where this was initially pinned): 16KB-aligned, but introduces a real
    regression.
- **A genuine new regression found along the way**: bumping to 1.29.0 and rerunning
  `PrivacyStorageAuditTest` caught an actual privacy violation — a `mat-debug-<pid>.log` file
  (0 bytes, but still a real violation of "nothing written to persistent storage") appears in the
  app's cache directory the moment `OrtEnvironment` initializes. Traced via binary string search
  (`strings libonnxruntime.so | grep mat-debug`) to Microsoft's own `cpp_client_telemetry`
  (1DS/Aria) SDK, bundled into `onnxruntime-android` starting somewhere between 1.27.0 and 1.29.0
  (confirmed by string-searching each version directly: 1.27.0 and earlier have no such string,
  1.29.0 does). The public `OrtEnvironment.setTelemetry(false)` API — the obvious first fix — was
  tried first and does **not** prevent the file's creation: confirmed empirically on the physical
  device with a `pm clear`-fresh app state, calling it as early as `Application.onCreate()` (the
  earliest possible hook, via a short-lived `LaberampelApplication` class built specifically to
  test this). The file still appeared regardless — the underlying 1DS PAL log gets created as a
  side effect of environment initialization itself, before any Java-level telemetry toggle can
  take effect.
- **Actual fix**: pinned to **`onnxruntime-android` 1.28.0**, not 1.29.0 — the newest version
  that is both 16KB-aligned and predates the telemetry SDK integration entirely. Confirmed on the
  physical device with a `pm clear`-fresh app: starting a real live capture session leaves the
  cache directory completely empty, and the only file anywhere in app data is
  `files/profileInstalled` (a standard Android baseline-profile artifact, unrelated to audio or
  telemetry). The `setTelemetry(false)`/`LaberampelApplication` workaround was removed entirely
  once the version pin alone was confirmed sufficient — shipping non-functional defensive code
  with a misleading justification would be worse than not having it at all.
- **`libsherpa-onnx-jni.so`** (the vendored sherpa-onnx static-link build, still pinned to
  v1.13.7, unchanged): directly `readelf`-inspected and confirmed **already 16KB-aligned**
  (`0x4000`) in both the locally-fetched copy and the actually-installed APK on the physical
  device. The on-device system compatibility warning's "Unbekannter Fehler" ("Unknown error") for
  this specific file is most likely a checker quirk on an unusually-structured statically-linked
  binary, not a real incompatibility — the ELF program headers are unambiguous ground truth. No
  change needed here.

**Verified**: `assembleDebug`/`assembleRelease`/`bundleRelease`/`testDebugUnitTest`/
`assembleDebugAndroidTest` all succeed. All 5 instrumented tests pass on the emulator, including
`VadSileroParityTest` — confirming the `onnxruntime-android` version change (1.16.3 → 1.28.0, a
4-minor-version jump) doesn't alter VAD output frame-for-frame. On the physical Pixel 10 Pro, with
a `pm clear`-fresh install: `readelf` on the actually-installed APK's three native libraries all
show `0x4000` alignment; a real live capture session starts (`startForegroundCount=1`), produces
no crash, and leaves the cache/files directories exactly as they were before (no new files at
all); stops cleanly with the foreground service count back to 0. The system's own "Android App
Compatibility" dialog was not independently re-observed as a UI element in this pass (an earlier
"Don't show again" tap on it suppressed it for this specific install), so the on-device
confirmation here rests on direct binary inspection rather than the dialog's absence — stronger
evidence, not weaker, but worth knowing if anyone goes looking for the dialog itself and doesn't
find it.

**Also fixed, same request**: editable speaker names (§11.1) previously got wiped on every
Stop → Start cycle within the same app session, which the owner found surprising after actually
testing the feature — `MainActivity.speakerNames` no longer gets cleared in
`clearForNewSession()`, only `lastKnownDurations` does. Names now persist for as long as the app
process is alive, same as anything else kept purely in memory; still lost on a full app restart,
consistent with the no-disk-persistence guarantee. Documented as a heuristic, not a guaranteed
identity match, in the field's own doc comment: `OnlineClusterer` cold-starts every session, so a
name is really attached to a slot index, which could end up on the wrong person if the speaking
order differs between restarts — true cross-session re-identification is still §11.2, deliberately
not this.

## 14. Prep for the two remaining held-back items (2026-09-04) — not started, ready-to-run only

Per explicit owner instruction, battery/thermal profiling (STATUS.md next-step #2) and the
release keystore/Play Console work (#5) are deliberately **not done** this pass — but the owner
also asked for whatever prep makes sense without actually doing either. This section is that prep:
concrete, ready-to-run procedures, not new decisions.

### 14.1 Battery/thermal profiling — procedure ready, not run
No substitute for a real ~45 minute live session with a human talking, so this couldn't be done as
part of this session (no live mic input available here). When it is run:

```bash
# Reset stats right before starting the session, so the window is clean
adb shell dumpsys batterystats --reset

# ... run a real ~45 min live multi-speaker session on the physical device ...

# Pull the app-specific battery attribution
adb shell dumpsys batterystats de.konradvoelkel.laberampel > batterystats.txt

# Thermal status before/during/after (repeat during the session to see if/when it climbs)
adb shell dumpsys thermalservice | grep -A5 "Current temperatures"
```

Also worth capturing from Android Studio's own Profiler (attach to the running app during the
session) rather than only `dumpsys`: CPU usage over time (expect the ONNX Runtime inference calls
to show as periodic spikes, not a constant load, since they only run per completed speech segment,
not every frame) and whether GC pressure from the per-segment `FloatArray`/embedding allocations is
visible. Record results as a new `research/results/battery_profile_<date>.md` (or similar),
matching this repo's existing pattern of checked-in, dated result files rather than only a verbal
report — see `research/results/` for the shape other benchmark write-ups already use.

### 14.2 Release keystore + Play Console — most prep done 2026-09-04, keystore done 2026-09-07, repo side done 2026-09-16

**2026-09-16 — the owner has a Play developer account; what changed and what is left.** Three
things in the repo would have been rejected at upload and were fixed:

1. **`applicationId` was `com.example.laberampel`** — Play Console refuses `com.example.*` outright.
   Now **`de.konradvoelkel.laberampel`** (owner's choice). Only `applicationId` changed; the Kotlin
   `namespace` and every package/class name stay `com.example.laberampel` — the AAB's manifest
   confirms `de.konradvoelkel.laberampel` as the package with fully-qualified
   `com.example.laberampel.MainActivity` etc. as components, which is fine. Consequences: the
   instrumented-test package is now `de.konradvoelkel.laberampel.test`, the on-device data dirs
   moved (`research/README.md`, `check_parity_result.py`, §14.1 and §20 paths updated), and a
   device with the old package installed gets a *second* app rather than an upgrade — uninstall
   the `com.example` one. **Permanent from the first upload; never change it again.**
2. **Store screenshots** were 1344x2992 RGBA. Play's phone-screenshot rules: 24-bit PNG/JPEG with
   no alpha, each side 320–3840 px, longest side at most twice the shortest (9:16 exactly is only
   needed for *featuring* eligibility). Now 1344x2680 RGB, reduced by removing bands verified to be
   uniform background (asserted pixel-wise, not eyeballed) so no content was cut; checked visually
   on a contact sheet afterwards — the first attempt, cropping the bottom, took the Start button
   with it. ~~They still depict the pre-W3 UI and should be retaken.~~ **Retaken the same day**
   against the current UI on the emulator (release build, real package) as unedited renders: the
   emulator display was set to 1344x2680 (`wm size`) at density 432 (`wm density`) — at the
   stock 480 the taller knob-bearing Settings dialog scrolls and clips on a 2:1 screen — with
   SystemUI demo mode for a clean status bar. `store_listing/LISTING.md` has the procedure.
3. **`versionName`** `1.0` → `0.1.0` to match `v0.1.0-alpha`. `versionCode` stays 1 and must
   strictly increase with every Play upload from now on, closed-testing uploads included.

Also corrected in `store_listing/LISTING.md`: the data-safety draft answered "collects: audio",
but Play defines collection as transmission off the device; ephemeral in-memory processing and
on-device-only storage are explicitly excluded. With no `INTERNET` permission the honest answer
is most likely "does not collect or share user data" — the draft would have put a false "collects
audio" label on a privacy-first app. The owner should still answer from the form's own
definitions at submission time.

**Verified**: `./gradlew bundleRelease` (JDK 25) produces a signed
`app/build/outputs/bundle/release/app-release.aab` (101 MB; contains all four ABIs including x86,
which Play never serves to a phone — Dynamic Delivery hands each device only its own), package
`de.konradvoelkel.laberampel`, `versionName` 0.1.0, `jarsigner -verify` reports the §14.2 key's
`CN=Konrad Voelkel, O=Laberampel, C=DE`.

**Owner-side, in order** (none of this can be done from a session):
1. Back up `~/.android-signing/laberampel/laberampel-release.jks` and the password from
   `app/keystore.properties`. On first upload this becomes the Play *upload key* for good (Play App
   Signing is mandatory for new apps — accept "let Google generate the app signing key").
2. Put `PRIVACY_POLICY.md`'s text live at **https://laberampel.konradvoelkel.de/privacy** (owner's
   decision, self-hosted, not GitHub Pages — which would not work on a private free-plan repo
   anyway). Required before any track can roll out, since `RECORD_AUDIO` is a sensitive
   permission.
3. Play Console → Create app (Laberampel, App, Free — "free" is irreversible, which is intended).
4. Dashboard "Set up your app": privacy policy URL; App access = all functionality available
   without special access; Ads = no; Content rating questionnaire; Target audience = 13+ or 18+
   (**not** under-13 — that triggers the Families policy; children appearing as *speakers* is not
   the same as targeting them as users); News app = no; Data safety (see the correction above);
   Store listing from `LISTING.md` + `store_listing/assets/` + at least two screenshots.
5. Testing → Closed testing → create a track, testers by email list or Google Group (Google
   accounts required), upload the AAB, roll out. The first closed-testing release is reviewed by
   Google before testers can see it (hours to days). Send testers the track's opt-in link.
6. Personal accounts created after November 2023 need **≥12 opted-in testers for 14 continuous
   days** of closed testing before production access can be requested — size the tester list with
   that in mind if the app is ever to leave testing.

Earlier state of this section follows.

**Keystore**: ~~still not generated~~ **DONE 2026-09-07**, at the owner's explicit request. An
earlier attempt (2026-09-04) was refused by the harness's own permission classifier; the owner's
direct instruction this time resolved that. What exists now:

- `~/.android-signing/laberampel/laberampel-release.jks` — RSA 2048, validity 10000 days, alias
  `laberampel`, DN `CN=Konrad Voelkel, O=Laberampel, C=DE`. Deliberately **outside the repo**
  (`chmod 600`, inside a `chmod 700` directory), so no future `git add -A` can reach it at all —
  belt and braces on top of the existing `*.jks` ignore rule.
- `app/keystore.properties` — gitignored via `app/.gitignore`, `chmod 600`, holding the store path
  and a 40-character random password (same value for store and key). Its header repeats the
  back-it-up warning.
- **Verified, not assumed**: `./gradlew assembleRelease` produced a signed APK, and
  `apksigner verify --print-certs` reports `Signer #1 certificate DN: CN=Konrad Voelkel,
  O=Laberampel, C=DE` with SHA-256 digest `442aefdb...654a` — matching `keytool -list`'s own
  fingerprint for the generated key.

**Still the owner's to do**: copy the `.jks` file *and* the password out of
`app/keystore.properties` into a password manager. They currently exist in exactly one place on one
disk. Nothing has been published with this key yet, so regenerating it is still cheap — that stops
being true the moment it becomes a Play upload key.

**Store listing — done this pass, except what needs the physical device or a Play Console account**:
- `store_listing/LISTING.md` (new): app title, short description (80/80 chars), full description,
  suggested category, draft content-rating and data-safety-form answers (all derived from the
  app's actual current behavior, not aspirational), and the release-track recommendation (Closed
  testing, Play's current name for what "alpha" means there).
- `store_listing/screenshots/` (new): four real on-device screenshots from the emulator (API 36,
  driven via `adb shell input`/`uiautomator dump`, not hand-captured) — empty state light/dark,
  a live "Listening — silence" session, and the Settings dialog. **Still missing**: a live session
  with actual multi-speaker bars (needs a real conversation on the physical device — the emulator
  has no mic) and a larger-screen/tablet screenshot.
- `store_listing/assets/ic_launcher_hires_512.png` (new): the Play Store hi-res icon requirement,
  composited from the *real* launcher icon layers (`ic_launcher_background.xml` +
  `ic_launcher_foreground.xml`, rendered via a throwaway Paparazzi test, composited with PIL) so it
  can't visually drift from the actual app icon the way a hand-redrawn copy could.
- `store_listing/assets/feature_graphic_1024x500.png` (new): a first-pass 1024x500 banner, same
  brand colors/icon — the tagline copy is a draft, worth the owner's own pass.
- Privacy policy: `PRIVACY_POLICY.md`'s text was published as a designed page at
  https://claude.ai/code/artifact/747474eb-60c1-4cc8-8985-58303301462c — **that link is private
  until shared from the page's own share menu**, so it is not yet a usable Play Console URL either
  way; the owner still needs to either share that link or move the content to a more permanent host
  (e.g. GitHub Pages for this repo), and review the wording either way.
- Data safety form: draft answers are in `store_listing/LISTING.md`, written to stay consistent
  with `PRIVACY_POLICY.md`'s language.

**Still entirely blocked on the owner's own action, not attempted here**: creating a Google Play
Developer account (a real account + a one-time registration fee — squarely outside what this
session can or should do on someone's behalf), and everything inside Play Console itself (the
actual listing submission, the tester list for Closed testing, content-rating questionnaire,
final data-safety-form submission).

## 15. Pre-publication audit and licensing (2026-09-04, condensed 2026-09-05)

Full commit history audited for secrets (clean) before sharing the APK via a public repo.
Vendored-binary licensing (TitaNet, AMI fixture, Silero VAD, sherpa-onnx, ONNX Runtime) already
compatible with redistribution and documented (`app/THIRD_PARTY_PROVENANCE.md`,
`research/models/PROVENANCE*.md`) — two real gaps found and fixed: CI never called
`fetch_vendored_deps.sh` (a fresh checkout would silently build without embedding extraction), and
the AMI fixture's CC BY 4.0 attribution wasn't next to the binary itself.

**Owner's choices**: **MIT** license for Laberampel's own source (vendored components keep their
own licenses, unchanged); an in-app **"Open source licenses" screen**
(`OpenSourceLicensesActivity`, Settings → "Open source licenses", content from
`app/src/main/assets/open_source_notices.txt`) since Apache-2.0 in particular expects attribution
to travel with *distributed* copies, not just live in the source repo. Deliberately excludes
androidTest-only/test-only dependencies (AMI fixture, Paparazzi) that never ship in the actual
APK. Found and fixed a real edge-to-edge/toolbar-title rendering bug on this new screen while
verifying it on-device.

## 16. Repository made public, first alpha release (2026-09-04)

Pushed to `https://github.com/konradvoelkel/laberampel` and released `v0.1.0-alpha` (debug-signed
APK, no release keystore needed). **Correction worth remembering**: initially assumed the repo was
public because `git ls-remote` succeeded — that's misleading, since it silently used
locally-authenticated credentials. `gh api .../laberampel --jq '.private'` is the actual check;
confirmed private, and the owner chose to keep it that way for now.

This produced the project's first real CI run ever (the workflow existed since Phase 0 but had no
remote to trigger on before), which found and fixed two genuine bugs in `android-ci.yml`:
`sdkmanager` isn't on `PATH` by default on `ubuntu-latest` (needed `android-actions/setup-android@v3`),
and the correct package name for compileSdk 37 is `platforms;android-37.0`, not `platforms;android-37`.

## 17. Real usage feedback: phantom speakers, and a disproven hypothesis (2026-09-04)

First real mixed-use feedback from the owner after `v0.1.0-alpha`: worked well with their wife
(2 people), but with an office colleague their two voices got conflated into one, and separately,
"some noises were tracked as another voice, which then went unused but still showed up."

**Two different problems, not one**:

1. **Two real people conflated into one slot** — `similarityThreshold` (Settings → "Speaker
   clustering threshold," default 0.4) was too permissive for that specific pair of voices: their
   embeddings were similar enough to clear the bar, so the second speaker got folded into the
   first's slot instead of starting a new one. This is the existing, already-user-facing lever for
   this exact problem — raising it makes two different people less likely to merge, at the cost of
   the *same* person being more likely to fragment into extra slots (see finding 2). No code
   change here; pointed the owner at the existing setting, honestly framed as a real trade-off, not
   a free fix. Deeper retuning of the default itself would need new sweep data, not a guess, and
   revisits a dimension the owner already asked to stop tuning once (`OnlineClusterer`'s own doc
   comment) -- worth reopening explicitly if the owner wants to, not silently.

2. **Phantom "speaker" rows that pick up noise/echo and then just sit there.** Hypothesis before
   measuring: short segments produce noisy TitaNet embeddings that don't match anyone, spawning a
   spurious cluster -- so raising `SegmentAccumulator.MIN_SEGMENT_S` (0.3s, inherited unchanged
   from candidate B's MFCC-tuned chunking, never independently validated for TitaNet) should help.
   **Checked empirically before touching the constant, per this file's own "measure first" habit
   (§13) -- and the hypothesis did not hold.** `research/scripts/sweep_min_segment_s.py` (new,
   kept for reproducibility) reruns candidate C against the full AMI pilot at the app's real
   default threshold (0.4) and an *uncapped* `max_speakers=8`, sweeping `MIN_SEGMENT_S` from 0.3s
   to 1.3s. Result (`research/results/min_segment_s_sweep_summary.md`): **every single file, at
   every segment-length value tested, found exactly 8 speakers** -- the clusterer maxes out
   whatever capacity it's given, essentially independent of segment length -- and DER didn't
   improve (if anything, slightly worse at longer minimums, since more real speech gets discarded
   without buying back any of the fragmentation). Raising `MIN_SEGMENT_S` was **not implemented**
   as a result of this negative finding, recorded here so the same idea doesn't get silently
   retried later without the data that already ruled it out.

   That sweep also explains the *mechanism*, not just confirms the symptom: this exact
   `Found == max_speakers` pattern is already visible in the project's own prior research
   (`research/results/known_speaker_count_results.md`, §9 decision 1's confirming check) --
   whenever `max_speakers` is set higher than the number of genuinely distinct voices actually
   present, the clusterer reliably fills every remaining slot with *something* (an echo, room
   noise, a mis-clustered sliver of real speech) rather than leaving capacity unused. A "phantom
   speaker" isn't really a rare noise-triggered edge case -- it's the expected outcome whenever the
   expected speaker count is set even slightly higher than reality, which is a common, ordinary
   thing for a user to do (not knowing exactly who'll end up speaking before a session starts).

**What was actually fixed**: `MainActivity.renderInto()` now hides any slot with less than
`MIN_DISPLAYED_DURATION_MS` (2000ms) of accumulated speech from the list entirely, rather than
showing every slot the clusterer ever created. Percentages are computed over only the visible
speakers' total, so what's shown still sums to 100%. This is a **display-only** change -- it
doesn't touch clustering accuracy, the underlying slot still occupies capacity internally (so the
existing "speaker cap reached" hint logic, which needs to know about real slot usage, still checks
the unfiltered count) -- but it directly addresses "went unused but still showed up," the exact
symptom reported, without risking a regression in the tuned pipeline the way a clustering-side
change would. The 2000ms threshold is a UX judgment call (documented in the constant's own
comment), not a swept/measured value the way the clustering threshold and segment-length constants
are -- safe to retune on its own without touching the pipeline.

**Verified**: `assembleDebug`, `testDebugUnitTest` (all passing), and all 14 instrumented tests
pass. Not yet independently re-confirmed against a real live conflated-voices/phantom-speaker
session on the physical device by the owner -- worth a real check next session with people
around, now that the display fix and the Settings lever are both easier to try together.

## 18. Researched and rejected: stereo/multi-mic positional tracking for disambiguation (2026-09-05)

Owner asked whether a phone's stereo/multi mics could be used for positional (direction-of-arrival)
tracking to improve speaker disambiguation, on the hunch that recent research might make this
cheap to add. Ran this as a literature + Android-platform research task (no code changes) via a
scheduled cloud routine, then filled in the platform-API details directly after the routine's
own report got cut off mid-answer in the run log. **Conclusion: not worth prototyping** -- recorded
here so the idea isn't silently re-proposed without this context.

**The literature is directly on-point, and it already answered the question.** Two papers from the
same Google research effort attack almost exactly this problem (mobile, real-time,
group-conversation diarization improved via directionality):

- **SpeechCompass** (Dementyev et al., *ACM CHI 2025*, Best Paper Award,
  [arXiv:2502.08848](https://arxiv.org/pdf/2502.08848),
  [code](https://github.com/google-deepmind/speech-compass)) -- gives mobile live-captioning apps
  directional/diarization info in group conversations, using classical DSP (GCC-PHAT + kernel
  density estimation) chosen deliberately over deep learning for low latency/power. Critically, it
  does **not** use the phone's built-in mics: it needs a **custom phone case with 4 external
  digital microphones** feeding a dedicated low-power STM32L55 microcontroller that does all the
  localization math and streams just an angle estimate back over USB. The authors state plainly
  that closely-spaced microphones in typical mobile devices aren't suited to do direction-of-arrival
  estimation the way a proper microphone array is.
- **LiveLocalizer** (*UIST 2023 Adjunct*) -- same team's predecessor, same design choice: a 4-mic
  custom case + low-power MCU, explicitly built as a phone-case accessory rather than relying on
  the phone's own 2 mics.
- **SMP-PHAT** ([arXiv:2203.14409](https://arxiv.org/pdf/2203.14409), 2022) -- a genuinely cheap
  DoA algorithm (up to ~39x less compute than SRP-PHAT), but still designed for a real microphone
  array, not two mics a few cm apart on one phone. Confirms compute cost isn't the blocker here;
  hardware geometry is.

**The Android platform confirms there's no shortcut around needing that extra hardware.**
`AudioManager.getMicrophones()` / `MicrophoneInfo` can report each mic's physical
position/orientation, but a standard capture stream downmixes to one channel --
`MicrophoneInfo.getChannelMapping()` only returns per-mic entries when queried from an *active*
`AudioRecord`, and even then reflects how the OS mixed the mics, not independent raw streams a
third-party app can DOA-process itself. `MediaRecorder.AudioSource.UNPROCESSED` exists to bypass
AGC/AEC/noise-suppression, but per the
[CDD](https://android.googlesource.com/platform/compatibility/cdd/+/refs/tags/android-wear-p-preview-2/5_multimedia/5_11_unprocessed-audio.md)
it's conditional per-device (`PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`) and defined as a single
clean channel, not a synchronized multi-mic feed. Synchronized raw multi-mic PCM access is reserved
for OEM-privileged audio HAL code (AOSP's "Concurrent capture" / "Combined audio device routing"
docs), not something a third-party app on a 2023+ mid-range phone can rely on across vendors.

**Why it wouldn't help even if the API existed**: Laberampel's actual use case is a phone sitting on
a table with speakers seated arbitrarily around it, sometimes moving -- so a DOA angle isn't a
stable per-speaker feature for the session even in principle, on top of the front-back ambiguity and
poor angular resolution inherent to mics a few cm apart. And if it did work, any derived directional
data would need the same "never persisted, session-only" treatment as the rest of the pipeline (§5)
-- an added constraint, moot given the above.

**Decision**: not implemented, not planned. The existing VAD -> embedding -> clustering ->
aggregation pipeline stays the approach; positional tracking would require external hardware
(extra mics + MCU) that's out of scope for a single-app, no-accessory product.

## 19. Live-adjustable clustering threshold (rotary knob) and per-speaker color (2026-09-05)

Two owner-requested features, shipped together since they touch the same Settings/rename-dialog
UI and the same "attach to a remembered speaker forever" mechanism.

**Live threshold, old-school knob UI.** The clustering-similarity threshold used to only take
effect at the *next* session start (`AppSettings.clusteringThreshold` read once by
`AudioCaptureService.onStartCommand`); the Settings menu item was disabled outright while a
session ran, specifically because a mid-session change wouldn't have done anything. Both are now
untrue: `OnlineClusterer.similarityThreshold` is `@Volatile var` instead of a constructor-only
`val` (a single primitive field, read once per `assign()` call, so `@Volatile` is enough --
no lock needed, exactly one writer (the UI thread) and one reader (the capture coroutine));
`AudioCaptureService` holds the running session's clusterer instance and exposes
`updateClusteringThreshold(Float)` through the existing `LocalBinder`; `MainActivity` calls it
immediately whenever the knob moves *while a session is running*, and still only persists via
`AppSettings` for next-session use when nothing is running (VAD sensitivity keeps the old
next-session-only behavior and its `RadioGroup` is disabled while running -- that part of Settings
genuinely can't take effect mid-session, since `VadSilero` is constructed once at capture start).

The flat Material `Slider` is gone, replaced by a new custom `RotaryKnobView`
(`app/src/main/java/com/example/laberampel/RotaryKnobView.kt`) -- the owner's explicit ask for
"a manual potentiometer knob dial" rather than a slider. It's the first hand-drawn (`onDraw`/
`onTouchEvent`) custom View in this codebase (everything else, including the per-speaker fairness
bars, is programmatic composition of stock Material components) -- a real gap, not a style
deviation, since nothing like a drag-to-rotate dial exists off the shelf in Material Components.
Sweeps 270 degrees (7-o'clock to 5-o'clock, like a physical potentiometer, not a full circle with
no visual zero/full anchor); touch mapping is absolute angle-from-center, not relative drag delta,
with a dead-zone snap so touching the uncovered bottom 90 degrees clamps to whichever end is
angularly closer rather than jumping unpredictably. Accessible via a custom
`AccessibilityDelegateCompat` exposing `RangeInfoCompat` and handling
`ACTION_SCROLL_FORWARD`/`BACKWARD`, plus a live `contentDescription` announcing the current
percentage -- the standard pattern for a custom range widget, verified by reasoning through the
API, not yet confirmed with a real screen reader on-device.

**Per-speaker color, persisted forever via the existing remember mechanism.** Mirrors how names
already work: `speakerColors: MutableMap<Int, Int>` in `MainActivity` alongside the existing
`speakerNames`, `speakerColor(slot)` checks it before falling back to the fixed `SPEAKER_COLORS`
palette cycle, and it round-trips through rotation via `onSaveInstanceState`/`restoreInstanceState`
the same way names do. "Attach forever" is `SpeakerProfile.preferredColor: Int?` (nullable, so
profiles saved before this field existed still load fine) plus a new
`SpeakerProfileStore.updateColor(id, color)` -- the color is genuinely permanent only once the
speaker is also remembered/fingerprinted (§11.2), exactly as asked; picking a color for a
not-yet-remembered speaker is session-only, same relationship the name already had, until they
tap "Remember this speaker" -- at which point `profileStore.save(...)` now also carries over
whatever color was already chosen, so it becomes permanent from that moment rather than requiring
a second pick.

The color picker itself is an **off-the-shelf** Material color-picker dialog
(`com.github.Dhaval2404:ColorPicker:2.3`, Apache-2.0, via JitPack -- already a repository in this
project for `android-vad`), per the owner's explicit preference over hand-rolling a swatch grid.
Worth flagging honestly: its last release is 2021-12-03, and it depends on the long-removed Kotlin
`kotlin-android-extensions` Gradle plugin -- for building the *library itself*, which JitPack still
does successfully on demand (verified: `./gradlew :app:dependencies` resolves it cleanly against
this project's AGP 9.3.0/Kotlin 2.4.10, and `assembleDebug`/`assembleRelease` both build with it).
Nothing about *consuming* a pre-built AAR requires that plugin at this project's end. If JitPack
ever stops being able to build this old a commit, the owner's own stated fallback (a plain curated
palette grid, no library) is the documented plan B, not a new decision to make from scratch.
`app/src/main/assets/open_source_notices.txt` and `gradle/libs.versions.toml` /
`app/build.gradle.kts` were updated for the new dependency, per this project's existing
per-dependency-license-check habit (§15).

**Fixed alongside, found while wiring color restoration**: a remembered speaker's *name* wasn't
actually being restored automatically when their voice was re-matched in a new session either --
a stale doc comment above `MainActivity.speakerNames` described this as still blocked on
cross-session re-identification, which had in fact already shipped (§11.2) by the time that
comment was written; the restoration code itself was simply never added. `AudioCaptureService` now
exposes the full seeded `SpeakerProfile` list (not just ids) via `seededProfiles`, and
`MainActivity.onServiceConnected` restores both name and color from it. The owner confirmed fixing
this alongside the color feature, since it's the identical seeding code path.

**Verified, on a real emulator (Pixel_9_Pro_XL, API 36, `google_apis_playstore/x86_64`) — not just
built**: `assembleDebug`/`assembleRelease` both succeed. New JVM tests: `RotaryKnobViewTest` (6 --
value clamping, change-notification firing/de-duplication, and the accessibility scroll actions
actually stepping the value by 0.05, exercised via `View.performAccessibilityAction` the same way
TalkBack would trigger it, not just checked for scanner violations). New instrumented test,
`MainActivitySessionTest.settingsIsReachableWhileRunningAndTheThresholdKnobAppliesImmediately`:
starts a real session, confirms the Settings menu item is actually enabled and openable while
running (the regression this whole feature depends on), confirms `rgVadMode` is disabled while
`knobThreshold` stays enabled, sets the knob's value via a custom Espresso `ViewAction`, cancels
the dialog, and asserts `AppSettings.clusteringThreshold` updated immediately anyway -- proving the
live-apply code path actually ran on a real device, not just reading correctly in review. All 18
instrumented tests pass (up from 14 at the start of this pass, 16 after §19's `SpeakerProfileStore`
color-persistence tests were added, 18 with this one and §20's `BatteryThermalProfilerTest`).

**Still not verified, and can't be from this environment**: the knob's actual drag *feel* (the
instrumented test sets its value directly rather than simulating a real finger drag, which Espresso
doesn't have a built-in gesture for against a custom View) and the third-party Material
color-picker dialog's own on-device rendering/interaction -- neither needs a microphone the way
§11.1/§11.2's still-open items do, but both genuinely need a person's finger on a screen, not
automatable here. Worth a real check next live session, alongside those.

## 20. Debug-only battery/thermal field-test logging (2026-09-05)

Owner wants battery/thermal data logged during real field-test sessions for later offline
analysis, but explicitly only in debug builds, with a structural (not just runtime) guarantee it
can't end up in the distributed app, and opt-in per session so it never logs more than a
deliberate choice to profile a specific test run.

**The off-switch is a source-set boundary, not a flag.** `app/build.gradle.kts` has
`isMinifyEnabled = false` for release and, until now, no `buildFeatures { buildConfig }` at all --
R8 never runs, so a bare `if (BuildConfig.DEBUG)` guard would **not** have been stripped from a
release APK's compiled classes, which would have failed the owner's actual requirement even though
it looks like it satisfies it. Real mechanism: `BatteryThermalProfiler` (same class name/package)
exists as a real, polling implementation only under `app/src/debug/java/...`, and as a no-op stub
only under `app/src/release/java/...` -- **not** `app/src/main`, since a build-type source set
(debug or release) is compiled *together with* main but the two build types are never compiled
together with each other; putting the class in `main` as well caused an immediate
"Redeclaration"/duplicate-class compile error, corrected during this pass. Verified concretely, not
just asserted: `assembleDebug`'s compiled classes include `BatteryThermalProfiler` plus its
`$Companion` and `$pollRunnable$1` inner classes; `assembleRelease`'s compiled classes contain only
the two-line stub, nothing else -- the polling/file-writing code is physically absent from a
release APK, not merely dead code a flag happens to skip.

Layered on top, purely for human-visible clarity (not the actual mechanism): `buildConfigField
("boolean", "ENABLE_PROFILING", ...)`, `"true"` in `debug`, `"false"` in `release`.
`AudioCaptureService.startCapture` only constructs/starts a profiler when both that field is true
*and* the new `AppSettings.profilingEnabled` (default `false`, a debug-build-only checkbox
appended programmatically to the Settings dialog, `if (BuildConfig.DEBUG)`) is on -- so even a
debug build never logs unless a person doing a field test deliberately opts in for that session.

**What it logs**: every 5 seconds while a session runs, one CSV row (`timestampMs,batteryPct,
tempC,thermalStatus`) to `File(context.noBackupFilesDir, "profiling/session-<startTimeMs>.csv")`
-- same `noBackupFilesDir` precedent as `SpeakerProfileStore`, so it doesn't ride along in a
backup/sync path either, though unencrypted (battery percentage and thermal status aren't a voice
biometric, so `SpeakerProfileStore`'s encryption-at-rest requirement doesn't apply here). Battery
from a one-shot `ACTION_BATTERY_CHANGED` sticky-broadcast read (`EXTRA_LEVEL`/`EXTRA_SCALE`/
`EXTRA_TEMPERATURE`); thermal from `PowerManager.currentThermalStatus` (API 29+, matches this
project's `minSdk` with no version gate needed).

**Extraction**: no `FileProvider` exists in the manifest, and none was added for this -- a debug
build is debuggable by definition, so `adb pull
/data/data/de.konradvoelkel.laberampel/no_backup/profiling/` on the device used for a field test is the
documented extraction path. Revisit only if a field tester without `adb` access ever actually needs
this, not preemptively.

**Verified on a real emulator** (Pixel_9_Pro_XL, API 36): new instrumented test
`BatteryThermalProfilerTest.startThenStopWritesACsvFileWithAHeaderUnderNoBackupFilesDir` starts and
immediately stops a profiler, confirms a new CSV file appears under `noBackupFilesDir/profiling/`,
and asserts its exact header row -- deliberately doesn't wait out a real 5-second poll interval to
keep the test fast, since `start()` writes the header synchronously and `stop()`'s
`handler.removeCallbacks` cancels the pending poll before it can run in that same tight
start/stop window; the poll loop itself is a plain `Handler.postDelayed` around ordinary
`BatteryManager`/`PowerManager` calls, not judged to need its own dedicated timing test on top of
that. Also re-confirmed `assembleDebug`'s compiled classes still contain the real implementation
(`BatteryThermalProfiler`, its `$Companion`, and its `$pollRunnable$1`) while `assembleRelease`'s
contain only the two-line stub, exactly as before.

**Not yet run**: this is the logging *mechanism* only, now verified to actually write a file with
the right shape -- the actual "run a full ~45 minute session and analyze the log" battery/thermal
profiling pass itself is still the separately-held-back item from §14.1, deliberately not done this
pass either. This section makes that eventual pass able to produce real data when it happens; it
doesn't do the pass itself.

## 21. Launcher icon speech-bubble seam, fixed (2026-09-05)

Owner reported the speech-bubble logo's tail looked "slightly wrong... not perfectly aligned, at
least in some versions." Confirmed and root-caused, not just patched on a hunch: rendered the
exact `pathData` from `ic_launcher_foreground.xml` as an equivalent standalone SVG (Android vector
`pathData` is SVG-path-syntax-compatible) and viewed it -- a real, visible white gap/notch where
the tail met the bubble's bottom-left corner. Cause: the tail was drawn as its own closed subpath
(`M34,70 L29,80 L44,70 Z`) whose top vertices sat *inside* the bubble's rounded bottom-left corner
(the actual corner boundary at x=34 is y ~71.5, not the tail's y=70) rather than flush against the
bubble's flat bottom edge (x in [38,70], y=72) -- an overlapping, not-quite-attached second shape,
not a single continuous outline.

**Fix**: redrew the outline as one continuous simple polygon -- the tail is now a V-notch cut
directly into the bottom edge (`...L70,72 L46,72 L32,84 L34,72 L38,72 A16,16...`) instead of a
separately-overlapping triangle, so there's no seam by construction, not by careful coordinate
tuning that could regress again later. Applied identically to `ic_launcher_foreground.xml` and
`ic_launcher_monochrome.xml` (which had the exact same bug, plus a real risk of an actual
punched-through hole given its `evenOdd` fill rule for the dot cutouts). Verified visually
before/after via the same SVG-render technique, at both full-canvas and cropped-tail-region zoom,
for both variants and the adaptive-icon circle-mask crop -- confirmed the seam is gone, not just
that the path compiles.

**Regenerated the dependent store-listing assets** that were composited from these same vector
layers (§14.2): `store_listing/assets/ic_launcher_hires_512.png` (fully regenerated from the
corrected background+foreground vectors via Inkscape, pixel-matched against the original's
scale/padding) and `feature_graphic_1024x500.png` (surgically patched: found the old icon's exact
pixel bounding box, rendered only the corrected foreground at the matching scale with a
transparent background, and alpha-composited it over the existing image at that position --
leaving the marketing text and background, which needed no change, byte-identical outside that
region).

**Closes STATUS.md's open item 7 partially**: the monochrome variant's *artwork* bug is fixed here
(same silhouette fix as the regular icon). What's still open, and can't be resolved remotely: a
live on-device check with the Android 13+ "themed icons" toggle actually enabled, on either the
emulator or the physical Pixel 10 Pro -- worth doing together with the other still-open on-device
checks (§19's knob/color picker, §11.2's remember/forget tap-through).

## 22. Testing-data calibration plan -- prepared, then run (2026-09-05)

Owner's observation: the project needs more/better test data to calibrate its "magic numbers"
(`similarity_threshold=0.4`, `MIN_SEGMENT_S=0.3`) with real evidence rather than a single small
pilot and one anecdote (§17's real conflation/phantom-speaker report). Asked for a plan plus
ready-to-run scaffolding for both the Python research harness and the Android side -- explicitly
**not** to actually run it yet.

**What's missing from current coverage**: the existing AMI pilot (3 meetings, `research/data/ami/
PROVENANCE.md`) is enough to catch a gross regression but too thin to confidently retune a default
that was itself set from that same pilot (§9 decision 1's own honest framing: "a wash, not a fix",
"small gains on some files, small regressions on others"). It also contains no similar-sounding-
voice conflation case matching what the owner actually hit with a real colleague, since that's a
property of *which* two people happen to speak, not something AMI's existing labels can select
for.

**Prepared, in order of what unblocks what**:
1. `research/scripts/fetch_ami_extended.sh` -- pulls 6 more AMI meetings (2 more per ES/IS/TS
   category, alongside the original pilot's one each), roughly tripling the file count for the
   same two streams already used. Not run: real network fetch (~800MB-1GB estimated), and its own
   comment says so plainly plus what to do about `SHA256SUMS.txt` after an actual run.
2. `research/scripts/sweep_clustering_threshold.py` -- the counterpart to §17's
   `sweep_min_segment_s.py`, but sweeping `similarity_threshold` (0.3 through 0.6) instead, at the
   already-established-safe `MIN_SEGMENT_S=0.3`. Written to run against the *current* small pilot
   today (so it's not blocked on step 1), with an explicit note that a sweep from only 3 meetings
   is a sanity check, not a confident retune -- swap in the larger `MEETINGS` list from step 1
   once that's actually been fetched before treating results as authoritative.
3. **Deliberately not attempted**: fixture recordings of genuinely similar-sounding voices, or of
   controlled noise/phantom-cluster scenarios -- AMI's real-meeting audio doesn't happen to
   contain a labeled version of the owner's specific colleague-conflation case, and recording new
   ones needs actual people's actual voices with actual consent, the same "everyone in the room
   should know" posture §7 already requires for the live app itself. This is squarely something
   the owner would need to do themselves (or explicitly direct), not something to record on
   anyone's behalf without asking first.
4. **Android side**: no new instrumented test fixtures were added, because there's nothing to add
   yet without step 3's real recordings -- once those exist, the plan is short labeled WAV clips
   (a few seconds each, two similar voices back-to-back) checked into `app/src/androidTest/assets`
   alongside whatever fixtures already exist there, run through the same VAD -> embedding ->
   clustering pipeline the existing instrumented tests already exercise, asserting the two voices
   land in *different* slots at whatever threshold the sweep above ends up recommending.

Nothing above was executed at prep time. Running step 1 (network + disk cost) and step 3 (needs
real people) both need the owner's own go-ahead; step 2 can be run any time against the current
pilot without that.

**Then actually run, same day, at the owner's explicit go-ahead**: step 1 pulled the 6 additional
meetings (9 total, 674MB), and step 2's sweep ran against all of them (`similarity_threshold` from
0.3 to 0.6, `MIN_SEGMENT_S` held at 0.3, `max_speakers=8` uncapped) -- 126 (threshold × meeting ×
stream) runs total. Along the way, the Python `onnxruntime` pin was bumped from a stale 1.16.3 to
the app's actual current 1.28.0 (owner's explicit preference: exact match with the app over an old
pin chosen for unrelated reasons), with VAD parity re-confirmed exact (625/625 frames, 0
mismatches) before trusting any result built on top of it.

**Result — a genuinely useful negative finding, not the calibration curve originally hoped for**:
every single one of the 126 runs found *exactly* 8 speakers (`avg found speakers` = 8.0 at every
threshold, no variance at all) and *exactly* 4 excess clusters, with aggregate DER essentially flat
across the whole 0.3–0.6 range (0.412–0.425, a spread of only 0.013 — noise, not a trend). See
`research/results/clustering_threshold_sweep.csv`/`_summary.md` for the full table.

**What this means**: on this dataset, the clustering threshold has essentially *no* measurable
effect on aggregate DER or fragmentation across this whole range -- the speaker cap (8) is hit
*every time*, at *every* threshold tested, confirming (now at 3x the meetings and across 7
threshold values, not just anecdotally) the exact "`Found == max_speakers`" pattern §17's
prior research and disproven MIN_SEGMENT_S hypothesis already pointed at. It also means this sweep
cannot recommend a "better" `similarity_threshold` than 0.4 from this data -- the aggregate number
is simply insensitive to it in this range, on this data. Two things follow: (1) this is independent
validation, from a completely different empirical angle, that §25's same-day slot-eviction fix
was the right lever -- a structural "the cap is always maxed out" problem that no threshold value
in this range fixes, matching exactly what eviction targets; (2) the owner's own specific
similar-voice conflation case still isn't something AMI's meetings are sensitive to in aggregate --
confirms step 3's original reasoning that diagnosing *that* specific problem needs new fixture
recordings of the actual kind of confusable voice pair involved, not more of this kind of data.

## 23. Open question, not a decision: a bespoke small speaker-embedding model (2026-09-05)

Recorded verbatim per the owner's own framing -- an open train of thought to discuss, explicitly
**not** researched, answered, or scheduled as work in this pass. Do not treat any of the following
as resolved just because it's written down; the point of writing it here is so it doesn't get lost
and doesn't get silently re-litigated from scratch either, next time it comes up.

The owner's questions, as asked:
- Could a much smaller model be **distilled** from the current TitaNet-small model's logits/
  embeddings, specifically for this app's narrower need (relative speaker-*similarity* within one
  session, not open-set speaker identification against a large enrolled population) -- rather than
  needing TitaNet's full generality?
- What was TitaNet-small actually **trained on**, and **how much compute** went into training it?
  Needed to judge whether a much smaller distilled (or from-scratch) model could plausibly
  approach its quality for this narrower task, versus needing comparably serious data/compute
  itself.
- If distillation alone doesn't get there, what would the **training economics** of a bespoke
  small model look like -- is this within reach for a hobby/side project, or does it require real
  budget?
- If it turns out non-trivial in cost, **monetization** needs to be discussed -- but the owner was
  explicit that this only makes sense at all if the resulting model is genuinely *better* at
  distinguishing speakers than what ships today; spending money to end up with a same-or-worse
  model isn't the goal.
- The owner's own instinct: the actual goal (better disambiguation for a live, casual, few-speaker
  conversation setting) is probably reachable with a much smaller model than TitaNet, but the
  training economics aren't known well enough yet to judge whether that's realistic for a free app.

No answers, estimates, or recommendations are given here on purpose -- this is the discussion
starting point, not a conclusion.

## 24. Test-coverage assessment for §19/§20 (2026-09-05)

After building §19/§20, an emulator was actually spun up in this environment (`Pixel_9_Pro_XL`,
API 36, `google_apis_playstore/x86_64` -- an AVD already created in an earlier session, per
`~/.android/avd`, not created fresh here; `/dev/kvm` access worked without further setup) to run
the real instrumented suite rather than leaving new code checked in against only a screenshot and
a read-through. One real gap surfaced immediately: `MainActivityUiTest.settingsDialogOpensAnd
CancelDismissesIt` still referenced `R.id.sliderThreshold`, the id the removed `Slider` used --
fixed to `R.id.knobThreshold`. Everything else compiled and passed on the first real run.

**Added this pass, once the emulator made it possible to check rather than just assert**:
- `RotaryKnobViewTest` (6 tests, JVM-only via Paparazzi's real `Context`, no device needed) --
  value clamping, change-notification firing exactly once per real change, and both accessibility
  scroll actions actually stepping and clamping the value, not just passing Espresso's scanner.
- `BatteryThermalProfilerTest` (1 instrumented test) -- the CSV file and its header actually get
  written under the right directory on a real device.
- `MainActivitySessionTest.settingsIsReachableWhileRunningAndTheThresholdKnobAppliesImmediately`
  (1 instrumented test) -- the single most load-bearing behavior from §19 (Settings openable while
  running, threshold change applied live rather than gated behind Save) confirmed against the real
  `MainActivity`/`AudioCaptureService` binding, not just read through in review.

Total: unit tests 25 -> 32, instrumented tests 14 -> 18, all passing.

**Judged sufficient, not pursued further, and why**:
- `BatteryThermalProfiler.poll()`'s actual `BatteryManager`/`PowerManager` reads aren't exercised
  by waiting out a real 5-second interval -- both are simple, well-documented platform calls with
  no branching logic worth a dedicated timing test, and since `poll()` runs on the main thread via
  `Handler`, any real bug in it would crash visibly on first real use rather than fail silently,
  unlike a bug that could hide behind a mock.
- `AudioCaptureService.updateClusteringThreshold` itself (`clusterer?.similarityThreshold =
  threshold.coerceIn(0f, 1f)`) has no dedicated test beyond what `OnlineClustererTest`'s mutable-
  threshold coverage and the `MainActivitySessionTest` addition above already establish -- it's a
  one-line delegation with nothing else to get wrong.
- Genuinely **not** testable in this environment, not just skipped: a full round-trip of a
  remembered speaker's name *and* color across two distinct real sessions with two actually
  different human voices (the emulator has no microphone, and even a physical device test would
  need a second real person). Same limitation this file has flagged for §11.1/§11.2 since before
  this pass -- recorded here again rather than quietly assumed fine because the unit-level pieces
  (`SpeakerProfileStore` persistence, `OnlineClusterer.seed`) are each tested in isolation.

Conclusion: coverage for what shipped in §19/§20 is now proportionate to what's actually
practical to automate in this environment -- the remaining gaps are real-device/real-voice
interaction checks already tracked in `STATUS.md`, not missing automated coverage that could
reasonably have been added here.

## 25. Noise no longer permanently occupies a speaker slot (2026-09-05)

Owner's own on-device use surfaced a real bug: when a noise/echo blip gets mistaken for a new
speaker, `OnlineClusterer` creates a new cluster for it -- and that cluster occupied its slot for
the rest of the session, permanently, even though §17's fix already hides it from the UI once it's
clear nothing real is happening there. In a session capped at 3 speakers, a noise blip claiming
slot 2 meant a real fourth person's voice got silently folded into someone else's slot forever,
because the noise got there first.

**Fix**: `OnlineClusterer.assign(embedding, evictableSlot: Int? = null)` -- when every slot is
full and nothing matches well enough (the exact overflow case that used to unconditionally fold
into the nearest existing slot), an `evictableSlot`, if given, is reclaimed for the new voice
instead: its centroid is replaced outright (not averaged in), same as if it were a fresh cluster.
`OnlineClusterer` itself stays agnostic about *why* a slot is evictable -- it only needs to know
*that* it may overwrite a given index. `AudioCaptureService.findEvictableSlot` (a pure function of
its inputs, deliberately extracted for unit testing without a running service) makes that call:
the slot with the least accumulated duration among `0 until maxSpeakers`, excluding any slot
seeded from a remembered profile (DEVELOPMENT_PLAN.md §11.2 -- that person just hasn't spoken yet
this session, not noise), and only if that duration is still below
`EVICTABLE_SLOT_DURATION_MS` (2000ms).

That threshold is deliberately the *same* value as `MainActivity.MIN_DISPLAYED_DURATION_MS` (which
now references this constant directly rather than a separate literal), not a coincidence: a slot
below this threshold was never shown as a row in the UI (§17), so it could never have been
tapped/renamed either -- reclaiming it can't silently overwrite a name or color someone actually
set. `SpeakerTimeAggregator.resetSlot` clears the evicted slot's tiny leftover duration so the new
speaker's total doesn't start inflated by whatever the noise had already accumulated.

**Verified**: `OnlineClustererTest` (2 new cases -- reclaiming actually replaces the centroid
rather than folding/averaging, and `evictableSlot` is correctly ignored whenever there's room or a
real match), `SpeakerTimeAggregatorTest` (2 new cases for `resetSlot`), and a new
`AudioCaptureServiceFindEvictableSlotTest` (5 cases covering the pure slot-selection logic in
isolation: picks the least-duration eligible slot, treats a never-touched slot as duration zero,
returns null when nothing's evictable, and never picks a seeded/remembered slot even if it has no
duration yet). 41/41 unit tests pass; `assembleDebug`/`assembleRelease` both succeed. **Not yet
verified**: the actual fix in a real multi-person session where a genuine noise-then-real-speaker
sequence occurs -- same "needs a real device and real distinct voices" limitation as §19's/§11's
still-open interaction checks, not newly introduced here. The underlying mechanism is unit-tested
thoroughly; the end-to-end "does this actually feel right in a real noisy room" question is still
open.

## 26. Reviewed two of the owner's own old student theses for relevant prior art (2026-09-05)

At the owner's request, reviewed two HHU bachelor theses (the owner was a reviewer on both, not an
author) for anything relevant to Laberampel. One had nothing worth recording (a 2023 offline
Python GMM+MFCC+hierarchical-clustering speaker-recognition thesis, evaluated only by eyeballing
plots against ground truth, no DER ever computed, no on-device angle -- essentially candidate B
from this project's own §3.2, already independently confirmed worse than embeddings). The other,
*"On-Device Speaker Diarization in Android"* (Khawam, 2025) -- a genuine sibling attempt at this
exact problem (Android + ONNX Runtime + pyannote) that ultimately couldn't get the full pipeline
running -- had three things worth keeping, per the owner's explicit picks:

**Pyannote's `speaker-diarization-3.1` pipeline's own published benchmark averages ~15.9% DER**
across AMI/DIHARD3/REPERE/VoxConverse/AISHELL-4 (Bredin, cited in that thesis; the thesis authors
never got the pipeline running on Android themselves, so this is Bredin's number, not theirs).
Meaningfully better than Laberampel's own measured best DER of 0.289 (28.9%, candidate C on the
original 3-meeting pilot, §3.2) -- real headroom exists in principle, relevant context for §23's
open discussion on whether a different/better model is worth pursuing. Not evidence that getting
*there* on-device is easy, though: see the next point.

**A concrete, documented dead end worth not re-discovering the hard way**: they tried exporting
pyannote's underlying model via `torch.jit.script()` to PyTorch Mobile and hit `RuntimeError:
PyanNet is not attached to a 'Trainer'` -- pyannote's model classes are tied to PyTorch Lightning's
Trainer lifecycle in a way TorchScript's tracing can't resolve. They also note PyTorch Mobile
itself is no longer actively maintained (ExecuTorch is the intended successor, still beta as of
their writing). Takeaway: a PyTorch-Lightning-based model needs either its own from-scratch
reimplementation of the inference path (which is what they did successfully for just the
segmentation sub-model, exporting *that* specific `nn.Module` to ONNX directly rather than
scripting the whole Lightning-wrapped pipeline) or a different export strategy entirely --
`torch.jit.script()` on a Lightning-attached model is a known non-starter, not something to
re-attempt naively if a future session considers pulling in a pyannote-family model.

**Confirmed Laberampel's own `sherpa-onnx`-based model loading already sidesteps a real pain point
this thesis hit.** They used the raw `ai.onnxruntime` Java API directly, which only accepts a file
path (not an `InputStream`), forcing them to manually copy their ONNX model out of `assets/` into
internal storage before loading it (`copyFile()`, their appendix .2) -- extra boilerplate and one
more thing that can go wrong. `TitaNetEmbedder.kt` passes `context.assets` (the `AssetManager`
itself) straight into sherpa-onnx's `SpeakerEmbeddingExtractor` constructor, which handles asset
loading natively on sherpa-onnx's own side -- no copy-to-storage step needed here. Not new work,
just confirms the choice of sherpa-onnx's higher-level Kotlin bindings over the raw ONNX Runtime
Java API was already the right call for this specific pain point.

A fourth item (their app persists recorded audio to a WAV file on disk before processing, the
opposite of Laberampel's core privacy guarantee) was surfaced but the owner chose not to record it
-- noted here only so a future session doesn't wonder why it's absent despite being mentioned in
this session's own summary to the owner.

## 27. Implementation plan: pyannote-informed diarization improvements (2026-09-05) -- PLANNING ONLY, no code written yet

**Status update 2026-09-07 (in place, per this section's own convention):** §29 now supersedes
this section's *ordering* -- its threads survive inside §29.4 W1 (segmentation, Phase 0/1/3) and
W2 (embedding swap, Phase 2), with their gates. Two things below are no longer open: **Phase 1 is
answered** (the vendored `libsherpa-onnx-jni.so` v1.13.7 and the Python `sherpa_onnx` 1.13.7 both
already contain `OfflineSpeakerDiarization` with pyannote segmentation-3.0 support -- offline,
whole-buffer, Kotlin JNI entry points `newFromAsset`/`process`/`processWithCallback`; see §29.4 W1
for how it's used as a ceiling measurement first), and the analysis's guess that offline clustering
is "very likely the single biggest driver" of the gap was **measured** (§29.2): global
re-clustering of the same embeddings helps the product metric only modestly, so segmentation and
input quality move ahead of the embedding swap. Start from §29, not from Phase 0 here.

Follow-up to §26: a chat discussion (not yet written up anywhere else) dug into *why* pyannote's
`speaker-diarization-3.1` pipeline scores ~15.9% DER against Laberampel's own measured 28.9%, and
what's actually learnable from that gap. This section is the resulting **thorough, ordered
implementation plan** the owner asked for -- written so a fresh session tomorrow can start
executing it without needing this conversation's context. **Nothing below has been implemented.**
Each phase has an explicit stop/go gate; do not skip ahead of a gate that hasn't been passed.

### Why the gap exists (the analysis this plan is built on)

Pyannote's pipeline is three stages, like Laberampel's, but qualitatively different in two of them:

- **Segmentation**: not just VAD. `pyannote/segmentation-3.0` is a small (~1.5M param) joint model
  (SincNet frontend -> 4-layer BiLSTM -> a 7-class "powerset" head) that does speech/silence,
  speaker-change detection, *and* overlap detection (up to 3 concurrent speakers) in one pass over
  a 10-second window. Laberampel currently does this as two cruder, separate steps: Silero VAD
  (speech/silence only, via `VadSilero`) -> fixed-length/silence-gap chunking
  (`SegmentAccumulator`, no speaker-change or overlap awareness at all).
- **Embedding**: ECAPA-TDNN, not TitaNet -- but published EER numbers put these in the same tier
  (roughly 0.7-2% EER on VoxCeleb each; one comparison found TitaNet's own EER slightly *lower*).
  **Almost certainly not the main source of the gap.**
- **Clustering**: offline agglomerative hierarchical clustering over the *entire* recording, able
  to revisit every assignment using the whole file's pairwise similarities. Laberampel's online
  leader-follower `OnlineClusterer` commits to a slot the instant a segment arrives, with zero
  lookahead, because the product shows live updates while people are still talking (§9, a
  deliberate choice). **This is very likely the single biggest driver of the gap, and it is not
  adoptable without giving up the live/streaming product itself** -- don't expect any of the work
  below to close the full 28.9% -> 15.9% gap; a real chunk of it is a trade-off already knowingly
  accepted, not a bug.

Three threads follow from this, ordered below by cost/certainty (cheapest and most certain first):
**Thread A** (embedding model swap), **Thread B** (joint local segmentation model, the biggest
architectural change but the most likely to actually move the needle within the streaming
constraint), **Thread C** (logit-based distillation, the most speculative, explicitly gated behind
A and B). A **Phase 0** (licensing) and a **Phase 1** (check whether `sherpa-onnx` -- already a
dependency -- has already solved part of this) come first and block nothing but must happen before
any model is actually downloaded/integrated.

### Phase 0 -- Licensing/provenance gate (do this first; ~30-60 min; no code)

Same bar §15's pre-publication audit already applied to every other vendored model: compatible
with public/commercial redistribution, proper attribution documented in a new `PROVENANCE_*.md`
following `research/models/PROVENANCE_titanet.md`'s exact format (source URL, checksum, license,
I/O contract read directly from the ONNX graph, not assumed).

- **`pyannote/segmentation-3.0`**: confirmed **MIT-licensed**; the official HuggingFace page is
  gated behind a click-through/token (same pattern TitaNet's own HF page already had, per the
  existing TitaNet provenance doc) but an **un-gated ONNX mirror exists**:
  `onnx-community/pyannote-segmentation-3.0`. Before using that mirror: independently verify it's
  a faithful conversion of the official weights (compare output on a known test input against the
  official model if feasible, or at minimum check the mirror repo's own stated provenance) --
  mirrors aren't automatically trustworthy just because they're convenient, same skepticism this
  project already applies elsewhere (§13's "don't trust a version number, verify empirically").
- **ECAPA-TDNN**: a pre-converted ONNX candidate exists at
  `Wespeaker/wespeaker-ecapa-tdnn512-LM` on HuggingFace (~24.9MB, trained on VoxCeleb2, 5994
  speakers) via the WeSpeaker project. Confirm WeSpeaker's actual license directly from its own
  repository/model card (expected Apache-2.0 given the broader ecosystem, but verify, don't
  assume) before use. Prefer a model already known to work with `sherpa-onnx`'s Kotlin/Python
  bindings (see Phase 1/2) over this HF mirror if one turns up, for the same "avoid hand-rolling
  feature extraction" reason `PROVENANCE_titanet.md` gives for using sherpa-onnx's own conversion
  of TitaNet.
- Output of this phase: two short provenance write-ups (or a documented reason not to proceed with
  a given model, e.g. an incompatible license) -- no model file needs to be integrated into the
  app yet, just confirmed usable.

### Phase 1 -- Check whether `sherpa-onnx` already solves part of this (do this before any custom integration)

**Answered 2026-09-07 -- see the status note at the top of §27 and §29.4 W1.** Original text kept:

`sherpa-onnx` (already a Laberampel dependency, via `TitaNetEmbedder`) advertises **"speaker
diarization"** as a first-class feature in its own project description, separate from plain
VAD/embedding extraction -- this was noticed during this session's research but not yet
investigated. Before building any custom segmentation-model integration (Phase 3 below), spend an
hour or two reading `sherpa-onnx`'s own documentation/examples for an `OfflineSpeakerDiarization`-
style API (exact class/API name to be confirmed by reading their docs/GitHub, not assumed here):
what segmentation and embedding models does it expect, is its clustering online-capable or
offline-only (matching or conflicting with Laberampel's core streaming requirement), and does it
already expose Kotlin bindings the way `SpeakerEmbeddingExtractor` does today.

**This is pure reading, no code.** If `sherpa-onnx` already provides a Kotlin-accessible,
segmentation-aware diarization primitive that's a genuine architectural fit (even if it turns out
to be offline-only, which would still usefully inform Phase 3's design), **stop and re-plan Phase
3 around it** before writing any custom ONNX-loading code -- it would very likely be lower-risk
than a from-scratch integration, for exactly the reason `sherpa-onnx` was chosen for TitaNet in the
first place (avoids hand-rolling model-specific preprocessing).

### Phase 2 -- Thread A: embedding model swap (Python-only; cheapest and most certain)

1. Confirm whether `sherpa-onnx`'s `SpeakerEmbeddingExtractorConfig` (Python or Kotlin bindings)
   directly supports loading a WeSpeaker/ECAPA-TDNN ONNX file the same way it already loads
   TitaNet (check for a `model_type` parameter or auto-detection; sherpa-onnx is known to support
   multiple embedding-model families, but the exact WeSpeaker/ECAPA support needs confirming by
   reading its own docs, not assumed from this write-up). If `sherpa-onnx`'s own model zoo has an
   already-hosted, guaranteed-compatible ECAPA-TDNN conversion, prefer that over the HF mirror from
   Phase 0.
2. Write `research/models/PROVENANCE_ecapa.md` (same rigor as `PROVENANCE_titanet.md`).
3. Add `research/src/laberampel_research/ecapa_embedding.py` mirroring `titanet_embedding.py`'s
   existing shape -- consider extracting a small shared interface both embedders implement, so the
   sweep-script glue code (below) doesn't need to duplicate itself per embedding model.
4. Add `research/scripts/sweep_embedding_model.py` (new, follows `sweep_clustering_threshold.py`'s
   exact pattern): re-run the diarization pipeline across all 9 AMI meetings for TitaNet-small
   (existing baseline) vs. ECAPA-TDNN (new), at the *current* default `similarity_threshold=0.4`
   first -- an apples-to-apples baseline comparison. Don't do a full threshold-sweep-per-embedding-
   model cross product up front (that's ~2x today's ~15-20-minute sweep cost per model); only add
   that if the first cheap comparison looks promising enough to justify it.
5. Compare: DER (both collars, same metric §22 already tracks), avg found speakers/excess
   clusters, embedding file size, and rough per-segment Python-side wall-clock inference time (a
   coarse proxy for on-device cost, not a real benchmark -- real on-device timing is step 8).
6. **Stop/go gate**: given §22 just demonstrated how flat/noisy this metric can be across a
   parameter sweep, require a *clear*, non-noise DER improvement (and a size/latency profile that
   isn't worse) before proceeding. If it doesn't clear that bar, **stop here and record the
   negative result** (matching this project's own habit of recording disproven hypotheses, §17) --
   do not port to Android on a marginal or ambiguous result.
7. **If it wins**: port to Android. New `EcapaTdnnEmbedder.kt` (or generalize `TitaNetEmbedder.kt`
   to take a model asset name + embedding dimension as parameters, reusing the exact same
   `context.assets`-based sherpa-onnx loading pattern already confirmed to avoid the
   copy-to-internal-storage workaround, §26). Swap `AudioCaptureService`'s embedder instantiation
   (owner's call on whether this replaces TitaNet outright or is a Settings-level choice). Re-run
   the full Kotlin unit + instrumented suite. Add the new model's provenance/license to
   `app/THIRD_PARTY_PROVENANCE.md` and `app/src/main/assets/open_source_notices.txt` (Settings ->
   "Open source licenses"), matching exactly how every other vendored model was integrated (§15).
8. **On-device validation**: use the already-built debug battery/thermal logger (§20) during a
   real test session to sanity-check the new model doesn't regress battery/CPU -- natural synergy
   with the still-held-back §14.1 profiling pass; consider doing both together.

### Phase 3 -- Thread B: joint local segmentation model (Python-only investigation first; Android only after major validation)

A genuinely bigger architectural change than Phase 2 -- broken into sub-phases deliberately, each
with its own checkpoint, because this is the thread most likely to actually move the needle but
also the one most likely to run into a real streaming-vs-offline wall (see the analysis above).

**3a. Model acquisition & I/O understanding** (Python-only, no training): load the Phase-0-cleared
ONNX segmentation model in the Python harness and read its exact input/output contract directly
from the ONNX graph -- same "don't assume, read the graph" discipline `PROVENANCE_titanet.md`
already models. Confirm the 10-second-window / 7-class-powerset output shape in practice, not just
from documentation.

**3b. The real open design question -- window stitching.** Pyannote's own pipeline has real
machinery for aligning locally-consistent speaker labels *across* successive overlapping 10s
windows into one consistent local segmentation, before handing off to embedding + clustering --
this is not just "run the model once." Research exactly how that stitching works (pyannote's own
pipeline source/paper; the appendix of the thesis reviewed in §26 already partially describes the
`SlidingWindowFeature` machinery involved) and design a **streaming-compatible equivalent** --
Laberampel cannot do pyannote's own whole-file, potentially-two-pass approach; it needs a genuinely
online/causal stitching strategy (e.g. only reconciling with the immediately-preceding window, no
global refinement). **Write this design down and get the owner's explicit sign-off before writing
any code**, given its architectural weight -- matching how §11.2's design was worked out with the
owner before any code existed, not assumed unilaterally.

**3c. Window-size feasibility check** (Python-only, cheap): the model is trained/calibrated for
10-second windows; Laberampel's live-update responsiveness needs much shorter effective latency.
Empirically test how much quality degrades feeding the *same* model shorter windows than it was
trained on (e.g. 3s, 5s) -- a real, testable question, not an assumption in either direction.

**3d. Python-side accuracy validation**: once 3b/3c are resolved on paper, prototype the new
segmentation -> embedding -> (existing) `OnlineClusterer` pipeline in the Python harness (new
`research/scripts/evaluate_joint_segmentation.py`, following the existing evaluation-script
pattern) and measure DER across the same 9-meeting set -- against both the current Silero-VAD
baseline and whichever embedding model Phase 2 concluded was best.

**3e. Stop/go gate**: proceed to Android only if this shows a *clear*, real DER improvement over
the current baseline **and** 3b's design genuinely works causally/online (not an offline Python
prototype that secretly used future context it won't have on-device). If the streaming constraint
can't be satisfied without a lookahead the live product doesn't want, **stop here and record it as
researched-and-rejected** (matching §18's pattern for the stereo-mic idea) -- not silently dropped
without a record.

**3f. If it survives**: Android integration is a bigger lift than Phase 2 -- partially or fully
replaces `VadSilero` + `SegmentAccumulator`'s role, needs a careful redesign of
`AudioCaptureService`'s capture loop, its own new test coverage at the same rigor as
`OnlineClustererTest`/`SegmentAccumulatorTest`, on-device latency/battery validation (again tying
into §14.1/§20), and re-confirmation that `PrivacyStorageAuditTest` still passes (confirm the new
model introduces no persistent state of its own).

### Phase 4 -- Thread C: logit-based distillation feasibility (research/literature only; no training without a further explicit go-ahead)

Explicitly the lowest priority of the three threads -- gated behind Phases 2/3's results, since if
either already closes a meaningful chunk of the DER gap, the motivation for a bespoke distilled
model may simply evaporate. **This phase produces a cost estimate and a recommendation, not a
trained model.**

1. **Literature research** (no compute cost): does response-based knowledge distillation for
   speaker-embedding models require the original training data distribution (VoxCeleb + Fisher +
   Switchboard, per `PROVENANCE_titanet.md`) or can it work against any representative unlabeled
   speech (much cheaper/more available)? This directly drives the cost estimate below.
2. **Already confirmed, no further work needed**: `research/models/PROVENANCE_titanet.md` already
   shows the ONNX graph contains TitaNet-small's full 16,681-class logits head (`logits:
   (batch, 16681)`) -- the "teacher" signal needed for logit-based distillation is already present
   in a file already vendored, nothing further to acquire for this specific piece.
3. **Rough compute/cost estimate**: given whatever distillation approach step 1 suggests is
   viable, and a genuinely smaller target size/architecture, estimate real-world cost (order-of-
   magnitude cloud GPU-hours, not a precise quote) for training a student model via distillation.
4. **Do not start any actual training run without a separate, explicit go-ahead from the owner**
   given the cost/complexity involved -- if the owner decides to proceed after seeing the cost
   estimate, that needs its *own* new plan (training infrastructure choice, dataset acquisition,
   an evaluation harness for the resulting student model), deliberately out of scope here.

### Concrete starting checklist for whoever picks this up next

1. Read §23, §26, and this section (§27) in full before doing anything.
2. Do Phase 0 (licensing) -- under an hour, produces two provenance write-ups or a documented
   reason not to proceed with a given model.
3. Do Phase 1 (check `sherpa-onnx`'s own diarization offering) -- pure reading; could redirect
   this whole plan, so do it before any custom integration work.
4. If Phases 0-1 don't redirect things, start Phase 2 (Thread A, embedding swap) -- cheapest and
   most certain, likely a session or two on its own.
5. Move to Phase 3 (Thread B) only after Phase 2 concludes, win or lose.
6. Phase 4 (Thread C) stays a literature/cost-estimate exercise until the owner explicitly decides
   otherwise, informed by what Phases 2-3 actually found.
7. Update this section's own status in place as work progresses (mark phases done/in-progress/
   blocked, record actual results under the relevant sub-heading) rather than always appending a
   new dated section for incremental progress on this same effort -- append a new section only once
   this effort as a whole concludes (either shipping something, or being fully researched-and-
   rejected like §18).

## 28. Diarization tunable-constants reference (consolidated, 2026-09-07)

Written following an `/architecture` review of the whole project (2026-09-06) that flagged two
things: a live drift risk between `SpeakerProfileStore`'s retention constant and the consent-dialog
copy (fixed the same day this section was written -- see below), and the fact that the constants
governing diarization/slot behavior are scattered across four files, each independently documented,
with the *interactions between them* only discoverable by reading §3.2/§17/§22/§25 in full and
cross-referencing by hand. This section is that cross-reference, written once so a future session
(starting with §27 Thread B, which is about to add at least two more such knobs -- window size and
a stitching strategy) can read one place instead of re-deriving the picture. **This section
documents existing, already-shipped behavior; it changes no defaults and adds no new tuning.**

**Consent-copy drift, fixed**: `SpeakerProfileStore.RETENTION_DAYS` (new, `= 5`) is now the single
source for the retention window; `RETENTION_MS` derives from it, and
`remember_speaker_consent_body` in `strings.xml` is now a format string
(`MainActivity.showRememberSpeakerConsentDialog` fills in `SpeakerProfileStore.RETENTION_DAYS`)
instead of hardcoding "5 days" as separate prose. Same pattern the codebase already used correctly
elsewhere (`AppSettings.DEFAULT_CLUSTERING_THRESHOLD = OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD`,
`MainActivity.MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS`) --
extended to the one place it was still missing. Structural fix, not a test: the string can no
longer say something false about the retention policy, because it no longer contains an independent
literal to drift.

**The diarization/slot-behavior tunables, one table.** "Owner" is the class whose concept the
constant belongs to (kept there deliberately -- see the closing note below on why this section
doesn't relocate them into one object):

| Constant | Owner | Current value | User-adjustable? | What's empirically known about it |
|---|---|---|---|---|
| `similarityThreshold` (`DEFAULT_SIMILARITY_THRESHOLD`) | `OnlineClusterer` | 0.4 | Yes -- live, via the Settings rotary knob (§19), range 0.0-1.0 | §3.2 picked 0.4 as candidate C's representative value. §22's 9-meeting, 7-threshold sweep (0.3-0.6) found aggregate DER *flat* and every single run hit the speaker cap regardless of threshold -- in the regime this app actually operates in (max_speakers set close to or below the true count), this knob is not the lever that controls fragmentation. It still matters for the *other* failure mode (§17 finding 1: two real people merging into one slot) -- raising it trades fewer false-merges for more fragmentation, a real trade-off, not a free parameter. |
| `DEFAULT_EXPECTED_SPEAKERS` / the speaker-count stepper (`MIN_SPEAKER_COUNT`=1, `MAX_SPEAKER_COUNT`= `OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS`) | `AudioCaptureService` / `MainActivity` | default 3, user range 1-8 | Yes -- at session start only, not live | §9 decision 1: revised to user-provided specifically because auto-discovery didn't help DER either. **Was the dominant variable in the "Found == max_speakers" pattern** (§3.2, §17, §22) for as long as it was a hard ceiling. **Changed 2026-09-07 (§29.4 W2): it is now a prior, not a cap** -- see the next row -- which is what actually breaks that pattern rather than working around it. |
| `DEFAULT_OVERFLOW_MARGIN` (0.15) and `DEFAULT_HARD_MAX_SPEAKERS` (8) | `OnlineClusterer` | as listed | No | New 2026-09-07 (§29.4 W2). Past the user's estimate, the similarity a segment must fail before starting its own cluster drops by the margin per extra speaker, so a clearly distinct voice can still become speaker 4 in a "3 people" session while a noise blip cannot; the hard max is the only remaining absolute ceiling (and the only place the old fold-into-nearest/evict path still runs). 0.15 was **measured, not chosen** -- `research/results/speaker_count_prior.md` swept 0.10-0.30 over 9 meetings x 2 streams x 3 possible user guesses, scored after the app's own 2 s display filter: 0.10 scored marginally better on share error but visibly over-split, 0.30 collapsed back toward hard-cap behaviour. |
| `MIN_SEGMENT_S` (0.3s) / `MAX_SEGMENT_S` (2.0s) / `SEGMENT_TARGET_S` (1.5s) | `SegmentAccumulator` | as listed | No | Inherited unchanged from candidate B's MFCC-tuned chunking, never independently re-validated for TitaNet until §17 checked `MIN_SEGMENT_S` specifically: `research/scripts/sweep_min_segment_s.py` swept 0.3s-1.3s and found the *same* every-run-hits-the-cap pattern, independent of segment length, with DER slightly worse (not better) at longer minimums. **Confirms segment length is not an independent lever either** -- it's downstream of the same `max_speakers`-vs-true-count dynamic as the row above, not a separate cause. |
| `EVICTABLE_SLOT_DURATION_MS` (2000ms, == `MainActivity.MIN_DISPLAYED_DURATION_MS`) | `AudioCaptureService` | 2000ms | No | The one mechanism so far that *did* measurably help (§25): once every slot is full, a slot below this duration can be reclaimed by a new voice instead of the new voice folding into an unrelated existing slot forever. Not swept/measured the way the threshold and segment-length constants were -- chosen to match the UI's own "don't show this row yet" cutoff (a display-consistency argument, not an accuracy sweep) -- so its own value is itself an open, not-yet-independently-tuned parameter, just a load-bearing one. |
| `SPEECH_DURATION_MS` (50) / `SILENCE_DURATION_MS` (300) | `AudioCaptureService` (Silero VAD hangover/trigger timing) | as listed | Indirectly, via the VAD-sensitivity Settings radio group (`AppSettings.Mode`), which changes Silero's internal aggressiveness, not these two constants directly | README-recommended Silero defaults, never independently swept against this app's own AMI pilot data the way the clustering-side constants have been. Unlike the rows above, no finding yet ties this to the `Found == max_speakers` pattern -- an open gap in the "what's actually been measured" picture, not a finding that it's fine. |
| `MAX_CONSECUTIVE_READ_ERRORS` (25) | `AudioCaptureService` | 25 | No | New 2026-09-07 (§29.4 W4.2). How many consecutive negative `AudioRecord.read` returns to tolerate before ending the session. Not swept -- a judgement call: transient errors happen on route changes and shouldn't kill an hour-long session, while `ERROR_DEAD_OBJECT` never recovers and aborts immediately regardless of this count. Unit-tested via the extracted `shouldAbortCapture`. |
| No slot-merge mechanism | `OnlineClusterer` (absence, not a constant) | n/a | n/a | Deliberately not ported from the research harness's `merge_similar_clusters` (see the class's own doc comment) -- results were mixed and the owner's direction was to stop tuning. Worth naming explicitly here because §25's eviction fix is a *partial* answer to the same symptom (over-fragmentation) via a different mechanism (reclaim-the-emptiest-slot, not merge-two-similar-slots) -- the two aren't redundant, and a future session shouldn't assume merge was silently subsumed by eviction. |

**Why this section doesn't move the constants into one shared object**: they're already, correctly,
defined next to the class most responsible for the concept, and cross-references between them
already use the right pattern (a constant that must equal another one *references* it, e.g.
`MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS`, rather than
duplicating the literal) everywhere that coupling actually exists today. Physically relocating them
would reduce cohesion for no accuracy benefit. What was actually missing was a single place
documenting the *cross-cutting empirical finding* that ties several of these rows together (the
clusterer fills whatever capacity `max_speakers` gives it, largely independent of threshold or
segment length, until something explicitly lets it walk an assignment back) -- that's this table,
not a code reorganization.

**For whoever picks up §27 Thread B next**: before adding window-size and stitching-strategy as
two more independent knobs, add rows to this table (or a follow-up dated section, per §27's own
"update in place, don't fragment across new sections" convention) with what's found -- specifically
whether either of those new parameters also turns out to be dominated by `max_speakers`/the
missing-merge-mechanism dynamic above, the way segment length turned out to be. If a fourth sweep
independently rediscovers the same "Found == max_speakers, parameter doesn't matter" result, that's
worth recognizing as the same finding restated, not a new one.

## 29. Product plan: from verified prototype to a clear, near-accurate product for ~5 people (2026-09-07)

Written in answer to the owner's question "what needs to be done to take this to an actually
working product, with near-accurate speaker-time estimates for a group of ~5, in an Apple-style
clear fashion?" -- a full read of `STATUS.md`, this file, the pipeline code, the research results,
the store screenshots, plus one new measurement (§29.2) that changed the ordering §27 proposed.
**This supersedes §27's ordering** (§27's threads survive inside §29.4 W1/W2, with their gates);
§28's constants table still applies. Nothing in this section is implemented yet except §29.2.

### 29.1 Honest gap statement

What exists is a verified, privacy-sound *prototype*: real-time pipeline, alpha release, tests,
CI, a Material 3 screen. It is not yet the product in the question, for three separable reasons:

1. **Accuracy is unproven for the target and mediocre where it's measured.** Every number this
   project has is on 4-speaker AMI meetings; there is no 5-speaker data, no phone-on-a-table
   recording, and -- until today -- no measurement of the product's own metric (per-speaker
   *share* error, §1) at all, only DER. On the closest condition to the real use case (AMI's table
   mic), the shipped pipeline is at DER ~0.50 and a mean share error of ~10 pp per speaker
   (§29.2). Real usage: fine with 2 people, conflated a colleague at 3. Silero VAD misses 17-54%
   of speech on the table mic (`vad_pilot_results.md`), which under-counts quiet/far speakers
   specifically -- a share bias, not just noise.
2. **The screen is a tool, not a product.** It exposes a cosine threshold and VAD aggressiveness
   to end users, re-sorts and rebuilds every speaker card on every 2 s segment (bars jump), has no
   "who is speaking now", no honest warm-up state, no keep-screen-on for a phone lying on a table,
   and its copy leaks internals ("Speaker cap reached -- new voices are grouped with the closest
   existing speaker").
3. **A 45-minute real session has never been run to completion with instrumentation.** No
   audio-focus/phone-call handling, no handling of a failed `AudioRecord.read`, no battery/thermal
   log from the field (the logger exists, §20), no second device.

### 29.2 Measured today: the clustering policy is *not* the bottleneck

§27 assumed pyannote's whole-recording clustering was both the biggest driver of the DER gap and
un-adoptable in a live product. The second half is wrong: the UI shows only cumulative totals, so
the app could keep the session's embeddings in RAM (192 floats per ~1-2 s segment, roughly 3 MB
per hour, gone with the session -- inside the privacy guarantee, which is about disk and network)
and re-cluster everything so far every few seconds, re-deriving the totals. So the first half was
tested before designing anything: `research/scripts/compare_clustering_policies.py` re-assigns the
*same* TitaNet embeddings (same VAD, same 0.3-2 s chunking, K = true count) with five policies,
scored by DER and by the new identity-matched share error (`share_error.py`, Hungarian-matched
per-speaker share, the metric §1 asked for). Full table:
`research/results/clustering_policy_global_vs_online.md`.

| policy | DER all | share mean pp | share worst pp | DER table mic | share mean table mic |
|---|---|---|---|---|---|
| online (shipped) | 0.437 | 8.6 | 15.2 | 0.503 | 9.8 |
| ahc average (naive "pyannote-style") | 0.532 | 21.1 | 41.9 | 0.590 | 21.5 |
| ahc complete | 0.432 | 6.0 | 10.4 | 0.506 | 6.4 |
| spherical k-means | 0.419 | 6.6 | 11.1 | 0.499 | 7.4 |

Findings, in order of importance:
- **Global re-clustering helps the share metric modestly (8.6 -> 6.0-6.6 pp mean, worst speaker
  15 -> 10-11 pp) and DER barely (0.437 -> 0.42-0.43).** Worth having -- it is cheap, it removes
  the "commit forever" failure mode behind §17/§25, and it makes the speaker count a *prior* the
  algorithm can actually use instead of a cap that gets filled -- but it is not the 28.9%->15.9%
  lever §27 guessed. Per-file results are noisy (some files get worse), so this must ship with the
  identity-stable relabelling described in W2 and be re-measured, not assumed.
- **Average-linkage AHC on raw embeddings is a trap** (degenerate one-big-cluster partitions,
  share error 21 pp). Any future "just use hierarchical clustering like pyannote" attempt must use
  a balanced criterion (complete linkage / spherical k-means) or pyannote's own normalisation.
- **The table-mic gap dominates everything**: ~0.50 DER on Array1-01 regardless of clusterer vs.
  0.34-0.37 on close-talk. Whatever assigns the segments, the *segments and embeddings themselves*
  are the problem on far-field audio: 2 s chunks that straddle turns, embeddings from 0.3-2 s of
  reverberant speech, and a VAD that drops half the quiet speech. This is why §29.4 puts
  segmentation and input quality (W1) ahead of clustering (W2), reversing §27's A-before-B order.
- Live share error of the shipped policy (sorted-share proxy, `recluster_experiment` scratch run,
  not checked in): ~12 pp per speaker after 60 s, ~6 pp after 300 s. The first minute of any
  session is unreliable by construction -- the UI should say so (W3's warm-up state) rather than
  show confident percentages.

### 29.3 Definition of done (so "working product" is a measurement, not a feeling)

- **Accuracy**, on a phone-on-table test set with 4-6 speakers (W0), scored with
  `share_error.py`: after 10 minutes, mean per-speaker share error <= 4 pp and worst speaker
  <= 8 pp in at least 8 of 10 sessions, with the number of shown speakers equal to the number of
  people who actually spoke. DER <= 0.30 on that set. (Today on AMI's table mic: ~10 pp mean,
  ~17 pp worst, DER ~0.50 -- so this is a real distance, not a polish item.)
- **Clarity**: one screen readable from 1 m, no numeric tuning parameter visible without opening
  "Advanced", stable row order, the current speaker visibly indicated, an explicit warm-up state,
  no internal vocabulary in any user-visible string. Verified by a 5-person session where nobody
  needs the owner to explain the screen.
- **Reliability**: one instrumented 45-minute session (§14.1 procedure, §20 logger) on the Pixel
  and one on a 2023-class mid-range device: no crash, no thermal throttling, battery drain
  documented, survives a phone call and screen-off, mic loss surfaces as a visible state.
- **Release**: signed AAB in Play closed testing with at least 5 non-owner testers who ran a real
  group session and reported back.

### 29.4 Workstreams

**W0 -- Evaluation you can trust** (2-3 sessions; blocks every accuracy claim below).
1. Metric: done today (`share_error.py`, unit-tested). Add it to every existing evaluation
   script's output so DER stops being the only number reported.
2. 5-6 speaker data. AMI is 4 speakers everywhere. Three sources, cheapest first: (a) *composed
   sessions* from AMI's individual close-talk headset channels (`Headset-0..3`, not yet fetched;
   `fetch_ami_extended.sh` pattern): interleave turns from 5-6 speakers drawn from different
   meetings with natural pauses and some deliberate overlap -- labels are free and exact;
   (b) VoxConverse dev set (CC BY 4.0, licence already checked in `research/README.md`, many
   5+ speaker files, though broadcast-style); (c) real consented sessions, see 4.
3. **Phone-mic condition, cheaply**: replay (a)/(b) through a loudspeaker in a normal room and
   re-record with the phone lying on the table, aligned by a start click. Labels stay exact, the
   acoustics become the product's. Nothing about consent changes (public corpora). Record with the
   stock recorder app, not a debug path in Laberampel -- keep the app free of any audio-to-disk
   code even in debug (§5).
4. Real 5-person ground truth without hand-labelling: every participant runs a plain recorder app
   on their own phone as a close-talk channel while the tabletop phone runs Laberampel; per-channel
   energy VAD on those close-talk recordings gives who-spoke-when automatically (same trick AMI's
   headset channels rely on). Needs the owner's own group and their consent (§7); recordings
   deleted once labels are extracted, per §3.2's original stance.
5. Add the composed 5-speaker fixture (from 2a) to `DiarizationAccuracyTest` alongside the
   existing 75 s ES2002a clip, asserting share error, not just the purity proxy it uses today.
Gate: a scripted evaluation that prints §29.3's numbers for the current app pipeline.

**W1 -- Segmentation and input quality (the accuracy lever)** (3-5 sessions; §27 Thread B and
Phase 0/1 live here). §27 Phase 1 is answered: the vendored `libsherpa-onnx-jni.so` v1.13.7
already contains `OfflineSpeakerDiarization` (pyannote segmentation-3.0 + any sherpa embedding
model + clustering; JNI entry points `newFromAsset`/`process`/`processWithCallback`), and the
Python `sherpa_onnx` 1.13.7 in the research env exposes the same API. No new native dependency is
needed for any of this; only model files.
1. **Ceiling measurement first** (1 session): run sherpa-onnx's diarization in Python over the 18
   AMI files and the W0 sets, with the existing TitaNet file as its embedding model, and score
   with both metrics. Needs one download: sherpa-onnx's own `sherpa-onnx-pyannote-segmentation-3-0`
   release (~6 MB, MIT; sherpa's conversion resolves §27 Phase 0's "verify the mirror" concern --
   record it in `research/models/PROVENANCE_pyannote_segmentation.md`). **Owner go-ahead needed
   for the download.** Gate: if the offline pyannote-style pipeline is not clearly better than
   §29.2's best on the *table-mic* files, segmentation is not the lever either and W1 collapses
   to step 4 only.
2. **Streaming design** (paper first, owner sign-off, §27 3b): run the segmentation model on a
   sliding window (5-10 s, 1 s hop -- sherpa's `window_shift_ratio` defaults to 0.1) directly via
   `onnxruntime-android` (already a dependency for Silero; the model takes raw 16 kHz waveform, so
   there is no feature-extraction to hand-roll, the reason sherpa was chosen for TitaNet doesn't
   apply here). Use its output for three things Silero+`SegmentAccumulator` cannot do: cut
   segments at *speaker changes* so each embedding is single-speaker; grow segments to 3-4 s of
   the same local speaker before embedding (embedding quality rises steeply with length); count
   overlapped speech for *both* speakers' time (frequent with 5 people, currently attributed to
   one or dropped). Its speech/non-speech output likely also replaces Silero VAD -- measure recall
   on the table-mic set before deciding.
3. Prototype 2 in the Python harness causally (no future context), measure on W0's sets. Gate: a
   clear share-error win on table-mic audio, or record as researched-and-rejected (§18 style).
4. **Input path**, independent of models (half a session, on-device): compare
   `VOICE_RECOGNITION` vs `UNPROCESSED` vs `MIC` audio sources and Silero modes on the phone-mic
   set; check whether the platform's AGC/noise suppression is hurting far-field recall. Cheap,
   possibly large.
5. Android port only after 3's gate: replaces the `VadSilero` -> `SegmentAccumulator` stage of
   `AudioCaptureService`, new tests at `SegmentAccumulatorTest`'s rigour, `PrivacyStorageAuditTest`
   re-run (the new model must create no files), §14.1 battery run.

**W2 -- Clustering: periodic global re-clustering with stable identities** (1-2 sessions; can run
in parallel with W1, since §29.2 already justifies it).
1. `SessionClusterer` (new) keeps every segment embedding in RAM for the session, re-clusters
   every ~5 s with spherical k-means or complete-linkage AHC at K = the user's count, and rebuilds
   `SpeakerTimeAggregator`'s totals from scratch. Re-use the previous run's centroids as
   initialisation and Hungarian-match new clusters to old slots by centroid similarity, so a
   slot's name/colour/position never silently jumps to a different person between refreshes.
2. Keep `OnlineClusterer` as the per-segment "who is speaking now" answer (nearest current
   centroid) -- instant feedback, corrected by the next re-cluster.
3. Remembered speakers (§11.2) become fixed anchor centroids in the re-cluster, which is a cleaner
   fit than today's seeded running mean.
4. §27 Thread A (embedding swap) stays a one-afternoon sweep here: sherpa's zoo models
   (3D-Speaker, WeSpeaker ECAPA, all loadable through the existing `SpeakerEmbeddingExtractor`)
   over the cached-segment harness. Do it *after* W1 step 2 changes the segments, since the
   comparison depends on segment length.
Gate: §29.3 numbers on W0's sets must not regress on any file class; no-regression run of
`DiarizationAccuracyTest`.

**W3 -- Clarity redesign** (2 sessions; Views, not a Compose rewrite -- the Paparazzi/Espresso
suites are worth more than a framework change). Screen spec:
- *Before*: a headline question ("Who's in the conversation?"), a row of large count chips
  2-8 with the default pre-selected, optional names typed now (assigned by tapping a bar later,
  since slot order is not person order), one big Start button, the privacy line. Nothing else.
- *Live*: elapsed time; one persistent row per slot (created once, never `removeAllViews`),
  large percentage, name, thin animated bar in the speaker's colour, order stable by slot (or by
  share with animated reorder, owner's call); the row of whoever is speaking *now* glows; for the
  first ~30 s or until a slot has 10 s, rows render muted with "Learning voices…" -- honest about
  §29.2's warm-up; tap a row to name/colour/remember (existing dialogs, trimmed copy).
- *After*: the same rows frozen as a summary, "New session". No export (§9 decision 3).
- *Settings*: Remembered speakers first; everything numeric (VAD sensitivity, the threshold knob
  the owner asked for in §19, debug profiling) under a collapsed "Advanced". Licences, privacy.
- *Tabletop*: `FLAG_KEEP_SCREEN_ON` during a session (missing today), type sized for 1 m,
  landscape layout, optional dimmed mode after a few minutes.
- Copy pass over `strings.xml`: no "cap", "cluster", "threshold", "aggressive" outside Advanced.
- The stepper's `MAX_SPEAKER_COUNT = 8` and `SpeakerProfileStore.MAX_PROFILES = 8` stay.

**W4 -- Reliability for a real 45-minute session** (1-2 sessions).
1. Run §14.1 now with the §20 logger, before W1 changes the compute profile, so there is a
   baseline; repeat after.
2. Audio focus and interruptions: request focus, pause/resume on a phone call, surface "mic
   unavailable" instead of silently reading zeros; handle `AudioRecord.read` returning an error
   (today the loop just spins).
3. A second, mid-range 2023-class device (§9 decision 2) for both the field run and the
   latency of W1's segmentation model.
4. Memory: W2's embedding buffer is bounded (cap at e.g. 3 hours, then decimate oldest).

**W5 -- Release and external testers** (1 session + owner-only actions). Keystore (§14.2, owner
runs `keytool` or authorises it), Play closed testing, host `PRIVACY_POLICY.md`, invite 5+
testers with a one-page "how to run a session" note, collect W0-style feedback (count correct?
shares plausible?). Making the repo public is a separate owner decision.

### 29.5 Sequence

1. W0.1-3 and W1.1 (metric, composed 5-speaker set, phone-mic replay, ceiling measurement) --
   2-3 sessions, needs the owner for one download and one hour of replay-recording.
2. **Decision point** on W1.1's gate: segmentation-led (W1.2-5) or input-only (W1.4).
3. W2 and W3 in parallel with whatever W1 becomes -- both are justified already and don't wait.
4. W4.1 baseline run early (it needs only the owner's time), the rest of W4 after W1/W2 land.
5. W5 once §29.3's accuracy line is met on W0's sets; testers then validate clarity.
Rough total: 10-15 focused sessions plus owner-side field time.

### 29.6 Explicitly not doing, and decisions the owner still has to make

Not doing, on evidence: retuning `similarity_threshold`/`MIN_SEGMENT_S` (§17/§22 sweeps flat);
average-linkage AHC (§29.2); stereo/positional tracking (§18); §27 Thread C distillation (no
training, and its motivation shrinks further if W1 lands); a Compose rewrite; cutesy default
names (owner-deferred, STATUS.md item 11).

Owner decisions needed before the corresponding step: (a) download of the pyannote segmentation
model for W1.1; (b) fetching AMI headset channels / VoxConverse for W0.2; (c) recording a
consented real group session (W0.4); (d) moving the rotary knob and VAD sensitivity under
"Advanced" (W3) -- they were owner-requested, so this is a proposal, not a done deal; (e) whether
the count stays a required input or becomes "up to N" once W2's re-clustering can use it as a
prior; (f) keystore generation (W5).

### 29.7 Execution log (2026-09-07) -- W0/W1.1/W2/W4.2/W5 worked, with two gates resolved

Updated in place per §27's own convention rather than appended as a new dated section, since §29
as a whole is still in progress. Owner go-aheads this pass: the pyannote model download, the AMI
headset-channel fetch, keystore generation, and making the speaker count a prior. Owner explicitly
**declined**: recording a consented real group session, and moving the rotary knob / VAD
sensitivity under "Advanced" (so §29.6(c) and (d) are settled as *no*, and W3's screen spec must
keep both controls where they are).

**Toolchain**: the research harness moved from Python 3.11 to **3.13** (owner's preference). The
old pin only ever existed because onnxruntime 1.16.3 had no 3.12+ wheel, and that was replaced by
1.28.0 back on 2026-09-05. Verified rather than assumed, to this project's usual standard: the full
harness suite passes, and VAD parity against the real on-device Kotlin output is still **0
mismatches across all 625 frames**, with a regenerated reference byte-identical to the 3.11 one.
Two stale claims in `research/README.md` were deleted as part of this ("needs 3.10 or 3.11", and
"numpy must stay below 2.0 or `session.run` segfaults" -- that was specific to onnxruntime 1.16.3;
numpy 2.5.3 is what runs now).

#### W0.2/W0.3 -- an evaluation set that is finally the right shape

`scripts/fetch_ami_headsets.sh` pulled AMI's 12 individual close-talk channels for the pilot trio,
and `compose_sessions.py` + `scripts/build_multispeaker_set.py` schedule real utterances from
different real people onto one timeline: four ~10-minute sessions (`mixed5`, `mixed6`, `male5`,
`dominant5`), ground truth exact by construction, deliberately unequal talk shares. `male5` is the
deliberately-hard one -- five same-gender voices, the closest this corpus can get to §17's
colleague-conflation case without recording anyone. **This is the first evaluation data in the
project's history at the group size the app is actually for.**

W0.3's far-field step is *prepared but not run*, because it needs a person in a room:
`scripts/prepare_replay_set.py` writes replay files with a 1 kHz alignment burst in front, and
`scripts/align_replay_recording.py` finds that burst by normalised cross-correlation and trims a
phone recording back onto the reference timeline, so the exact labels survive the acoustic round
trip. Both are self-tested (`tests/test_replay_alignment.py`) against synthesised "recordings" at
several offsets, sample rates and noise levels -- which caught a real defect on the first run: the
original peak-over-median confidence statistic accepted *pure noise* as a tone detection. Replaced
with a normalised correlation, which separates cleanly (noise 0.06, a quiet tone 0.77). **The
procedure is in `prepare_replay_set.py`'s docstring and takes about 15 minutes of the owner's
time.** Deliberately uses a plain voice recorder, never Laberampel, so no audio-to-disk path is
added to the app even in debug (§5).

#### W1.1 -- the segmentation ceiling, and an honest partial-fail on its own gate

§27 Phase 1 is settled: the **already-vendored** `libsherpa-onnx-jni.so` v1.13.7 and the Python
`sherpa_onnx` 1.13.7 both already contain `OfflineSpeakerDiarization` with pyannote
segmentation-3.0 support, JNI entry points included. No new native dependency is needed for any of
this -- only a model file (MIT, provenance in `research/models/PROVENANCE_pyannote_segmentation.md`,
7MB, sherpa-onnx's own conversion, which also resolves §27 Phase 0's "is this mirror faithful?"
worry by not using a mirror).

`scripts/measure_pyannote_ceiling.py` ran it over all 18 AMI files with the same TitaNet embedding
model and the same K the other tables use (`results/pyannote_segmentation_ceiling.md`):

| | DER (all) | DER (table mic) | share mean (all) | share mean (table mic) |
|---|---|---|---|---|
| shipped online clusterer (§29.2) | 0.437 | 0.503 | 8.6 pp | 9.8 pp |
| best global re-clustering (§29.2) | 0.419 | 0.499 | 6.6 pp | 7.4 pp |
| **pyannote segmentation, offline** | **0.295** | **0.344** | 7.7 pp | **10.0 pp** |

**Read both columns.** Better segmentation cuts DER by about a third (0.437 -> 0.295 overall,
0.503 -> 0.344 on the table mic) -- by far the largest accuracy movement anything in this project
has produced. But on **the metric the product actually displays**, per-speaker share, it is *not*
better on the table-mic condition: 10.0 pp against the shipped pipeline's 9.8 pp and global
re-clustering's 7.4 pp. And that comparison already flatters it, since these tables don't apply the
app's 2 s display filter, which would hide the sliver clusters only the *online* clusterer produces
(noted in both results files so the tables aren't misread later).

W1.1's gate as written -- "clearly better on the table-mic files" -- therefore **does not pass on
the product metric**, and passes emphatically on DER. The resolution, per this project's habit of
recording disproven hypotheses rather than quietly proceeding: **do not start W1.2's streaming
redesign or W1.5's Android port yet.** DER measures turn boundaries and overlap handling, which
this model genuinely fixes and which the app does not show anyone. Two things would change the
call, and both are cheaper than the port: W0.3's real far-field recordings (AMI's array mic is a
ceiling array, not a phone on a table, and may simply be the wrong proxy), and W1.4's audio-source
comparison. On the 5-6 speaker sessions the picture is friendlier -- see below -- which is why this
is "not yet", not "rejected".

#### W2 -- the speaker count is now a prior, not a cap (shipped)

The §28 table's recurring finding, across §3.2/§17/§22, was that the clusterer fills exactly
whatever capacity it is given. The fix is not another threshold sweep; it is to stop giving it a
hard capacity. `OnlineClusterer` now takes `expectedSpeakers` (the user's estimate) plus a separate
`hardMaxSpeakers` safety limit, and past the estimate each further speaker gets progressively
harder to create (`matchThresholdAt`, margin 0.15 per extra speaker). A clearly distinct voice can
still become speaker 4 in a "3 people" session; a noise blip cannot.

The margin was **measured, not chosen**: `scripts/evaluate_speaker_count_prior.py` swept 0.10-0.30
across 9 meetings x 2 streams x 3 possible user guesses, scored after the app's own display filter
(`results/speaker_count_prior.md`). 0.10 scored marginally better on share error but visibly
over-split; 0.30 collapsed back toward hard-cap behaviour; 0.15 had the best DER and the displayed
counts closest to the truth at every guess.

`results/composed_sessions.md`, on the new 5-6 speaker sessions, is the clearest statement of what
this buys, because it includes the case that actually happens -- nobody changes the default:

| policy | speakers shown | share mean | share worst | DER |
|---|---|---|---|---|
| cap, told the true count | 5.0 | 7.3 pp | 13.6 pp | 0.513 |
| **cap, left at the app default of 3** | 3.0 | **14.5 pp** | 25.3 pp | 0.595 |
| prior, told the true count | 6.2 | 6.2 pp | 12.7 pp | 0.506 |
| **prior, left at the app default of 3** | 4.2 | **9.1 pp** | 17.6 pp | 0.542 |
| pyannote segmentation, offline (ceiling) | 4.8 | 6.4 pp | 10.8 pp | 0.431 |

A five-person conversation with the stepper left on 3 goes from 14.5 pp to 9.1 pp of per-speaker
share error, and from showing 3 speakers to showing 4.2. That is the single biggest user-visible
improvement in this pass. It also confirms the ceiling is still meaningfully ahead on worst-speaker
error (10.8 vs 12.7 pp), which is the honest counterweight to W1.1's "not yet" above.

Independently confirmed on-device: `DiarizationAccuracyTest` on the emulator now scores **overlap
0.893 against AMI ground truth, up from 0.731** under the hard cap, showing exactly 4 speakers for
a true 4 (a fifth 1.3 s sliver exists but falls under the display filter). That test was also
changed to score *displayed* speakers rather than raw slots, which is what the UI shows and what
the plan's own definition of done measures.

**Periodic global re-clustering also landed** (`SessionClusterer`), after being measured against
the *new* baseline rather than §29.2's obsolete one -- see
`research/results/session_reclustering.md`. It keeps the session's embeddings in memory (never on
disk; `PrivacyStorageAuditTest` still passes) and re-derives every assignment every 10 s, so an
early mistake stops being permanent.

Two design choices are worth carrying forward. First, fresh clusters are matched onto
**`OnlineClusterer`'s own slot ids**, not onto the re-clusterer's previous output: the incremental
path therefore keeps owning slot identity, so remembered-speaker seeding (§11.2), eviction (§25),
and the names and colours a person has already assigned all keep working untouched while the
totals underneath improve. Second, a genuine trap, recorded so nobody re-discovers it: the K
selector's penalty for straying from the user's estimate was first set to 0.04, which *sounds*
modest and in fact collapsed K onto the estimate every time -- re-creating exactly the
under-estimate failure the prior exists to fix, and scoring 13.2 pp against the incremental path's
9.1 pp on the composed sessions. At 0.01 the same code scores 6.1 pp. Measured numbers:

| | incremental prior | + periodic re-clustering |
|---|---|---|
| AMI, told the true count | 7.7 pp / DER 0.415 | **5.2 pp / DER 0.391** |
| AMI, left at the default of 3 | 8.3 pp / DER 0.435 | **8.0 pp / DER 0.400** |
| composed 5-6 speakers, true count | 6.2 pp / DER 0.506 | **5.4 pp / DER 0.439** |
| composed 5-6 speakers, default of 3 | 9.1 pp / DER 0.542 | **6.1 pp / DER 0.451** |

Label stability across refreshes is 0.98-0.99, i.e. rows essentially never renumber in front of
the user. On the real-audio on-device fixture the whole chain now reads **0.731 (hard cap) → 0.893
(prior) → 0.947 (prior + re-clustering)** overlap against AMI ground truth, and
`DiarizationAccuracyTest` asserts the re-clustered result does not regress against the incremental
one rather than freezing a number.

Note the 5-6 speaker figure at the app's own default, 6.1 pp, is now slightly *better* than the
offline pyannote ceiling measured in W1.1 (6.4 pp) on that same set -- which is a further reason
the W1 segmentation port stays parked rather than urgent.

#### W4.2 -- two silent failures made visible

Both found by reading the capture loop, not by a crash report. A negative return from
`AudioRecord.read` fell straight through the `if (readSize > 0)` guard, so a broken microphone
produced an infinitely fast, battery-burning loop while the UI cheerfully reported "Listening --
silence". And Android 10+ hands a recording app *silence* rather than an error when a call or
another recorder takes the mic, which the app had no way to notice at all -- it would have reported
a confident 0% for everyone.

`AudioCaptureService` now exposes `captureHealth` (OK / SILENCED / FAILED), driven by an
`AudioManager.AudioRecordingCallback` matched to our own session id and by a read-error budget
(`MAX_CONSECUTIVE_READ_ERRORS = 25`, with `ERROR_DEAD_OBJECT` aborting immediately since it never
recovers). `MainActivity` gives a microphone problem priority over the speech/silence line, because
"Listening -- silence" during a mic outage is a confident lie about the one thing this app
measures. The decision itself is extracted as `shouldAbortCapture` and unit-tested, for the same
reason `findEvictableSlot` was. Also from W3/W4: the screen now stays on during a session
(`FLAG_KEEP_SCREEN_ON`), cleared on stop -- the phone is meant to lie on a table for the whole
conversation.

#### W5 -- release keystore generated and verified

See §14.2, rewritten. Generated outside the repo, gitignored properties, and confirmed by actually
building a signed release APK and checking `apksigner`'s reported certificate against `keytool`'s
fingerprint. **The owner still needs to back up the `.jks` and its password.**

#### What is left, and who has to do it

Everything in §29 that can be done without the owner's hardware or accounts is now done. The
remainder is genuinely blocked on them, not merely unstarted:

1. **~15 minutes in a room** (W0.3): play `research/data/composed/*.replay.wav` through a speaker,
   record with the phone flat on a table with any voice recorder, drop the file in
   `research/data/replay/`, run `scripts/align_replay_recording.py`. Worth doing twice, once quiet
   and once with normal background noise. This is the single highest-value outstanding item: it
   produces the first far-field numbers this project has ever had, and it is what would settle
   W1's parked segmentation gate one way or the other.
2. **A 45-minute session on the physical device** with the §20 profiler on (W4.1, procedure in
   §14.1), plus one run on a 2023-class mid-range phone (W4.3). The re-clusterer added periodic
   CPU work, so a battery/thermal baseline now matters more than it did.
3. **Back up the keystore** (§14.2) -- the `.jks` and its password exist in exactly one place.
4. **Play Console, hosting the privacy policy, inviting testers** (W5), all owner-account actions.
5. **W1.4's audio-source comparison** needs a device with a real microphone, which the emulator is
   not. Deliberately not turned into a user-facing setting: that would add a tuning knob to a
   screen whose whole problem is having too many.

#### Where this leaves §29

- **W0**: metric done, 5-6 speaker set done, far-field prepared and waiting on ~15 minutes of the
  owner's time. W0.4 (consented real group) declined, so real-people ground truth stays out.
- **W1**: gate resolved as "not yet" on the product metric; revisit after W0.3's recordings and
  W1.4's audio-source comparison, both cheap. W1.4 is now the highest-value unstarted item.
- **W2**: done. Prior and periodic re-clustering both shipped and validated, on synthetic vectors,
  on the AMI and composed sets in Python, and on real audio on-device.
- **W3**: partly landed. Keep-screen-on, plus the three changes that most directly serve "readable
  at a glance across a table":
  - **Rows no longer flicker.** `renderInto` used to `removeAllViews()` and rebuild the whole list
    on every completed segment (roughly twice a second) *and* re-sort it by duration, so rows
    visibly jumped and swapped places while people were still talking. Rows are now built once per
    slot (`buildSpeakerRow`), updated in place (`updateSpeakerRow`), and held in a stable order by
    slot; the bar animates to its new value instead of snapping. Order-by-slot rather than
    order-by-share was §29.4 W3's stated owner's call -- taken as the calmer default, since the
    bar lengths already say who is dominating, and it is a one-line change to revisit.
  - **An honest warm-up state.** While a session is running but nothing has cleared the display
    threshold yet, the list says "Learning voices…" instead of "Nobody has spoken yet." -- which
    was actively false during the first ~30 s that §29.2 showed is unreliable anyway.
  - **Who is speaking now.** `AudioCaptureService.currentSpeakerSlot` is a new StateFlow; the
    matching row is outlined in that speaker's own colour. Only the two affected rows are
    restyled per change, not the list.
  Still untouched: the before/after screen structure, the count chips, landscape and dimmed
  modes. The knob and VAD sensitivity stay where they are, per the owner's decision.
- **W4**: audio-focus/mic-loss and read-error handling landed, and the memory bound came with
  `SessionClusterer` (8000 segments, roughly three hours of speech, about 6 MB). The 45-minute
  instrumented field run and the second device are open, and both need the owner's hardware.
- **W5**: keystore done. Play Console, hosting the privacy policy, and testers are open.

Test counts after this pass: **53 unit tests** (up from 41) and **18 instrumented tests**, all
passing on the API 36 emulator, plus **31 research-harness tests** (up from 29) on Python 3.13.
`assembleRelease` produces a signed, verified APK. The W3 changes were also checked visually on the
emulator (running state shows "Learning voices…", and `dumpsys window` confirms `KEEP_SCREEN_ON` is
actually set on the window during a session), not only asserted by tests.

## 30. Evaluation corpora beyond AMI, and a Python-only way to obtain them (2026-09-09)

### 30.1 Why this was the next thing to do

§29.7 left two of its own findings resting on an assumption it explicitly flagged as unverified:
that AMI's `Array1-01` — one channel of a **ceiling-mounted** array in a purpose-built
instrumented meeting room — is a reasonable proxy for a phone lying on a table. W1.1's gate was
resolved as "not yet" partly on that basis ("AMI's array mic is a ceiling array, not a phone on a
table, and may simply be the wrong proxy"). AMI has a second structural limit that no additional
AMI meeting can fix: **every scenario meeting has exactly four participants**, which is why §29.4
W0.2 had to compose 5–6 speaker sessions out of AMI's own headset channels.

So every accuracy claim in this project rested on one corpus with the wrong group size and a
questionable far-field condition. §29.4 W0.2(b) and W0.3 both anticipated this; this section does
the work.

### 30.2 What was obtained

Three corpora, each breaking a different limit, all fetched with Python and nothing else:

| corpus | breaks | condition | speakers | pulled | licence |
|---|---|---|---|---|---|
| **ICSI** | 4-speaker ceiling | close-talk headset mixdown | 5–7 | 6 meetings, 6.5 h | CC BY 4.0 |
| **AISHELL-4** | ceiling-array proxy | real 8-mic array *on a meeting table*, 3 room sizes | 5–7 | 6 sessions, 3.8 h | CC BY-SA 4.0 |
| **LibriCSS** | both, differently | 7-mic table array, loudspeaker replay into a real room | 8 | 8 sessions, 1.3 h | CC BY 4.0 (LibriSpeech) |

Full sourcing, checksums, selection rationale and — most importantly — the caveats are in
`research/data/<corpus>/PROVENANCE.md`. The caveats are not boilerplate and any number quoted from
these corpora must carry them:

- **ICSI is clean.** It is a close-talk mixdown, the direct analogue of AMI's `Mix-Headset`. It
  says nothing about far-field. It also includes ICSI's read-aloud digit task, which is real
  labelled speech but unnaturally easy (`drop_digit_task=True` re-runs without it).
- **AISHELL-4 is Mandarin**, and `nemo_en_titanet_small.onnx` is an English model. A difference
  here may be language transfer rather than acoustics — which is exactly why LibriCSS (English,
  also far-field) is in the set.
- **LibriCSS is replayed read speech.** Nobody interrupts a loudspeaker. It is an acoustic test,
  not a behavioural one, and its eight speakers sit at the app's own `HARD_MAX` boundary.

**LibriCSS is §29.4 W0.3 performed by someone else**: public corpus audio played through
loudspeakers into a real room and re-recorded far-field, with labels that survive the round trip
because the timeline was authored before it was played. It does not replace W0.3's own recordings
— a phone's microphone, AGC and codec are not LibriCSS's array — but it removes the excuse for
having no far-field data at all while the owner's 15 minutes are unavailable.

### 30.3 The fetch layer, and a bug the tests caught

`research/src/laberampel_research/dataset_fetch.py` is standard library only — no `requests`, no
`huggingface_hub`, no `curl` subprocess (the older `fetch_ami_*.sh` predate this and still shell
out). Downloads resume, are checksummed into `SHA256SUMS.txt`, and verify length on both the fetch
and the "already have it" path.

That last one was not theoretical. The first version of `download()` renamed a **truncated** file
into place without complaint when a connection closed early: `tests/test_dataset_fetch.py` cuts a
response off mid-transfer and found it immediately. A short WAV crashes nothing — it just scores
as a slightly worse pipeline, forever, in a results file nobody re-derives. Same class of silent
error as the peak-over-median confidence statistic §29.7 caught in the replay aligner.

`HttpFile`/`open_remote_zip` make a remote zip seekable over HTTP range requests, so
`fetch_libricss.py` pulls 8 sessions out of a 6 GB archive while transferring ~470 MB. The test
asserts on bytes the server actually served, not merely on correctness of the extracted member.

### 30.4 One index, one scorer

Each fetcher writes `data/<corpus>/index.json` — session, wav, rttm, speaker count, duration and
**condition** — with audio normalised to the app's own capture format (mono, 16 kHz, 16-bit) and
ground truth normalised to RTTM from whatever the corpus shipped. Multi-channel corpora keep one
channel, never a mix: a phone has one microphone, and averaging an array is a crude beamformer
that would flatter precisely the condition this data exists to measure.

`scripts/index_ami.py` retrofits AMI into the same format (no download), because a new number is
only interesting next to the old baseline **measured the same way** — and §29.7 already noted that
the existing AMI tables do not all apply the app's 2 s display filter, so they were never directly
comparable to §29.4 W0.5's.

`scripts/evaluate_external_corpora.py` then scores all four corpora identically, importing the
shipped clustering behaviour from `evaluate_session_reclustering.py` rather than copying it a
third time. Sessions are scored in parallel (default: half the cores); a full four-corpus sweep of
17.7 hours of audio is minutes, not an afternoon.

### 30.5 First results, and what they change

`research/results/external_corpora.{md,csv}`, 38 sessions, 17.7 h, all four corpora scored
identically (2 s display filter, then identity-matched share error; `shipped` = the prior plus
periodic global re-clustering that actually ships):

| corpus (condition) | speakers | policy | shown | share mean | share worst | DER |
|---|---|---|---|---|---|---|
| **AISHELL-4** (real table array) | 5-7 | told the true count | 5.8 | **4.9 pp** | 10.9 pp | 0.367 |
| | | left at the default of 3 | 3.7 | 6.8 pp | 18.3 pp | 0.415 |
| | | incremental only, default 3 | 4.0 | 6.6 pp | 17.1 pp | 0.447 |
| **AMI** (ceiling array) | 4 | told the true count | 3.8 | 5.2 pp | 9.7 pp | 0.391 |
| | | left at the default of 3 | 2.9 | 8.0 pp | 14.3 pp | 0.400 |
| **ICSI** (close-talk mix) | 5-7 | told the true count | 5.7 | **3.6 pp** | 8.9 pp | 0.273 |
| | | left at the default of 3 | 3.7 | 4.5 pp | 9.8 pp | 0.275 |
| **LibriCSS** (replay, far-field) | 8 | told the true count | 7.8 | **2.6 pp** | 8.6 pp | 0.222 |
| | | left at the default of 3 | 4.5 | 7.5 pp | 16.1 pp | 0.363 |
| | | incremental only, default 3 | 3.8 | 12.1 pp | 33.1 pp | 0.547 |

Five things follow, in descending order of how much they should change what happens next.

1. **The pipeline is markedly better than AMI alone suggested, and the table-mic proxy worry
   from §29.7 is answered — in the reassuring direction.** On a *real* microphone array on a
   *real* meeting table with 5-7 people, told the count, the app scores 4.9 pp mean share error
   against AMI's ceiling-array 5.2 pp with only four people. The far-field penalty §29.2/§29.7
   kept measuring on AMI's array is not a general property of far-field audio; §29.3's target
   (<= 4 pp mean, <= 8 pp worst) is much closer than the AMI numbers implied.

2. **Room size is the strongest single predictor on far-field audio, and nothing in the app knows
   about it.** Per-session (`external_corpora.csv`), AISHELL-4's two *small*-room sessions score
   1.0 pp and 2.6 pp -- comfortably inside §29.3's target -- while medium and large rooms give 4.8,
   8.8, 7.3 and 4.9 pp. That is a bigger spread than any clustering change this project has ever
   produced, and it is a *distance-to-microphone* effect. It suggests product guidance ("put the
   phone in the middle of the table") and possibly a W1.4-style input-path fix, not another
   clustering knob.

3. **Overlap barely moves the product metric, though it does move DER.** Across LibriCSS's
   0 %, 10 %, 20 %, 30 % and 40 % overlap conditions, share error stays between 1.9 and 3.5 pp
   while DER climbs 0.144 -> 0.294. §29.4 W1.2's motivation for a segmentation model was largely
   "overlapped speech is frequent with five people and currently attributed to one speaker or
   dropped" -- on this evidence that costs turn accuracy, which the app does not display, far more
   than share accuracy, which it does. That is the same pattern §29.7 found for pyannote
   segmentation, now from a second, independent direction.

4. **Periodic global re-clustering (§29.4 W2's second half) earns its place, and earns it most
   exactly where it matters.** On LibriCSS's eight speakers with the stepper left at 3, it takes
   share error from 12.1 pp to 7.5 pp and worst-speaker error from 33.1 pp to 16.1 pp. On the
   smaller-group corpora the gap is real but modest (AMI 8.3 -> 8.0, AISHELL-4 6.6 -> 6.8, i.e.
   noise). The more people there are relative to the user's estimate, the more it matters.

5. **The count the user gives is still the largest user-facing lever**, and it grows with group
   size: 4.9 -> 6.8 pp on AISHELL-4, 2.6 -> 7.5 pp on LibriCSS's eight speakers. §29.6(e) -- whether
   the count stays a required input -- should be decided with these numbers in hand.

One outlier worth not burying: ICSI's `Bns002` scores 11.5 pp mean / 31.4 pp worst while the other
five ICSI meetings score 0.8-2.8 pp. It is also by far the longest session in the whole set at
102 minutes. Long-session degradation is a plausible cause and would matter for a 45-minute field
run (§29.4 W4), but one session is a hypothesis, not a finding -- do not act on it without
checking whether error grows with elapsed time within that session first.

### 30.6 §29.4 W1.1's gate, re-tested on real table-mic audio: the answer holds

§29.7 resolved the pyannote-segmentation gate as "not yet" and named the two things that could
change the call, both cheaper than the Android port. The first was "W0.3's real far-field
recordings, since AMI's array mic is a ceiling array and may simply be the wrong proxy". That
evidence now exists, and the same offline pipeline (sherpa-onnx `OfflineSpeakerDiarization`,
pyannote segmentation-3.0, the app's own TitaNet embeddings, true speaker count) was run over both
far-field corpora -- `research/results/external_corpora_ceiling.md`:

| corpus | policy | share mean | share worst | DER |
|---|---|---|---|---|
| AISHELL-4 (real table array, 5-7 speakers) | shipped, told the true count | **4.9 pp** | **10.9 pp** | 0.367 |
| | pyannote segmentation, offline | 7.3 pp | 17.9 pp | **0.263** |
| LibriCSS (replay in a real room, 8 speakers) | shipped, told the true count | **2.6 pp** | **8.6 pp** | **0.222** |
| | pyannote segmentation, offline | 5.2 pp | 10.6 pp | 0.273 |

**The pattern §29.7 found on AMI repeats on both**: better segmentation buys a large DER
improvement on AISHELL-4 (0.367 -> 0.263, a third again) and nothing at all on LibriCSS, while
being *worse on per-speaker share*, the only number the product displays, on both -- 7.3 vs 4.9 pp
and 5.2 vs 2.6 pp. This is now three corpora and two microphone geometries saying the same thing,
including exactly the "phone on a table" geometry whose absence was the stated reason to leave the
gate ajar.

**W1.1's gate is therefore closed, not merely deferred**: do not port pyannote segmentation to
Android for the sake of the share metric. What remains open from §29.7's list is W1.4 (the
audio-source comparison), which §30.5's room-size finding makes considerably more interesting than
it was -- and which is half a session of work rather than a model port.

Two honest limits on that conclusion. The offline pipeline sees the whole recording with future
context, so it is a *ceiling* for segmentation quality but not a like-for-like design; and both
runs give it the true speaker count, as the shipped comparison row also gets. Neither limit
favours the shipped pipeline, which is what makes the result usable.

### 30.7 Considered and not pulled, with the reasons

- **VoxConverse** (dev, 1.85 GB, CC BY 4.0) -- broadcast/YouTube conversation with highly variable
  speaker counts. Usable and cheap now that `dataset_fetch.py` exists (~20 lines), and the natural
  next addition if "unknown number of people" ever becomes a scenario. Its acoustics are not the
  product's, which is why it lost to the three above.
- **DiPCo** (CC BY / CDLA-permissive, on Hugging Face) -- real dinner-party far-field arrays *plus*
  a close-talk channel per participant. Genuinely good acoustics for this product, but only four
  speakers, which is the axis AMI already covers.
- **MSDWild** (CC BY 4.0) -- in-the-wild multi-speaker video audio, 2-10 speakers. Clips are short
  (tens of seconds), so it cannot exercise a ten-minute share estimate, which is the product's
  actual unit.
- **CHiME-6** -- four speakers, and hundreds of gigabytes.
- **ICSI's tabletop PZM channels** -- would give a *real far-field* condition on the same 5-7
  person meetings, which is tempting. They are `.sph` files with `embedded-shorten-v2.00` payloads,
  which no pure-Python decoder in this environment reads; decoding needs `ffmpeg`, which would end
  the "python alone" property of the fetch path. Recorded in `data/icsi/PROVENANCE.md` as the
  price, should it ever be worth paying.

### 30.8 Working the backlog the corpora made answerable (2026-09-09)

Four items that were blocked on "we only have AMI" became answerable the moment §30's corpora
existed, plus the two UI/test pieces §29.4 left open. All measured, none guessed.

#### W0.5 — an on-device test at the right group size, asserting the right number

`DiarizationAccuracyTest` has scored a 75 s *four*-speaker AMI clip with a purity-style
proportion-overlap proxy since 2026-09-04. §29.4 W0.5 asked for a five-speaker fixture asserting
**share error**, the number the UI shows. Both now exist:
`research/scripts/make_composed_fixture.py` cuts the most balanced 120 s window out of the
composed `mixed5` session (26/22/21/16/14 % shares, ground truth exact by construction) and
`ComposedSessionShareErrorTest` runs the real pipeline over it, matching slots to speakers **by
time overlap** the way DER and `share_error.py` do, rather than by comparing sorted percentages.

Measured on the API 36 emulator: **5 displayed speakers for a true 5, mean share error 6.4 pp,
worst 8.0 pp.** Tolerances sit a few points above that, with the collapse case (everyone in one
row, ~21 pp on this fixture) still failing comfortably. 20 instrumented tests now pass, up from 18.

#### W1.4, offline half — the VAD is where far-field speech is lost

The audio-source comparison needs a phone in a room, but the *sensitivity* half does not, and
§30.5's room-size finding made it urgent. `research/scripts/compare_vad_modes_far_field.py`
(`results/vad_modes_far_field.md`), recall over annotated speech time:

| corpus | condition | normal (shipped) | aggressive | very aggressive |
|---|---|---|---|---|
| AISHELL-4 | real table array | **71.2 %** | 54.1 % | 36.4 % |
| LibriCSS | replay, real room | 98.4 % | 93.1 % | 71.8 % |
| ICSI | close-talk mixdown | 95.9 % | 91.2 % | 81.6 % |

**Nearly three in ten seconds of speech never reach the embedder on the real table array.** That
is share error no clustering change can recover, and it is a far larger effect than anything the
clustering work has moved. It also settles the direction of the sensitivity control: the two
"filter more noise" modes make it dramatically worse (36 % recall at the aggressive end is a
different app), so the settings screen's own copy now frames them as *noisy room* choices with an
explicit cost, and nothing should ever default to them.

LibriCSS's high false-alarm rate (64 %) is mostly reverberation tails plus the VAD's 300 ms
hang-over being scored against utterance-exact labels; it is not evidence of a problem.

The **on-device half is now runnable by the owner**: the capture source is a setting
(`AppSettings.audioSource`, VOICE_RECOGNITION / UNPROCESSED / MIC), shown only in debug builds
next to the profiler toggle, so the same room can be recorded three times without three builds.
"Audio source" is exactly the internal vocabulary §29.4 W3 took out of the product UI, hence
debug-only.

#### §27 Thread A — a better embedding model exists, and it is smaller

Thread A named ECAPA-TDNN; sherpa-onnx's zoo has no ECAPA export, so the comparison ran against
the three models that *are* loadable through the existing `SpeakerEmbeddingExtractor` with no new
dependency. Identical VAD segments for every model (chunk boundaries reused from §30's caches, per
§29.4 W2.4's own warning), and each model swept over the same threshold grid, since
`OnlineClusterer`'s 0.4 was tuned for TitaNet's similarity distribution
(`results/embedding_model_sweep.md`). Confirmed for the two finalists under the **full shipped
policy** (`results/embedding_model_confirmation.csv`):

| corpus | policy | TitaNet-small (shipped, 38.4 MB) | 3D-Speaker ERes2Net (26.5 MB) |
|---|---|---|---|
| AISHELL-4 (real table array) | told the true count | 4.9 pp / DER 0.367 | **4.5 pp / 0.364** |
| | left at the default of 3 | 6.8 pp | **6.5 pp** |
| LibriCSS (replay, 8 speakers) | told the true count | 2.6 pp / DER 0.222 | **1.5 pp / 0.143** |
| | left at the default of 3 | 7.5 pp | **5.0 pp** |
| ICSI (close-talk) | told the true count | **3.6 pp** / 0.273 | 4.1 pp / 0.306 |
| | left at the default of 3 | 4.5 pp | **3.7 pp** |

ERes2Net wins clearly on both far-field sets, loses slightly on clean close-talk when told the
true count, and **wins on all three corpora in the realistic case where nobody changes the default
of 3**. On LibriCSS told the count it is the first configuration in this project's history to meet
§29.3's accuracy bar outright (1.5 pp mean, 4.5 pp worst). The two WeSpeaker models were far
worse and are recorded as rejected.

**Not shipped, deliberately, and this is an owner decision** (`models/PROVENANCE_embedding_candidates.md`
has the detail): swapping the embedding model **invalidates every remembered speaker profile** —
`SpeakerProfileStore` holds vectors from the current model, and vectors from a different one match
nobody, or worse, the wrong person. That needs an explicit migration (wipe on upgrade, say why,
re-remember), which touches §11.2's consent design. §27 Phase 0's licence check also has to pass on
the *checkpoint*, not just the upstream repository, and on-device latency needs measuring.

#### §30.5's outlier — not drift, and a real re-clustering failure

§30.5 flagged ICSI's `Bns002` (11.5 pp where its five siblings score 0.8–2.8) and offered long-
session degradation as a hypothesis, since it is also the longest session at 102 minutes.
`research/scripts/analyze_session_drift.py` (`results/session_drift.md`) checked it properly, by
scoring cumulative shares at each elapsed time against ground truth truncated to that moment:

**Accuracy does not decay with session length.** Across 12 sessions and both policies, error is
flat or improving from 10 minutes to the end — `Bns002` itself reads 2.8, 2.9, 2.4, 2.2, 1.9, 2.4,
2.6, 2.5 pp at successive checkpoints under the incremental prior. §29.4 W4's 45-minute field run
is not threatened by drift, and §29.3's "after 10 minutes" is not flattered by it either.

What *is* wrong on `Bns002` is the **whole-session re-clusterer**: 17.6 pp at its very first
15-minute checkpoint and still 11.5 at the end, against the incremental pass's 2.8. `S_R004S02C01`
shows a milder version (20.1 pp at 15 minutes, 1.7 by 30). So the shipped policy — which §29.7
adopted because it wins *on average* — has a failure mode that arrives early and can persist for
an hour, on a session where the simpler path is fine. A root-cause diagnostic (which K the
silhouette selection picks, and whether k-means is converging badly on that session) was started
and did not finish within its time budget; **this is a named open question, not a closed finding**,
and the honest reading is that re-clustering's average win hides a real per-session risk that
nothing currently detects at runtime.

#### W3 — the rest of the clarity redesign

The remaining §29.4 W3 items landed: the **count chips** (2–8, one tap, readable across a table)
replace the +/- stepper, under the headline question "Who's in the conversation?"; the before /
during / after states are now genuinely distinct, with the setup block hidden while running and a
frozen summary plus **"New session"** afterwards; a **landscape layout** (`layout-land/`) puts the
list beside the setup column, since a phone on a table is usually turned sideways; **dimming**
lowers the window brightness after three minutes of a running session and any touch restores it
(on by default, switchable in Settings — the screen is held awake for the whole conversation, so a
face-up phone would otherwise burn at full brightness for 45 minutes); and the **copy pass**
removed the last internal vocabulary from the product UI — "clustering threshold" is now "telling
voices apart" with an explanation in the words someone would use to notice the problem, and the
VAD modes are described by room, not by aggressiveness. The knob and the sensitivity control stay
visible, per the owner's decision in §29.6(d).

Still untouched from W3's spec: optional per-speaker names typed before a session starts.

### 30.9 The embedding model swapped, on the owner's go-ahead (2026-09-09)

§30.8 measured 3D-Speaker's ERes2Net as better than the shipped TitaNet-small and recorded it as an
owner decision because of the migration it forces. **The owner said do it.** What that took, in the
order it had to happen:

**§27 Phase 0's licence gate: passes.** The 3D-Speaker repository is Apache 2.0 (fetched from its
own `LICENSE`), and the checkpoint is trained on VoxCeleb2-dev. That lineage is not new exposure:
NVIDIA's own model card for the TitaNet family lists `VOXCELEB-1, VOXCELEB-2, FISHER, switchboard,
librispeech_asr, SRE` as training data, so **the app has been shipping a VoxCeleb-trained model
since Phase 2**. The swap moves the model licence from CC-BY-4.0 to Apache-2.0, both permissive and
commercial-use-friendly with attribution, which is what §9's public-distribution goal needs.
Attribution updated in `app/src/main/assets/open_source_notices.txt` (the in-app licences screen),
`app/THIRD_PARTY_PROVENANCE.md`, and `app/scripts/fetch_vendored_deps.sh`.

**The threshold did not change, and that was measured too.** ERes2Net's optimum was swept at
0.25-0.50 (`results/embedding_threshold_zoom.csv`): it is markedly *less* threshold-sensitive than
TitaNet (4.2-5.1 pp across the whole range on AISHELL-4, where TitaNet spans 4.5-6.5), and 0.40 --
what already ships, and what the owner has been tuning by feel -- is the best compromise across
corpora and both speaker-count hints. Changing a second constant on the same day, for a difference
inside the noise, would have made the swap unmeasurable.

**Remembered speakers are migrated, not silently broken.** `SpeakerProfile` now carries
`embeddingModelId`, and `SpeakerProfileStore.purgeForeignModel()` (called once per launch, next to
`sweepExpired`) deletes profiles written by any other model; profiles predating the stamp are
attributed to TitaNet and therefore removed. `MainActivity` shows a one-time explanation of what
happened and what it costs -- these profiles exist only because someone consented to them, so
losing them silently would have been the worse surprise. Keeping them would have been worse still:
cosine similarity between two models' embeddings is noise, so a remembered "Anna" would eventually
match a stranger *under her name*. Two new instrumented tests cover both halves.

**A model difference that would have been a serious production bug.** The harness's own
`test_too_short_segment_returns_none` failed immediately on the swap: TitaNet refused a too-short
segment via `is_ready`, while **ERes2Net returns 192 NaNs** for one. A single NaN embedding reaching
`OnlineClusterer` is not "slightly wrong" -- every cosine comparison against it is NaN, the
best-match search then falls to slot 0, and every later speaker in the session collapses into that
slot. Both wrappers now reject non-finite embeddings, with a new instrumented `SpeakerEmbedderTest`
as the on-device half of that check. `SegmentAccumulator`'s minimum length should mean it never
happens; "should" is how silent failures ship.

**And a shipped decision reversed by the swap: whole-session re-clustering is now off by default.**
`DiarizationAccuracyTest` failed on the new model -- re-clustering scored 0.811 against the
incremental pass's 0.915 on the same fixture -- which prompted
`scripts/compare_reclustering_windows.py` (`results/reclustering_windows.md`), 20 sessions at four
elapsed-time windows, scored the way the UI shows it:

| corpus | speakers | window | incremental | re-clustered |
|---|---|---|---|---|
| AISHELL-4 (real table array) | 5-7 | 150 s | **5.1 pp** | 13.5 pp |
| | | 600 s | **5.4 pp** | 11.0 pp |
| ICSI (close-talk) | 5-7 | 150 s | **6.6 pp** | 9.4 pp |
| | | 600 s | **4.1 pp** | 5.9 pp |
| LibriCSS (replay) | 8 | 300 s | 4.0 pp | **1.5 pp** |
| | | 600 s | 4.0 pp | **1.1 pp** |

§29.4 W2's case for re-clustering was built on TitaNet, whose early mistakes it existed to repair.
ERes2Net largely does not make them, and re-clustering's own K-selection then *creates* error at
the group sizes this app is for -- roughly double the share error on AISHELL-4 at every window. It
still wins clearly at eight speakers, so `AudioCaptureService.RECLUSTER_WHOLE_SESSION` is a
`false` default rather than a deletion: `SessionClusterer`, its unit tests and the on-device
exercise all stay. **This is the one part of the swap the owner should sanity-check**, since it
reverses something §29.7 shipped deliberately; flipping it back is one line, and the honest way to
have both would be a runtime signal for "more speakers than the estimate", which does not exist yet.

**Net effect on what people see** (all measured on the API 36 emulator, same fixtures as before):
the on-device five-speaker share error improved 6.4 -> 5.4 pp mean and 8.0 -> 6.9 pp worst; the AMI
four-speaker overlap improved 0.893 -> 0.915; the release APK shrank from 238 MB to 215 MB. 53 unit,
**24 instrumented** and 45 research-harness tests pass.

### 30.10 Field report: two ten-year-olds counted as one person (2026-09-10)

The owner ran a real session with their ten-year-old twins, one boy and one girl, and the app
merged them into a single speaker — "even with very low threshold values."

**First, a bug in this project's own copy, which pointed the owner the wrong way.** §30.8's copy
pass added a plain-language hint under the threshold knob reading *"Turn up if one person is being
split into two. Turn down if two people are being merged into one."* That is backwards.
`OnlineClusterer.similarityThreshold` is the bar a segment must **clear to join** an existing
speaker: raising it makes joining harder and therefore splits, lowering it merges everything. So
the person trying to separate two similar voices was told to turn the knob in the direction that
merges them harder. Fixed; the string now reads *"Turn up if two people are being counted as one.
Turn down if one person is being counted as two."* Worth stating plainly because it is the second
time in this project that a *description* of a mechanism, rather than the mechanism, produced a bad
result — §28's consent-dialog retention wording was the first.

**Second, the substantive question, which the copy bug does not answer**: is this about *twins*
being unusually alike, or about *children* being outside what an adult-trained embedding model can
separate? Those lead to opposite next steps, so it was measured rather than argued.
speechocean762 (openslr.org/101, CC BY 4.0 — `data/speechocean762/PROVENANCE.md`) is the control
group: 250 speakers reading English under one recording setup, ages 6–43, age and gender per
speaker, 20 utterances each, **none of them twins**.
`scripts/measure_child_voice_separability.py` → `results/child_voice_separability.md`:

| model | group | within-speaker | between-speaker | gap | merged at the shipped 0.4 |
|---|---|---|---|---|---|
| ERes2Net (shipped) | children 9–11 | 0.667 | 0.293 | 0.375 | **48/276 pairs** |
| ERes2Net (shipped) | children 9–11, mixed gender | 0.669 | 0.288 | 0.381 | 43/253 pairs |
| ERes2Net (shipped) | adults 20+ | 0.691 | 0.202 | 0.490 | 17/276 pairs |
| TitaNet-small (previous) | children 9–11 | 0.718 | 0.341 | 0.377 | 89/276 pairs |
| TitaNet-small (previous) | adults 20+ | 0.731 | 0.193 | 0.538 | 24/276 pairs |

Three things follow:

1. **It is mostly about children, not twins.** Two *unrelated* ten-year-olds are about three times
   more likely to be merged at the shipped threshold than two unrelated adults (17 % of pairs
   against 6 %). Being twins can only make that worse; the app would have struggled with any two
   children that age.
2. **Mixed gender does not help at ten.** Boy/girl child pairs score 0.288 against same-gender
   children's 0.293 — indistinguishable. The voice differences adults rely on largely arrive at
   puberty, so "one boy, one girl" is not the easy case it would be with adults.
3. **No pair was fundamentally unseparable** (0/276 in every group): cross-speaker similarity never
   exceeded within-speaker similarity, so a threshold *does* exist — it is just higher than the
   default. For children the 95th percentile of cross-speaker similarity is **0.52**, against a
   within-speaker mean of 0.67, so **0.5–0.55 is the band to try for a room of children**, where
   0.4 is right for adults. The cost is honest and quantified: at 0.55, 11 % of a child's own
   utterance pairs also fall below the bar, so pushing too far starts splitting one child into two
   rows (the app compares against a running-mean centroid rather than another single segment, which
   softens this, but does not remove it).

Incidentally this also re-validates yesterday's swap from the other direction: ERes2Net merges 48
child pairs where TitaNet-small merged 89, so the new model is markedly *better* on children too,
not the cause of the field report.

**Not changed: the 0.4 default.** It is right for adults, and the measurement gives no support for
moving a global default to suit one room's age profile. What the data does support, and what is
left as an explicit open question rather than built on the spot: the app could *notice* this case —
a session where the best-match similarities cluster just above the threshold is exactly the
signature of two people being folded together — and either say so or adapt. That is a design
conversation with the owner, not a silent behaviour change.

### 30.11 The app now says when a row is probably two people (2026-09-10)

§30.10 ended on a question the owner answered with "build the detection and tell me when it
happens." Built, measured first.

**The statistic.** A slot holding two people is *not* one whose segments merely match its centroid
weakly — quiet speech, short segments and someone turning away from the phone all do that to a
single speaker. It is one whose segments fall into two internally-tight groups that do not resemble
each other. So `BlendedSlotDetector` splits the slot's own embeddings in two and asks directly:

```
score = (how tightly each half clusters) - (how much the two halves resemble each other)
```

The subtraction is what makes it work across sessions. An absolute similarity between the halves is
not comparable: how tightly one person's segments cluster depends on the room, the distance and the
speaker (measured range on real slots: 0.35 to 0.91), so a fixed bar on it fires on quiet adults and
misses loud children. Subtracting each half's own cohesion cancels most of that.

**The bar was measured** (`scripts/measure_blend_detection.py` → `results/blend_detection.md`),
against 134 genuinely-merged pairs and 73 genuinely-single slots:

| bar | caught | false alarms |
|---|---|---|
| 0.05 | 81 % | 4 % |
| **0.10** | **79 %** | **1 %** |
| 0.15 | 74 % | 1 % |
| 0.25 | 43 % | 0 % |

0.10 ships. Positives come from speechocean762 child and adult pairs the shipped clusterer actually
merged, plus real ICSI/AISHELL-4/LibriCSS slots whose ground-truth purity is ≤ 70 %; negatives are
single speakers and real slots at ≥ 90 % purity, with the ambiguous middle excluded rather than
forced into a class.

**A methodology mistake worth recording, because it nearly killed a working feature.** The first
version of the measurement labelled *every* slot the pipeline produced on a real session as a
negative — assuming the pipeline was right — which filed the detector's true positives as false
alarms and made it look useless (41 % caught at 16 % false alarms, no usable operating point). The
ground truth was sitting in the same directory the whole time. Using it turned the same detector
into 79 % at 1 %. **A detector can only be as good as the labels it is scored against**, and
"assume the system under test is correct" is not a labelling scheme.

**What ships.** `SessionClusterer.blendedSlots()` groups its existing segment buffer by slot and
applies the detector — no extra memory, and it works with whole-session re-clustering off (§30.9),
which is the shipped configuration. `AudioCaptureService` checks every 20 s and exposes
`blendedSlots: StateFlow<Set<Int>>`; `MainActivity` shows a line on the affected row: *"Might be two
people. If so, turn 'Telling voices apart' up in Settings."* Two deliberate choices:

- **A flag is never withdrawn during a session.** A row blinking the warning on and off would be
  worse than useless, and what it reports — that two voices were folded together earlier — stays
  true of the totals on screen even if the newest segments look cleaner.
- **It is advisory only.** Nothing in the pipeline reacts to it: no automatic re-clustering, no
  threshold change. The person whose room it is can tell in one glance whether two people really
  are sharing a row, and the app cannot.

**One performance trap, avoided by measurement rather than luck.** The two-means seeding compares
every pair, so an unbounded slot would be O(n²) inside the coroutine feeding the microphone — a
45-minute session buffers thousands of segments per slot, i.e. tens of millions of 192-dimensional
dot products per check. The detector judges an evenly-spread sample of at most 200 segments instead,
and the measurement was re-run *with that cap in place* to confirm the operating point survives it
(it does: 79 % / 1 % unchanged).

Known limit, which is why the wording hedges: detection is strong when two people share a row
roughly evenly — the reported case — and weak when one contributes only a little of the row's
speech (the AISHELL-4 and ICSI blended slots score near zero). **A flag means "this row looks like
two people"; the absence of one does not certify a row as clean.**

53 → **60 unit tests**, 24 instrumented, 45 research-harness, all passing.

## 30.12 APK size: per-ABI slices and R8 (2026-09-15)

The universal release APK was 215 MB, of which **177 MB was native libraries for four ABIs** and a
phone uses exactly one; 33 MB of that was x86 (32-bit) onnxruntime with no sherpa-onnx build to
drive it. §12 already had the Play-side answer (the App Bundle, which lets Play serve one slice).
What was missing was the sideload path -- the owner over wireless debugging, testers before Play --
and the two cheap wins that apply to both.

**Done.** `app/build.gradle.kts`:

- **ABI splits** (`splits.abi`) for `arm64-v8a`, `armeabi-v7a`, `x86_64`, plus the universal APK
  as the runs-anywhere fallback. x86 gets no slice of its own but stays inside the universal, so
  nothing that worked before stops working -- see `THIRD_PARTY_PROVENANCE.md` for why no sherpa
  build exists for it.
- **R8 code shrinking on release** (`isMinifyEnabled = true`). The dex went from 11.6 MB to
  1.6 MB. The rules in `proguard-rules.pro` pin what R8 must never touch: the vendored
  `com.k2fsa.sherpa.onnx.**` bindings (the JNI side looks up classes, fields and constructors by
  name, so a renamed field fails at *model-load time*, not build time), `ai.onnxruntime.**` and
  the Silero wrapper for the same reason, and `-dontwarn` for two compile-only annotation classes
  Tink references. **Resource shrinking is deliberately off**: AGP cannot combine it with ABI splits
  and a bundle in one configuration (issuetracker.google.com/402800800), and resources are a few
  hundred kilobytes here.

| artifact | before | after |
|---|---|---|
| release, arm64-v8a (what a Pixel installs) | 215 MB (universal only) | **78 MB** |
| release, universal | 215 MB | 205 MB |
| debug, arm64-v8a | 230 MB (universal only) | 91 MB |
| App Bundle (`bundleRelease`) | 116 MB | 96 MB |

**Verified, not assumed -- and with the right build.** The instrumented suite runs against
*debug*, so it cannot catch a JNI class that R8 stripped from *release*. The minified x86_64
release APK was therefore installed on the emulator and driven by hand: the capture session
started, `libsherpa-onnx-jni.so` loaded, the `SpeakerEmbeddingExtractorConfig` was read through
reflection with the right model name, the UI reached "Listening -- silence" / "Learning voices…",
the session stopped cleanly, and Settings opened with the encrypted profile store reporting
"0 of 8 used" (the Tink path) and the debug-only microphone selector correctly absent. Zero
exceptions in logcat. The split debug build then passed all 24 instrumented tests, and the
release slice verifies against the release certificate.

What this does not change: the 25 MB embedding model and the ~50 MB of arm64 native code are the
floor. A smaller model (§23 / §27 Thread C territory) or a trimmed sherpa-onnx build are the only
ways below ~70 MB, and neither is on the table.
