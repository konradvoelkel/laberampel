// Cross-platform VAD parity, the web leg of the procedure in research/README.md: the JS port runs
// the identical fixture bytes (app/src/androidTest/assets/vad_parity_fixture.wav, 625 frames of
// 512 samples) with the production config (NORMAL, 50 ms speech, 300 ms silence) through the
// identical silero_vad.onnx, on the vendored onnxruntime-web (same files the browser loads), and
// every frame must match research/results/vad_parity_reference.json. 0 mismatches or it fails.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { readWav } from '../js/pipeline/wav.js';
import { configureOrt, createSession, loadModelBytes } from '../js/pipeline/ort.js';
import { VadSilero } from '../js/pipeline/vad_silero.js';

const FIXTURE = new URL('../../app/src/androidTest/assets/vad_parity_fixture.wav', import.meta.url);
const REFERENCE = new URL('../../research/results/vad_parity_reference.json', import.meta.url);
const MODEL = new URL('../vendor/models/silero_vad.onnx', import.meta.url);

test('Silero VAD port matches the Python/Android reference frame for frame', { timeout: 120000 }, async (t) => {
  for (const [name, url] of [['fixture', FIXTURE], ['reference', REFERENCE], ['model', MODEL]]) {
    if (!existsSync(fileURLToPath(url))) {
      t.skip(`${name} not present at ${fileURLToPath(url)} (run scripts/fetch_vendored_deps.sh; the fixture and reference live in the repository)`);
      return;
    }
  }
  const reference = JSON.parse(readFileSync(REFERENCE, 'utf8'));
  const wav = readWav(new Uint8Array(readFileSync(FIXTURE)));
  assert.equal(wav.sampleRate, reference.sample_rate);
  assert.equal(reference.frame_size, 512);

  const ort = configureOrt();
  const session = await createSession(await loadModelBytes(MODEL));
  const vad = new VadSilero(session, ort, {
    sampleRate: reference.sample_rate,
    frameSize: reference.frame_size,
    mode: reference.mode,
    speechDurationMs: reference.speech_duration_ms,
    silenceDurationMs: reference.silence_duration_ms,
  });

  const frameSize = reference.frame_size;
  const numFrames = Math.floor(wav.samples.length / frameSize);
  assert.equal(numFrames, reference.num_frames);
  const results = [];
  for (let i = 0; i < numFrames; i++) {
    results.push(await vad.isSpeech(wav.samples.subarray(i * frameSize, (i + 1) * frameSize)));
  }
  const mismatches = [];
  for (let i = 0; i < numFrames; i++) if (results[i] !== reference.results[i]) mismatches.push(i);
  t.diagnostic(`frames ${numFrames}, speech ${results.filter(Boolean).length}, mismatches ${mismatches.length}`);
  assert.deepEqual(mismatches, [], `VAD mismatches at frames ${mismatches.slice(0, 20)}`);
});
