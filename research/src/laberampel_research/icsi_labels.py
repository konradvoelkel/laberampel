"""Parse ICSI Meeting Corpus NXT segment annotations into this project's RTTM ground truth.

ICSI's `ICSI/Segments/<meeting>.<channel>.segs.xml` mirrors AMI's NXT layout closely enough that
`ami_labels.py` reads as a template for this, but not closely enough to share code: the attributes
are `starttime`/`endtime` rather than `transcriber_start`/`transcriber_end`, and the speaker is a
real participant id (`me013`, `fe008`) carried on every segment rather than implied by the file
name. Using the participant id keeps a speaker identifiable across meetings, which the letter
channel does not.

Two ICSI-specific things a reader of the resulting numbers should know:

* Segments carrying `digittask` are the read-aloud digit-string task ICSI ran in most meetings.
  They are genuine, correctly-labelled speech, so they stay in the reference by default, but they
  are *unnaturally* easy: one speaker at a time, reading, no interruption. `drop_digit_task=True`
  excludes them; `data/icsi/PROVENANCE.md` records which way the shipped set was built.
* Meetings have 3-11 participants with very unequal talk shares (in Bmr013, 1.4 min against
  11.2 min), which is exactly the distribution the product metric cares about and the one AMI's
  four-way scenario meetings never produce.
"""

from __future__ import annotations

import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ANNOTATION_MEMBER = "ICSI/Segments/{meeting}.{channel}.segs.xml"
CHANNELS = "ABCDEFGHIJK"  # ICSI goes up to 11 participants (Buw001); missing channels are skipped


def parse_segments(xml_bytes: bytes, *, drop_digit_task: bool = False) -> list[tuple[str, float, float]]:
    """Returns (participant, start_s, end_s) for one `<meeting>.<channel>.segs.xml` file."""
    root = ET.fromstring(xml_bytes)
    segments = []
    for element in root.iter():
        if not element.tag.endswith("segment"):
            continue
        attributes = element.attrib
        if "starttime" not in attributes or "endtime" not in attributes:
            continue  # a few segments carry no timing at all; they cannot be ground truth
        if drop_digit_task and "digittask" in attributes:
            continue
        start, end = float(attributes["starttime"]), float(attributes["endtime"])
        speaker = attributes.get("participant") or "unknown"
        if end > start:
            segments.append((speaker, start, end))
    return segments


def meeting_reference(
    annotations_zip: Path, meeting: str, *, drop_digit_task: bool = False
) -> list[tuple[str, float, float]]:
    """All participants' segments for one meeting, sorted by start time."""
    segments: list[tuple[str, float, float]] = []
    with zipfile.ZipFile(annotations_zip) as archive:
        members = set(archive.namelist())
        for channel in CHANNELS:
            member = ANNOTATION_MEMBER.format(meeting=meeting, channel=channel)
            if member in members:
                segments.extend(parse_segments(archive.read(member), drop_digit_task=drop_digit_task))
    if not segments:
        raise RuntimeError(f"{meeting}: no segment annotations found in {annotations_zip}")
    return sorted(segments, key=lambda s: s[1])
