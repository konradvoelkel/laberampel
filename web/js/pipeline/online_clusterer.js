// Port of app/.../OnlineClusterer.kt (itself a port of research/.../clustering.py): leader-
// follower online clustering on a running-mean centroid per speaker slot, cosine similarity,
// strictly in time order. The doc comments there hold; the short version:
//
// - The speaker count is a prior, not a cap (DEVELOPMENT_PLAN.md §29.4 W2): past the user's
//   estimate each further speaker needs `overflowMargin` more evidence, so a distinct voice can
//   still become speaker 4 in a "3 people" session while a noise blip cannot.
// - `hardMaxSpeakers` (8) is the only absolute ceiling; at it, `evictableSlot` (decided by the
//   caller from accumulated duration) is reclaimed, else the segment folds into the nearest slot.
// - `similarityThreshold` is the bar to JOIN an existing speaker: up splits, down merges. It is
//   a plain mutable property so the running session can be adjusted live (§19, §34.3).
// - merge_similar_clusters is deliberately not ported (measured mixed; owner said ship).

export const DEFAULT_SIMILARITY_THRESHOLD = 0.4;
export const DEFAULT_HARD_MAX_SPEAKERS = 8;
export const DEFAULT_OVERFLOW_MARGIN = 0.15;

export function cosineSimilarity(a, b) {
  let dot = 0;
  let normA = 0;
  let normB = 0;
  for (let i = 0; i < a.length; i++) {
    dot += a[i] * b[i];
    normA += a[i] * a[i];
    normB += b[i] * b[i];
  }
  const denom = Math.sqrt(normA) * Math.sqrt(normB);
  return denom === 0 ? 0 : dot / denom;
}

export class OnlineClusterer {
  constructor(expectedSpeakers, {
    similarityThreshold = DEFAULT_SIMILARITY_THRESHOLD,
    hardMaxSpeakers = DEFAULT_HARD_MAX_SPEAKERS,
    overflowMargin = DEFAULT_OVERFLOW_MARGIN,
  } = {}) {
    this.expectedSpeakers = expectedSpeakers;
    this.similarityThreshold = similarityThreshold;
    this.hardMaxSpeakers = hardMaxSpeakers;
    this.overflowMargin = overflowMargin;
    this.centroids = [];
    this.counts = [];
  }

  get numSpeakersFound() {
    return this.centroids.length;
  }

  /** Pre-populates slots 0..n-1 before any assign(): enrolment seeds (§34.4) or remembered
   * profiles (§11.2, not in the browser app). Each starts with count 1 and keeps adapting as a
   * running mean. Truncated to hardMaxSpeakers, not to expectedSpeakers. Returns how many. */
  seed(seedCentroids) {
    if (this.centroids.length !== 0) throw new Error('seed() must be called before any assign()');
    const toSeed = seedCentroids.slice(0, this.hardMaxSpeakers);
    for (const c of toSeed) this.newCluster(c);
    return toSeed.length;
  }

  /** Defensive-copy snapshot of each slot's running-mean centroid: Map<slot, Float32Array>. */
  currentCentroids() {
    const out = new Map();
    this.centroids.forEach((c, i) => out.set(i, Float32Array.from(c)));
    return out;
  }

  /** The similarity a segment must reach to join an existing slot given how many speakers have
   * been found. Below the prior: the threshold. At or past it: minus overflowMargin per speaker
   * beyond the prior, so a new slot gets progressively harder to create. */
  matchThresholdAt(speakersFound) {
    const overflow = speakersFound - this.expectedSpeakers + 1;
    if (overflow <= 0) return this.similarityThreshold;
    return this.similarityThreshold - this.overflowMargin * overflow;
  }

  /** Returns the 0-based slot for this embedding, updating that slot's running mean. */
  assign(embedding, evictableSlot = null) {
    if (this.centroids.length === 0) return this.newCluster(embedding);
    let bestIdx = 0;
    let bestSimilarity = cosineSimilarity(embedding, this.centroids[0]);
    for (let i = 1; i < this.centroids.length; i++) {
      const similarity = cosineSimilarity(embedding, this.centroids[i]);
      if (similarity > bestSimilarity) {
        bestSimilarity = similarity;
        bestIdx = i;
      }
    }
    if (bestSimilarity >= this.matchThresholdAt(this.centroids.length)) {
      this.update(bestIdx, embedding);
      return bestIdx;
    }
    if (this.centroids.length < this.hardMaxSpeakers) return this.newCluster(embedding);
    if (evictableSlot !== null && evictableSlot !== undefined) {
      this.centroids[evictableSlot] = Float32Array.from(embedding);
      this.counts[evictableSlot] = 1;
      return evictableSlot;
    }
    this.update(bestIdx, embedding);
    return bestIdx;
  }

  newCluster(embedding) {
    this.centroids.push(Float32Array.from(embedding));
    this.counts.push(1);
    return this.centroids.length - 1;
  }

  update(idx, embedding) {
    const n = this.counts[idx];
    const centroid = this.centroids[idx];
    for (let i = 0; i < centroid.length; i++) centroid[i] = (centroid[i] * n + embedding[i]) / (n + 1);
    this.counts[idx] = n + 1;
  }
}
