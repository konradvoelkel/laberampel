# Laberampel — Project Status

_Last reviewed: 2026-11-22 (§65: **the browser app's eight keyboard and screen-reader faults are
fixed** and live on `laberampel.de/app/` since 13:26 UTC, verified in Chrome with key presses, not
with a screen reader. §64: **the speaker model was repinned** -- upstream re-uploaded it under the
same name on 2026-11-19, which turned CI red; the two files differ in one header string, the
weights are byte-identical and the embeddings bit-identical. §63: the site and the browser app
checked against Google's Modern Web Guidance, 24 deviations listed, none fixed. §61.5: the privacy policy now says that the APK contains
onnxruntime's telemetry SDK, switched off, and why it cannot run -- approved by the owner and
live on `/privacy`; the matching licence notices wait for 0.1.6. §61.4: **0.1.5 published** -- `/download/` serves the signed APKs,
tagged `v0.1.5`, the arm64 file driven on the Pixel and the x86_64 one on the emulator before the
deploy, checksums verified live, tree moved to versionCode 8 / 0.1.6. §61: **sherpa-onnx 1.13.7 -> 2.0.1**, which takes the GPL-licensed
espeak-ng out of the vendored library; on the Pixel, arm64, 28 of 28 embeddings and both accuracy
tests' numbers are identical between the two versions, the emulator and the research and browser
suites are green, the fetch script now checksums each library so a bump cannot silently keep the
old one. §60: a look at sherpa-onnx 2.0.1 -- the sources this app binds to are
byte-identical to 1.13.7's, 16 of 16 embeddings byte-identical in Python, 46 instrumented green on
the emulator with the libraries swapped in, and **a reason to do it: 1.13.7's library contains
GPL-licensed espeak-ng, which upstream removed in 2.0.0**; nothing changed for it yet. §59:
**onnxruntime 1.28.0 -> 1.32.0** by the owner's decision, 479 -> 479 pinned components with one
replaced, everything green on the emulator including the privacy audit alone on a fresh install;
the research pin moved with it, and **the Linux wheel's telemetry is live** -- without the switch
it left a device identifier and an upload queue in an empty HOME -- so the harness now sets the
switch on import, with tests and a negative control; CI green on §57/§58, API 34 included. §58: onnxruntime's telemetry tested instead of avoided -- on 1.29.0 the
widened privacy audit goes red as shipped and green with either of two switches alone, 1.31.1 with
both passes everything on the emulator; the audit now walks the whole data directory and scans for
foreign databases, a provider allowlist and an environment switch are in the tree with their
negative controls, **the pin itself stays at 1.28.0 for the owner to decide**; three side
findings: §13's `mat-debug` grep no longer detects the SDK, 1.31.1/1.32.0 cannot start their
telemetry on Android through a packaging defect, and the audit was red or green by timing on a
fresh install. §57: a dependency survey -- little is behind, the 18 advisory hits are all
build tooling and none is on the release classpath; Kotlin 2.4.20 -> 2.4.21 through the checksum
ritual, 479 -> 479 components with 28 replaced one for one and 0 changed for an unchanged version,
lint, 157 unit, 24 goldens, 43 instrumented and the release drive green on the emulator, **not
on a phone**; the android-vad 2.0.6 texts corrected; §57.3: onnxruntime
documents an environment switch for its telemetry that §13 never tried, so the 1.28.0 pin may be
open -- untested. Before that, 2026-11-10 -- §56: a docs-only commit turned the `instrumented` job red -- one test
of 42, a flake that had been latent since §46: four waits in the menu test queried Compose across
an Activity boundary, where for a moment the process has no composition at all and
`fetchSemanticsNodes()` throws rather than returning empty, and `waitUntil` retries only what
returns false; a helper now treats that gap as "not yet" and nothing else, with a test for both
halves, because the race itself cannot be summoned. Before that, 2026-11-08 -- §55: the `build` job cleans the persistent runner's workspace in a
final step instead of leaving over a gigabyte a run for a weekly timer that would not reliably
have caught it -- measured 1.2 GB down to 117 MB, CI green;
§55.2: the model is now downloaded beside its target and moved in only once its checksum holds,
and both downloads retry -- negative control on a truncated file, download path itself unexercised
here; §55.3: the next run's log unmade half of §55's reasoning -- `actions/checkout` cleans the
workspace itself, so two excludes were keeping 90 MB for no benefit and a claimed CI hazard could
not happen; fixed by deleting them; §55.1: the two red runs that morning were that host, not this
tree, and the green `instrumented` among them is also §54.2's missing second-machine
verification. Before that, 2026-11-06 -- §54: toolchain to Gradle 9.8.2 and AGP 9.5.1 -- the "incompatible
with Gradle 10" line in the CI log reads backwards and there is no Gradle 10; the one deprecation
was AGP's own and is gone in 9.5.1, two were ours and are fixed; 478 -> 479 pinned components, 0
checksums changed for an unchanged version; the release driven on the emulator and CI green on
the new image -- §54.1; §54.2: that log's last warning is gone too, `MainScreenFlowsTest` on the
v2 compose rule with a negative control, so the tree is at zero Kotlin compile warnings; nothing
on a phone; §53: CI's `build` job runs on the owner's self-hosted runner `ci-eu`,
in a container pinned by digest; `instrumented` stays on GitHub's runner, because that machine has
no KVM. No change to the app. Before that, 2026-10-20 -- §52.4: the duplicate name the Pixel's ring
showed is fixed -- a tile
that assigns a name now takes it off every other slot, remembered slots excepted; three unit
tests, negative control run, nothing of it on a phone yet. Before that, 2026-10-08, afternoon -- §52.2: **0.1.4 published** -- `/download/` serves the signed
APKs, tagged `v0.1.4`, checksums verified live, tree moved to versionCode 7 / 0.1.5; §52.1: CI red on
the runner's side, one test moved off `Espresso.pressBack()`, the emulator job uploads its report on
failure; §52: the Compose release 0.1.4 driven on the owner's Pixel 10 Pro
over wireless debugging, in German, fourteen screens, no crash; the drive script grew locale tables,
a wake-before-look, a dump-anchored dialog scroll and guarded back presses; one finding -- a slot name
persisted from an earlier session can sit next to the same name typed into a tile, fixed in §52.4; §51: a locale parity test over EN/DE, the release drive as
`app/scripts/drive_release.sh`, two more Activity cases, `VadSensitivity` in place of the VAD library's
enum in the UI contract; §50: the remembered-speaker store encrypts with the Android
Keystore directly, Jetpack Security and Tink are gone, the old store is purged with a dialog on
first launch -- on the Pixel no dialog appeared, because its 0.1.2 had no old store to purge (§52); §49: the ViewModel is a coordinator over injected `Settings`,
`ProfileStore`, `Strings` and the new `SessionState` / `SpeakerIdentities` holders, testable on
the JVM; 149 unit tests, 24 goldens, 37 instrumented including six dialog-flow cases on fakes;
§48: toolchain to AGP 9.4.1 / Kotlin 2.4.20 / Gradle 9.8.1,
targetSdk 37, lint at zero and gating CI, an emulator job for the instrumented suite, actions
pinned by SHA, daemon JDK pinned; §46: **the Android UI is Jetpack Compose** -- decision 21
reversed decision 7; Views, AppCompat and Material Components are gone, the state lives in
`MainViewModel`, the screen in `MainScreen`/`MainDialogs`; 103 unit + 31 instrumented tests green,
release driven on the emulator, checksums regenerated, **on the Pixel since 2026-10-08** (§52); §45: every page of laberampel.de now has an Open Graph sharing
card, generated from the brand palette and checked by the site build — **deployed 2026-10-07**,
verified live, and the deploy's dry run caught §44's UX reports about to be published at
/app/reports/, now excluded and guarded against; §44: a browser-app UX test and three fixes it led to, including a
recorded-fixture replay mode for testing without a microphone; §43 links the app to laberampel.de,
published as 0.1.3; §41/§42 before it). What exists in the code right now, what is verified, and what is not.
`DEVELOPMENT_PLAN.md` has the decisions, measurements and dated writeups (§ references below);
`CLAUDE.md` is the orientation pointer._

## Bottom line

A privacy-sound, on-device speaking-time app in two forms with the same pipeline: the Android
app and, since 2026-09-20, a browser app (`web/`) with feature parity (§34.8, §35.3) for
teachers with laptops and beamers. Both show share *and* turns, have group presets, session-only
enrolment ("say your name"), a table ring view, loudness, a level-only Lärmampel mode and an
adults-vs-children mode (§34, §35). Verified on the emulator, in Chrome, and (Android, earlier
work) on the owner's Pixel 10 Pro; signed release build; measured accuracy across four public
corpora. Not yet in anyone else's hands: repo private, no Play track; **`laberampel.de` is live** since 2026-09-20 (§37): landing page,
`/privacy`, the browser app at `/app/`, the 0.1.5 APKs at `/download/` (§61.4, driven on the emulator and the Pixel; 0.1.4 until 2026-11-16, §52.2;
since §45 (deployed 2026-10-07) every page also carries an Open Graph card;
the Pixel carries the published 0.1.5 bytes since 2026-11-16, §61.4). Of everything
built on 2026-09-20, enrolment, turns and the ring met a real microphone once, in the owner's own
session on 2026-10-08 (§52); the rest has not.

Accuracy, in the product's own metric (identity-matched per-speaker share error, after the 2 s
display filter, told the true count; caveats in §30.2): AISHELL-4 real table array, 5-7 people,
about 4.5-4.9 pp mean; LibriCSS replay, 8 people, 1.5 pp; ICSI close-talk, 5-7 people, ~4 pp.
Room size is the largest predictor (small 1-2.6 pp, large 4.8-8.8 pp); the VAD loses 29 % of
far-field speech; children under puberty merge about three times as often as adults.
**Enrolment seeding roughly halves share error** (4.2 → 2.4 pp mean over 24 sessions, §35.1) and
makes the count prior irrelevant. The adult/child classifier is 97.8 % on held-out data but calls
young women (18-25) "child" 45 % of the time and has never seen a 3-6-year-old (§35.1).

## What exists in the app

`app/src/main/java/com/example/laberampel/`:

- **`AudioCaptureService`** — foreground service, 16 kHz capture, Silero VAD gate, then
  `SegmentAccumulator` → `SpeakerEmbedder` (3D-Speaker ERes2Net via sherpa-onnx, NaN-guarded) →
  `OnlineClusterer` (count as a prior, hard max 8, live threshold, slot eviction, enrolment and
  remembered-profile seeds) → `SpeakerTimeAggregator`, `TurnTracker`, `LoudnessMeter`; in
  level-only mode `LevelMeter` and no embedder; in adults-vs-children mode
  `AdultChildClassifier` and no clustering (`SessionMode`, §34.2). `SessionClusterer` keeps the session's embeddings in RAM for
  `BlendedSlotDetector` (whole-session re-clustering is off). Exposes speech state, durations,
  current speaker, blended slots, centroids, capture health (OK / SILENCED / FAILED), session start
  time. Seeds remembered speakers at start. Notification with a real status-bar icon and a
  content intent.
- **Supply chain (§36)** — `gradle/verification-metadata.xml` pins SHA-256 for every resolved
  artifact (JitPack included; a bump means regenerating and reviewing the diff), and the privacy
  audit also asserts the app's MediaStore rows are unchanged by a pipeline run.
- **`SpeakerProfileStore`** — the one consent-gated persistence path: AES-256-GCM under a key
  the Android Keystore holds (since §50 directly, no library), no-backup dir, cap 8, 5-day
  expiry, model-stamped and purged on model change; the pre-§50 store is purged once with a
  dialog.
- **`MainActivity` + `MainViewModel` + `MainScreen`** (Jetpack Compose since 2026-10-07, §46;
  restructured §49) — the Activity binds the service, asks for permissions and holds the window
  flags; the ViewModel coordinates: the figures live in `SessionState`, who the slots are in
  `SpeakerIdentities`, the preferences in `Settings` (observable, `AppSettings` on SharedPreferences),
  all injected through `MainViewModel.factory`; it collects the service's flows while bound.
  `MainScreen` (+ `SetupBlock`, `ResultsBlock`, `RingBlock`, `SpeakerList`) and `MainDialogs`
  render it through the `MainScreenModel` interface. Before/during/after screens: mode chips, count chips 2-8 under "Who's in
  the conversation?", group preset chips (Adults / Mixed / Children), enrolment tiles
  (`EnrolmentTiles` + `EnrolmentTilesState`, `EnrolmentRecorder`, RAM-only `EnrolmentSession`), a pulsing listening
  indicator, a session timer, per-speaker cards (name, time,
  percentage, turns and longest turn, loudness marker, animated bar in the speaker's colour,
  current speaker outlined, "Might be two people" and "hasn't had a turn" hints) or the
  `ShareRing` table view, the `LevelMeterBar` in level-only mode, frozen summary with session length and speech total, "New session". Rename
  dialog with the in-house 12-swatch `SpeakerColorPicker` and Remember/Forget plus the consent dialog. Settings: VAD mode by room
  type, the rotary threshold knob (live), remembered speakers count and wipe, dimming toggle,
  licences, and since §43 "Laberampel on the web": the site, the browser version named next to it,
  and one `ACTION_VIEW` button -- the app's only outbound link, and still no `INTERNET` permission;
  debug builds add the profiler toggle and the capture-source selector. A refused
  microphone is explained instead of swallowed -- what the app measures, that nothing is recorded,
  and either "Ask again" or a route into Settings once Android has stopped prompting; a refused
  notification permission is one line, since the session runs either way (§40). Keep-screen-on
  with dimming after three minutes. Landscape layout: since §41 a rotation keeps each typed name on
  its own enrolment tile (and the caret on the tile it was in), and the settings dialog scrolls, so
  its lower half -- the dimming, loudness and chime toggles and the licences button -- is reachable
  in a window that cannot show it whole. Brand theme, light and dark — magenta since
  2026-09-24 (§38), every tone derived in OKLCH from the owner's cross-project system by
  `tools/brand_palette.py`, 18 contrast pairs checked; the picker's check-mark ink switches at the
  luminance where black and white tie, so every swatch clears WCAG 1.4.11 with 5.19:1 or better
  (§38.7). German
  localisation drafted (`values-de`).
- **`ForTheRoomActivity`** — the large-type notice for people who did not install the app, ending
  since §43 with the address to read later, in type as large as the rest and deliberately not a
  button.
- **`RationaleActivity`** — WebView (no JavaScript, no network; the app's one `AndroidView`) over `assets/rationale/`, copied
  from `docs/rationale/{index,de}.html`, the page on why share and turns, loudness, accuracy, the
  educator use and §87 BetrVG / MAVO, and privacy.
- **`OpenSourceLicensesActivity`**, **`AppSettings`**, **`RotaryKnob`** (+ `RotaryKnobMath`),
  **`SpeakerColorPicker`** (palette, ink rule, grid and dialog), **`LaberampelTheme`**,
  **`BatteryThermalProfiler`** (debug source set only), vendored `com.k2fsa.sherpa.onnx` bindings.

Build: AGP 9.5.1 / Kotlin 2.4.21 (+ its Compose compiler plugin) / Gradle 9.8.2 (§48, §54, §57), Compose BOM
2026.09.00 (ui 1.12.1, material3 1.4.0), compileSdk 37, targetSdk 37, minSdk 29, JVM 21 bytecode on a
JDK 25 daemon pinned in `gradle/gradle-daemon-jvm.properties`, configuration cache on;
`applicationId de.konradvoelkel.laberampel`, published at `versionCode 7` / `0.1.5` (§61.4), tree at 8 / 0.1.6; R8 on release
(verified by hand with the §34 classes, §35.2),
ABI splits, signed with the owner's keystore; a permission allowlist and a versionCode check run
as part of every build; lint gates with warnings as errors (0 at §48). CI (§48) runs lint, the
unit tests and the debug build, and the instrumented suite on an API 34 emulator job, actions
pinned by SHA, on push to `main`. Since 2026-11-06 (§53) the first of the two jobs runs on the
owner's self-hosted runner `ci-eu`, in a `gradle:9.8.2-jdk25-noble` container pinned by digest,
with an empty Gradle home on every run; the emulator job stays on GitHub's runner (no KVM on
`ci-eu`). First run there green in both jobs (42128696650): `build` 3 min 19 s against 7 min 0 s
on GitHub's runner, `instrumented` 11 min 17 s as before. The 9.8.2 image's first run
(42144306412, §54.1) held both figures -- 3 min 17 s and 11 min 34 s -- and its `build` log is
free of kotlinc warnings and of any Gradle deprecation summary. Since §55 the `build` job
empties that workspace in its last step (`git clean -xdff`):
the runner had been keeping 1.9 GB of root-owned build outputs per run, and its own weekly
`ci-prune` deletes a `_work` entry only seven days after that directory's own mtime last changed.
Measured on its first run (42527079207): 1.2 GB before, 117 MB after, both jobs green;
28 MB on run 42772222014 after §55.3 removed two excludes that kept 90 MB for
nothing -- `actions/checkout` runs `git clean -ffdx` itself at the start of every run, so nothing
can be kept across runs and the step buys idle-window disk, not a warm cache. That morning's two
red runs were the fetch step against an unreliable third-party host (503/504 on both runners
within five minutes, success in between and again in the evening, §55.1); both downloads retry now
and the model is moved into place only once its checksum holds (§55.2). History: red from the §36 commit until 2026-09-21 (two parent
POMs missing from the verification metadata), the debug-APK artifact upload dropped the same day
for the account's 500 MB storage quota.

Tests: **157 unit** (JVM: the pipeline, the ViewModel and its two holders on fakes, the EN/DE parity
checker, and 24 Paparazzi goldens covering every state of the screen, light, dark and landscape),
**46 instrumented** (the two Activity suites on the Compose test rule with accessibility checks, six
dialog-flow cases on the real ViewModel over fakes, the privacy, permission, accuracy and parity
suites, §56's negative control for the Activity-change wait, and §58's detector and lock tests), **65 research-harness**, **86 browser (node)**. All four were last run on 2026-11-16 (§61): the Android ones on the 448 dp API 36 AVD (through CI on API 34 last on 2026-11-15, §59), five pipeline tests of them also on the Pixel 10 Pro; the harness and the browser suite on this machine.
The browser suite had not run between 2026-10-08 (§52) and that day; `web/vendor/` is fetched again. CI went red that morning on the runner's side (§52.1: a test
that waited for window focus on the headless emulator; the job now uploads its report on
failure). The signed release (R8) is driven by `app/scripts/drive_release.sh` (§51, §52), last on the
emulator (x86_64 slice, English) on 2026-11-15 (§59) and on the Pixel 10 Pro (arm64 slice, German) on 2026-10-08, both
green; arm64 slice 77.7 MB.

Browser app (`web/`, §35.3): static ES modules, no build step, no npm dependencies; onnxruntime-web
1.29.0 running the app's exact `silero_vad.onnx` and ERes2Net `.onnx` with a JS fbank port; VAD
parity 0/625 mismatches and embedding parity cosine 1.000000 against the harness, in node and
Chrome; strict CSP; PWA manifest and service worker; vendored binaries fetched by
`web/scripts/fetch_vendored_deps.sh` into gitignored `web/vendor/`. Remembered speakers are not
in the browser app. Since §44: the rationale and privacy-policy links work when `web/` is served
standalone (own local copies, `scripts/copy_rationale.sh` / `scripts/render_privacy.sh`), the
"Learning voices…" screen shows a live listening/no-sound hint instead of staying silent, and
`?replay=1` drives the whole setup → running → summary flow from a recorded fixture instead of the
microphone, for testing without one (the fixture is excluded from the deployed site).

Research (`research/`): Python 3.13 harness mirroring the app's pipeline with exact VAD parity;
corpora AMI, ICSI, AISHELL-4, LibriCSS, speechocean762 on `/media/konrad/xtraspace`; results as
dated markdown/CSV under `research/results/`; `models/adult_child_logreg.json` is the classifier
both apps ship (§35.1).

## What's NOT yet verified

- **Kotlin 2.4.21 (§57.2) on a phone**: verified on 2026-11-15 on this machine -- both checksum
  passes, lint, unit, goldens, 43 instrumented on the API 36 AVD, the release drive on the
  emulator. On the Pixel only the five pipeline tests of a debug build (2026-11-16, §61.2).
- **The web and research suites in CI** (§57.1): neither runs there. On this checkout both exist
  again and pass (`research/.venv` since §59, `web/vendor/` since §61); both directories are
  gitignored, so a fresh checkout has to redo the venv and the fetch before a bump that touches
  them.
- **onnxruntime 1.32.0 on a phone** (§58, §59): verified on 2026-11-15 on the x86_64 emulator
  only -- both checksum passes, lint, 157 unit, 24 goldens, 46 instrumented, the privacy audit
  alone on a fresh install with an empty data directory, the release drive. On 2026-11-16 a debug
  build with it ran five pipeline tests on the Pixel (§61.2), the VAD parity test among them, so
  the arm64 library loads and computes the same VAD decisions. Not looked at: the privacy audit
  and the two lock tests on arm64 or a phone, the release build there, the release build's data
  directory (`run-as` needs a debuggable build), and Play's view of an APK that contains a
  disabled SDK. Published with 0.1.5 on 2026-11-16 (§61.4), whose arm64 release slice was driven
  on the Pixel first.
- **A sitemap for Google Search Console** (§62, §66): the Domain property `sc-domain:laberampel.de`
  is verified since 2026-11-18 through a DNS TXT record that has to stay in the zone file of the
  infrastructure repo, or the verification lapses. Since 2026-11-26 `site/build.sh` generates
  `sitemap.xml` from the canonical URLs of the built pages (seven) and adds the `Sitemap:` line
  to `robots.txt`. **Built and validated, not deployed and not submitted**: both need the owner's
  word, and after the deploy the file's `Content-Type` on the live server has to be looked at
  once.
- **The licence notices in a released build** (§61.5): the disclosure of the switched-off
  telemetry SDK is approved by the owner and **live on `/privacy` since 2026-11-16**; the three
  new entries in `open_source_notices.txt` are in the tree only and reach users with 0.1.6.
  There is no German version of the policy.
- **sherpa-onnx 2.0.1 and onnxruntime 1.32.0 in real use** (§61): published as 0.1.5 on
  2026-11-16. Before the deploy the arm64 release slice was driven on the Pixel (fourteen
  screens, a Voices and a Level-only session, no crash) and a debug build had shown 28 of 28
  embeddings bit-identical to 1.13.7's there. Not done: a session with real voices on 0.1.5,
  armeabi-v7a anywhere, the privacy audit and the lock tests on arm64.
- **The Compose UI on a physical device** (§46.7, §52): every screen of release 0.1.4 was driven
  on the Pixel 10 Pro on 2026-10-08 by script -- settings to its end, licences, For the room, the
  rationale, a Voices and a Level-only session in both orientations, the ring, the frozen summary,
  no crash -- and the owner ran one real Voices session with an enrolled name and turn counts.
  Answered: the Level-only band label sits directly under the meter on the taller screen. Still
  open: a TalkBack pass over the new semantics, the rename / colour / remember / forget dialogs on
  a real speaker card (the drive does not open them), the knob's drag inside the settings dialog
  under a finger, and the one new German string (`more_options`, a session's draft).
- **Slot names persisted across sessions next to tile names** (§52, seen in the owner's session;
  **fixed 2026-10-20, §52.4**): the ring showed "Konrad" and two rows both named "Ravi" in the
  same blue. `applyEnrolmentNames` now drops a name -- and its colour -- from every other slot
  when a tile assigns it, except from a remembered slot, whose name comes from the consented
  store. Three unit tests, negative control run. Still unverified on hardware: the sighting was
  never reproduced by script and the fix has not been on a phone -- two sessions in a row with
  the same name in a different tile would close it.
- **Everything built on 2026-09-20 (§34/§35) with real audio**: enrolment tiles and seeded slots,
  the remembered-profile skip, turn counts and the quiet hint, loudness markers, the level meter's
  −18 dBFS default and the chime in a real room, the classifier on real children, TalkBack on the
  ring; in the browser additionally real microphones,
  Safari/iOS, and the resampler on hardware.
- **The rationale page's German** (`docs/rationale/de.html`) and the new German strings: drafted
  by a session, not yet reviewed by the owner.

- **Battery/thermal over a real 45-minute session** (§14.1): the logger exists and is verified to
  write; no field run has been logged or analysed. The app has never been instrumented for its
  full intended duration on a physical device.
- **The published build on a physical device** (§42, §43.4, §52.2): 0.1.3 never was. The Pixel
  went from 0.1.2 (installed 2026-09-27, which these docs had recorded as 0.1.0) to 0.1.4 on
  2026-10-08 (§52), where the scrolling settings dialog, the licences and For-the-room screens
  and both session modes ran under R8 without a crash. The published bytes themselves followed
  that evening (§52.3): installed over the morning's build, `sha256` equal to the live
  `SHA256SUMS`, and driven through every screen, both session modes and both orientations, no
  crash -- the published build has been on a phone, the §43.4 standard surpassed. Names across
  a rotation under R8 are still unverified on a phone: the drive types none.
- **A second physical device** (2023 mid-range class): everything on-device so far is one Pixel.
- **Real-voice interaction checks** that the emulator cannot do: the remembered-speaker round trip
  across two sessions (§11.2), slot eviction in a real noisy room (§25), the blended-row hint on a
  real merged pair (§30.11). ~~The summary state with the frozen timer and speech caption
  (§32)~~ seen on the Pixel on 2026-10-08 with the published 0.1.4: "0:29 Sitzungsdauer · davon
  0:10 gesprochen", one card with five turns, "Neue Sitzung" (§52.3).
- **The German strings** (`values-de`, §32): drafted by a session, not yet reviewed by the owner.
- **The embedding checkpoint's own licence terms** on ModelScope (§31.1 item 2): the repository is
  Apache-2.0; the model card has not been read. Gates any distribution.
- **Phone-microphone far-field recordings** (§29.4 W0.3, ~15 minutes of the owner's time) and the
  on-device capture-source comparison (W1.4): the only far-field data is public arrays, not a
  phone's mic, AGC and codec.
- **Themed (monochrome) launcher icon** with the Android 13+ toggle actually on.
- **The magenta brand on a real screen** (§38): verified in Chrome, in the re-recorded Paparazzi
  goldens, on the emulator (every release build since 0.1.1) and, since 2026-10-08, on the Pixel's
  OLED in the dark theme (§52's screenshots); the light theme has not been on the Pixel.
  `laberampel.de` carries it since 2026-09-24, and `/download/` serves the signed **0.1.5** since
  2026-11-16 (tagged `v0.1.5`; `assembleRelease` now refuses until versionCode passes 7). The store screenshots were retaken at 0.1.1 (§38.6)
  — `02_main_listening_light` still shows a session with no bars, because the emulator has no
  microphone; a real-conversation screenshot needs the Pixel.
- **How a shared `laberampel.de` link actually renders** (§45): deployed and verified live on
  2026-10-07 — every page returns the expected `og:url`, `og:title`, `og:image` and `og:image:alt`,
  and both cards are served as `image/png`. What is still unverified is the last step, which needs
  a human: whether Signal, WhatsApp, Mastodon, Slack or LinkedIn actually render the card as
  intended. Paste the link into one of them and look. Links shared before today keep their old
  blank preview until each platform re-crawls.
- **The repinned speaker model (§64) on Android**: verified by byte comparison, by the regenerated
  web parity fixture (embeddings bit-identical), 86 web, 65 research and 157 Android unit tests
  and a debug build; CI run 45020346082 (2026-11-22) fetched the new file on both runners and
  passed, the instrumented suite on the API 34 emulator included. The Pixel has not run with the
  new file; 0.1.6 will be the first published build that contains it.
- **The site and the browser app against Google's "Modern Web Guidance"** (§63, 2026-11-21, guides
  at commit `64a6d70`): checked by reading the source, computing contrast and running the app in
  Chrome 156 in replay mode. 41 points met, 12 deliberately different, 24 deviations (§63.2 lists
  each with its fix). **Items 1 to 8 are fixed and live since 2026-11-22 (§65)**; 9 to 24 are
  open. Not covered by the check or by the fix: a screen reader, a forced-colours browser,
  Firefox, Safari, Lighthouse or axe -- so whether the new announcements read well, and whether the
  forced-colours styles do what the specification says, is unobserved.
- **A friend/family session** beyond the owner's own; needs the repo public or collaborators added.
- **Play Console**: not created. Owner-side steps in §14.2; policy URL `https://laberampel.de/privacy`.

## Next steps

0a. **§47 is done as far as it goes without hardware** (§48 to §51), and the Compose build has
   been on the Pixel (§52); step 4 of §47.5 -- adaptive layout and a baseline profile -- waits for
   a tablet or a slow phone to measure on. The §50 storage dialog could not be observed on this
   phone: it had no pre-§50 store. Settings says "0 von 8 belegt".
0. **Owner, ten minutes with the Pixel** (0.1.5 is installed and left in place since 2026-11-16): TalkBack on, walk
   the setup screen, the settings dialog and a session; open the rename, colour, remember and
   forget dialogs on a real card; and run two sessions in a row with the same name typed into a
   different tile, which is what would confirm §52.4 on hardware (the fix needed a build newer
   than 0.1.4; the installed 0.1.5 is one).
1. **Owner, 15 minutes in a room**: the replay recordings (§29.4 W0.3) and, while set up, the
   three-way capture-source comparison (W1.4) with the debug build. Produces the first
   phone-microphone numbers this project has.
2. **Owner, one evening**: a real 45-minute session with the profiler on (§14.1), on the Pixel and
   ideally a second phone; try the remember/forget round trip and the "For the room" screen with
   real people in the same session.
3. **Owner, ten minutes**: back up the keystore and its password (§14.2); read the ERes2Net
   checkpoint's model card on ModelScope and record the licence outcome in
   `research/models/PROVENANCE_embedding_candidates.md`; review `values-de/strings.xml`.
4. **Owner decisions still open**: make the repo public or add collaborators; whether the speaker
   count stays a required input (§30.5); whether to re-enable whole-session re-clustering for
   large groups once a runtime signal exists (§30.9).
5. **Then**: create the Play closed-testing track (policy URL `https://laberampel.de/privacy`), upload the AAB, invite
   twelve testers for fourteen days (§14.2).
5a. **§63.2, what is left.** Items 1 to 8 are fixed and deployed (§65.5); a returning visitor gets
   them on the second load, together with the response headers of 2026-11-22. **Owner, with a
   screen reader**: start a session and listen
   to what the announcer says and how often (§65.3). Then items 10 to 24, of which 17 (the service
   worker swallows every failed precache entry, and serves stale files in development, §65.4) and
   18 (the landing page scrolls sideways at 320 px) are the ones a visitor meets. **Owner
   decisions**: the contrast of the `--outline` and `--danger` brand tokens (9, a cross-project
   matter); a browser-support policy (§63.6 proposes Baseline Widely available); whether the
   installed app matters enough to fix the indigo manifest and icons and stamp an `id` (16) --
   and when the manifest is touched: since 2026-11-22 the server redirects every `index.html`
   outside `/app/` to its directory (308), and left `/app/` out because the manifest's
   `start_url`, the worker's precache list and the app's rationale link all name `index.html`;
   with `./`, `'./'` and `rationale/` instead, `/app/` could join, and the infrastructure session
   wants to be told. `docs/rationale/de.html` keeps its `index.html` link although it now costs
   one redirect on the site: the same file is loaded from the Android assets, where a directory
   link does not resolve;
   `<meta name="text-scale">` after the move to `rem` (10); whether the pulsing dot may stay
   without a pause control (§63.3, 8); the three new German strings (§65.2).
6. ~~Nothing in the app names `laberampel.de`~~ done and published 2026-09-29 (§43, §43.4): the
   settings block, which also names the browser version, and the last line of "For the room".
7. Deferred by the owner: cutesy default speaker names. Not designed.
8. **§33's suggestions the owner has not yet decided on**: Play's foreground-service video; local
   session history (decision 3's scope); the Prototype Fund application (round 03, 1 Oct-30 Nov
   2026, needs a public repo); the licence choice (§34.10 recommends AGPL-3.0 plus a word mark); a
   neutral name for the educator edition; wait time in the adults-vs-children mode; a placement
   check; a first-run card for "For the room" and reaching it from the notification; a debug-info
   screen; F-Droid. Hosting the
   browser app: live at `laberampel.de/app/` (§37).
9. **Evaluation §33 (2026-09-20)**: security additions (dependency verification, MediaStore in the
   audit, Play's foreground-service video), the family product (group presets, session-only
   enrolment, turns not seconds, table layout, the local-history decision), the educator edition
   re-scoped around adult/child share and wait time, funding (Prototype Fund round 03, applications
   1 Oct-30 Nov 2026, needs a public repo), and the competitor picture (nobody ships this; the
   2015-2017 gender-airtime apps all died). Nothing from it is implemented yet.
