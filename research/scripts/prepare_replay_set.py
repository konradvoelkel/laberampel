"""DEVELOPMENT_PLAN.md §29.4 W0.3 -- turn the composed sessions into files that can be played
through a loudspeaker and re-recorded with the phone on a table, so the evaluation set finally
matches the acoustics the app actually runs in.

Everything measured in this project so far is close-talk or AMI's ceiling-mounted array. Neither
is a phone lying on a dinner table, which is the only condition that matters, and the one where
the pipeline is measurably worst (§29.2: DER ~0.50 on the table mic vs ~0.37 close-talk, whatever
the clusterer). Recording real people would need their consent (§7) and is deliberately out of
scope; replaying a *public corpus* through a speaker needs nobody's consent and still exercises
the real microphone, the real room, the real reverberation and the real distance.

This script writes, per session, a `<name>.replay.wav` that is the composed audio with a short
alignment tone burst in front. The tone is what makes the exercise cheap: the phone recording can
then be aligned to the reference automatically (`align_replay_recording.py`), so the labels stay
exact instead of needing to be re-derived by hand from a recording nobody annotated.

## The procedure (needs a person, ~15 minutes)

1. Run this script. Copy `data/composed/*.replay.wav` onto a loudspeaker source -- a laptop with
   halfway-decent speakers is fine; the point is a real acoustic path, not hi-fi.
2. Put the phone flat on a table, roughly where it would sit during a real conversation
   (1-2 m from the speaker), and start a plain voice recorder app. **Not Laberampel** -- the app
   deliberately has no audio-to-disk path, in debug builds either, and §5's guarantee is worth
   more than the convenience of adding one.
3. Play the replay file at a normal conversational volume. Don't touch anything until it ends.
4. Stop the recorder, transfer the file to `data/replay/<session>.<condition>.wav`, where
   `<condition>` names the setup (e.g. `table1m`, `table2m_noisy`).
5. Run `align_replay_recording.py`; it finds the tone, trims to it, resamples to 16 kHz mono, and
   writes an aligned WAV whose timeline matches the original reference JSON exactly.

Worth doing twice: once in a quiet room, once with a normal amount of background noise (a fan, a
dishwasher, a radio at low volume). The noisy one is the honest test.
"""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np
import soundfile as sf

RESEARCH_DIR = Path(__file__).resolve().parents[1]
COMPOSED_DIR = RESEARCH_DIR / "data" / "composed"
SAMPLE_RATE = 16000

# A short, loud, narrow-band burst is easy to find by cross-correlation and impossible to confuse
# with speech. 1 kHz sits in the middle of what a small speaker and a phone mic both reproduce
# well, so it survives the acoustic path that is the entire point of the exercise.
TONE_HZ = 1000.0
TONE_S = 0.25
LEAD_SILENCE_S = 1.0
GAP_AFTER_TONE_S = 2.0
# What align_replay_recording.py actually needs: how long after the tone's onset the session's own
# t=0 begins. The lead silence is not part of it -- a recording started late still shows the tone.
SESSION_OFFSET_AFTER_TONE_ONSET_S = TONE_S + GAP_AFTER_TONE_S


def alignment_tone() -> np.ndarray:
    t = np.arange(int(TONE_S * SAMPLE_RATE), dtype=np.float32) / SAMPLE_RATE
    tone = 0.7 * np.sin(2 * np.pi * TONE_HZ * t).astype(np.float32)
    # Taper both ends so the burst doesn't click, which would smear the correlation peak.
    ramp = int(0.01 * SAMPLE_RATE)
    envelope = np.ones_like(tone)
    envelope[:ramp] = np.linspace(0, 1, ramp)
    envelope[-ramp:] = np.linspace(1, 0, ramp)
    return tone * envelope


def main() -> None:
    index_path = COMPOSED_DIR / "index.json"
    if not index_path.exists():
        raise SystemExit("no composed sessions -- run scripts/build_multispeaker_set.py first")
    sessions = json.loads(index_path.read_text())

    tone = alignment_tone()
    for name in sessions:
        audio, sample_rate = sf.read(COMPOSED_DIR / f"{name}.wav", dtype="float32")
        assert sample_rate == SAMPLE_RATE, f"{name}: unexpected sample rate {sample_rate}"
        replay = np.concatenate(
            [
                np.zeros(int(LEAD_SILENCE_S * SAMPLE_RATE), dtype=np.float32),
                tone,
                np.zeros(int(GAP_AFTER_TONE_S * SAMPLE_RATE), dtype=np.float32),
                audio,
            ]
        )
        out = COMPOSED_DIR / f"{name}.replay.wav"
        sf.write(out, replay, SAMPLE_RATE, subtype="PCM_16")
        # Session time zero in the reference JSON sits this far after the tone *onset* -- which
        # is what the aligner keys off, since the lead silence is unrecoverable from a recording.
        print(f"wrote {out.name}  (session starts {SESSION_OFFSET_AFTER_TONE_ONSET_S:.2f}s after the tone onset)")

    (COMPOSED_DIR / "replay_manifest.json").write_text(
        json.dumps(
            {
                "tone_hz": TONE_HZ,
                "tone_s": TONE_S,
                "lead_silence_s": LEAD_SILENCE_S,
                "gap_after_tone_s": GAP_AFTER_TONE_S,
                "session_offset_after_tone_onset_s": SESSION_OFFSET_AFTER_TONE_ONSET_S,
                "sample_rate": SAMPLE_RATE,
            },
            indent=1,
        )
    )
    print("\nNext: play these through a speaker, record with the phone on a table, then run")
    print("scripts/align_replay_recording.py -- see this file's docstring for the full procedure.")


if __name__ == "__main__":
    main()
