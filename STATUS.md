# Laberampel — Project Status

_Last reviewed: 2026-09-04. This file documents where the project actually stands, based on the
code in this repository — not on what's planned or discussed elsewhere. See `DEVELOPMENT_PLAN.md`
for the full roadmap, architecture, and decisions log; this file is the current-state snapshot._

## Bottom line

Phases 0–2 are done and on-device verified, including a real multi-person live test session on
the owner's physical device (2026-09-04, reported successful). Phase 3 (aggregation + UI), a
first pass of Phase 4 (privacy hardening), and a first pass of Phase 5 (settings, accessibility,
release-signing scaffolding) are now also done — see `DEVELOPMENT_PLAN.md` §4 for full detail on
each, including exactly what's still open. The UI has since been rebuilt around idiomatic
Material 3 components (§10.2 below, also 2026-09-04) — the "settings, accessibility" work above
still stands functionally, but its *visuals* are now the redesigned ones, not what's described in
git history before this rebuild.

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
  proportional per-speaker cards with duration + percentage, an empty-state placeholder when
  nobody's spoken yet, a "speaker cap reached" hint once the found-speaker count hits what the
  user was asked for, and a frozen "Session summary" view after stop instead of the list being
  cleared. A persistent in-app privacy note is always visible. Fairness-indicator styling
  decision: per-speaker distinguishing colors, not a literal red/yellow/green traffic light — see
  `DEVELOPMENT_PLAN.md` §9 decision 5. Also has a Settings dialog for VAD sensitivity and the
  clustering similarity threshold, and a fixed accessibility bug (the record/stop button's
  `contentDescription` was static, so TalkBack always announced "record" even while the button
  read "Stop"). **Rebuilt around idiomatic Material 3 components 2026-09-04** (§10.2 below): a
  `MaterialToolbar` top app bar (settings moved there from a floating button that used to overlap
  the speaker-count row — that bug is now structurally impossible, not just patched), an
  `ExtendedFloatingActionButton` for record/stop, `MaterialCardView` + `LinearProgressIndicator`
  per speaker row, `MaterialAlertDialogBuilder` + a real `Slider` for settings, and M3 outlined
  icon buttons for the stepper. Verified on-device end-to-end (screenshots sent to the owner):
  launch → live session with real multi-speaker data → stop → session summary → settings dialog —
  no crashes throughout.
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
- **Locale mix** (`strings.xml` has one untranslated German string, "Losi los," next to English
  everywhere else) — explicitly deferred by the owner to just before the store listing, not fixed.
  See `DEVELOPMENT_PLAN.md` §10.2.
- **Automated UI tests** — still zero (§10.1 below). TalkBack/accessibility-scanner and
  rotation-survival behavior have only been checked by hand, not by a regression-proof test.

## Suggested next steps

0. **Automated UI testing** (§10.1 in `DEVELOPMENT_PLAN.md`) — now the natural next step: the
   Material 3 redesign (§10.2) it was explicitly sequenced after is done. Espresso smoke tests →
   accessibility scanner → rotation-survival test → Paparazzi screenshot matrix, in that order.
1. Battery/thermal profiling across a full real session (the one remaining Phase 4 exit-criterion
   gap).
2. A labeled multi-speaker WAV fixture + expected-output regression test, to make future
   clustering/threshold changes safely comparable against a baseline instead of "it felt better"
   (per `DEVELOPMENT_PLAN.md` §6's original intent, only partially delivered so far).
3. Revisit the AGP/Kotlin version bump and APK size mitigation together — both were deferred for
   related reasons.
4. The locale mix (§10.2) — owner said just before the store listing, not now.
5. When actually approaching publication: generate the real release keystore (owner explicitly
   deferred this, see `app/keystore.properties.example`), then the Play Console/store-listing work.
6. **New 2026-09-04, not started**: editable speaker labels, and — flagged, not scoped, needs an
   explicit privacy-policy decision from the owner first — persisting named speaker embeddings
   across sessions. See `DEVELOPMENT_PLAN.md` §11; the second item genuinely conflicts with the
   app's current "nothing survives closing the app" privacy guarantee (§5, §9 decision 3) and
   shouldn't be built without revisiting that decision explicitly.
