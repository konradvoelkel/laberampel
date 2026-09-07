"""DEVELOPMENT_PLAN.md §29.4 W2 / §29.6(e): should the user's speaker count be a hard **cap**
(what ships today) or a **prior** the clusterer may overrule with enough evidence?

The shipped `OnlineClusterer` treats the count as an absolute cap, which produces the failure mode
§17/§25/§28 keep circling: whatever number the user picks, the clusterer fills exactly that many
slots -- if they guess high it invents speakers out of noise, if they guess low a real person is
silently folded into someone else's slot forever. Neither is what a person means when they answer
"about how many people are here?". They mean *roughly*.

Policy compared here ("prior"): below the hint, behave exactly as today. At or past the hint, make
each additional speaker progressively harder to create by *lowering* the similarity bar a new
segment must fail before it's allowed to start a cluster -- so a genuinely distinct voice can still
become speaker 4 in a "3 speakers" session, while a noise blip cannot. A hard safety limit
(`MAX_SPEAKER_COUNT`, 8) still bounds the total.

    match_threshold = base                              if found < hint
                    = base - margin * (found - hint + 1) if found >= hint

Measured on the cached TitaNet embeddings from compare_clustering_policies.py (same VAD, same
chunking, same embeddings), at three hints per file: the true count (4), one under (3, the app's
own default and therefore the single most likely real-world setting), and one over (5). Scored
with DER and share_error.py's identity-matched per-speaker share error.
"""

from __future__ import annotations

import csv
from pathlib import Path

import numpy as np
import simpleder

from laberampel_research.evaluate_diarization import STREAMS, reference_tuples
from laberampel_research.share_error import matched_share_error

RESEARCH_DIR = Path(__file__).resolve().parents[1]
CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "titanet_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"
MEETINGS = ["ES2002a", "ES2003a", "ES2004a", "IS1000a", "IS1001a", "IS1003a", "TS3003a", "TS3004a", "TS3005a"]

BASE_THRESHOLD = 0.4  # OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD
HARD_MAX = 8  # MainActivity.MAX_SPEAKER_COUNT
# MainActivity.MIN_DISPLAYED_DURATION_MS / AudioCaptureService.EVICTABLE_SLOT_DURATION_MS: the app
# never shows a slot with less accumulated speech than this, and renormalises percentages over the
# visible ones only (§17). Scoring the raw clusters would therefore overstate what a user actually
# sees, so everything below is scored *after* applying the same filter.
MIN_DISPLAYED_S = 2.0
MARGINS = [0.10, 0.15, 0.20, 0.25, 0.30]
HINT_OFFSETS = [-1, 0, +1]  # relative to the true speaker count


def cosine(a: np.ndarray, b: np.ndarray) -> float:
    denom = float(np.linalg.norm(a) * np.linalg.norm(b))
    return 0.0 if denom == 0 else float(np.dot(a, b) / denom)


def cluster(embeddings: np.ndarray, hint: int, margin: float | None) -> np.ndarray:
    """margin=None reproduces the shipped hard-cap policy exactly (hint == max_speakers)."""
    centroids: list[np.ndarray] = []
    counts: list[int] = []
    labels = []
    for emb in embeddings:
        if not centroids:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(0)
            continue
        similarities = [cosine(emb, c) for c in centroids]
        best = int(np.argmax(similarities))
        found = len(centroids)

        if margin is None:
            threshold = BASE_THRESHOLD
            limit = hint
        else:
            overflow = max(0, found - hint + 1)
            threshold = BASE_THRESHOLD - margin * overflow
            limit = HARD_MAX

        if similarities[best] >= threshold or found >= limit:
            n = counts[best]
            centroids[best] = (centroids[best] * n + emb) / (n + 1)
            counts[best] = n + 1
            labels.append(best)
        else:
            centroids.append(emb.copy())
            counts.append(1)
            labels.append(len(centroids) - 1)
    return np.array(labels)


def main() -> None:
    RESULTS_DIR.mkdir(exist_ok=True)
    policies: list[tuple[str, float | None]] = [("hard cap (shipped)", None)]
    policies += [(f"prior margin {m:.2f}", m) for m in MARGINS]

    rows = []
    for meeting in MEETINGS:
        reference = reference_tuples(meeting)
        k = len({r[0] for r in reference})
        for stream in STREAMS:
            cached = np.load(CACHE_DIR / f"{meeting}.{stream}.npz")
            chunks, embeddings = cached["chunks"], cached["emb"]
            for offset in HINT_OFFSETS:
                hint = k + offset
                for name, margin in policies:
                    labels = cluster(embeddings, hint, margin)
                    hypothesis = [(f"S{int(l)}", float(s), float(e)) for l, (s, e) in zip(labels, chunks)]
                    durations: dict[str, float] = {}
                    for label, start, end in hypothesis:
                        durations[label] = durations.get(label, 0.0) + (end - start)
                    displayed = {label for label, d in durations.items() if d >= MIN_DISPLAYED_S}
                    shown = [h for h in hypothesis if h[0] in displayed]
                    mean_err, worst_err = matched_share_error(shown, reference)
                    rows.append(
                        {
                            "policy": name,
                            "hint": hint,
                            "hint_offset": offset,
                            "true_speakers": k,
                            "meeting": meeting,
                            "stream": stream,
                            "found_raw": len(set(labels.tolist())),
                            "found_displayed": len(displayed),
                            "der_collar_0.25": simpleder.DER(reference, shown, collar=0.25) if shown else 1.0,
                            "share_err_mean": mean_err,
                            "share_err_worst": worst_err,
                        }
                    )
        print(f"{meeting} done", flush=True)

    csv_path = RESULTS_DIR / "speaker_count_prior.csv"
    with csv_path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    def avg(key: str, policy: str, offset: int | None = None) -> float:
        sub = [r for r in rows if r["policy"] == policy and (offset is None or r["hint_offset"] == offset)]
        return sum(r[key] for r in sub) / len(sub)

    lines = [
        "# Speaker count as a hard cap vs. as a prior",
        "",
        "Generated by `research/scripts/evaluate_speaker_count_prior.py` (2026-09-07,",
        "DEVELOPMENT_PLAN.md §29.4 W2). Cached TitaNet embeddings, 9 AMI meetings x 2 streams, all",
        "with 4 true speakers. `hint` is what the user would have typed: one under the truth (3 --",
        "also the app's shipped default), exactly right (4), or one over (5). Share error is the",
        "identity-matched per-speaker share error in percentage points; `found` is how many speakers",
        "the policy actually reported.",
        "",
        "Counts below are **speakers actually shown in the UI** (clusters with at least 2 s of",
        "speech, the app's own display filter), not raw clusters -- the number the user would see.",
        "",
        "| policy | hint 3 (under) shown / share | hint 4 (exact) shown / share | hint 5 (over) shown / share | share mean, all hints | DER, all hints |",
        "|---|---|---|---|---|---|",
    ]
    for name, _ in policies:
        cells = []
        for offset in HINT_OFFSETS:
            cells.append(f"{avg('found_displayed', name, offset):.1f} / {100*avg('share_err_mean', name, offset):.1f} pp")
        lines.append(
            f"| {name} | " + " | ".join(cells) + f" | {100*avg('share_err_mean', name):.1f} pp | {avg('der_collar_0.25', name):.3f} |"
        )
    lines += ["", "Per-file numbers: `speaker_count_prior.csv`."]
    (RESULTS_DIR / "speaker_count_prior.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
