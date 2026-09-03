"""Parse AMI Corpus NXT-XML segment annotations into RTTM and a frame-level speech reference.

AMI's `segments/<meeting>.<speaker>.segments.xml` files (NXT format) give one <segment
transcriber_start="..." transcriber_end="..."> per speaker turn, in seconds, relative to the
meeting audio. See research/data/ami/PROVENANCE.md for where these came from.

This module only reads times -- it deliberately ignores the <nite:child> word-alignment
references, since VAD/diarization ground truth needs turn boundaries, not transcription.
"""

from __future__ import annotations

import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

import numpy as np


@dataclass(frozen=True)
class Segment:
    speaker: str
    start: float  # seconds
    end: float  # seconds


def parse_segments_xml(path: Path, speaker: str) -> list[Segment]:
    root = ET.parse(path).getroot()
    segments = []
    for seg in root.findall("segment"):
        start = float(seg.attrib["transcriber_start"])
        end = float(seg.attrib["transcriber_end"])
        if end > start:  # a handful of AMI segments have end <= start; drop, not our bug to fix
            segments.append(Segment(speaker=speaker, start=start, end=end))
    return segments


def load_meeting_segments(annotations_dir: Path, meeting: str, speakers: str = "ABCD") -> list[Segment]:
    """Loads and merges all speakers' segment files for one meeting, sorted by start time."""
    segments: list[Segment] = []
    for speaker in speakers:
        path = annotations_dir / "segments" / f"{meeting}.{speaker}.segments.xml"
        segments.extend(parse_segments_xml(path, speaker))
    return sorted(segments, key=lambda s: s.start)


def write_rttm(segments: list[Segment], meeting: str, out_path: Path) -> None:
    """Standard RTTM SPEAKER lines: one per segment, columns per the NIST RT format."""
    lines = []
    for seg in segments:
        duration = seg.end - seg.start
        lines.append(
            f"SPEAKER {meeting} 1 {seg.start:.3f} {duration:.3f} <NA> <NA> {seg.speaker} <NA> <NA>"
        )
    out_path.write_text("\n".join(lines) + "\n")


def speech_frame_reference(
    segments: list[Segment], num_frames: int, frame_size: int, sample_rate: int
) -> np.ndarray:
    """Builds a bool array of length `num_frames`: True where ANY speaker's reference segment
    overlaps that frame's time span (frame i spans [i*frame_size/sample_rate, (i+1)*frame_size/sample_rate)).
    This unions all speakers -- it's a VAD reference (is anyone talking), not a diarization
    reference (who), matching the current pipeline's own scope (no speaker attribution yet).
    """
    frame_duration = frame_size / sample_rate
    reference = np.zeros(num_frames, dtype=bool)
    for seg in segments:
        first_frame = max(0, int(seg.start / frame_duration))
        last_frame = min(num_frames, int(np.ceil(seg.end / frame_duration)))
        if first_frame < last_frame:
            reference[first_frame:last_frame] = True
    return reference
