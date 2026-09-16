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

## Where things actually stand (last updated 2026-09-16)

Phases 0–5 each have a first pass done and verified with real on-device testing (both an
emulator and the owner's physical Pixel 10 Pro), plus several substantial waves of work beyond the
original 5-phase plan. 2026-09-04's waves: a full Material 3 UI redesign, a bare-minimum automated
test suite, a real app icon, editable speaker labels, the AGP/Kotlin/Gradle version bump (which
surfaced and same-day-fixed a 16KB page-size incompatibility, §13), the rest of automated UI
testing (§10.1), a labeled diarization-accuracy regression test (§6), a `strings.xml` fix (§10.2),
cross-session speaker re-identification after an explicit design conversation with the owner
(§11.2, which narrowed the core privacy guarantee in one deliberate way, see below), a
pre-publication audit (§15), MIT licensing + an in-app licenses screen, the repo getting a real
remote and a first alpha release `v0.1.0-alpha` (§16), this project's actual first CI run (which
found and fixed two real bugs in `android-ci.yml`), and — from real mixed-use feedback the alpha
release enabled — a root-caused (not guessed) fix for phantom near-empty speaker rows, plus a
disproven hypothesis about segment length worth not silently re-trying (§17).

**2026-09-05**: a scheduled cloud research task concluded stereo/multi-mic positional tracking for
speaker disambiguation isn't worth pursuing (§18 — the phone's own mics can't do useful
direction-of-arrival estimation). Then a larger owner-requested pass: the clustering threshold is
now live-adjustable during a running session via a hand-drawn rotary knob, replacing the flat
slider; per-speaker color is now configurable and persists forever once a speaker is remembered
(a related gap fixed alongside: remembered speakers' names weren't actually auto-restoring on
re-match either, §19); a debug-build-only battery/thermal logger was added, structurally
(source-set, not flag) excluded from release (§20); a real launcher-icon seam bug was found and
fixed, with dependent store assets regenerated (§21); a test-data calibration plan was prepared
(§22); and a bespoke-smaller-model discussion was recorded as an open question, not a decision
(§23). An emulator was then spun up to actually verify §19/§20 rather than leave it unverified —
found and fixed a real pre-existing test break, added targeted tests, 18 instrumented + 32 unit
tests passing (§24). **Owner then confirmed on the physical device**: the rotary knob "feels
good," the color picker "works," and the icon "looks good enough now." **A further real bug** the
owner found: a noise/echo blip mistaken for a speaker used to permanently occupy a slot for the
rest of the session — fixed (a near-empty slot can now be reclaimed by a genuinely new voice, never
a remembered-but-not-yet-heard one), thoroughly unit-tested (41 unit tests total), §25. **The
test-data calibration plan (§22) was then actually run** at the owner's explicit go-ahead: the AMI
fetch pulled 6 more meetings (9 total, 674MB), and the threshold sweep ran against all of them —
along the way the Python research harness's `onnxruntime` pin was bumped from a stale 1.16.3 to
the app's actual current 1.28.0 (owner's explicit preference: exact match with the app, not the
old pin), with VAD parity re-confirmed exact (625/625 frames) before trusting anything built on
top of it — see §22 for the actual resulting numbers. **This file and `DEVELOPMENT_PLAN.md` were
both substantially trimmed the same day** (owner's explicit request, to save tokens): historical,
fully-superseded implementation narrative was cut from the earlier dated sections, while
decisions, warnings, and anything still load-bearing were kept — if a past session's account of
some already-done work reads as unusually terse now, that's why; check `git log`/actual code for
color, not a missing detail. Two of the owner's own old student theses were reviewed for prior art
(§26), surfacing pyannote's own ~15.9% DER benchmark against Laberampel's measured 28.9% and a
documented TorchScript/PyTorch-Lightning export dead end. A follow-up chat dug into *why* that gap
exists and produced a full ordered implementation plan for closing part of it (§27, nothing
implemented; superseded in ordering by §29 two days later, see below). Full detail is in
`STATUS.md` and `DEVELOPMENT_PLAN.md` §17–§29.

**2026-09-07**: an `/architecture` review flagged two things, both fixed the same day
(`DEVELOPMENT_PLAN.md` §28): a real drift risk between the "Remember this speaker" consent dialog's
"5 days" wording and `SpeakerProfileStore`'s actual retention constant (now structurally impossible
to drift — the string is formatted from `SpeakerProfileStore.RETENTION_DAYS` at display time), and
a consolidated cross-reference table for the diarization/slot-behavior tunables scattered across
`OnlineClusterer`/`SegmentAccumulator`/`AudioCaptureService`/`MainActivity`, documenting what's
empirically known about how they interact before §27 Thread B adds more of them. No defaults or
behavior changed beyond the consent string. **Later the same day**, the owner asked what it takes
to reach an actually working product (near-accurate shares for ~5 people, an "Apple-style clear"
screen); the answer is a full product plan, `DEVELOPMENT_PLAN.md` §29, which **supersedes §27's
ordering** — §27's threads live on inside §29.4 W1/W2. It rests on a new same-day measurement
(§29.2): global re-clustering of the same embeddings beats the shipped online clusterer only
modestly on the product metric, and the table-mic condition is bad regardless of clusterer, so
segmentation/input quality comes first. A per-speaker share-error metric (`research/.../
share_error.py`) now exists; use it, not only DER, for any accuracy claim from here on.

**2026-09-09**: the evaluation data stopped being AMI-only (`DEVELOPMENT_PLAN.md` §30). Three
corpora were fetched with Python-only scripts and scored by one script alongside a re-indexed AMI:
**ICSI** (6 real 5-7 person meetings), **AISHELL-4** (6 sessions of a real 8-mic array *on a
meeting table*, 5-7 speakers) and **LibriCSS** (8 sessions of loudspeaker replay into a real room,
8 speakers) -- 38 sessions, 17.7 h, results in `research/results/external_corpora.md`. The two
findings that should change what happens next: on a **real table array** with 5-7 people the app
scores 4.9 pp mean share error against AMI's ceiling-array 5.2 pp with four, so §29.7's "the AMI
array may be the wrong proxy" worry resolves in the reassuring direction; and **room size** is the
biggest predictor on far-field audio (1.0-2.6 pp small rooms vs 4.8-8.8 pp medium/large), which is
an input-path/product-guidance lever, not a clustering one. Overlap barely moves the product metric
(LibriCSS 0-40 %: 1.9-3.5 pp) though it does move DER -- a second independent strike against §29.4
W1.2's premise. Don't quote any of these numbers without their corpus caveat: ICSI is a clean
close-talk mixdown, AISHELL-4 is Mandarin under an English embedding model, LibriCSS is replayed
read speech rather than conversation (each `research/data/<corpus>/PROVENANCE.md` states its own).

**2026-09-09, later**: the backlog those corpora unblocked was worked through (§30.8). Three
findings change what to do next. (1) **The VAD is where far-field speech is lost** -- 71.2 % speech
recall on a real table array vs 95.9 % close-talk -- so input quality, not clustering, is the lever,
and the aggressive VAD modes are a trap (54 %, 36 %). (2) **3D-Speaker's ERes2Net beats the shipped
TitaNet-small** on far-field while being 12 MB smaller, but shipping it would **invalidate every
remembered speaker profile**, so it is an explicit owner decision, not a silent upgrade. (3)
**Accuracy does not decay with session length**; §30.5's "long-session outlier" is really a
re-clustering failure that appears within 15 minutes on some sessions -- still open. Also shipped:
the W3 remainder (count chips, before/after states, landscape, dimming, plain-language copy), a
five-speaker on-device share-error test, and a debug-only capture-source switch so W1.4's on-device
half needs no new build. 20 instrumented tests, 53 unit, 45 research-harness.

**2026-09-09, third pass -- the embedding model changed** (§30.9). The app bundles 3D-Speaker's
ERes2Net now, not TitaNet-small: better on far-field, 12 MB smaller, on-device five-speaker share
error 6.4 -> 5.4 pp. Four consequences a fresh session must know. (1) **Remembered speakers are
stamped with the model that produced them** and purged on mismatch -- never compare embeddings
across models, and never "restore" old profiles. (2) **ERes2Net returns NaNs for too-short
segments** where TitaNet refused; both wrappers reject non-finite vectors and there are tests, so
don't remove those guards. (3) **`AudioCaptureService.RECLUSTER_WHOLE_SESSION` is now false** --
whole-session re-clustering roughly doubles share error at 5-7 speakers with this model, though it
still wins at eight; the owner has been asked to sanity-check this reversal of §29.4 W2. (4) The
clustering threshold stayed 0.4, measured, because ERes2Net is much less threshold-sensitive. The
harness follows the app: `speaker_embedding.py` (was `titanet_embedding.py`) defaults to the shipped
model and embedding caches are keyed by model name -- a flat cache would silently serve the old
model's vectors.

**2026-09-10 -- children's voices are the app's hardest real case** (§30.10). A field report (the
owner's ten-year-old twins merged into one speaker) turned up two things. First, a copy bug from
§30.8: the threshold hint had the direction backwards. **The threshold is the bar to *join* an
existing speaker -- up splits, down merges** -- so anyone debugging a "two people counted as one"
report should raise it, never lower it. Second, measured on speechocean762 (CC BY 4.0, children and
adults recorded alike, none of them twins): two unrelated ten-year-olds merge at roughly three times
the rate of two unrelated adults at the shipped 0.4, and mixed gender does not help before puberty.
0.5-0.55 is the band for a room of children; the 0.4 default stays because it is right for adults.
Don't re-derive this from scratch -- `results/child_voice_separability.md` has the numbers, and
whether the app should *detect* this case is an open design question the owner has not answered.

**2026-09-10, second pass -- blended-row detection shipped** (§30.11). The app flags a speaker row
that looks like two people ("Might be two people..."), using `BlendedSlotDetector`: split the slot's
embeddings in two, score `(half cohesion) - (similarity between halves)`, fire above 0.10. Measured
79 % caught / 1 % false alarms. It is **advisory only** -- nothing in the pipeline reacts, and a flag
is never withdrawn mid-session by design. Detection is weak when one of the two people contributes
only a little of the row, so absence of a flag certifies nothing. A methodology warning worth
inheriting: the first measurement labelled every pipeline-produced slot as a correct negative, which
filed true positives as false alarms -- score detectors against ground truth, never against the
system under test.

**2026-09-16 -- Play Console prep** (§14.2, 2026-09-16 block): the owner now has a Play developer
account. Three things Play would have rejected were fixed: `applicationId` (was `com.example.*`,
now `de.konradvoelkel.laberampel` — permanent, `namespace` unchanged), the store screenshots
(retaken the same day against the current UI as unedited emulator renders at 1344x2680, 24-bit RGB), and
`versionName` (`0.1.0`, was `1.0`). `store_listing/LISTING.md`'s data-safety draft was corrected:
by Play's definition on-device-only processing/storage is *not* "collection", so the honest answer
is most likely "does not collect". `versionCode` must increase with every upload from here on.

**2026-09-15 -- APK size** (§30.12): release is R8-minified and split per ABI. Install
`app/build/outputs/apk/{debug,release}/app-arm64-v8a-*.apk` on the Pixel (78 MB release, 91 MB
debug), not the 205 MB universal. `proguard-rules.pro` keeps `com.k2fsa.sherpa.onnx.**` and
`ai.onnxruntime.**` whole because the JNI side resolves them by name -- don't "tidy" those rules,
and remember the instrumented suite tests *debug*, so any change to R8 rules needs the release
build driven on the emulator again (the procedure is in §30.12).

**Read this reminder before repeating it**: an earlier revision of this file sat stale for about a
day, telling readers to redo Phase 0 work that had already happened, because the file wasn't
updated after real progress was made. A later revision separately claimed the repo had gone public
when `gh api` later showed it was actually still private (a `git ls-remote` success had been
mistaken for proof of public access — it just meant locally-authenticated credentials worked) —
that's fixed below, but stands as a second concrete example of why this file needs updating in the
same commit as the work, not from memory of what a past session intended. If you do substantial
work in a future session, update `STATUS.md` (the detailed record) and, if the *shape* of what's
done/pending changed enough to make this orientation paragraph wrong, update this file too.

**Known-current gaps** (cross-check against `STATUS.md`'s own list before acting, since that file
is the one being kept current — this is a compressed pointer, not the authoritative list):
- Battery/thermal profiling across a full real session hasn't been run — the logging mechanism
  itself now exists, is release-excluded, and is verified to actually write its CSV file/header on
  a real emulator (§20, `BatteryThermalProfilerTest`, 2026-09-05) — but no field-test session has
  actually been logged and analyzed yet; procedure is in `DEVELOPMENT_PLAN.md` §14.1.
- ~~No release keystore generated yet~~ — it exists since 2026-09-07 (§14.2), and since
  2026-09-16 the owner has a Play developer account, the `applicationId` is
  `de.konradvoelkel.laberampel` (Play refuses `com.example.*`; the Kotlin `namespace` stays
  `com.example.laberampel` on purpose), and a signed AAB builds. What's left is owner-side: back
  up the keystore, host the privacy policy at `laberampel.konradvoelkel.de/privacy`, and drive
  Play Console — the exact remaining list is in §14.2's 2026-09-16 block. **Never change the
  `applicationId` again** once anything has been uploaded.
- An emulator **is** available and usable in this environment — an AVD (`Pixel_9_Pro_XL`, API 36,
  `google_apis_playstore/x86_64`) already exists under `~/.android/avd`;
  `/home/konrad/Android/Sdk/emulator/emulator -avd Pixel_9_Pro_XL -no-window -no-audio
  -no-boot-anim -gpu swiftshader_indirect` boots it headlessly (`/dev/kvm` access works without
  further setup despite the current user not visibly being in the `kvm` group — an ACL grants it),
  then `adb wait-for-device` plus polling `adb shell getprop sys.boot_completed` for `1` confirms
  it's ready, typically well under a minute. Don't assume "no device available" without actually
  trying this first. It has no microphone, though, so real-audio checks still need the owner's
  physical device (connectable over wireless debugging — `adb connect <ip>:<port>` once the owner
  gives you the address/port from Settings → Developer options → Wireless debugging).
- On-device interaction checks still open: the noise-slot-eviction fix (§25) and the remembered-
  speaker real-voice round-trip (§11.2) both genuinely need a real device and real distinct human
  voices, not just automated tests. The knob/color-picker feel and the icon (§19/§21) were
  confirmed good by the owner 2026-09-05 — don't re-ask about those.
- A friend/family test session beyond the owner's own test is still open — needs the repo public
  or specific friends added as collaborators first (see below).
- §22's calibration sweep ran 2026-09-05 (126 runs, 9 meetings × 7 thresholds) — the result was a
  negative finding, not a new recommended threshold: every run hit exactly 8 (the speaker cap)
  regardless of threshold, aggregate DER flat across 0.3–0.6. Don't read this as "0.4 is now
  confirmed optimal" — the aggregate metric is simply insensitive to threshold in this range, on
  this data; independent confirmation that §25's slot-eviction fix, not a threshold retune, was
  the right lever for the over-fragmentation pattern.
- Evaluation data is no longer AMI-only (§30, 2026-09-09): ICSI, AISHELL-4 and LibriCSS are
  fetched, indexed and scored, and `research/src/laberampel_research/dataset_fetch.py` is a
  stdlib-only fetch layer (resumable, checksummed, remote-zip range reads) that makes adding a
  fifth corpus a single script -- VoxConverse and DiPCo were checked and are usable. The corpora
  live on `/media/konrad/xtraspace` with `data/<corpus>/{raw,audio}` symlinked into the repo; only
  `PROVENANCE.md` + `SHA256SUMS.txt` are committed, as for AMI. W0.3's *own* far-field recordings
  are still open -- LibriCSS is a real room and a real table array, but not a phone's microphone,
  AGC or codec -- so the owner's ~15 minutes of replay recording still buys something no public
  corpus can.
- **§29 is the work in progress** (2026-09-07): read §29 in full, and §29.7 first — it is the
  execution log and says exactly which workstreams are done, which gates were resolved, and what is
  next. Already settled, don't re-ask: the speaker count is now a **prior, not a cap** (measured,
  shipped); the pyannote-segmentation ceiling has been **measured** and its gate resolved as "not
  yet" (big DER win, no win on the product metric at the table mic — so the Android port is
  deliberately not started); the keystore **exists**; the harness runs on **Python 3.13**. Owner
  decisions from §29.6 that are now closed: recording a consented group session — **no**; moving
  the rotary knob / VAD sensitivity under "Advanced" — **no**, W3's redesign must keep them
  visible. The highest-value unstarted items are W1.4 (audio-source comparison on-device) and
  W0.3's far-field replay recordings, which need ~15 minutes of the owner's time.
- The bullet below describes §27, which §29 supersedes in ordering but not in content.
- ~~§27 is the actual next thing to work on~~ — superseded in ordering by §29 (2026-09-07). §27's
  content (the pyannote gap analysis, Threads A/B/C, licensing Phase 0, and the `PyanNet is not
  attached to a 'Trainer'` TorchScript dead end from §26) is preserved in `DEVELOPMENT_PLAN.md`
  with an in-place status note; §27 Phase 1 is answered there. §23 is superseded by §27 Thread C.
  Don't start from §27 Phase 0; start from §29 W0.
- A "cutesy default speaker names" idea (instead of "Speaker 1", "Speaker 2") was explicitly
  deferred by the owner 2026-09-05 — recorded in `STATUS.md`'s next-steps list, not designed or
  implemented. Don't build this unprompted.
- The repo has a real remote: `origin` → `https://github.com/konradvoelkel/laberampel`, local
  `master` tracks `origin/main`. **It is private**, by the owner's explicit choice (confirmed via
  `gh api`, not just `git ls-remote` succeeding, which only proves locally-authenticated
  credentials work, not public access) — an earlier revision of this file wrongly said "public";
  don't repeat that mistake, and don't assume a fresh session starts with no remote at all the way
  much earlier sessions did. `gh` is authenticated as the owner. Pushing (and any visibility
  change) is a real publish action requiring the owner's explicit go-ahead per session.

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
  traffic light (§9 decision 5) — this also shaped the app icon design (§10.3). Since 2026-09-05
  (§19), a speaker's color is also user-configurable (not just the fixed `SPEAKER_COLORS` palette
  cycle) via the rename dialog, and persists forever once that speaker is remembered (§11.2) —
  `MainActivity.speakerColor(slot)` is the one place that resolves the actual color to show.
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
