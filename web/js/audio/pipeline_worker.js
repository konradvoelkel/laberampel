// The web counterpart of app/.../AudioCaptureService.kt's capture loop, in a dedicated Worker so
// the UI never stalls: Silero VAD gates every 512-sample frame; completed speech segments
// (0.3-2 s, SegmentAccumulator) go through the embedder and OnlineClusterer (Voices) or the
// adult/child classifier (Adults vs children); the level-only mode never loads the embedder.
// Turns, loudness and the blended-row detector ride on the same segment stream. Everything lives
// in this worker's memory for the session and is dropped with it; nothing is written anywhere.
//
// Protocol (main -> worker): init, audioPort, frames, start, stop, enrol, cancelEnrol,
// setThreshold, setVadMode, setLine, lineToCurrent, setChime.
// (worker -> main): ready, error, state, enrolProgress, enrolled, enrolFailed, chime, lineSet.
import { configureOrt, createSession, loadModelBytes } from '../pipeline/ort.js';
import { VadSilero } from '../pipeline/vad_silero.js';
import { SpeakerEmbedder, MODEL_ASSET_NAME } from '../pipeline/embedder.js';
import { SegmentAccumulator } from '../pipeline/segment_accumulator.js';
import { OnlineClusterer, DEFAULT_HARD_MAX_SPEAKERS, cosineSimilarity } from '../pipeline/online_clusterer.js';
import { SessionClusterer } from '../pipeline/session_clusterer.js';
import { SpeakerTimeAggregator } from '../pipeline/speaker_time_aggregator.js';
import { TurnTracker, TURN_SILENCE_HINT_MS } from '../pipeline/turn_tracker.js';
import { LoudnessMeter, LevelMeter, dbfs, DEFAULT_TOO_LOUD_LINE_DB } from '../pipeline/loudness.js';
import { AdultChildClassifier, SLOT_ADULTS, CLASSIFIER_ASSET_NAME } from '../pipeline/adult_child.js';
import { EnrolmentCollector } from '../pipeline/enrolment.js';
import { SessionMode, usesEmbedder } from '../pipeline/session_mode.js';

const SAMPLE_RATE = 16000;
const FRAME_SIZE = 512;
const FRAME_MS = (FRAME_SIZE * 1000) / SAMPLE_RATE;
// AudioCaptureService's values (§28): Silero defaults for hang time; blend check cadence; the
// eviction cutoff (equal to the display cutoff by construction); chime rate limit.
const SPEECH_DURATION_MS = 50;
const SILENCE_DURATION_MS = 300;
const BLEND_CHECK_INTERVAL_MS = 20000;
export const EVICTABLE_SLOT_DURATION_MS = 2000;
const CHIME_MIN_INTERVAL_MS = 3000;
const STATE_INTERVAL_MS = 250;
/** If the machine cannot keep up, drop the oldest queued audio rather than lag forever. */
const MAX_QUEUED_FRAMES = Math.round(5000 / FRAME_MS);

let ort = null;
let vadSession = null;
let embedderSession = null;
let vad = null;
let embedder = null;
let classifier = null;
let classifierAvailable = false;

const session = {
  mode: SessionMode.VOICES,
  running: false,
  startedAtMs: 0,
  stoppedAtMs: 0,
  expectedSpeakers: 3,
  threshold: 0.4,
  accumulator: null,
  clusterer: null,
  sessionClusterer: null,
  aggregator: new SpeakerTimeAggregator(),
  turns: new TurnTracker(),
  loudness: new LoudnessMeter(),
  levelMeter: null,
  chime: false,
  lastChimeAtMs: 0,
  lastBlendCheckAtMs: 0,
  blended: new Set(),
  enrolledSlotCount: 0,
  isSpeech: false,
  currentSlot: null,
  overloaded: false,
};

let enrolment = null; // { tile, collector }
const queue = [];
let draining = false;
let lastStateAtMs = 0;

function post(message, transfer) {
  self.postMessage(message, transfer);
}

function now() {
  return performance.now();
}

// ------------------------------------------------------------------------------------ init
// The worker knows where it lives: web/js/audio/ -> web/vendor/ and web/models/.
const VENDOR_BASE = new URL('../../vendor/', import.meta.url);
const MODELS_BASE = new URL('../../models/', import.meta.url);

async function init({ mode }) {
  ort = configureOrt();
  const base = VENDOR_BASE;
  if (!vadSession) vadSession = await createSession(await loadModelBytes(new URL('models/silero_vad.onnx', base)));
  vad = new VadSilero(vadSession, ort, { sampleRate: SAMPLE_RATE, frameSize: FRAME_SIZE, mode: session.vadMode ?? 'NORMAL', speechDurationMs: SPEECH_DURATION_MS, silenceDurationMs: SILENCE_DURATION_MS });
  if (usesEmbedder(mode) && !embedderSession) {
    embedderSession = await createSession(await loadModelBytes(new URL(`models/${MODEL_ASSET_NAME}`, base)));
  }
  embedder = embedderSession ? new SpeakerEmbedder(embedderSession, ort) : null;
  if (classifier === null) {
    try {
      const response = await fetch(new URL(CLASSIFIER_ASSET_NAME, MODELS_BASE));
      classifier = response.ok ? AdultChildClassifier.tryLoad(await response.json()) : null;
    } catch {
      classifier = null;
    }
    classifierAvailable = classifier !== null;
  }
  post({ type: 'ready', classifierAvailable, embedderLoaded: embedder !== null });
}

// ------------------------------------------------------------------------------------ session
function resetSession() {
  session.accumulator = new SegmentAccumulator(SAMPLE_RATE, FRAME_SIZE);
  session.aggregator.reset();
  session.turns.reset();
  session.loudness.reset();
  session.blended = new Set();
  session.isSpeech = false;
  session.currentSlot = null;
  session.overloaded = false;
  session.clusterer = null;
  session.sessionClusterer = null;
  session.levelMeter = null;
  session.enrolledSlotCount = 0;
  vad?.stateMachine.reset();
}

function start({ mode, expectedSpeakers, threshold, vadMode, seeds, lineDb, chime }) {
  resetSession();
  session.mode = mode;
  session.expectedSpeakers = expectedSpeakers;
  session.threshold = threshold;
  session.chime = !!chime;
  if (vadMode) vad.setMode(vadMode);
  if (mode === SessionMode.LEVEL_ONLY) {
    session.levelMeter = new LevelMeter(FRAME_MS, { lineDb: lineDb ?? DEFAULT_TOO_LOUD_LINE_DB });
  } else if (mode === SessionMode.VOICES) {
    session.clusterer = new OnlineClusterer(expectedSpeakers, { similarityThreshold: threshold });
    session.sessionClusterer = new SessionClusterer(expectedSpeakers);
    // Enrolment seeds (§34.4) in tile order, count 1 each; remembered profiles would follow
    // (not in the browser app). Non-finite seeds are dropped like the service does.
    const finite = (seeds ?? []).filter((s) => s && Array.from(s).every(Number.isFinite));
    session.enrolledSlotCount = session.clusterer.seed(finite.map((s) => Float32Array.from(s)));
  }
  session.startedAtMs = now();
  session.lastBlendCheckAtMs = session.startedAtMs;
  session.running = true;
  postState(true);
}

function stop() {
  session.running = false;
  session.stoppedAtMs = now();
  session.isSpeech = false;
  session.currentSlot = null;
  postState(true);
}

/** AudioCaptureService.findEvictableSlot: the least-spoken unprotected slot, only if it has
 * under EVICTABLE_SLOT_DURATION_MS of speech; enrolled slots are protected. */
function findEvictableSlot(slotsInUse) {
  let candidate = null;
  let least = Infinity;
  for (let slot = 0; slot < slotsInUse; slot++) {
    if (slot < session.enrolledSlotCount) continue;
    const ms = session.aggregator.durationsMs.get(slot) ?? 0;
    if (ms < least) { least = ms; candidate = slot; }
  }
  return candidate !== null && least < EVICTABLE_SLOT_DURATION_MS ? candidate : null;
}

async function processFrame(frame) {
  const isSpeech = await vad.isSpeech(frame);
  const t = now();

  if (enrolment) {
    const done = enrolment.collector.acceptFrame(frame, isSpeech, t);
    if (isSpeech) post({ type: 'enrolProgress', tile: enrolment.tile, speechMs: enrolment.collector.speechMs });
    if (done) await finishEnrolment();
    return;
  }
  if (!session.running) return;

  session.isSpeech = isSpeech;
  if (!isSpeech) session.currentSlot = null;

  if (session.levelMeter) {
    const meter = session.levelMeter;
    const wasAbove = meter.levelDb >= meter.lineDb;
    const db = meter.acceptFrame(frame);
    if (session.chime && !wasAbove && db >= meter.lineDb && t - session.lastChimeAtMs >= CHIME_MIN_INTERVAL_MS) {
      session.lastChimeAtMs = t;
      post({ type: 'chime' });
    }
    postState(false);
    return;
  }

  const segment = session.accumulator.acceptFrame(frame, isSpeech);
  if (segment && embedder) {
    const embedding = await embedder.embed(segment, SAMPLE_RATE);
    if (embedding) {
      const durationMs = Math.round((segment.length * 1000) / SAMPLE_RATE);
      const arrival = now();
      let slot;
      if (session.clusterer) {
        const evictable = findEvictableSlot(session.clusterer.numSpeakersFound);
        slot = session.clusterer.assign(embedding, evictable);
        if (slot === evictable) {
          session.aggregator.resetSlot(slot);
          session.turns.resetSlot(slot);
          session.loudness.resetSlot(slot);
        }
      } else {
        // Adults vs children (§34.6): the class is the slot. No clustering, nothing to evict.
        slot = classifier ? classifier.classSlot(embedding) : SLOT_ADULTS;
      }
      session.aggregator.addSegment(slot, durationMs);
      session.turns.addSegment(slot, durationMs, arrival);
      session.loudness.addSegment(slot, dbfs(segment), durationMs);
      session.currentSlot = slot;
      if (session.sessionClusterer) {
        session.sessionClusterer.add(embedding, durationMs, slot);
        if (arrival - session.lastBlendCheckAtMs >= BLEND_CHECK_INTERVAL_MS) {
          session.lastBlendCheckAtMs = arrival;
          // Union, never replacement (§30.11): a flag is advisory and is not withdrawn mid-session.
          for (const s of session.sessionClusterer.blendedSlots()) session.blended.add(s);
        }
      }
      postState(true);
      return;
    }
  }
  postState(false);
}

function postState(force) {
  const t = now();
  if (!force && t - lastStateAtMs < STATE_INTERVAL_MS) return;
  lastStateAtMs = t;
  const end = session.running ? t : session.stoppedAtMs;
  const state = {
    type: 'state',
    running: session.running,
    mode: session.mode,
    elapsedMs: session.startedAtMs ? Math.max(0, end - session.startedAtMs) : 0,
    isSpeech: session.isSpeech,
    currentSlot: session.currentSlot,
    durations: session.aggregator.snapshot(),
    turns: session.turns.snapshot(),
    loudness: session.loudness.relativeDbSnapshot(),
    blended: [...session.blended],
    quiet: [...session.turns.slotsWithoutTurnFor(TURN_SILENCE_HINT_MS, t)],
    numSpeakersFound: session.clusterer?.numSpeakersFound ?? 0,
    hardMaxSpeakers: DEFAULT_HARD_MAX_SPEAKERS,
    enrolledSlotCount: session.enrolledSlotCount,
    classifierAvailable,
    overloaded: session.overloaded,
    vadConfidence: vad?.lastConfidence ?? 0,
    level: session.levelMeter
      ? { levelDb: session.levelMeter.levelDb, lineDb: session.levelMeter.lineDb, band: session.levelMeter.band(), fractionAbove: session.levelMeter.fractionAboveLine }
      : null,
  };
  post(state);
}

// ------------------------------------------------------------------------------------ enrolment
function beginEnrolment(tile) {
  if (!embedder) { post({ type: 'enrolFailed', tile, reason: 'no-embedder' }); return; }
  const embed = (segment) => embedder.embed(segment, SAMPLE_RATE);
  enrolment = { tile, collector: new EnrolmentCollector(embed, { sampleRate: SAMPLE_RATE, frameSize: FRAME_SIZE }) };
  vad.stateMachine.reset();
}

async function finishEnrolment() {
  const current = enrolment;
  enrolment = null;
  if (!current) return;
  const result = await current.collector.finish();
  if (result) post({ type: 'enrolled', tile: current.tile, seed: result.seed, speechMs: result.speechMs, chunks: result.chunks });
  else post({ type: 'enrolFailed', tile: current.tile, reason: 'nothing-usable' });
}

// ------------------------------------------------------------------------------------ frames
function enqueueFrames(frames) {
  for (let i = 0; i + FRAME_SIZE <= frames.length; i += FRAME_SIZE) queue.push(frames.subarray(i, i + FRAME_SIZE));
  if (queue.length > MAX_QUEUED_FRAMES) {
    queue.splice(0, queue.length - MAX_QUEUED_FRAMES);
    session.overloaded = true;
  }
  drain();
}

async function drain() {
  if (draining) return;
  draining = true;
  try {
    while (queue.length) {
      const frame = queue.shift();
      if (!vad) continue;
      if (!session.running && !enrolment) continue; // idle: the mic is open for enrolment only
      try {
        await processFrame(frame);
      } catch (e) {
        post({ type: 'error', message: String(e?.message ?? e) });
      }
    }
  } finally {
    draining = false;
  }
}

function handleAudioMessage(e) {
  if (e.data?.type === 'frames') enqueueFrames(e.data.frames);
}

self.onmessage = async (e) => {
  const m = e.data;
  try {
    switch (m.type) {
      case 'init':
        session.vadMode = m.vadMode;
        await init(m);
        break;
      case 'audioPort':
        m.port.onmessage = handleAudioMessage;
        break;
      case 'frames':
        enqueueFrames(m.frames);
        break;
      case 'start':
        start(m);
        break;
      case 'stop':
        stop();
        break;
      case 'enrol':
        beginEnrolment(m.tile);
        break;
      case 'cancelEnrol':
        enrolment = null;
        break;
      case 'setThreshold':
        session.threshold = m.value;
        if (session.clusterer) session.clusterer.similarityThreshold = m.value;
        break;
      case 'setVadMode':
        session.vadMode = m.mode;
        vad?.setMode(m.mode);
        break;
      case 'setLine':
        if (session.levelMeter) session.levelMeter.lineDb = m.lineDb;
        break;
      case 'lineToCurrent':
        if (session.levelMeter) {
          session.levelMeter.lineDb = session.levelMeter.levelDb;
          post({ type: 'lineSet', lineDb: session.levelMeter.lineDb });
          postState(true);
        }
        break;
      case 'setChime':
        session.chime = !!m.enabled;
        break;
      default:
        break;
    }
  } catch (err) {
    post({ type: 'error', message: String(err?.message ?? err), fatal: m.type === 'init' });
  }
};

export { cosineSimilarity }; // re-export keeps the module graph explicit for the no-network test
