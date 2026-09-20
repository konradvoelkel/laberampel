// Port of app/.../SpeakerTimeAggregator.kt: in-memory slot -> total speaking ms, never persisted.
export class SpeakerTimeAggregator {
  constructor() {
    this.durationsMs = new Map();
  }

  addSegment(slot, durationMs) {
    this.durationsMs.set(slot, (this.durationsMs.get(slot) ?? 0) + durationMs);
  }

  /** Clears one slot without touching the others: used when the clusterer reclaims a near-empty
   * slot for a new voice, so the new speaker's total doesn't start inflated. */
  resetSlot(slot) {
    this.durationsMs.delete(slot);
  }

  /** Authoritative replacement (SessionClusterer's re-derivation), not cumulative. */
  replaceAll(totalsMs) {
    this.durationsMs = new Map(totalsMs);
  }

  reset() {
    this.durationsMs = new Map();
  }

  snapshot() {
    return Object.fromEntries(this.durationsMs);
  }
}
