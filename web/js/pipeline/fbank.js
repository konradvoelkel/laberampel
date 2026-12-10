// Kaldi-style log-mel filterbank, ported from kaldi-native-fbank v1.22.3 (the version
// sherpa-onnx v1.13.7 builds against; Apache-2.0) with exactly the options sherpa-onnx's
// SpeakerEmbeddingExtractorGeneralImpl uses for a 3D-Speaker model.
// The Android app runs sherpa-onnx v2.0.1 since 2026-11-16 (DEVELOPMENT_PLAN.md §61), which
// builds against kaldi-native-fbank v1.22.4. Compared for that bump: sherpa's features.{h,cc}
// and speaker-embedding-extractor-general-impl.h are byte-identical between the two versions, and
// v1.22.4's only change in the ported files makes the log floor configurable (use_log_floor,
// eps) with defaults that are this file's Math.max(energy, FLT_EPSILON). So nothing here moved.
// The app runs v2.0.4 since 2026-12-10 (§72), which builds against v1.23.3. That jump touches the
// ported files (mel-computations, feature-window, rfft, online-feature) and was NOT read line by
// line; it was checked by output instead: 96 embeddings of the repo's fixtures through the
// v2.0.1 and v2.0.4 Python wheels are byte-identical, and the fixture regenerated under 2.0.4
// equals the committed one (`test/embedding_parity.test.mjs` is the standing check).
//
// The options this port reproduces:
//
//   FeatureExtractorConfig (sherpa-onnx/csrc/features.h defaults, nothing overridden except
//   sampling_rate and normalize_samples from the model's metadata):
//     sampling_rate 16000, feature_dim 80, low_freq 20, high_freq -400 (=> 7600 Hz),
//     dither 0, normalize_samples 1 (samples stay in [-1, 1]), snip_edges false,
//     frame_shift 10 ms, frame_length 25 ms, remove_dc_offset true, preemph 0.97,
//     window "povey", round_to_power_of_two true (400 -> 512-point FFT), is_librosa false.
//   knf::FbankOptions defaults: use_energy false, use_log_fbank true, use_power true,
//     htk_compat false; log floor is std::numeric_limits<float>::epsilon().
//
// This exists because the sherpa-onnx wasm release bundles do not export the speaker-embedding
// extractor (DEVELOPMENT_PLAN.md §34.8 fallback clause). It is only acceptable with the parity
// test in web/test/embedding_parity.test.mjs passing (cosine >= 0.99 against harness embeddings),
// which is the same bar the harness's own "candidate B" episode taught (research/README.md).
//
// Arithmetic is double where knf is float; the parity test bounds the consequence.

const FLT_EPSILON = 1.1920928955078125e-7;

export const FBANK_CONFIG = Object.freeze({
  sampleRate: 16000,
  numBins: 80,
  lowFreq: 20.0,
  highFreq: -400.0,
  frameShiftMs: 10.0,
  frameLengthMs: 25.0,
  preemphCoeff: 0.97,
  removeDcOffset: true,
  windowType: 'povey',
  snipEdges: false,
});

export function melScale(freq) {
  return 1127.0 * Math.log(1.0 + freq / 700.0);
}

function roundUpToNearestPowerOfTwo(n) {
  n -= 1;
  n |= n >> 1; n |= n >> 2; n |= n >> 4; n |= n >> 8; n |= n >> 16;
  return n + 1;
}

/** knf::GetWindow for "povey": like Hamming but goes to zero at the edges. */
export function poveyWindow(size) {
  const w = new Float64Array(size);
  const a = (2 * Math.PI) / (size - 1);
  for (let i = 0; i < size; i++) w[i] = Math.pow(0.5 - 0.5 * Math.cos(a * i), 0.85);
  return w;
}

/** knf::MelBanks::InitKaldiMelBanks, vtln_warp_factor 1. Returns [{first, weights}]. */
export function kaldiMelBanks({ numBins, sampleRate, paddedWindowSize, lowFreq, highFreq }) {
  const numFftBins = paddedWindowSize / 2;
  const nyquist = 0.5 * sampleRate;
  const hi = highFreq > 0 ? highFreq : nyquist + highFreq;
  if (lowFreq < 0 || lowFreq >= nyquist || hi <= 0 || hi > nyquist || hi <= lowFreq) {
    throw new Error(`bad mel options: low ${lowFreq} high ${hi} nyquist ${nyquist}`);
  }
  const fftBinWidth = sampleRate / paddedWindowSize;
  const melLow = melScale(lowFreq);
  const melHigh = melScale(hi);
  const melDelta = (melHigh - melLow) / (numBins + 1);
  const bins = [];
  for (let bin = 0; bin < numBins; bin++) {
    const leftMel = melLow + bin * melDelta;
    const centerMel = melLow + (bin + 1) * melDelta;
    const rightMel = melLow + (bin + 2) * melDelta;
    const thisBin = new Float64Array(numFftBins);
    let first = -1;
    let last = -1;
    for (let i = 0; i < numFftBins; i++) {
      const mel = melScale(fftBinWidth * i);
      if (mel > leftMel && mel < rightMel) {
        thisBin[i] = mel <= centerMel ? (mel - leftMel) / (centerMel - leftMel) : (rightMel - mel) / (rightMel - centerMel);
        if (first === -1) first = i;
        last = i;
      }
    }
    if (first === -1) throw new Error('num_mel_bins too large for this FFT size');
    bins.push({ first, weights: thisBin.slice(first, last + 1) });
  }
  return bins;
}

/** In-place iterative radix-2 complex FFT on split real/imag arrays (length a power of two). */
export function fftInPlace(re, im) {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      let t = re[i]; re[i] = re[j]; re[j] = t;
      t = im[i]; im[i] = im[j]; im[j] = t;
    }
  }
  for (let len = 2; len <= n; len <<= 1) {
    const ang = (-2 * Math.PI) / len;
    const wRe = Math.cos(ang);
    const wIm = Math.sin(ang);
    for (let i = 0; i < n; i += len) {
      let curRe = 1;
      let curIm = 0;
      const half = len >> 1;
      for (let j = 0; j < half; j++) {
        const aIdx = i + j;
        const bIdx = i + j + half;
        const tRe = re[bIdx] * curRe - im[bIdx] * curIm;
        const tIm = re[bIdx] * curIm + im[bIdx] * curRe;
        re[bIdx] = re[aIdx] - tRe;
        im[bIdx] = im[aIdx] - tIm;
        re[aIdx] += tRe;
        im[aIdx] += tIm;
        const nRe = curRe * wRe - curIm * wIm;
        curIm = curRe * wIm + curIm * wRe;
        curRe = nRe;
      }
    }
  }
}

export class Fbank {
  constructor(config = FBANK_CONFIG) {
    this.config = { ...FBANK_CONFIG, ...config };
    const c = this.config;
    this.windowShift = Math.trunc(c.sampleRate * 0.001 * c.frameShiftMs);
    this.windowSize = Math.trunc(c.sampleRate * 0.001 * c.frameLengthMs);
    this.paddedWindowSize = roundUpToNearestPowerOfTwo(this.windowSize);
    this.window = poveyWindow(this.windowSize);
    this.melBanks = kaldiMelBanks({
      numBins: c.numBins,
      sampleRate: c.sampleRate,
      paddedWindowSize: this.paddedWindowSize,
      lowFreq: c.lowFreq,
      highFreq: c.highFreq,
    });
    this.re = new Float64Array(this.paddedWindowSize);
    this.im = new Float64Array(this.paddedWindowSize);
    this.power = new Float64Array(this.paddedWindowSize / 2 + 1);
  }

  get dim() {
    return this.config.numBins;
  }

  /** knf::NumFrames with flush = true (the whole segment is known, InputFinished was called). */
  numFrames(numSamples) {
    if (this.config.snipEdges) {
      return numSamples < this.windowSize ? 0 : 1 + Math.trunc((numSamples - this.windowSize) / this.windowShift);
    }
    return Math.trunc((numSamples + Math.trunc(this.windowShift / 2)) / this.windowShift);
  }

  /** knf::FirstSampleOfFrame */
  firstSampleOfFrame(frame) {
    if (this.config.snipEdges) return frame * this.windowShift;
    const midpoint = this.windowShift * frame + Math.trunc(this.windowShift / 2);
    return midpoint - Math.trunc(this.windowSize / 2);
  }

  /**
   * Computes the whole segment's features (offline, the way the embedder uses the online
   * extractor: AcceptWaveform, InputFinished, GetFrames(0, NumFramesReady)).
   * @param wave Float32Array or Float64Array, samples in [-1, 1]
   * @returns {{ frames: number, dim: number, data: Float32Array }} row-major frames x dim
   */
  compute(wave) {
    const n = wave.length;
    const frames = this.numFrames(n);
    const dim = this.config.numBins;
    const out = new Float32Array(frames * dim);
    const frameLen = this.windowSize;
    const re = this.re;
    const im = this.im;
    for (let f = 0; f < frames; f++) {
      re.fill(0);
      im.fill(0);
      const start = this.firstSampleOfFrame(f);
      // knf::ExtractWindow: copy, reflecting around the ends for edge frames
      for (let s = 0; s < frameLen; s++) {
        let idx = s + start;
        while (idx < 0 || idx >= n) idx = idx < 0 ? -idx - 1 : 2 * n - 1 - idx;
        re[s] = wave[idx];
      }
      // knf::ProcessWindow: (dither 0) -> remove DC -> preemphasis -> window
      if (this.config.removeDcOffset) {
        let sum = 0;
        for (let s = 0; s < frameLen; s++) sum += re[s];
        const mean = sum / frameLen;
        for (let s = 0; s < frameLen; s++) re[s] -= mean;
      }
      const pre = this.config.preemphCoeff;
      if (pre !== 0) {
        for (let s = frameLen - 1; s > 0; s--) re[s] -= pre * re[s - 1];
        re[0] -= pre * re[0];
      }
      for (let s = 0; s < frameLen; s++) re[s] *= this.window[s];
      // FbankComputer::Compute: rfft -> power spectrum -> mel -> log with epsilon floor
      fftInPlace(re, im);
      const half = this.paddedWindowSize / 2;
      const power = this.power;
      for (let i = 0; i <= half; i++) power[i] = re[i] * re[i] + im[i] * im[i];
      const row = f * dim;
      for (let b = 0; b < dim; b++) {
        const { first, weights } = this.melBanks[b];
        let energy = 0;
        for (let k = 0; k < weights.length; k++) energy += weights[k] * power[first + k];
        out[row + b] = Math.log(Math.max(energy, FLT_EPSILON));
      }
    }
    return { frames, dim, data: out };
  }
}
