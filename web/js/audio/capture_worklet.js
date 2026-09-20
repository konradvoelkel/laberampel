// AudioWorkletProcessor: turns the microphone's float frames into the int16, 512-sample, 16 kHz
// frames the pipeline expects (the shape AudioRecord hands the Android service), and posts them
// in batches straight to the pipeline worker over a MessagePort -- audio never touches the main
// thread. Runs on the audio rendering thread; must never block.
//
// Normally the AudioContext itself runs at 16 kHz (the browser resamples the device internally)
// and `inputRate === 16000`. If the browser refused that rate the worklet resamples with the
// same windowed-sinc as js/pipeline/resample.js (inlined here because a worklet module cannot
// import from the pipeline in every browser).

const OUTPUT_RATE = 16000;
const FRAME = 512;
const FRAMES_PER_MESSAGE = 4; // 128 ms per message
const FILTER_WIDTH = 6;

class Resampler {
  constructor(inputRate, outputRate) {
    this.inputRate = inputRate;
    this.ratio = inputRate / outputRate;
    this.cutoff = 0.99 * 0.5 * Math.min(inputRate, outputRate);
    this.halfWidth = Math.ceil((FILTER_WIDTH * inputRate) / (2 * this.cutoff));
    this.pending = new Float32Array(0);
    this.nextOutputPos = 0;
  }
  kernel(dt) {
    if (Math.abs(dt) >= this.halfWidth) return 0;
    const x = (dt / this.inputRate) * this.cutoff;
    const window = 0.5 + 0.5 * Math.cos((Math.PI * dt) / this.halfWidth);
    const sinc = x === 0 ? 1 : Math.sin(2 * Math.PI * x) / (2 * Math.PI * x);
    return window * sinc * ((2 * this.cutoff) / this.inputRate);
  }
  process(input) {
    const merged = new Float32Array(this.pending.length + input.length);
    merged.set(this.pending);
    merged.set(input, this.pending.length);
    const out = [];
    let pos = this.nextOutputPos;
    while (pos + this.halfWidth < merged.length) {
      let acc = 0;
      const center = Math.floor(pos);
      const from = Math.max(0, center - this.halfWidth);
      const to = Math.min(merged.length - 1, center + this.halfWidth + 1);
      for (let i = from; i <= to; i++) acc += merged[i] * this.kernel(i - pos);
      out.push(acc);
      pos += this.ratio;
    }
    const keepFrom = Math.max(0, Math.floor(pos) - this.halfWidth - 1);
    this.pending = merged.slice(keepFrom);
    this.nextOutputPos = pos - keepFrom;
    return Float32Array.from(out);
  }
}

class CaptureProcessor extends AudioWorkletProcessor {
  constructor(options) {
    super();
    const inputRate = options?.processorOptions?.inputRate ?? sampleRate;
    this.resampler = inputRate === OUTPUT_RATE ? null : new Resampler(inputRate, OUTPUT_RATE);
    this.buffer = new Int16Array(FRAME * FRAMES_PER_MESSAGE);
    this.fill = 0;
    this.out = null;
    this.port.onmessage = (e) => {
      if (e.data?.type === 'port') this.out = e.data.port;
      if (e.data?.type === 'stop') this.stopped = true;
    };
    this.stopped = false;
  }

  process(inputs) {
    if (this.stopped) return false;
    const channel = inputs[0]?.[0];
    if (!channel || channel.length === 0) return true;
    const samples = this.resampler ? this.resampler.process(channel) : channel;
    for (let i = 0; i < samples.length; i++) {
      // float [-1, 1] -> int16, the way AudioRecord delivers PCM_16BIT
      const v = Math.max(-1, Math.min(1, samples[i]));
      this.buffer[this.fill++] = v < 0 ? Math.round(v * 32768) : Math.round(v * 32767);
      if (this.fill === this.buffer.length) {
        const frames = this.buffer;
        this.buffer = new Int16Array(FRAME * FRAMES_PER_MESSAGE);
        this.fill = 0;
        const target = this.out ?? this.port;
        target.postMessage({ type: 'frames', frames }, [frames.buffer]);
      }
    }
    return true;
  }
}

registerProcessor('laberampel-capture', CaptureProcessor);
