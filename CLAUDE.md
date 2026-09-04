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
emulator and the owner's physical Pixel 10 Pro), plus two substantial waves of work beyond the
original 5-phase plan, both done 2026-09-04. The first wave: a full Material 3 UI redesign, a
bare-minimum automated test suite, a real app icon, editable speaker labels, and the long-deferred
AGP/Kotlin/Gradle version bump, which surfaced a genuinely serious new finding (16KB page-size
incompatibility) fixed the same day (§13) by pinning `onnxruntime-android` to a version chosen
empirically, not just bumped blindly. The second wave, later the same day, worked through the
resulting "suggested next steps" list end to end: the rest of automated UI testing (§10.1 — a
real-session test, a rotation/config-change survival test that found and fixed a real bug, and a
Paparazzi screenshot matrix), a labeled diarization-accuracy regression test against real AMI
meeting audio (§6), the `strings.xml` locale-mix fix (§10.2), and — the big one, after an explicit
design conversation with the owner rather than being silently built — cross-session speaker
re-identification (§11.2), which narrowed the core privacy guarantee in one deliberate, documented
way (see below) rather than relaxing it wholesale. Battery/thermal profiling and the release
keystore/Play Console work were explicitly held back this pass at the owner's request, with
ready-to-run prep left in place (§14) rather than either being done or left as a bare TODO. A third
wave, still the same day: a pre-publication audit (clean — see §15), MIT licensing plus an in-app
"Open source licenses" screen (owner's explicit choices), and then the repo actually going public
at `https://github.com/konradvoelkel/laberampel` with a first alpha release, `v0.1.0-alpha`
(debug APK, no keystore needed for that) — see §16. That also produced this project's first real
CI run ever (the workflow existed since Phase 0 but had nothing to push to before now), which found
and fixed two genuine, previously-latent bugs in `android-ci.yml` — worth knowing about before
assuming CI has ever meaningfully validated anything before this pass. Full detail is in
`STATUS.md` and `DEVELOPMENT_PLAN.md` §10–§16 — read those, not just this paragraph, and check
`git log`/`git remote -v` yourself for the exact current state rather than trusting any count or
list hardcoded here.

**Read this reminder before repeating it**: an earlier revision of this file sat stale for about a
day, telling readers to redo Phase 0 work that had already happened, because the file wasn't
updated after real progress was made. This file was substantially rewritten on 2026-09-04
specifically to fix that — if you do substantial work in a future session, update `STATUS.md` (the
detailed record) and, if the *shape* of what's done/pending changed enough to make this
orientation paragraph wrong, update this file too, in the same commit as the work.

**Known-current gaps** (cross-check against `STATUS.md`'s own list before acting, since that file
is the one being kept current — this is a compressed pointer, not the authoritative list):
- Battery/thermal profiling across a full real session hasn't been run — deliberately held back
  this pass; procedure is ready to go, see `DEVELOPMENT_PLAN.md` §14.1.
- No release keystore generated yet (deliberately deferred, owner's explicit choice — a scaffold
  exists, see `app/keystore.properties.example`, and a Play Store checklist + a draft
  `PRIVACY_POLICY.md` are ready for whenever this is picked up, see §14.2).
- The on-device remember/forget tap-through for §11.2 (fingerprint icon → consent dialog → saved
  profile) hasn't been manually verified on a live session yet — same "emulator has no mic"
  limitation §11.1's own rename-dialog interaction already had, not new. Worth checking together
  next real live test session.
- A friend/family test session beyond the owner's own test is still open (Phase 3's stated exit
  criterion is technically met, but nobody besides the owner has tried it) — now actually possible
  via the published `v0.1.0-alpha` release, not just hypothetical.
- The repo has a real remote now: `origin` → `https://github.com/konradvoelkel/laberampel`
  (public), local `master` tracks `origin/main`. `gh` is authenticated as the owner. Don't assume
  a fresh session starts with no remote the way earlier sessions did — check `git remote -v`
  first, since pushing is a real publish action requiring the owner's explicit go-ahead per
  session, not something a general "the repo is public now" fact from a past session authorizes
  on its own.

## Constraints that still apply regardless of environment

- **No audio may ever be written to persistent storage, full stop.** This is the app's core
  privacy promise, not a nice-to-have. `DEVELOPMENT_PLAN.md` §5 says how to verify it, not just
  assert it; `PrivacyStorageAuditTest` (instrumented test) does exactly that for the ordinary
  VAD→embedding→clustering→aggregation pipeline and passes — keep it passing as the pipeline
  changes. Editable speaker labels (§11.1) are in-memory only and don't touch this guarantee.
  **Narrowed 2026-09-04, deliberately, with the owner's explicit sign-off (§9 decision 6, §11.2):**
  a speaker's voice *embedding* may now be persisted, but only through one single, explicit,
  consent-gated path — a person using the app tapping "Remember this speaker" and confirming the
  consent dialog, never automatically. That path (`SpeakerProfileStore`) is capped at 8 profiles,
  encrypted at rest under a Keystore-backed key, stored where the OS itself excludes it from
  backups, and auto-expires after 5 days unseen. Nothing else changed: this is one narrow,
  deliberately-designed exception, not a general relaxation — don't treat its existence as license
  to persist anything else (raw audio, per-session-only embeddings for a speaker nobody chose to
  remember, etc.).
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
