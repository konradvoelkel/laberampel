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
Material 3 components (§10.2, also 2026-09-04) — the "settings, accessibility" work above still
stands functionally, but its *visuals* are now the redesigned ones, not what's described in git
history before this rebuild. A real launcher icon (§10.3, replacing the unedited Android Studio
template) was also added the same day. Also 2026-09-04: the long-deferred AGP/Kotlin/Gradle
version bump (AGP 9.3.0, Kotlin 2.4.10, Gradle 9.7.1, compileSdk 37/targetSdk 36) is done — see
§12 — which surfaced a genuinely serious finding (the vendored ONNX Runtime/sherpa-onnx native
libraries failing a real 16KB-page-size compatibility check on the physical device, a current
Google Play submission requirement) that was then **fixed the same day** (§13): `onnxruntime-android`
bumped to 1.28.0, chosen empirically over the newer 1.29.0 after that version turned out to
introduce its own real regression (a Microsoft telemetry SDK writing a log file to the cache dir,
caught by `PrivacyStorageAuditTest`). Editable speaker labels (§11.1) were also added the same
day, then fixed again per owner feedback after testing: names no longer get wiped on a Stop →
Start cycle.

**Later the same day, a second wave of work** closed out the "suggested next steps" list this file
used to end with: the rest of automated UI/screenshot testing (§10.1), a labeled diarization-
accuracy regression test against real AMI meeting audio (§6), the `strings.xml` locale-mix fix
(§10.2), and — after a design discussion with the owner, not a silent build — cross-session
speaker re-identification (§11.2). Battery/thermal profiling and the release keystore/Play Console
work were deliberately held back at the owner's request; ready-to-run prep for both is in
`DEVELOPMENT_PLAN.md` §14. See that file's §10.1/§11.2/§14 for full detail — this section is a
summary, not the record.

## What exists in the app

`app/src/main/java/com/example/laberampel/`:

- **`AudioCaptureService`** — foreground service, continuous 16kHz capture, Silero VAD gate
  (parity-confirmed against the Python port, 625/625 frames exact match, re-verified on physical
  hardware 2026-09-04 — see `research/README.md` "Cross-platform parity"). Speech frames feed
  `SegmentAccumulator` → `TitaNetEmbedder` → `OnlineClusterer` → `SpeakerTimeAggregator`, exposing
  both `isSpeechDetected` and `speakerDurationsMs` as `StateFlow`s.
- **`SegmentAccumulator`**, **`OnlineClusterer`**, **`TitaNetEmbedder`**, **`SpeakerTimeAggregator`**
  — the segmentation/embedding/clustering/aggregation pipeline, unchanged since Phase 2 except
  `OnlineClusterer`, which gained `seed()`/`currentCentroids()` 2026-09-04 (`DEVELOPMENT_PLAN.md`
  §11.2) so a session can start with pre-populated slots for remembered speakers instead of always
  cold-starting — the core `assign()` clustering logic itself is unchanged.
- **`SpeakerProfileStore`** (new, 2026-09-04, §11.2) — the one deliberate, opt-in exception to
  "nothing survives closing the app": on-device, `EncryptedFile`-encrypted (Keystore-backed AES256-
  GCM), capped at 8 profiles, 5-day rolling retention swept once per launch. Nothing in the
  ordinary pipeline calls it; it's only ever written to via `MainActivity`'s explicit "Remember
  this speaker" + consent-dialog flow.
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
  no crashes throughout. **Cross-session remember/forget (new, 2026-09-04, §11.2)**: the
  rename-speaker dialog gained a fingerprint-icon button ("Remember this speaker" / "Forget this
  speaker" depending on state), leading to a consent dialog before any save; Settings gained a
  "Remembered speakers" count and a "Wipe remembered speakers" control. `onSaveInstanceState`/
  `restoreInstanceState` also added 2026-09-04 (§10.1) — fixes a real bug rotation testing found:
  the speaker count, speaker names, and frozen session summary all used to silently reset on any
  config-change recreation.
- **`AppSettings`** (new, Phase 5) — SharedPreferences-backed VAD mode + clustering threshold,
  read once at session start and passed to `AudioCaptureService` via intent extras.
- **Editable speaker labels** (new, 2026-09-04, §11.1; fixed same day per owner feedback) — tap
  any speaker card to rename it via a `MaterialAlertDialogBuilder` + `TextInputLayout` dialog,
  with a "Clear name" option to revert to the default "Speaker N". Works in both the live view and
  the frozen session summary. Names (`MainActivity.speakerNames`) are in-memory and, after owner
  testing surfaced this as surprising, now persist across a Stop → Start cycle within the same
  app-open lifetime — only `lastKnownDurations` resets on a new session, not the names. Still lost
  on a full app restart (nothing written to disk). A name is attached to a slot index, which
  `OnlineClusterer` cold-starts every session — a heuristic, not a guaranteed identity match if
  the speaking order changes between restarts; true cross-session re-identification is the
  separate, deliberately-deferred §11.2.

**App launcher icon** (new, 2026-09-04, §10.3) — a real design replacing the unedited Android
Studio template (green grid background, robot silhouette): a white speech bubble holding three
stacked dots in the app's own `speaker_1`/`speaker_2`/`speaker_3` colors, tapering
largest-to-smallest. A proper adaptive icon (background/foreground/monochrome layers), with the
legacy raster fallback icons deleted as genuinely dead weight given `minSdk 29`.

**Build tooling** (bumped 2026-09-04, §12) — AGP 9.3.0, Kotlin 2.4.10 (built-in-Kotlin, no
separate Kotlin Gradle plugin), Gradle 9.7.1, compileSdk 37/targetSdk 36, Java/Kotlin target 21.
Also: `packaging.jniLibs.useLegacyPackaging = false` (native libs uncompressed/`mmap`-able), which
alone dropped the debug APK from ~207MB to 172MB; `bundleRelease` now produces a working 88MB
`.aab`, from which a real `arm64-v8a` device would download roughly 39MB of native libraries via
Play's Dynamic Delivery instead of the ~122MB all four bundled ABIs total.

**16KB page-size compatibility** (fixed 2026-09-04, §13) — `onnxruntime-android` bumped from
1.16.3 (4KB-aligned, confirmed via `readelf`) to **1.28.0**, chosen empirically over the newer
1.29.0: 1.29.0 is also 16KB-aligned but bundles Microsoft's `cpp_client_telemetry` SDK, which
writes a `mat-debug-<pid>.log` file to the app's cache dir on init — a real regression caught by
`PrivacyStorageAuditTest`, confirmed on the physical device that the public `setTelemetry(false)`
API does *not* prevent it. 1.28.0 is 16KB-aligned and predates that telemetry integration
entirely. sherpa-onnx's own `libsherpa-onnx-jni.so` (still v1.13.7) was directly confirmed already
16KB-aligned — no change needed there. Verified on the physical Pixel 10 Pro with a `pm
clear`-fresh install: all three native libraries 16KB-aligned in the actually-installed APK, a
real live session starts and stops cleanly with zero new files anywhere in app data.

Unit tests (JVM, no device): 25 tests — `SegmentAccumulator`/`SpeakerTimeAggregator` (8, unchanged),
`OnlineClusterer` (10, up from 6 — 2026-09-04 added coverage for `seed()`/`currentCentroids()`,
§11.2), and new 2026-09-04 `ScreenshotLightTest`/`ScreenshotDarkTest` (6, Paparazzi screenshot
matrix, §10.1) — all passing, including `verifyPaparazziDebug`. Instrumented tests (on-device): 14
total — `VadSileroParityTest` (VAD output parity), `PrivacyStorageAuditTest` (full pipeline vs. a
bundled fixture, asserts zero new/growing files), `MainActivityUiTest` (3, static-screen Espresso
coverage + accessibility scanner), and new 2026-09-04: `MainActivitySessionTest` (2 — a real-session
start/stop test and the rotation-survival regression test, §10.1), `DiarizationAccuracyTest` (1 —
scores the real pipeline's output against real AMI meeting audio, §6), and `SpeakerProfileStoreTest`
(6 — encryption/cap/retention/wipe coverage for §11.2). All 14 pass on the emulator (API 36);
`VadSileroParityTest`/`PrivacyStorageAuditTest` were previously confirmed on the owner's physical
Pixel 10 Pro too (not re-run there this pass, nor were the new ones).

## What's NOT yet verified

- **Battery/thermal profiling** across a full (~45 min) session — deliberately held back this pass
  at the owner's request (not a gap that was missed); a ready-to-run procedure is now in
  `DEVELOPMENT_PLAN.md` §14.1.
- **x86 (32-bit) has no embedding extraction** — deliberately not vendored for that one ABI (see
  `app/THIRD_PARTY_PROVENANCE.md`); VAD and everything else still works there.
- **A friend/family test session beyond the owner's own test** — Phase 3's stated exit criterion
  is technically met by the owner's 2026-09-04 test, but an independent tester hasn't tried it yet.
- **No release keystore exists yet** — deliberately held back this pass at the owner's request (a
  scaffold exists, see `app/keystore.properties.example`; a Play Store checklist and a draft
  `PRIVACY_POLICY.md` are ready for whenever this is picked up, `DEVELOPMENT_PLAN.md` §14.2).
- **Store listing** (screenshots, privacy policy hosting, Play Console setup) — entirely
  unstarted; needs the owner's own Play Console access. `PRIVACY_POLICY.md` is a draft starting
  point, not yet reviewed or hosted anywhere.
- **The on-device remember/forget tap-through for §11.2** — the owner's own quick check on the
  physical device already caught one real bug (Settings' "Wipe remembered speakers" left the old
  name showing, "looks like wiping didn't work" — fixed same day, see `DEVELOPMENT_PLAN.md` §11.2's
  "Real bug found" note), but the full interactive flow still hasn't been systematically verified:
  tap a card, rename it, tap "Remember this speaker", confirm the consent dialog, confirm the
  name/button state survives a Stop → Start cycle, a full app restart correctly re-recognizes the
  same voice, and forget/wipe both correctly revert the name (just-fixed, worth double-checking).
  Same "emulator has no mic" limitation §11.1's own rename-dialog interaction already had.
- **Launcher icon's monochrome/themed variant** — the regular icon is confirmed on both the
  emulator and the physical Pixel 10 Pro (rounded-square mask there, showing even more of the
  bubble than the emulator's circular mask), but the monochrome variant wasn't checked with a
  live "themed icons" toggle on either device. See `DEVELOPMENT_PLAN.md` §10.3. A 512×512 PNG for
  the Play Store listing itself also isn't produced yet.

**Alpha-launch prep pass, 2026-09-04**: with the physical device unavailable until evening, most
of the Play Store prep that doesn't need it got done — see `DEVELOPMENT_PLAN.md` §14.2 for the
full writeup. New: `store_listing/LISTING.md` (listing text, draft content-rating/data-safety
answers), `store_listing/screenshots/` (4 real emulator screenshots), `store_listing/assets/`
(the 512×512 hi-res icon — composited from the actual launcher icon layers, closing the §10.3 gap
below — and a first-pass feature graphic), and `PRIVACY_POLICY.md`'s text published as a designed
page (link in §14.2 — currently private, needs sharing or a permanent host). **Blocked, not
skipped**: the release keystore (an attempt to generate it was refused by the harness's own
permission classifier, not a choice made here — needs the owner to run the documented `keytool`
command or explicitly authorize it), and creating the Google Play Developer account itself (a real
account + fee, squarely the owner's own action).

**Pre-publication audit + licensing, 2026-09-04**: prompted by the nearer-term goal of sharing the
APK with friends via a public repository. Full audit (all 32 commits scanned for secrets, vendored-
model licensing re-checked) came back clean — see `DEVELOPMENT_PLAN.md` §15 for the two real gaps
found and fixed (CI missing a fetch-deps step; the AMI test fixture's attribution not living next
to the binary). Owner chose **MIT** for the project's own license (`LICENSE`, repo root) and asked
for an in-app **"Open source licenses" screen** — both done: Settings → "Open source licenses" now
shows every vendored component's notice and full license text, verified rendering correctly
on-device (a real edge-to-edge/toolbar-title bug was found and fixed while checking this).

**Repository has a real remote now, first alpha release published, 2026-09-04**: pushed to
`https://github.com/konradvoelkel/laberampel` (`main` branch) and released as `v0.1.0-alpha` (debug
APK attached, no release keystore needed for sideloading). **Still private, by the owner's explicit
choice** — an initial assumption that it was public turned out to be wrong (`git ls-remote`
succeeding used locally-authenticated credentials, not proof of anonymous access; `gh api` confirmed
private) — so nothing here is actually reachable by friends yet without the owner adding them as
collaborators or later making it public. See `DEVELOPMENT_PLAN.md` §16. This push also produced
**First real mixed-use feedback, 2026-09-04**: worked well with the owner's wife (2 people), but
two voices got conflated with an office colleague, and a noise/echo got tracked as a phantom
"speaker" that then just sat in the list unused. Root-caused (not guessed) via a real re-run of the
AMI benchmark — see `DEVELOPMENT_PLAN.md` §17, including a hypothesis (raise the minimum segment
length) that was tested and disproven before being ruled out, not just assumed wrong. Fixed:
`MainActivity` now hides any speaker slot with under 2 seconds of accumulated speech from the
display, which directly addresses the "still showed up" complaint. The conflation issue has an
existing lever (Settings → "Speaker clustering threshold") pointed out to the owner, not a code
fix — real trade-off, not a free one.

this project's actual first CI run ever (the workflow existed since Phase 0 but had no remote to
trigger on until now), which found and fixed two real, previously-latent bugs in `android-ci.yml`
(`sdkmanager` not on `PATH`; the wrong package name for compileSdk 37).

## Suggested next steps

1. **Re-check the phantom-speaker display fix and the clustering-threshold trade-off** live with
   the same colleague/wife setup that surfaced them (§17) — fixed and unit/instrumented-tested, not
   yet re-confirmed in the exact real situation that found the bug. Now installed on the owner's
   physical device.
2. **Make the repo public, or add specific friends as collaborators** — it's still private (owner's
   explicit choice, 2026-09-04); either move actually gets `v0.1.0-alpha` in front of anyone besides
   the owner. Neither was done as part of this pass.
3. **Generate the release keystore** — either the owner runs the command in
   `app/keystore.properties.example`, or explicitly authorizes it being run on their behalf
   (`DEVELOPMENT_PLAN.md` §14.2). Not needed for friend-sharing a debug APK (already done, §16),
   only for Play Store distribution.
4. The live multi-speaker screenshot for the store listing, the on-device remember/forget flow +
   rename-dialog interaction check (§11.1/§11.2) — the physical device is available now, just not
   done yet — and, separately, a Google Play Developer account, sharing/hosting
   `PRIVACY_POLICY.md` properly, and the actual Play Console submission (tester list for Closed
   testing, content rating, data safety form).
5. A friend/family test session beyond the owner's own test (Phase 3's exit criterion is
   technically met, and a real 3-person mixed session already happened, §17 — but nobody's
   independently installed it themselves yet, which still needs #2 above).
6. Battery/thermal profiling across a full real session (`DEVELOPMENT_PLAN.md` §14.1 has the
   procedure ready) — the one remaining Phase 4 exit-criterion gap, held back this pass at the
   owner's request.
7. Launcher icon's monochrome/themed-icon variant hasn't been checked with a live "themed icons"
   toggle on either device (the 512×512 Play Store PNG itself is now done, see above).
