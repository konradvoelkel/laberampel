# Laberampel — orientation for a fresh session

Read `STATUS.md` and `DEVELOPMENT_PLAN.md` before doing anything else. `STATUS.md` is the
current-state snapshot; its "What's NOT yet verified" list is the real to-do list. `DEVELOPMENT_PLAN.md`
holds the decisions log (§9), the tunables table (§28), the accuracy measurements (§29-§30), the
security/product evaluation (§31) and dated writeups; section numbers are stable because code
comments cite them. Don't re-ask anything §9 or a numbered section already settles, and check
whether a "done" item carries a verification caveat before treating it as closed. Both files were
consolidated 2026-09-20: past narrative was cut, decisions and warnings kept; `git log` has the
colour.

The lessons shared with AutoKorrektur, bubatzblick and hAInrich live in `~/files/work/PLAYBOOK.md`,
outside this repo. It replaced `HOW-TO-ANDROID-ONNX.md`, removed 2026-09-25 because its pins no
longer matched this build (`git show 035d0d0:HOW-TO-ANDROID-ONNX.md` has the original).
Read its §4 column for Laberampel before an audit, check §7 for what is stale here, and write a
lesson learned here that is not Laberampel-specific there the same day.

## Where things stand (2026-10-07)

**The Android UI is Jetpack Compose since 2026-10-07** (§46, decision 21, reversing decision 7):
no Views, no AppCompat, no Material Components for Android, no layouts or menus. `MainViewModel`
is a coordinator (§49): the session's figures live in `SessionState`, names/colours/remembered
slots in `SpeakerIdentities`, preferences in the observable `Settings` (`AppSettings`), the
profile store, strings and recorder behind interfaces -- all injected via `MainViewModel.factory`,
so the ViewModel is a plain JVM subject. `MainScreen` (+ `SetupBlock`, `ResultsBlock`, `RingBlock`,
`SpeakerList`) and `MainDialogs` render it through the `MainScreenModel` interface. Test fakes and
the scenario model `PreviewMainModel` live in `app/src/sharedTest/kotlin`, compiled into both the
JVM and the instrumented suites (registered with `kotlin.srcDir`, not `java.srcDir`, which compiles
no Kotlin under built-in Kotlin). `MainActivity` only binds the service, asks for permissions and
holds the window.
The one `AndroidView` is the rationale WebView. The Compose BOM and the compiler plugin
(`version.ref = "kotlin"`) live in the version catalog; UI tests use the Compose test rule with
`TestTags` and `enableAccessibilityChecks()`.

Two apps share one pipeline: the Android app and the browser app in `web/` (feature parity
except remembered speakers; static ES modules, no build step, `cd web && npm test`, serve with
`python3 -m http.server` from `web/` after `web/scripts/fetch_vendored_deps.sh`). Both have modes
(Voices / Adults vs children / Level only), group presets, session-only enrolment, turns next to
seconds, loudness, a ring table view and an in-house colour picker (§34 is the spec, §35 the
outcomes). The rationale page lives in `docs/rationale/` and is copied into the Android assets
by `app/scripts/copy_rationale.sh`. Of the 2026-09-20 features, enrolment, turn counts and the ring have now met real voices once, in
the owner's own session on the Pixel on 2026-10-08 (§52); the rest has not.

The Android app works end to end and is privacy-sound by construction and by test: no `INTERNET`
permission (enforced by a build-time allowlist and an instrumented test, §31.4), no audio on disk
(`PrivacyStorageAuditTest`, over the whole data directory since §58), one consent-gated exception for remembered voice embeddings (§11.2).
It has a brand theme (magenta, §38), a session timer, a listening indicator, a "For the room" notice for
bystanders, German strings awaiting the owner's review, count chips, a live rotary threshold knob,
per-speaker colours, blended-row detection, R8-minified per-ABI release builds signed with the
owner's keystore, Play-ready listing assets, and a research harness with four public corpora and
a measured accuracy picture. The repo has been **public since 2026-12-17** (§79; rulesets protect `main` against deletion and force-push and `v*` tags against moving; fork PRs wait for approval; private vulnerability reporting is on); no Play track, `laberampel.de` live since 2026-09-20 (§37). The
published build at `/download/` is **0.1.8 (versionCode 10) since 2026-12-17** (§80, tagged
`v0.1.8`: sherpa-onnx 2.0.4, Kotlin 2.5.0, AGP 9.5.3; driven on the x86_64 emulator, not yet on the Pixel). 0.1.5 (code 7, §61.4) was the build before; 0.1.6 and 0.1.7 were never published (§79). The tree is
at 10 / 0.1.8, so a pages-only deploy needs `DOWNLOAD_VERSION=0.1.8 KEEP_DOWNLOAD=1 APK_BUILD_DATE=2026-12-17 APK_ARM64_BYTES=92181880 APK_UNIVERSAL_BYTES=254590140` (§73) until the next bump. What
remains needs the owner physically (a TalkBack pass, a 45-minute field run, phone-mic replay
recordings, a second device, a keystore backup, a licence check on the model checkpoint's model
card, reviewing the German copy, Play Console).

## Environment facts

- `./gradlew` works without `JAVA_HOME` since §48: `gradle/gradle-daemon-jvm.properties` pins the
  daemon to an installed JDK 25 (`/usr/lib/jvm/java-25-openjdk-amd64`; `java-17`/`java-21` here are
  JREs) and names no download URL, so a missing JDK fails loudly rather than fetching one. CI runs
  JDK 25 too. AGP 9.5.3 with built-in Kotlin 2.5.0 (§54, §57, §71, §76): never re-add `org.jetbrains.kotlin.android`.
  The configuration cache is on (`gradle.properties`, ASCII only there: Java reads `.properties`
  as ISO-8859-1, a `§` in a comment corrupted the line before it once).
- Emulator: `/home/konrad/Android/Sdk/emulator/emulator -avd Pixel_9_Pro_XL -no-window -no-audio
  -no-boot-anim -gpu swiftshader_indirect`, then `adb wait-for-device` and poll
  `getprop sys.boot_completed`. Boots in well under a minute; KVM works. A second AVD exists and
  was the one running on 2026-10-07: `Pixel_3a_API_34_extension_level_7_x86_64`, 720×1280 at
  440 dpi, i.e. a 262 dp wide window -- a useful small-screen stress test, and it ignores the
  `user_rotation` setting; rotate it with `adb shell cmd window user-rotation lock 1` (`free` to
  undo). Either has **no microphone**,
  so real-audio checks need the owner's Pixel 10 Pro over wireless debugging. Uninstall any
  release-signed build before `connectedDebugAndroidTest` (signature mismatch). While a session
  runs, `uiautomator dump` never returns (the pulsing indicator), so tap by coordinates.
- **The Pixel 10 Pro** ("Chiff", Android 17, 1080x2410 = 411 dp, German locale, 30 s screen
  timeout, swipe-to-unlock) is reached over wireless debugging (§52). Use the SDK's adb
  (`/home/konrad/Android/Sdk/platform-tools/adb`, 37.x): the Debian `/usr/bin/adb` on PATH is 34.x
  and its mDNS discovery finds nothing here. `adb mdns services` gives the current connect port
  (it changes whenever wireless debugging is toggled); `adb connect` failing with
  `SSLV3_ALERT_CERTIFICATE_UNKNOWN` in `/tmp/adb.1000.log` means the pairing is gone and the owner
  has to read a pairing code off the phone. Set `ANDROID_SERIAL` whenever the emulator is up too,
  and screenshot before injecting input: the owner may be using the phone at the same time.
- Install the `app-arm64-v8a-*` APK slice on the Pixel, not the universal one. Do not drive the
  arm64 slice on the x86_64 emulator: its ARM translation segfaults in native code the moment a
  session starts (§52), which says nothing about the build.
- **Instrumented tests on the Pixel run beside the owner's app, not instead of it** (§61.2): the
  release-signed build there cannot be replaced by a debug build, and uninstalling it deletes the
  owner's remembered speakers. `./gradlew --init-script app/scripts/side_by_side.init.gradle
  connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=…` gives the debug
  build its own application id for that run. Pipeline test classes only; set `ANDROID_SERIAL`, or
  Gradle also runs them on whatever emulator is up.
- The instrumented suite tests *debug*; any R8/ProGuard change needs the release build driven on
  a device: `./gradlew assembleRelease && app/scripts/drive_release.sh [--abi arm64-v8a]` (§51)
  walks every screen, both orientations, both session modes, screenshots each step, reads logcat
  and uninstalls the build again (§30.12). It taps by label in the device's language (`--lang`
  overrides; EN and DE tables), keeps the display awake, scrolls the settings dialog in the lane
  the UI dump gives it, and tolerates a remembered table view (§52). On the Pixel use `--keep`,
  or it uninstalls the owner's app.
- CI (`.github/workflows/android-ci.yml`, §48) runs `lintDebug` (warnings are errors; the tree is
  at zero), the unit tests, `assembleDebug`, and the 46 instrumented tests on an API 34 emulator
  job; actions are pinned by SHA. A new lint warning therefore fails CI: fix it or add a reasoned
  `tools:ignore` / `lint.disable` entry, never a baseline.
- **CI has four jobs on GitHub's `ubuntu-latest`** (`lint`, `portable-tests`, `build`, `instrumented`; §74, §78), plus `cold-verify.yml` weekly. `build` and `instrumented` use Gradle's caches, so only the weekly cold run (empty Gradle home, no build cache) shows a hole in `gradle/verification-metadata.xml`; a docs-only change starts nothing. Linters: ruff (`ruff.toml`), ShellCheck, ESLint (`tools/eslint.config.mjs`), actionlint, ktlint (`.editorconfig`, formatting rules off), all pinned in the workflow. Since 2026-12-17 (§74) both Android jobs run on GitHub's runner. From 2026-11-06 `build`
  ran on the owner's self-hosted runner `ci-eu` in a digest-pinned gradle container (§53, §55); it
  moved back so the repo can go public, because a self-hosted runner must never take a public
  repo's pull requests. A Gradle bump therefore touches two places again: the wrapper and its
  checksum. `instrumented` needs the KVM udev rule in the workflow. The runner `ci-eu` itself
  (registration, removal) belongs to `~/files/work/ci-server`, never to this repo.
- After a deliberate visual change run `./gradlew recordPaparazziDebug` before `test`. The
  goldens are composables rendered through `PreviewMainModel` (test source set), not layouts.
- **A Compose test trap that cost a CI run** (§56): `waitUntil` retries a predicate that returns
  false, but an exception in it fails the test outright -- and between two Activities the process
  has no composition at all, where `fetchSemanticsNodes()` throws instead of returning empty. Any
  wait that queries Compose across an Activity boundary (a second screen, a rotation) goes through
  `MainActivityUiTest.waitThroughActivityChange`, which treats that one gap as "not yet" and lets
  every other exception through; the single-node `fetchSemanticsNode()` also throws on a node that
  is merely absent, so these waits use `onAllNodes…().fetchSemanticsNodes().firstOrNull()`.
- Two Compose traps that cost a device run each (§46.7, §46.8): Material 3's extended FAB keeps
  its text out of the merged semantics, so a button that must be found by its label needs an
  explicit `contentDescription`; and `rememberSaveable` is positional (and its `key` parameter is
  deprecated), so state that must survive a portrait/landscape switch composed from two call
  sites belongs in the ViewModel -- the focused enrolment tile goes freeze → arm → take through
  `EnrolmentTilesState` around the recreation.
- `origin` is `https://github.com/konradvoelkel/laberampel`, local `master` tracks `origin/main`,
  **private** (verify with `gh api`, not `git ls-remote`). Pushing or changing visibility needs the
  owner's explicit go-ahead each session. `gh` is authenticated as the owner.
- **laberampel.de** (§37): the owner's domain (INWX) on the owner's Hetzner VPS, which only the
  infrastructure repo `~/files/work/server` manages (role `laberampel`, `dns/zones/laberampel.de.yml`;
  never run playbooks from here). Live since 2026-09-20. This repo delivers files: `site/build.sh` assembles landing page,
  `/privacy` (rendered from `PRIVACY_POLICY.md`), `/docs/rationale/`, `/app/` (= `web/`), `/download/`
  (release APKs), and `sitemap.xml` from the pages' canonical URLs (§66); `site/deploy.sh` rsyncs. Since §45 every page carries an Open Graph card
  (`site/social/card-{en,de}.png`, generated by `tools/render_social_card.py`); the `og:`/canonical
  URLs are absolute, so `build.sh` checks them against `SITE_DOMAIN` in `site/site.env` (gitignored since §75: it names the deploy host; `site/site.env.example` is the template and what a fresh clone builds from, `deploy.sh` needs the real file) and
  verifies each one resolves in the built tree. Deployed and verified live 2026-10-07.
  `build.sh` also refuses to publish a `.md`/`.adoc` under `/app/` (except the licence list): the
  rsync exclude list is a denylist, and §44's UX reports were one deploy from going public. Touching DNS, `make site` or a deploy is live
  infrastructure: owner's go-ahead each time. Preview: launch config `site`, port 8766.
- Research corpora live on `/media/konrad/xtraspace` (autofs; `ls` it to mount), symlinked into
  `research/data/<corpus>/`.
- Browser app: `web/vendor/` (41 MB, gitignored) comes from `web/scripts/fetch_vendored_deps.sh`;
  onnxruntime-web is pinned to 1.31.1 there (§70; the newest on npm, 1.32.0 exists only for Android and PyPI). The
  `.claude/launch.json` config `web` serves it on port 8765 for the Browser tool.
- The adult/child classifier weights are produced by the harness
  (`research/scripts/train_adult_child_classifier.py`) and copied to
  `app/src/main/assets/adult_child_logreg.json` and `web/models/adult_child_logreg.json`; the
  `model_id` must equal `SpeakerEmbedder.MODEL_ID` or both apps disable the mode.

## Constraints that always apply

- **No audio to persistent storage, ever.** Voice embeddings only through "Remember this speaker"
  plus its consent dialog (`SpeakerProfileStore`: cap 8, AES-GCM under a Keystore key the
  platform holds -- `KeyStore`/`Cipher` directly since §50, no Jetpack Security -- no-backup dir,
  5-day expiry, model-stamped). Nothing else may be persisted, not even session-only embeddings.
  A store format change is a purge with a dialog, never a silent loss (§30.9, §50).
- **No `INTERNET` permission.** Adding any permission fails the build until the allowlist in
  `app/build.gradle.kts` and `ManifestPermissionsTest` are changed deliberately and the reason is
  recorded in `DEVELOPMENT_PLAN.md`. Play's billing library would need `INTERNET`; §31.3 has the
  alternatives.
- **Dependency checksums are pinned** in `gradle/verification-metadata.xml` (§36). A version
  bump needs `./gradlew --write-verification-metadata sha256 assembleDebug assembleRelease
  assembleDebugAndroidTest testDebugUnitTest lintDebug` (plus `connectedDebugAndroidTest` with an
  emulator up, §48) **run with `GRADLE_USER_HOME` set to an empty directory** (a warm cache
  silently omits parent POMs and CI then fails on them, §36), followed by the same tasks from that
  empty home with `--rerun-tasks` and without `--write-…`, and a review of the diff -- move the old
  file aside first so stale entries fall out, then check by script that no checksum changed for an
  unchanged version (§46.7, §48.4 have the numbers); a checksum that changes for an unchanged
  version is an incident, not a reason to regenerate.
- **`onnxruntime-android` is at 1.32.0** (§59, 2026-11-15; 1.28.0 before). Since 1.29.0 the AAR
  brings Microsoft's telemetry SDK, two permissions and a ContentProvider that starts it; the two
  locks below are why that is acceptable. Before any further bump: `readelf` alignment on every
  ABI, **the AAR's `AndroidManifest.xml`** and `strings | grep events.data.microsoft.com` (the
  `mat-debug` string §13 names is gone since 1.31 while the SDK is not), then
  `PrivacyStorageAuditTest` alone on a `pm clear`-fresh install with the data directory listed
  through `run-as`. 1.31.1 and 1.32.0 cannot start their telemetry on Android because of an
  upstream packaging defect (§58.1), so a green audit on them proves nothing about the locks:
  when a version repairs it, rerun §58.3's control on that version.
- **The Python wheel of onnxruntime has working telemetry, and this machine has a network**
  (§59.2). `laberampel_research/__init__.py` sets `ORT_DISABLE_TELEMETRY=1` on import and
  `tests/test_telemetry_switch.py` holds it; any other way of running onnxruntime here -- a
  `python -c`, a scratch virtualenv -- needs the variable set first.
- **The two telemetry locks stay, whatever the pin** (§58): `AndroidManifest.xml` removes
  `ai.onnxruntime.TelemetryInitializer` and `ACCESS_NETWORK_STATE`, held by the provider allowlist
  in `app/build.gradle.kts` and `ManifestPermissionsTest`; `LaberampelApp.attachBaseContext` sets
  `ORT_DISABLE_TELEMETRY=1`, held by a test that reads it back. A new ContentProvider from any
  dependency fails the build until the allowlist is changed deliberately, like a permission.
- **sherpa-onnx is at 2.0.4** (§72, 2026-12-10; 2.0.1 from §61, published with 0.1.5; 1.13.7 before, up to 0.1.4): the
  prebuilt `libsherpa-onnx-jni.so` is one binary for every sherpa feature, and up to 1.13.x that
  linked in GPL code (espeak-ng) this app never called. A bump touches the archive checksum **and
  the three per-ABI checksums** in `app/scripts/fetch_vendored_deps.sh` (a library that fails its
  checksum is refetched; before §61 an existing one was kept silently), `research/requirements.txt`
  and the provenance files. Before one: `strings` for licence surprises, `readelf` alignment, the
  upstream Kotlin and JNI sources against the vendored ones, and embeddings compared before and
  after **on the Pixel** (§61.2 has the recipe; 2.0.1's were bit-identical to 1.13.7's there; 2.0.4's were compared in Python and by the emulator's accuracy tests only, §72).
- **The speaker model's pin moved on 2026-11-22** (§64): upstream re-uploaded the file under the
  same name and URL; only the `producer_version` string in its header differs, the weights are
  byte-identical. A release asset is not immutable. When a fetch fails its checksum: read the
  asset's `updated_at` and `digest` from GitHub's release API, compare the bytes, regenerate
  `web/test/fixtures/` through the research harness and diff it, and only then repin -- in both
  fetch scripts, the three provenance files and the fixture generator. Both scripts refetch a
  copy that fails the pin.
- **`proguard-rules.pro` keeps `com.k2fsa.sherpa.onnx.**`, `ai.onnxruntime.**` and
  `com.konovalov.vad.**` whole**: JNI resolves them by name.
- **Never change `applicationId`** (`de.konradvoelkel.laberampel`); `namespace` stays
  `com.example.laberampel`. `versionCode` must rise with every published build; tag published
  builds `v*` so `verifyVersionCodeBumped` can check it.
- **Never compare embeddings across models**; profiles from another model are purged, not migrated.
  Both embedder wrappers reject non-finite vectors; keep those guards.
- **The threshold is the bar to join an existing speaker: up splits, down merges.** Anyone
  debugging "two people counted as one" raises it.
- Owner decisions not to re-open: speaker count is a prior, default 3; strict no-export; colours
  per speaker, never a traffic light in the *fairness* display (the level-only mode may use the
  classic colours, decision 16); knob and VAD control stay visible; no consented group
  recordings for evaluation; Jetpack Compose for the whole UI (decision 21, 2026-10-07, which
  reversed decision 7's "Views, not Compose"); cutesy default names deferred; the browser app
  is a first-class target with parity (decision 17); enrolment embeddings live in RAM only.
- Quote no accuracy number without its corpus caveat (§30.2); use share error, not only DER.
- When new strings are added, add German in `values-de` too; `StringResourceParityTest` (§51)
  fails the unit tests on a key, placeholder or plural-quantity mismatch and on copy that reads the
  same in both languages (allowlist in the test for words that are the same in German). The
  browser app's strings live in `web/js/i18n.js`, also both languages, without such a test.
- **No View-toolkit dependency comes back** (decision 21): not `appcompat`, not `material`, not a
  layout XML. A screen is a composable taking `MainScreenModel` or plain parameters, so the
  Paparazzi suite can render it without a ViewModel.
- Edit `docs/rationale/*.html`, never the copies under `app/src/main/assets/rationale/` or
  `web/rationale/`; rerun `app/scripts/copy_rationale.sh` and `web/scripts/copy_rationale.sh`.
- **Brand colours are derived, never typed** (§38). The owner's cross-project system (magenta, hue
  345) is described in the gitignored `BRANDING.md`, ledger outside the repo.
  `tools/brand_palette.py` generates every brand tone and checks the contrast pairs;
  `tools/render_social_card.py` derives the sharing cards from it and from the speaker palette
  (`--check` says whether the committed PNGs are current);
  `tools/speaker_palette.py --check` verifies the twelve speaker colours still agree between
  Android and the browser app, have not regressed on colour-blind separation, and that both copies
  of `INK_CROSSOVER_LUMINANCE` still equal the derivation (§38.7). Never nudge a
  single hex: if something does not fit, the system's L or C move for all six of the owner's
  projects at once. The Ampel colours of the display and the Okabe-Ito speaker eight are outside
  the brand and stay put. A visual change still needs `./gradlew recordPaparazziDebug`.

## Keeping these files honest

Earlier revisions of this file went stale twice (telling readers to redo finished work; claiming
the repo was public when it was private). Update `STATUS.md` in the same commit as the work, and
this file whenever the shape of what is done or pending changes.
