"""LibriCSS: eight speakers, played through loudspeakers into a real room, re-recorded far-field.

Why this corpus (DEVELOPMENT_PLAN.md §30): this is DEVELOPMENT_PLAN.md §29.4 W0.3's replay
experiment, already performed by someone else, at a scale nobody here would attempt. LibriCSS
takes LibriSpeech utterances, arranges them into 10-minute 8-speaker "meetings" at six controlled
overlap ratios (0% with short or long silences, up to 40%), plays them through loudspeakers
positioned around a real conference room, and records the result on a 7-channel array on the
table. The labels survive the acoustic round trip exactly, because the timeline was authored
before it was played.

That makes it the far-field condition W0.3 wants -- real room, real reverberation, real distance,
a device on a table -- with zero owner time and no consent question, and it varies the one
parameter (overlap) that §29.4 W1.2 predicts matters most for a five-person conversation. What it
is *not*: real conversational dynamics. Nobody interrupts a loudspeaker, and the "speakers" never
adapt to each other. Read it as an acoustic test, not a behavioural one.

Eight of the 60 sessions are pulled, spanning all six overlap conditions, using HTTP range
requests into the 6 GB release archive (`dataset_fetch.open_remote_zip`) so only the ~470 MB
actually wanted crosses the network. Channel 0 of the array is kept, for the reason in
`corpus_index.to_mono_16k`.

The fetcher also *verifies* the assumption everything else depends on -- that the published
utterance boundaries are on the same timeline as the recording -- by cross-correlating an energy
speech proxy against the reference mask and failing if the best offset is not near zero. See
`estimate_label_offset`.

Licence: LibriCSS is derived from LibriSpeech (CC BY 4.0). This fetch uses the Hugging Face
mirror of the authors' `for_release` archive; see data/libricss/PROVENANCE.md.

Run:  PYTHONPATH=src .venv/bin/python scripts/fetch_libricss.py
"""

from __future__ import annotations

import numpy as np
import soundfile as sf

from laberampel_research.corpus_index import DATA_DIR, to_mono_16k, write_index, write_rttm
from laberampel_research.dataset_fetch import extract_members, open_remote_zip, write_checksums

ARCHIVE = "https://huggingface.co/datasets/uglyducking/libri_css/resolve/main/for_release.zip"
CORPUS = "libricss"

# (overlap condition, session index). All six conditions, with a second session in the two that
# bracket the product's range: 0S is a polite meeting, OV20 is a lively one.
SELECTION = [
    ("0S", 0),
    ("0S", 1),
    ("0L", 0),
    ("OV10", 0),
    ("OV20", 0),
    ("OV20", 1),
    ("OV30", 0),
    ("OV40", 0),
]

MAX_LABEL_OFFSET_S = 0.25  # a real misalignment would invalidate every number scored on this set
ENERGY_FRAME_S = 0.02


def parse_meeting_info(text: str) -> list[tuple[str, float, float]]:
    """`transcription/meeting_info.txt` is TSV: start_time, end_time, speaker, utterance_id, text."""
    segments = []
    for line in text.splitlines()[1:]:  # first line is the header
        fields = line.split("\t")
        if len(fields) < 3:
            continue
        start, end, speaker = float(fields[0]), float(fields[1]), fields[2]
        if end > start:
            segments.append((speaker, start, end))
    return sorted(segments, key=lambda s: s[1])


def estimate_label_offset(wav_path, reference: list[tuple[str, float, float]], search_s: float = 5.0) -> float:
    """Best-matching shift, in seconds, between an energy speech proxy and the reference mask.

    Not a VAD -- a crude frame-energy threshold is enough to answer "are these two timelines the
    same one?", which is all this checks. Positive means the audio's speech happens *later* than
    the labels say.
    """
    audio, rate = sf.read(wav_path, dtype="float32")
    frame = int(ENERGY_FRAME_S * rate)
    frames = audio[: len(audio) // frame * frame].reshape(-1, frame)
    energy = np.sqrt((frames**2).mean(axis=1))
    speech = energy > max(1e-4, 0.15 * np.percentile(energy, 95))

    mask = np.zeros(len(speech), dtype=bool)
    for _, start, end in reference:
        mask[int(start / ENERGY_FRAME_S) : min(len(mask), int(end / ENERGY_FRAME_S))] = True

    shifts = np.arange(-int(search_s / ENERGY_FRAME_S), int(search_s / ENERGY_FRAME_S) + 1)
    scores = [np.sum(np.roll(speech, -shift) == mask) for shift in shifts]
    return float(shifts[int(np.argmax(scores))] * ENERGY_FRAME_S)


def main() -> None:
    root = DATA_DIR / CORPUS
    raw, audio_dir, rttm_dir = root / "raw", root / "audio", root / "rttm"
    rttm_dir.mkdir(parents=True, exist_ok=True)

    print(f"opening remote archive over range requests: {ARCHIVE}")
    archive = open_remote_zip(ARCHIVE)
    names = archive.namelist()

    entries, fetched = [], []
    for condition, index in SELECTION:
        prefix = f"for_release/{condition}/"
        directories = sorted({n[: n.index("/record/")] for n in names if n.startswith(prefix) and "/record/" in n})
        matches = [d for d in directories if d.endswith(f"session{index}") or f"session{index}_" in d]
        if not matches:
            raise RuntimeError(f"{condition} session{index}: not found in archive")
        directory = matches[0]
        session = f"{condition}_session{index}"
        print(f"{session}  ({directory.split('/')[-1]})")

        recording_named = raw / f"{session}.raw_recording.wav"
        info_named = raw / f"{session}.meeting_info.txt"
        extract_members(
            archive,
            {
                f"{directory}/record/raw_recording.wav": recording_named,
                f"{directory}/transcription/meeting_info.txt": info_named,
            },
        )
        fetched += [recording_named, info_named]

        reference = parse_meeting_info(info_named.read_text())
        speakers = {label for label, _, _ in reference}
        rttm_path = rttm_dir / f"{session}.rttm"
        write_rttm(reference, session, rttm_path)

        wav = audio_dir / f"{session}.wav"
        if wav.exists():
            duration = wav.stat().st_size / (2 * 16000)
            print("  have    mono 16k wav")
        else:
            duration = to_mono_16k(recording_named, wav, channel=0)
            print(f"  wrote   {wav.name}: {duration/60:.1f} min mono 16 kHz")

        offset = estimate_label_offset(wav, reference)
        if abs(offset) > MAX_LABEL_OFFSET_S:
            raise RuntimeError(
                f"{session}: labels appear shifted by {offset:+.2f}s against the recording -- "
                "do not score anything on this set until that is understood"
            )
        talk = sum(end - start for _, start, end in reference)
        print(f"  labels  {len(speakers)} speakers, {talk/60:.1f} min speech, offset {offset:+.2f}s")

        entries.append(
            {
                "session": session,
                "wav": f"audio/{wav.name}",
                "rttm": f"rttm/{rttm_path.name}",
                "num_speakers": len(speakers),
                "duration_s": round(duration, 3),
                "notes": f"overlap condition {condition}; array channel 0; label offset {offset:+.2f}s",
            }
        )

    write_checksums(fetched, root / "SHA256SUMS.txt")
    written = write_index(
        CORPUS,
        condition="far-field 7-mic table array in a real room, loudspeaker replay (channel 0)",
        language="eng",
        sessions=entries,
        source=f"{ARCHIVE} (mirror of the LibriCSS release), LibriSpeech-derived, CC BY 4.0",
    )
    print(f"\nwrote {written}: {len(entries)} sessions, {sum(e['duration_s'] for e in entries)/3600:.1f} h")


if __name__ == "__main__":
    main()
