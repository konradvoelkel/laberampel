// The table view's share ring (DEVELOPMENT_PLAN.md §34.7; app/.../ShareRingView.kt): one arc
// per visible slot, length proportional to share, in the slot's colour, turn count as small
// ticks on the arc, the current speaker's arc drawn thicker, no oriented text inside the ring.
// Names go in a legend below (built by app.js). Same constants as the Android view.
const STROKE_FRACTION = 0.13;
const CURRENT_STROKE_SCALE = 1.3;
const START_ANGLE_DEG = -90;
const GAP_DEG = 2.5;
const MIN_TICK_SPACING_DEG = 3;
const TICK_WIDTH_FRACTION = 0.006;
const TICK_DEPTH = 0.55;

const rad = (deg) => (deg * Math.PI) / 180;

/**
 * @param canvas HTMLCanvasElement
 * @param items [{ slot, fraction, colour, turns, current }] in stable slot order
 * @param options { trackColour, tickColour }
 */
export function drawRing(canvas, items, { trackColour = 'rgba(128,128,128,0.18)', tickColour = 'rgba(0,0,0,0.55)', background = null } = {}) {
  const dpr = globalThis.devicePixelRatio || 1;
  const cssSize = Math.min(canvas.clientWidth || 260, canvas.clientHeight || canvas.clientWidth || 260);
  const size = Math.max(1, Math.round(cssSize * dpr));
  if (canvas.width !== size || canvas.height !== size) {
    canvas.width = size;
    canvas.height = size;
  }
  const ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, size, size);
  if (background) {
    ctx.fillStyle = background;
    ctx.fillRect(0, 0, size, size);
  }
  const stroke = size * STROKE_FRACTION;
  const radius = size / 2 - (stroke * CURRENT_STROKE_SCALE) / 2 - 2 * dpr;
  const cx = size / 2;
  const cy = size / 2;

  // track
  ctx.beginPath();
  ctx.lineWidth = stroke;
  ctx.strokeStyle = trackColour;
  ctx.arc(cx, cy, radius, 0, 2 * Math.PI);
  ctx.stroke();

  const visible = items.filter((i) => i.fraction > 0);
  if (visible.length === 0) return;
  const gaps = visible.length > 1 ? visible.length : 0;
  const available = 360 - gaps * GAP_DEG;
  let angle = START_ANGLE_DEG;
  ctx.lineCap = 'butt';
  for (const item of visible) {
    const sweep = Math.max(0, available * item.fraction);
    const from = rad(angle);
    const to = rad(angle + sweep);
    ctx.beginPath();
    ctx.lineWidth = item.current ? stroke * CURRENT_STROKE_SCALE : stroke;
    ctx.strokeStyle = item.colour;
    ctx.arc(cx, cy, radius, from, to);
    ctx.stroke();
    // turn ticks: one per turn, evenly spaced along the arc, thinned to MIN_TICK_SPACING_DEG
    const turns = Math.max(0, Math.trunc(item.turns || 0));
    if (turns > 0 && sweep > MIN_TICK_SPACING_DEG) {
      const shown = Math.min(turns, Math.floor(sweep / MIN_TICK_SPACING_DEG));
      const spacing = sweep / (shown + 1);
      ctx.lineWidth = Math.max(1, size * TICK_WIDTH_FRACTION);
      ctx.strokeStyle = tickColour;
      const half = (item.current ? stroke * CURRENT_STROKE_SCALE : stroke) / 2;
      for (let k = 1; k <= shown; k++) {
        const a = rad(angle + spacing * k);
        const inner = radius - half * TICK_DEPTH;
        const outer = radius + half * TICK_DEPTH;
        ctx.beginPath();
        ctx.moveTo(cx + Math.cos(a) * inner, cy + Math.sin(a) * inner);
        ctx.lineTo(cx + Math.cos(a) * outer, cy + Math.sin(a) * outer);
        ctx.stroke();
      }
    }
    angle += sweep + (gaps ? GAP_DEG : 0);
  }
}
