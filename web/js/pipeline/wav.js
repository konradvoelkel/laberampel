// Minimal RIFF/WAVE reader for 16-bit PCM, used by the tests and the parity page. Not used on
// the live audio path (which never sees a file).
export function readWav(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const tag = (o) => String.fromCharCode(view.getUint8(o), view.getUint8(o + 1), view.getUint8(o + 2), view.getUint8(o + 3));
  if (tag(0) !== 'RIFF' || tag(8) !== 'WAVE') throw new Error('not a RIFF/WAVE file');
  let offset = 12;
  let format = null;
  let data = null;
  while (offset + 8 <= view.byteLength) {
    const id = tag(offset);
    const size = view.getUint32(offset + 4, true);
    const body = offset + 8;
    if (id === 'fmt ') {
      format = {
        audioFormat: view.getUint16(body, true),
        channels: view.getUint16(body + 2, true),
        sampleRate: view.getUint32(body + 4, true),
        bitsPerSample: view.getUint16(body + 14, true),
      };
    } else if (id === 'data') {
      data = { start: body, size: Math.min(size, view.byteLength - body) };
    }
    offset = body + size + (size & 1);
  }
  if (!format || !data) throw new Error('WAVE file without fmt/data chunks');
  if (format.audioFormat !== 1 || format.bitsPerSample !== 16) throw new Error('only 16-bit PCM WAVE is supported');
  const frames = Math.floor(data.size / (2 * format.channels));
  const samples = new Int16Array(frames);
  for (let i = 0; i < frames; i++) {
    // first channel only; the fixtures are mono
    samples[i] = view.getInt16(data.start + i * 2 * format.channels, true);
  }
  return { sampleRate: format.sampleRate, channels: format.channels, samples };
}
