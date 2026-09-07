"""The product metric DEVELOPMENT_PLAN.md §1 asks for but nothing computed until 2026-09-07:
how far off is the reported per-speaker *share* of talk time from the truth?

DER (what every earlier result file reports) penalises turn-boundary errors the app's UI never
shows. Laberampel only displays "Anna 41%, Ben 30%, ...", so the number that matters is the
per-speaker share error after matching found slots to true speakers. Matching is done the same
way DER does it -- maximise total overlap (Hungarian assignment) -- rather than by sorting the
share vectors, so a slot that has the right *amount* of time but is actually a blend of two
people is scored as wrong, not right. A true speaker with no matched slot counts as missing
their entire share; an unmatched extra slot counts as an error of its share.
"""

from __future__ import annotations

import numpy as np
from scipy.optimize import linear_sum_assignment

GRID_S = 0.01  # 10 ms grid; fine enough that boundary quantisation is far below share noise


def _grids(intervals_by_label: dict, end_s: float) -> dict:
    n = int(np.ceil(end_s / GRID_S)) + 1
    out = {}
    for label, intervals in intervals_by_label.items():
        g = np.zeros(n, dtype=bool)
        for start, end in intervals:
            g[int(start / GRID_S) : int(np.ceil(end / GRID_S))] = True
        out[label] = g
    return out


def matched_share_error(
    hypothesis: list[tuple[str, float, float]],
    reference: list[tuple[str, float, float]],
) -> tuple[float, float]:
    """Both inputs are (label, start_s, end_s) lists, same shape simpleder takes.

    Returns (mean absolute share error, worst-speaker absolute share error), both as fractions
    of total talk time (multiply by 100 for percentage points). Overlapping reference speech is
    counted for every speaker involved, matching how a human would tally "who talked how much".
    """
    if not hypothesis or not reference:
        return 1.0, 1.0
    end_s = max(max(e for _, _, e in hypothesis), max(e for _, _, e in reference))
    hyp, ref = {}, {}
    for label, s, e in hypothesis:
        hyp.setdefault(label, []).append((s, e))
    for label, s, e in reference:
        ref.setdefault(label, []).append((s, e))
    hg, rg = _grids(hyp, end_s), _grids(ref, end_s)
    hyp_labels, ref_labels = list(hg), list(rg)
    overlap = np.array([[np.sum(hg[h] & rg[r]) for r in ref_labels] for h in hyp_labels], dtype=float)
    hyp_idx, ref_idx = linear_sum_assignment(-overlap)

    hyp_total = {h: hg[h].sum() for h in hyp_labels}
    ref_total = {r: rg[r].sum() for r in ref_labels}
    hyp_sum = sum(hyp_total.values()) or 1
    ref_sum = sum(ref_total.values()) or 1

    errors = {r: ref_total[r] / ref_sum for r in ref_labels}  # unmatched: whole share missed
    for i, j in zip(hyp_idx, ref_idx):
        errors[ref_labels[j]] = abs(hyp_total[hyp_labels[i]] / hyp_sum - ref_total[ref_labels[j]] / ref_sum)
    matched_hyp = set(hyp_idx.tolist())
    extra = [hyp_total[hyp_labels[i]] / hyp_sum for i in range(len(hyp_labels)) if i not in matched_hyp]

    per_speaker = list(errors.values())
    worst = max(per_speaker + extra)
    return float(np.mean(per_speaker)), float(worst)
