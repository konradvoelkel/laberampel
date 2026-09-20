// Port of app/.../BlendedSlotDetector.kt (DEVELOPMENT_PLAN.md §30.11): notices when one speaker
// row is holding two people. The slot's own embeddings are split in two by spherical 2-means and
//   score = (how tightly each half clusters) - (how much the two halves resemble each other);
// near zero means one voice, large means two. Bar 0.10 was measured (79 % caught, 1 % false
// alarms). Advisory only; never withdrawn mid-session. Weak when one person contributes little of
// the row, so no flag certifies nothing.

export const MIN_SEGMENTS = 10;
export const MIN_SIDE_FRACTION = 0.25;
export const BLEND_SCORE_BAR = 0.10;
export const MAX_SEGMENTS_TO_JUDGE = 200;
const MAX_ITERATIONS = 25;

function dot(a, b) {
  let sum = 0;
  for (let i = 0; i < a.length; i++) sum += a[i] * b[i];
  return sum;
}

export function normalized(v) {
  let norm = 0;
  for (const x of v) norm += x * x;
  norm = Math.sqrt(norm);
  const out = Float32Array.from(v);
  if (norm <= 1e-12) return out;
  for (let i = 0; i < out.length; i++) out[i] /= norm;
  return out;
}

function subsample(embeddings) {
  if (embeddings.length <= MAX_SEGMENTS_TO_JUDGE) return embeddings;
  const out = [];
  for (let i = 0; i < MAX_SEGMENTS_TO_JUDGE; i++) out.push(embeddings[Math.trunc((i * embeddings.length) / MAX_SEGMENTS_TO_JUDGE)]);
  return out;
}

/** Spherical 2-means seeded from the two most dissimilar vectors (deterministic). */
function twoMeans(vectors) {
  let first = 0;
  let second = 1;
  let worst = Number.MAX_VALUE;
  for (let i = 0; i < vectors.length; i++) {
    for (let j = i + 1; j < vectors.length; j++) {
      const similarity = dot(vectors[i], vectors[j]);
      if (similarity < worst) {
        worst = similarity;
        first = i;
        second = j;
      }
    }
  }
  let centroids = [Float32Array.from(vectors[first]), Float32Array.from(vectors[second])];
  const assignment = new Int32Array(vectors.length);
  for (let iter = 0; iter < MAX_ITERATIONS; iter++) {
    let changed = false;
    for (let i = 0; i < vectors.length; i++) {
      const side = dot(vectors[i], centroids[0]) >= dot(vectors[i], centroids[1]) ? 0 : 1;
      if (assignment[i] !== side) {
        assignment[i] = side;
        changed = true;
      }
    }
    const sums = [new Float32Array(vectors[0].length), new Float32Array(vectors[0].length)];
    const counts = [0, 0];
    for (let i = 0; i < vectors.length; i++) {
      const side = assignment[i];
      counts[side]++;
      const v = vectors[i];
      for (let d = 0; d < v.length; d++) sums[side][d] += v[d];
    }
    centroids = [0, 1].map((side) => (counts[side] === 0 ? centroids[side] : normalized(sums[side])));
    if (!changed) return { assignment, centroids };
  }
  return { assignment, centroids };
}

export const BlendedSlotDetector = {
  MIN_SEGMENTS,
  MIN_SIDE_FRACTION,
  BLEND_SCORE_BAR,
  MAX_SEGMENTS_TO_JUDGE,

  /** How much more the slot's two halves resemble themselves than each other, or null when the
   * slot cannot be judged (too few segments, or no balanced split). */
  score(embeddings) {
    if (embeddings.length < MIN_SEGMENTS) return null;
    const vectors = subsample(embeddings).map(normalized);
    const { assignment, centroids } = twoMeans(vectors);
    let zeros = 0;
    for (const a of assignment) if (a === 0) zeros++;
    const smaller = Math.min(zeros, assignment.length - zeros);
    if (smaller < MIN_SIDE_FRACTION * vectors.length) return null;
    let cohesion = 0;
    for (let i = 0; i < vectors.length; i++) cohesion += dot(vectors[i], centroids[assignment[i]]);
    return cohesion / vectors.length - dot(centroids[0], centroids[1]);
  },

  isBlended(embeddings) {
    const s = this.score(embeddings);
    return s === null ? false : s > BLEND_SCORE_BAR;
  },
};
