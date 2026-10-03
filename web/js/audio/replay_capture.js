// A Capture that plays a fixture recording through the real worklet/worker pipeline instead of
// opening the microphone -- for driving the setup -> running -> summary screens end to end without
// a real mic (manual testing, demos, or a browser-automation UX run). Enabled by the app with
// ?replay=1 (js/ui/app.js), never on its own.
//
// The fixture (test/fixtures/composed5_fixture.wav: 120 s, five real AMI speakers composed onto
// one timeline, CC BY 4.0 -- see test/fixtures/composed5_fixture_ATTRIBUTION.md) lives under
// test/, which site/build.sh already excludes from the deployed /app/ tree. That is deliberate:
// this class, and the fixture it fetches, must never ship to laberampel.de. Do not move the
// fixture out of test/ without re-checking site/build.sh's exclusion list.

import { Capture, TARGET_RATE } from './capture.js';

const FIXTURE_URL = new URL('../../test/fixtures/composed5_fixture.wav', import.meta.url).href;
const LOOP_GAP_S = 2; // silence between loops, so a long manual test sees a real end-of-speech

export class ReplayCapture extends Capture {
  async start() {
    if (this.running) return this.channel.port1;
    let context;
    try {
      context = new AudioContext({ sampleRate: TARGET_RATE, latencyHint: 'interactive' });
    } catch {
      context = new AudioContext({ latencyHint: 'interactive' });
    }
    this.context = context;
    this.sampleRate = context.sampleRate;
    const response = await fetch(FIXTURE_URL);
    if (!response.ok) {
      await context.close();
      this.context = null;
      const e = new Error(
        `replay fixture missing (HTTP ${response.status}) -- test/fixtures/composed5_fixture.wav ` +
        'is deliberately excluded from the deployed site; ?replay=1 only works when test/ is served too',
      );
      e.name = 'NotFoundError';
      throw e;
    }
    const decoded = await context.decodeAudioData(await response.arrayBuffer());
    const gapFrames = Math.round(LOOP_GAP_S * decoded.sampleRate);
    const buffer = context.createBuffer(decoded.numberOfChannels, decoded.length + gapFrames, decoded.sampleRate);
    for (let ch = 0; ch < decoded.numberOfChannels; ch++) buffer.copyToChannel(decoded.getChannelData(ch), ch);
    await context.audioWorklet.addModule(this.workletUrl);
    if (context.state !== 'running') await context.resume();
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.loop = true;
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
    source.start();
    this.source = source;
    this.deviceId = 'replay-fixture';
    return this.channel.port1;
  }

  /** @override Capture never had a real stream, so the base getter (reads this.stream) is wrong here. */
  currentLabel() {
    return 'composed5_fixture.wav — test fixture, not a real microphone';
  }
}
