# Laberampel

**English** · [Deutsch](README.de.md)

On-device speaking-time fairness meter: it listens to a conversation, tells the voices apart, and
shows live how the talking time and the number of turns are shared. Android app (Kotlin, Jetpack
Compose) and browser app (static ES modules) run the same pipeline; a Python harness measures how
well it works. Users start at <https://laberampel.de>; this file is for people working on the code.

The constraints that shape everything: **no network permission** in the Android app, **no audio on
disk**, nothing persisted except opt-in, consented, encrypted voice embeddings
([PRIVACY_POLICY.md](PRIVACY_POLICY.md)). Both are enforced by the build and by tests, not by
convention (see [Invariants](#invariants-and-who-enforces-them)).

## How it works

```
mic 16 kHz ─► VAD (Silero) ─► SegmentAccumulator ─► SpeakerEmbedder ─► OnlineClusterer ─┐
                                 speech runs →        ERes2Net via       cosine, leader-   │ slot per
                                 short segments       sherpa-onnx        follower, no      │ voice
                                                                         lookahead         ▼
              SessionClusterer (periodic global re-clustering) ─► SpeakerTimeAggregator + TurnTracker
              BlendedSlotDetector, AdultChildClassifier (logistic regression on the embedding)
                                         ▼
                      SessionState ─► MainViewModel ─► Compose screens / ring / list
```

- The Android pipeline lives in `app/src/main/java/com/example/laberampel/`, driven by
  `AudioCaptureService` (a foreground service). `MainViewModel` is a coordinator over
  `SessionState`, `SpeakerIdentities`, `Settings` and interfaces for the profile store, strings and
  recorder, so it is a plain JVM test subject; screens render through the `MainScreenModel`
  interface.
- **The same algorithms exist three times**: Kotlin (`app/`), JavaScript (`web/js/pipeline/`) and
  Python (`research/src/laberampel_research/`). They are kept honest by fixtures and parity tests,
  not by sharing code: a change to the clustering, the segmenting or the feature extraction goes
  into all three, and the parity tests say when they drifted.
- Modes: *Voices* (who talks how much), *Adults vs children*, *Level only* (no speaker embeddings at all).
  The speaker-count setting is a prior (default 3), not a hard limit. The similarity threshold is
  the bar to join an existing speaker: **up splits voices, down merges them**.

## Repository map

| | |
|---|---|
| `app/` | Android app. `src/main` (pipeline and Compose UI), `src/test` (JVM unit and Paparazzi tests), `src/androidTest` (instrumented), `src/sharedTest` (fakes and `PreviewMainModel`, compiled into both suites), `scripts/` (vendored-deps fetch, release driver). |
| `web/` | Browser app, no build step. `js/pipeline` is the port of the Android pipeline, `test/` runs under Node. |
| `research/` | Python harness: corpora, evaluation scripts, the accuracy writeups in `results/`, classifier training, model provenance. Corpora are not in the repo. |
| `site/` | Builds and deploys laberampel.de (landing page, policy, rationale, browser app, downloads). |
| `docs/rationale/` | The page explaining what the display means; copied into the app assets and the web app by scripts, edit only here. |
| `tools/` | Brand palette, speaker palette checks, sharing-card renderer. |
| `store_listing/` | Play listing drafts and screenshots. |

## Setup

Needs JDK 25 (the Gradle daemon is pinned to it by `gradle/gradle-daemon-jvm.properties`),
Android SDK platform 37.1 and build-tools 36.0.0. Third-party binaries are **not committed**; the
fetch scripts download them and check a pinned SHA-256:

```bash
app/scripts/fetch_vendored_deps.sh   # speaker model, sherpa-onnx native libraries
web/scripts/fetch_vendored_deps.sh   # onnxruntime-web, ONNX models
```

## Build and test

| Layer | Command | Needs |
|---|---|---|
| Android build, lint (warnings are errors), JVM unit tests, Paparazzi screenshots | `./gradlew assembleDebug lintDebug testDebugUnitTest` | |
| Re-record screenshot goldens after a deliberate visual change | `./gradlew recordPaparazziDebug` | |
| Instrumented suite (46 tests: Compose UI with accessibility checks, privacy audit, permission allowlist, accuracy and parity fixtures) | `./gradlew connectedDebugAndroidTest` | emulator or device; uninstall any release-signed build first |
| R8-minified release build driven through every screen | `./gradlew assembleRelease && app/scripts/drive_release.sh` | device or emulator |
| Browser app unit and parity tests | `cd web && npm test` | `web/vendor/` fetched |
| Browser app in a browser | `cd web && npm run serve`, open `localhost:8765` | |
| Python harness | `cd research && PYTHONPATH=src .venv/bin/python -m pytest tests/` | Python 3.13 venv, see [research/README.md](research/README.md) |

CI (`.github/workflows/android-ci.yml`) runs on GitHub's `ubuntu-latest` for pushes and pull requests to
`main` (not for docs-only changes): linters (ruff, ShellCheck, ESLint, actionlint, ktlint), the browser
app's and the harness's tests plus the palette checks, Android lint with the unit tests and
`assembleDebug`, and the instrumented suite. `cold-verify.yml` rebuilds everything weekly without
caches. Actions are pinned by commit SHA.

## Invariants, and who enforces them

| Invariant | Enforced by |
|---|---|
| No `INTERNET` permission, no new permission or ContentProvider unnoticed | a build-time allowlist in `app/build.gradle.kts`, `ManifestPermissionsTest` |
| No audio, and nothing but the consented embedding store, on disk | `PrivacyStorageAuditTest` over the whole data directory |
| The browser app's source has no external URL, no network API beyond same-origin `fetch`, no storage outside `settings.js`, and keeps its CSP | `web/test/no_network.test.mjs` (a static scan) |
| onnxruntime's telemetry cannot start | manifest removals plus `ORT_DISABLE_TELEMETRY=1`, held by tests; the Python wheel sets it on import |
| Dependencies are what was reviewed | `gradle/verification-metadata.xml`, the fetch scripts' checksums |
| Same behaviour in Kotlin, JS and Python | the fixture parity tests under `app/src/androidTest`, `web/test`, `research/tests` |
| English and German strings agree | `StringResourceParityTest` (Android); `web/js/i18n.js` has no such test |
| Brand and speaker colours are derived, not typed | `tools/brand_palette.py`, `tools/speaker_palette.py --check` |

## Contributing

Read [CLAUDE.md](CLAUDE.md) first: despite the name it is the contributor orientation (constraints,
environment traps, the checksum ritual for dependency bumps). Decisions are logged in
[DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md); its section numbers are cited from code comments, so
check the relevant section before changing something it settles. [STATUS.md](STATUS.md) is the
current state and the list of what is not verified yet.

Some rules that will bite you: a dependency bump regenerates the verification metadata from an
empty Gradle home; new user-facing strings need German too; a visual change needs
`recordPaparazziDebug`; edit `docs/rationale/*.html` and rerun the copy scripts rather than the
copies. The repository was developed with an AI coding assistant, and its working notes are part of it.

## Licence

MIT, see [LICENSE](LICENSE). Third-party code, models and test audio keep their own licences:
[app/THIRD_PARTY_PROVENANCE.md](app/THIRD_PARTY_PROVENANCE.md),
[web/THIRD_PARTY_PROVENANCE.md](web/THIRD_PARTY_PROVENANCE.md), `research/models/PROVENANCE*.md`,
and the `*_ATTRIBUTION.md` files next to the audio fixtures (AMI Meeting Corpus, CC BY 4.0). The
speaker-embedding model is 3D-Speaker's ERes2Net, Apache-2.0, credited in the app's licence list.
Contact: kontakt@laberampel.de. See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).
