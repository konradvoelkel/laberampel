"""Reference test for the exported adult/child classifier (DEVELOPMENT_PLAN.md §34.6).

The Kotlin and JS ports have no library behind them -- a dot product, a sigmoid, a comparison --
so the check that they agree with the harness is: load `models/adult_child_logreg.json`, run the
three raw embeddings in `models/adult_child_logreg_examples.json` through the same three steps
(L2-normalise, w·x + b, σ) and reproduce the stored p(child) to 1e-6. Port the example file's
numbers into the app's and the browser app's tests verbatim.
"""

from __future__ import annotations

import json
import re
from pathlib import Path

import numpy as np
import pytest

from laberampel_research.adult_child import (
    EMBEDDING_DIM,
    balanced_sample_weights,
    classify,
    l2_normalise,
    load_model,
    predict_proba,
    train_logreg,
)

RESEARCH_DIR = Path(__file__).resolve().parents[1]
MODEL_PATH = RESEARCH_DIR / "models" / "adult_child_logreg.json"
EXAMPLES_PATH = RESEARCH_DIR / "models" / "adult_child_logreg_examples.json"
KOTLIN_EMBEDDER = RESEARCH_DIR.parent / "app" / "src" / "main" / "java" / "com" / "example" / "laberampel" / "SpeakerEmbedder.kt"

needs_export = pytest.mark.skipif(
    not (MODEL_PATH.exists() and EXAMPLES_PATH.exists()),
    reason="run scripts/train_adult_child_classifier.py first",
)


def test_logreg_learns_a_separable_toy_problem():
    rng = np.random.default_rng(0)
    x = rng.normal(size=(400, EMBEDDING_DIM))
    x[:200, 0] += 3.0  # class 1 sits along +e0
    y = np.array([1] * 200 + [0] * 200)
    x = l2_normalise(x)
    w, b = train_logreg(x, y, balanced_sample_weights(y), l2=1e-3)
    p = predict_proba(x, w, b)
    assert np.mean((p >= 0.5) == (y == 1)) > 0.97
    assert w[0] > 0


def test_balanced_weights_give_each_class_half():
    y = np.array([1, 1, 1, 0])
    w = balanced_sample_weights(y)
    assert abs(w[y == 1].sum() - 0.5) < 1e-12 and abs(w[y == 0].sum() - 0.5) < 1e-12


@needs_export
def test_exported_model_has_the_shape_the_app_expects():
    model = load_model(MODEL_PATH)
    assert model["model_id"] == "eres2net-voxceleb-16k-v1"
    assert model["input"] == "l2-normalised embedding"
    assert model["weights"].shape == (EMBEDDING_DIM,)
    assert np.isfinite(model["weights"]).all() and np.isfinite(model["bias"])
    assert 0.0 < model["threshold"] < 1.0
    assert model["trained_on"] and model["generated"]
    assert 0.5 < model["held_out_accuracy"] <= 1.0


@needs_export
def test_model_id_matches_the_app_embedder():
    if not KOTLIN_EMBEDDER.exists():
        pytest.skip("app source not checked out next to the harness")
    match = re.search(r'const val MODEL_ID = "([^"]+)"', KOTLIN_EMBEDDER.read_text())
    assert match, "SpeakerEmbedder.MODEL_ID not found"
    assert load_model(MODEL_PATH)["model_id"] == match.group(1)


@needs_export
def test_examples_reproduce_stored_probabilities():
    model = load_model(MODEL_PATH)
    examples = json.loads(EXAMPLES_PATH.read_text())
    assert examples["model_id"] == model["model_id"]
    assert examples["threshold"] == model["threshold"]
    assert len(examples["examples"]) == 3
    for example in examples["examples"]:
        raw = np.asarray(example["embedding_raw"], dtype=np.float32)
        assert raw.shape == (EMBEDDING_DIM,)
        p, is_child = classify(raw, model)
        assert abs(p - example["p_child"]) < 1e-6, example["source"]
        assert is_child == example["is_child"], example["source"]
    # The examples cover both classes, so a port that returns a constant cannot pass.
    assert {e["is_child"] for e in examples["examples"]} == {True, False}


@needs_export
def test_normalisation_is_part_of_the_contract():
    """Feeding the raw (un-normalised) embedding straight into w·x + b must not give the same
    answer -- otherwise a port that forgot the normalisation step would pass by accident."""
    model = load_model(MODEL_PATH)
    example = json.loads(EXAMPLES_PATH.read_text())["examples"][0]
    raw = np.asarray(example["embedding_raw"], dtype=np.float64)
    assert abs(np.linalg.norm(raw) - 1.0) > 0.1  # ERes2Net vectors are not unit length
    unnormalised = float(predict_proba(raw, model["weights"], model["bias"]))
    assert abs(unnormalised - example["p_child"]) > 1e-3
