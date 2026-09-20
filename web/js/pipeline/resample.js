// Resampling to 16 kHz for the rare case the browser will not open the AudioContext at 16 kHz
// (README "Resampling"). Windowed-sinc (Hann window, 6 zero crossings, cutoff 0.99 * Nyquist of
// the lower rate), the same shape as sherpa-onnx's LinearResample defaults, computed per output
// sample with a running input position so it works in streaming chunks. Used only by the
// AudioWorklet fallback path; the normal path asks the AudioContext for 16 kHz and the browser's
// own resampler does the work.

const FILTER_WIDTH = 6; // zero crossings per side

export class StreamingResampler {
  constructor(inputRate, outputRate) {
    if (inputRate <= 0 || outputRate <= 0) throw new Error('rates must be positive');
    this.inputRate = inputRate;
    this.outputRate = outputRate;
    this.ratio = inputRate / outputRate;
    const minRate = Math.min(inputRate, outputRate);
    this.cutoff = 0.99 * 0.5 * minRate;
    // half-width of the kernel in input samples
    this.halfWidth = Math.ceil((FILTER_WIDTH * inputRate) / (2 * this.cutoff));
    this.pending = new Float32Array(0);
    this.nextOutputPos = 0; // position of the next output sample, in input-sample units, relative to pending[0]
  }

  kernel(dt) {
    // dt in input samples; windowed sinc at the cutoff frequency
    const x = (dt / this.inputRate) * this.cutoff; // in cutoff cycles
    const halfWindow = this.halfWidth;
    if (Math.abs(dt) >= halfWindow) return 0;
    const window = 0.5 + 0.5 * Math.cos((Math.PI * dt) / halfWindow);
    const sinc = x === 0 ? 1 : Math.sin(2 * Math.PI * x) / (2 * Math.PI * x); // sinc(2 fc t)
    return window * sinc * ((2 * this.cutoff) / this.inputRate);
  }

  /** @param input Float32Array chunk; @returns Float32Array of output samples produced so far */
  process(input) {
    if (this.inputRate === this.outputRate) return Float32Array.from(input);
    const merged = new Float32Array(this.pending.length + input.length);
    merged.set(this.pending);
    merged.set(input, this.pending.length);
    const out = [];
    let pos = this.nextOutputPos;
    // an output sample at position p needs input samples p-halfWidth .. p+halfWidth
    while (pos + this.halfWidth < merged.length) {
      let acc = 0;
      const center = Math.floor(pos);
      const from = Math.max(0, center - this.halfWidth);
      const to = Math.min(merged.length - 1, center + this.halfWidth + 1);
      for (let i = from; i <= to; i++) acc += merged[i] * this.kernel(i - pos);
      out.push(acc);
      pos += this.ratio;
    }
    // keep what future outputs still need
    const keepFrom = Math.max(0, Math.floor(pos) - this.halfWidth - 1);
    this.pending = merged.slice(keepFrom);
    this.nextOutputPos = pos - keepFrom;
    return Float32Array.from(out);
  }
}
