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
git history before this rebuild. A bare-minimum instrumented UI test suite (§10.1) and a real
launcher icon (§10.3, replacing the unedited Android Studio template) were also added the same
day.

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

**App launcher icon** (new, 2026-09-04, §10.3) — a real design replacing the unedited Android
Studio template (green grid background, robot silhouette): a white speech bubble holding three
stacked dots in the app's own `speaker_1`/`speaker_2`/`speaker_3` colors, tapering
largest-to-smallest. A proper adaptive icon (background/foreground/monochrome layers), with the
legacy raster fallback icons deleted as genuinely dead weight given `minSdk 29`.

Unit tests (JVM, no device): 14 tests across `SegmentAccumulator`, `OnlineClusterer`, and
`SpeakerTimeAggregator`, all passing. Instrumented tests (on-device): `VadSileroParityTest`
(VAD output parity), `PrivacyStorageAuditTest` — runs the real VAD→embedding→clustering→
aggregation pipeline over a bundled speech fixture and asserts no file in any of the app's private
storage directories is created or grows — and, new 2026-09-04, **`MainActivityUiTest`** — bare-
minimum Espresso coverage of the static screen (core controls displayed, speaker-count stepper,
settings dialog open/Cancel) with Espresso's accessibility scanner enabled on every test, so a
touch-target or missing-`contentDescription` regression fails the build automatically. All 5
instrumented tests pass on the emulator; `VadSileroParityTest`/`PrivacyStorageAuditTest` were
previously confirmed on the owner's physical Pixel 10 Pro too (not re-run there this pass).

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
- **Automated UI tests are bare-minimum only** (owner's explicit instruction) — `MainActivityUiTest`
  covers the static screen and the accessibility scanner, but never starts a real session, so
  rotation-survival, the foreground-service notification, and live status updates are still only
  checked by hand. See `DEVELOPMENT_PLAN.md` §10.1 for the rest of the list.
- **New launcher icon not re-verified on the physical Pixel 10 Pro** (it wasn't connected at the
  time; confirmed visually on the emulator instead), and the monochrome/themed-icon variant
  wasn't checked with a live "themed icons" toggle on either device. See `DEVELOPMENT_PLAN.md`
  §10.3. A 512×512 PNG for the Play Store listing itself also isn't produced yet.

## Suggested next steps

0. The rest of automated UI testing (§10.1) — a bare minimum landed 2026-09-04
   (`MainActivityUiTest` + accessibility scanner); a real-session test, rotation-survival, and a
   Paparazzi screenshot matrix are still open, in roughly that order of value.
1. Battery/thermal profiling across a full real session (the one remaining Phase 4 exit-criterion
   gap).
2. A labeled multi-speaker WAV fixture + expected-output regression test, to make future
   clustering/threshold changes safely comparable against a baseline instead of "it felt better"
   (per `DEVELOPMENT_PLAN.md` §6's original intent, only partially delivered so far).
3. Editable speaker labels (§11.1) — small, no privacy implications, ready to build whenever.
4. Revisit the AGP/Kotlin version bump and APK size mitigation together — both were deferred for
   related reasons.
5. The locale mix (§10.2) — owner said just before the store listing, not now.
6. When actually approaching publication: generate the real release keystore (owner explicitly
   deferred this, see `app/keystore.properties.example`), then the Play Console/store-listing work.
7. Cross-session speaker re-identification (§11.2) — flagged, needs an explicit privacy-policy
   decision from the owner before any implementation, not a ready-to-build ticket.
6. **New 2026-09-04, not started**: editable speaker labels, and — flagged, not scoped, needs an
   explicit privacy-policy decision from the owner first — persisting named speaker embeddings
   across sessions. See `DEVELOPMENT_PLAN.md` §11; the second item genuinely conflicts with the
   app's current "nothing survives closing the app" privacy guarantee (§5, §9 decision 3) and
   shouldn't be built without revisiting that decision explicitly.
