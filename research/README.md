# Laberampel research harness

Offline, Android-independent benchmarking for the on-device VAD/diarization pipeline — the
methodology `DEVELOPMENT_PLAN.md` §3.2 calls for ("build a tiny offline benchmark harness in
Python first"). Deliberately kept separate from the shipped Android app (`../app`); nothing here
ships in the APK.

## Why a Python port instead of just calling upstream Silero VAD

`src/laberampel_research/vad_silero.py` is a line-by-line behavioral port of
`VadSilero.kt` + `AudioUtils.kt` from `com.github.gkonovalov.android-vad:silero:2.0.6` — the
*exact* dependency and version this project's app uses (see `app/build.gradle.kts`), not a
generic Silero VAD wrapper. It reproduces implementation details that a clean-room VAD would not,
because the point is to test what the app actually does, not "Silero VAD in general":

- int16→float32 normalization by `/ 32767.0` (not the more common `/ 32768.0`)
- the exact hang-time/hysteresis state machine in `isContinuousSpeech`, including its handling of
  a silence frame arriving mid-hangover
- the same fixed frame sizes, sample rates, and per-`Mode` confidence thresholds

The model file itself (`models/silero_vad.onnx`) is extracted byte-for-byte from that same Android
dependency, not re-downloaded from upstream Silero — see `models/PROVENANCE.md` for exact
checksums and how to reproduce the extraction. The Python `onnxruntime` version is pinned to match
the on-device `onnxruntime-android` version for the same reason (see `requirements.txt`).

This matters for the reproducibility standard a later technical report needs: every number this
harness produces should be traceable to a specific model file (checksummed), a specific runtime
version (pinned), and a specific piece of ported logic (cited against the Kotlin source it mirrors).

## Setup

Needs Python 3.10 or 3.11 — `onnxruntime==1.16.3` has no Python 3.12 wheel, and `numpy` must stay
below 2.0 (a newer numpy's C-API break segfaults ONNX Runtime 1.16.3's `session.run`; both
constraints are pinned in `requirements.txt`).

```bash
python3.11 -m pip install --user -r requirements.txt
PYTHONPATH=src python3.11 -m pytest tests/ -v
```

## Status

- [x] Python VAD harness runs the exact bundled model, with sanity/determinism tests passing.
- [ ] **Not yet done**: true cross-platform parity verification — running the same fixed synthetic
      input through the real on-device (Kotlin) `VadSilero` and confirming identical output,
      frame-for-frame. Currently only *believed* equivalent by careful source-reading; an
      instrumented Android test emitting reference values would close this gap and is worth doing
      before quoting any benchmark numbers in a report.
- [x] Labeled multi-speaker test data — small AMI Corpus pilot pulled (3 meetings, 2 mic
      conditions each, CC BY 4.0, ~300MB, not committed to git). See `data/ami/PROVENANCE.md` for
      exact sourcing/checksums and `scripts/fetch_ami_pilot.sh` to re-fetch it. VoxConverse and
      CHiME-6 were considered too (licensing checked, both usable) but not pulled yet; self-
      recorded pilot sessions still need this project's own consent process, separate from AMI's.
- [ ] Convert AMI's NXT-XML segment annotations (`data/ami/annotations/extracted/segments/`) into
      a simpler timestamp format (RTTM or similar) usable by a scoring script — not done yet, the
      raw ground truth is downloaded but not yet parsed into anything the harness can score
      against.
- [ ] DER (Diarization Error Rate) / aggregate-proportion-error scoring script — not started; this
      harness only exercises the VAD stage so far, not full diarization (no embedding/clustering
      model chosen yet, see `DEVELOPMENT_PLAN.md` §3.1). Running the VAD port against the AMI
      pilot audio and comparing to the segment ground truth (once converted) is the next concrete
      step.
