// Unit tests for the ported pipeline classes (the web counterpart of the app's JVM unit tests).
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { SegmentAccumulator, MIN_SEGMENT_S, MAX_SEGMENT_S } from '../js/pipeline/segment_accumulator.js';
import { OnlineClusterer, cosineSimilarity, DEFAULT_SIMILARITY_THRESHOLD, DEFAULT_OVERFLOW_MARGIN } from '../js/pipeline/online_clusterer.js';
import { BlendedSlotDetector, BLEND_SCORE_BAR } from '../js/pipeline/blended_slot_detector.js';
import { SessionClusterer } from '../js/pipeline/session_clusterer.js';
import { SpeakerTimeAggregator } from '../js/pipeline/speaker_time_aggregator.js';
import { TurnTracker, TURN_GAP_MS, TURN_SILENCE_HINT_MS } from '../js/pipeline/turn_tracker.js';
import { dbfs, LoudnessMeter, LevelMeter, bandFor, Band, SILENCE_DBFS, SHOW_ABOVE_DB } from '../js/pipeline/loudness.js';
import { AdultChildClassifier, SLOT_ADULTS, SLOT_CHILDREN } from '../js/pipeline/adult_child.js';
import { VadStateMachine, getFramesCount, toFloatArray } from '../js/pipeline/vad_silero.js';
import { StreamingResampler } from '../js/pipeline/resample.js';
import { Fbank, melScale, fftInPlace } from '../js/pipeline/fbank.js';
import { EnrolmentCollector, meanEmbedding, TARGET_SPEECH_MS, MAX_WALL_MS } from '../js/pipeline/enrolment.js';
import { GroupPreset, thresholdFor, matchingPreset, SessionMode, showsLoudnessByDefault, usesEmbedder } from '../js/pipeline/session_mode.js';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const SR = 16000;
const FRAME = 512;

// ---------- deterministic pseudo-random vectors for clustering tests ----------
function rng(seed) {
  let s = seed >>> 0;
  return () => {
    s = (s * 1664525 + 1013904223) >>> 0;
    return s / 4294967296;
  };
}
function unit(dim, random) {
  const v = new Float32Array(dim);
  let n = 0;
  for (let i = 0; i < dim; i++) { v[i] = random() * 2 - 1; n += v[i] * v[i]; }
  n = Math.sqrt(n);
  for (let i = 0; i < dim; i++) v[i] /= n;
  return v;
}
function near(base, random, spread) {
  const v = new Float32Array(base.length);
  let n = 0;
  for (let i = 0; i < base.length; i++) { v[i] = base[i] + (random() * 2 - 1) * spread; n += v[i] * v[i]; }
  n = Math.sqrt(n);
  for (let i = 0; i < base.length; i++) v[i] /= n;
  return v;
}

describe('SegmentAccumulator', () => {
  const speech = new Int16Array(FRAME).fill(1000);
  test('a run shorter than MIN_SEGMENT_S is discarded when it ends', () => {
    const acc = new SegmentAccumulator(SR, FRAME);
    const framesUnderMin = Math.floor((MIN_SEGMENT_S * SR) / FRAME); // 9 frames = 4608 < 4800
    for (let i = 0; i < framesUnderMin; i++) assert.equal(acc.acceptFrame(speech, true), null);
    assert.equal(acc.acceptFrame(speech, false), null);
    assert.equal(acc.acceptFrame(speech, false), null);
  });
  test('a run at least MIN_SEGMENT_S is emitted when it ends naturally', () => {
    const acc = new SegmentAccumulator(SR, FRAME);
    for (let i = 0; i < 10; i++) assert.equal(acc.acceptFrame(speech, true), null);
    const seg = acc.acceptFrame(speech, false);
    assert.ok(seg instanceof Int16Array);
    assert.equal(seg.length, 10 * FRAME);
    assert.equal(seg[0], 1000);
  });
  test('an ongoing run is force-flushed at MAX_SEGMENT_S and accumulation continues', () => {
    const acc = new SegmentAccumulator(SR, FRAME);
    const framesToMax = Math.ceil((MAX_SEGMENT_S * SR) / FRAME); // 63 frames = 32256 >= 32000
    let emitted = null;
    let at = -1;
    for (let i = 0; i < 100; i++) {
      const r = acc.acceptFrame(speech, true);
      if (r && !emitted) { emitted = r; at = i + 1; }
    }
    assert.equal(at, framesToMax);
    assert.equal(emitted.length, framesToMax * FRAME);
    assert.ok(emitted.length <= MAX_SEGMENT_S * SR + FRAME);
    const tail = acc.acceptFrame(speech, false);
    assert.equal(tail.length, (100 - framesToMax) * FRAME);
  });
});

describe('OnlineClusterer', () => {
  const random = rng(7);
  test('matchThresholdAt: flat below the prior, drops by overflowMargin per speaker past it', () => {
    const c = new OnlineClusterer(3);
    assert.equal(c.matchThresholdAt(0), DEFAULT_SIMILARITY_THRESHOLD);
    assert.equal(c.matchThresholdAt(2), DEFAULT_SIMILARITY_THRESHOLD);
    assert.ok(Math.abs(c.matchThresholdAt(3) - (DEFAULT_SIMILARITY_THRESHOLD - DEFAULT_OVERFLOW_MARGIN)) < 1e-9);
    assert.ok(Math.abs(c.matchThresholdAt(4) - (DEFAULT_SIMILARITY_THRESHOLD - 2 * DEFAULT_OVERFLOW_MARGIN)) < 1e-9);
    c.similarityThreshold = 0.55; // live change (§19, §34.3)
    assert.equal(c.matchThresholdAt(1), 0.55);
  });
  test('assign: same voice joins, distinct voice opens a slot, running mean updates', () => {
    const c = new OnlineClusterer(3);
    const a = unit(192, random);
    const b = unit(192, random);
    assert.equal(c.assign(a), 0);
    assert.equal(c.assign(near(a, random, 0.02)), 0);
    assert.equal(c.assign(b), 1);
    assert.equal(c.numSpeakersFound, 2);
    const centroids = c.currentCentroids();
    assert.ok(cosineSimilarity(centroids.get(0), a) > 0.99);
    assert.equal(c.counts[0], 2);
  });
  test('seeding fills slots first, truncated to hardMaxSpeakers, and refuses after assign', () => {
    const c = new OnlineClusterer(2, { hardMaxSpeakers: 3 });
    const seeds = [unit(192, random), unit(192, random), unit(192, random), unit(192, random)];
    assert.equal(c.seed(seeds), 3);
    assert.equal(c.numSpeakersFound, 3);
    assert.equal(c.assign(near(seeds[1], random, 0.05)), 1);
    assert.throws(() => c.seed([unit(192, random)]), /before any assign/);
  });
  test('eviction at hardMaxSpeakers reclaims the evictable slot, else folds into nearest', () => {
    const c = new OnlineClusterer(2, { hardMaxSpeakers: 2 });
    const a = unit(192, random);
    const b = unit(192, random);
    const d = unit(192, random);
    c.assign(a); c.assign(b);
    assert.equal(c.assign(d, 1), 1);
    assert.equal(c.counts[1], 1);
    assert.ok(cosineSimilarity(c.centroids[1], d) > 0.999);
    const e = unit(192, random);
    const folded = c.assign(e, null);
    assert.ok(folded === 0 || folded === 1);
    assert.equal(c.numSpeakersFound, 2);
  });
  test('the count is a prior: a genuinely distinct fourth voice still gets a slot in a "3" session', () => {
    const c = new OnlineClusterer(3);
    const voices = [unit(192, random), unit(192, random), unit(192, random), unit(192, random)];
    for (const v of voices) c.assign(v);
    assert.equal(c.numSpeakersFound, 4);
  });
});

describe('BlendedSlotDetector', () => {
  const random = rng(11);
  test('one voice scores near zero, two voices sharing a row score above the bar', () => {
    const a = unit(192, random);
    const b = unit(192, random);
    const single = Array.from({ length: 40 }, () => near(a, random, 0.3));
    const merged = Array.from({ length: 40 }, (_, i) => near(i % 2 ? a : b, random, 0.3));
    const s1 = BlendedSlotDetector.score(single);
    const s2 = BlendedSlotDetector.score(merged);
    assert.ok(s1 !== null && s1 < BLEND_SCORE_BAR, `single ${s1}`);
    assert.ok(s2 !== null && s2 > BLEND_SCORE_BAR, `merged ${s2}`);
    assert.equal(BlendedSlotDetector.isBlended(single), false);
    assert.equal(BlendedSlotDetector.isBlended(merged), true);
  });
  test('too few segments or an unbalanced split cannot be judged', () => {
    const a = unit(192, random);
    assert.equal(BlendedSlotDetector.score(Array.from({ length: 9 }, () => near(a, random, 0.1))), null);
    const b = unit(192, random);
    const lopsided = [...Array.from({ length: 30 }, () => near(a, random, 0.05)), near(b, random, 0.05)];
    assert.equal(BlendedSlotDetector.score(lopsided), null);
    assert.equal(BlendedSlotDetector.isBlended(lopsided), false);
  });
  test('subsampling caps the work at 200 segments and keeps the verdict', () => {
    const a = unit(192, random);
    const b = unit(192, random);
    const merged = Array.from({ length: 1000 }, (_, i) => near(i % 2 ? a : b, random, 0.3));
    assert.equal(BlendedSlotDetector.isBlended(merged), true);
  });
});

describe('SessionClusterer', () => {
  const random = rng(5);
  test('blendedSlots groups by online slot; recluster keeps slot identities', () => {
    const sc = new SessionClusterer(3);
    const a = unit(192, random);
    const b = unit(192, random);
    const c = unit(192, random);
    for (let i = 0; i < 30; i++) {
      sc.add(near(a, random, 0.2), 1000, 0);
      sc.add(near(b, random, 0.2), 1000, 1);
      sc.add(near(i % 2 ? b : c, random, 0.2), 1000, 2);
    }
    assert.deepEqual([...sc.blendedSlots()], [2]);
    const totals = sc.recluster(true);
    assert.equal(totals.get(0), 30000);
    assert.ok(sc.numSpeakersFound >= 2);
    let sum = 0;
    for (const v of totals.values()) sum += v;
    assert.equal(sum, 90000);
  });
  test('below MIN_SEGMENTS_TO_CLUSTER the online totals are returned unchanged', () => {
    const sc = new SessionClusterer(2);
    sc.add(unit(192, random), 500, 0);
    sc.add(unit(192, random), 700, 1);
    const totals = sc.recluster(true);
    assert.equal(totals.get(0), 500);
    assert.equal(totals.get(1), 700);
  });
  test('past maxSegments durations still count against their online slot', () => {
    const sc = new SessionClusterer(2, { maxSegments: 3 });
    for (let i = 0; i < 5; i++) sc.add(unit(192, random), 100, 0);
    assert.equal(sc.bufferedSegments, 3);
    assert.equal(sc.currentTotals().get(0), 500);
  });
});

describe('SpeakerTimeAggregator', () => {
  test('adds, resets one slot, replaces all', () => {
    const agg = new SpeakerTimeAggregator();
    agg.addSegment(0, 500); agg.addSegment(0, 500); agg.addSegment(1, 300);
    assert.deepEqual(agg.snapshot(), { 0: 1000, 1: 300 });
    agg.resetSlot(0);
    assert.deepEqual(agg.snapshot(), { 1: 300 });
    agg.replaceAll(new Map([[2, 42]]));
    assert.deepEqual(agg.snapshot(), { 2: 42 });
  });
});

describe('TurnTracker (§34.5, port of TurnTracker.kt)', () => {
  test('consecutive same-slot segments within the gap form one turn; a gap or another slot ends it', () => {
    const t = new TurnTracker();
    assert.equal(t.addSegment(0, 1000, 1000), true); // start 0, end 1000
    assert.equal(t.addSegment(0, 1000, 2500), false); // start 1500, gap 500 < 2000
    assert.deepEqual(t.snapshot()[0].turns, 1);
    assert.equal(t.snapshot()[0].longestTurnMs, 2000);
    assert.equal(t.snapshot()[0].currentTurnMs, 2000);
    assert.equal(t.addSegment(0, 1000, 6000), true); // start 5000, gap 2500 -> new turn
    assert.equal(t.snapshot()[0].turns, 2);
    assert.equal(t.snapshot()[0].longestTurnMs, 2000);
    assert.equal(t.addSegment(1, 400, 6500), true); // backchannel from slot 1
    assert.equal(t.addSegment(0, 400, 7000), true); // slot 0 again: a new turn, 1 lay between
    const s = t.snapshot();
    assert.equal(s[0].turns, 3);
    assert.equal(s[1].turns, 1);
    assert.equal(s[1].currentTurnMs, 0); // slot 1 no longer holds the floor
    assert.equal(s[0].currentTurnMs, 400);
    assert.equal(s[0].lastHeardAtMs, 7000);
    assert.equal(s[0].lastTurnStartedAtMs, 6600);
  });
  test('gap is measured start-to-previous-end with TURN_GAP_MS exclusive', () => {
    const t = new TurnTracker();
    t.addSegment(0, 1000, 1000);
    assert.equal(t.addSegment(0, 500, 1000 + TURN_GAP_MS + 500), true); // gap exactly 2000 -> new
    const u = new TurnTracker();
    u.addSegment(0, 1000, 1000);
    assert.equal(u.addSegment(0, 500, 1000 + TURN_GAP_MS - 1 + 500), false); // gap 1999 -> same
  });
  test('quiet hint: >= 1 turn, none for 5 minutes, while another slot started a turn in that window', () => {
    const t = new TurnTracker();
    t.addSegment(0, 1000, 1000); // slot 0 ends at 1000
    t.addSegment(1, 1000, 3000); // slot 1 turn started at 2000
    const now = 1000 + TURN_SILENCE_HINT_MS;
    assert.deepEqual([...t.slotsWithoutTurnFor(TURN_SILENCE_HINT_MS, now)], [0]);
    assert.deepEqual([...t.slotsWithoutTurnFor(TURN_SILENCE_HINT_MS, now - 1)], []);
    // a break: nobody spoke for the whole window -> slot 0 is not flagged
    assert.deepEqual([...t.slotsWithoutTurnFor(TURN_SILENCE_HINT_MS, 3000 + TURN_SILENCE_HINT_MS + 1)], []);
  });
  test('resetSlot forgets an evicted slot', () => {
    const t = new TurnTracker();
    t.addSegment(0, 1000, 1000);
    t.resetSlot(0);
    assert.deepEqual(t.snapshot(), {});
    assert.equal(t.lastSlot, null);
  });
});

describe('Loudness (§34.5, ports of LoudnessMeter.kt and LevelMeter.kt)', () => {
  test('dbfs: full scale is 0 dBFS, half scale is -6 dB, silence floors at -100', () => {
    const full = new Int16Array(1600).fill(32768 - 1);
    assert.ok(Math.abs(dbfs(full)) < 0.001);
    const half = new Int16Array(1600).fill(16384);
    assert.ok(Math.abs(dbfs(half) - 20 * Math.log10(0.5)) < 1e-6);
    assert.equal(dbfs(new Int16Array(1600)), SILENCE_DBFS);
    assert.equal(dbfs(new Int16Array(0)), SILENCE_DBFS);
  });
  test('per-slot duration-weighted mean and the relative dB; the UI applies the 3 dB rule', () => {
    const l = new LoudnessMeter();
    l.addSegment(0, -20, 1000);
    l.addSegment(0, -30, 3000); // weighted mean -27.5
    l.addSegment(1, -20, 4000);
    l.addSegment(2, -20, 0); // ignored
    l.addSegment(2, NaN, 1000); // ignored
    assert.ok(Math.abs(l.slotMeanDb(0) - -27.5) < 1e-9);
    assert.ok(Math.abs(l.sessionMeanDb() - -23.75) < 1e-9);
    assert.ok(Math.abs(l.relativeDb(0) - -3.75) < 1e-9);
    assert.ok(Math.abs(l.relativeDb(1) - 3.75) < 1e-9);
    assert.equal(l.relativeDb(2), null);
    assert.deepEqual(Object.keys(l.relativeDbSnapshot()), ['0', '1']);
    assert.ok(Math.abs(l.relativeDb(1)) >= SHOW_ABOVE_DB);
    l.resetSlot(1);
    assert.ok(Math.abs(l.sessionMeanDb() - -27.5) < 1e-9);
  });
  test('LevelMeter: 300 ms EMA on power, bands around the line, fraction above', () => {
    const m = new LevelMeter(32, { lineDb: -18 });
    assert.ok(Math.abs(m.alpha - (1 - Math.exp(-32 / 300))) < 1e-12);
    const loud = new Int16Array(512).fill(Math.round(32768 * Math.pow(10, -12 / 20)));
    const quiet = new Int16Array(512).fill(Math.round(32768 * Math.pow(10, -40 / 20)));
    m.acceptFrame(loud);
    assert.ok(Math.abs(m.levelDb - -12) < 0.01); // first frame seeds the EMA
    assert.equal(m.band(), Band.ABOVE);
    for (let i = 0; i < 200; i++) m.acceptFrame(quiet);
    assert.ok(Math.abs(m.levelDb - -40) < 0.5);
    assert.equal(m.band(), Band.BELOW);
    assert.ok(m.fractionAboveLine > 0 && m.fractionAboveLine < 0.1);
    assert.equal(bandFor(-21, -18), Band.NEAR);
    assert.equal(bandFor(-24.01, -18), Band.BELOW);
    assert.equal(bandFor(-18, -18), Band.ABOVE);
    // time constant: after ~300 ms (9 frames of 32 ms) of a step, ~63 %
    const e = new LevelMeter(32);
    e.acceptFrame(new Int16Array(512));
    const step = new Int16Array(512).fill(10000);
    for (let i = 0; i < 9; i++) e.acceptFrame(step);
    const reached = e.emaPower / (10000 * 10000);
    assert.ok(reached > 0.55 && reached < 0.7, `reached ${reached}`);
  });
});

describe('Adult/child classifier (§34.6, port of AdultChildClassifier.kt)', () => {
  const synthetic = { model_id: 'eres2net-voxceleb-16k-v1', weights: Array.from({ length: 192 }, (_, i) => (i === 0 ? 4 : 0)), bias: -1, threshold: 0.5 };
  test('p(child) = sigmoid(w.x_normalised + b), class slot by threshold', () => {
    const c = AdultChildClassifier.fromJson(synthetic);
    assert.ok(c);
    assert.equal(c.dim, 192);
    const x = new Float32Array(192); x[0] = 5; // normalises to e_0
    assert.ok(Math.abs(c.probabilityChild(x) - 1 / (1 + Math.exp(-(4 - 1)))) < 1e-12);
    assert.equal(c.isChild(x), true);
    assert.equal(c.classSlot(x), SLOT_CHILDREN);
    const y = new Float32Array(192); y[1] = 3; // orthogonal: sigmoid(-1) = 0.27
    assert.equal(c.classSlot(y), SLOT_ADULTS);
    const z = new Float32Array(192); z[0] = -1;
    assert.equal(c.isChild(z), false);
  });
  test('threshold defaults to 0.5; foreign model returns null; malformed throws; tryLoad never throws', () => {
    assert.equal(AdultChildClassifier.fromJson({ ...synthetic, threshold: undefined }).threshold, 0.5);
    assert.equal(AdultChildClassifier.fromJson({ ...synthetic, model_id: 'titanet-small' }), null);
    assert.throws(() => AdultChildClassifier.fromJson({ ...synthetic, weights: 'nope' }));
    assert.throws(() => AdultChildClassifier.fromJson({ ...synthetic, threshold: 1.5 }));
    assert.throws(() => AdultChildClassifier.fromJson({ ...synthetic, bias: NaN }));
    assert.equal(AdultChildClassifier.tryLoad(null), null);
    assert.equal(AdultChildClassifier.tryLoad({ ...synthetic, weights: [] }), null);
  });
  test('the shipped weights (web/models) reproduce the harness examples to 1e-6; unnormalised input does not', () => {
    const weightsPath = fileURLToPath(new URL('../models/adult_child_logreg.json', import.meta.url));
    const examplesPath = fileURLToPath(new URL('./fixtures/adult_child_logreg_examples.json', import.meta.url));
    assert.ok(existsSync(weightsPath), 'web/models/adult_child_logreg.json is committed and must exist');
    const weights = JSON.parse(readFileSync(weightsPath, 'utf8'));
    const examples = JSON.parse(readFileSync(examplesPath, 'utf8'));
    const c = AdultChildClassifier.tryLoad(weights);
    assert.ok(c, 'weights file present but not usable with this embedding model');
    assert.equal(c.modelId, 'eres2net-voxceleb-16k-v1');
    assert.equal(c.dim, 192);
    assert.equal(examples.model_id, weights.model_id);
    assert.equal(c.threshold, examples.threshold);
    assert.equal(examples.examples.length, 3);
    for (const ex of examples.examples) {
      const x = Float32Array.from(ex.embedding_raw);
      const p = c.probabilityChild(x);
      assert.ok(Math.abs(p - ex.p_child) <= 1e-6, `${ex.source}: got ${p}, expected ${ex.p_child}`);
      assert.equal(c.isChild(x), ex.p_child >= examples.threshold);
      // the weights apply to the L2-normalised embedding: feeding the raw vector must NOT match
      let z = c.bias;
      for (let i = 0; i < 192; i++) z += c.weights[i] * x[i];
      const unnormalised = 1 / (1 + Math.exp(-z));
      assert.ok(Math.abs(unnormalised - ex.p_child) > 1e-6, `${ex.source}: skipping normalisation still matched (${unnormalised})`);
    }
  });
});

describe('Enrolment (§34.4, port of EnrolmentRecorder.kt core)', () => {
  test('meanEmbedding is the element-wise mean', () => {
    const m = meanEmbedding([Float32Array.from([1, 2]), Float32Array.from([3, 4])]);
    assert.deepEqual(Array.from(m), [2, 3]);
    assert.throws(() => meanEmbedding([]));
  });
  test('stops at 3 s of VAD speech, embeds <= 2 s chunks, seeds with their mean', async () => {
    const seen = [];
    const embed = async (segment) => { seen.push(segment.length); const e = new Float32Array(192); e[0] = seen.length; return e; };
    const c = new EnrolmentCollector(embed);
    const speech = new Int16Array(512).fill(500);
    let now = 0;
    let done = false;
    let frames = 0;
    while (!done) {
      done = c.acceptFrame(speech, true, now);
      now += 32;
      frames++;
    }
    assert.equal(frames, Math.ceil(TARGET_SPEECH_MS / 32)); // 94 frames
    const result = await c.finish();
    assert.ok(result);
    assert.equal(result.speechMs, frames * 32);
    assert.equal(result.chunks, 2); // one forced 2 s chunk + the flushed remainder (~1 s)
    assert.deepEqual(seen, [63 * 512, (frames - 63) * 512]);
    assert.equal(result.seed[0], 1.5);
  });
  test('gives up after 8 s of wall time and returns null when nothing was usable', async () => {
    const c = new EnrolmentCollector(async () => null);
    const silence = new Int16Array(512);
    let now = 0;
    let done = false;
    while (!done) { done = c.acceptFrame(silence, false, now); now += 32; }
    assert.ok(now >= MAX_WALL_MS);
    assert.equal(await c.finish(), null);
  });
});

describe('Session modes and presets (§34.2, §34.3)', () => {
  test('presets map to the measured thresholds; CUSTOM keeps the knob', () => {
    assert.equal(thresholdFor(GroupPreset.ADULTS, 0.9), 0.4);
    assert.equal(thresholdFor(GroupPreset.MIXED, 0.9), 0.5);
    assert.equal(thresholdFor(GroupPreset.CHILDREN, 0.9), 0.55);
    assert.equal(thresholdFor(GroupPreset.CUSTOM, 0.33), 0.33);
    assert.equal(thresholdFor(GroupPreset.CUSTOM, 1.7), 1);
    assert.equal(matchingPreset(0.55), GroupPreset.CHILDREN);
    assert.equal(matchingPreset(0.42), GroupPreset.CUSTOM);
  });
  test('mode properties', () => {
    assert.equal(showsLoudnessByDefault(SessionMode.VOICES), false);
    assert.equal(showsLoudnessByDefault(SessionMode.LEVEL_ONLY), true);
    assert.equal(usesEmbedder(SessionMode.LEVEL_ONLY), false);
    assert.equal(usesEmbedder(SessionMode.ADULTS_VS_CHILDREN), true);
  });
});

describe('VAD state machine (model-free part of the port)', () => {
  test('getFramesCount uses truncating integer division at each step', () => {
    assert.equal(getFramesCount(16000, 512, 50), 1);
    assert.equal(getFramesCount(16000, 512, 300), 9);
    assert.equal(getFramesCount(16000, 512, 0), 0);
  });
  test('toFloatArray divides by 32767, not 32768', () => {
    const f = toFloatArray(new Int16Array([32767, -32768, 0]));
    assert.equal(f[0], 1);
    assert.ok(f[1] < -1);
  });
  test('hang-time semantics: 1 speech frame to confirm, 9 silence frames to release, hangover returns true', () => {
    const sm = new VadStateMachine({ sampleRate: 16000, frameSize: 512, speechDurationMs: 50, silenceDurationMs: 300 });
    assert.equal(sm.isContinuousSpeech(true), false);
    assert.equal(sm.isContinuousSpeech(true), true);
    for (let i = 0; i < 9; i++) assert.equal(sm.isContinuousSpeech(false), true, `hangover frame ${i}`);
    assert.equal(sm.isContinuousSpeech(false), false);
    assert.equal(sm.isContinuousSpeech(true), false);
  });
});

describe('Fbank front end (sanity; parity is in embedding_parity.test.mjs)', () => {
  test('mel scale, frame geometry, FFT of an impulse', () => {
    assert.ok(Math.abs(melScale(1000) - 1127 * Math.log(1 + 1000 / 700)) < 1e-9);
    const fb = new Fbank();
    assert.equal(fb.windowSize, 400);
    assert.equal(fb.windowShift, 160);
    assert.equal(fb.paddedWindowSize, 512);
    assert.equal(fb.melBanks.length, 80);
    assert.equal(fb.numFrames(16000), 100);
    assert.equal(fb.numFrames(160), 1);
    assert.equal(fb.numFrames(79), 0);
    const re = new Float64Array(8); re[0] = 1; const im = new Float64Array(8);
    fftInPlace(re, im);
    for (let i = 0; i < 8; i++) { assert.ok(Math.abs(re[i] - 1) < 1e-12); assert.ok(Math.abs(im[i]) < 1e-12); }
    const feats = fb.compute(new Float32Array(16000).map((_, i) => Math.sin((2 * Math.PI * 440 * i) / 16000)));
    assert.equal(feats.frames, 100);
    assert.equal(feats.data.length, 8000);
    assert.ok(feats.data.every(Number.isFinite));
  });
});

describe('StreamingResampler', () => {
  test('48 kHz -> 16 kHz keeps a 1 kHz tone at 1 kHz with small error', () => {
    const r = new StreamingResampler(48000, 16000);
    const chunks = [];
    for (let c = 0; c < 10; c++) {
      const input = new Float32Array(4800);
      for (let i = 0; i < 4800; i++) input[i] = Math.sin((2 * Math.PI * 1000 * (c * 4800 + i)) / 48000);
      chunks.push(r.process(input));
    }
    const out = Float32Array.from(chunks.flatMap((x) => Array.from(x)));
    assert.ok(out.length > 15000 && out.length <= 16000, `got ${out.length}`);
    let err = 0;
    let n = 0;
    for (let i = 200; i < out.length; i++) { err += Math.abs(out[i] - Math.sin((2 * Math.PI * 1000 * i) / 16000)); n++; }
    assert.ok(err / n < 0.02, `mean abs error ${err / n}`);
  });
  test('identity when rates match', () => {
    const r = new StreamingResampler(16000, 16000);
    assert.deepEqual(Array.from(r.process(new Float32Array([1, 2, 3]))), [1, 2, 3]);
  });
});
