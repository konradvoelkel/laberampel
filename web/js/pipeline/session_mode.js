// Port of app/.../SessionMode.kt: the three ways a session can run (DEVELOPMENT_PLAN.md §34.2)
// and the group presets (§34.3). Nothing about the mode changes what is persisted: none of them
// writes audio or embeddings.

export const SessionMode = Object.freeze({
  /** VAD -> segments -> embedding -> clustering -> per-voice time, turns, loudness. Default. */
  VOICES: 'VOICES',
  /** VAD -> segments -> embedding -> adult/child classifier. No clustering, no identity. */
  ADULTS_VS_CHILDREN: 'ADULTS_VS_CHILDREN',
  /** VAD + frame RMS only; the embedder is never loaded. The one mode allowed the classic
   * traffic-light colours (decision 16): there is no person behind the colour. */
  LEVEL_ONLY: 'LEVEL_ONLY',
});
export const SESSION_MODES = Object.freeze(Object.values(SessionMode));

/** Loudness marker on unless the person said otherwise: off for a family table, on at school. */
export function showsLoudnessByDefault(mode) {
  return mode !== SessionMode.VOICES;
}

export function usesEmbedder(mode) {
  return mode !== SessionMode.LEVEL_ONLY;
}

/** Group presets: the similarity threshold §30.10 measured for each kind of room; CUSTOM means
 * the knob was moved by hand and its value stands. */
export const GroupPreset = Object.freeze({
  ADULTS: 'ADULTS',
  MIXED: 'MIXED',
  CHILDREN: 'CHILDREN',
  CUSTOM: 'CUSTOM',
});
export const GROUP_PRESET_THRESHOLD = Object.freeze({ ADULTS: 0.4, MIXED: 0.5, CHILDREN: 0.55, CUSTOM: null });
export const GROUP_PRESETS = Object.freeze(Object.keys(GROUP_PRESET_THRESHOLD));

/** The threshold a session should run with under this preset, given the knob's own value. */
export function thresholdFor(preset, knobValue) {
  const t = GROUP_PRESET_THRESHOLD[preset];
  return t ?? Math.min(1, Math.max(0, knobValue));
}

/** The named preset whose threshold equals `threshold` (to tolerance), else CUSTOM. */
export function matchingPreset(threshold) {
  for (const [name, t] of Object.entries(GROUP_PRESET_THRESHOLD)) {
    if (t !== null && Math.abs(t - threshold) < 1e-4) return name;
  }
  return GroupPreset.CUSTOM;
}
