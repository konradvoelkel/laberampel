// Port of app/.../TurnTracker.kt (DEVELOPMENT_PLAN.md §34.5). Seconds say who held the floor;
// turns say who got it at all.
//
// A turn is a maximal run of segments assigned to one slot such that consecutive segments of
// that slot are separated by less than turnGapMs -- the gap being this segment's start minus the
// previous segment's end for the same slot, start = arrival time - duration -- and no segment of
// another slot lies between them. A turn is counted when it starts. A backchannel from someone
// else ends a turn, deliberately (the rationale page says so).
//
// Per slot: turns, longestTurnMs (sum of that turn's segment durations) and currentTurnMs (the
// ongoing turn's length while the slot is the last one heard, else 0). No clock of its own: every
// call takes the time as an argument, which is what makes the definition testable to the ms.

export const TURN_GAP_MS = 2000;
export const TURN_SILENCE_HINT_MS = 300000;

export class TurnTracker {
  constructor(turnGapMs = TURN_GAP_MS) {
    this.turnGapMs = turnGapMs;
    this.slots = new Map(); // slot -> { turns, longestTurnMs, currentTurnMs, lastEndMs, lastTurnStartMs }
    this.lastSlot = null;
  }

  /** Records one completed segment of durationMs for slot that arrived (ended) at arrivalMs.
   * Returns whether this segment started a new turn. */
  addSegment(slot, durationMs, arrivalMs) {
    let state = this.slots.get(slot);
    if (!state) {
      state = { turns: 0, longestTurnMs: 0, currentTurnMs: 0, lastEndMs: null, lastTurnStartMs: null };
      this.slots.set(slot, state);
    }
    const startMs = arrivalMs - durationMs;
    const continues = this.lastSlot === slot && state.lastEndMs !== null && startMs - state.lastEndMs < this.turnGapMs;
    if (continues) {
      state.currentTurnMs += durationMs;
    } else {
      state.turns += 1;
      state.currentTurnMs = durationMs;
      state.lastTurnStartMs = startMs;
    }
    if (state.currentTurnMs > state.longestTurnMs) state.longestTurnMs = state.currentTurnMs;
    state.lastEndMs = arrivalMs;
    this.lastSlot = slot;
    return !continues;
  }

  /** Forgets one slot (the clusterer reclaimed it), so the newcomer inherits no turn count. */
  resetSlot(slot) {
    this.slots.delete(slot);
    if (this.lastSlot === slot) this.lastSlot = null;
  }

  reset() {
    this.slots.clear();
    this.lastSlot = null;
  }

  /** Snapshot of every slot that has had at least one segment: slot -> Stats. */
  snapshot() {
    const out = {};
    for (const [slot, s] of this.slots) {
      out[slot] = {
        turns: s.turns,
        longestTurnMs: s.longestTurnMs,
        currentTurnMs: this.lastSlot === slot ? s.currentTurnMs : 0,
        lastHeardAtMs: s.lastEndMs,
        lastTurnStartedAtMs: s.lastTurnStartMs,
      };
    }
    return out;
  }

  /** The "hasn't had a turn in a while" hint: slots with >= 1 turn whose last segment ended at
   * least silenceMs before nowMs, while at least one OTHER slot started a turn inside that
   * window. Quiet during a break (everyone quiet) is not flagged. Returns a Set of slots. */
  slotsWithoutTurnFor(silenceMs, nowMs) {
    const windowStartMs = nowMs - silenceMs;
    const out = new Set();
    for (const [slot, s] of this.slots) {
      if (s.turns < 1 || nowMs - s.lastEndMs < silenceMs) continue;
      for (const [other, o] of this.slots) {
        if (other !== slot && o.lastTurnStartMs !== null && o.lastTurnStartMs >= windowStartMs) {
          out.add(slot);
          break;
        }
      }
    }
    return out;
  }
}
