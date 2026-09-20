// JavaScript port of research/src/laberampel_research/vad_silero.py, which is itself a
// line-by-line port of VadSilero.kt from com.github.gkonovalov.android-vad:silero:2.0.6, the
// class AudioCaptureService runs on the phone. Every formula is copied, including the quirks a
// clean-room VAD would not have (int16 -> float by 32767 rather than 32768; the hang-time state
// machine in `isContinuousSpeech`, where a silence frame still inside the hangover after speech
// was confirmed returns true again). The parity test (web/test/vad_parity.test.mjs) runs this
// over the same fixture as research/results/vad_parity_reference.json and requires 0 mismatches.
//
// Split in two so the state machine is testable without a model: `VadStateMachine` holds the
// hysteresis counters; `VadSilero` owns the ONNX session and the LSTM state (h, c).

export const SampleRate = Object.freeze({ SAMPLE_RATE_8K: 8000, SAMPLE_RATE_16K: 16000 });
export const FrameSize = Object.freeze({ 256: 256, 512: 512, 768: 768, 1024: 1024, 1536: 1536 });

/** VadSilero.threshold(): the probability a frame must exceed to count as speech. */
export const MODE_THRESHOLD = Object.freeze({
  NORMAL: 0.5,
  AGGRESSIVE: 0.8,
  VERY_AGGRESSIVE: 0.95,
});
export const VAD_MODES = Object.freeze(Object.keys(MODE_THRESHOLD));

const SUPPORTED_FRAME_SIZES = { 8000: [256, 512, 768], 16000: [512, 1024, 1536] };

/** AudioUtils.toFloatArray(ShortArray): audio[i] / 32767.0f -- not 32768. */
export function toFloatArray(int16) {
  const out = new Float32Array(int16.length);
  for (let i = 0; i < int16.length; i++) out[i] = int16[i] / 32767.0;
  return out;
}

/** AudioUtils.getFramesCount: durationMs / (frameSize / (sampleRate / 1000)), each division an
 * integer division truncating toward zero (all operands non-negative here). */
export function getFramesCount(sampleRate, frameSize, durationMs) {
  return Math.trunc(durationMs / Math.trunc(frameSize / Math.trunc(sampleRate / 1000)));
}

export class VadStateMachine {
  constructor({ sampleRate, frameSize, speechDurationMs, silenceDurationMs }) {
    if (!SUPPORTED_FRAME_SIZES[sampleRate]?.includes(frameSize)) {
      throw new Error(`VAD doesn't support Sample rate:${sampleRate} and Frame Size:${frameSize}!`);
    }
    if (!(speechDurationMs >= 0 && speechDurationMs <= 300000)) throw new Error('speechDurationMs must be 0..300000');
    if (!(silenceDurationMs >= 0 && silenceDurationMs <= 300000)) throw new Error('silenceDurationMs must be 0..300000');
    this.maxSpeechFramesCount = getFramesCount(sampleRate, frameSize, speechDurationMs);
    this.maxSilenceFramesCount = getFramesCount(sampleRate, frameSize, silenceDurationMs);
    this.speechFramesCount = 0;
    this.silenceFramesCount = 0;
  }

  /** Direct port of VadSilero.isContinuousSpeech. */
  isContinuousSpeech(isSpeech) {
    if (isSpeech) {
      if (this.speechFramesCount <= this.maxSpeechFramesCount) this.speechFramesCount += 1;
      if (this.speechFramesCount > this.maxSpeechFramesCount) {
        this.silenceFramesCount = 0;
        return true;
      }
    } else {
      if (this.silenceFramesCount <= this.maxSilenceFramesCount) this.silenceFramesCount += 1;
      if (this.silenceFramesCount > this.maxSilenceFramesCount) {
        this.speechFramesCount = 0;
        return false;
      } else if (this.speechFramesCount > this.maxSpeechFramesCount) {
        return true;
      }
    }
    return false;
  }

  reset() {
    this.speechFramesCount = 0;
    this.silenceFramesCount = 0;
  }
}

export class VadSilero {
  /**
   * @param session an onnxruntime InferenceSession over silero_vad.onnx (the exact file the
   *   Android app bundles, see web/THIRD_PARTY_PROVENANCE.md)
   * @param ort the onnxruntime-web module (for Tensor)
   */
  constructor(session, ort, { sampleRate = 16000, frameSize = 512, mode = 'NORMAL', speechDurationMs = 0, silenceDurationMs = 0 } = {}) {
    if (!(mode in MODE_THRESHOLD)) throw new Error(`unknown VAD mode ${mode}`);
    this.session = session;
    this.ort = ort;
    this.sampleRate = sampleRate;
    this.frameSize = frameSize;
    this.mode = mode;
    this.stateMachine = new VadStateMachine({ sampleRate, frameSize, speechDurationMs, silenceDurationMs });
    this.h = new Float32Array(2 * 1 * 64);
    this.c = new Float32Array(2 * 1 * 64);
    this.sr = new ort.Tensor('int64', new BigInt64Array([BigInt(sampleRate)]), []);
    this.closed = false;
    /** The raw model probability of the last frame, for the level display; not part of the port. */
    this.lastConfidence = 0;
  }

  /** One fixed-size int16 frame, in order; state carries across calls like the Kotlin object. */
  async isSpeech(frameInt16) {
    if (this.closed) throw new Error("You can't use Vad after closing session!");
    if (frameInt16.length !== this.frameSize) throw new Error(`expected a ${this.frameSize}-sample int16 frame, got ${frameInt16.length}`);
    const audio = toFloatArray(frameInt16);
    return this.stateMachine.isContinuousSpeech(await this.predict(audio));
  }

  async predict(audio) {
    const ort = this.ort;
    const feeds = {
      input: new ort.Tensor('float32', audio, [1, this.frameSize]),
      sr: this.sr,
      h: new ort.Tensor('float32', this.h, [2, 1, 64]),
      c: new ort.Tensor('float32', this.c, [2, 1, 64]),
    };
    const out = await this.session.run(feeds);
    this.h = new Float32Array(out.hn.data);
    this.c = new Float32Array(out.cn.data);
    const confidence = out.output.data[0];
    this.lastConfidence = confidence;
    return confidence > MODE_THRESHOLD[this.mode];
  }

  /** Live mode change, kept separate from the port: the phone rebuilds the VAD on a mode change
   * at session start; here the threshold is a plain comparison so it can switch without
   * discarding the LSTM state. */
  setMode(mode) {
    if (!(mode in MODE_THRESHOLD)) throw new Error(`unknown VAD mode ${mode}`);
    this.mode = mode;
  }

  close() {
    this.closed = true;
    this.session = null;
  }
}
