"""Adult/child classifier on the shipped speaker embedding, DEVELOPMENT_PLAN.md §34.6.

One logistic regression on the L2-normalised 192-d ERes2Net embedding: `p(child) = σ(w·x + b)`,
class = p ≥ threshold. Trained here with numpy + scipy (no sklearn in the harness), exported as
plain JSON so the Kotlin and JS ports are a dot product and a sigmoid with no library behind
them, and checked against stored example probabilities (`tests/test_adult_child.py`).

Training data and the reasons for it are in `scripts/train_adult_child_classifier.py`; this
module is the part both the trainer and the reference test share.
"""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize

EMBEDDING_DIM = 192


def l2_normalise(x: np.ndarray) -> np.ndarray:
    x = np.asarray(x, dtype=np.float64)
    norms = np.linalg.norm(x, axis=-1, keepdims=True)
    return x / np.maximum(norms, 1e-12)


def sigmoid(z: np.ndarray) -> np.ndarray:
    z = np.asarray(z, dtype=np.float64)
    out = np.empty_like(z)
    positive = z >= 0
    out[positive] = 1.0 / (1.0 + np.exp(-z[positive]))
    exp_z = np.exp(z[~positive])
    out[~positive] = exp_z / (1.0 + exp_z)
    return out


def predict_proba(x_unit: np.ndarray, weights: np.ndarray, bias: float) -> np.ndarray:
    """`x_unit` must already be L2-normalised -- the exported model says so in its `input`."""
    return sigmoid(np.asarray(x_unit, dtype=np.float64) @ np.asarray(weights, dtype=np.float64) + bias)


def train_logreg(
    x_unit: np.ndarray,
    y: np.ndarray,
    sample_weight: np.ndarray | None = None,
    l2: float = 1e-2,
) -> tuple[np.ndarray, float]:
    """Weighted, L2-regularised logistic regression by L-BFGS on the exact gradient.

    Loss = Σ w_i · logloss_i / Σ w_i + (l2 / 2) · ‖w‖². The bias is not regularised. Returns
    (weights, bias) as float64; deterministic given the data (no random initialisation)."""
    x = np.asarray(x_unit, dtype=np.float64)
    y = np.asarray(y, dtype=np.float64)
    n, d = x.shape
    sw = np.ones(n) if sample_weight is None else np.asarray(sample_weight, dtype=np.float64)
    sw = sw / sw.sum()

    def objective(theta: np.ndarray) -> tuple[float, np.ndarray]:
        w, b = theta[:d], theta[d]
        z = x @ w + b
        # log(1 + e^z) - y z, computed stably
        loss = np.sum(sw * (np.logaddexp(0.0, z) - y * z)) + 0.5 * l2 * float(w @ w)
        residual = sw * (sigmoid(z) - y)
        grad_w = x.T @ residual + l2 * w
        grad_b = residual.sum()
        return float(loss), np.concatenate([grad_w, [grad_b]])

    result = minimize(objective, np.zeros(d + 1), jac=True, method="L-BFGS-B", options={"maxiter": 2000, "gtol": 1e-9})
    return result.x[:d], float(result.x[d])


def balanced_sample_weights(y: np.ndarray) -> np.ndarray:
    """Class-balanced: each class contributes half the loss regardless of how many rows it has."""
    y = np.asarray(y)
    weights = np.empty(len(y), dtype=np.float64)
    for cls in (0, 1):
        mask = y == cls
        weights[mask] = 0.5 / max(int(mask.sum()), 1)
    return weights


def load_model(path: Path) -> dict:
    model = json.loads(Path(path).read_text())
    weights = np.asarray(model["weights"], dtype=np.float64)
    if weights.shape != (EMBEDDING_DIM,):
        raise ValueError(f"{path}: expected {EMBEDDING_DIM} weights, found {weights.shape}")
    model["weights"] = weights
    return model


def classify(embedding_raw: np.ndarray, model: dict) -> tuple[float, bool]:
    """(p(child), is_child) for one raw (un-normalised) embedding, exactly as the app does it."""
    p = float(predict_proba(l2_normalise(embedding_raw), model["weights"], model["bias"]))
    return p, p >= model["threshold"]
