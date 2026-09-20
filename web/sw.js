// Service worker: makes the site work offline after the first load by precaching the app shell
// and the vendored runtime/models (DEVELOPMENT_PLAN.md §34.8). Cache-first for everything in the
// list; anything not in the list is fetched from the network only if it is same-origin (there is
// nothing else to fetch), and never cached. Bump CACHE_VERSION when any listed file changes.
//
// Privacy: the cache holds only the site's own static files. No request or response that carries
// audio exists anywhere in this app, so there is nothing of that kind to cache.
const CACHE_VERSION = 'laberampel-web-v1';
const PRECACHE = [
  './',
  './index.html',
  './for-the-room.html',
  './manifest.webmanifest',
  './css/app.css',
  './icons/icon.svg',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './js/i18n.js',
  './js/settings.js',
  './js/ui/app.js',
  './js/ui/for_the_room.js',
  './js/ui/ring.js',
  './js/ui/colours.js',
  './js/audio/capture.js',
  './js/audio/capture_worklet.js',
  './js/audio/pipeline_worker.js',
  './js/pipeline/ort.js',
  './js/pipeline/wav.js',
  './js/pipeline/vad_silero.js',
  './js/pipeline/fbank.js',
  './js/pipeline/embedder.js',
  './js/pipeline/segment_accumulator.js',
  './js/pipeline/online_clusterer.js',
  './js/pipeline/session_clusterer.js',
  './js/pipeline/blended_slot_detector.js',
  './js/pipeline/speaker_time_aggregator.js',
  './js/pipeline/turn_tracker.js',
  './js/pipeline/loudness.js',
  './js/pipeline/adult_child.js',
  './js/pipeline/enrolment.js',
  './js/pipeline/session_mode.js',
  './js/pipeline/resample.js',
  './models/adult_child_logreg.json',
  './vendor/onnxruntime-web/ort.wasm.min.mjs',
  './vendor/onnxruntime-web/ort-wasm-simd-threaded.mjs',
  './vendor/onnxruntime-web/ort-wasm-simd-threaded.wasm',
  './vendor/models/silero_vad.onnx',
  './vendor/models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx',
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_VERSION).then(async (cache) => {
      // Add one by one so a single optional file (e.g. the classifier JSON) cannot fail the
      // whole install.
      for (const url of PRECACHE) {
        try { await cache.add(url); } catch { /* optional or not present */ }
      }
      await self.skipWaiting();
    }),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE_VERSION).map((k) => caches.delete(k)))).then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin || event.request.method !== 'GET') return;
  event.respondWith(
    caches.match(event.request, { ignoreSearch: true }).then((cached) => cached || fetch(event.request)),
  );
});
