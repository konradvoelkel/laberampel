"""AISHELL-4: real far-field meetings, 5-7 speakers, recorded by a mic array *on the table*.

Why this corpus (DEVELOPMENT_PLAN.md §30): every accuracy number this project has ever quoted
came from AMI, where the far-field condition is a *ceiling-mounted* array in a purpose-built
instrumented meeting room and every meeting has exactly 4 participants. §29.7's honest reading of
the pyannote result was that the table-mic proxy might simply be the wrong proxy. AISHELL-4 is
the closest public corpus to what Laberampel actually is: a device sitting on a meeting table,
5-7 people around it, ordinary rooms in three different sizes, real overlap and turn-taking.

Six of the 20 test sessions are pulled -- two per room size (S/M/L), covering 5, 6 and 7 speakers
-- rather than all 20, because each is ~250 MB and the point is a spread of conditions, not
volume. `SESSIONS` below is the whole selection; add to it and re-run to widen the set.

Only the first array channel is kept (`corpus_index.to_mono_16k`): a phone has one microphone,
and mixing an 8-mic circular array is a crude beamformer that would flatter the far-field
condition this data exists to measure honestly.

Language note, to be stated wherever these numbers are quoted: AISHELL-4 is Mandarin. Speaker
embeddings and the clustering that consumes them are near enough language-independent for a
share-of-talk-time metric, but TitaNet-small was trained on English data, so treat a
Mandarin-vs-English gap as a real possibility rather than assuming transfer.

Licence: CC BY-SA 4.0 (openslr.org/111). Attribution and share-alike apply to the corpus and to
derived label files, which is why nothing derived from it is committed to this repository --
see data/aishell4/PROVENANCE.md.

Run:  PYTHONPATH=src .venv/bin/python scripts/fetch_aishell4.py
"""

from __future__ import annotations

import shutil
from pathlib import Path

from laberampel_research.corpus_index import DATA_DIR, read_rttm, to_mono_16k, write_index
from laberampel_research.dataset_fetch import download, write_checksums

REPO = "AISHELL/AISHELL-4"
BASE = f"https://huggingface.co/datasets/{REPO}/resolve/main/test"
CORPUS = "aishell4"

# (session, room size, speakers) -- chosen from all 20 test sessions for spread, see module docstring.
SESSIONS = [
    ("S_R003S01C01", "small", 5),
    ("S_R004S02C01", "small", 5),
    ("M_R003S02C01", "medium", 6),
    ("M_R003S04C01", "medium", 6),
    ("L_R004S01C01", "large", 7),
    ("L_R004S03C01", "large", 7),
]


def main() -> None:
    root = DATA_DIR / CORPUS
    raw, audio, rttm_dir = root / "raw", root / "audio", root / "rttm"
    rttm_dir.mkdir(parents=True, exist_ok=True)

    entries, fetched = [], []
    for session, room, expected_speakers in SESSIONS:
        print(f"{session} ({room} room, {expected_speakers} speakers)")
        flac = download(f"{BASE}/wav/{session}.flac", raw / f"{session}.flac")
        source_rttm = download(f"{BASE}/TextGrid/{session}.rttm", raw / f"{session}.rttm", quiet=True)
        fetched += [flac, source_rttm]

        target_rttm = rttm_dir / f"{session}.rttm"
        shutil.copyfile(source_rttm, target_rttm)  # already standard RTTM; no conversion needed
        reference = read_rttm(target_rttm)
        speakers = {label for label, _, _ in reference}
        if len(speakers) != expected_speakers:  # guard against a silently changed upstream file
            raise RuntimeError(f"{session}: RTTM has {len(speakers)} speakers, expected {expected_speakers}")

        wav = audio / f"{session}.wav"
        if wav.exists():
            print("  have    mono 16k wav")
            duration = wav.stat().st_size / (2 * 16000)
        else:
            duration = to_mono_16k(flac, wav, channel=0)
            print(f"  wrote   {wav.name}: {duration/60:.1f} min mono 16 kHz")

        entries.append(
            {
                "session": session,
                "wav": f"audio/{wav.name}",
                "rttm": f"rttm/{target_rttm.name}",
                "num_speakers": len(speakers),
                "duration_s": round(duration, 3),
                "notes": f"{room} room, array channel 0",
            }
        )

    write_checksums(fetched, root / "SHA256SUMS.txt")
    index = write_index(
        CORPUS,
        condition="far-field 8-mic circular array on the meeting table (channel 0)",
        language="cmn",
        sessions=entries,
        source=f"https://huggingface.co/datasets/{REPO} (mirror of openslr.org/111), CC BY-SA 4.0",
        )
    print(f"\nwrote {index}: {len(entries)} sessions, {sum(e['duration_s'] for e in entries)/3600:.1f} h")


if __name__ == "__main__":
    main()
