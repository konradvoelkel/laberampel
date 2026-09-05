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

*(Started 2026-09-03 — see `research/README.md`. A Python port of the exact `VadSilero` Kotlin
class + the exact bundled `silero_vad.onnx` model now exists (`research/src/laberampel_research/vad_silero.py`,
provenance in `research/models/PROVENANCE.md`), with `onnxruntime` pinned to match the on-device
version. A small AMI Corpus pilot (3 meetings, CC BY 4.0, provenance in
`research/data/ami/PROVENANCE.md`) was pulled and a first VAD-only evaluation run — see
`research/README.md` "First results" for the actual numbers. Headline: the far-field/table-mic
condition (closest to Laberampel's real use case) scores meaningfully worse than the clean
headset condition, and the VAD under-detects more than it over-detects. Directional only, n=3. Cross-platform parity between the Python port and real on-device Kotlin
is now confirmed exactly (0 mismatches across 625 frames on a fixed real-speech fixture — see
`research/README.md` "Cross-platform parity"), so the VAD-only numbers above describe actual
production behavior, not just a Python approximation of it.

Candidate B (MFCC + online clustering) is now implemented and scored with a standard DER tool
(simpleder) — see `research/README.md` "Candidate B" for the full writeup, including a real
feature-normalization bug (c0/energy dominating cosine similarity) caught and fixed before
trusting any number. After the fix: DER is uniformly poor, 0.53–0.88 across every meeting/stream/
threshold combination tested, confirming (not just assuming) this table's own prediction that
candidate B is "noticeably worse than modern embeddings." Not pursuing further tuning of B —

Candidate C (VAD + NeMo TitaNet-small embeddings, CC-BY-4.0, obtained pre-converted to ONNX from
k2-fsa/sherpa-onnx) is now implemented and scored the same way — see `research/README.md`
"Candidate C" for the full writeup. Best DER 0.289 vs. candidate B's best of 0.53: a real,
measured improvement, and the clear better direction of the two. Neither is close to shippable
yet, and both share the same over-fragmentation pattern (hitting the 6-speaker cap almost
everywhere), suggesting the online clustering policy itself is a real lever still untried,
independent of the feature choice.

Tested a post-hoc cluster-merge pass to address that — see `research/README.md` "Clustering
policy tuning" for the full writeup, including the same collapse-to-1-cluster trap from
candidate B's earlier bug re-applied as a caveat here (some raw DER gains are genuine, some are
degenerate collapse, reported separately). Net: it's a genuine, low-cost improvement for
candidate B (DER improved on every file checked even after excluding degenerate collapses), but
a mixed bag for candidate C at the thresholds tried — helped on some files, hurt on others. The
right clustering policy isn't independent of the feature representation; more tuning (a proper
per-candidate threshold sweep, and jointly with similarity_threshold) is still open.)*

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

## 10. Backlog (added 2026-09-04): automated UI testing and a design review

Originally scoped as a todo-list-only backlog, per explicit owner instruction ("let's not dive
into work right now, let's just write a good todo list for later"). The owner then asked for
§10.2's redesign specifically ("First come up with a better UI, based on Material 3 components,
idiomatic. Only then write tests."), which is **done** as of 2026-09-04 — see §10.2 below for what
changed. §10.1 (automated UI testing) is genuinely next, now unblocked. Partly distilled from
`HOW-TO-ANDROID-ONNX.md` (project root, now committed — owner-provided reference doc from a
separate shipped Android/ONNX vision app; genuinely useful, references below are to its section
numbers). Whoever picks this up should also just read that doc directly, not only this summary.

### 10.1 Automated UI/instrumented testing — done 2026-09-04 (bare minimum first, then the rest same day)
Owner's instruction: "do only the bare minimum of automated UI testing work." Done: a new
`MainActivityUiTest` (instrumented, `app/src/androidTest/`) covers the static screen before any
session starts — toolbar/status/FAB/privacy-note are displayed, the speaker-count stepper
increments/decrements within its bounds, and the settings dialog opens (VAD radio group + Slider
visible) and Cancel dismisses it. Espresso's accessibility scanner
(`androidx.test.espresso.accessibility.AccessibilityChecks.enable()`, new `espresso-accessibility`
dependency) is enabled for every test in the class, so a touch-target or missing-
`contentDescription` regression — like the ones fixed by hand in Phase 5 — now fails the build
automatically (HOW-TO-ANDROID-ONNX.md §4.6). The unedited `ExampleInstrumentedTest.kt` template
stub was deleted as part of this pass.

The three items originally left for later were all picked up the same day, once the owner asked
for the full todo list to be worked through in order:

1. **Real-session test — done.** `MainActivitySessionTest.startingAndStoppingARealSessionUpdatesStatusAndButton`
   pre-grants RECORD_AUDIO (and POST_NOTIFICATIONS on API 33+) via `GrantPermissionRule`, taps
   Start, and asserts the record button flips to "Stop" and status leaves "stopped" (asserted as
   "not stopped" rather than a specific listening_* string, since real mic input on the
   device/emulator determines which one it actually lands on) — genuinely exercises
   `AudioCaptureService`, `VadSilero`, and `TitaNetEmbedder`, not a mock.
2. **Rotation/config-change survival — done, and it found a real bug.** `MainActivity` has no
   `android:configChanges` override, so a rotation fully recreates it — before this pass,
   `speakerCount`, `speakerNames`, and the frozen session summary (`lastKnownDurations`) silently
   reset to their defaults on every rotation, because none of them were persisted anywhere else
   (the service only remembers a *running* session's durations; a stopped session's summary lived
   only in the Activity). Fixed with `MainActivity.onSaveInstanceState`/`restoreInstanceState`.
   `MainActivitySessionTest.rotationSurvivesTheSelectedSpeakerCount` is the regression test
   (bumps the speaker-count stepper, calls `ActivityScenario.recreate()`, asserts the value
   survived) — it would have failed before the fix and passes after.
3. **Paparazzi screenshot matrix — done.** `app.cash.paparazzi` 2.0.0-alpha05 specifically:
   2.0.0-alpha04 and lower aren't compatible with Gradle 9 (which AGP 9 requires) — see
   [Android's own "Known issue: Paparazzi and Gradle 9" doc](https://developer.android.com/agents/skills/build-system/agp/agp-9-upgrade/references/paparazzi-gradle-9).
   `ScreenshotLightTest`/`ScreenshotDarkTest` (`app/src/test/`) snapshot the three static XML
   layouts (`activity_main`'s empty state, the settings dialog, the rename-speaker dialog)
   directly rather than launching `MainActivity` itself — the Activity binds to a real Service and
   builds speaker rows programmatically at runtime, neither of which means anything in Paparazzi's
   headless JVM environment (no real Service, no AudioRecord); `MainActivityUiTest` already covers
   the Activity's real wiring on-device. Goldens live under `app/src/test/snapshots/`, verified via
   `./gradlew verifyPaparazziDebug` (JVM-only, no emulator).

Verified: 14/14 instrumented tests pass on the emulator (API 36) — the above plus the pre-existing
`VadSileroParityTest`/`PrivacyStorageAuditTest` and the new `DiarizationAccuracyTest`/
`SpeakerProfileStoreTest` (§6, §11.2) — and the full unit test suite including `verifyPaparazziDebug`
passes.

Still open, lower value, not picked up this pass:
4. The blanket "no error surface visible" check pattern (HOW-TO-ANDROID-ONNX.md §4.2) — not
   directly applicable yet since this app doesn't use Snackbar/Toast for errors (the permission-
   denial `TODO` in `MainActivity`'s `requestPermissions` callback is exactly the gap that would
   eventually need this) — worth designing the error-surface UI and its test together rather than
   bolting the test on after the fact.

### 10.2 UI/visual design — real critical review, now implemented (done 2026-09-04)
Explicit owner feedback (2026-09-04): the current UI isn't good, citing the settings button
overlapping other elements as a concrete example, followed by an explicit instruction to redesign
around **idiomatic Material 3 components** before writing any UI tests (§10.1), and to defer the
locale question (below) until closer to the Play Store listing. Asked whether this should be a
bigger Compose migration or stay View-based with real M3 widgets — owner chose the latter (lower
risk, keeps Espresso as the natural next-phase test tool).

What changed, all in `app/src/main/res/layout/activity_main.xml` and `MainActivity.kt`:
- **Settings button overlap bug, fixed by removing the floating button entirely.** Settings is now
  a `MaterialToolbar` action icon (`res/menu/menu_main.xml`, standard `setSupportActionBar` +
  `onCreateOptionsMenu`/`onOptionsItemSelected` pattern) instead of a hand-positioned button
  competing for the same screen region as the speaker-count row — the overlap can't recur because
  the toolbar owns and lays out its own action-icon space.
- **Root layout rebuilt around `CoordinatorLayout` + `AppBarLayout`**, the standard Material
  structure for "app bar on top, scrollable content below, a floating primary action" — replacing
  the previous flat `ConstraintLayout` with independent parent-relative constraints (the actual
  mechanism behind the overlap bug). Content lives in a `NestedScrollView` so it doesn't clip on
  short screens with several speaker cards.
- **Record/stop button is now an `ExtendedFloatingActionButton`** (mic/stop icon + text, swapped
  in `updateUiForRunningState()`) instead of a `MaterialButton` painted with a hand-drawn red oval
  drawable (`bg_recording_button.xml`, now deleted along with the now-unused `red` color) — the FAB
  picks up Material's theme-driven primary-container color automatically, light and dark alike.
- **Speaker rows are `MaterialCardView` + `LinearProgressIndicator`** instead of a hand-built
  `LinearLayout` of weighted `View`s (`bg_bar_segment.xml`, now deleted). This incidentally fixes
  the dark-mode contrast gap flagged in the previous version of this note: the track color is now
  resolved at runtime via `MaterialColors.getColor(view, R.attr.colorSurfaceVariant)` instead of a
  hardcoded `#E0E0E0` picked only against a light background.
- **Settings dialog uses `MaterialAlertDialogBuilder` and a real `Slider`** (with tick marks, a
  themed thumb/track) instead of `AlertDialog.Builder` + a raw `SeekBar`.
- **Speaker-count stepper uses M3 outlined icon buttons** (`Widget.Material3.Button.IconButton.Outlined`
  with `ic_add_24`/`ic_remove_24`) instead of text-glyph (`"−"`/`"+"`) `MaterialButton`s.
- **Typography now uses the M3 scale throughout** (`TextAppearance.Material3.*` via
  `?attr/textAppearanceTitleMedium` in XML and `setTextAppearance(MaterialR.style....)` in code)
  instead of raw `textSize`/`Typeface.BOLD` calls.
- New vector icons added (`ic_mic_24`, `ic_stop_24`, `ic_add_24`, `ic_remove_24`, `ic_settings_24`);
  `androidx.coordinatorlayout:coordinatorlayout` added as an explicit dependency (previously only
  pulled transitively through `material`); the unused `material-v140`/`materialVersion` catalog
  cruft flagged in the old §10.3 was removed as part of this pass.

**Verified**: `assembleDebug` + `testDebugUnitTest` clean (14/14 unit tests unaffected — no pipeline
logic touched), installed and exercised on the physical Pixel 10 Pro end-to-end with no crashes:
launch → a live session with real multi-speaker data (cards render correctly with per-speaker
colors and progress) → stop → frozen "Session summary" → settings dialog open/Slider/Cancel. Not
yet covered by an automated test — that gap is exactly §10.1, next.

**Left open, deliberately**: whether to migrate to Jetpack Compose long-term (owner chose the
smaller View-based M3 pass for now, per the question above) remains a valid future question if the
UI keeps growing in complexity, but isn't revisited here. Jetpack Compose is a bigger lift and
changes the testing story from Espresso to Compose UI testing, so re-open explicitly before
starting §10.1's tests if that changes.

**Locale inconsistency — fixed 2026-09-04** (originally deferred by the owner until just before the
Play Store listing, then explicitly asked for as part of working through the full todo list): the
default `values/strings.xml` mixed English (`"Stop"`, `"Not listening"`, `"Speakers:"`) with one
untranslated German string (`record` = `"Losi los"`, colloquial South German/Austrian for "come
on, let's go") — no `values-de/strings.xml` existed. Resolved as English-first, per this file's own
prior framing of the choice: `"Losi los"` is now `"Start"` (pairs with the existing `"Stop"` for the
same button), not a full `values-de` translation. `app_name` ("Laberampel") deliberately stays as
the one intentional German word — it's the product's own name, not a UI string to translate.
`ScreenshotLightTest`/`ScreenshotDarkTest` (§10.1) now also catch a future regression here, since
the record button's text is part of what they snapshot. HOW-TO-ANDROID-ONNX.md §4.5 still flags a
cheap pure-JVM test worth adding if `values-de` (or any other locale) is ever actually added: parse
`strings.xml` files directly and diff key sets/values between the default and each override,
catching drift automatically — not needed yet since there's still only one locale.

### 10.3 App launcher icon — designed and implemented (done 2026-09-04)
The app still had the unedited Android Studio template icon (green background, grid lines,
Android robot silhouette) — replaced with a real design, per owner request.

**Concept**: a white speech bubble (for "Laber-", colloquial German for chatting/blabbing) holding
three stacked colored dots, tapering largest-to-smallest top to bottom. Reads as a nod to
"-ampel" (traffic light — the app's namesake, and the classroom "Lärmampel" noise-light devices
that inspired it) without literally reproducing a red/yellow/green semaphore in the icon, which
would misrepresent what the app actually shows — consistent with the in-app decision (§9 decision
5) that this app tracks relative speaking-time proportions among several people, not a
single-value signal. The three dot colors are the app's own actual `speaker_1`/`speaker_2`/
`speaker_3` colors from `colors.xml` (not arbitrary red/yellow/green), tying the icon directly to
what's on screen; the size taper is a small wink at "who talks most."

**Implementation**: a proper adaptive icon (`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` +
`ic_launcher_round.xml`) with three drawables:
- `ic_launcher_background.xml` — solid deep indigo (`#332B5C`).
- `ic_launcher_foreground.xml` — the bubble + tail (white) with the three colored dots drawn on
  top.
- `ic_launcher_monochrome.xml` (new, previously both `background`/`foreground` reused the same
  drawable for Android 13+ themed-icon mode, which was never right — see below) — same silhouette,
  but the three dots are cut as holes via `android:fillType="evenOdd"` instead of drawn as
  separate colored circles: under a single system-chosen tint, same-color circles on a same-color
  bubble would simply vanish, so they need to be negative space to stay visible as a "bubble with
  three dots" shape.

**Also fixed in passing**: `mipmap-anydpi` was missing its `-v26` API-level qualifier (should be
`mipmap-anydpi-v26` — the standard AGP-template name, and what makes the resource-selection
system treat it as an API 26+-only override rather than applying universally). Harmless in
practice since `minSdk` is already 29, but incorrect naming, now fixed. The legacy raster
`ic_launcher.webp`/`ic_launcher_round.webp` fallbacks (mdpi through xxxhdpi, still the default
green robot) were deleted rather than regenerated: with `minSdk 29`, the vector adaptive icon in
`mipmap-anydpi-v26` always wins at runtime, so those files were 100% dead weight, not a fallback
that could ever actually render.

**Verified**: `assembleDebug`/`assembleRelease` both clean; installed on the emulator and
confirmed visually in the app drawer (the regular, non-monochrome variant) — reads clearly even
at launcher size, circular mask crops the bubble's top corners as expected (normal for
adaptive icons that use most of the canvas) without hurting legibility. **Not independently
re-verified on the physical Pixel 10 Pro** (it wasn't connected at the time), and the monochrome/
themed-icon variant wasn't separately checked with a live "themed icons" toggle — the `evenOdd`
hole technique is standard and should be correct, but hasn't been eyeballed in that specific mode.

A **512×512 PNG for the Play Store listing itself** (separate from the in-app adaptive icon,
required at upload time) is not yet produced — needed whenever the Phase 5 "Store listing" work
in §4 actually starts.

### 10.4 Smaller items pulled from HOW-TO-ANDROID-ONNX.md, not yet applied here
- ~~`packaging { jniLibs { useLegacyPackaging = false } }` not set~~ **done as part of §12's
  version bump / APK-size mitigation pass.**
- No ProGuard/R8 keep rules exist yet for `ai.onnxruntime.**` or `com.k2fsa.sherpa.onnx.**`
  (checked `app/proguard-rules.pro` — still the empty default template). Not biting today because
  `isMinifyEnabled = false` on the release build type, but the moment that gets turned on (likely
  alongside the APK-size mitigation work), a release build will silently strip these classes and
  crash with `NoClassDefFoundError`/`UnsatisfiedLinkError` — a "works in debug, breaks in release"
  trap called out explicitly in HOW-TO-ANDROID-ONNX.md §3.4, which also has the exact keep-rule
  block to adapt.
- ~~`gradle/libs.versions.toml` unused `materialVersion`/`material-v140` catalog cruft~~ **fixed as
  part of §10.2's redesign pass.**
- Native/JNI cancellation discipline (HOW-TO-ANDROID-ONNX.md §3.5.3): `AudioCaptureService`'s
  capture loop only checks `isActive` once per frame at the top of the `while` loop, not between
  the VAD/embed/cluster/aggregate sub-stages within a single frame's processing. Low priority
  (per-frame work is short and everything already releases native resources in a `finally` block
  either way, see `stopCapture()`/the loop's own `finally`), but worth an explicit
  `currentCoroutineContext().ensureActive()` between stages if this ever gets flakier under
  cancellation during profiling (Phase 4's remaining battery/thermal work, §4 above).

## 11. Future features (added 2026-09-04): speaker naming and cross-session re-identification

Originally recorded as a backlog-only item, not built ("the owner asked for these two to be
recorded on the backlog, not built now"). §11.1 was then explicitly asked for and implemented the
same day — see below. §11.2 remains deliberately not built, for the reasons explained there.

### 11.1 Editable speaker labels ("Speaker 1" → a real name) — done 2026-09-04
Already anticipated in §9 decision 1 ("a planned future feature — letting users name speakers").
Implemented as: tapping anywhere on a speaker's `MaterialCardView` row opens a
`MaterialAlertDialogBuilder` + `TextInputLayout` rename dialog (`dialog_rename_speaker.xml`,
`MainActivity.showRenameSpeakerDialog`), with a small pencil icon (`ic_edit_24`) next to the name
as a visual affordance that the row is tappable. Names are held in a plain in-memory
`speakerNames: MutableMap<Int, String>` in `MainActivity`, cleared in `clearForNewSession()`
alongside `lastKnownDurations` — same lifetime, consistent with the existing session-only design;
a name doesn't outlive the app being closed unless §11.2 is separately built, decided, and
enabled. `displayNameFor(slot)` falls back to the existing "Speaker N" format when no name is
set. Works in both the live session and the frozen "Session summary" view, since both render
through the same `renderInto()` → `buildSpeakerRow()` path and `speakerNames` isn't cleared
between them. A neutral "Clear name" button reverts a slot back to its default numbered label.
Low risk, no privacy-model change, as originally assessed: naming something already computed for
the current session only is no different in kind from picking the speaker count already is.

**Verified**: builds clean (`assembleDebug`, `testDebugUnitTest`), all 5 instrumented tests
(including the accessibility scanner) still pass on the emulator. **Not verified**: the actual
rename-dialog interaction with real speaker cards on-device — that needs live speech to produce
any cards to tap in the first place (the emulator has no mic, and the physical device was locked
for the rest of this session), which neither the automated instrumented tests nor this pass's
manual on-device checks could exercise. Worth a real check next live test session: tap a card,
rename it, confirm the name sticks through to the session summary and "Clear name" reverts it.

### 11.2 Persisting speaker embeddings + names across sessions — designed with the owner and built 2026-09-04
Originally flagged, not built: this directly conflicted with the project's prior, unqualified
privacy posture ("no audio, features, or embeddings may ever be written to persistent storage"),
touched §9 decision 3 (strict no-export), and raised a real third-party-biometric/GDPR question
(§7's "a room full of non-users, not just the app's owner"). All three needed the owner's explicit
sign-off before any code, not just a green light to build a feature — see §9 decision 6 for the
scope call that unblocked this (anyone's voice may be remembered, not just the owner's, but only
ever via an explicit opt-in action with a consent step, never passively).

**What got built, exactly per the owner's design:**

- **Entry point**: the rename-speaker dialog (§11.1) gained a fingerprint-icon
  `MaterialButton` (`ic_fingerprint_24.xml` — deliberately not the generic Save floppy, since this
  saves a voice biometric, a materially different action from saving a typed name), labeled
  "Remember this speaker" / "Forget this speaker" depending on whether that slot is already
  remembered.
- **Consent dialog** (`dialog_remember_speaker_consent.xml`, shown before any save): states the
  voice is saved on-device only and never sent anywhere (the app has no `INTERNET` permission at
  all — not just a policy promise, a structural one — so this is true even in airplane mode, and
  the dialog says so); that this should only be done with the recorded person's actual agreement;
  that it's deleted automatically if that person isn't detected again within 5 days, or can be
  wiped immediately from Settings; and an explicit recommendation to only remember your own voice
  and never a child's. A checkbox ("I confirm \[name\] has agreed to be remembered on this
  device") gates the positive button — no checkbox, no save.
- **Storage** (`SpeakerProfileStore.kt`): `{id, name, embedding, createdAtMs, lastSeenAtMs}`
  records, in `context.noBackupFilesDir` (excluded from `adb backup`/Auto Backup by the platform
  itself, not just an XML rule) as a single `EncryptedFile` (AES256-GCM under a Keystore
  `MasterKey`, hardware-backed on this app's 2023+ device-tier floor) — satisfies the owner's
  "hard to extract with standard tools, no root" requirement: the ciphertext alone, even pulled
  off a rooted device, isn't decryptable without also compromising the device's secure hardware.
  `androidx.security:security-crypto` marks `MasterKey`/`EncryptedFile` `@Deprecated` as of 1.1.0
  (Google stopped actively maintaining the wrapper) without a like-for-like replacement artifact;
  kept anyway since it's still cryptographically sound and not removed — see the code comment for
  when to revisit.
- **Retention**: capped at `SpeakerProfileStore.MAX_PROFILES = 8` ("enough to accommodate a
  friends group," per the owner — a larger cap is explicitly left for a not-yet-built commercial
  tier, no tiering infrastructure added now) and swept once per app launch
  (`MainActivity.onCreate` → `sweepExpired()`) for anything not seen in `RETENTION_MS` (5 days),
  so a profile survives consecutive daily use (a classroom, a family dinner table) but doesn't
  linger forever unused. `AudioCaptureService` seeds `OnlineClusterer` from stored profiles at
  session start (`OnlineClusterer.seed`/`currentCentroids`, most-recently-seen first so a
  truncation — more stored profiles than the session's speaker cap — drops the *least*-recently-
  seen ones) and calls `markSeen` for any seeded slot that actually got real speech, resetting that
  profile's 5-day clock.
- **Settings**: a "Remembered speakers" section (count + `MAX_PROFILES`) and a "Wipe remembered
  speakers" button (confirmation dialog, then unconditional immediate delete) — `dialog_settings.xml`.
- **Privacy guarantee, rewritten not relaxed**: `CLAUDE.md`/§5 now say no *audio* is ever
  persisted, full stop, and a speaker's voice embedding is persisted *only* through this one
  explicit, consent-gated path — see `CLAUDE.md` for the exact current wording.
  `PrivacyStorageAuditTest` is unchanged and still valid exactly as originally scoped: it only
  exercises the ordinary VAD→embedding→clustering→aggregation pipeline, which never calls
  `SpeakerProfileStore` on its own, so "no new files" still holds for every session that doesn't
  explicitly remember someone. `SpeakerProfileStoreTest` (new, instrumented) is the positive-path
  test for the one deliberate exception: saving writes exactly one file, under the right directory,
  and the raw bytes don't contain the plaintext name; plus cap enforcement, retention sweeping, and
  wipe.

**Not verified this pass**: the actual on-device remember/forget tap-through with a live speaker
row — same limitation §11.1 already noted (the emulator has no mic, so no live rows ever appear
there to tap), not newly introduced by this feature. Worth checking in the next real live session
alongside §11.1's own still-open manual check.

**Real bug found via that exact on-device check, fixed same day**: the owner tried the physical-
device build and reported that after "Wipe remembered speakers" (Settings), a previously-
remembered speaker's *name* was still showing — "looks like wiping didn't work, which gives a bad
impression." The wipe itself was working correctly (`profileStore.wipeAll()` really did delete the
encrypted file); the bug was that `MainActivity`'s own bookkeeping never reflected it:
`speakerProfileIdsBySlot` (which slot is remembered, drives the fingerprint button's Remember/
Forget label) wasn't cleared by the Settings wipe, and neither the Settings wipe nor the
per-speaker "Forget this speaker" action ever cleared the typed display name (`speakerNames`) that
had been attached to that slot — so a forgotten/wiped speaker's name kept showing with nothing
visibly different, exactly the "did this actually do anything?" impression the owner flagged.
Fixed in both places: Settings' wipe handler now also clears `speakerNames` for every slot that
was in `speakerProfileIdsBySlot` (then clears that map) and re-renders the visible list;
`showRenameSpeakerDialog`'s Forget-confirm handler now also clears that one slot's name (map entry
*and* the still-open dialog's text field, so its own "Save" button can't silently re-commit the
just-cleared name) and re-renders. A forgotten/wiped speaker's card now reverts to the generic
"Speaker N" label, matching what "forget"/"wipe" should visibly mean. Verified: `assembleDebug`,
`testDebugUnitTest`, and all 14 instrumented tests still pass; the interactive remember → wipe →
"name reverts" sequence itself still needs the live-mic on-device check noted above, same as the
rest of §11.1/§11.2's interactive flows.

## 12. AGP/Kotlin/Gradle version bump + APK size mitigation (done 2026-09-04)

The Phase 0 deferral above is resolved. Versions confirmed against primary sources (Android
Developers' own release notes, JetBrains' own GitHub releases, Gradle's own release notes) at the
time of the bump, not copied blind from any secondary reference:

| Component | Before | After |
|---|---|---|
| AGP | 8.3.0 | **9.3.0** |
| Kotlin | 1.9.0 | **2.4.10** |
| Gradle wrapper | 8.4 | **9.7.1** |
| compileSdk | 34 | **37** |
| targetSdk | 34 | **36** |
| minSdk | 29 | **29 (unchanged — out of scope for this bump, a separate product decision)** |
| Java/Kotlin target | 1.8 | **21** |

### What broke, and what actually fixed it
- **AGP 9 has built-in Kotlin support and no longer accepts the separate
  `org.jetbrains.kotlin.android` plugin at all** — applying it now fails the build outright with
  an explicit error naming the fix. Removed the plugin from `app/build.gradle.kts` and its
  `settings.gradle.kts`/root `build.gradle.kts` counterpart entirely; pinned the Kotlin *version*
  (still 2.4.10, since built-in Kotlin otherwise defaults to bundled KGP 2.2.10) via a
  `buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:...") } }`
  block in the root `build.gradle.kts` instead — `gradle/libs.versions.toml`'s `kotlin` entry
  stays the single source of truth for the version even though the plugin itself is gone.
- The old `android { kotlinOptions { jvmTarget = "1.8" } }` block doesn't exist in the built-in-
  Kotlin world either. Rather than chase the new (and, in two different official-doc fetches
  during this work, inconsistently described) `kotlin { ... }` DSL, removed it entirely: with
  built-in Kotlin, `jvmTarget` defaults from `android.compileOptions.targetCompatibility`, which
  is already set to 21 — simpler and one fewer thing to keep in sync.
- **This machine's `java-17-openjdk-amd64` and `java-21-openjdk-amd64` installations are
  JRE-only** (no `javac` — confirmed via direct `ls`/`-version` checks), which newer Gradle
  validates eagerly enough to fail task configuration outright (`does not provide the required
  capabilities: [JAVA_COMPILER]`), where old Gradle 8.4 tolerated it. Built with
  `JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64` instead (confirmed a full JDK) — compiles cleanly
  targeting bytecode level 21 as configured; running the build on a newer JDK than the app targets
  is normal and expected.
- Deleted an unused `import org.jetbrains.kotlin.gradle.internal.Kapt3GradleSubplugin.Companion.isKaptVerbose`
  leftover from the original template (this project never uses kapt) — a stale reference into an
  explicitly *internal* Kotlin Gradle Plugin API, exactly the kind of thing that silently breaks
  across a major version bump; removing it preemptively rather than waiting to find out.
- **Not touched**: the JitPack `android-vad` pin at v2.0.6 (not the newer v2.0.10) stays as-is.
  The *original* reason for that pin — v2.0.10 was compiled with Kotlin 2.2.0, incompatible with
  this project's then-Kotlin-1.9.0 compiler — no longer applies now that Kotlin is 2.4.10 (newer
  than 2.2.0). Deliberately not revisited in the same pass as this already-risky tooling bump, to
  avoid re-validating VAD behavior parity (`VadSileroParityTest`) against a different upstream
  release at the same time as everything else changed. Upgrading it is now unblocked whenever
  wanted, just not bundled into this change.
- The vendored sherpa-onnx Kotlin source files (`Speaker.kt`, `SpeakerEmbeddingExtractorConfig.kt`,
  `OnlineStream.kt`) compiled without any changes needed under Kotlin 2.4.10.

### Verified
`assembleDebug`, `assembleRelease`, `testDebugUnitTest`, `assembleDebugAndroidTest`, and
`bundleRelease` all succeed. 14/14 unit tests pass. All 5 instrumented tests
(`MainActivityUiTest`, `VadSileroParityTest`, `PrivacyStorageAuditTest`) pass on the emulator —
this specifically exercises the real ONNX Runtime/sherpa-onnx native library loading path under
the new toolchain, the area with the most bump-related risk. The icon and settings dialog were
also re-confirmed on the physical Pixel 10 Pro on this same build (see §10.3's verification note).
**Also confirmed the same day, once the phone was in hand again**: a full live capture session on
the physical device itself — tapped Start, `dumpsys activity services` showed
`startForegroundCount=1` (the foreground service actually started, not just bound), and logcat
showed both `libonnxruntime4j_jni.so` and `libsherpa-onnx-jni.so` loading successfully with
`SpeakerEmbeddingExtractor_newFromAsset` initializing the TitaNet model config — the real,
complete native-library path exercised end-to-end, not just via the emulator's instrumented
tests. No crash after running; tapped Stop and the service count went back to 0 cleanly.

### APK size mitigation — the real numbers
Two independent, concrete improvements, not just "should be smaller":
1. **`packaging { jniLibs { useLegacyPackaging = false } }`** added (the HOW-TO-ANDROID-ONNX.md §2
   item flagged in the old §10.4/now-renumbered backlog) — native libraries now stored uncompressed
   and page-aligned in the APK so the OS can `mmap` them directly instead of extracting them to
   disk on first install.
2. **Debug APK dropped from ~207MB to 172MB** (`du -h app/build/outputs/apk/debug/app-debug.apk`)
   from the packaging change plus AGP 9's own packaging improvements — before any deliberate
   splitting.
3. **The real fix for Play Store users specifically is the Android App Bundle**, which this app
   can now produce (`./gradlew bundleRelease` → `app/build/outputs/bundle/release/app-release.aab`,
   88MB). Inspecting the `.aab`'s actual internal per-ABI native-library entries directly
   (`unzip -l`) rather than estimating: the four bundled ABIs' native libraries alone total
   ~122MB (`arm64-v8a` 39.0MB + `armeabi-v7a` 26.8MB + `x86` 17.8MB + `x86_64` 44.6MB), but Google
   Play's Dynamic Delivery serves only the one ABI slice a real device needs — an `arm64-v8a`
   phone (the overwhelming majority of real Android hardware today) downloads roughly **39MB of
   native libraries instead of ~122MB**, a ~3x reduction, without any manual `splits{}}` Gradle
   config — App Bundles handle this automatically once uploaded to Play. (Side confirmation while
   inspecting this: the `.aab`'s `x86` split genuinely has no `libsherpa-onnx-jni.so` entry,
   matching the documented, deliberate exclusion of that one ABI from the sherpa-onnx vendoring —
   see `app/THIRD_PARTY_PROVENANCE.md`.)
4. **Not done**: an actual per-device split APK was not generated to measure a fully realistic
   total download size (base + one ABI split + resources) — the standalone `bundletool` CLI jar
   wasn't available in a runnable form in this environment (only AGP's internal, non-executable
   Maven artifact copies were cached locally) and installing one wasn't worth the time for this
   pass. The native-library math above is the dominant cost and a solid proxy, but not the exact
   final number a Play Store listing would show.

### New, unrelated finding surfaced while re-verifying on-device: 16KB page-size non-compliance
While confirming the app icon on the physical Pixel 10 Pro (2026-09-04), a real system
"Android App Compatibility" warning appeared naming exactly the vendored native libraries as
**not compatible with 16KB memory page size devices**:
```
lib/arm64-v8a/libsherpa-onnx-jni.so : Unbekannter Fehler
lib/arm64-v8a/libonnxruntime.so : LOAD-Segment stimmt nicht überein
lib/arm64-v8a/libonnxruntime4j_jni.so : LOAD-Segment stimmt nicht überein
```
This is a real, current Google Play requirement (16KB page-size support became mandatory for new
app submissions/updates targeting recent API levels in late 2025) and a genuinely serious risk
for this app's stated goal of public Play Store distribution (§9 decision 4) — not a cosmetic
warning. `useLegacyPackaging = false` (above) makes *this app's own* packaging 16KB-aligned, but
does **not** fix the underlying problem: the vendored prebuilt `.so` files themselves
(`onnxruntime-android`'s Java dependency, and the separately-vendored sherpa-onnx static-link
release, see `app/THIRD_PARTY_PROVENANCE.md`) were compiled upstream with an older NDK that
doesn't 16KB-align their ELF LOAD segments. Fixing this needs either: newer upstream releases of
`onnxruntime-android` and sherpa-onnx's Android build that are themselves 16KB-aligned (check
their release notes/issue trackers first — likely the lowest-effort real fix, if available), or a
local rebuild of both from source with a current NDK (much higher effort, especially for
sherpa-onnx's static-link variant this project already had to work around a packaging bug in
once, see the "libonnxruntime.so native library collision" note in earlier project history).
**Not fixed in this pass** — recorded here as a newly-discovered, concrete blocker for actual Play
Store submission, separate from (and more urgent than) the general APK-size work above.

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
adb shell dumpsys batterystats com.example.laberampel > batterystats.txt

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

### 14.2 Release keystore + Play Console — most prep done 2026-09-04, keystore still blocked
**Keystore**: still not generated. `app/keystore.properties.example` has the exact `keytool`
command ready. This pass's own attempt to generate it (when the owner explicitly asked for full
alpha-launch prep, which is exactly the "in-the-moment ask" this section originally said should
gate it) was **refused by the harness's own permission classifier**, not a judgment call made here
— generating a signing credential is flagged for a stop-and-explain regardless of instruction.
Genuinely needs the owner to either run the documented `keytool` command themselves, or grant
explicit permission for it to be run on their behalf.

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

## 15. Pre-publication audit and licensing (2026-09-04)

Prompted by a concrete near-term goal, sharing the APK with friends via a public repository
(easier than Play Console for a fast first cut) — which meant the repo audit and licensing
questions §14.2 deferred to "before actually going public" needed answering now, not later.

**Repo audit**: full history (32 commits) scanned for secrets/credentials — clean. Licensing on
every vendored binary (TitaNet, AMI corpus test fixture, Silero VAD model, sherpa-onnx, ONNX
Runtime) already checked out compatible with public/commercial redistribution, with proper
attribution already documented (`app/THIRD_PARTY_PROVENANCE.md`, `research/models/PROVENANCE*.md`,
`research/data/ami/PROVENANCE.md`) — this project's existing "don't commit large binaries, commit
provenance + checksums + fetch scripts instead" discipline (already in place before this pass)
meant there was nothing risky sitting in git to begin with. Two real gaps found and fixed:
`android-ci.yml` never called `app/scripts/fetch_vendored_deps.sh`, so a fresh CI checkout would
silently produce a build lacking embedding extraction; and the AMI-derived test fixture's CC BY
4.0 attribution only lived as an indirect doc pointer, not next to the binary itself — now has its
own `diarization_accuracy_fixture_ATTRIBUTION.md` beside it.

**License: MIT (owner's choice, 2026-09-04)**. `LICENSE` (repo root) covers Laberampel's own
source; vendored third-party components keep their own original licenses (unchanged, already
documented) — the MIT choice doesn't relicense anything not already owned by this project.

**In-app "Open source licenses" screen (owner's choice, 2026-09-04)**: several of the vendored
components' licenses (Apache-2.0 in particular) expect attribution notices to travel with
*distributed copies* of the software, not just be discoverable in the source repo — a real gap for
an app that's about to actually be handed to people, not just published as source. Added
`OpenSourceLicensesActivity`, reached via Settings → "Open source licenses", displaying
`app/src/main/assets/open_source_notices.txt` (per-component copyright/source lines grouped by
license, followed by the verbatim full text of each license actually used — MIT and Apache-2.0 in
full, CC BY 4.0 linked rather than reproduced, per that license's own convention). The Apache-2.0
text was fetched directly from `www.apache.org/licenses/LICENSE-2.0.txt` rather than reproduced
from memory, specifically to avoid subtle inaccuracies in a legal document. Deliberately excludes
the AMI Corpus test fixture and Paparazzi: neither ships in this app's own APK (AMI audio is
androidTest-only; Paparazzi is a JVM test-only dependency), so neither belongs on a notices screen
shown to people running the actual app — a notices screen should list what's actually distributed,
not everything the repository happens to touch.

Found and fixed one on-device rendering bug while verifying this screen: without matching
`MainActivity`'s `enableEdgeToEdge()` + window-insets-padding pattern, the new Activity's toolbar
rendered underneath (not below) the status bar on targetSdk 36 (which forces edge-to-edge) — and
separately, calling `setSupportActionBar()` silently overrode the toolbar's own XML title with the
app's default label ("Laberampel" instead of "Open source licenses") until set explicitly in code
after the call. Both confirmed fixed via real on-device screenshots (emulator, API 36), not just
code review.

**Verified**: `assembleDebug`, `testDebugUnitTest` (25/25, including `verifyPaparazziDebug`), and
all 14 instrumented tests pass. Real on-device check: Settings → "Open source licenses" opens,
renders correctly (correct title, no status-bar overlap), and the system back button returns
cleanly to `MainActivity`.

**Still not done**: actually making the repository public, or pushing anywhere — that's a real
publish action, held for the owner's explicit go-ahead, separate from this audit/prep pass.

## 16. Repository made public, first alpha release (2026-09-04)

The owner created `https://github.com/konradvoelkel/laberampel` and gave the go-ahead to push.
**Correction, same session**: initially assumed public because `git ls-remote` succeeded — that
was misleading, since it used the locally-authenticated `gh`/git credentials transparently rather
than proving anonymous access. Checked properly via `gh api repos/.../laberampel --jq '.private'`:
the repo is actually **private**. Asked the owner explicitly whether to flip it public now that
this was caught — owner chose to **keep it private for now**. So: pushed and released, but not
actually visible to friends yet without the owner either adding them as collaborators or later
choosing to make the repo public themselves (or asking this session to).
Local history pushed to `origin main`; GitHub had already auto-created one commit (a template MIT
`LICENSE`, from the repo-creation flow) — merged with `--allow-unrelated-histories` rather than
force-pushed over, keeping our own `LICENSE` (correct name spelling, the third-party-notices
paragraph) as the resolution rather than discarding either side blindly.

**First real CI run ever (the workflow existed since Phase 0 but had no remote to trigger on until
now) found two genuine, previously-latent bugs**, fixed same day:
- `sdkmanager` isn't on `PATH` by default on the `ubuntu-latest` runner image on its own — needed
  `android-actions/setup-android@v3` to set up `cmdline-tools`/`ANDROID_HOME` properly instead of
  assuming a preinstalled path.
- `platforms;android-37` isn't a real `sdkmanager` package name for compileSdk 37 — the actual
  package is `platforms;android-37.0` (confirmed against a local SDK install listing). Easy to
  miss locally since Android Studio/AGP resolve the platform directory by API level regardless of
  this CLI naming quirk, so the wrong package name only surfaced once `sdkmanager` was actually
  invoked directly, which nothing had done end-to-end before this pass.

**First alpha release published**: `v0.1.0-alpha`, a debug-signed APK (Play Store signing/keystore
work is unrelated and still not started — a debug build needs no release keystore), with release
notes covering what's in the build, install steps, and known alpha-stage limits. Not signed for
Play distribution; friends sideload it directly, matching the actual stated goal (fast sharing,
not a Play Console submission) rather than blocking on the still-outstanding keystore/Play Console
items in §14.2.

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
/data/data/com.example.laberampel/no_backup/profiling/` on the device used for a field test is the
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

## 22. Testing-data calibration plan -- prepared, not run (2026-09-05)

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

Nothing above was executed. Running step 1 (network + disk cost) and step 3 (needs real people)
both need the owner's own go-ahead; step 2 can be run any time against the current pilot without
that, whenever picking this back up.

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
