"""Ground-truth conversion for the new corpora (DEVELOPMENT_PLAN.md §30).

Every accuracy number scored on these corpora rests on two silent assumptions: that each corpus's
own annotation format was read correctly, and that the labels sit on the same timeline as the
audio. A parser that drops a speaker, or an off-by-one that shifts a reference by a second, would
not crash -- it would just quietly produce a worse-looking pipeline. These tests are the cheap
insurance against both.
"""

import importlib.util
import zipfile
from pathlib import Path

import numpy as np
import soundfile as sf

from laberampel_research.corpus_index import read_rttm, to_mono_16k, write_rttm
from laberampel_research.icsi_labels import meeting_reference, parse_segments

SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"

ICSI_XML = """<?xml version="1.0" encoding="ISO-8859-1"?>
<nite:root nite:id="Bmr001.A.segs" xmlns:nite="http://nite.sourceforge.net/">
   <segment nite:id="s1" starttime="3.36" endtime="3.89" participant="me013"/>
   <segment nite:id="s2" starttime="5.0" endtime="4.0" participant="me013"/>
   <segment nite:id="s3" starttime="10.0" endtime="12.5" participant="me013" digittask="true"/>
   <segment nite:id="s4" participant="me013"/>
</nite:root>
"""


def _load_script(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_icsi_parser_keeps_real_segments_and_drops_impossible_ones():
    segments = parse_segments(ICSI_XML.encode())

    assert segments == [("me013", 3.36, 3.89), ("me013", 10.0, 12.5)]  # s2 ends before it starts, s4 has no times


def test_icsi_parser_can_exclude_the_read_aloud_digit_task():
    """The digit task is real speech, so it stays in by default -- but it is unnaturally easy,
    and a result that depends on including it should be reproducible without it."""
    assert parse_segments(ICSI_XML.encode(), drop_digit_task=True) == [("me013", 3.36, 3.89)]


def test_icsi_meeting_reference_merges_every_participant_channel(tmp_path):
    archive = tmp_path / "ICSI_core_NXT.zip"
    with zipfile.ZipFile(archive, "w") as zf:
        zf.writestr("ICSI/Segments/Bmr001.A.segs.xml", ICSI_XML)
        zf.writestr("ICSI/Segments/Bmr001.B.segs.xml", ICSI_XML.replace("me013", "fe008").replace("3.36", "1.0"))
        zf.writestr("ICSI/Segments/Bother.C.segs.xml", ICSI_XML.replace("me013", "me999"))

    reference = meeting_reference(archive, "Bmr001")

    assert {label for label, _, _ in reference} == {"me013", "fe008"}  # not the other meeting's speaker
    assert reference == sorted(reference, key=lambda s: s[1])


def test_rttm_round_trip_preserves_segments(tmp_path):
    segments = [("spk_b", 12.5, 14.25), ("spk_a", 1.0, 3.5), ("spk_a", 30.0, 30.0)]
    path = tmp_path / "session.rttm"

    write_rttm(segments, "session", path)

    assert read_rttm(path) == [("spk_a", 1.0, 3.5), ("spk_b", 12.5, 14.25)]  # zero-length dropped, sorted


def test_libricss_meeting_info_is_parsed_as_speaker_turns():
    libricss = _load_script("fetch_libricss")
    text = (
        "start_time\tend_time\tspeaker\tutterance_id\ttranscription\n"
        "3.000000\t5.620000\t6930\t6930-81414-0002\tONWARD SAID A DISTANT VOICE\n"
        "8.525187\t24.635188\t8224\t8224-274381-0006\tTHIS NOBLEMAN'S CHARACTER\n"
        "\n"
    )

    assert libricss.parse_meeting_info(text) == [("6930", 3.0, 5.62), ("8224", 8.525187, 24.635188)]


def test_libricss_offset_check_finds_a_deliberately_shifted_label_set(tmp_path):
    """The check that decides whether LibriCSS's published boundaries may be trusted against its
    recording; if it could not see a shift, it would be decoration rather than a check."""
    libricss = _load_script("fetch_libricss")
    rate, rng = 16000, np.random.default_rng(0)
    audio = (0.001 * rng.normal(size=60 * rate)).astype(np.float32)
    reference = [("a", 5.0, 9.0), ("b", 20.0, 26.0), ("a", 40.0, 44.0)]
    shift_s = 1.5
    for _, start, end in reference:  # speech placed 1.5 s later than the labels claim
        span = slice(int((start + shift_s) * rate), int((end + shift_s) * rate))
        audio[span] += 0.2 * rng.normal(size=span.stop - span.start)
    wav = tmp_path / "shifted.wav"
    sf.write(wav, audio, rate)

    assert libricss.estimate_label_offset(wav, reference) == 1.5


def test_to_mono_16k_takes_one_channel_rather_than_mixing(tmp_path):
    """A phone has one microphone: averaging an array's channels would be a crude beamformer and
    would flatter every far-field number scored on this data."""
    rate = 16000
    left = np.sin(2 * np.pi * 440 * np.arange(rate) / rate).astype(np.float32)
    right = np.zeros(rate, dtype=np.float32)
    source = tmp_path / "stereo.wav"
    sf.write(source, np.stack([left, right], axis=1), rate)

    duration = to_mono_16k(source, tmp_path / "mono.wav", channel=1)

    written, written_rate = sf.read(tmp_path / "mono.wav", dtype="float32")
    assert written_rate == 16000
    assert duration == 1.0
    assert np.max(np.abs(written)) == 0.0  # channel 1 was silent; a mix would not be
