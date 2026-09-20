// localStorage-backed settings: exactly the ones app/.../AppSettings.kt keeps, under the same
// key names with a `laberampel.` prefix, and nothing else (DEVELOPMENT_PLAN.md §34.8). Never any
// audio, embedding, name or per-session state. Every read is guarded: storage may be unavailable
// (private mode, blocked site data), and the app must run fine without it.
import { SessionMode, SESSION_MODES, GroupPreset, GROUP_PRESETS, showsLoudnessByDefault, matchingPreset } from './pipeline/session_mode.js';
import { VAD_MODES } from './pipeline/vad_silero.js';
import { DEFAULT_SIMILARITY_THRESHOLD } from './pipeline/online_clusterer.js';
import { DEFAULT_TOO_LOUD_LINE_DB, MIN_LINE_DB, MAX_LINE_DB } from './pipeline/loudness.js';

const PREFIX = 'laberampel.';
const KEY_VAD_MODE = 'vad_mode';
const KEY_CLUSTERING_THRESHOLD = 'clustering_threshold';
const KEY_GROUP_PRESET = 'group_preset';
const KEY_SESSION_MODE = 'session_mode';
const KEY_SHOW_LOUDNESS_PREFIX = 'show_loudness_';
const KEY_TOO_LOUD_LINE_DB = 'too_loud_line_db';
const KEY_CHIME_ABOVE_LINE = 'chime_above_line';
const KEY_TABLE_VIEW = 'table_view';
const KEY_DIM_WHILE_RUNNING = 'dim_while_running';
export const ALL_KEYS = Object.freeze([
  KEY_VAD_MODE, KEY_CLUSTERING_THRESHOLD, KEY_GROUP_PRESET, KEY_SESSION_MODE, KEY_TOO_LOUD_LINE_DB,
  KEY_CHIME_ABOVE_LINE, KEY_TABLE_VIEW, KEY_DIM_WHILE_RUNNING, ...SESSION_MODES.map((m) => KEY_SHOW_LOUDNESS_PREFIX + m),
]);

export const DEFAULT_VAD_MODE = 'NORMAL';
export const DEFAULT_CLUSTERING_THRESHOLD = DEFAULT_SIMILARITY_THRESHOLD;

function storage() {
  try {
    return globalThis.localStorage ?? null;
  } catch {
    return null;
  }
}

function read(key) {
  try {
    return storage()?.getItem(PREFIX + key) ?? null;
  } catch {
    return null;
  }
}

function write(key, value) {
  try {
    storage()?.setItem(PREFIX + key, String(value));
  } catch { /* storage unavailable: settings live for the page only */ }
}

function readFloat(key, fallback) {
  const v = Number.parseFloat(read(key) ?? '');
  return Number.isFinite(v) ? v : fallback;
}

function readBool(key, fallback) {
  const v = read(key);
  return v === null ? fallback : v === 'true';
}

export const settings = {
  get vadMode() {
    const v = read(KEY_VAD_MODE);
    return VAD_MODES.includes(v) ? v : DEFAULT_VAD_MODE;
  },
  set vadMode(v) {
    if (VAD_MODES.includes(v)) write(KEY_VAD_MODE, v);
  },

  get clusteringThreshold() {
    return Math.min(1, Math.max(0, readFloat(KEY_CLUSTERING_THRESHOLD, DEFAULT_CLUSTERING_THRESHOLD)));
  },
  set clusteringThreshold(v) {
    write(KEY_CLUSTERING_THRESHOLD, Math.min(1, Math.max(0, v)));
  },

  /** The stored preset, or the one matching the stored threshold when none was stored. */
  get groupPreset() {
    const v = read(KEY_GROUP_PRESET);
    return GROUP_PRESETS.includes(v) ? v : matchingPreset(this.clusteringThreshold);
  },
  set groupPreset(v) {
    if (GROUP_PRESETS.includes(v)) write(KEY_GROUP_PRESET, v);
  },

  get sessionMode() {
    const v = read(KEY_SESSION_MODE);
    return SESSION_MODES.includes(v) ? v : SessionMode.VOICES;
  },
  set sessionMode(v) {
    if (SESSION_MODES.includes(v)) write(KEY_SESSION_MODE, v);
  },

  showLoudness(mode) {
    return readBool(KEY_SHOW_LOUDNESS_PREFIX + mode, showsLoudnessByDefault(mode));
  },
  setShowLoudness(mode, show) {
    write(KEY_SHOW_LOUDNESS_PREFIX + mode, !!show);
  },

  get tooLoudLineDb() {
    return Math.min(MAX_LINE_DB, Math.max(MIN_LINE_DB, readFloat(KEY_TOO_LOUD_LINE_DB, DEFAULT_TOO_LOUD_LINE_DB)));
  },
  set tooLoudLineDb(v) {
    write(KEY_TOO_LOUD_LINE_DB, Math.min(MAX_LINE_DB, Math.max(MIN_LINE_DB, v)));
  },

  get chimeAboveLine() {
    return readBool(KEY_CHIME_ABOVE_LINE, false);
  },
  set chimeAboveLine(v) {
    write(KEY_CHIME_ABOVE_LINE, !!v);
  },

  /** Table view is off by default in portrait and on in landscape, unless the person chose. */
  tableView(isLandscape) {
    return readBool(KEY_TABLE_VIEW, !!isLandscape);
  },
  setTableView(enabled) {
    write(KEY_TABLE_VIEW, !!enabled);
  },

  get dimWhileRunning() {
    return readBool(KEY_DIM_WHILE_RUNNING, true);
  },
  set dimWhileRunning(v) {
    write(KEY_DIM_WHILE_RUNNING, !!v);
  },

  resetToDefaults() {
    try {
      const s = storage();
      if (!s) return;
      for (const key of ALL_KEYS) s.removeItem(PREFIX + key);
    } catch { /* ignore */ }
  },
};

export { GroupPreset };
