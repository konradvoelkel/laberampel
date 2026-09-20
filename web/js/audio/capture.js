// Main-thread microphone control: device listing, getUserMedia, an AudioContext at 16 kHz with
// the capture worklet, and a MessageChannel that hands the worklet's frames to the pipeline
// worker directly (see capture_worklet.js). Nothing here ever sees the samples.
//
// Constraints mirror the phone's VOICE_RECOGNITION source as far as the web allows: echo
// cancellation, noise suppression and automatic gain control off, mono. AGC off keeps the
// loudness marker meaningful (§34.5); the README says why and how to change it.

export const TARGET_RATE = 16000;

export async function listMicrophones() {
  if (!navigator.mediaDevices?.enumerateDevices) return [];
  const devices = await navigator.mediaDevices.enumerateDevices();
  return devices.filter((d) => d.kind === 'audioinput').map((d) => ({ deviceId: d.deviceId, label: d.label }));
}

export class Capture {
  constructor(workletUrl) {
    this.workletUrl = workletUrl;
    this.context = null;
    this.stream = null;
    this.node = null;
    this.channel = null;
    this.deviceId = null;
    /** Actual context rate; if it is not 16000 the worklet resamples. */
    this.sampleRate = null;
  }

  get running() {
    return this.node !== null;
  }

  /**
   * Opens the microphone and starts delivering frames on the returned MessagePort (transfer it
   * to the worker). Throws DOMException NotAllowedError / NotFoundError like getUserMedia.
   */
  async start(deviceId = null) {
    if (this.running) return this.channel.port1;
    const constraints = {
      audio: {
        channelCount: { ideal: 1 },
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
        ...(deviceId ? { deviceId: { exact: deviceId } } : {}),
      },
    };
    this.stream = await navigator.mediaDevices.getUserMedia(constraints);
    this.deviceId = deviceId;
    let context;
    try {
      context = new AudioContext({ sampleRate: TARGET_RATE, latencyHint: 'interactive' });
    } catch {
      // Some browsers refuse a fixed sample rate; the worklet then resamples.
      context = new AudioContext({ latencyHint: 'interactive' });
    }
    this.context = context;
    this.sampleRate = context.sampleRate;
    await context.audioWorklet.addModule(this.workletUrl);
    if (context.state !== 'running') await context.resume();
    const source = context.createMediaStreamSource(this.stream);
    this.node = new AudioWorkletNode(context, 'laberampel-capture', {
      numberOfInputs: 1,
      numberOfOutputs: 0,
      channelCount: 1,
      channelCountMode: 'explicit',
      channelInterpretation: 'speakers',
      processorOptions: { inputRate: context.sampleRate },
    });
    this.channel = new MessageChannel();
    this.node.port.postMessage({ type: 'port', port: this.channel.port2 }, [this.channel.port2]);
    source.connect(this.node);
    this.source = source;
    return this.channel.port1;
  }

  /** The label of the device actually opened (empty until permission is granted). */
  currentLabel() {
    return this.stream?.getAudioTracks()[0]?.label ?? '';
  }

  /** Short beep for the level-only chime (§34.5), played through the same context. */
  chime(durationMs = 180, frequency = 880) {
    const ctx = this.context;
    if (!ctx) return;
    try {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.frequency.value = frequency;
      gain.gain.value = 0.15;
      osc.connect(gain).connect(ctx.destination);
      const now = ctx.currentTime;
      osc.start(now);
      gain.gain.setValueAtTime(0.15, now + durationMs / 1000 - 0.02);
      gain.gain.linearRampToValueAtTime(0, now + durationMs / 1000);
      osc.stop(now + durationMs / 1000);
    } catch { /* audio output is optional */ }
  }

  async stop() {
    try { this.node?.port.postMessage({ type: 'stop' }); } catch { /* ignore */ }
    try { this.source?.disconnect(); } catch { /* ignore */ }
    try { this.node?.disconnect(); } catch { /* ignore */ }
    for (const track of this.stream?.getTracks() ?? []) track.stop();
    const ctx = this.context;
    this.node = null;
    this.source = null;
    this.stream = null;
    this.context = null;
    this.channel = null;
    if (ctx) {
      try { await ctx.close(); } catch { /* ignore */ }
    }
  }
}
