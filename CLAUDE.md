# Laberampel — orientation for a fresh session

Read `STATUS.md` and `DEVELOPMENT_PLAN.md` in full before doing anything else — this file is just
the pointer to them, not a replacement. `STATUS.md` is a snapshot of what exists in the code right
now, including a "What's NOT yet verified" section that is the actual current to-do list — read
that instead of trusting any to-do list duplicated here, since a copy here would drift out of date
the moment work continues (see the note below about exactly that having happened once already).
`DEVELOPMENT_PLAN.md` has the technical approach evaluation, phased roadmap, architecture, and a
decisions log (§9) recording choices already made with the project owner (Konrad). Don't re-ask
about anything already resolved in that decisions log — and note decision 1 (speaker count) was
**revised** on 2026-09-03 from the original "~6, auto-discovered" to "user provides or accepts a
default expected speaker count at session start, default 3" — read §9 itself, not a summary of it,
since it's been revised at least once already.

## Where things actually stand (last updated 2026-09-04)

Phases 0 through 5 have a first pass done, verified with real on-device testing (including a live
multi-person session on the owner's physical Pixel 10 Pro) and a clean, phase-organized git history
(`git log` — check the current count and latest subject yourself rather than trusting a number
hardcoded here, which is exactly the staleness trap described below). Full detail, including
exactly what's proven vs. not, is in `STATUS.md` — read it rather than trusting the paragraph above
as more than an orientation pointer.

This file itself is a case study in why: an earlier revision of this file (2026-09-03) said Phase 0
was only "partly done" and listed `git init`, moving the CI workflow, and build verification as the
next steps for whoever picked this up with real SDK/shell access. All of that happened in the very
next session and this file was never updated to say so — so for about a day it sat here actively
telling readers to redo work that was already done. Don't let that happen again: if you do
substantial work in a session, update `STATUS.md` (the detailed record) and, if the *shape* of
what's done/pending changed enough to make this orientation paragraph wrong, update this file too.

**Known-current gaps** (cross-check against `STATUS.md`'s own list before acting, since that file
is the one being kept current):
- AGP/Kotlin/compileSdk bump still deferred (pinned to AGP 8.3.0 / Kotlin 1.9.0 / compileSdk 34).
- Battery/thermal profiling across a full session not yet run.
- No labeled-output regression test for diarization accuracy (VAD parity is tested; clustering
  correctness isn't).
- No release keystore generated yet (deliberately deferred, owner's choice).
- Phase 5 changes (settings dialog, accessibility fixes) are installed and launch cleanly on the
  physical device, but the settings dialog itself and the TalkBack fix haven't been visually
  confirmed by the owner yet (device was locked at verification time).
- **New 2026-09-04, not started**: automated UI testing (currently zero) and a critical UI/design
  review (owner feedback: current UI isn't good, e.g. a real settings-button overlap bug) — full
  backlog in `DEVELOPMENT_PLAN.md` §10. Partly sourced from `HOW-TO-ANDROID-ONNX.md`, an
  owner-provided reference doc at the project root that is **untracked** (not yet decided whether
  to commit it) — read it directly, don't rely only on §10's summary of it.

## Constraints that still apply regardless of environment

- **No audio, features, or embeddings may ever be written to persistent storage** — this is the
  app's core privacy promise, not a nice-to-have. `DEVELOPMENT_PLAN.md` §5 says how to verify it,
  not just assert it; `PrivacyStorageAuditTest` (instrumented test) now does exactly that and
  passes — keep it passing as the pipeline changes.
- Decisions made with the owner, current as of `DEVELOPMENT_PLAN.md` §9 (check there for the
  authoritative, occasionally-revised version): speaker count is user-provided or defaulted to 3
  at session start (not an auto-discovered cap); minimum device tier 2023+ mid-range; strict
  no-export, nothing survives closing the app; public distribution (e.g. Play Store) is a real
  goal; fairness indicator uses per-speaker distinguishing colors, not a literal red/yellow/green
  traffic light.
