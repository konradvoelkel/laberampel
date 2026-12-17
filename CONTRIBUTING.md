# Contributing

Thanks for looking. Laberampel is a small, opinionated project: contributions that keep its
promises are welcome, ones that bend them are not. Please open an issue before a larger change, so
nobody builds something that cannot be merged.

## What cannot be merged

These are product decisions, not oversights (the reasons are in
[DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) §9 and §31):

- Anything that needs the `INTERNET` permission, any network call, analytics or crash reporting.
- Anything that writes audio to storage, or persists voice data outside the consented
  remembered-speaker store.
- Exporting or uploading sessions, and recording consented group sessions for evaluation.
- A View-based UI (appcompat, Material Components, layout XML): the Android UI is Jetpack Compose.
- A traffic-light colour scheme in the fairness display.

## Getting started

[README.md](README.md) ([Deutsch](README.de.md)) has the setup, the build and test commands, and the
list of invariants with what enforces each. [CLAUDE.md](CLAUDE.md) is the long orientation:
environment traps, the checksum ritual for dependency bumps, the constraints that always apply.

## Before you open a pull request

- The relevant checks pass locally: `./gradlew assembleDebug lintDebug testDebugUnitTest` for
  Android (lint warnings are errors), `cd web && npm test` for the browser app, and `pytest` in
  `research/` for the harness. CI runs all of them plus ruff, ShellCheck, ESLint, actionlint and
  ktlint, and the instrumented suite on an emulator.
- **The same algorithm lives in Kotlin, JavaScript and Python.** A change to clustering,
  segmentation or feature extraction goes into all three; the parity tests tell you if they drifted.
- New user-facing strings need German as well (`values-de/strings.xml`, `web/js/i18n.js`).
- A deliberate visual change needs `./gradlew recordPaparazziDebug`, with the new goldens in the
  pull request.
- A dependency bump regenerates `gradle/verification-metadata.xml` from an empty Gradle home; see
  CLAUDE.md. A checksum that changes for an unchanged version is an incident, not something to
  regenerate away.
- Edit `docs/rationale/*.html` and rerun the copy scripts, never the copies. Brand and speaker colours
  are derived by `tools/`, never typed as hex values.
- Say in the pull request what you ran and what you could not (no microphone on the emulator, no
  physical phone).

## Pull requests from forks

CI for a first-time contributor's pull request waits for the maintainer's approval; that is a GitHub
setting, not a judgment. By contributing you agree that your contribution is licensed under the
repository's MIT licence ([LICENSE](LICENSE)); there is no CLA.

## Reports, questions, ideas

Issues are open for bugs, accuracy problems (please say which kind of voices, room and device) and
ideas. For a security problem use [SECURITY.md](SECURITY.md) instead. Other contact:
kontakt@laberampel.de. German and English are both fine.

## About the tooling

The repository was developed with an AI coding assistant, and its working notes (`CLAUDE.md`,
`STATUS.md`, `DEVELOPMENT_PLAN.md`) are part of it. You are welcome to use such tools too; you remain
responsible for what you submit, and the checks above apply to it all the same.
