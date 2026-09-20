// Port of app/.../SegmentAccumulator.kt: a speech run is kept as one segment when it ends
// naturally (if at least MIN_SEGMENT_S), and force-flushed while still ongoing at MAX_SEGMENT_S
// (accumulation then continues for the remainder). DEVELOPMENT_PLAN.md §28: these bounds are
// not an independent lever; read it before retuning.

export const MAX_SEGMENT_S = 2.0;
export const SEGMENT_TARGET_S = 1.5; // documents intent; not a separate trigger
export const MIN_SEGMENT_S = 0.3;

export class SegmentAccumulator {
  constructor(sampleRate, frameSize) {
    this.maxSamples = Math.trunc(MAX_SEGMENT_S * sampleRate);
    this.minSamples = Math.trunc(MIN_SEGMENT_S * sampleRate);
    // Headroom for one frame past maxSamples so one acceptFrame never has to split a frame.
    this.buffer = new Int16Array(this.maxSamples + frameSize);
    this.writeIndex = 0;
  }

  /** Feed one frame and the VAD's decision. Returns a completed segment (Int16Array copy) if
   * this call emitted one, else null. */
  acceptFrame(frame, isSpeech) {
    if (isSpeech) {
      this.buffer.set(frame, this.writeIndex);
      this.writeIndex += frame.length;
      return this.writeIndex >= this.maxSamples ? this.flush() : null;
    }
    if (this.writeIndex === 0) return null;
    return this.writeIndex >= this.minSamples ? this.flush() : this.discard();
  }

  flush() {
    const result = this.buffer.slice(0, this.writeIndex);
    this.writeIndex = 0;
    return result;
  }

  discard() {
    this.writeIndex = 0;
    return null;
  }

  reset() {
    this.writeIndex = 0;
  }
}
