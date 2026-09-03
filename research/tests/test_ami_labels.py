from __future__ import annotations

import numpy as np

from laberampel_research.ami_labels import Segment, speech_frame_reference, write_rttm


def test_speech_frame_reference_marks_overlapping_frames():
    # 16kHz, 512-sample frames -> 32ms/frame. A segment [0.05, 0.10)s should mark frames
    # covering that span and no others.
    segments = [Segment(speaker="A", start=0.05, end=0.10)]
    ref = speech_frame_reference(segments, num_frames=10, frame_size=512, sample_rate=16000)
    frame_duration = 512 / 16000
    expected_first = int(0.05 / frame_duration)
    expected_last = int(np.ceil(0.10 / frame_duration))
    assert ref[:expected_first].sum() == 0
    assert ref[expected_first:expected_last].all()
    assert ref[expected_last:].sum() == 0


def test_speech_frame_reference_unions_overlapping_speakers():
    segments = [
        Segment(speaker="A", start=0.0, end=0.05),
        Segment(speaker="B", start=0.04, end=0.09),
    ]
    ref = speech_frame_reference(segments, num_frames=5, frame_size=512, sample_rate=16000)
    assert ref.any()


def test_write_rttm_format(tmp_path):
    segments = [Segment(speaker="A", start=1.5, end=3.25)]
    out = tmp_path / "test.rttm"
    write_rttm(segments, "TESTMTG", out)
    line = out.read_text().strip()
    assert line == "SPEAKER TESTMTG 1 1.500 1.750 <NA> <NA> A <NA> <NA>"
