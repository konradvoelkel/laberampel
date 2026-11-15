# Test fixtures

## `embed_clip_1.wav` … `embed_clip_5.wav`, `embedding_parity_reference.json`

Five short (0.5–1.2 s) 16 kHz mono 16-bit PCM clips cut from
`app/src/androidTest/assets/vad_parity_fixture.wav` (an AMI Meeting Corpus excerpt, CC BY 4.0;
see `app/src/androidTest/assets/diarization_accuracy_fixture_ATTRIBUTION.md` for the corpus
attribution) at the speech runs the VAD reference marks, and the ERes2Net embedding of each clip
as produced by the research harness (`laberampel_research.speaker_embedding.SpeakerEmbedder`,
sherpa_onnx 2.0.1, the same path the Android app uses). Regenerated on 2026-11-16 for the bump
from 1.13.7 (`DEVELOPMENT_PLAN.md` §61): the five clips and all five embeddings came out bit for
bit as before, so only the `harness` line of the JSON changed. That line used to name
"onnxruntime 1.28.0" as well; the embedding path never used the pip `onnxruntime` package, the
sherpa-onnx wheel brings its own (1.28.2 in 2.0.1).

Regenerate with (from `research/`):

```bash
PYTHONPATH=src .venv/bin/python - <<'EOF'
# see the session log 2026-09-20 / web/test/fixtures/gen_embedding_fixture.py
EOF
```

The script that produced them is `gen_embedding_fixture.py` in this directory. The clips are
selected automatically from `research/results/vad_parity_reference.json`'s speech runs (first
five runs of at least 0.5 s, capped at 2.0 s), so a re-run with the same inputs is deterministic.

The VAD parity test needs no copy: it reads the fixture and reference in place from
`app/src/androidTest/assets/` and `research/results/`.

## `composed5_fixture.wav`, `composed5_fixture_ATTRIBUTION.md`

A straight copy of `app/src/androidTest/assets/composed5_fixture.wav` (120 s, five real AMI
speakers composed onto one timeline; see the attribution file for the corpus citation and the
per-speaker share). Not used by any `*.test.mjs` — it is the audio `js/audio/replay_capture.js`
plays through the real capture/worklet/worker path when the app is opened with `?replay=1`, so the
setup → running → summary screens can be driven end to end (manually, or by a browser-automation
UX test) without a real microphone. Deliberately kept under `test/`, which `site/build.sh` already
excludes from the deployed `/app/` tree, so the fixture (and the replay mode itself, which fetches
it by a `test/fixtures/...` URL) is never part of the public site.

Re-copy after a regeneration of the Android fixture with:

```bash
cp app/src/androidTest/assets/composed5_fixture.wav app/src/androidTest/assets/composed5_fixture_ATTRIBUTION.md web/test/fixtures/
```
