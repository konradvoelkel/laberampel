# Vendored third-party dependencies not tracked in git

Large binaries don't belong in version control (same policy as `research/data/` and
`research/models/nemo_en_titanet_small.onnx` — see those directories' own PROVENANCE files for
the precedent). This file documents what's vendored here, why, and how to reproduce it exactly.
Run `app/scripts/fetch_vendored_deps.sh` to fetch everything below with checksum verification.

## `app/src/main/assets/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx`

The speaker-embedding model. Identical file to the same name under `research/models/` — see
`research/models/PROVENANCE_embedding_candidates.md` for full provenance (source, Apache-2.0
licence, checksum, and the measurements behind choosing it). Not a symlink/copy of the research one
at build time; fetched independently by the script below so the app module doesn't depend on
`research/` existing.

**This replaced NeMo's `nemo_en_titanet_small.onnx` on 2026-09-09** (`DEVELOPMENT_PLAN.md` §30.9):
measurably better per-speaker share accuracy on far-field audio (LibriCSS 2.6 → 1.5 pp, DER
0.222 → 0.143), better on all three evaluation corpora in the realistic case where nobody changes
the speaker-count default, and 12 MB smaller. The old file's provenance stays in
`research/models/PROVENANCE_titanet.md` because the research harness keeps it to reproduce
pre-swap results.

- SHA-256: `c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee` (26,485,264 bytes). Repinned 2026-11-22: upstream re-uploaded the file under the same name on 2026-11-19; until then it was `c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5`, 26,485,263 bytes, which is what every build up to 0.1.5 contains. The two differ only in the `producer_version` string of the ONNX header ("2.4.1" became "2.14.1"); graph and weights are byte-identical and the embeddings bit-identical (`DEVELOPMENT_PLAN.md` §64).
- Source: `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx`
- Placed directly in `assets/` (not a subdirectory) — required by
  `com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor`'s asset-loading code, see the vendored
  `Speaker.kt` below for the comment explaining why.

## `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/libsherpa-onnx-jni.so`

Prebuilt native library from k2-fsa/sherpa-onnx **v2.0.4**'s Android release (since 2026-12-10,
`DEVELOPMENT_PLAN.md` §72; v2.0.1 from 2026-11-16, §61, published with 0.1.5; v1.13.7 before, up to the published 0.1.4) — see
`DEVELOPMENT_PLAN.md` §4 Phase 2 for why sherpa-onnx's own feature-extraction code is used here
instead of a hand-rolled Kotlin mel-filterbank (candidate B's c0 bug in `research/` is the
concrete example of how that goes wrong silently). No NDK build performed by this project; this
is k2-fsa's own prebuilt binary, used as-is.

- Source: `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-v2.0.4-android-static-link-onnxruntime.tar.bz2`
  — **the static-link-onnxruntime variant, deliberately not the plain "android" one.** The plain
  variant ships its own separate `libonnxruntime.so` per ABI, which has the exact same filename
  as the `libonnxruntime.so` already pulled in by `com.microsoft.onnxruntime:onnxruntime-android`
  (used by Silero VAD). Confirmed by actually building with the plain variant first: Gradle logs
  "2 files found for path 'lib/arm64-v8a/libonnxruntime.so' ... chooses the file from the app
  module," silently picking one and dropping the other — which would either break Silero VAD's
  parity-tested behavior (if the wrong version wins) or the embedding extractor (if it needs a
  different ABI/version than what's bundled in the Java `onnxruntime-android` AAR). The
  static-link variant bakes ONNX Runtime into `libsherpa-onnx-jni.so` itself instead of shipping
  it as a separate file, so there's nothing to collide.
- Tarball SHA-256: `f2959b88ede92654116c19da10b0acc25022bbe399c289c257e080be3b15d77b` (equal to
  the digest GitHub publishes for the release asset, updated 2026-12-09). v2.0.1's was
  `fe1c9ceffd86770218a1d4bba6b410d6f726b2b8dda6a5488499b05250b53aea`, v1.13.7's
  `3250cc5cea341c9a3b85b2612a7c231dbae839b4a2973216efeca100770362e9`.
- The three libraries inside it, which `app/scripts/fetch_vendored_deps.sh` checks one by one, on
  the skip path too (before §61 it only asked whether the files existed):

  | ABI | bytes | SHA-256 |
  |---|---|---|
  | `arm64-v8a` | 26,528,000 | `98d8000a40d5593fe0d1d9f513d6ef383c10a912a000a2158fd0869058d981bd` |
  | `armeabi-v7a` | 18,062,344 | `b0a7362fcb2b2f79a039ec2a772d15de560ba164012d9a550352864b3e1cea5f` |
  | `x86_64` | 29,830,352 | `65f8f33f2631888a35a740fed1fb7f1ef561eca5e40288d0fcc799f77be91a61` |

- License: Apache-2.0 (the sherpa-onnx project itself; its statically-linked copy of ONNX Runtime,
  MIT-licensed, is separate from and in addition to the `onnxruntime-android` Maven dependency
  used by Silero VAD — see "Known cost" below). That statically linked ONNX Runtime is 1.28.2 in
  v2.0.1 and v2.0.4 (1.27.1 in v1.13.7), upstream's own build, without the telemetry SDK's strings.
- **Why 2.0.1: what is linked in, not what is called.** The prebuilt library is one binary for
  every sherpa-onnx feature, text-to-speech included. Up to v1.13.x that meant espeak-ng and
  piper-phonemize, which are GPL, inside this MIT app's APK although nothing here calls them
  (`strings` shows `ESPEAK_DATA_PATH` and espeak-ng's phoneme-table names in v1.13.7's library).
  Upstream removed both in v2.0.0 (PR 4055: "sherpa-onnx is GPL-free after this PR"); v2.0.1's
  library has none of those strings, nor has v2.0.4's (the only `espeak-ng` text left is a warning that it "is no longer used"). `DEVELOPMENT_PLAN.md` §60 has the look, §61 the bump, §72 the move to v2.0.4.
- **x86 (32-bit) is deliberately not vendored**: the x86 build under the static-link tarball
  isn't actually statically linked (it ships a separate `libonnxruntime.so`, unlike the other
  three ABIs; true of v1.13.7 and still of v2.0.1 and v2.0.4) — the same collision this variant exists to
  avoid. x86 has essentially no real modern devices, so TitaNet/embedding extraction simply isn't
  available if the app ever runs there; VAD and everything else still works normally.
- Only `libsherpa-onnx-jni.so` is called directly, via `System.loadLibrary("sherpa-onnx-jni")` in
  the vendored Kotlin wrapper.

## `app/src/main/java/com/k2fsa/sherpa/onnx/{Speaker,SpeakerEmbeddingExtractorConfig,OnlineStream}.kt`

Vendored **source**, not a binary — copied essentially unmodified (see each file's own top for
the one trim: `Speaker.kt` upstream also defines `SpeakerEmbeddingManager` and a
`SpeakerRecognition` singleton for speaker enrollment/search, neither used by this project, so
only the `SpeakerEmbeddingExtractor` class was kept) from:

- `https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.1/sherpa-onnx/kotlin-api/Speaker.kt`
- `https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.1/sherpa-onnx/kotlin-api/SpeakerEmbeddingExtractorConfig.kt`
- `https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.1/sherpa-onnx/kotlin-api/OnlineStream.kt`

Taken at v1.13.7. Upstream's three files are byte-identical at v2.0.1, as is the JNI glue they
bind to (`sherpa-onnx/jni/speaker-embedding-extractor.cc`, `online-stream.cc`); compared on
2026-11-16, and the vendored `OnlineStream.kt`, `SpeakerEmbeddingExtractorConfig.kt` and the
`SpeakerEmbeddingExtractor` class equal v2.0.1's text. Nothing in these files changed for §61
except the version in `Speaker.kt`'s header.

**Must stay in package `com.k2fsa.sherpa.onnx`** with unchanged class/method names — the native
`.so` above resolves JNI methods by exact qualified name, so renaming anything here breaks the
native binding silently (`UnsatisfiedLinkError` at runtime, not a compile error).

## Known cost, accepted

This roughly doubles the app's ONNX Runtime native-library footprint: `onnxruntime-android`
(pulled in by `com.github.gkonovalov.android-vad:silero`, used for VAD) and sherpa-onnx's own
bundled `libonnxruntime.so` (used for the TitaNet embedding model) are two separate copies, one
per ABI each. Debug APK size grows substantially as a result — real, known, accepted as the cost
of reusing validated feature-extraction code rather than hand-rolling it. *(Partially mitigated
2026-09-04, see `DEVELOPMENT_PLAN.md` §12: `packaging.jniLibs.useLegacyPackaging = false` plus
AGP 9's own packaging improvements dropped the debug APK from ~207MB to 172MB, and
`./gradlew bundleRelease` now produces a working Android App Bundle from which a real `arm64-v8a`
device downloads roughly 39MB of native libraries via Play's Dynamic Delivery instead of the
~122MB all four bundled ABIs total — the doubled-footprint problem itself is unchanged, but its
real-world cost to an end user is now much smaller. Also surfaced the same day: the vendored
native libraries here fail a real 16KB memory page-size compatibility check on-device, a current
Google Play submission requirement. *(Fixed 2026-09-04, see `DEVELOPMENT_PLAN.md` §13:
`onnxruntime-android` bumped from 1.16.3 to 1.28.0 — confirmed via direct `readelf` inspection
that 1.16.3's native libs were 4KB-aligned, and empirically that 1.28.0 is both 16KB-aligned and,
unlike the newer 1.29.0, doesn't bundle Microsoft's `cpp_client_telemetry` SDK (which writes a
`mat-debug-<pid>.log` file to the app's cache dir on init — a real regression caught by
`PrivacyStorageAuditTest` while investigating 1.29.0, not something present at the previously
pinned 1.16.3). sherpa-onnx's own `libsherpa-onnx-jni.so`, v1.13.7 at the time, was directly confirmed
already 16KB-aligned — no change needed there. See §13 for the full writeup.)* *(2026-11-15,
§58/§59: `onnxruntime-android` is at 1.32.0. The telemetry SDK is in it and switched off twice --
the manifest removes the provider it starts from and the permissions it asks for, and
`LaberampelApp` sets `ORT_DISABLE_TELEMETRY` -- with the privacy audit proving each switch on
1.29.0, the version that wrote that file.)*
