// Lint for the browser app (DEVELOPMENT_PLAN.md §78). No dependencies: only core rules that find
// bugs (undefined or unused names, unreachable code, duplicate keys, fall-through), run through
// `npx eslint@<pinned> -c web/eslint.config.mjs` in CI, so nothing is added to package.json.
const browser = ['window', 'document', 'navigator', 'location', 'console', 'fetch', 'URL', 'performance',
  'AudioContext', 'AudioWorkletNode', 'AudioWorkletProcessor', 'registerProcessor', 'sampleRate',
  'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'requestAnimationFrame',
  'cancelAnimationFrame', 'localStorage', 'self', 'caches', 'Blob', 'TextDecoder', 'TextEncoder',
  'WebAssembly', 'crypto', 'structuredClone', 'Event', 'CustomEvent', 'HTMLElement', 'MediaStream',
  'AbortController', 'matchMedia', 'getComputedStyle', 'clients', 'Response', 'Request', 'Image',
  'queueMicrotask', 'screen', 'history', 'DOMParser', 'KeyboardEvent', 'PointerEvent', 'Node',
  'atob', 'btoa', 'FileReader', 'File', 'FormData', 'Headers', 'URLSearchParams', 'isSecureContext',
  'WakeLock', 'Notification', 'ResizeObserver', 'MutationObserver', 'IntersectionObserver',
  'BroadcastChannel', 'MessageChannel', 'Worker', 'SharedArrayBuffer', 'Atomics', 'indexedDB',
  'OffscreenCanvas', 'alert', 'confirm', 'CSS'];
const node = ['process', 'Buffer', 'globalThis'];

export default [{
  files: ['**/*.js', '**/*.mjs'],
  languageOptions: {
    ecmaVersion: 2024,
    sourceType: 'module',
    globals: Object.fromEntries([...browser, ...node].map((n) => [n, 'readonly'])),
  },
  rules: {
    'no-undef': 'error',
    'no-unused-vars': ['error', { args: 'none' }],
    'no-unreachable': 'error',
    'no-dupe-keys': 'error',
    'no-redeclare': 'error',
    'no-fallthrough': 'error',
    'no-self-assign': 'error',
    'prefer-const': 'error',
    'no-var': 'error',
  },
}, {
  ignores: ['vendor/**', 'node_modules/**'],
}];
