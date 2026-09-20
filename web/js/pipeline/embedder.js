// Browser counterpart of app/.../SpeakerEmbedder.kt and research/.../speaker_embedding.py.
//
// Both of those delegate feature extraction to sherpa-onnx's SpeakerEmbeddingExtractor. The
// sherpa-onnx wasm release bundles for v1.13.7 export only the offline speaker-diarization API
// (checked: sherpa-onnx-wasm-simd-v1.13.7-speaker-diarization exposes
// _SherpaOnnxCreateOfflineSpeakerDiarization and friends, no _SherpaOnnxCreateSpeakerEmbeddingExtractor),
// so this is the §34.8 fallback: onnxruntime-web on the same .onnx with a JS port of the exact
// feature front end (fbank.js), plus the one post-processing step
// SpeakerEmbeddingExtractorGeneralImpl::Compute applies for this model's metadata
// (`feature_normalize_type = "global-mean"`: subtract each feature dimension's mean over the
// segment's frames). Parity is tested, not assumed (web/test/embedding_parity.test.mjs).
//
// Same contract as the Kotlin class: int16 16 kHz samples in; a 192-float embedding out, or null
// when the segment is too short to yield a frame or the model returns a non-finite vector. The
// non-finite guard is essential, not defensive: ERes2Net returns NaNs for a too-short segment,
// and one NaN embedding collapses every later speaker into slot 0 (DEVELOPMENT_PLAN.md §30.9).
import { Fbank } from './fbank.js';

export const MODEL_ASSET_NAME = '3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx';
/** Identifies which model produced an embedding; must equal SpeakerEmbedder.MODEL_ID on Android
 * and the `model_id` of research/models/adult_child_logreg.json. */
export const MODEL_ID = 'eres2net-voxceleb-16k-v1';
export const EMBEDDING_DIM = 192;
export const MODEL_SAMPLE_RATE = 16000;

export class SpeakerEmbedder {
  /** @param session onnxruntime InferenceSession over the ERes2Net model; @param ort the module */
  constructor(session, ort) {
    this.session = session;
    this.ort = ort;
    this.fbank = new Fbank();
    this.dim = EMBEDDING_DIM;
  }

  /** Float32 features for a segment after global-mean normalisation, or null if no frame. */
  features(samplesInt16) {
    const wave = new Float32Array(samplesInt16.length);
    // The Kotlin wrapper divides by 32768 (not the VAD's 32767) before handing to sherpa-onnx,
    // whose normalize_samples=1 for this model then uses the values as they are.
    for (let i = 0; i < samplesInt16.length; i++) wave[i] = samplesInt16[i] / 32768.0;
    const { frames, dim, data } = this.fbank.compute(wave);
    if (frames <= 0) return null; // IsReady() false
    // SubtractGlobalMean: m = m.rowwise() - m.colwise().mean()
    const mean = new Float64Array(dim);
    for (let f = 0; f < frames; f++) for (let d = 0; d < dim; d++) mean[d] += data[f * dim + d];
    for (let d = 0; d < dim; d++) mean[d] /= frames;
    for (let f = 0; f < frames; f++) for (let d = 0; d < dim; d++) data[f * dim + d] -= mean[d];
    return { frames, dim, data };
  }

  /**
   * @param samplesInt16 Int16Array, 16 kHz mono
   * @returns {Promise<Float32Array|null>}
   */
  async embed(samplesInt16, sampleRate = MODEL_SAMPLE_RATE) {
    if (sampleRate !== MODEL_SAMPLE_RATE) throw new Error(`embedder expects ${MODEL_SAMPLE_RATE} Hz, got ${sampleRate}`);
    const feats = this.features(samplesInt16);
    if (!feats) return null;
    const x = new this.ort.Tensor('float32', feats.data, [1, feats.frames, feats.dim]);
    const out = await this.session.run({ x });
    const embedding = new Float32Array(out.embedding.data);
    for (let i = 0; i < embedding.length; i++) if (!Number.isFinite(embedding[i])) return null;
    return embedding;
  }

  release() {
    this.session = null;
  }
}
