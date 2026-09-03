# Laberampel — orientation for a fresh session

Read `STATUS.md` and `DEVELOPMENT_PLAN.md` in full before doing anything else — this file is just
the pointer to them, not a replacement. `STATUS.md` is a snapshot of what exists in the code right
now; `DEVELOPMENT_PLAN.md` has the technical approach evaluation, phased roadmap, architecture, and
a decisions log (§9) recording choices already made with the project owner (Konrad). Don't re-ask
about anything already resolved in that decisions log.

## Where things actually stand (2026-09-03)

Phase 0 (repo hygiene) is partly done from a prior session that had **no Android SDK and no shell
access to this machine** — it could only stage/edit/commit individual files through a remote
bridge. That constrained what got fixed. You're presumably running with real SDK + shell access
now, which unblocks the rest of Phase 0 and beyond.

**Already done:**
- `MainActivity.kt`: permission flow now uses `registerForActivityResult` (previously called
  `requestPermissions()` but never implemented the result callback — a first "Allow" tap did
  nothing); the recording thread is tracked and interrupted in `onDestroy()` instead of leaking.
  Still a one-shot 5-second loudness probe otherwise — that's intentionally superseded by Phase 1,
  not patched further.
- `STATUS.md` and `DEVELOPMENT_PLAN.md` written and current.

**Not done yet — do these first, in order:**

1. **`git init` this repo and make the initial commit.** There was no prior session capable of
   running `git`, so there is currently no git history at all despite a `.gitignore` being present.
   Do this before touching anything else so there's a clean starting point to diff against.
2. **Move `android-ci.yml`** from `ci/android-ci.yml` (where it was parked — the remote bridge that
   built it refused to write directly into `.github/workflows/`, that path is blocked for it) to
   `.github/workflows/android-ci.yml`, its real location. Delete the `ci/` folder afterward.
3. **Verify the build actually compiles**: `./gradlew assembleDebug` and `./gradlew testDebugUnitTest`.
   Nothing in this repo has been build-verified yet — all prior edits were made without SDK access,
   by hand, matching existing APIs carefully but never compiled. Treat this as the real starting
   gate, not a formality.
4. **Decide on the AGP/Kotlin/compileSdk version bump.** Currently pinned to AGP 8.3.0 / Kotlin
   1.9.0 / compileSdk 34 (March 2024). `DEVELOPMENT_PLAN.md` Phase 0 recommends running Android
   Studio's **AGP Upgrade Assistant** (`Tools > AGP Upgrade Assistant`) now that you have a way to
   build-verify the result, rather than trusting the versions researched blind back then (AGP 9.x /
   Kotlin 2.4.0 as of a September 2026 check — re-verify current versions, don't trust that as
   still current).

After that, proceed with `DEVELOPMENT_PLAN.md` Phase 1 (continuous capture backbone / foreground
service) — see the plan for full detail, including the two-tier VAD/diarization architecture and
the offline benchmarking methodology for Phase 2's model choice.

## Constraints that still apply regardless of environment

- **No audio, features, or embeddings may ever be written to persistent storage** — this is the
  app's core privacy promise, not a nice-to-have. See `DEVELOPMENT_PLAN.md` §5 for how to verify
  it, not just assert it.
- Decisions already made (don't relitigate without a reason): speaker cap configurable, default
  ~6; minimum device tier 2023+ mid-range; strict no-export, nothing survives closing the app;
  public distribution (e.g. Play Store) is a real goal, which makes model licensing and release
  signing near-term concerns, not deferred ones.
