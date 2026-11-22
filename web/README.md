# Laberampel — browser app

The browser version of Laberampel (DEVELOPMENT_PLAN.md §34.8): the same pipeline as the Android
app, running in the page. Static files, plain ES modules, no build step, no runtime dependency
that is not in this folder. Teachers have laptops and beamers; this is for them.

## Run it

```bash
cd web
./scripts/fetch_vendored_deps.sh      # once: onnxruntime-web + the two ONNX models -> web/vendor/
python3 -m http.server 8765 --bind 127.0.0.1
# open http://localhost:8765/
```

The public copy is `https://laberampel.de/app/`, deployed by `site/deploy.sh` (DEVELOPMENT_PLAN.md
§37), which also stamps `sw.js`'s `CACHE_VERSION` with a hash of the tree, so no manual bump per
release. Any static host works (a folder on a web server, GitHub Pages, a school's intranet server). It
has to be **http(s), not `file://`**: browsers refuse `getUserMedia`, ES-module workers and
service workers on `file://`, and the microphone needs a secure context (`https://` or
`localhost`). After the first load the service worker has cached the site and the models, so it
works offline and can be installed as a PWA.

Language follows the browser (`navigator.language`, German or English); `?lang=de` / `?lang=en`
or the selector in the header overrides it. Keyboard: everything is a button, a native radio (the
chips; arrow keys move within a group) or a form control. The first Tab stop is a skip link; when
the view changes (Start, Stop, New session) focus goes to the view's heading; Enter in the rename
dialog confirms. `F` toggles the big-screen view during a session, `Esc` leaves it. Lists that
update while you watch (rows, the ring's legend, the tiles) are updated in place and never
rebuilt, so a focused button keeps its focus -- keep it that way (DEVELOPMENT_PLAN.md §65).

## Test it

```bash
cd web
npm test            # = node --test test/*.test.mjs   (node >= 20; no npm install needed)
```

`package.json` has **no dependencies, runtime or dev**. The tests run the vendored
`onnxruntime-web` under node (its wasm backend works there), so the parity tests exercise exactly
the runtime the browser loads.

| test file | what it checks |
|---|---|
| `test/pipeline.test.mjs` | the ported classes: SegmentAccumulator, OnlineClusterer (incl. `matchThresholdAt`, seeding, eviction), BlendedSlotDetector, SessionClusterer, SpeakerTimeAggregator, TurnTracker, LoudnessMeter/LevelMeter, the adult/child logistic (reproduces the harness's three example probabilities to 1e-6 and checks that skipping the L2 normalisation does not), enrolment collector, presets/modes, the VAD state machine, the fbank geometry, the resampler |
| `test/vad_parity.test.mjs` | the JS Silero VAD over `app/src/androidTest/assets/vad_parity_fixture.wav` against `research/results/vad_parity_reference.json`: **0 mismatches required** over 625 frames |
| `test/embedding_parity.test.mjs` | ERes2Net embeddings from the JS fbank path against the Python harness's embeddings of five fixture clips: **cosine ≥ 0.99 required** |
| `test/no_network.test.mjs` | static scan: no absolute URLs, no network API but same-origin `fetch()` in three named files, no storage API outside `settings.js`, the CSP directives below present |
| `test/parity.html` | the two parity checks run **in a browser** (needs the repository root served, e.g. `python3 -m http.server` from the repo root, then `/web/test/parity.html`); prints PASS/FAIL |

### Driving the UI without a microphone (manual or automated testing)

None of the above exercises the setup → running → summary screens themselves. To click or script
through the live UI in an environment with no microphone (headless CI, a browser-automation agent,
a laptop with the mic disabled), override `getUserMedia` *before* pressing Start — paste into the
page's console, or run via whatever script-injection the automation tool offers:

```js
navigator.mediaDevices.getUserMedia = async () => {
  const ctx = new AudioContext();
  const osc = ctx.createOscillator();
  osc.frequency.value = 220;
  const gain = ctx.createGain();
  gain.gain.value = 0.05;
  const dest = ctx.createMediaStreamDestination();
  osc.connect(gain).connect(dest);
  osc.start();
  return dest.stream;
};
```

This gets the UI into the "Listening" state and exercises the capture/worklet/worker plumbing, but
a plain tone does **not** register as speech to the VAD (§13, `vad_parity.test.mjs`'s fixture is
real recorded speech) — the session summary will correctly report no speech detected. It is a UI
smoke test, not a substitute for `test/vad_parity.test.mjs` / `test/embedding_parity.test.mjs` or
for a real-microphone check.

## What is in here

```
index.html            the app (setup / running / summary), CSP meta tag
for-the-room.html     the notice for people who did not open the app (§32), five paragraphs
rationale/            copy of docs/rationale/*.html, kept in sync by scripts/copy_rationale.sh --
                       edit docs/rationale/, never this copy, then rerun the script (same pattern
                       as app/src/main/assets/rationale/ on Android)
js/i18n.js            every string, English and German (Android wording)
js/settings.js        localStorage, only the settings Android keeps
js/pipeline/          the ported pipeline (see below)
js/audio/             capture_worklet.js (AudioWorklet), capture.js (mic control), pipeline_worker.js (the session loop, in a Worker)
js/ui/                app.js (controller), ring.js (table view canvas), colours.js (the 12 swatches), for_the_room.js
css/app.css           light/dark via prefers-color-scheme, brand indigo, beamer-sized big-screen mode
manifest.webmanifest, sw.js, icons/   PWA
models/adult_child_logreg.json        the §34.6 classifier weights (committed; small)
vendor/               NOT in git: fetched by scripts/fetch_vendored_deps.sh (see THIRD_PARTY_PROVENANCE.md)
scripts/              fetch_vendored_deps.sh, gen_icons.py, copy_rationale.sh
test/                 node tests, fixtures, parity page
```

### The pipeline, file by file (Kotlin → JS)

| Android | web | note |
|---|---|---|
| `VadSilero` (android-vad; ported from 2.0.6, the app resolves 2.0.10) via `research/.../vad_silero.py` | `js/pipeline/vad_silero.js` | same `silero_vad.onnx` bytes; state machine ported line by line; parity 0 mismatches |
| `SpeakerEmbedder` (sherpa-onnx) | `js/pipeline/embedder.js` + `fbank.js` | see "Why not the sherpa-onnx wasm" |
| `SegmentAccumulator` | `segment_accumulator.js` | 0.3–2 s |
| `OnlineClusterer` | `online_clusterer.js` | count as a prior, live threshold, eviction |
| `SessionClusterer` | `session_clusterer.js` | buffer for the blended-row detector; re-clustering ported but off, as on Android |
| `BlendedSlotDetector` | `blended_slot_detector.js` | bar 0.10 |
| `SpeakerTimeAggregator` | `speaker_time_aggregator.js` | |
| `TurnTracker` | `turn_tracker.js` | §34.5 definition, gap 2000 ms, hint 5 min |
| `LoudnessMeter`, `LevelMeter` | `loudness.js` | dBFS, 3 dB marker, 300 ms EMA, bands |
| `AdultChildClassifier` | `adult_child.js` | refuses weights for another `model_id` |
| `EnrolmentRecorder` | `enrolment.js` | 3 s of VAD speech or 8 s, mean of ≤ 2 s chunk embeddings |
| `SessionMode`, `GroupPreset` | `session_mode.js` | |
| `AudioCaptureService` loop | `js/audio/pipeline_worker.js` | eviction rule, blend-check cadence (20 s, union), chime rate limit |

### Why not the sherpa-onnx wasm

The Android app and the research harness get ERes2Net embeddings through sherpa-onnx's
`SpeakerEmbeddingExtractor`. The sherpa-onnx v1.13.7 wasm release assets were inspected
(`sherpa-onnx-wasm-simd-v1.13.7-speaker-diarization.tar.bz2`, `...-vad.tar.bz2`): the
speaker-diarization bundle exports only the offline diarization API
(`_SherpaOnnxCreateOfflineSpeakerDiarization` and friends, with a pyannote segmentation model
baked into its `.data`), not the embedding extractor, and the VAD bundle wraps sherpa-onnx's own
VAD state machine, which is not android-vad's. So this app takes the §34.8 fallback: the same
`.onnx` files through **onnxruntime-web**, with a JavaScript port of the exact kaldi-native-fbank
front end sherpa-onnx configures for a 3D-Speaker model (80 mel bins, 25 ms / 10 ms, 16 kHz,
povey window, dither 0, DC removal, pre-emphasis 0.97, `snip_edges=false`, high-freq 7600 Hz,
log floor `FLT_EPSILON`, then per-segment global mean subtraction per the model's
`feature_normalize_type` metadata). The fallback was accepted only because the parity test
passes: cosine 1.000000 (to six decimals) on all five fixture clips.

`onnxruntime-web` is pinned to **1.29.0**. It was chosen as the nearest release to the app's
then-1.28.0, which was never published to npm (only a dev build between 1.27.0 and 1.29.0); the
app moved to 1.32.0 on 2026-11-15 (`DEVELOPMENT_PLAN.md` §59) and this pin did not move with it
(npm's newest that day was 1.31.1). The Android §13 concern with 1.29.0 (a
telemetry file on disk) has no counterpart in a wasm build without a filesystem and behind the
CSP below.

## Privacy

- **No audio is stored anywhere**: not in IndexedDB, localStorage, the Cache API, a file or a
  Blob. Samples go microphone → AudioWorklet → Worker (over a MessagePort; the main thread never
  sees them) → VAD → embedding → numbers. Enrolment seeds and session embeddings live in the
  worker's memory and are gone when the page closes.
- **No network after load.** The page carries this Content-Security-Policy in a `<meta>` tag:

  ```
  default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self';
  connect-src 'self'; img-src 'self' data:; style-src 'self'; font-src 'self';
  manifest-src 'self'; media-src 'none'; object-src 'none'; frame-src 'none';
  base-uri 'none'; form-action 'none'
  ```

  `connect-src 'self'` rather than `'none'`: the wasm runtime and the two models are same-origin
  files loaded with `fetch()`, and a policy cannot change after load, so `'self'` is the
  strictest that runs. It blocks every cross-origin request (CDN, analytics, telemetry) — `js/pipeline/ort.js`
  pins onnxruntime-web's `wasmPaths` to the vendored folder (the scan test confirms the vendored
  1.29.0 wasm build contains no CDN URL at all), and a CDN would be blocked by this directive anyway. `'wasm-unsafe-eval'` is what browsers require for
  `WebAssembly.instantiate`; it allows no JavaScript eval. `for-the-room.html` uses
  `connect-src 'none'`. A `<meta>` CSP governs the document; browsers apply a Worker's CSP from
  its own response headers, so **a host should also send the same policy as an HTTP header**
  (nginx: `add_header Content-Security-Policy "...";`). `test/no_network.test.mjs` scans the
  sources for any network or storage API regardless.
- **`localStorage` holds only** `vad_mode`, `clustering_threshold`, `group_preset`,
  `session_mode`, `show_loudness_<MODE>`, `too_loud_line_db`, `chime_above_line`, `table_view`,
  `dim_while_running` (the Android `AppSettings` keys, prefixed `laberampel.`). Names, colours,
  the speaker count and the microphone choice are not persisted. The language is in the URL.
- **Remembered speakers are not in the browser app** (§34.8): no Keystore equivalent.
- The service worker caches only the site's own static files (listed in `sw.js`).

## Audio path details

- The AudioContext is opened at 16 kHz; the browser resamples the device internally. If a
  browser refuses that rate, the worklet resamples with a windowed sinc (`js/pipeline/resample.js`,
  the same shape as sherpa-onnx's `LinearResample`) and the setup screen says so.
- `getUserMedia` constraints: mono, `echoCancellation`, `noiseSuppression` and `autoGainControl`
  **off** — as close to the phone's `VOICE_RECOGNITION` source as the web allows, and so that the
  loudness marker measures the room rather than the browser's gain control. Change them in
  `js/audio/capture.js` if a particular microphone needs them.
- onnxruntime-web runs single-threaded (`numThreads = 1`): the multi-threaded build needs
  SharedArrayBuffer and therefore COOP/COEP headers, which a static folder cannot promise. The
  VAD is about 1 ms per 32 ms frame and an embedding 50–150 ms per segment on a laptop, all in the
  worker. If a machine falls behind, the worker drops the oldest queued audio and the screen says
  the results may be rough.
- Laptop microphones are poor at a table (the setup screen says so): a USB or Bluetooth
  conference microphone in the middle of the table is the single biggest accuracy lever.

## Not verified here

- Live audio through the whole browser path with real voices in a room (the development
  environment has no microphone). The pipeline classes, the VAD and the embedder are verified
  by tests; the worklet/worker plumbing was checked by loading the page and the parity page.
- Safari specifics (AudioContext at 16 kHz on iOS, module workers).
