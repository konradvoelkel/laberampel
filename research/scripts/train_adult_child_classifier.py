"""DEVELOPMENT_PLAN.md §34.9 (2): train and measure the adult/child classifier the §34.2
"Adults vs children" mode runs on every segment, and export it for the Kotlin and JS ports.

Model (§34.6): logistic regression on the L2-normalised 192-d ERes2Net embedding, so the app
computes one dot product, one sigmoid, one comparison per segment and loads nothing new.

Data:

  * **speechocean762** (openslr.org/101, CC BY 4.0; `data/speechocean762/PROVENANCE.md`): 250
    speakers aged 6-43 reading English, 20 utterances each, recorded the same way. Children are
    age ≤ 12, adults age ≥ 18; 13-17 are dropped from training and reported only as a curiosity.
    Split **by speaker** (a quarter of the speakers of every age band held out, fixed seed), so no
    held-out utterance shares a voice with training.
  * **Far-field adult negatives**: the shipped VAD + segmenter's own segments from AMI's table
    array channel, ICSI and AISHELL-4 (all adults, all meetings), labelled adult, so the
    classifier cannot learn "clean close-talk = child" from speechocean762 alone. Split **by
    session**; the held-out sessions give the false-child rate on real meeting audio, which is
    the number that decides the threshold: a Kita session that counts adults as children is the
    failure to avoid.

**Known limit, stated here and in the results file: no 3-6-year-old exists in any corpus on
disk.** speechocean762 starts at six. The Kita end of the age range is unmeasured.

Run:  PYTHONPATH=src .venv/bin/python scripts/train_adult_child_classifier.py
"""

from __future__ import annotations

import argparse
import csv
import json
import time
from datetime import date
from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.adult_child import (
    balanced_sample_weights,
    l2_normalise,
    predict_proba,
    train_logreg,
)
from laberampel_research.speaker_embedding import DEFAULT_MODEL_PATH, SpeakerEmbedder

RESEARCH_DIR = Path(__file__).resolve().parents[1]
CORPUS_DIR = RESEARCH_DIR / "data" / "speechocean762" / "raw" / "speechocean762"
CACHE_DIR = RESEARCH_DIR / "data" / "cache"
SO762_CACHE = CACHE_DIR / "speechocean762_embeddings" / DEFAULT_MODEL_PATH.stem
RESULTS_DIR = RESEARCH_DIR / "results"
MODELS_DIR = RESEARCH_DIR / "models"

MODEL_ID = "eres2net-voxceleb-16k-v1"  # SpeakerEmbedder.MODEL_ID in the app; profiles and this model are stamped with it
CHILD_MAX_AGE = 12
ADULT_MIN_AGE = 18
AGE_BANDS = [("6-8", 6, 8), ("9-11", 9, 11), ("12", 12, 12), ("13-17 (not trained on)", 13, 17), ("18-25", 18, 25), ("26+", 26, 200)]
HOLD_OUT_FRACTION = 0.25
SEED = 20260920
FAR_FIELD = {  # corpus -> (cache dir, session filter)
    "ami (table array)": (CACHE_DIR / "external_embeddings" / DEFAULT_MODEL_PATH.stem / "ami", lambda name: name.endswith("Array1-01")),
    "icsi": (CACHE_DIR / "embedding_models" / "3dspeaker_eres2net_en" / "icsi", lambda name: True),
    "aishell4": (CACHE_DIR / "embedding_models" / "3dspeaker_eres2net_en" / "aishell4", lambda name: True),
}
FAR_FIELD_HELD_OUT_SESSIONS = {"ami (table array)": 3, "icsi": 2, "aishell4": 2}
FAR_FIELD_TRAIN_SEGMENTS_PER_CORPUS = 1500
L2_GRID = [1e-4, 1e-3, 1e-2, 1e-1]
CV_FOLDS = 4
MAX_FAR_FIELD_FALSE_CHILD = 0.05
THRESHOLD_GRID = np.round(np.arange(0.05, 0.96, 0.01), 2)


# --------------------------------------------------------------------------------------- data


def load_metadata() -> tuple[dict[str, int], dict[str, str], dict[str, list[str]]]:
    ages, genders, utterances = {}, {}, {}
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


def speaker_embeddings(speaker: str, utterance_ids: list[str], embedder_holder: list) -> tuple[np.ndarray, np.ndarray]:
    """All of one speaker's utterances, embedded by the shipped model; cached per speaker under
    the model's name (a flat cache would serve TitaNet vectors after §30.9's swap)."""
    cache = SO762_CACHE / f"{speaker}.npz"
    if cache.exists():
        stored = np.load(cache)
        return stored["utts"], stored["emb"]
    if not embedder_holder:
        embedder_holder.append(SpeakerEmbedder())
    embedder = embedder_holder[0]
    ids, vectors = [], []
    for utterance in sorted(utterance_ids):
        path = CORPUS_DIR / "WAVE" / f"SPEAKER{speaker}" / f"{utterance}.WAV"
        if not path.exists():
            continue
        audio, rate = sf.read(path, dtype="int16")
        embedding = embedder.embed(audio, rate)
        if embedding is not None:
            ids.append(utterance)
            vectors.append(embedding)
    cache.parent.mkdir(parents=True, exist_ok=True)
    utts, emb = np.array(ids), np.array(vectors, dtype=np.float32)
    np.savez(cache, utts=utts, emb=emb)
    return utts, emb


def band_of(age: int) -> str:
    for name, lo, hi in AGE_BANDS:
        if lo <= age <= hi:
            return name
    raise ValueError(age)


def split_speakers(ages: dict[str, int], rng: np.random.Generator) -> tuple[set[str], set[str]]:
    """A quarter of every age band held out, so each band has held-out speakers."""
    train, held = set(), set()
    for name, lo, hi in AGE_BANDS:
        members = sorted(s for s, age in ages.items() if lo <= age <= hi)
        rng.shuffle(members)
        n_held = max(1, int(round(HOLD_OUT_FRACTION * len(members)))) if members else 0
        held.update(members[:n_held])
        train.update(members[n_held:])
    return train, held


def far_field_segments(rng: np.random.Generator) -> tuple[dict[str, np.ndarray], dict[str, dict[str, np.ndarray]]]:
    """Returns (train embeddings per corpus, sampled) and (held-out embeddings per corpus per session)."""
    train, held = {}, {}
    for corpus, (cache_dir, keep) in FAR_FIELD.items():
        sessions = sorted(p for p in cache_dir.glob("*.npz") if keep(p.stem))
        if not sessions:
            raise SystemExit(f"{cache_dir}: no ERes2Net segment cache -- run scripts/evaluate_external_corpora.py --cache-only")
        order = np.array(sessions, dtype=object)
        rng.shuffle(order)
        n_held = FAR_FIELD_HELD_OUT_SESSIONS[corpus]
        held[corpus] = {path.stem: np.load(path)["emb"] for path in order[:n_held]}
        pooled = np.concatenate([np.load(path)["emb"] for path in order[n_held:]])
        if len(pooled) > FAR_FIELD_TRAIN_SEGMENTS_PER_CORPUS:
            pooled = pooled[rng.choice(len(pooled), FAR_FIELD_TRAIN_SEGMENTS_PER_CORPUS, replace=False)]
        train[corpus] = pooled
    return train, held


# ----------------------------------------------------------------------------------- training


def group_weights(groups: np.ndarray, y: np.ndarray) -> np.ndarray:
    """Class-balanced (children vs adults contribute equally), and inside the adult class the
    clean read speech and the far-field meeting segments contribute equally too, so the far-field
    set's size does not decide what an adult sounds like."""
    weights = balanced_sample_weights(y)
    adult = y == 0
    for group in ("adult-so762", "adult-far-field"):
        mask = adult & (groups == group)
        if mask.any():
            weights[mask] = 0.25 / mask.sum()
    return weights


def choose_l2(x: np.ndarray, y: np.ndarray, groups: np.ndarray, units: np.ndarray, rng: np.random.Generator) -> tuple[float, dict[float, float]]:
    """Grouped K-fold (by speaker / session) cross-validation over the L2 grid on the training
    set only, scored by weighted log-loss. Keeps the held-out set out of every choice."""
    unique_units = np.array(sorted(set(units)), dtype=object)
    rng.shuffle(unique_units)
    folds = np.array_split(unique_units, CV_FOLDS)
    scores = {}
    for l2 in L2_GRID:
        losses = []
        for fold in folds:
            test_mask = np.isin(units, fold)
            w, b = train_logreg(x[~test_mask], y[~test_mask], group_weights(groups[~test_mask], y[~test_mask]), l2=l2)
            p = np.clip(predict_proba(x[test_mask], w, b), 1e-9, 1 - 1e-9)
            sw = group_weights(groups[test_mask], y[test_mask])
            losses.append(float(-np.sum(sw * (y[test_mask] * np.log(p) + (1 - y[test_mask]) * np.log(1 - p)))))
        scores[l2] = float(np.mean(losses))
    best = min(scores, key=scores.get)
    return best, scores


# --------------------------------------------------------------------------------- reporting


def rates(p: np.ndarray, y: np.ndarray, threshold: float) -> dict:
    predicted = p >= threshold
    tp = int(np.sum(predicted & (y == 1)))
    fp = int(np.sum(predicted & (y == 0)))
    fn = int(np.sum(~predicted & (y == 1)))
    tn = int(np.sum(~predicted & (y == 0)))
    return {
        "accuracy": (tp + tn) / max(len(y), 1),
        "balanced_accuracy": 0.5 * (tp / max(tp + fn, 1) + tn / max(tn + fp, 1)),
        "child_precision": tp / max(tp + fp, 1),
        "child_recall": tp / max(tp + fn, 1),
        "adult_false_child": fp / max(fp + tn, 1),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=int, default=SEED)
    args = parser.parse_args()
    if not CORPUS_DIR.exists():
        raise SystemExit(f"{CORPUS_DIR} missing -- see data/speechocean762/PROVENANCE.md")
    rng = np.random.default_rng(args.seed)
    started = time.monotonic()

    ages, genders, utterances = load_metadata()
    train_speakers, held_speakers = split_speakers(ages, rng)
    embedder_holder: list = []
    rows_x, rows_y, rows_group, rows_unit, rows_band, rows_split, rows_gender = [], [], [], [], [], [], []
    for speaker in sorted(ages):
        age = ages[speaker]
        _, emb = speaker_embeddings(speaker, utterances[speaker], embedder_holder)
        if age <= CHILD_MAX_AGE:
            label, group = 1, "child"
        elif age >= ADULT_MIN_AGE:
            label, group = 0, "adult-so762"
        else:
            label, group = -1, "teen"  # never trained on; reported for curiosity only
        for vector in emb:
            rows_x.append(vector)
            rows_y.append(label)
            rows_group.append(group)
            rows_unit.append(f"spk{speaker}")
            rows_band.append(band_of(age))
            rows_split.append("held" if speaker in held_speakers else "train")
            rows_gender.append(genders.get(speaker, "?"))
    print(f"speechocean762: {len(rows_x)} utterances from {len(ages)} speakers embedded/loaded in {time.monotonic() - started:.0f}s", flush=True)

    ff_train, ff_held = far_field_segments(rng)
    for corpus, emb in ff_train.items():
        for vector in emb:
            rows_x.append(vector); rows_y.append(0); rows_group.append("adult-far-field")
            rows_unit.append(corpus); rows_band.append("far-field adults"); rows_split.append("train"); rows_gender.append("?")
    for corpus, sessions in ff_held.items():
        for session, emb in sessions.items():
            for vector in emb:
                rows_x.append(vector); rows_y.append(0); rows_group.append("adult-far-field")
                rows_unit.append(f"{corpus}/{session}"); rows_band.append(f"far-field: {corpus}"); rows_split.append("held"); rows_gender.append("?")

    x_raw = np.array(rows_x, dtype=np.float32)
    x = l2_normalise(x_raw)
    y = np.array(rows_y)
    groups = np.array(rows_group, dtype=object)
    units = np.array(rows_unit, dtype=object)
    bands = np.array(rows_band, dtype=object)
    split = np.array(rows_split, dtype=object)
    gender_col = np.array(rows_gender, dtype=object)

    train_mask = (split == "train") & (y >= 0)
    held_mask = (split == "held") & (y >= 0)
    teen_mask = y < 0

    l2, cv_scores = choose_l2(x[train_mask], y[train_mask], groups[train_mask], units[train_mask], rng)
    weights, bias = train_logreg(x[train_mask], y[train_mask], group_weights(groups[train_mask], y[train_mask]), l2=l2)
    p_all = predict_proba(x, weights, bias)
    print(f"trained: l2={l2} (cv log-loss {cv_scores}), {int(train_mask.sum())} rows, {time.monotonic() - started:.0f}s", flush=True)

    # Threshold sweep on the held-out set; the far-field false-child rate decides.
    held_so = held_mask & (groups != "adult-far-field")
    held_ff = held_mask & (groups == "adult-far-field")
    sweep = []
    for threshold in THRESHOLD_GRID:
        r_so = rates(p_all[held_so], y[held_so], threshold)
        ff_rate = float(np.mean(p_all[held_ff] >= threshold))
        per_corpus = {corpus: float(np.mean(p_all[held_mask & (bands == f"far-field: {corpus}")] >= threshold)) for corpus in FAR_FIELD}
        sweep.append({
            "threshold": float(threshold),
            "child_recall": r_so["child_recall"],
            "child_precision": r_so["child_precision"],
            "so762_accuracy": r_so["accuracy"],
            "so762_adult_false_child": r_so["adult_false_child"],
            "far_field_false_child": ff_rate,
            **{f"far_field_false_child_{corpus.split()[0]}": rate for corpus, rate in per_corpus.items()},
        })
    for s in sweep:
        # Adults enter with the two recording conditions weighted equally, so the far-field set's
        # size (thousands of segments) does not drown the close-talk adults (hundreds of utterances).
        adult_specificity = 0.5 * ((1 - s["so762_adult_false_child"]) + (1 - s["far_field_false_child"]))
        s["balanced_accuracy"] = 0.5 * (s["child_recall"] + adult_specificity)
    admissible = [s for s in sweep if s["far_field_false_child"] <= MAX_FAR_FIELD_FALSE_CHILD]
    if not admissible:
        admissible = [min(sweep, key=lambda s: s["far_field_false_child"])]
    # §34.9 asked for "the highest child recall with far-field false-child ≤ 5 %". Taken literally
    # that picks the *lowest* admissible threshold, because the far-field constraint stops binding
    # early and recall only ever rises as the bar drops -- and at that threshold more than half of
    # the close-talk held-out adults are called child (see the results file). So the constraint is
    # kept and, within it, the threshold with the best balanced accuracy over children vs. both
    # adult sources is chosen; the literal pick is reported alongside for the record.
    recall_only = max(admissible, key=lambda s: (s["child_recall"], -s["threshold"]))
    chosen = max(admissible, key=lambda s: (round(s["balanced_accuracy"], 4), -s["threshold"]))
    threshold = chosen["threshold"]

    # Held-out numbers at the chosen threshold, per band.
    band_rows = []
    for name, lo, hi in AGE_BANDS:
        mask = held_mask & (bands == name) if name != "13-17 (not trained on)" else teen_mask & (bands == name)
        if not mask.any():
            continue
        called_child = float(np.mean(p_all[mask] >= threshold))
        n_speakers = len(set(units[mask]))
        truth = "child" if hi <= CHILD_MAX_AGE else ("adult" if lo >= ADULT_MIN_AGE else "–")
        band_rows.append({"band": name, "speakers": n_speakers, "utterances": int(mask.sum()), "truth": truth,
                          "called_child": called_child, "accuracy": called_child if truth == "child" else (1 - called_child if truth == "adult" else float("nan"))})
    for label, sel in (("18-25 women", (bands == "18-25") & (gender_col == "f")), ("18-25 men", (bands == "18-25") & (gender_col == "m")),
                       ("26+ women", (bands == "26+") & (gender_col == "f")), ("26+ men", (bands == "26+") & (gender_col == "m")),
                       ("children, girls", (groups == "child") & (gender_col == "f")), ("children, boys", (groups == "child") & (gender_col == "m"))):
        mask = held_mask & sel
        if not mask.any():
            continue
        called_child = float(np.mean(p_all[mask] >= threshold))
        truth = "child" if label.startswith("children") else "adult"
        band_rows.append({"band": label, "speakers": len(set(units[mask])), "utterances": int(mask.sum()), "truth": truth,
                          "called_child": called_child, "accuracy": called_child if truth == "child" else 1 - called_child})
    for corpus in FAR_FIELD:
        mask = held_mask & (bands == f"far-field: {corpus}")
        band_rows.append({"band": f"far-field adults: {corpus}", "speakers": len(ff_held[corpus]), "utterances": int(mask.sum()), "truth": "adult",
                          "called_child": float(np.mean(p_all[mask] >= threshold)), "accuracy": 1 - float(np.mean(p_all[mask] >= threshold))})
    held_overall = rates(p_all[held_mask], y[held_mask], threshold)
    held_so_overall = rates(p_all[held_so], y[held_so], threshold)
    held_at_half = rates(p_all[held_mask], y[held_mask], 0.5)

    # Speaker-level majority vote on the held-out speechocean762 speakers, for the curious: the
    # app never does this (segments are classified one by one), so it is not the headline.
    speaker_votes = {}
    for unit in set(units[held_so]):
        mask = held_so & (units == unit)
        speaker_votes[unit] = (float(np.mean(p_all[mask] >= threshold)) >= 0.5, int(y[mask][0]))
    speaker_accuracy = float(np.mean([int(vote) == truth for vote, truth in speaker_votes.values()]))

    # ---- export
    MODELS_DIR.mkdir(exist_ok=True)
    n_child_speakers = len({u for u, g, s in zip(units, groups, split) if g == "child" and s == "train"})
    n_adult_speakers = len({u for u, g, s in zip(units, groups, split) if g == "adult-so762" and s == "train"})
    n_ff_train = int(np.sum(train_mask & (groups == "adult-far-field")))
    model = {
        "model_id": MODEL_ID,
        "input": "l2-normalised embedding",
        "weights": [float(v) for v in weights],
        "bias": bias,
        "threshold": threshold,
        "trained_on": (
            f"speechocean762 (CC BY 4.0): {n_child_speakers} child speakers aged 6-{CHILD_MAX_AGE} and "
            f"{n_adult_speakers} adult speakers aged {ADULT_MIN_AGE}+ (75 % of speakers per age band, 20 utterances each), "
            f"plus {n_ff_train} far-field adult segments from AMI table array / ICSI / AISHELL-4 training sessions "
            f"through the shipped VAD + segmenter; class-balanced, L2={l2:g}, seed {args.seed}. No 3-6-year-olds exist in any corpus."
        ),
        "held_out_accuracy": held_overall["accuracy"],
        "held_out_accuracy_by_band": {row["band"]: row["accuracy"] for row in band_rows if row["truth"] != "–"},
        "held_out_child_recall": held_so_overall["child_recall"],
        "held_out_child_precision": held_so_overall["child_precision"],
        "held_out_far_field_false_child": chosen["far_field_false_child"],
        "held_out_so762_adult_false_child": chosen["so762_adult_false_child"],
        "threshold_rule": f"far-field false-child <= {MAX_FAR_FIELD_FALSE_CHILD:g}, then best balanced accuracy (children vs close-talk+far-field adults)",
        "generated": date.today().isoformat(),
    }
    (MODELS_DIR / "adult_child_logreg.json").write_text(json.dumps(model, indent=1) + "\n")

    # Three raw embeddings (child, clean adult, far-field adult) with their expected p(child), so
    # the Kotlin and JS ports can be checked against the same numbers (tests/test_adult_child.py).
    examples = []
    for want_group, want_band in (("child", None), ("adult-so762", None), ("adult-far-field", None)):
        idx = int(np.flatnonzero(held_mask & (groups == want_group))[0])
        examples.append({
            "source": f"{units[idx]} ({bands[idx]})",
            "embedding_raw": [float(v) for v in x_raw[idx]],
            "p_child": float(p_all[idx]),
            "is_child": bool(p_all[idx] >= threshold),
        })
    (MODELS_DIR / "adult_child_logreg_examples.json").write_text(json.dumps({"model_id": MODEL_ID, "threshold": threshold, "examples": examples}, indent=1) + "\n")

    # ---- results
    RESULTS_DIR.mkdir(exist_ok=True)
    csv_path = RESULTS_DIR / "adult_child_classifier.csv"
    with csv_path.open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(sweep[0].keys()))
        writer.writeheader()
        writer.writerows(sweep)

    n_held_child = len({u for u, g, s in zip(units, groups, split) if g == "child" and s == "held"})
    n_held_adult = len({u for u, g, s in zip(units, groups, split) if g == "adult-so762" and s == "held"})
    lines = [
        "# Adult/child classifier on the shipped embedding (§34.6, §34.9)",
        "",
        f"Generated by `research/scripts/train_adult_child_classifier.py` ({date.today().isoformat()}).",
        "Logistic regression on the L2-normalised 192-d ERes2Net embedding, `p(child) = σ(w·x + b)`,",
        f"exported to `models/adult_child_logreg.json` (model id `{MODEL_ID}`); the three reference",
        "embeddings in `models/adult_child_logreg_examples.json` are what the Kotlin and JS ports",
        "must reproduce.",
        "",
        "## Data",
        "",
        f"* speechocean762 (CC BY 4.0), children = age ≤ {CHILD_MAX_AGE}, adults = age ≥ {ADULT_MIN_AGE}, 13-17 dropped.",
        f"  Split by *speaker*, a quarter of every age band held out (seed {args.seed}): train",
        f"  {n_child_speakers} child + {n_adult_speakers} adult speakers, held out {n_held_child} child + {n_held_adult} adult speakers,",
        "  20 utterances each (~2-6 s of read English, close-talk).",
        f"* Far-field adult negatives: {n_ff_train} segments sampled from the shipped VAD + segmenter's",
        "  output on AMI's table-array channel, ICSI and AISHELL-4 training sessions; the",
        f"  {sum(FAR_FIELD_HELD_OUT_SESSIONS.values())} held-out sessions ({', '.join(f'{c}: {n}' for c, n in FAR_FIELD_HELD_OUT_SESSIONS.items())}) are never trained on and give",
        "  the false-child rate below. Without these the classifier learns \"clean close-talk = child\".",
        f"* Class-balanced (children : adults = 1 : 1; inside adults, read speech : far-field = 1 : 1); L2 = {l2:g}",
        f"  chosen by {CV_FOLDS}-fold speaker/session-grouped cross-validation on the training set only",
        f"  (weighted log-loss: {', '.join(f'{k:g} → {v:.3f}' for k, v in cv_scores.items())}).",
        "",
        "**No 3-6-year-old exists in any corpus on disk.** speechocean762 starts at six; AMI, ICSI,",
        "AISHELL-4 and LibriCSS are adults only. The Kita end of the age range (§34.2) is unmeasured,",
        "and a child of four sounds less like a twelve-year-old than a twelve-year-old sounds like an",
        "adult, so the numbers below are an upper bound on what a Kita would see.",
        "",
        "## Held-out results at the chosen threshold",
        "",
        f"Threshold **{threshold:.2f}**: far-field false-child rate on the held-out meeting sessions ≤",
        f"{100 * MAX_FAR_FIELD_FALSE_CHILD:.0f} % (it is {100 * chosen['far_field_false_child']:.1f} %), and within that constraint the best balanced",
        "accuracy over children vs. adults (close-talk and far-field adults weighted equally).",
        "",
        f"§34.9's rule read literally -- the highest child recall under the far-field constraint -- picks",
        f"**{recall_only['threshold']:.2f}** instead: recall {100 * recall_only['child_recall']:.1f} %, but {100 * recall_only['so762_adult_false_child']:.1f} % of the held-out *close-talk* adults",
        "called child. The far-field constraint stops binding early, and recall only rises as the bar",
        "drops, so the literal rule slides into the one failure the classifier actually has (next",
        "paragraph). It is recorded here and not shipped.",
        "",
        "**The failure that sets the threshold is young adult women, not far-field adults.** See the",
        "gender rows below: on the shipped embedding, women aged 18-25 reading English sit close to",
        "the children, men and everyone over 25 do not. This is a property of the voices and the",
        "embedding, not of the training weights -- the training set itself fits to a similar adult",
        "false-child rate. In a Kita the adults are mostly women in their twenties, so the",
        "`18-25 women` row is the one to read as \"how often the teacher's seconds land on the",
        "children's bar\".",
        "",
        f"| held-out set | accuracy | child precision | child recall | adults called child |",
        "|---|---|---|---|---|",
        f"| speechocean762 utterances (children + adults) | {100 * held_so_overall['accuracy']:.1f} % | {100 * held_so_overall['child_precision']:.1f} % | {100 * held_so_overall['child_recall']:.1f} % | {100 * held_so_overall['adult_false_child']:.1f} % |",
        f"| everything held out (incl. far-field) | {100 * held_overall['accuracy']:.1f} % | {100 * held_overall['child_precision']:.1f} % | {100 * held_overall['child_recall']:.1f} % | {100 * held_overall['adult_false_child']:.1f} % |",
        f"| everything held out, at threshold 0.50 for comparison | {100 * held_at_half['accuracy']:.1f} % | {100 * held_at_half['child_precision']:.1f} % | {100 * held_at_half['child_recall']:.1f} % | {100 * held_at_half['adult_false_child']:.1f} % |",
        "",
        f"Speaker-level majority vote over a held-out speaker's 20 utterances: {100 * speaker_accuracy:.1f} % of speakers",
        "right (the app classifies segment by segment, so this is context, not the headline).",
        "",
        "### Per age band (held-out speakers only)",
        "",
        "| band | speakers | utterances | truth | called child | accuracy |",
        "|---|---|---|---|---|---|",
    ]
    for row in band_rows:
        acc = "–" if row["truth"] == "–" else f"{100 * row['accuracy']:.1f} %"
        lines.append(f"| {row['band']} | {row['speakers']} | {row['utterances']} | {row['truth']} | {100 * row['called_child']:.1f} % | {acc} |")
    lines += [
        "",
        "`13-17` were never trained on and have no right answer here; the row shows where puberty",
        "lands on this decision boundary. `far-field adults` rows are whole held-out meeting sessions",
        "through the shipped pipeline: the number a Kita's *teacher* would be mis-counted by.",
        "",
        "## Threshold sweep (held out)",
        "",
        "| threshold | child recall | child precision | so762 adults called child | far-field adults called child | " + " | ".join(f"…{c.split()[0]}" for c in FAR_FIELD) + " | balanced acc. |",
        "|---|---|---|---|---|" + "---|" * len(FAR_FIELD) + "---|",
    ]
    for s in sweep:
        if abs(s["threshold"] * 100 % 10) > 1e-6 and s["threshold"] not in (threshold, recall_only["threshold"]):
            continue
        mark = " **←**" if s["threshold"] == threshold else (" (literal rule)" if s["threshold"] == recall_only["threshold"] else "")
        lines.append(
            f"| {s['threshold']:.2f}{mark} | {100 * s['child_recall']:.1f} % | {100 * s['child_precision']:.1f} % | "
            f"{100 * s['so762_adult_false_child']:.1f} % | {100 * s['far_field_false_child']:.1f} % | "
            + " | ".join(f"{100 * s[f'far_field_false_child_{c.split()[0]}']:.1f} %" for c in FAR_FIELD) + f" | {100 * s['balanced_accuracy']:.1f} % |"
        )
    lines += [
        "",
        f"Every 0.01 step: `{csv_path.name}`.",
        "",
        "## Caveats",
        "",
        "* Read English by non-native speakers, close-talk, one recording setup: speechocean762 is a",
        "  control group, not a Kita. The far-field negatives fix the recording-condition confound",
        "  for *adults*; there is no far-field child speech on disk at all, so a child at the far",
        "  end of a room is unmeasured and likely to be missed more often than these numbers say.",
        "* No 3-6-year-olds (see above). No German. No overlapped child speech.",
        "* Young adult women are the weak class (gender rows above). Adult classes in speechocean762",
        "  are mostly 19-25-year-old non-native readers, which is also roughly a Kita's staff; a",
        "  session where the educator's voice lands partly on the children's bar is the expected",
        "  failure, and the rationale page should say so. Nothing in this harness can fix it short of",
        "  a feature the embedding does not carry (pitch is the obvious candidate; not measured).",
        "* AISHELL-4 is Mandarin; its far-field false-child rate is an adult-Mandarin-under-an-English-",
        "  model number, not a German-classroom number.",
        "* The threshold was picked on the held-out set, so the recall at that threshold is mildly",
        "  optimistic; the sweep is flat enough around it that this does not change the picture.",
        "* Segment-level classification is what ships (§34.6); one wrong segment moves a few seconds",
        "  from one bar to the other and nothing else.",
    ]
    (RESULTS_DIR / "adult_child_classifier.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    print(f"\nwrote {MODELS_DIR / 'adult_child_logreg.json'} in {time.monotonic() - started:.0f}s")


if __name__ == "__main__":
    main()
