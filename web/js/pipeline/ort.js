// One place that knows where onnxruntime-web lives and how it is configured, shared by the
// worker (browser) and the node tests so both run the identical vendored runtime
// (web/THIRD_PARTY_PROVENANCE.md). Import is static so a bundler-free ES-module site and node
// both resolve it; the .wasm next to it is located through `wasmPaths`.
//
// numThreads = 1 on purpose: the multi-threaded build needs SharedArrayBuffer, which needs
// cross-origin isolation headers (COOP/COEP) that a "folder on any host" cannot promise. One
// thread is plenty: Silero VAD is ~1 ms per 32 ms frame and ERes2Net ~50-150 ms per segment.
import * as ort from '../../vendor/onnxruntime-web/ort.wasm.min.mjs';

let configured = false;

export function configureOrt() {
  if (configured) return ort;
  ort.env.wasm.numThreads = 1;
  ort.env.wasm.proxy = false;
  ort.env.wasm.wasmPaths = new URL('../../vendor/onnxruntime-web/', import.meta.url).href;
  ort.env.logLevel = 'error';
  configured = true;
  return ort;
}

/** Loads an .onnx file as bytes. In the browser this is a same-origin fetch (CSP: connect-src
 * 'self'); in node it reads the file so the tests never touch the network. */
export async function loadModelBytes(url) {
  if (typeof process === 'object' && process.versions?.node && !globalThis.window) {
    const { readFileSync } = await import('node:fs');
    const { fileURLToPath } = await import('node:url');
    const path = url instanceof URL ? fileURLToPath(url) : url;
    return new Uint8Array(readFileSync(path));
  }
  const response = await fetch(url);
  if (!response.ok) throw new Error(`could not load model ${url}: HTTP ${response.status}`);
  return new Uint8Array(await response.arrayBuffer());
}

export async function createSession(modelBytes) {
  const rt = configureOrt();
  return rt.InferenceSession.create(modelBytes, {
    executionProviders: ['wasm'],
    graphOptimizationLevel: 'all',
    intraOpNumThreads: 1,
    interOpNumThreads: 1,
  });
}

export { ort };
