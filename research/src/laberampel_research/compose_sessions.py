"""Compose synthetic multi-speaker sessions from AMI's individual close-talk headset channels
(DEVELOPMENT_PLAN.md §29.4 W0.2).

Why this exists: every AMI scenario meeting has exactly 4 participants, so no AMI recording can
test the 5-6 speaker case Laberampel is actually built for, and no amount of extra AMI meetings
changes that. But AMI ships one close-talk channel *per participant* plus exact turn annotations,
so real utterances from different people can be scheduled onto one timeline. The resulting session
has ground truth that is exact by construction -- no hand-labelling, no consent question (public
CC BY 4.0 corpus), and no pretending a 4-speaker number generalises to 6.

Two deliberate session flavours:
  - **mixed**: speakers drawn across meetings and genders -- the ordinary case.
  - **same_gender**: every speaker the same gender, which is the closest this corpus can get to
    the confusable-voice pair the owner actually hit in real use (§17 finding 1). §22 step 3
    concluded that case needed new consented recordings; it needs them for a *faithful* reproduction,
    but this at least stops "similar voices" being entirely untested.

Limits, stated rather than buried: these are close-talk channels, so a composed session is a
*clean* condition. Cross-meeting speakers also means no shared room acoustic -- each voice carries
its own. Both are exactly why §29.4 W0.3 (replay through a speaker, re-record with the phone on a
table) is a separate step and not optional.
"""

from __future__ import annotations

import random
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.ami_labels import parse_segments_xml

SAMPLE_RATE = 16000
NITE_ID = "{http://nite.sourceforge.net/}id"


@dataclass(frozen=True)
class SourceSpeaker:
    """One real AMI participant and the headset channel carrying only their voice."""

    meeting: str
    agent: str  # A-D within their meeting
    channel: int  # Headset-N
    global_name: str  # AMI's own cross-meeting participant id, e.g. FEE005
    label: str  # what this speaker is called in the composed session

    @property
    def gender(self) -> str:
        """AMI global names start with F/M for the participant's recorded gender."""
        return self.global_name[0]

    @property
    def wav_name(self) -> str:
        return f"{self.meeting}.Headset-{self.channel}.wav"


def load_participants(annotations_dir: Path, meeting: str) -> list[SourceSpeaker]:
    root = ET.parse(annotations_dir / "corpusResources" / "meetings.xml").getroot()
    speakers = []
    for m in root:
        if m.get("observation") != meeting:
            continue
        for s in m:
            agent = s.attrib["nxt_agent"]
            speakers.append(
                SourceSpeaker(
                    meeting=meeting,
                    agent=agent,
                    channel=int(s.attrib["channel"]),
                    global_name=s.attrib["global_name"],
                    label=f"{meeting}_{agent}",
                )
            )
    return sorted(speakers, key=lambda s: s.agent)


def _utterances(annotations_dir: Path, speaker: SourceSpeaker, min_s: float, max_s: float):
    path = annotations_dir / "segments" / f"{speaker.meeting}.{speaker.agent}.segments.xml"
    return [s for s in parse_segments_xml(path, speaker.agent) if min_s <= (s.end - s.start) <= max_s]


def compose(
    speakers: list[SourceSpeaker],
    shares: list[float],
    audio_dir: Path,
    annotations_dir: Path,
    target_duration_s: float = 600.0,
    seed: int = 0,
    min_utterance_s: float = 1.5,
    max_utterance_s: float = 8.0,
    overlap_probability: float = 0.12,
) -> tuple[np.ndarray, list[tuple[str, float, float]], dict]:
    """Schedules real utterances from each speaker onto one timeline.

    `shares` is the intended proportion of talk time per speaker -- deliberately unequal, since a
    session where everyone talks equally cannot distinguish a good share estimate from a lazy one
    that always reports "everyone about the same".

    Returns (audio, reference, stats) where reference is the (label, start_s, end_s) tuple list
    every scorer in this harness already takes, and is exact by construction.
    """
    rng = random.Random(seed)
    pools = {sp.label: _utterances(annotations_dir, sp, min_utterance_s, max_utterance_s) for sp in speakers}
    for label, pool in pools.items():
        if not pool:
            raise ValueError(f"no usable utterances for {label}")
        rng.shuffle(pool)
    cursors = {label: 0 for label in pools}

    # Per-speaker peak normalisation so no voice dominates purely by recording level. Computed on
    # a sample of each channel rather than the whole file -- these are 20-minute recordings.
    gains = {}
    for sp in speakers:
        with sf.SoundFile(audio_dir / sp.wav_name) as f:
            f.seek(min(len(f) // 4, len(f)))
            probe = f.read(min(SAMPLE_RATE * 120, len(f)), dtype="float32")
        rms = float(np.sqrt(np.mean(probe**2))) if probe.size else 0.0
        gains[sp.label] = (0.05 / rms) if rms > 1e-6 else 1.0

    total = np.zeros(int(target_duration_s * SAMPLE_RATE) + SAMPLE_RATE * 30, dtype=np.float32)
    reference: list[tuple[str, float, float]] = []
    spoken = {sp.label: 0.0 for sp in speakers}
    cursor_s = 0.5
    last_end_s = 0.0

    by_label = {sp.label: sp for sp in speakers}
    labels = [sp.label for sp in speakers]

    while cursor_s < target_duration_s:
        # Pick whoever is furthest *behind* their intended share, with some randomness so the
        # turn order doesn't become a predictable round robin.
        elapsed = max(sum(spoken.values()), 1e-6)
        deficits = [shares[i] - spoken[labels[i]] / elapsed for i in range(len(labels))]
        order = sorted(range(len(labels)), key=lambda i: -deficits[i])
        pick = order[0] if rng.random() < 0.75 else rng.choice(order[1:] or order)
        label = labels[pick]
        speaker = by_label[label]

        pool = pools[label]
        utterance = pool[cursors[label] % len(pool)]
        cursors[label] += 1
        duration_s = utterance.end - utterance.start

        start_s = cursor_s
        if reference and rng.random() < overlap_probability:
            start_s = max(0.0, last_end_s - rng.uniform(0.2, 0.8))  # genuine overlapped speech
        else:
            start_s = last_end_s + max(0.05, rng.gauss(0.45, 0.3))

        with sf.SoundFile(audio_dir / speaker.wav_name) as f:
            f.seek(int(utterance.start * SAMPLE_RATE))
            chunk = f.read(int(duration_s * SAMPLE_RATE), dtype="float32")
        if chunk.ndim > 1:
            chunk = chunk.mean(axis=1)
        if chunk.size == 0:
            continue
        chunk = chunk * gains[label]

        offset = int(start_s * SAMPLE_RATE)
        if offset + chunk.size >= total.size:
            break
        total[offset : offset + chunk.size] += chunk

        actual_end_s = start_s + chunk.size / SAMPLE_RATE
        reference.append((label, start_s, actual_end_s))
        spoken[label] += chunk.size / SAMPLE_RATE
        last_end_s = max(last_end_s, actual_end_s)
        cursor_s = last_end_s

    end_sample = int((last_end_s + 0.5) * SAMPLE_RATE)
    audio = total[:end_sample]
    peak = float(np.max(np.abs(audio))) if audio.size else 0.0
    if peak > 0.99:  # only touch the mix if summed overlaps actually clipped
        audio = audio * (0.99 / peak)

    talk_total = sum(spoken.values()) or 1.0
    stats = {
        "duration_s": round(len(audio) / SAMPLE_RATE, 1),
        "num_speakers": len(speakers),
        "num_turns": len(reference),
        "speakers": [
            {
                "label": sp.label,
                "global_name": sp.global_name,
                "gender": sp.gender,
                "intended_share": round(shares[i], 3),
                "actual_share": round(spoken[sp.label] / talk_total, 3),
                "spoken_s": round(spoken[sp.label], 1),
            }
            for i, sp in enumerate(speakers)
        ],
    }
    return audio, reference, stats
