# Laberampel — orientation for a fresh session

Read `STATUS.md` and `DEVELOPMENT_PLAN.md` in full before doing anything else — this file is just
the pointer to them, not a replacement. `STATUS.md` is a snapshot of what exists in the code right
now, including a "What's NOT yet verified" section that is the actual current to-do list — read
that instead of trusting any to-do list duplicated here, since a copy here would drift out of date
the moment work continues. `DEVELOPMENT_PLAN.md` has the technical approach evaluation, phased
roadmap, architecture, a decisions log (§9), and — as of 2026-09-04 — a growing set of dated
backlog/writeup sections (§10 onward) covering everything built after the original 5-phase plan
was drafted. Don't re-ask about anything already resolved in §9's decisions log or in a numbered
subsection below — check there first, including whether something already marked "done" has an
open verification caveat attached (several do; that's not the same as "not done").

## Where things actually stand (last updated 2026-09-04)

Phases 0–5 each have a first pass done and verified with real on-device testing (both an
emulator and the owner's physical Pixel 10 Pro), plus a substantial amount of work beyond the
original 5-phase plan, all done the same day (2026-09-04) in one long session: a full Material 3
UI redesign, a bare-minimum automated test suite, a real app icon, editable speaker labels, and —
the big one — the long-deferred AGP/Kotlin/Gradle version bump, which surfaced a genuinely serious
new finding (16KB page-size incompatibility) that was then fixed the same day (§13) by pinning
`onnxruntime-android` to a specific version chosen empirically, not just bumped blindly — the
newer 1.29.0 turned out to introduce its own real privacy regression (a bundled Microsoft
telemetry SDK writing a file to the cache dir) that `PrivacyStorageAuditTest` caught. Full detail
is in `STATUS.md` and `DEVELOPMENT_PLAN.md` §10–§13 — read those, not just this paragraph, and
check `git log` yourself for the exact current commit history rather than trusting any count or
list hardcoded here.

**Read this reminder before repeating it**: an earlier revision of this file sat stale for about a
day, telling readers to redo Phase 0 work that had already happened, because the file wasn't
updated after real progress was made. This file was substantially rewritten on 2026-09-04
specifically to fix that — if you do substantial work in a future session, update `STATUS.md` (the
detailed record) and, if the *shape* of what's done/pending changed enough to make this
orientation paragraph wrong, update this file too, in the same commit as the work.

**Known-current gaps** (cross-check against `STATUS.md`'s own list before acting, since that file
is the one being kept current — this is a compressed pointer, not the authoritative list):
- Automated UI testing is bare-minimum only (§10.1): a real-session Espresso test,
  rotation/config-change survival, and a Paparazzi screenshot matrix are all still open.
- Battery/thermal profiling across a full real session hasn't been run.
- No labeled-output regression test for diarization *accuracy* exists (VAD parity is tested;
  clustering correctness isn't — `PrivacyStorageAuditTest` only checks that the pipeline runs and
  touches no disk, not that its output is correct).
- No release keystore generated yet (deliberately deferred, owner's explicit choice — a scaffold
  exists, see `app/keystore.properties.example`).
- The `strings.xml` locale mix (one untranslated German string next to otherwise-English text) is
  explicitly deferred by the owner until just before the Play Store listing work starts, not now.
- Cross-session speaker re-identification (§11.2) is flagged, not built, and needs an explicit
  privacy-policy decision from the owner first — it genuinely conflicts with the app's current
  "nothing survives closing the app" guarantee. Don't build it without that conversation happening.

## Constraints that still apply regardless of environment

- **No audio, features, or embeddings may ever be written to persistent storage** — this is the
  app's core privacy promise, not a nice-to-have. `DEVELOPMENT_PLAN.md` §5 says how to verify it,
  not just assert it; `PrivacyStorageAuditTest` (instrumented test) does exactly that and passes —
  keep it passing as the pipeline changes. Editable speaker labels (§11.1) are in-memory only and
  don't touch this guarantee; cross-session speaker persistence (§11.2) would, which is exactly
  why it's gated on an explicit decision rather than just built.
- Decisions made with the owner, current as of `DEVELOPMENT_PLAN.md` §9 (check there for the
  authoritative, occasionally-revised version): speaker count is user-provided or defaulted to 3
  at session start (not an auto-discovered cap); minimum device tier 2023+ mid-range; strict
  no-export, nothing survives closing the app; public distribution (e.g. Play Store) is a real
  goal; fairness indicator uses per-speaker distinguishing colors, not a literal red/yellow/green
  traffic light (§9 decision 5) — this also shaped the app icon design (§10.3).
- Build tooling is current as of 2026-09-04: AGP 9.3.0, Kotlin 2.4.10 (AGP's built-in Kotlin
  support — there's no separate `org.jetbrains.kotlin.android` plugin applied anymore, don't
  re-add it), Gradle 9.7.1, compileSdk 37/targetSdk 36, Java/Kotlin target 21. Building locally
  needs a **full JDK, not just a JRE** — this machine's `java-17`/`java-21` installations turned
  out to be JRE-only (no `javac`), which newer Gradle now validates eagerly and fails on; building
  with `JAVA_HOME` pointed at a full JDK (this session used `java-25-openjdk-amd64`) worked fine
  targeting the Java 21 bytecode level configured above. Check what's actually a full JDK on
  whatever machine you're on (`ls $JAVA_HOME/bin/javac`) before assuming a JDK-named directory is
  one. See `DEVELOPMENT_PLAN.md` §12 for the full migration writeup, including what broke and why.
- **`onnxruntime-android` is explicitly pinned to 1.28.0 in `app/build.gradle.kts`/
  `gradle/libs.versions.toml`, overriding the version android-vad's silero AAR would otherwise
  pull in transitively — don't "helpfully" bump this to latest without reading
  `DEVELOPMENT_PLAN.md` §13 first.** 1.28.0 was chosen empirically as the newest version that is
  both 16KB-page-size-aligned and free of a bundled Microsoft telemetry SDK that the very next
  version (1.29.0) turned out to add — that SDK writes a file to the app's cache dir on init,
  which is a real, `PrivacyStorageAuditTest`-catching violation of the core privacy guarantee
  below, and the public API to disable it (`OrtEnvironment.setTelemetry(false)`) does not actually
  prevent that file from being created. If a future onnxruntime-android bump is ever wanted, redo
  the empirical check §13 describes (`readelf` for alignment, `strings ... | grep mat-debug` for
  the telemetry SDK) rather than trusting either a version number or the public telemetry-toggle
  API.
