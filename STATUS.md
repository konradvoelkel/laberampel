# Laberampel — Project Status

_Last reviewed: 2026-09-03. This file documents where the project actually stands, based on the code in this repository — not on what's planned or discussed elsewhere. See `DEVELOPMENT_PLAN.md` for where it's headed._

> **Update, same day (second pass, with real SDK + shell access):** the two code issues flagged
> below under "Notable issues" (incomplete permission flow, leak-prone recording thread) were fixed
> as Phase 0 work in a prior session — see `DEVELOPMENT_PLAN.md` §4 Phase 0. Since then: `git init`
> has been run and the working tree committed (two commits: initial baseline, then moving
> `android-ci.yml` from `ci/` to `.github/workflows/`). The build has been verified for the first
> time — `./gradlew testDebugUnitTest assembleDebug` succeeds — but only under JDK 17
> (`/usr/lib/jvm/java-1.17.0-openjdk-amd64`); the system default JDK on this machine is 25, which
> Gradle 8.4/AGP 8.3.0 cannot run under (`JAVA_HOME` must be set explicitly, or an Android
> Studio–managed JBR used, until the Gradle/AGP version bump below happens). The rest of this
> document otherwise still describes the pre-Phase-0 state accurately: still a one-shot 5-second
> loudness probe, still no diarization.

> **Update, same day (third pass):** Phase 1 of `DEVELOPMENT_PLAN.md` §4 is now implemented — see
> `AudioCaptureService.kt` (foreground service, bounded `AudioRingBuffer`, live speech/silence
> state via a placeholder RMS energy gate) and the updated `MainActivity.kt` (start/stop session
> UI, rebinds on restart to reflect real service state). Build and unit tests pass under JDK 17;
> **not yet run on a device or emulator** — none was available in that session, so this needs a
> real on-device check before Phase 1 is considered done. The "What exists" / "Notable issues"
> sections below describe the pre-Phase-1 one-shot recorder and no longer reflect the code — see
> `DEVELOPMENT_PLAN.md` §4 Phase 1 for current state, including what's still a placeholder (the
> energy gate stands in for a real VAD library, a deliberately deferred decision).

> **Update, same day (fourth pass):** the RMS energy-heuristic placeholder mentioned just above has
> been replaced with real Silero VAD (`com.github.gkonovalov.android-vad:silero`, via JitPack,
> pinned to v2.0.6 for Kotlin-metadata compatibility with this project's Kotlin 1.9.0 — see
> `DEVELOPMENT_PLAN.md` §4 Phase 1 for why that specific version). Capture is now 16kHz (was
> 44.1kHz) to match what Silero VAD requires. Build and unit tests still pass under JDK 17; still
> not run on a device. Debug APK is now ~72MB (mostly unstripped `onnxruntime-android` native libs
> for all 4 ABIs) — expected to shrink a lot in a proper release build, not yet configured.

> **Update, same day (fifth pass):** actually ran on-device — a Pixel 9 Pro XL emulator (API 36)
> was already running via `adb` in this environment, so no AVD setup was needed. Installed the
> debug APK and drove it through `adb`/`uiautomator`: launches cleanly, foreground service starts
> with the correct notification, the Silero ONNX model loads and runs, the UI live-updates to
> "Listening — silence" end-to-end, survives ~10s backgrounded, Stop cleanly tears everything down.
> No crashes anywhere in this run. **Still not verified**: real speech detection (emulator has no
> live audio routed to its virtual mic — only the silence branch was exercised), the full 10+
> minute session duration (only ~20s tested), and the zero-disk-writes privacy claim (no audit run
> yet — see `DEVELOPMENT_PLAN.md` §5). See §4 Phase 1 there for full detail.

## Goal (from project brief)

An Android app (Kotlin) that records audio and processes it **locally, in real time**, to distinguish speakers and track their speaking time — without permanently storing any audio or transcript. Intended for debate moderators or families ("who talked how much"), inspired by "Lärmampel" (noise-light) devices. On-device processing speed is a known open question, so multiple technical approaches need to be evaluated.

## Bottom line

This is a bare Android Studio "Empty Views Activity" template with one button wired to a 5-second loudness test. **None of the core functionality exists yet**: no speaker diarization, no voice activity detection, no per-speaker timing, no UI beyond a single record button, and no evaluation of processing approaches. There is also no version control — the `.gitignore` is present but no `.git` directory exists, so nothing is currently tracked or backed up by git. Nothing in the project has been touched since **18 March 2024** — every file's modification time is from that one day, meaning the project has sat untouched for roughly two and a half years.

## What exists

**Single Kotlin file**: `app/src/main/java/com/example/laberampel/MainActivity.kt` (82 lines). Everything else is unmodified Android Studio boilerplate (default test stubs, default launcher icons, default theme).

`MainActivity` does the following, and nothing else:

- Shows one round `MaterialButton` (label "Losi los", likely a typo for "Los geht's") centered on the screen.
- On tap, requests `RECORD_AUDIO` permission if not already granted — but the permission-request callback (`onRequestPermissionsResult`) is never implemented, so if permission is denied or not yet granted, tapping the button does nothing until the user grants it and taps again.
- If permission is already granted, opens an `AudioRecord` (44.1 kHz, mono, 16-bit PCM) and spawns a background `Thread` that reads audio for a **hardcoded 5 seconds**, logging an RMS-based loudness value (`10 * log10(mean(sample²))`) to Logcat roughly once per buffer.
- Stops and releases the recorder after 5 seconds. No UI feedback during or after recording — results only go to Logcat.

That's the entire feature set: a one-shot, timed loudness logger. There is no speaker distinction, no continuous recording/session concept, no persistence-free processing pipeline, and no display of results in the app itself.

## What's missing relative to the goal

- **Speaker diarization / voice distinction** — nothing implemented, no approach chosen yet (no clustering, no embeddings, no pitch/formant-based heuristic, nothing).
- **Voice activity detection (VAD)** — none; the loudness calculation is a crude proxy at best and isn't used to gate anything.
- **Per-speaker speaking-time tracking and any equality/fairness feedback (the actual point of the app)** — not started.
- **Continuous real-time operation** — current recording is a fixed 5-second one-shot on a raw background `Thread`, not a session-based or foreground-service architecture suitable for an ongoing debate/conversation.
- **On-device ML/DSP tooling** — no libraries for this are in `gradle/libs.versions.toml` (no TensorFlow Lite, ONNX Runtime, WebRTC VAD, etc.). Dependencies are still just the default template set (core-ktx, appcompat, material, constraintlayout, activity, junit/espresso for tests).
- **Evaluation of different processing approaches** — the project brief flags this as necessary (to confirm on-device performance is fast enough); no evaluation, benchmark, or even a candidate list exists in the repo.
- **UI for results** — no screen or view shows speaking-time proportions; only Logcat output.
- **Privacy guarantee in code** — "no permanent storage of audio/transcript" is a stated requirement but isn't yet an explicit design decision anywhere in code (there's simply no storage of any kind yet, so the constraint is trivially met only because nothing persists anything at all).

## Notable issues in the existing code (if reused going forward)

- `MediaRecorder.AudioSource.MIC` is used rather than `VOICE_RECOGNITION` or `UNPROCESSED`; the latter two typically disable AGC/noise suppression, which matters for consistent loudness/diarization features.
- Recording runs on a raw `Thread` rather than a coroutine, `HandlerThread`, or (for anything longer-running) a foreground `Service` — won't survive activity lifecycle changes or backgrounding.
- The 5-second duration is hardcoded; there's no start/stop control from the UI.
- Permission flow is incomplete (no `onRequestPermissionsResult` / Activity Result API handling).
- Build config uses Java 8 source/target compatibility and Kotlin 1.9.0 / AGP 8.3.0 / compileSdk 34 — all workable but worth revisiting for currency once real work resumes, since two-plus years have passed.

## Project hygiene

- **Git repository now initialized** (was not, for the ~2.5 years the project sat untouched). Two
  commits so far: the initial baseline import, and moving `android-ci.yml` into
  `.github/workflows/`. No remote configured yet.
- No README, no design notes beyond `DEVELOPMENT_PLAN.md`, and no reference to "prior work" on
  diarization/VAD approaches anywhere in this folder — if that research exists, it's stored
  somewhere outside this project directory.
- `local.properties` (machine-specific SDK path) is present and correctly untracked-by-convention.
- CI workflow lives at `.github/workflows/android-ci.yml` and targets JDK 17 — matches what's
  actually needed to build (see above).

## Suggested next steps

1. ~~Initialize git~~ — done.
2. **Decide the AGP/Kotlin/compileSdk version bump** (pinned to AGP 8.3.0 / Kotlin 1.9.0 /
   compileSdk 34 since March 2024) — via Android Studio's AGP Upgrade Assistant, now that the build
   is verifiable. Not yet done.
3. **Decide and document the diarization/VAD approach(es) to evaluate** — this is explicitly called out as an open question in the project brief and nothing has been chosen or benchmarked yet. Candidates worth comparing for on-device speed: energy/pitch-based heuristics, WebRTC VAD + simple speaker clustering (e.g. MFCC + online clustering), vs. a lightweight on-device embedding model (e.g. TFLite speaker-embedding net) with cosine-distance clustering.
4. **Replace the one-shot 5-second recorder** with a continuous, lifecycle-safe recording pipeline (foreground service or coroutine-based), with explicit start/stop and a running session concept.
5. **Add a results UI** — even a minimal per-speaker time bar — since currently nothing is visible to the user besides the record button.
