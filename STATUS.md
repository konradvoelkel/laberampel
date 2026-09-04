# Laberampel — Project Status

_Last reviewed: 2026-09-04. This file documents where the project actually stands, based on the
code in this repository — not on what's planned or discussed elsewhere. See `DEVELOPMENT_PLAN.md`
for the full roadmap, architecture, and decisions log; this file is the current-state snapshot._

## Bottom line

Phases 0–1 are done and on-device verified. Phase 2's offline research (`research/`) is done —
a diarization approach was measured, chosen, and documented (candidate C: Silero VAD + TitaNet-
small embeddings + online clustering, DER ~0.29–0.59 across the AMI pilot depending on mic
condition). That approach has now been **ported into the Android app** and verified on-device
(installs, launches, model loads, no crashes across a full session start/stop cycle) — see
`DEVELOPMENT_PLAN.md` §4 Phase 2 for the plan this followed and what's still open.

## What exists in the app

`app/src/main/java/com/example/laberampel/`:

- **`AudioCaptureService`** — foreground service, continuous 16kHz capture, Silero VAD gate
  (parity-confirmed against the Python port, 625/625 frames exact match — see `research/README.md`
  "Cross-platform parity"). Speech frames feed `SegmentAccumulator` → `TitaNetEmbedder` →
  `OnlineClusterer` → `SpeakerTimeAggregator`, exposing both `isSpeechDetected` and
  `speakerDurationsMs` as `StateFlow`s.
- **`SegmentAccumulator`** — streaming chunking (new code, a streaming reformulation of
  `research/`'s batch `split_into_chunks`, not a direct port — see its class doc).
- **`OnlineClusterer`** — direct Kotlin port of `research/src/laberampel_research/clustering.py`.
- **`TitaNetEmbedder`** — wraps a vendored copy of sherpa-onnx's Kotlin/JNI API
  (`com.k2fsa.sherpa.onnx.*`, see `app/THIRD_PARTY_PROVENANCE.md`) for the TitaNet-small model.
- **`SpeakerTimeAggregator`** — in-memory per-speaker running durations.
- **`MainActivity`** — speaker-count stepper (default 3, per the revised decision in
  `DEVELOPMENT_PLAN.md` §9), start/stop, live speech/silence status, a basic (unstyled) live list
  of per-speaker durations.

Unit tests (JVM, no device) cover `SegmentAccumulator`, `OnlineClusterer`, and
`SpeakerTimeAggregator` — 14 tests, all passing. `VadSileroParityTest` (instrumented) still
covers VAD parity; no equivalent parity test was needed for the embedding extractor since it
reuses sherpa-onnx's own validated code rather than a hand-rolled reimplementation.

## What's NOT yet verified

- **Real multi-speaker accuracy on-device** — the on-device smoke test confirmed the pipeline
  runs without crashing and the model loads correctly, but no live multi-person audio was fed
  through it (same limitation as Phase 1's VAD-only verification: the test emulator has no real
  microphone input). Needs an actual multi-person test session.
- **The zero-disk-writes privacy audit** — asserted by design (nothing new since Phase 1's
  version of this note), not yet backed by an automated check. Tracked as Phase 4 work.
- **APK size mitigation** — debug APK is now ~207MB (two full ONNX Runtime copies: the Java
  `onnxruntime-android` dependency used by Silero VAD, and sherpa-onnx's own statically-linked
  copy used by the embedding extractor — see `app/THIRD_PARTY_PROVENANCE.md` "Known cost").
  Splits/App Bundle remain explicitly deferred to Phase 5.
- **x86 (32-bit) has no embedding extraction** — deliberately not vendored for that one ABI (see
  `app/THIRD_PARTY_PROVENANCE.md`); VAD and everything else still works there.

## Suggested next steps

1. A real multi-person test session (Phase 2's actual accuracy validation, not yet done here).
2. Phase 3 UI polish (bars/percentages, session summary, the literal Lärmampel traffic-light
   visual) — deliberately deferred, see `DEVELOPMENT_PLAN.md` §4 Phase 2 plan's UI-scope decision.
3. Phase 4: the automated privacy audit, plus instrumented tests feeding fixed WAV fixtures
   through the full pipeline (not just VAD).
4. Revisit the AGP/Kotlin/compileSdk version bump (still deferred since Phase 0) and APK size
   mitigation together, since both were deferred for related reasons and a version bump might
   also affect what's possible for splits/App Bundle config.
