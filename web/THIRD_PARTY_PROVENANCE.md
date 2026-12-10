# Vendored third-party files (browser app)

`web/vendor/` is not in git (root `.gitignore`). `web/scripts/fetch_vendored_deps.sh` fetches
everything below with SHA-256 verification; re-run it after a clean checkout. Same policy as
`app/THIRD_PARTY_PROVENANCE.md`. Recorded 2026-09-20.

## `vendor/onnxruntime-web/` — onnxruntime-web 1.31.1 (MIT)

Runs both ONNX models in the browser and in the node tests. Only the wasm-only ES-module entry
and the single-threaded-capable SIMD wasm are vendored: no WebGPU/WebGL/JSEP builds, no
threaded/asyncify/jspi variants.

| file | SHA-256 |
|---|---|
| npm tarball `https://registry.npmjs.org/onnxruntime-web/-/onnxruntime-web-1.31.1.tgz` | `bdccdb9fbb9ab537247c0c734e9b1d2b1b338b4f2a09faa58f0dc1cfa27c312c` |
| `ort.wasm.min.mjs` (from `package/dist/`) | `c21d9c326d453a4a61398270c804d5979e118540597cb0c07f7b3d64e6098234` |
| `ort-wasm-simd-threaded.mjs` | `30ed0b5cd1182ede931fea448afb567d4dc705ec957af09f108a2be5f770dac3` |
| `ort-wasm-simd-threaded.wasm` | `4b884c203b0fa48d057be3332c65513ff85aa3c5bddd6946acc0fab7ecda001d` |

npm integrity of the tarball: `sha512-5GeH+bWQ+HxM10z7erGlsWqryrwMbSvm/1tkIsKTT48g0fI19VXVVC435t4t7VsPdSQeS7NmuZPXrQ73k82URw== (sha1 `309e196c733e90a038e0380867dde308a994de92`; published 2026-10-26)`.

Why 1.31.1 (since 2026-12-10, `DEVELOPMENT_PLAN.md` §70): the newest stable on npm; 1.32.0 exists for
Android and PyPI only. Before, 1.29.0 -- the nearest stable release above the Android app's then-1.28.0,
which does not exist on npm. The §13 telemetry-file concern with onnxruntime on Android does not carry
over to a wasm build (no filesystem) behind the CSP; `js/pipeline/ort.js` pins its `wasmPaths` to the
vendored folder, and `connect-src 'self'` would block a CDN regardless. Checked on 2026-12-10 for
1.31.1: none of `events.data.microsoft`, `aria.microsoft`, `mat-debug`, `cpp_client_telemetry`,
`OneDsTelemetry` in the three vendored files. `ort.wasm.min.mjs` contains one documentation link
(`https://web.dev/cross-origin-isolation-guide/`) inside a warning message; it is text, not a fetch.

Note: the file is named `...-threaded...` upstream for every wasm build; with `numThreads = 1`
it runs single-threaded and needs no SharedArrayBuffer.

## `vendor/models/silero_vad.onnx` — Silero VAD (MIT)

The exact bytes the Android app runs: extracted from the android-vad 2.0.6 AAR on JitPack, the
same artefact `research/models/PROVENANCE.md` documents. The app itself resolves android-vad
2.0.10 since 2026-10-07 (`DEVELOPMENT_PLAN.md` §48); the `silero_vad.onnx` inside that AAR has the
same SHA-256 as the one below (compared 2026-11-15), so the fetch still takes it from 2.0.6.

| artefact | SHA-256 |
|---|---|
| `https://jitpack.io/com/github/gkonovalov/android-vad/silero/2.0.6/silero-2.0.6.aar` | `4a771f0f332562d008209ff32ebc2e0eb270e517889dec82109fa7758790f24d` |
| `assets/silero_vad.onnx` inside it (1,807,522 bytes) | `a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28` |

Licence: MIT (snakers4/silero-vad; `research/models/LICENSE.silero_vad`). The VAD parity test
only means something against this exact file.

## `vendor/models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx` — 3D-Speaker ERes2Net

Identical to the file the Android app and the research harness use
(`app/THIRD_PARTY_PROVENANCE.md`, `research/models/PROVENANCE_embedding_candidates.md`).

| artefact | SHA-256 |
|---|---|
| `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx` (26,485,264 bytes) | `c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee` |

Repinned 2026-11-22 together with the Android app: upstream re-uploaded the file under the same name on 2026-11-19; until then it was `c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5`, 26,485,263 bytes, which is what every build up to 0.1.5 contains. The two differ only in the `producer_version` string of the ONNX header ("2.4.1" became "2.14.1"); graph and weights are byte-identical and the embeddings bit-identical (`DEVELOPMENT_PLAN.md` §64).

Licence: Apache-2.0 repository licence; **the checkpoint's own model card on ModelScope has not
been read** (STATUS.md), which gates any distribution of this app as much as the Android one.
Model metadata (read from the file): `framework=3d-speaker`, `sample_rate=16000`,
`normalize_samples=1`, `feature_normalize_type=global-mean`, `output_dim=192`, input `x[N,T,80]`.

## Not vendored: sherpa-onnx wasm (v1.13.7)

Inspected on 2026-09-20 at the version the app ran then, not used; not re-inspected for v2.0.1. `sherpa-onnx-wasm-simd-v1.13.7-speaker-diarization.tar.bz2`
(SHA-256 `f197725498893010a8da8f18c62ee67c62ed7294ab33d68a0b182211fcba0b7d`) exports only the
`OfflineSpeakerDiarization` C API and bakes a pyannote segmentation model plus an embedding model
into its `.data`; no `SpeakerEmbeddingExtractor` symbols. `sherpa-onnx-wasm-simd-v1.13.7-vad.tar.bz2`
(SHA-256 `b21cbf646b9bde6b5fcb393db981f4ffa3cdf60868cb1e7248695f6a068070c6`) exposes sherpa-onnx's
own `VoiceActivityDetector`, whose hang-time semantics differ from android-vad's. See
`README.md` "Why not the sherpa-onnx wasm".

## Ported source (not binaries)

- `js/pipeline/fbank.js` is a port of kaldi-native-fbank **v1.22.3** (Apache-2.0; the version
  sherpa-onnx v1.13.7's `cmake/kaldi-native-fbank.cmake` pins, tarball SHA-256
  `9176cc66fc7ce1edf85cf355b06e320c57db6297df74277f575183468893cf61`): `feature-window.cc`,
  `feature-fbank.cc`, `mel-computations.cc`, `feature-functions.cc`, `online-feature.cc`, with the
  option values from sherpa-onnx v1.13.7 `sherpa-onnx/csrc/features.{h,cc}` and
  `speaker-embedding-extractor-general-impl.h`.
  **Checked against sherpa-onnx v2.0.1 on 2026-11-16** (`DEVELOPMENT_PLAN.md` §61), the version the
  Android app runs since then: those three sherpa files are byte-identical to v1.13.7's; v2.0.1
  pins kaldi-native-fbank v1.22.4 (tarball SHA-256
  `257fea639585ca6ee00860493bb9d7ab32488b8a5407ffe434c1f361ea545fae` per its cmake file), whose
  diff to v1.22.3 touches only `feature-fbank.{h,cc}` among the ported files: the log floor
  became configurable (`use_log_floor`, `eps`), with defaults equal to the old hard-coded
  `log(max(e, FLT_EPSILON))` that the port implements, and sherpa sets neither. The port did not
  change, and the parity fixture regenerated under 2.0.1 has the same embeddings bit for bit.
- `js/pipeline/vad_silero.js` is a port of `research/src/laberampel_research/vad_silero.py`,
  itself a port of android-vad 2.0.6's `VadSilero.kt` (MIT).

## `models/adult_child_logreg.json` (committed, not vendored)

Produced by the research harness (`scripts/train_adult_child_classifier.py`, 2026-09-20) and
copied from `research/models/adult_child_logreg.json` by the fetch script whenever the harness
file differs. Contents: `model_id`, 192 weights, bias, threshold 0.47, the training-set
description and held-out accuracy by age band. Trained on speechocean762 (CC BY 4.0) plus
far-field adult segments from AMI / ICSI / AISHELL-4.
