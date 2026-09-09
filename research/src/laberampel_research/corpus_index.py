"""One uniform description of every evaluation corpus, so scoring scripts stop hard-coding paths.

Each corpus that `scripts/fetch_*.py` pulls writes `data/<corpus>/index.json`:

    {"corpus": "aishell4", "condition": "far-field 8-mic table array",
     "sessions": [{"session": "...", "wav": "audio/....wav", "rttm": "rttm/....rttm",
                   "num_speakers": 6, "duration_s": 2267.0, "language": "cmn", ...}]}

with the audio already normalised to what the app itself captures -- mono, 16 kHz, 16-bit PCM --
and the ground truth already normalised to RTTM, whatever the corpus shipped. Everything
downstream (`evaluate_external_corpora.py`) then treats AMI, ICSI, AISHELL-4 and LibriCSS
identically, and adding a fifth corpus means writing one fetcher, not touching any scorer.

`condition` is the field to read before quoting a number from any of these: a close-talk headset
mixdown and a phone-on-a-table array are different problems, and DEVELOPMENT_PLAN.md §29.7's
whole point was that a result on one does not transfer to the other.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import soundfile as sf

RESEARCH_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = RESEARCH_DIR / "data"
TARGET_SAMPLE_RATE = 16000  # AudioCaptureService's capture rate; every corpus is resampled to it


@dataclass(frozen=True)
class CorpusSession:
    corpus: str
    session: str
    wav: Path
    rttm: Path
    num_speakers: int
    duration_s: float
    condition: str
    language: str
    notes: str = ""

    def reference(self) -> list[tuple[str, float, float]]:
        """Ground truth as (speaker, start_s, end_s) -- the shape `simpleder` and
        `share_error.matched_share_error` both take."""
        return read_rttm(self.rttm)


def read_rttm(path: Path) -> list[tuple[str, float, float]]:
    segments = []
    for line in path.read_text().splitlines():
        fields = line.split()
        if len(fields) < 8 or fields[0] != "SPEAKER":
            continue
        start, duration, speaker = float(fields[3]), float(fields[4]), fields[7]
        if duration > 0:
            segments.append((speaker, start, start + duration))
    return sorted(segments, key=lambda s: s[1])


def write_rttm(segments: list[tuple[str, float, float]], session: str, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        f"SPEAKER {session} 1 {start:.3f} {end - start:.3f} <NA> <NA> {speaker} <NA> <NA>"
        for speaker, start, end in sorted(segments, key=lambda s: s[1])
        if end > start
    ]
    path.write_text("\n".join(lines) + "\n")


def available_corpora() -> list[str]:
    """Corpora fetched and described in *this* format.

    `data/composed/index.json` predates it and has a different shape (§29.4 W0.2's composed
    sessions, keyed by session name), so membership is decided by the file's contents rather than
    by the glob -- otherwise adding a corpus directory would silently break every scorer."""
    found = []
    for path in sorted(DATA_DIR.glob("*/index.json")):
        try:
            index = json.loads(path.read_text())
        except json.JSONDecodeError:
            continue
        if isinstance(index, dict) and "sessions" in index and "corpus" in index:
            found.append(path.parent.name)
    return found


def load_corpus(name: str) -> list[CorpusSession]:
    index_path = DATA_DIR / name / "index.json"
    if not index_path.exists():
        raise FileNotFoundError(f"{index_path} missing -- run research/scripts/fetch_{name}.py first")
    index = json.loads(index_path.read_text())
    root = index_path.parent
    return [
        CorpusSession(
            corpus=index["corpus"],
            session=entry["session"],
            wav=root / entry["wav"],
            rttm=root / entry["rttm"],
            num_speakers=entry["num_speakers"],
            duration_s=entry["duration_s"],
            condition=entry.get("condition", index.get("condition", "")),
            language=entry.get("language", index.get("language", "")),
            notes=entry.get("notes", ""),
        )
        for entry in index["sessions"]
    ]


def write_index(name: str, condition: str, language: str, sessions: list[dict], source: str) -> Path:
    path = DATA_DIR / name / "index.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(
            {
                "corpus": name,
                "condition": condition,
                "language": language,
                "source": source,
                "sessions": sorted(sessions, key=lambda s: s["session"]),
            },
            indent=2,
        )
        + "\n"
    )
    return path


def to_mono_16k(src: Path, dest: Path, *, channel: int = 0) -> float:
    """Writes `src` as the app's own format (mono 16 kHz 16-bit PCM); returns duration in seconds.

    Multi-channel input takes one channel rather than mixing: a phone has one microphone, and
    averaging an array's channels is a (crude) beamformer that would flatter the far-field
    condition this data exists to measure honestly.
    """
    dest.parent.mkdir(parents=True, exist_ok=True)
    audio, rate = sf.read(src, dtype="float32", always_2d=True)
    mono = audio[:, min(channel, audio.shape[1] - 1)]
    if rate != TARGET_SAMPLE_RATE:
        mono = resample_linear(mono, rate, TARGET_SAMPLE_RATE)
    peak = float(np.max(np.abs(mono))) if mono.size else 0.0
    if peak > 1.0:  # some corpora ship float wavs that exceed unity; clipping would be silent damage
        mono = mono / peak
    sf.write(dest, (mono * 32767).astype(np.int16), TARGET_SAMPLE_RATE, subtype="PCM_16")
    return len(mono) / TARGET_SAMPLE_RATE


def resample_linear(audio: np.ndarray, source_rate: int, target_rate: int) -> np.ndarray:
    """Linear interpolation resampling, sufficient here because every corpus this project uses is
    already 16 kHz -- this exists so a future 8 kHz or 44.1 kHz corpus fails loudly-correctly
    rather than being silently misinterpreted. If one ever becomes load-bearing, replace with
    `scipy.signal.resample_poly` and re-run the parity check."""
    if source_rate == target_rate:
        return audio
    duration = len(audio) / source_rate
    target_positions = np.arange(int(duration * target_rate)) / target_rate
    return np.interp(target_positions, np.arange(len(audio)) / source_rate, audio).astype(np.float32)
