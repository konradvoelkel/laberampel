# How to Run On-Device ML on Android — Learnings from AutoKorrektur

Distilled from a shipped-to-release-candidate Android app doing real-time on-device computer
vision (YOLOv11-seg on TFLite + MI-GAN on ONNX Runtime, plus OpenCV for image ops). Written for a
developer refactoring a *different* Android app built around audio rather than images — most of
what follows is runtime-integration and testing discipline that doesn't care what the tensors
represent. Where something is genuinely vision-specific, it's called out, with the audio
equivalent named explicitly.

Versions below are what this project has pinned as of **2026-09**, verified directly from its
`gradle/libs.versions.toml` and `build.gradle.kts` — not a "these are the latest" claim. Check for
newer patch releases before adopting verbatim; do treat the *relative* choices (e.g. "why ONNX
Runtime and not just TFLite everywhere") as the actually load-bearing advice.

---

## 1. Exact version pins

| Component | Version | Notes |
|---|---|---|
| Android Gradle Plugin (AGP) | **9.3.2** | |
| Kotlin | **2.4.10** | |
| Gradle wrapper | **9.7.0** | |
| JVM / Kotlin toolchain | **21** | `kotlin { jvmToolchain(21) }` — see §2 |
| `compileSdk` / `targetSdk` / `minSdk` | **37 / 36 / 29** | minSdk 29 = Android 10; picked deliberately, see §3 |
| detekt | 1.23.8 | static analysis |
| ONNX Runtime | `com.microsoft.onnxruntime:onnxruntime-android:1.22.0` | |
| TensorFlow Lite | `org.tensorflow:tensorflow-lite:2.17.0` | core runtime only — no `tensorflow-lite-support`/task library, output parsing is hand-rolled |
| OpenCV | `org.opencv:opencv:5.0.0.1` | the official Maven artifact — see §2 for why this matters |
| OkHttp / MockWebServer | 5.4.0 | |
| WorkManager | 2.11.2 | + `work-testing` for instrumented tests |
| CameraX | 1.6.1 | vision-specific, skip for an audio app |
| JUnit4 / androidx.test.ext:junit | 4.13.2 / 1.3.0 | |
| Espresso (core + intents) | 3.7.0 | |
| Test Orchestrator | 1.5.0 | isolates each instrumented test in its own process — worth having regardless of domain |
| MockK / mockk-android | 1.14.11 | |
| kotlinx-coroutines-test | 1.8.0 | pinned as a bare version, not `version.ref` — a minor version-catalog inconsistency worth not copying |

All dependency versions live in a single `gradle/libs.versions.toml` version catalog, referenced
from `build.gradle.kts` as `libs.xxx` / `libs.plugins.xxx`. If the audio app still declares
versions inline per-module, migrating to a catalog first makes every other change in this doc
easier to review and to bump later.

---

## 2. Gradle/AGP setup gotchas

- **`packaging { jniLibs { useLegacyPackaging = false } }`** — this is the single easiest thing to
  miss when an app bundles native `.so` libraries (which ONNX Runtime, TFLite, and OpenCV all do).
  Modern packaging keeps native libraries **uncompressed** in the APK so the OS can `mmap` them
  directly instead of extracting them to disk on first launch. Skipping this doesn't break the
  build — it just makes cold start slower and inflates on-disk footprint after install. Set it
  explicitly; don't rely on the AGP default matching what you want.
- **Use the runtime's official Maven artifact, not a manually-unzipped SDK.** This project uses
  `org.opencv:opencv:5.0.0.1` as a normal Maven dependency. Older OpenCV-on-Android tutorials still
  tell you to unzip an SDK into your project as a source module — if the audio app (or any
  dependency you're touching) still does that, migrating to the Maven artifact is a real
  simplification: no vendored native libs to track in git, versioning through the same catalog as
  everything else, no manual AAR wiring.
- **Signing config, gated on file existence, not on build type:**
  ```kotlin
  val keystorePropertiesFile = rootProject.file("keystore.properties")
  val hasReleaseKeystore = keystorePropertiesFile.exists()
  signingConfigs {
      if (hasReleaseKeystore) {
          create("release") {
              val properties = Properties()
              keystorePropertiesFile.inputStream().use { properties.load(it) }
              storeFile = rootProject.file(properties.getProperty("storeFile"))
              storePassword = properties.getProperty("storePassword")
              keyAlias = properties.getProperty("keyAlias")
              keyPassword = properties.getProperty("keyPassword")
          }
      }
  }
  // buildTypes { release { signingConfig = if (hasReleaseKeystore) signingConfigs["release"] else signingConfigs["debug"] } }
  ```
  Lets every contributor (and CI, without secrets) build a release-configured APK signed with the
  debug key when no keystore is present, and automatically pick up the real one the moment
  `keystore.properties` exists locally. Make sure `keystore.properties` and `*.keystore`/`*.jks`
  are in `.gitignore` — this is exactly the kind of file that gets committed by accident the first
  time someone follows a keytool tutorial.
- **`versionCode`/`versionName` derived from git, not hand-maintained:**
  ```kotlin
  val gitCommitCountProvider = providers.exec {
      commandLine("git", "rev-list", "--count", "HEAD")
      isIgnoreExitValue = true
  }.standardOutput.asText.map { it.trim().toIntOrNull() ?: 170 }
  val gitVersionNameProvider = providers.exec {
      commandLine("git", "describe", "--tags", "--always")
      isIgnoreExitValue = true
  }.standardOutput.asText.map { it.trim().ifEmpty { "1.0.0" } }
  ```
  Removes an entire category of "forgot to bump the version" release bugs. The catch: `git
  describe` only produces a clean name if the commit you're building is actually tagged — an
  untagged build silently falls back to something like `v1.0.0-190-gabc1234`. Tag your release
  commits.
- **A handful of bleeding-edge `gradle.properties` flags this project has already turned on**:
  `org.gradle.configuration-cache=true`, `android.nonTransitiveRClass=true`,
  `android.enableJetifier=false`, `android.r8.strictFullModeForKeepRules=false`,
  `android.builtInKotlin=true`, `android.newDsl=true`. The last two in particular are recent
  AGP/Kotlin-integration changes — verify their current semantics against the AGP release notes
  for whatever AGP version the audio app is actually on before copying them; they're included here
  as "these exist and this project runs with them," not as a blanket recommendation.

---

## 3. ONNX Runtime / TFLite integration lessons

### 3.1 Write down your tensor contract before you write inference code
The single most common bug class in on-device ML integration isn't the model — it's getting
confused about the exact shape of the data crossing the JNI boundary. This project's
`ARCHITECTURE.md` nails this down in one table so nobody has to reverse-engineer it from code:

| Stage | Value/shape convention |
|---|---|
| YOLO raw segmentation mask | `255` = detected object, `0` = background |
| Mask assembler (post-inversion) | `0` = hole to inpaint, `255` = preserve — **flips polarity, deliberately** |
| ONNX inpainting model input `mask` | `1×1×512×512 UINT8`, NCHW, `0` = hole |
| ONNX inpainting model input `image` | `1×3×512×512 UINT8`, NCHW, `[0,255]` |
| TFLite detector input | `1×640×640×3 Float32`, NHWC, `[0.0,1.0]` |

Two different models in the same pipeline use two different layouts (NCHW vs NHWC) and two
different value ranges — and the mask polarity is *deliberately inverted* partway through the
pipeline. None of that is discoverable by reading either model's documentation; it only exists
because someone wrote it down. **Do the audio equivalent before you touch inference code**: for
every model in the pipeline, write down sample rate, channel count (mono/stereo, and if stereo,
interleaved or planar), dtype (`Float32` vs `Int16` PCM), value range (`[-1,1]` vs raw
`Int16` range), frame/window length, and hop size — in one table, in one doc, before anyone writes
a `ByteBuffer.allocateDirect(...)` call. This is the #1 thing worth stealing regardless of domain.

### 3.2 Two ML runtimes in one app is viable, but it's a real cost — don't do it by accident
This app runs TFLite for detection and ONNX Runtime for inpainting, because each model was
delivered in that format. That's a legitimate reason, but it's worth being honest about the bill:
two sets of native `.so` libraries bundled per ABI, two different Java APIs' error-handling and
threading models to reason about, two hardware-delegate compatibility stories to test (see §3.3),
and two runtimes' worth of ProGuard keep rules (§3.4). If the audio app's models could plausibly
all run on ONNX Runtime (it supports a very wide range of exported model formats now), consolidate
onto one runtime unless you have a concrete reason not to — every one of the problems in this
section gets easier with one runtime instead of two.

### 3.3 Hardware delegate fallback is not optional, and emulators lie to you about it
NNAPI (or any hardware delegate) support varies by OEM, SoC, and driver version in ways no
emulator will ever show you — x86_64 emulators software-emulate NNAPI, so "it works in the
emulator" tells you nothing about whether a real device's driver will reject the delegate at
`Interpreter`/`OrtSession` construction time. Build an explicit fallback layer (`Model
AssetProvider`-style: try the accelerated path, catch delegate construction failure, fall back to
a CPU-safe execution provider or a different-precision model variant) and test it **on real
hardware**, not just in CI. For audio specifically: the same applies to any NNAPI/GPU delegate use
for a streaming audio model — verify the fallback under real-time latency constraints on a real
low/mid-range device, not just a flagship test phone, since audio glitching from a slow fallback
path is much more immediately perceptible to a user than a few extra hundred milliseconds on a
photo.

### 3.4 ProGuard/R8 keep rules — copy this, trim the vision-specific parts
Release-build-only crashes (`NoClassDefFoundError`, `UnsatisfiedLinkError`) from an ML runtime
whose classes got stripped by R8 are a classic "works in debug, breaks in release" trap. This
project's actual rules:
```proguard
# ONNX Runtime
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# TensorFlow Lite
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**

# OpenCV (drop this block if the audio app doesn't use it)
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# WorkManager workers are instantiated via reflection — keep their constructors
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep line numbers so release-build crash reports are still readable
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
```
Test this by actually running the release build type through your instrumented suite at least
once per model runtime you add or upgrade — a keep-rule regression is invisible until release.

### 3.5 Native/JNI memory lifecycle — the rules, not just the intent
Three concrete disciplines this project's `ARCHITECTURE.md` calls out explicitly, because "be
careful with native memory" isn't actionable on its own:
1. **Every native buffer/session object gets a `try/finally` or is tracked in a release-list.**
   For OpenCV that's `Mat.release()`; for an audio pipeline it's your native `AudioRecord`/
   `AudioTrack` buffers, any native resampler/session handle, and — critically — your ONNX
   `OrtSession`/`OrtValue` tensors, which hold native memory that a GC won't reliably reclaim
   promptly.
2. **Bitmaps (or, for audio, `ByteBuffer`/`ShortArray` frame buffers) get recycled/nulled
   explicitly at the end of every loop iteration in long-running background work** — this
   project had to fix exactly this bug in its batch-processing worker after real leaks showed up
   under sustained use, not in a quick smoke test.
3. **Check `currentCoroutineContext().ensureActive()` between pipeline stages**, and make sure
   native resource cleanup happens in a `finally` block that still runs on cancellation — this
   project shipped a real bug (fixed in the changelog) where cancelling mid-inference leaked
   bitmaps because cleanup was written assuming the happy path always completes. For a streaming
   audio pipeline this is *more* likely to bite you, not less: a user backgrounding the app or
   switching audio routes mid-stream is a much more common cancellation trigger than anything in a
   single-shot photo pipeline.

### 3.6 Other concrete bugs this project hit — a pre-flight checklist
Straight from the changelog, each of these is a real bug that shipped and got fixed, not a
hypothetical:
- **`WorkManager`'s `Data` payload has a ~10KB limit.** Passing a batch of URIs or any
  non-trivial payload through `Data` will silently fail past that size — write the payload to a
  temp file and pass the file path instead.
- **Per-frame allocation in a hot loop causes GC pressure you will feel as jank**, not just as a
  profiler curiosity — this project had to replace `ThreadLocal`-per-call buffer allocation with
  genuinely reused buffers in its per-frame mask assembly path. Any audio pipeline processing
  fixed-size chunks in a loop (which is most of them) should audit for the same pattern up front.
- **Avoid `!!` on anything crossing a native/interop boundary** (tensor outputs, delegate
  construction results, etc.) — this project had to retroactively eliminate all of them from its
  TFLite engine wrapper. Model an interop call's failure modes as sealed results or checked
  exceptions from day one; retrofitting null-safety after the fact is strictly more work.

### 3.7 APK size: native libraries per-ABI add up fast
ONNX Runtime, TFLite, and (if you use it) OpenCV each ship native `.so` files per ABI
(`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`). In this project, OpenCV's four ABI variants alone
total over 130MB unfiltered. `x86`/`x86_64` exist almost entirely for emulator use — essentially no
real user's phone needs them. If you ship debug/beta APKs directly (not exclusively through Play's
own per-device AAB splitting), filter to `arm64-v8a` for real-device builds and keep the full ABI
set only on a dev/emulator build variant:
```kotlin
defaultConfig {
    ndk { abiFilters += "arm64-v8a" }
}
```

---

## 4. UI / instrumented testing lessons

### 4.1 A four-tier pyramid, ordered by feedback speed
This project's tiers, worth adapting rather than copying verbatim:
1. **Fast desktop ML benchmark** (no device/emulator at all — plain JVM/Python against a
   ground-truth manifest, seconds to run) — for audio, this is scoring your model against a fixed
   corpus with an objective metric (see §4.3) purely offline, before anything touches a device.
2. **On-device hardware-parity benchmark** (real device or emulator, measures actual delegate
   behavior, latency percentiles, memory stability) — 20-30s per run, run less often than tier 3.
3. **JVM unit/state tests** (ViewModel logic, no Android framework dependency, MockK) — fastest
   tier that still exercises real app logic, run constantly.
4. **Instrumented UI workflows** (Espresso, real end-to-end flows) — slowest, run before merge,
   not on every keystroke.

### 4.2 A one-line safety net worth copying verbatim
```kotlin
onView(withId(com.google.android.material.R.id.snackbar_text)).check(doesNotExist())
```
Run across every activity-launch and interaction test in the suite. It catches silent
initialization errors and unhandled exceptions that surface as an error Snackbar, without needing
a bespoke assertion for each screen. Cheap, generic, and this project runs it as a blanket policy
rather than a per-test opt-in — do the same regardless of what your error-surface widget is
(Snackbar, Toast, an inline banner).

### 4.3 The pattern that matters most: verify the transformation happened, not just that it didn't crash
This project's most valuable single test pattern is what it calls the "post-inpainting vehicle
detection invariant": after running inpainting, it reruns its own YOLO detector on the **output**
image and asserts zero vehicles are detected — not just that inference completed without an
exception.
```kotlin
PostInpaintingVehicleAssertionUtils.assertNoVehiclesRemain(
    inpaintedBitmap = result.inpaintedBitmap!!,
    context = appContext,
    yoloService = yoloService,
    imageProcessor = imageProcessor,
    confidenceThreshold = 0.25f,
    message = "Pipeline output must have zero detected vehicles"
)
```
**This generalizes directly to audio and is worth building even if nothing else in this doc is
adopted.** Whatever your model is supposed to remove, suppress, isolate, or enhance, write a test
that reruns an independent classifier/detector on the *output* and asserts the target property
actually changed: a de-noiser's output re-scored by a noise classifier should drop below
threshold; a voice-isolation model's output re-scored by a speaker-count or non-speech classifier
should show exactly the isolated speaker; a normalization/loudness model's output re-measured
should land in the target LUFS range. "It ran without throwing" and "it did its job" are different
claims, and only the second one is the one users actually care about.

### 4.4 Configuration-change survival for anything holding in-flight inference
A dedicated test asserts that rotating the screen during or immediately after ML inference
preserves `MainUiState.Success` and does not trigger duplicate inference. This is exactly as
relevant to a `ViewModel` holding an in-flight audio-processing coroutine — configuration changes
(rotation, but also multi-window resize, or for audio specifically: an audio-route change or a
phone-call interruption) must not silently restart or duplicate a job that already has a result or
is already running.

### 4.5 A locale-resource gotcha worth testing for regardless of domain
Unrelated to ML: this project's `values/strings.xml` (the locale-neutral default) turned out to
silently contain 51 strings in the wrong language, because `values-de`/`values-en` happened to
cover complementary halves of the key space and nobody was checking the union. A cheap, pure-JVM
test that parses your `strings.xml` files directly and diffs key sets/values between the default
and each locale override catches this in seconds and belongs in any Android app's test suite, ML
or not.

### 4.6 Gaps this project found only after real field testing (worth building proactively)
Field testing surfaced "lots of minor issues, too much to report" — the tell that the missing
coverage is presentation bugs (layout, locale, contrast), not logic bugs, since the existing test
tiers above are logic-focused and were already strong. Two additions, not yet battle-tested here
but cheap and high-leverage:
- **Screenshot/config-matrix testing** (e.g. [Paparazzi](https://github.com/cashapp/paparazzi) —
  renders Android views to PNGs on the JVM, no emulator) swept across your actual supported
  locale × dark-mode × screen-width combinations, with golden images diffed on every PR.
- **Espresso's built-in accessibility scanner**, enabled with one line
  (`androidx.test.espresso.accessibility.AccessibilityChecks.enable()`), plugged into your
  existing Espresso suite — flags touch targets under 48dp, missing content descriptions, and
  contrast issues automatically.

---

## 5. What's genuinely different for an audio-centered app

- **"Before/after" comparison needs an audio-native metric.** This project benchmarks PSNR/SSIM/
  IoU on images against a ground-truth manifest. The audio equivalent isn't a visual diff — it's
  an objective metric appropriate to your task (PESQ/STOI for speech quality/intelligibility, SNR
  or SI-SDR for separation/denoising tasks, LUFS for loudness normalization) computed against a
  fixed reference corpus, in the same "fast offline benchmark, runs in seconds" tier as this
  project's `benchmark_ml.py`.
- **Real-time/streaming is a harder constraint than this project ever had to fully solve.** Its
  live AR mode processes camera frames with some tolerance for occasional dropped frames; a live
  audio pipeline has a much less forgiving latency budget before a buffer underrun becomes audible
  as a glitch, and that failure mode is unpleasant enough to users that it deserves its own
  dedicated stress-test tier (sustained playback/capture over minutes, not just a single inference
  call) rather than reusing this project's single-frame benchmark structure as-is.
- **Permissions and lifecycle differ**: `RECORD_AUDIO` foreground constraints, audio focus
  changes, Bluetooth/wired-headset routing changes, and interruption by phone calls are all
  audio-specific lifecycle events with no image-app equivalent — worth their own instrumented test
  suite the same way this project has a dedicated `RotationLifecycleInferenceTest` for its own
  domain's equivalent concern.
