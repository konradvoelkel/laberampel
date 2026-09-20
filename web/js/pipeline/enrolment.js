// Port of the frame-driven core of app/.../EnrolmentRecorder.kt: session-only enrolment, "say
// your name" (DEVELOPMENT_PLAN.md §34.4). The same VAD gates it, the same SegmentAccumulator cuts
// it into <= 2 s segments, the same embedder embeds each, until TARGET_SPEECH_MS of VAD speech has
// accumulated or MAX_WALL_MS has passed, whichever first. The seed is the mean of the chunk
// embeddings. It lives in the caller's memory and nowhere else.
//
// The Kotlin class owns its microphone; here the worker owns it and feeds frames in, so this is
// a small state machine: `acceptFrame(frame, isSpeech, nowMs)` returns true once it is done, and
// `finish()` flushes the open speech run and returns the seed (or null when nothing usable).
import { SegmentAccumulator } from './segment_accumulator.js';

export const TARGET_SPEECH_MS = 3000;
export const MAX_WALL_MS = 8000;

/** Element-wise mean of equally-sized vectors -- the seed of §34.4. */
export function meanEmbedding(embeddings) {
  if (embeddings.length === 0) throw new Error('no embeddings');
  const dim = embeddings[0].length;
  const mean = new Float32Array(dim);
  for (const e of embeddings) {
    if (e.length !== dim) throw new Error('embedding dimensions differ');
    for (let i = 0; i < dim; i++) mean[i] += e[i];
  }
  for (let i = 0; i < dim; i++) mean[i] /= embeddings.length;
  return mean;
}

export class EnrolmentCollector {
  /**
   * @param embed async (Int16Array) => Float32Array|null
   * @param sampleRate 16000
   * @param frameSize 512
   */
  constructor(embed, { sampleRate = 16000, frameSize = 512, targetSpeechMs = TARGET_SPEECH_MS, maxWallMs = MAX_WALL_MS, startedAtMs } = {}) {
    this.embed = embed;
    this.frameMs = (frameSize * 1000) / sampleRate;
    this.frameSize = frameSize;
    this.targetSpeechMs = targetSpeechMs;
    this.maxWallMs = maxWallMs;
    this.startedAtMs = startedAtMs;
    this.accumulator = new SegmentAccumulator(sampleRate, frameSize);
    this.embeddings = [];
    this.speechMs = 0;
    this.pending = Promise.resolve();
    this.done = false;
  }

  /** Feeds one frame with its VAD decision; returns true when the collector is complete. */
  acceptFrame(frame, isSpeech, nowMs) {
    if (this.done) return true;
    if (this.startedAtMs === undefined) this.startedAtMs = nowMs;
    if (isSpeech) this.speechMs += this.frameMs;
    const segment = this.accumulator.acceptFrame(frame, isSpeech);
    if (segment) this.queue(segment);
    if (this.speechMs >= this.targetSpeechMs || nowMs - this.startedAtMs >= this.maxWallMs) this.done = true;
    return this.done;
  }

  queue(segment) {
    this.pending = this.pending.then(async () => {
      const e = await this.embed(segment);
      if (e) this.embeddings.push(e);
    });
  }

  /** Flushes the open speech run and returns { seed, speechMs, chunks } or null. */
  async finish() {
    this.done = true;
    const tail = this.accumulator.acceptFrame(new Int16Array(this.frameSize), false);
    if (tail) this.queue(tail);
    await this.pending;
    if (this.embeddings.length === 0) return null;
    return { seed: meanEmbedding(this.embeddings), speechMs: this.speechMs, chunks: this.embeddings.length };
  }
}
