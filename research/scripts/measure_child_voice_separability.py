"""Why can't the app tell two ten-year-olds apart? (owner field report, 2026-09-10)

The owner ran a real session with their ten-year-old twins -- one boy, one girl -- and the app
merged them into a single speaker at every threshold they tried. Two explanations were available
before measuring anything, and they lead to opposite next steps:

  (a) *twins* are unusually similar, so this is the hardest possible case and mostly bad luck;
  (b) *children* are out of domain for the embedding model, which is trained on adult speech
      (VoxCeleb2), so any two children of the same age would merge.

speechocean762 (openslr.org/101, CC BY 4.0) settles it, because it contains children and adults
**recorded the same way**: 250 speakers reading English sentences, ages 6-43, with age and gender
per speaker and 20 utterances each. None of them are twins. If unrelated same-age children separate
as cleanly as unrelated adults, (a) is the story; if they do not, (b) is, and no threshold on the
knob fixes it.

What is measured, for each embedding model, over speakers with enough utterances:

* **within-speaker similarity** -- cosine between two utterances of the same person. The app needs
  this to stay *above* the match threshold, or one person splits into several.
* **between-speaker similarity** -- cosine between utterances of two different people of the same
  age group. The app needs this *below* the threshold, or two people merge into one.
* **the gap between them**, which is the only thing that makes a threshold exist at all, and
  **the share of pairs with no separating threshold whatsoever** -- pairs where between-speaker
  similarity exceeds within-speaker similarity, so no knob setting can split them.

Both the shipped model (ERes2Net) and the one it replaced (TitaNet-small) are measured, since the
swap happened the day before this report and "did the new model cause this?" is a fair question.

Run:  PYTHONPATH=src .venv/bin/python scripts/measure_child_voice_separability.py
"""

from __future__ import annotations

import argparse
import csv
import itertools
import random
from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.speaker_embedding import DEFAULT_MODEL_PATH, SpeakerEmbedder

RESEARCH_DIR = Path(__file__).resolve().parents[1]
CORPUS_DIR = RESEARCH_DIR / "data" / "speechocean762" / "raw" / "speechocean762"
CACHE_DIR = RESEARCH_DIR / "data" / "cache" / "speechocean762_embeddings"
RESULTS_DIR = RESEARCH_DIR / "results"
MODELS = {
    "eres2net (shipped)": DEFAULT_MODEL_PATH,
    "titanet_small (previous)": RESEARCH_DIR / "models" / "nemo_en_titanet_small.onnx",
}
CHILD_AGES = (9, 11)  # the owner's twins are 10
ADULT_MIN_AGE = 20
UTTERANCES_PER_SPEAKER = 12
MAX_SPEAKERS_PER_GROUP = 24
SHIPPED_THRESHOLD = 0.4  # OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD


def load_metadata() -> tuple[dict[str, int], dict[str, str], dict[str, list[str]]]:
    ages: dict[str, int] = {}
    genders: dict[str, str] = {}
    utterances: dict[str, list[str]] = {}
    for split in ("train", "test"):
        for line in (CORPUS_DIR / split / "spk2age").read_text().splitlines():
            speaker, age = line.split()
            ages[speaker] = int(age)
        for line in (CORPUS_DIR / split / "spk2gender").read_text().splitlines():
            speaker, gender = line.split()
            genders[speaker] = gender
        for line in (CORPUS_DIR / split / "utt2spk").read_text().splitlines():
            utterance, speaker = line.split()
            utterances.setdefault(speaker, []).append(utterance)
    return ages, genders, utterances


def cosine(a: np.ndarray, b: np.ndarray) -> float:
    return float(np.dot(a, b) / max(np.linalg.norm(a) * np.linalg.norm(b), 1e-12))


def speaker_embeddings(speaker: str, utterances: list[str], embedder: SpeakerEmbedder, label: str) -> np.ndarray:
    cache = CACHE_DIR / label.split()[0] / f"{speaker}.npy"
    if cache.exists():
        return np.load(cache)
    vectors = []
    for utterance in utterances[:UTTERANCES_PER_SPEAKER]:
        path = CORPUS_DIR / "WAVE" / f"SPEAKER{speaker}" / f"{utterance}.WAV"
        if not path.exists():
            continue
        audio, rate = sf.read(path, dtype="int16")
        embedding = embedder.embed(audio, rate)
        if embedding is not None:
            vectors.append(embedding)
    array = np.array(vectors, dtype=np.float32)
    cache.parent.mkdir(parents=True, exist_ok=True)
    np.save(cache, array)
    return array


def group_statistics(embeddings: dict[str, np.ndarray], speakers: list[str], rng: random.Random) -> dict:
    """Within- and between-speaker similarity for one age group, plus how the app would fare."""
    within = [
        cosine(vectors[i], vectors[j])
        for speaker in speakers
        for vectors in [embeddings[speaker]]
        if len(vectors) >= 2
        for i, j in itertools.combinations(range(len(vectors)), 2)
    ]
    pairs = list(itertools.combinations(speakers, 2))
    rng.shuffle(pairs)
    between, unseparable, merged_at_shipped = [], 0, 0
    for first, second in pairs:
        a, b = embeddings[first], embeddings[second]
        if len(a) < 2 or len(b) < 2:
            continue
        cross = [cosine(x, y) for x in a for y in b]
        own = [
            cosine(v[i], v[j]) for v in (a, b) for i, j in itertools.combinations(range(len(v)), 2)
        ]
        between.extend(cross)
        # A threshold can only split this pair if some value sits above every cross-speaker
        # similarity and below enough of the within-speaker ones to keep each person whole.
        if np.median(cross) >= np.median(own):
            unseparable += 1
        if np.mean(cross) >= SHIPPED_THRESHOLD:
            merged_at_shipped += 1
    return {
        "speakers": len(speakers),
        "within_mean": float(np.mean(within)),
        "between_mean": float(np.mean(between)),
        "gap": float(np.mean(within) - np.mean(between)),
        "pairs": len(pairs),
        "unseparable_pairs": unseparable,
        "merged_at_shipped_threshold": merged_at_shipped,
        "between_p95": float(np.percentile(between, 95)),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=int, default=0)
    args = parser.parse_args()
    if not CORPUS_DIR.exists():
        raise SystemExit(f"{CORPUS_DIR} missing -- fetch speechocean762 first (see data/speechocean762/PROVENANCE.md)")

    ages, genders, utterances = load_metadata()
    rng = random.Random(args.seed)
    children = sorted(s for s, age in ages.items() if CHILD_AGES[0] <= age <= CHILD_AGES[1])
    adults = sorted(s for s, age in ages.items() if age >= ADULT_MIN_AGE)
    rng.shuffle(children)
    rng.shuffle(adults)
    children, adults = children[:MAX_SPEAKERS_PER_GROUP], adults[:MAX_SPEAKERS_PER_GROUP]
    # Mixed-gender child pairs are the owner's own case: a boy and a girl, both ten.
    mixed_children = [s for s in children if genders.get(s) == "m"][:12] + [
        s for s in children if genders.get(s) == "f"
    ][:12]

    rows = []
    for label, model_path in MODELS.items():
        if not model_path.exists():
            print(f"skip {label}: {model_path} not present")
            continue
        embedder = SpeakerEmbedder(model_path)
        embeddings = {
            speaker: speaker_embeddings(speaker, utterances[speaker], embedder, label)
            for speaker in sorted(set(children) | set(adults) | set(mixed_children))
        }
        for group, speakers in [
            (f"children {CHILD_AGES[0]}-{CHILD_AGES[1]}", children),
            (f"children {CHILD_AGES[0]}-{CHILD_AGES[1]}, mixed gender", mixed_children),
            (f"adults {ADULT_MIN_AGE}+", adults),
        ]:
            rows.append({"model": label, "group": group, **group_statistics(embeddings, speakers, rng)})
            print(f"  {label} / {group} done", flush=True)

    RESULTS_DIR.mkdir(exist_ok=True)
    with (RESULTS_DIR / "child_voice_separability.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)

    lines = [
        "# Can the embedding model tell two children apart? (owner field report, 2026-10)",
        "",
        "Generated by `research/scripts/measure_child_voice_separability.py` on speechocean762",
        "(openslr.org/101, CC BY 4.0): children and adults reading English, recorded the same way,",
        f"{UTTERANCES_PER_SPEAKER} utterances per speaker. **None of these speakers are twins** --",
        "that is the point. If unrelated same-age children were as separable as unrelated adults,",
        "the owner's result would be about twins; if they are not, it is about children.",
        "",
        "| model | group | within-speaker | between-speaker | gap | pairs merged at the shipped 0.4 | pairs no threshold can split |",
        "|---|---|---|---|---|---|---|",
    ]
    for row in rows:
        lines.append(
            f"| {row['model']} | {row['group']} | {row['within_mean']:.3f} | {row['between_mean']:.3f} | "
            f"**{row['gap']:.3f}** | {row['merged_at_shipped_threshold']}/{row['pairs']} | "
            f"{row['unseparable_pairs']}/{row['pairs']} |"
        )
    lines += [
        "",
        "`gap` is what makes a threshold possible at all: the app can only separate two people if",
        "some value sits above their cross-similarity and below each person's own self-similarity.",
        "A smaller gap means a narrower window, and no knob setting rescues a pair whose gap is",
        "negative.",
        "",
        "Per-group numbers: `child_voice_separability.csv`.",
    ]
    (RESULTS_DIR / "child_voice_separability.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
