// The in-house colour picker's palette (DEVELOPMENT_PLAN.md §34.7, decision 18), identical to
// app/.../SpeakerColorPicker.PALETTE and res/values/colors.xml speaker_1..12: the eight Okabe-Ito
// colours first (colour-blind safe), then four hand-pick swatches. Slots cycle through the same
// list, so nothing on screen can be a colour that is not one of these twelve -- and since the
// clusterer caps at 8 speakers, only the Okabe-Ito eight are ever assigned automatically.
// The last four were the old indigo brand's hexes until 2026-09-24; with the brand now magenta
// (§38) they were re-derived for maximum separation under normal and colour-blind vision
// (0.0285 -> 0.0866 Oklab dE). Keep in step with tools/speaker_palette.py, which checks both.
export const PALETTE = Object.freeze([
  '#E69F00', '#56B4E9', '#009E73', '#F0E442', '#0072B2', '#D55E00', '#CC79A7', '#999999',
  '#1A4901', '#602D93', '#D4BB82', '#984979',
]);

export function colourForSlot(slot) {
  return PALETTE[((slot % PALETTE.length) + PALETTE.length) % PALETTE.length];
}

// The relative luminance at which black and white ink are equally legible: WCAG 2.1 contrast is
// (L1+0.05)/(L2+0.05), so white gives 1.05/(Y+0.05) and black gives (Y+0.05)/0.05, equal at
// Y = sqrt(1.05 * 0.05) - 0.05. Above it black wins, below it white does; nothing here is a
// preference. It was 0.35 until 2026-09-24, which left a 2.85:1 check mark on the grey swatch
// (DEVELOPMENT_PLAN.md §38.3, §38.7). Keep in step with SpeakerColorPicker.
export const INK_CROSSOVER_LUMINANCE = 0.17912878474779202; // Math.sqrt(1.05 * 0.05) - 0.05

/** Black or white, whichever reads on `hex` (SpeakerColorPicker.contrastingInk). */
export function contrastingInk(hex) {
  const n = Number.parseInt(hex.replace('#', ''), 16);
  const lin = (c) => (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
  const r = lin(((n >> 16) & 0xff) / 255);
  const g = lin(((n >> 8) & 0xff) / 255);
  const b = lin((n & 0xff) / 255);
  const luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
  return luminance > INK_CROSSOVER_LUMINANCE ? '#000000' : '#FFFFFF';
}

/** Level-only mode's classic Lärmampel colours (decision 16: no person behind them). */
export const LEVEL_BAND_COLOURS = Object.freeze({ BELOW: '#2E7D32', NEAR: '#F9A825', ABOVE: '#C62828' });

/** Adults-vs-children mode: two fixed class colours from the palette (blue, orange). */
export const CLASS_COLOURS = Object.freeze({ 0: '#0072B2', 1: '#E69F00' });
