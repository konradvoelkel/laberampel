// Port of app/.../AdultChildClassifier.kt (DEVELOPMENT_PLAN.md §34.6): logistic regression on
// the L2-normalised speaker embedding, p(child) = sigmoid(w.x + b), class = p >= threshold. The
// weights are trained by the harness (scripts/train_adult_child_classifier.py) and shipped as
// research/models/adult_child_logreg.json -> web/vendor/models/adult_child_logreg.json; this
// class only evaluates them. Never used in Voices mode (a wrong "child" tag on a named row is
// worse than no tag). Weights tied to another embedding model are refused, not adapted.
import { MODEL_ID } from './embedder.js';

/** Fixed slots for the two classes: the mode is a two-slot session with fixed names. */
export const SLOT_ADULTS = 0;
export const SLOT_CHILDREN = 1;
export const CLASSIFIER_ASSET_NAME = 'adult_child_logreg.json';

export class AdultChildClassifier {
  constructor(modelId, weights, bias, threshold) {
    if (!weights || weights.length === 0) throw new Error('empty weight vector');
    const w = Float64Array.from(weights);
    if (!w.every(Number.isFinite) || !Number.isFinite(bias) || !Number.isFinite(threshold)) throw new Error('non-finite parameters');
    if (!(threshold >= 0 && threshold <= 1)) throw new Error(`threshold ${threshold} outside 0..1`);
    this.modelId = modelId;
    this.weights = w;
    this.bias = bias;
    this.threshold = threshold;
  }

  get dim() {
    return this.weights.length;
  }

  /** Probability that embedding (any scale; normalised here) is a child's voice. */
  probabilityChild(embedding) {
    if (embedding.length !== this.weights.length) throw new Error(`embedding dim ${embedding.length} != ${this.weights.length}`);
    let norm = 0;
    for (let i = 0; i < embedding.length; i++) norm += embedding[i] * embedding[i];
    const scale = norm > 0 ? 1 / Math.sqrt(norm) : 0;
    let z = this.bias;
    for (let i = 0; i < this.weights.length; i++) z += this.weights[i] * embedding[i] * scale;
    return 1 / (1 + Math.exp(-z));
  }

  isChild(embedding) {
    return this.probabilityChild(embedding) >= this.threshold;
  }

  /** The slot a segment is aggregated under in Adults-vs-children mode. */
  classSlot(embedding) {
    return this.isChild(embedding) ? SLOT_CHILDREN : SLOT_ADULTS;
  }

  /** Parses the harness's JSON object. Throws on a malformed file; returns null if it is for
   * a different embedding model than expectedModelId. */
  static fromJson(obj, expectedModelId = MODEL_ID) {
    if (!obj || typeof obj !== 'object') throw new Error('malformed classifier JSON');
    const modelId = String(obj.model_id);
    if (modelId !== expectedModelId) return null;
    if (!Array.isArray(obj.weights)) throw new Error('weights missing');
    return new AdultChildClassifier(modelId, obj.weights.map(Number), Number(obj.bias), obj.threshold === undefined ? 0.5 : Number(obj.threshold));
  }

  /** Like the Kotlin `load`: absent, malformed or foreign all mean "not available", never a crash. */
  static tryLoad(obj) {
    try {
      return AdultChildClassifier.fromJson(obj);
    } catch {
      return null;
    }
  }
}
