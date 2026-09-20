// The in-house colour picker's palette (DEVELOPMENT_PLAN.md §34.7, decision 18), identical to
// app/.../SpeakerColorPicker.PALETTE and res/values/colors.xml speaker_1..12: the eight Okabe-Ito
// colours first (colour-blind safe), then four from the brand indigo family. Slots cycle through
// the same list, so nothing on screen can be a colour that is not one of these twelve.
export const PALETTE = Object.freeze([
  '#E69F00', '#56B4E9', '#009E73', '#F0E442', '#0072B2', '#D55E00', '#CC79A7', '#999999',
  '#332B5C', '#4A4290', '#7B6BC4', '#5F5C72',
]);

export function colourForSlot(slot) {
  return PALETTE[((slot % PALETTE.length) + PALETTE.length) % PALETTE.length];
}

/** Black or white, whichever reads on `hex` (SpeakerColorPicker.contrastingInk). */
export function contrastingInk(hex) {
  const n = Number.parseInt(hex.replace('#', ''), 16);
  const lin = (c) => (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
  const r = lin(((n >> 16) & 0xff) / 255);
  const g = lin(((n >> 8) & 0xff) / 255);
  const b = lin((n & 0xff) / 255);
  const luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
  return luminance > 0.35 ? '#000000' : '#FFFFFF';
}

/** Level-only mode's classic Lärmampel colours (decision 16: no person behind them). */
export const LEVEL_BAND_COLOURS = Object.freeze({ BELOW: '#2E7D32', NEAR: '#F9A825', ABOVE: '#C62828' });

/** Adults-vs-children mode: two fixed class colours from the palette (blue, orange). */
export const CLASS_COLOURS = Object.freeze({ 0: '#0072B2', 1: '#E69F00' });
