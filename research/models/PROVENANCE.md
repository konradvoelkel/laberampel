# `silero_vad.onnx` provenance

Recorded 2026-09-03, for reproducibility of any benchmark run against this file.

**Update 2026-11-15.** The text below is the record of 2026-09-03 and names the versions of that
day. Since then: the app resolves `android-vad:silero` **2.0.10** (since 2026-10-07,
`DEVELOPMENT_PLAN.md` §48; the Kotlin 1.9.0 reason for staying on 2.0.6 is gone), and both sides
run the same onnxruntime (`gradle/libs.versions.toml`, `../requirements.txt`: 1.32.0 since
`DEVELOPMENT_PLAN.md` §59, 1.28.0 for the two months before), not 1.16.3. The
model did not change with the bump: `assets/silero_vad.onnx` inside `silero-2.0.10.aar` (AAR
sha256 `176341df367f12b5860d8e53f4ddbcd014bf2acd57ec26a43b0eb31a2913dbfb`, the value
`gradle/verification-metadata.xml` pins) has sha256
`a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28`, the same as the file recorded
here -- compared on 2026-11-15 against the AAR in the Gradle cache. So nothing had to be
re-extracted.

## What this file is

The exact ONNX model bundled inside the Android dependency this project ships:
`com.github.gkonovalov.android-vad:silero:2.0.6` (see `app/build.gradle.kts` /
`gradle/libs.versions.toml`), which itself repackages the upstream
[snakers4/silero-vad](https://github.com/snakers4/silero-vad) model (MIT license — see
`LICENSE.silero_vad` in this directory, copied unmodified from the same source).

This is **not** freshly downloaded from upstream Silero — it is extracted byte-for-byte from the
resolved Android build dependency, specifically so that Python-side benchmark results describe the
same model that runs in the shipped app, not "a" Silero VAD model that might differ by export
version, opset, or quantization from whatever `android-vad` happened to bundle.

## Exact source and checksums

| Artifact | Value |
|---|---|
| Gradle coordinate | `com.github.gkonovalov.android-vad:silero:2.0.6` |
| Distributed via | JitPack (`https://jitpack.io`), builds from [gkonovalov/android-vad](https://github.com/gkonovalov/android-vad) tag `2.0.6` |
| `.aar` SHA-256 | `4a771f0f332562d008209ff32ebc2e0eb270e517889dec82109fa7758790f24d` |
| `.aar` Gradle cache path (local) | `~/.gradle/caches/modules-2/files-2.1/com.github.gkonovalov.android-vad/silero/2.0.6/ffc50844fc11a052f664f76cf09192c8015944aa/silero-2.0.6.aar` |
| Extracted `silero_vad.onnx` SHA-256 | `a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28` |
| Extracted `silero_vad.onnx` size | 1,807,522 bytes |

Extraction: Gradle already unpacks the `.aar`'s `assets/` folder into its transform cache as part
of a normal Android build (`~/.gradle/caches/transforms-3/<hash>/transformed/silero-2.0.6/assets/`).
`silero_vad.onnx` and `LICENSE` in this directory are a direct, unmodified copy from there —
confirmed identical (matching SHA-256) to what Gradle also merges into the app's APK assets at
build time, i.e. what `AudioCaptureService`'s `VadSilero` instance actually loads on-device via
`context.assets.open("silero_vad.onnx")`.

## Reproducing this extraction independently

```bash
./gradlew :app:assembleDebug   # forces Gradle to resolve + unpack the dependency
find ~/.gradle/caches/transforms-3 -path "*silero-2.0.6/assets/silero_vad.onnx"
sha256sum <path found above>   # should equal a35ebf52f...af28
```

## Why version 2.0.6 specifically

Pinned instead of the latest `android-vad` release (2.0.10) because 2.0.10 is compiled with a
newer Kotlin than this project's Kotlin 1.9.0 can read — see `DEVELOPMENT_PLAN.md` §4 Phase 1 for
the full explanation and the build failure that surfaced it. The *model* itself did not change
between these releases as far as could be determined without diffing every intermediate tag; only
the Kotlin wrapper's compile target did. If the Android app's pinned version ever changes, this
file must be re-extracted and this document updated to match — do not let them drift silently.

## Runtime version note

The Python harness in this `research/` directory pins `onnxruntime==1.16.3` (see
`requirements.txt`) to match `com.microsoft.onnxruntime:onnxruntime-android:1.16.3`, the exact
version pulled in transitively by `silero:2.0.6` on the Android side. Different ONNX Runtime
versions can produce tiny floating-point differences in kernel execution; pinning to the same
version removes that as a variable when comparing Python and on-device behavior.
