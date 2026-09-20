"""Regenerates embed_clip_*.wav and embedding_parity_reference.json from the repository's VAD
parity fixture through the research harness. Run from research/:

    PYTHONPATH=src .venv/bin/python ../web/test/fixtures/gen_embedding_fixture.py
"""

from __future__ import annotations

import json
import wave
from pathlib import Path

import numpy as np

from laberampel_research.speaker_embedding import MODEL_FILENAME, SpeakerEmbedder

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
FIXTURE = REPO / "app" / "src" / "androidTest" / "assets" / "vad_parity_fixture.wav"
REFERENCE = REPO / "research" / "results" / "vad_parity_reference.json"
MODEL_SHA256 = "c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5"


def main() -> None:
    with wave.open(str(FIXTURE)) as w:
        assert w.getframerate() == 16000 and w.getnchannels() == 1 and w.getsampwidth() == 2
        audio = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16)
    ref = json.loads(REFERENCE.read_text())
    frame = ref["frame_size"]
    runs, start = [], None
    for i, v in enumerate(ref["results"] + [False]):
        if v and start is None:
            start = i
        if not v and start is not None:
            runs.append((start, i))
            start = None
    clips = []
    for s, e in runs:
        if (e - s) * frame >= 8000:
            a = s * frame
            clips.append((a, min(e * frame, a + 32000)))
    clips = clips[:5]
    embedder = SpeakerEmbedder()
    out = {
        "model": MODEL_FILENAME,
        "model_sha256": MODEL_SHA256,
        "source": "app/src/androidTest/assets/vad_parity_fixture.wav (AMI corpus excerpt, CC BY 4.0)",
        "sample_rate": 16000,
        "harness": "laberampel_research.speaker_embedding.SpeakerEmbedder (sherpa_onnx 1.13.7, onnxruntime 1.28.0)",
        "clips": [],
    }
    for k, (a, b) in enumerate(clips):
        seg = audio[a:b]
        name = f"embed_clip_{k + 1}.wav"
        with wave.open(str(HERE / name), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(16000)
            w.writeframes(seg.tobytes())
        emb = embedder.embed(seg, 16000)
        assert emb is not None
        out["clips"].append({"file": name, "start_sample": int(a), "num_samples": int(b - a), "embedding": [float(x) for x in emb]})
    (HERE / "embedding_parity_reference.json").write_text(json.dumps(out, indent=1))
    print(f"wrote {len(clips)} clips")


if __name__ == "__main__":
    main()
