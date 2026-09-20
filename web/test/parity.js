// In-browser parity check: the same assertions as vad_parity.test.mjs and
// embedding_parity.test.mjs, executed by the browser's own onnxruntime-web wasm instead of node's.
import { readWav } from '../js/pipeline/wav.js';
import { configureOrt, createSession, loadModelBytes } from '../js/pipeline/ort.js';
import { VadSilero } from '../js/pipeline/vad_silero.js';
import { SpeakerEmbedder } from '../js/pipeline/embedder.js';
import { cosineSimilarity } from '../js/pipeline/online_clusterer.js';

const PARITY_COSINE_BAR = 0.99;
const log = document.getElementById('log');
const result = document.getElementById('result');
const lines = [];
const say = (s) => { lines.push(s); log.textContent = lines.join('\n'); };

async function fetchBytes(url) {
  const r = await fetch(url);
  if (!r.ok) throw new Error(`${url}: HTTP ${r.status}`);
  return new Uint8Array(await r.arrayBuffer());
}

async function run() {
  const ort = configureOrt();
  say(`onnxruntime-web ${ort.env.versions?.web ?? ''} wasm backend, ${navigator.userAgent}`);
  let pass = true;

  // ---- VAD ----
  try {
    const reference = await (await fetch('../../research/results/vad_parity_reference.json')).json();
    const wav = readWav(await fetchBytes('../../app/src/androidTest/assets/vad_parity_fixture.wav'));
    const session = await createSession(await loadModelBytes(new URL('../vendor/models/silero_vad.onnx', import.meta.url)));
    const vad = new VadSilero(session, ort, { sampleRate: reference.sample_rate, frameSize: reference.frame_size, mode: reference.mode, speechDurationMs: reference.speech_duration_ms, silenceDurationMs: reference.silence_duration_ms });
    const n = Math.floor(wav.samples.length / reference.frame_size);
    let mismatches = 0;
    let speech = 0;
    for (let i = 0; i < n; i++) {
      const r = await vad.isSpeech(wav.samples.subarray(i * reference.frame_size, (i + 1) * reference.frame_size));
      if (r) speech++;
      if (r !== reference.results[i]) mismatches++;
    }
    say(`VAD: ${n} frames (reference ${reference.num_frames}), ${speech} speech, ${mismatches} mismatches -> ${mismatches === 0 && n === reference.num_frames ? 'PASS' : 'FAIL'}`);
    if (mismatches !== 0 || n !== reference.num_frames) pass = false;
  } catch (e) {
    say(`VAD: ERROR ${e.message} (serve the repository root so ../../app and ../../research resolve)`);
    pass = false;
  }

  // ---- embeddings ----
  try {
    const reference = await (await fetch('./fixtures/embedding_parity_reference.json')).json();
    const session = await createSession(await loadModelBytes(new URL('../vendor/models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx', import.meta.url)));
    const embedder = new SpeakerEmbedder(session, ort);
    let min = 1;
    for (const clip of reference.clips) {
      const wav = readWav(await fetchBytes(`./fixtures/${clip.file}`));
      const t0 = performance.now();
      const e = await embedder.embed(wav.samples, wav.sampleRate);
      const ms = performance.now() - t0;
      const cos = e ? cosineSimilarity(e, Float32Array.from(clip.embedding)) : NaN;
      min = Math.min(min, cos);
      say(`embedding ${clip.file} (${(clip.num_samples / 16000).toFixed(2)} s): cosine ${cos.toFixed(6)} in ${ms.toFixed(0)} ms -> ${cos >= PARITY_COSINE_BAR ? 'PASS' : 'FAIL'}`);
      if (!(cos >= PARITY_COSINE_BAR)) pass = false;
    }
    say(`embedding: min cosine ${min.toFixed(6)} (bar ${PARITY_COSINE_BAR})`);
  } catch (e) {
    say(`embedding: ERROR ${e.message}`);
    pass = false;
  }

  result.textContent = pass ? 'PASS' : 'FAIL';
  result.dataset.result = pass ? 'pass' : 'fail';
}

run().catch((e) => { say(`ERROR ${e.message}`); result.textContent = 'FAIL'; result.dataset.result = 'fail'; });
