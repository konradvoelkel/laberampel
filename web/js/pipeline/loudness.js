// Ports of app/.../LoudnessMeter.kt and app/.../LevelMeter.kt (DEVELOPMENT_PLAN.md §34.5).
//
// LoudnessMeter: RMS over each segment's int16 samples in dBFS, a duration-weighted mean per
// slot, and the difference of that mean to the duration-weighted session mean. Only the relative
// number is ever shown ("louder than the group by 4 dB"), only past SHOW_ABOVE_DB, and only when
// the person asked for it: microphones apply automatic gain unevenly and a nearer person is a
// louder one, so this is a hint, never a measurement.
//
// LevelMeter: the level-only mode's meter. RMS power per frame smoothed by an EMA with a 300 ms
// time constant, in dBFS; the "too loud" line and how many frames sat above it (whether or not
// anyone was speaking: the question in a classroom is how loud the room is).

export const SHOW_ABOVE_DB = 3;
export const SILENCE_DBFS = -100;
export const TIME_CONSTANT_MS = 300;
export const BAND_WIDTH_DB = 6;
export const DEFAULT_TOO_LOUD_LINE_DB = -18;
export const MIN_LINE_DB = -60;
export const MAX_LINE_DB = 0;
const FULL_SCALE_POWER = 32768 * 32768;

/** RMS of int16 samples in dBFS: 20*log10(rms / 32768), floored at SILENCE_DBFS. */
export function dbfs(samples, length = samples.length) {
  if (length <= 0) return SILENCE_DBFS;
  let sumSquares = 0;
  for (let i = 0; i < length; i++) sumSquares += samples[i] * samples[i];
  const rms = Math.sqrt(sumSquares / length);
  if (rms <= 0) return SILENCE_DBFS;
  return Math.max(SILENCE_DBFS, 20 * Math.log10(rms / 32768));
}

export class LoudnessMeter {
  constructor() {
    this.slots = new Map(); // slot -> { weightedDbSum, weightMs }
    this.sessionWeightedDbSum = 0;
    this.sessionWeightMs = 0;
  }

  addSegment(slot, dbfsValue, durationMs) {
    if (durationMs <= 0 || !Number.isFinite(dbfsValue)) return;
    const state = this.slots.get(slot) ?? { weightedDbSum: 0, weightMs: 0 };
    state.weightedDbSum += dbfsValue * durationMs;
    state.weightMs += durationMs;
    this.slots.set(slot, state);
    this.sessionWeightedDbSum += dbfsValue * durationMs;
    this.sessionWeightMs += durationMs;
  }

  resetSlot(slot) {
    const removed = this.slots.get(slot);
    if (!removed) return;
    this.slots.delete(slot);
    this.sessionWeightedDbSum -= removed.weightedDbSum;
    this.sessionWeightMs -= removed.weightMs;
  }

  reset() {
    this.slots.clear();
    this.sessionWeightedDbSum = 0;
    this.sessionWeightMs = 0;
  }

  slotMeanDb(slot) {
    const s = this.slots.get(slot);
    return s ? s.weightedDbSum / s.weightMs : null;
  }

  sessionMeanDb() {
    return this.sessionWeightMs === 0 ? null : this.sessionWeightedDbSum / this.sessionWeightMs;
  }

  /** How far one slot's mean sits from the session's mean, in dB (positive = louder). */
  relativeDb(slot) {
    const slotMean = this.slotMeanDb(slot);
    const session = this.sessionMeanDb();
    if (slotMean === null || session === null) return null;
    return slotMean - session;
  }

  /** slot -> relativeDb for every slot with speech. */
  relativeDbSnapshot() {
    const out = {};
    for (const slot of this.slots.keys()) {
      const r = this.relativeDb(slot);
      if (r !== null) out[slot] = r;
    }
    return out;
  }
}

export const Band = Object.freeze({ BELOW: 'BELOW', NEAR: 'NEAR', ABOVE: 'ABOVE' });

/** Green below line - BAND_WIDTH_DB, amber within, red above. */
export function bandFor(levelDb, lineDb) {
  if (levelDb >= lineDb) return Band.ABOVE;
  if (levelDb >= lineDb - BAND_WIDTH_DB) return Band.NEAR;
  return Band.BELOW;
}

export class LevelMeter {
  constructor(frameMs, { timeConstantMs = TIME_CONSTANT_MS, lineDb = DEFAULT_TOO_LOUD_LINE_DB } = {}) {
    this.alpha = 1 - Math.exp(-(frameMs / timeConstantMs));
    this.emaPower = 0;
    this.primed = false;
    this.lineDb = lineDb;
    this.levelDb = SILENCE_DBFS;
    this.framesSeen = 0;
    this.framesAboveLine = 0;
  }

  /** Feeds one frame and returns the smoothed level in dBFS. */
  acceptFrame(frame, length = frame.length) {
    let sumSquares = 0;
    for (let i = 0; i < length; i++) sumSquares += frame[i] * frame[i];
    const power = length > 0 ? sumSquares / length : 0;
    this.emaPower = this.primed ? this.emaPower + this.alpha * (power - this.emaPower) : power;
    this.primed = true;
    const db = this.emaPower <= 0 ? SILENCE_DBFS : Math.max(SILENCE_DBFS, 10 * Math.log10(this.emaPower / FULL_SCALE_POWER));
    this.levelDb = db;
    this.framesSeen += 1;
    if (db >= this.lineDb) this.framesAboveLine += 1;
    return db;
  }

  get fractionAboveLine() {
    return this.framesSeen === 0 ? 0 : this.framesAboveLine / this.framesSeen;
  }

  band() {
    return bandFor(this.levelDb, this.lineDb);
  }
}
