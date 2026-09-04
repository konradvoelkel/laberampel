# Laberampel — Project Status

_Last reviewed: 2026-09-04. This file documents where the project actually stands, based on the
code in this repository — not on what's planned or discussed elsewhere. See `DEVELOPMENT_PLAN.md`
for the full roadmap, architecture, and decisions log; this file is the current-state snapshot._

## Bottom line

Phases 0–2 are done and on-device verified, including a real multi-person live test session on
the owner's physical device (2026-09-04, reported successful). Phase 3 (aggregation + UI), a
first pass of Phase 4 (privacy hardening), and a first pass of Phase 5 (settings, accessibility,
release-signing scaffolding) are now also done — see `DEVELOPMENT_PLAN.md` §4 for full detail on
each, including exactly what's still open.

## What exists in the app

`app/src/main/java/com/example/laberampel/`:

- **`AudioCaptureService`** — foreground service, continuous 16kHz capture, Silero VAD gate
  (parity-confirmed against the Python port, 625/625 frames exact match, re-verified on physical
  hardware 2026-09-04 — see `research/README.md` "Cross-platform parity"). Speech frames feed
  `SegmentAccumulator` → `TitaNetEmbedder` → `OnlineClusterer` → `SpeakerTimeAggregator`, exposing
  both `isSpeechDetected` and `speakerDurationsMs` as `StateFlow`s.
- **`SegmentAccumulator`**, **`OnlineClusterer`**, **`TitaNetEmbedder`**, **`SpeakerTimeAggregator`**
  — the segmentation/embedding/clustering/aggregation pipeline, unchanged since Phase 2 (see prior
  status notes in git history for what each does).
- **`MainActivity`** — speaker-count stepper (default 3), start/stop, live speech/silence status,
  and now (Phase 3, 2026-09-04): proportional colored bars per speaker with duration + percentage
  labels, an empty-state placeholder when nobody's spoken yet, a "speaker cap reached" hint once
  the found-speaker count hits what the user was asked for, and a frozen "Session summary" view
  after stop instead of the list being cleared. A persistent in-app privacy note is always visible.
  Fairness-indicator styling decision: per-speaker distinguishing colors, not a literal
  red/yellow/green traffic light — see `DEVELOPMENT_PLAN.md` §9 decision 5. Now (Phase 5,
  2026-09-04) also has a Settings dialog for VAD sensitivity and the clustering similarity
  threshold, and a fixed accessibility bug (the record/stop button's `contentDescription` was
  static, so TalkBack always announced "record" even while the button read "Stop").
- **`AppSettings`** (new, Phase 5) — SharedPreferences-backed VAD mode + clustering threshold,
  read once at session start and passed to `AudioCaptureService` via intent extras.

Unit tests (JVM, no device): 14 tests across `SegmentAccumulator`, `OnlineClusterer`, and
`SpeakerTimeAggregator`, all passing. Instrumented tests (on-device): `VadSileroParityTest`
(VAD output parity) and, new 2026-09-04, **`PrivacyStorageAuditTest`** — runs the real
VAD→embedding→clustering→aggregation pipeline over a bundled speech fixture and asserts no file
in any of the app's private storage directories is created or grows. Both pass on the owner's
physical Pixel 10 Pro.

## What's NOT yet verified

- **Battery/thermal profiling** across a full (~45 min) session — not run yet, needs real
  profiling tooling attached during a long live session. Tracked in `DEVELOPMENT_PLAN.md` §4
  Phase 4.
- **Output-accuracy regression testing on-device** — `PrivacyStorageAuditTest` confirms the
  pipeline runs and touches no disk, but doesn't assert the resulting speaker assignments match a
  hand-labeled expected output. That would need a labeled multi-speaker WAV fixture and tolerance
  thresholds, not yet built. The only true output-accuracy on-device regression test remains
  `VadSileroParityTest`, and it's VAD-only.
- **APK size mitigation** — debug APK is ~207MB (two full ONNX Runtime copies — see
  `app/THIRD_PARTY_PROVENANCE.md` "Known cost"). Splits/App Bundle remain deferred to Phase 5.
- **x86 (32-bit) has no embedding extraction** — deliberately not vendored for that one ABI (see
  `app/THIRD_PARTY_PROVENANCE.md`); VAD and everything else still works there.
- **AGP/Kotlin/compileSdk version bump** — still pinned to AGP 8.3.0 / Kotlin 1.9.0 / compileSdk 34
  (March 2024), deferred since Phase 0.
- **A friend/family test session beyond the owner's own test** — Phase 3's stated exit criterion
  is technically met by the owner's 2026-09-04 test, but an independent tester hasn't tried it yet.
- **No release keystore exists yet** — `app/build.gradle.kts` is wired to use one if
  `app/keystore.properties` is present (see `app/keystore.properties.example`), but none has been
  generated. Deliberately deferred, owner's choice — see `DEVELOPMENT_PLAN.md` §4 Phase 5.
- **Store listing** (screenshots, privacy policy hosting, Play Console setup) — entirely
  unstarted; needs the owner's own Play Console access.
- **Phase 5 settings dialog not yet visually confirmed by the owner** — the Phase 5 build is
  installed on the physical Pixel 10 Pro and launches with no crashes in logcat (confirmed), but
  the phone was locked at verification time, so the actual settings-dialog open/Save/Cancel/Reset
  flow and the TalkBack label fix haven't been visually confirmed yet — automated instrumented UI
  tests (§10.1 below) would remove this manual-check dependency going forward.

## Suggested next steps

0. **New 2026-09-04**: automated UI testing (currently zero) and a critical design review (owner
   feedback: current UI isn't good, e.g. a real settings-button overlap bug) — see
   `DEVELOPMENT_PLAN.md` §10 for the full backlog. Not started, todo-list only per explicit
   instruction. Partly sourced from `HOW-TO-ANDROID-ONNX.md` (project root, **untracked** —
   owner-provided reference doc; worth deciding whether to commit it or keep it local-only).
1. Visually confirm the Phase 5 settings dialog and TalkBack fix on the unlocked device (the one
   check that didn't finish this session — see above).
2. Battery/thermal profiling across a full real session (the one remaining Phase 4 exit-criterion
   gap).
3. A labeled multi-speaker WAV fixture + expected-output regression test, to make future
   clustering/threshold changes safely comparable against a baseline instead of "it felt better"
   (per `DEVELOPMENT_PLAN.md` §6's original intent, only partially delivered so far).
4. Revisit the AGP/Kotlin version bump and APK size mitigation together — both were deferred for
   related reasons.
5. When actually approaching publication: generate the real release keystore (owner explicitly
   deferred this, see `app/keystore.properties.example`), then the Play Console/store-listing work.
