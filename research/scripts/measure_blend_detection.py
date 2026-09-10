"""Can the app notice, on its own, that one row is actually two people? (§30.11)

§30.10 measured why the owner's ten-year-old twins were counted as one speaker, and ended with a
question rather than a change: the app could *detect* that case instead of leaving the person to
guess at a knob. This script designs and measures that detector before any of it reaches the app.

The signature, and why it is not "low similarity". A slot that holds two people is not one whose
segments merely match it weakly -- quiet speech and short segments do that too, on a single
speaker. It is one whose segments fall into **two internally-tight groups that do not resemble
each other**. So the test is direct: split the slot's own embeddings in two and ask whether the
halves look like different people.

    blend score = (how tightly each half clusters) - (how much the two halves resemble each other)

A raw cosine between the halves cannot be the statistic: how tightly one person's segments cluster
varies with the room, the microphone distance and the speaker, so the same 0.55 means different
things in different sessions. Subtracting each half's own cohesion cancels most of that. Near zero
means one voice; large means two.

Measured against both error directions, because a detector that cries wolf is worse than none:

* **positives** -- pairs of real speakers the shipped clusterer actually merged into one slot.
  Drawn from speechocean762's nine-to-eleven-year-olds (the owner's case: §30.10 found 17 % of
  unrelated child pairs merge at the shipped threshold), from adult pairs for contrast, and from
  real session slots whose ground-truth purity is at most 70 %.
* **negatives** -- slots that genuinely hold one person: every speaker's own utterances, plus real
  session slots at 90 % purity or better, where a flag would be a false alarm shown to someone
  whose app is behaving. Slots in between are excluded rather than forced into a class.

The first version of this script labelled *every* real-session slot a negative, which filed the
detector's true positives as false alarms and made a working detector look useless. Ground truth
was available the whole time; not using it was the bug.

Run:  PYTHONPATH=src .venv/bin/python scripts/measure_blend_detection.py
"""

from __future__ import annotations

import argparse
import csv
import itertools
import random
import sys
from pathlib import Path

import numpy as np

RESEARCH_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

import evaluate_session_reclustering as shipped  # noqa: E402
from measure_child_voice_separability import CACHE_DIR as SPEECHOCEAN_CACHE  # noqa: E402
from measure_child_voice_separability import (  # noqa: E402
    ADULT_MIN_AGE,
    CHILD_AGES,
    cosine,
    load_metadata,
)

from laberampel_research.corpus_index import load_corpus  # noqa: E402

RESULTS_DIR = RESEARCH_DIR / "results"
EMBEDDING_CACHE = RESEARCH_DIR / "data" / "cache" / "embedding_models" / "3dspeaker_eres2net_en"
SHIPPED_THRESHOLD = 0.4

# Detector parameters, swept below rather than chosen.
MIN_SEGMENTS = 10  # below this a split is fitting noise
MIN_SIDE_FRACTION = 0.25  # each half must carry a real share of the slot's segments
# Mirrors BlendedSlotDetector.MAX_SEGMENTS_TO_JUDGE: the app cannot afford an all-pairs seeding
# over thousands of buffered segments inside the capture loop, so it judges an evenly-spread
# sample -- and this measurement has to be of the thing that ships, not of an unbounded ideal.
MAX_SEGMENTS_TO_JUDGE = 200
CANDIDATE_BARS = [0.05, 0.10, 0.15, 0.20, 0.25, 0.30, 0.35]

# How a real session's slot is labelled from ground truth: what share of its speech belongs to the
# single true speaker it mostly holds. The band between these is left out of the scoring entirely
# rather than forced into one class it does not belong to.
PURE_SLOT_PURITY = 0.90
BLENDED_SLOT_PURITY = 0.70


def unit(x: np.ndarray) -> np.ndarray:
    return x / np.maximum(np.linalg.norm(x, axis=1, keepdims=True), 1e-12)


def blend_score(embeddings: np.ndarray) -> float | None:
    """How much *less* the two halves of this slot resemble each other than themselves.

    The raw cosine between the halves is not usable on its own: how tightly any one person's
    segments cluster varies with the room, the microphone distance and the speaker, so an absolute
    0.55 means different things in different sessions (measured: single-speaker slots range from
    0.80 to 0.91, real session slots from 0.35 to 0.90). Dividing by each half's own internal
    cohesion cancels most of that -- what is left is "are these two groups further apart than the
    scatter within them", which is the actual question.

    Returns `within_cohesion - between_similarity`. Near zero means one voice; large means two.
    None when the slot cannot be judged at all.
    """
    if len(embeddings) < MIN_SEGMENTS:
        return None
    if len(embeddings) > MAX_SEGMENTS_TO_JUDGE:
        embeddings = embeddings[np.linspace(0, len(embeddings) - 1, MAX_SEGMENTS_TO_JUDGE).astype(int)]
    x = unit(embeddings)
    labels, centroids = shipped.spherical_kmeans(x, 2, seed=0)
    smaller = min(int((labels == 0).sum()), int((labels == 1).sum()))
    if smaller < MIN_SIDE_FRACTION * len(x):
        return None
    within = float(np.mean([cosine(vector, centroids[label]) for vector, label in zip(x, labels)]))
    return within - cosine(centroids[0], centroids[1])


def slot_purity(chunks: np.ndarray, reference: list[tuple[str, float, float]]) -> tuple[float | None, str]:
    """What fraction of this slot's speech belongs to its most-represented true speaker."""
    totals: dict[str, float] = {}
    for start, end in chunks:
        for speaker, ref_start, ref_end in reference:
            overlap = min(end, ref_end) - max(start, ref_start)
            if overlap > 0:
                totals[speaker] = totals.get(speaker, 0.0) + overlap
    if not totals:
        return None, ""
    dominant = max(totals, key=totals.get)
    return totals[dominant] / sum(totals.values()), dominant


def merged_slot(a: np.ndarray, b: np.ndarray) -> np.ndarray | None:
    """The embeddings of one slot, if the shipped clusterer would merge these two speakers.

    Interleaved, because that is what a conversation looks like to the clusterer, and it is what
    decides whether the second voice ever gets to start its own slot.
    """
    interleaved = np.array([vector for pair in itertools.zip_longest(a, b) for vector in pair if vector is not None])
    labels = shipped.incremental_prior(interleaved, hint=2)
    if len(set(labels.tolist())) != 1:
        return None  # not merged: the clusterer told them apart, so there is nothing to detect
    return interleaved


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=int, default=0)
    args = parser.parse_args()
    rng = random.Random(args.seed)

    ages, genders, _ = load_metadata()
    def cached(speaker: str) -> np.ndarray | None:
        path = SPEECHOCEAN_CACHE / "eres2net" / f"{speaker}.npy"
        return np.load(path) if path.exists() else None

    children = [s for s, age in ages.items() if CHILD_AGES[0] <= age <= CHILD_AGES[1] and cached(s) is not None]
    adults = [s for s, age in ages.items() if age >= ADULT_MIN_AGE and cached(s) is not None]
    rng.shuffle(children)
    rng.shuffle(adults)

    cases: list[dict] = []

    # Positives: two real people the clusterer actually folded into one slot.
    for group, speakers in [("children 9-11", children), ("adults 20+", adults)]:
        merged = 0
        for first, second in itertools.combinations(speakers[:24], 2):
            slot = merged_slot(cached(first), cached(second))
            if slot is None:
                continue
            merged += 1
            cases.append({"kind": "two people in one slot", "group": group, "score": blend_score(slot)})
        print(f"  {group}: {merged} merged pairs to detect", flush=True)

    # Negatives, part one: a single speaker's own segments.
    for group, speakers in [("children 9-11", children), ("adults 20+", adults)]:
        for speaker in speakers[:24]:
            cases.append({"kind": "one person", "group": group, "score": blend_score(cached(speaker))})

    # Real sessions, labelled by ground truth. The pipeline merges people in real meetings too, so
    # assuming every slot it produces is a single speaker would file the detector's true positives
    # as false alarms -- which is exactly what the first version of this script did.
    for corpus in ("aishell4", "icsi", "libricss"):
        for session in load_corpus(corpus):
            cache = EMBEDDING_CACHE / corpus / f"{session.session}.npz"
            if not cache.exists():
                continue
            stored = np.load(cache)
            chunks, embeddings = stored["chunks"], stored["emb"]
            labels = shipped.incremental_prior(embeddings, session.num_speakers)
            reference = session.reference()
            for slot in sorted(set(labels.tolist())):
                mask = labels == slot
                purity, dominant = slot_purity(chunks[mask], reference)
                if purity is None:
                    continue
                kind = (
                    "one person" if purity >= PURE_SLOT_PURITY
                    else "two people in one slot" if purity <= BLENDED_SLOT_PURITY
                    else None
                )
                if kind is None:
                    continue  # ambiguous: neither clean enough to defend nor blended enough to catch
                cases.append(
                    {
                        "kind": kind,
                        "group": f"{corpus} session slot",
                        "score": blend_score(embeddings[mask]),
                        "purity": round(purity, 3),
                        "dominant": dominant,
                    }
                )
        print(f"  {corpus}: slots labelled against ground truth", flush=True)

    judged = [c for c in cases if c["score"] is not None]
    RESULTS_DIR.mkdir(exist_ok=True)
    with (RESULTS_DIR / "blend_detection.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=["kind", "group", "score", "purity", "dominant"], extrasaction="ignore")
        writer.writeheader()
        writer.writerows(judged)

    lines = [
        "# Detecting a row that is really two people (§30.11)",
        "",
        "Generated by `research/scripts/measure_blend_detection.py`. The detector splits one",
        "speaker slot's own embeddings in two and measures how much *less* the halves resemble each",
        "other than they resemble themselves (an absolute similarity would be unusable: how tightly",
        "one person's segments cluster varies with the room and the microphone distance):",
        "a high score means the slot holds two voices. It only judges slots with at least",
        f"{MIN_SEGMENTS} segments where each half carries at least {int(100 * MIN_SIDE_FRACTION)} % of them.",
        "",
        "| case | n | median score | 10th pct | 90th pct |",
        "|---|---|---|---|---|",
    ]
    for kind in ("two people in one slot", "one person"):
        for group in sorted({c["group"] for c in judged if c["kind"] == kind}):
            subset = [c["score"] for c in judged if c["kind"] == kind and c["group"] == group]
            if not subset:
                continue
            lines.append(
                f"| {kind} ({group}) | {len(subset)} | {np.median(subset):.3f} | "
                f"{np.percentile(subset, 10):.3f} | {np.percentile(subset, 90):.3f} |"
            )

    positives = [c["score"] for c in judged if c["kind"] == "two people in one slot"]
    negatives = [c["score"] for c in judged if c["kind"] == "one person"]
    lines += [
        "",
        "Choosing the bar: the detector fires when the score rises **above** it.",
        "",
        "| bar | caught (of the merged pairs) | false alarms (of the correct slots) |",
        "|---|---|---|",
    ]
    for bar in CANDIDATE_BARS:
        caught = sum(1 for s in positives if s > bar)
        false_alarms = sum(1 for s in negatives if s > bar)
        lines.append(
            f"| {bar:.2f} | {caught}/{len(positives)} ({100 * caught / max(len(positives), 1):.0f} %) | "
            f"{false_alarms}/{len(negatives)} ({100 * false_alarms / max(len(negatives), 1):.0f} %) |"
        )
    lines += ["", "Per-case scores: `blend_detection.csv`."]
    (RESULTS_DIR / "blend_detection.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
