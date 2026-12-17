// Port of app/.../SessionClusterer.kt: keeps the session's embeddings in RAM (never anywhere
// else) so the blended-row detector can look at each slot, and can re-derive every assignment by
// spherical k-means with the slot identities preserved. Whole-session re-clustering is OFF in the
// shipped Android configuration (RECLUSTER_WHOLE_SESSION = false, DEVELOPMENT_PLAN.md §30.9: it
// roughly doubles share error at 5-7 speakers with ERes2Net) and off here too; `recluster` is
// ported for parity and the tests, `blendedSlots` is what the app uses.
import { BlendedSlotDetector, normalized } from './blended_slot_detector.js';
import { DEFAULT_HARD_MAX_SPEAKERS } from './online_clusterer.js';

export const RECLUSTER_INTERVAL_MS = 10000;
export const RECHOOSE_K_INTERVAL_MS = 60000;
export const K_RANGE_ABOVE_HINT = 4;
export const HINT_PENALTY = 0.01; // see the Kotlin doc comment: 0.04 collapsed K onto the hint
export const MAX_SEGMENTS = 8000;
export const MIN_SEGMENTS_TO_CLUSTER = 8;
export const SILHOUETTE_SAMPLE = 200;
export const MAX_KMEANS_ITERATIONS = 25;

function dot(a, b) {
  let sum = 0;
  for (let i = 0; i < a.length; i++) sum += a[i] * b[i];
  return sum;
}

export class SessionClusterer {
  constructor(expectedSpeakers, { hardMaxSpeakers = DEFAULT_HARD_MAX_SPEAKERS, maxSegments = MAX_SEGMENTS } = {}) {
    this.expectedSpeakers = expectedSpeakers;
    this.hardMaxSpeakers = hardMaxSpeakers;
    this.maxSegments = maxSegments;
    this.embeddings = [];
    this.durationsMs = [];
    this.onlineSlots = [];
    this.overflowDurationsMs = new Map();
    this.centroids = null;
    this.labels = [];
    this.chosenK = Math.min(Math.max(expectedSpeakers, 1), hardMaxSpeakers);
  }

  get bufferedSegments() {
    return this.embeddings.length;
  }

  get numSpeakersFound() {
    return this.labels.length === 0 ? 0 : new Set(this.labels).size;
  }

  add(embedding, durationMs, onlineSlot) {
    if (this.embeddings.length < this.maxSegments) {
      this.embeddings.push(normalized(embedding));
      this.durationsMs.push(durationMs);
      this.onlineSlots.push(onlineSlot);
    } else {
      this.overflowDurationsMs.set(onlineSlot, (this.overflowDurationsMs.get(onlineSlot) ?? 0) + durationMs);
    }
  }

  /** Slots that look like they hold more than one person (§30.11). Returns a Set of slot ids. */
  blendedSlots() {
    const bySlot = new Map();
    for (let i = 0; i < this.embeddings.length; i++) {
      const slot = this.onlineSlots[i];
      if (!bySlot.has(slot)) bySlot.set(slot, []);
      bySlot.get(slot).push(this.embeddings[i]);
    }
    const out = new Set();
    for (const [slot, list] of bySlot) if (BlendedSlotDetector.isBlended(list)) out.add(slot);
    return out;
  }

  /** Re-clusters everything buffered; returns Map<slot, totalMs> with slot ids preserved. */
  recluster(rechooseK) {
    if (this.embeddings.length < MIN_SEGMENTS_TO_CLUSTER) return this.currentTotals();
    if (rechooseK || this.centroids === null) {
      this.chosenK = this.chooseK();
      this.centroids = null;
    }
    const k = Math.min(Math.max(this.chosenK, 1), this.embeddings.length);
    const { assignment, centroids } = this.sphericalKMeans(k, this.centroids);
    const mapping = this.matchOntoOnlineSlots(assignment, k);
    this.labels = Array.from(assignment, (c) => mapping[c]);
    this.centroids = centroids;
    return this.currentTotals();
  }

  currentTotals() {
    const totals = new Map();
    for (let i = 0; i < this.embeddings.length; i++) {
      const slot = i < this.labels.length ? this.labels[i] : this.onlineSlots[i];
      totals.set(slot, (totals.get(slot) ?? 0) + this.durationsMs[i]);
    }
    for (const [slot, ms] of this.overflowDurationsMs) totals.set(slot, (totals.get(slot) ?? 0) + ms);
    return totals;
  }

  chooseK() {
    const lo = Math.max(2, this.expectedSpeakers - 1);
    const hi = Math.min(this.hardMaxSpeakers, this.expectedSpeakers + K_RANGE_ABOVE_HINT, this.embeddings.length - 1);
    if (hi < lo) return Math.max(1, Math.min(this.expectedSpeakers, this.embeddings.length));
    const sample = this.silhouetteSample();
    let bestK = lo;
    let bestScore = -Number.MAX_VALUE;
    for (let k = lo; k <= hi; k++) {
      const { assignment } = this.sphericalKMeans(k, null);
      const score = this.meanSilhouette(sample, assignment) - HINT_PENALTY * Math.abs(k - this.expectedSpeakers);
      if (score > bestScore) {
        bestScore = score;
        bestK = k;
      }
    }
    return bestK;
  }

  silhouetteSample() {
    const n = this.embeddings.length;
    if (n <= SILHOUETTE_SAMPLE) return Array.from({ length: n }, (_, i) => i);
    const step = n / SILHOUETTE_SAMPLE;
    return Array.from({ length: SILHOUETTE_SAMPLE }, (_, i) => Math.min(Math.trunc(i * step), n - 1));
  }

  meanSilhouette(sample, candidateLabels) {
    const distinct = new Set(sample.map((i) => candidateLabels[i]));
    if (distinct.size < 2) return -1;
    let total = 0;
    let counted = 0;
    for (const i of sample) {
      const own = candidateLabels[i];
      let sameSum = 0;
      let sameCount = 0;
      const otherSums = new Map();
      const otherCounts = new Map();
      for (const j of sample) {
        if (i === j) continue;
        const distance = 1 - dot(this.embeddings[i], this.embeddings[j]);
        const label = candidateLabels[j];
        if (label === own) {
          sameSum += distance;
          sameCount++;
        } else {
          otherSums.set(label, (otherSums.get(label) ?? 0) + distance);
          otherCounts.set(label, (otherCounts.get(label) ?? 0) + 1);
        }
      }
      if (sameCount === 0 || otherCounts.size === 0) continue;
      const a = sameSum / sameCount;
      let b = Number.MAX_VALUE;
      for (const [label, sum] of otherSums) b = Math.min(b, sum / (otherCounts.get(label) ?? 1));
      const denominator = Math.max(a, b);
      if (denominator > 0) {
        total += (b - a) / denominator;
        counted++;
      }
    }
    return counted === 0 ? -1 : total / counted;
  }

  sphericalKMeans(k, initial) {
    const n = this.embeddings.length;
    const dim = this.embeddings[0].length;
    const current = initial !== null && initial.length === k
      ? initial.map((c) => Float32Array.from(c))
      : Array.from({ length: k }, (_, i) => Float32Array.from(this.embeddings[Math.min(Math.max(Math.trunc((i * n) / k), 0), n - 1)]));
    const assignment = new Int32Array(n);
    for (let iter = 0; iter < MAX_KMEANS_ITERATIONS; iter++) {
      let changed = false;
      for (let i = 0; i < n; i++) {
        let best = 0;
        let bestSimilarity = -Number.MAX_VALUE;
        for (let c = 0; c < k; c++) {
          const similarity = dot(this.embeddings[i], current[c]);
          if (similarity > bestSimilarity) {
            bestSimilarity = similarity;
            best = c;
          }
        }
        if (assignment[i] !== best) changed = true;
        assignment[i] = best;
      }
      const sums = Array.from({ length: k }, () => new Float32Array(dim));
      const counts = new Int32Array(k);
      for (let i = 0; i < n; i++) {
        const c = assignment[i];
        counts[c]++;
        const e = this.embeddings[i];
        for (let d = 0; d < dim; d++) sums[c][d] += e[d];
      }
      for (let c = 0; c < k; c++) if (counts[c] > 0) current[c] = normalized(sums[c]);
      if (!changed) break;
    }
    return { assignment, centroids: current };
  }

  matchOntoOnlineSlots(freshLabels, k) {
    const slotCount = (this.onlineSlots.length ? Math.max(...this.onlineSlots) : 0) + 1;
    const overlap = Array.from({ length: k }, () => new Int32Array(slotCount));
    for (let i = 0; i < freshLabels.length; i++) overlap[freshLabels[i]][this.onlineSlots[i]]++;
    const mapping = new Int32Array(k).fill(-1);
    const taken = new Array(slotCount).fill(false);
    const candidates = [];
    for (let fresh = 0; fresh < k; fresh++) {
      for (let slot = 0; slot < slotCount; slot++) {
        if (overlap[fresh][slot] > 0) candidates.push([overlap[fresh][slot], fresh, slot]);
      }
    }
    candidates.sort((a, b) => b[0] - a[0]);
    for (const [, fresh, slot] of candidates) {
      if (mapping[fresh] === -1 && !taken[slot]) {
        mapping[fresh] = slot;
        taken[slot] = true;
      }
    }
    let next = slotCount;
    for (let fresh = 0; fresh < k; fresh++) if (mapping[fresh] === -1) mapping[fresh] = next++;
    return mapping;
  }
}
