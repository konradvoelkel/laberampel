"""ICSI Meeting Corpus: real meetings with 5-7 people, same lineage and tooling as AMI.

Why this corpus (DEVELOPMENT_PLAN.md §30): AMI's scenario meetings all have exactly four
participants, which is why §29.4 W0.2 had to *compose* 5-6 speaker sessions out of AMI headset
channels to get anything at the group size Laberampel targets. Composed sessions have exact
labels but no real cross-talk, no real interruption, and no real room. ICSI is 75 genuine
meetings of 3-11 people, CC BY 4.0, hosted by the same Edinburgh group as AMI and annotated in
the same NXT format -- so it costs one parser (`icsi_labels.py`) and gives real conversations at
the right group size for the first time.

Six meetings are pulled, from six different meeting series (different groups of people), covering
5, 6 and 7 participants. The audio is the "Headset mix" -- ICSI's mixdown of the close-talk
channels, the direct analogue of AMI's `Mix-Headset.wav`. It is therefore a *clean* condition:
this corpus widens the speaker-count axis, while AISHELL-4 and LibriCSS widen the far-field axis.
Do not quote an ICSI number as evidence about phone-on-a-table performance.

(ICSI's individual channels, including its tabletop PZM mics, exist as `.sph` files, but they are
`embedded-shorten-v2.00`-compressed, which no Python-only decoder in this environment can read --
they would need ffmpeg. The headset mix is plain WAV. If the tabletop channels ever become worth
having, that is the cost to weigh, and `data/icsi/PROVENANCE.md` records it.)

Licence: CC BY 4.0, signals and annotations alike (groups.inf.ed.ac.uk/ami/icsi/license.shtml).

Run:  PYTHONPATH=src .venv/bin/python scripts/fetch_icsi.py
"""

from __future__ import annotations

from laberampel_research.corpus_index import DATA_DIR, to_mono_16k, write_index, write_rttm
from laberampel_research.dataset_fetch import download, write_checksums
from laberampel_research.icsi_labels import meeting_reference

SIGNALS = "https://groups.inf.ed.ac.uk/ami/ICSIsignals/NXT/{meeting}.interaction.wav"
ANNOTATIONS = "https://groups.inf.ed.ac.uk/ami/ICSICorpusAnnotations/ICSI_core_NXT.zip"
CORPUS = "icsi"

# (meeting, expected participants) -- one meeting from each series, so six different groups of
# people rather than six recordings of the same team.
MEETINGS = [
    ("Bed003", 5),
    ("Bmr009", 5),
    ("Bns002", 6),
    ("Bro010", 6),
    ("Bmr013", 7),
    ("Btr001", 7),
]

# The read-aloud digit task stays in the reference: it is real, correctly-labelled speech that is
# genuinely present in the audio, and excluding it would create phantom false alarms. It is
# unnaturally easy, though -- see icsi_labels.py and PROVENANCE.md.
DROP_DIGIT_TASK = False


def main() -> None:
    root = DATA_DIR / CORPUS
    raw, audio, rttm_dir = root / "raw", root / "audio", root / "rttm"
    rttm_dir.mkdir(parents=True, exist_ok=True)

    print("annotations")
    annotations = download(ANNOTATIONS, raw / "ICSI_core_NXT.zip")

    entries, fetched = [], [annotations]
    for meeting, expected_participants in MEETINGS:
        print(f"{meeting} ({expected_participants} participants)")
        source_wav = download(SIGNALS.format(meeting=meeting), raw / f"{meeting}.interaction.wav")
        fetched.append(source_wav)

        reference = meeting_reference(annotations, meeting, drop_digit_task=DROP_DIGIT_TASK)
        speakers = {label for label, _, _ in reference}
        if len(speakers) != expected_participants:
            raise RuntimeError(f"{meeting}: {len(speakers)} participants annotated, expected {expected_participants}")
        rttm_path = rttm_dir / f"{meeting}.rttm"
        write_rttm(reference, meeting, rttm_path)

        wav = audio / f"{meeting}.wav"
        if wav.exists():
            print("  have    mono 16k wav")
            duration = wav.stat().st_size / (2 * 16000)
        else:
            duration = to_mono_16k(source_wav, wav)
            print(f"  wrote   {wav.name}: {duration/60:.1f} min mono 16 kHz")

        talk = sum(end - start for _, start, end in reference)
        entries.append(
            {
                "session": meeting,
                "wav": f"audio/{wav.name}",
                "rttm": f"rttm/{rttm_path.name}",
                "num_speakers": len(speakers),
                "duration_s": round(duration, 3),
                "notes": f"headset mixdown; annotated talk {talk/60:.1f} min incl. overlap",
            }
        )

    write_checksums(fetched, root / "SHA256SUMS.txt")
    index = write_index(
        CORPUS,
        condition="close-talk headset mixdown (ICSI 'Headset mix'), analogous to AMI Mix-Headset",
        language="eng",
        sessions=entries,
        source="https://groups.inf.ed.ac.uk/ami/icsi/ , CC BY 4.0",
    )
    print(f"\nwrote {index}: {len(entries)} meetings, {sum(e['duration_s'] for e in entries)/3600:.1f} h")


if __name__ == "__main__":
    main()
