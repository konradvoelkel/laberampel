// The web analogue of ManifestPermissionsTest: the privacy properties are checked, not asserted.
// Static scan of every first-party source file for (1) any absolute http(s) URL, (2) any network
// API other than same-origin fetch() in the three places that are allowed to load same-origin
// files, (3) any storage API outside settings.js, and (4) the CSP meta tags with the directives
// the README documents. If a future change needs an exception, it has to be added here on
// purpose, in a commit that explains it.
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const WEB = fileURLToPath(new URL('..', import.meta.url));

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const rel = relative(WEB, p);
    if (rel.startsWith('vendor') || rel.startsWith('node_modules') || rel.startsWith('icons')) continue;
    if (rel === 'test/no_network.test.mjs') continue; // the scanner names the APIs it forbids
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(m?js|html|webmanifest|css)$/.test(name)) out.push(p);
  }
  return out;
}

function stripComments(source, file) {
  if (file.endsWith('.html')) return source.replace(/<!--[\s\S]*?-->/g, '');
  return source.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:'"`])\/\/.*$/gm, '$1');
}

const files = walk(WEB);
// js/audio/replay_capture.js fetches the test fixture for ?replay=1 (manual/automated UX testing
// without a microphone, never user-facing) -- same-origin only, like the other three.
const FETCH_ALLOWED = new Set(['js/pipeline/ort.js', 'js/audio/pipeline_worker.js', 'sw.js', 'test/parity.js', 'js/audio/replay_capture.js']);
const STORAGE_ALLOWED = new Set(['js/settings.js']);
// Open Graph (DEVELOPMENT_PLAN.md §45). A sharing card is worthless with relative URLs, so
// <meta property="og:..."> and <link rel="canonical"> are the one place in web/ allowed to name
// a host. They are metadata read by crawlers off the served HTML; the page itself never fetches
// them, so nothing here widens the CSP. The hole is kept narrow on purpose: these tags are cut
// out before the per-file scan below, and the test right after it re-reads every URL that was
// cut out and insists it points at the site's own origin and nowhere else.
// Since §67 the same holds for <link rel="alternate" hreflang="..."> on the two rationale pages:
// the language links crawlers need are absolute by definition, no renderer fetches them, and they
// go through the same own-origin check as the card tags.
const SITE_ORIGIN = 'https://laberampel.de';
const SOCIAL_TAG = /<meta property="og:[a-z_:]+" content="[^"]*"|<link rel="canonical" href="[^"]*"|<link rel="alternate" hreflang="[a-zA-Z-]+" href="[^"]*"/g;
const socialUrls = (html) => (html.match(SOCIAL_TAG) ?? []).flatMap((t) => t.match(/https?:\/\/[^\s'"`<>)]+/g) ?? []);

describe('no network, no storage (static scan of web/)', () => {
  test('scans a meaningful set of files', () => {
    assert.ok(files.length > 20, `only ${files.length} files found`);
  });

  for (const file of files) {
    const rel = relative(WEB, file);
    const code = stripComments(readFileSync(file, 'utf8'), file).replace(SOCIAL_TAG, '');
    test(`${rel}: no absolute URLs, no network APIs beyond allowed same-origin fetch, no storage`, () => {
      const urls = code.match(/https?:\/\/[^\s'"`<>)]+/g) ?? [];
      assert.deepEqual(urls, [], `absolute URL(s) in ${rel}: ${urls.join(', ')}`);
      for (const api of ['XMLHttpRequest', 'WebSocket', 'sendBeacon', 'EventSource', 'importScripts(', 'RTCPeerConnection']) {
        assert.ok(!code.includes(api), `${api} in ${rel}`);
      }
      if (!FETCH_ALLOWED.has(rel)) assert.ok(!/\bfetch\s*\(/.test(code), `fetch() in ${rel} (only ${[...FETCH_ALLOWED].join(', ')} may load same-origin files)`);
      for (const api of ['indexedDB', 'sessionStorage', 'document.cookie', 'createObjectURL', 'showSaveFilePicker', 'MediaRecorder']) {
        assert.ok(!code.includes(api), `${api} in ${rel}`);
      }
      if (!STORAGE_ALLOWED.has(rel)) assert.ok(!code.includes('localStorage'), `localStorage in ${rel} (only settings.js may use it)`);
    });
  }

  test('settings.js persists only the Android settings keys', () => {
    const code = readFileSync(join(WEB, 'js/settings.js'), 'utf8');
    const keys = [...code.matchAll(/const KEY_[A-Z_]+ = '([a-z_]+)'/g)].map((m) => m[1]);
    assert.deepEqual(keys.sort(), ['chime_above_line', 'clustering_threshold', 'dim_while_running', 'group_preset', 'session_mode', 'show_loudness_', 'table_view', 'too_loud_line_db', 'vad_mode']);
  });

  test('ort.js pins wasmPaths to the vendored folder so the runtime never falls back to a CDN', () => {
    const code = readFileSync(join(WEB, 'js/pipeline/ort.js'), 'utf8');
    assert.match(code, /wasmPaths = new URL\('\.\.\/\.\.\/vendor\/onnxruntime-web\/'/);
    assert.match(code, /numThreads = 1/);
  });

  test('index.html carries the documented CSP', () => {
    const html = readFileSync(join(WEB, 'index.html'), 'utf8');
    const csp = html.match(/http-equiv="Content-Security-Policy" content="([^"]+)"/)?.[1];
    assert.ok(csp, 'CSP meta missing');
    for (const directive of ["default-src 'self'", "script-src 'self' 'wasm-unsafe-eval'", "worker-src 'self'", "connect-src 'self'", "style-src 'self'", "object-src 'none'", "base-uri 'none'", "form-action 'none'", "frame-src 'none'", "media-src 'none'"]) {
      assert.ok(csp.includes(directive), `CSP lacks ${directive}`);
    }
    assert.ok(!csp.includes('unsafe-inline'), 'CSP must not allow inline scripts or styles');
    assert.ok(!/<script(?![^>]*\bsrc=)/.test(html), 'inline <script> in index.html');
    assert.ok(!/\sstyle="/.test(html), 'inline style attribute in index.html');
    const room = readFileSync(join(WEB, 'for-the-room.html'), 'utf8');
    assert.ok(room.includes("connect-src 'none'"), 'for-the-room.html should need no connections at all');
  });

  test('no third-party script or stylesheet is referenced from any page', () => {
    for (const file of files.filter((f) => f.endsWith('.html'))) {
      const html = readFileSync(file, 'utf8');
      for (const m of html.matchAll(/<(?:script|link)[^>]*(?:src|href)="([^"]+)"/g)) {
        // metadata, not a loaded resource; their URLs are held to the site's origin below
        if (m[0].startsWith('<link rel="canonical"') || m[0].startsWith('<link rel="alternate" hreflang=')) continue;
        assert.ok(!/^(https?:)?\/\//.test(m[1]), `${relative(WEB, file)} references ${m[1]}`);
      }
    }
  });

  test('the only absolute URLs in web/ are sharing-card tags pointing at the site itself', () => {
    let found = 0;
    for (const file of files.filter((f) => f.endsWith('.html'))) {
      for (const url of socialUrls(readFileSync(file, 'utf8'))) {
        assert.ok(url.startsWith(`${SITE_ORIGIN}/`),
          `${relative(WEB, file)}: ${url} is not on ${SITE_ORIGIN}`);
        found += 1;
      }
    }
    // If the tags ever vanish the scan above would pass for the wrong reason, so say so here.
    assert.ok(found >= 3, `only ${found} og:/canonical URLs found; index.html should carry a card`);
  });

  test('index.html carries a complete Open Graph card', () => {
    const html = readFileSync(join(WEB, 'index.html'), 'utf8');
    for (const tag of ['og:type', 'og:title', 'og:description', 'og:url', 'og:image',
                       'og:image:width', 'og:image:height', 'og:image:alt']) {
      assert.match(html, new RegExp(`<meta property="${tag}" content="[^"]+"`), `no ${tag}`);
    }
    assert.match(html, /<meta name="twitter:card" content="summary_large_image">/);
    assert.match(html, /<link rel="canonical" href="[^"]+">/);
    // The card is 1200x630 (tools/render_social_card.py); the declared size must be the real one.
    assert.match(html, /<meta property="og:image:width" content="1200">/);
    assert.match(html, /<meta property="og:image:height" content="630">/);
  });

  test('the vendored onnxruntime-web is present and its CDN fallback is overridden (informational)', (t) => {
    let code;
    try { code = readFileSync(join(WEB, 'vendor/onnxruntime-web/ort.wasm.min.mjs'), 'utf8'); } catch { t.skip('vendor not fetched'); return; }
    const cdn = code.includes('cdn.jsdelivr.net');
    t.diagnostic(`ort.wasm.min.mjs mentions cdn.jsdelivr.net: ${cdn} (ort.js pins wasmPaths to the vendored folder regardless, and connect-src 'self' would block a CDN)`);
  });
});
