# Laberampel — Development Plan

_Written 2026-09-03; consolidated 2026-09-20 at the owner's request. Section numbers are stable
because code comments cite them (`DEVELOPMENT_PLAN.md §30.9` and so on); each section keeps its
decisions, measurements, warnings and dead ends, and drops the narrative of how the work was done.
`git log` and the code carry the rest. `STATUS.md` is the current-state snapshot; `CLAUDE.md` is
the orientation pointer._

## 1. Vision and success criteria

Laberampel gives moderators, groups and families live, on-device feedback on how speaking time is
distributed among the people in a room, without ever storing audio. The phone lies on the table,
listens, and shows one proportional bar per voice, updating continuously: a Lärmampel for talk
time.

Success criteria: a 30-45 minute session without crashing, overheating or unreasonable battery
drain; 2-5 recurring voices in a normal room told apart well enough that the *proportions* are
trustworthy (the product metric is per-speaker share error, not turn-level DER, see §29.2); all
processing on-device with the privacy claim verified by tests (§5); everyone in the room can tell
the app is listening and stop it.

Non-goals: transcription, identifying anyone by name without an explicit opt-in (§11.2 is the one
consent-gated exception), multi-device use, iOS.

## 2. Requirements

Functional: start/stop from the UI; live per-speaker time and percentage; the person running the
app gives (or accepts a default of 3 for) the expected number of speakers, which since §29.4 W2 is
a **prior, not a cap**; an absolute limit of 8 tracked voices, beyond which a new voice folds into
the nearest existing slot; a persistent notification while listening; nothing exported, nothing
survives closing the app except consent-gated remembered speakers (§11.2).

Non-functional: `minSdk` 29, 2023+ mid-range hardware as the floor (§9 decision 2); no
`INTERNET` permission, enforced (§31.4); no audio on disk, verified (§5); usable at a glance from
across a table (§29.4 W3).

## 3. Technical approach (evaluated 2026-09-03; what shipped is the result)

### 3.1 Candidates
(A) energy/pitch heuristics: VAD at best, no diarization. (B) classic VAD + MFCC + online
clustering. (C) Silero VAD + neural speaker embedding + online clustering. (D) sherpa-onnx's full
offline diarization pipeline. (E) end-to-end neural diarization: research-grade cost, tracked only
as a future direction.

### 3.2 Evaluation and result
The Python harness under `research/` (see its README) scored B and C on a three-meeting AMI pilot.
B scored DER 0.53-0.88 (after fixing a real feature-normalisation bug); C scored 0.289 and shipped.
Both showed the same over-fragmentation ("found == max_speakers") that §17/§22/§28 later
root-caused and §29.4 W2 fixed. Python-vs-Kotlin VAD parity is exact (625/625 frames) and is
re-confirmed whenever the `onnxruntime` pin changes. D was measured later as a ceiling (§29.7 W1.1,
§30.6), not as a candidate.

### 3.3 Architecture (as shipped)
Two tiers: Silero VAD gates every 512-sample frame; only completed speech segments (0.3-2 s,
`SegmentAccumulator`) go through the embedding model and `OnlineClusterer`, which updates
`SpeakerTimeAggregator`'s in-memory `slot -> ms` map. `SessionClusterer` keeps the session's
embeddings in RAM for the blended-row detector (§30.11) and optional re-clustering (§30.9, off).

```mermaid
flowchart LR
    Mic[AudioRecord 16 kHz] --> VAD[Silero VAD]
    VAD -- silence --> Drop[dropped]
    VAD -- speech --> Seg[SegmentAccumulator 0.3-2 s]
    Seg --> Emb[ERes2Net embedding via sherpa-onnx]
    Emb --> Cl[OnlineClusterer]
    Cl --> Agg[SpeakerTimeAggregator]
    Agg --> UI[bars + percentages]
```

## 4. Phased roadmap (all phases have a first pass done and on-device verified)

| Phase | Delivered | Where |
|---|---|---|
| 0 Foundations | git, CI (`.github/workflows/android-ci.yml`), permission flow, toolchain bump | §12 |
| 1 Capture backbone | foreground service, ring buffer, Silero VAD (JitPack `android-vad`, 2.0.10 since §48 with the VAD-parity re-check done there; 2.0.6 before) | `AudioCaptureService` |
| 2 Speaker distinction | candidate C ported; `SegmentAccumulator`, `OnlineClusterer`, `SpeakerEmbedder`, `SpeakerTimeAggregator` | §3 |
| 3 Aggregation + UI | live bars, summary, edge states; Material 3 redesign; clarity pass | §10, §29.4 W3, §30.8 |
| 4 Privacy hardening | `PrivacyStorageAuditTest`, `DiarizationAccuracyTest`, `ComposedSessionShareErrorTest` | §5, §6 |
| 5 Polish and release | settings, accessibility, signed release, Play prep | §14.2, §30.12 |

Still open from the original exit criteria: a 45-minute instrumented field run (§14.1), a second
physical device, and a friend/family session beyond the owner's own.

## 5. Verifying the privacy guarantee

The guarantee: **no audio is ever persisted, full stop; a voice embedding is persisted only through
"Remember this speaker" plus its consent dialog** (§9 decision 6, §11.2). How it is checked, not
asserted:

- `PrivacyStorageAuditTest` (instrumented) runs the real VAD → segment → embedding → clustering →
  aggregation pipeline over a bundled fixture and asserts no file in any app-private directory
  appeared or grew. It caught a real violation once (§13: onnxruntime 1.29.0's telemetry file).
- `ManifestPermissionsTest` and the `verify<Variant>ManifestPermissions` build task assert the
  installed and merged permission sets equal an exact allowlist without `INTERNET` (§31.4).
- Code review rule: nothing in the audio/feature/embedding path reaches a `File`,
  `SharedPreferences`, a database or a `Log` call. The few `Log` calls that exist carry static
  diagnostics only.
- `allowBackup="false"` since §32; the profile store lives in `noBackupFilesDir` regardless.
- The in-app privacy line, the notification text, the "For the room" screen (§32) and
  `PRIVACY_POLICY.md` all describe this behaviour; keep them in step when it changes.

## 6. Testing and validation

- Unit (JVM): clustering, aggregation, segmentation, eviction, read-error policy, blended-row
  detection, the rotary knob, Paparazzi screenshot goldens (`recordPaparazziDebug` after a
  deliberate visual change). **61 tests.**
- Instrumented (API 36 emulator `Pixel_9_Pro_XL`, or the owner's Pixel 10 Pro): UI, session
  lifecycle, VAD parity, privacy audit, profile store, embedder NaN guard, two accuracy fixtures
  (a 75 s four-speaker AMI clip; a 120 s composed five-speaker session scored by share error),
  manifest permissions. **25 tests.** The suite runs against *debug*; R8 changes need the release
  build driven on the emulator (§30.12).
- Research harness: **45 tests** on Python 3.13, `onnxruntime` pinned to the app's 1.28.0.
- Accuracy is tracked in `research/results/*.md`; quote numbers with their corpus caveats (§30.2).
- Manual: real voices in a real room, which no environment here has.

## 7. Risks (original table, with status)

| Risk | Status |
|---|---|
| On-device inference too slow or battery-hungry | Latency fine on the Pixel; **a 45-min battery/thermal run is still open** (§14.1) |
| Overlapping speech | Measured: barely moves share error, does move DER (§30.5) |
| Cold start | First minute is unreliable by construction; the UI says "Learning voices…" |
| Processing bystanders' voices | Notification, in-app note, "For the room" screen (§32); legal opinion still advisable for organisational use (§31.2) |
| Model licensing | Silero MIT, sherpa-onnx Apache-2.0, ERes2Net repo Apache-2.0; the checkpoint itself is Apache-2.0 on ModelScope too (§77, 2026-12-17) |
| Platform tightening of background mic | `targetSdk` 36; re-test the foreground-service path on each bump |
| Device fragmentation | Only one physical device so far |

## 8. Dependencies

`gradle/libs.versions.toml` is the source of truth. Load-bearing pins: `onnxruntime-android`
1.28.0 (§13) and `android-vad:silero` 2.0.10 (JitPack; 2.0.6 until §48). `security-crypto` left
with §50 and `Dhaval2404:ColorPicker` with §34.7. Vendored, not in git: the ERes2Net model and `libsherpa-onnx-jni.so` v1.13.7, fetched
by `app/scripts/fetch_vendored_deps.sh` with checksums (`app/THIRD_PARTY_PROVENANCE.md`).

## 9. Decisions log

1. **Speaker count is user-provided, default 3** (2026-09-03). Since 2026-09-07 it is a prior the
   clusterer may overrule with enough evidence, not a ceiling (§29.7 W2). Hard limit 8.
2. **Minimum device tier**: 2023+ mid-range.
3. **No export**: nothing survives closing the app (except decision 6).
4. **Public distribution is a goal**, so licences, a privacy policy and bystander disclosure are
   requirements, not extras.
5. **Fairness indicator**: one distinguishable colour per speaker, never a red/yellow/green light.
   The launcher icon follows the same rule.
6. **Anyone's voice may be remembered, but only via an explicit per-speaker opt-in with a consent
   dialog** (2026-09-04): cap 8, hardware-backed encryption, no-backup directory, 5-day rolling
   expiry, recommendation against remembering anyone but yourself and never a child (§11.2).
7. ~~**Views, not Compose** (2026-09-04): keeps Espresso and Paparazzi; revisit explicitly if ever.~~
   Revisited and reversed by decision 21 (2026-10-07, §46).
8. **The rotary knob and VAD sensitivity stay visible** in Settings, not under "Advanced"
   (2026-09-07, owner).
9. **No consented group recording** for evaluation data (2026-09-07, owner). Public corpora only.
10. **Embedding model is 3D-Speaker ERes2Net** (2026-09-09, owner), with model-stamped profiles
    purged on mismatch (§30.9).
11. **Whole-session re-clustering is off by default** (2026-09-09, measured); the owner was asked
    to sanity-check this reversal of §29.7 W2 and has not objected.
12. **Cutesy default speaker names**: deferred by the owner (2026-09-05); don't build unprompted.
13. **`applicationId` is `de.konradvoelkel.laberampel` forever** (2026-09-16); `namespace` stays
    `com.example.laberampel`.
14-20. See §34.1 (2026-09-20): group presets; turns shown with seconds; loudness and a
    level-only mode (decision 5 narrowed to the fairness display); the browser app is a
    first-class target; in-house colour picker; session-only enrolment and an adult/child mode;
    the repo goes public later under a licence still to be chosen (§34.10).
21. **Jetpack Compose, the whole app, now** (2026-10-07, owner). Reverses decision 7. Android 17
    made the platform Compose-first and put the View toolkit into maintenance mode (critical
    fixes only, no removal); the owner chose one full migration over converting screens as they
    are touched. Views, Material Components for Android, AppCompat, ConstraintLayout and
    CoordinatorLayout leave the dependency list; Paparazzi stays (it renders composables);
    Espresso is replaced by Compose UI tests. Everything below the UI -- the service, the
    pipeline, the profile store, the strings, the derived colours -- is untouched. §46.

## 10. UI testing, Material 3 redesign, launcher icon (2026-09-04)

### 10.1 UI testing
`MainActivityUiTest` + `MainActivitySessionTest` (Espresso, with the accessibility scanner on every
case) and `ScreenshotLightTest`/`ScreenshotDarkTest` (Paparazzi). Rotation recreates the Activity,
so `onSaveInstanceState` carries the count, names, colours, frozen durations and elapsed time.

### 10.2 Redesign and icon
The UI is stock Material 3 components (toolbar, extended FAB, cards with linear progress
indicators, alert dialogs), on a brand theme since §32. `strings.xml` is English; `values-de` is
German (§32); `app_name` is never translated. The launcher icon is a white speech bubble with
three stacked dots in `speaker_1..3` colours, adaptive with a monochrome variant whose dots are
`evenOdd` holes; the tail is a V-notch in the outline (§21). The owner-provided
`HOW-TO-ANDROID-ONNX.md` (general Android/ONNX guidance distilled from AutoKorrektur) was removed
2026-09-25: the cross-project playbook `~/files/work/PLAYBOOK.md` took its place, and
`git show 035d0d0:HOW-TO-ANDROID-ONNX.md` has the original.

## 11. Speaker naming and cross-session re-identification (2026-09-04)

### 11.1 Editable labels
Tap a row to rename it. Names are in-memory, attached to a slot index, and deliberately survive a
Stop → Start cycle (owner feedback) but not an app restart. Without §11.2 a name can land on the
wrong person if the speaking order changes between sessions.

### 11.2 Remembered speakers (`SpeakerProfileStore`)
Exactly as the owner specified: a fingerprint button in the rename dialog ("Remember" / "Forget");
a consent dialog stating on-device only, no network permission, the person's agreement required,
auto-deletion after `RETENTION_DAYS` (5, formatted into the string, §28), the recommendation
against remembering anyone but yourself and never a child, and a confirmation checkbox that gates
the save. Storage: one `EncryptedFile` (AES-256-GCM under a Keystore `MasterKey`) in
`noBackupFilesDir`, `MAX_PROFILES = 8`, swept once per launch. Profiles carry `embeddingModelId`
and are purged on model mismatch (§30.9). `AudioCaptureService` seeds `OnlineClusterer` with stored
profiles at session start (most recently seen first) and marks a profile seen only if its slot got
real speech. Settings shows the count and a "Wipe remembered speakers" control; wiping also clears
the Activity's own name/colour bookkeeping (a real bug the owner found: the store was empty, the
UI still showed the name).

## 12. Toolchain (bumped 2026-09-04)

AGP 9.3.0, Kotlin 2.4.10 through AGP's built-in Kotlin support (no separate Kotlin plugin;
re-adding one breaks the build), Gradle 9.7.1, compileSdk 37, targetSdk 36, JVM target 21. Building
needs a full JDK; on the owner's machine `java-25-openjdk-amd64` is one, `java-17`/`java-21` are
JREs. `packaging.jniLibs.useLegacyPackaging = false`. The App Bundle serves one ABI slice per device.

## 13. 16 KB page size and the onnxruntime pin (2026-09-04)

`onnxruntime-android` is pinned to **1.28.0** in `app/build.gradle.kts`, overriding the 1.16.3 that
`android-vad` pulls in transitively. Established by inspecting each version from Maven Central:
1.16.3-1.18.0 are 4 KB-aligned (`readelf -lW` shows `0x1000` LOAD segments), which the Pixel 10 Pro
flagged as a real Play-blocking incompatibility; 1.20.0-1.28.0 are 16 KB-aligned and clean;
**1.29.0 bundles Microsoft's `cpp_client_telemetry` SDK, which writes `mat-debug-<pid>.log` into the
cache directory on `OrtEnvironment` init**, caught by `PrivacyStorageAuditTest`, and
`OrtEnvironment.setTelemetry(false)` does not prevent it (verified from `Application.onCreate`).
Before any future bump: `readelf` for alignment, `strings libonnxruntime.so | grep mat-debug` for
the telemetry SDK, then the privacy test on a `pm clear`-fresh install. The vendored
`libsherpa-onnx-jni.so` v1.13.7 is already 16 KB-aligned.

*2026-11-15:* the API was the only switch tried here. onnxruntime documents a stronger one,
`ORT_DISABLE_TELEMETRY=1` in the environment before initialisation, and its Android build has a
second, the provider its telemetry starts from. §58 tested both on 1.29.0 and 1.31.1: each works.
**The `mat-debug` grep above no longer detects the SDK** (gone from 1.31.1's strings, SDK still
in): read the AAR's `AndroidManifest.xml` and grep for `events.data.microsoft.com` instead.

## 14. Field procedures and release plumbing

### 14.1 Battery/thermal profiling — procedure ready, not run
Enable the debug-only profiler toggle in Settings (§20), then:

```bash
adb shell dumpsys batterystats --reset
# run a real ~45 min multi-speaker session on the physical device
adb shell dumpsys batterystats de.konradvoelkel.laberampel > batterystats.txt
adb shell dumpsys thermalservice | grep -A5 "Current temperatures"
adb pull /data/data/de.konradvoelkel.laberampel/no_backup/profiling/   # debug build only
```

Record the result as `research/results/battery_profile_<date>.md`.

### 14.2 Release keystore and Play Console
- Keystore: `~/.android-signing/laberampel/laberampel-release.jks` (RSA 2048, alias
  `laberampel`, DN `CN=Konrad Voelkel, O=Laberampel, C=DE`), credentials in the gitignored
  `app/keystore.properties`. Verified: `apksigner` reports the same certificate `keytool` does.
  **The owner still has to back both up**; after the first Play upload, losing them is permanent.
- Repo side done (2026-09-16/20): `applicationId de.konradvoelkel.laberampel`, `versionCode 2`
  (must increase with every upload; `verifyVersionCodeBumped` enforces it against the last `v*`
  tag, §32), `versionName 0.1.0`, a signed AAB, five Play-conformant screenshots
  (`store_listing/screenshots/`, procedure in `store_listing/LISTING.md`), listing text, a
  corrected data-safety draft (on-device-only processing is *not* "collection" under Play's
  definition), `PRIVACY_POLICY.md` owner-reviewed 2026-09-15.
- Owner side: host the policy at `https://laberampel.de/privacy` (§37; supersedes
  `laberampel.konradvoelkel.de`, 2026-09-20) (Play requires it
  even for closed testing because of `RECORD_AUDIO`), create the app and a closed-testing track,
  upload, invite testers. Personal accounts created after November 2023 need **12 opted-in testers
  for 14 continuous days** before production access. First closed-testing release is reviewed by
  Google (hours to days). Still missing: a live multi-speaker screenshot (needs real speech).

## 15. Licensing and pre-publication audit (2026-09-04)

Laberampel's own source is **MIT**. Vendored components keep their licences; the in-app "Open
source licenses" screen (`OpenSourceLicensesActivity`, content in
`app/src/main/assets/open_source_notices.txt`) carries the attributions Apache-2.0 expects to
travel with distributed copies, and excludes test-only material. Commit history was audited for
secrets (clean). CI runs `fetch_vendored_deps.sh` so a fresh checkout does not silently build
without the embedding model.

## 16. Repository and first alpha (2026-09-04)

`origin` → `https://github.com/konradvoelkel/laberampel`, local `master` tracks `origin/main`;
`v0.1.0-alpha` is a debug-signed APK release. **The repo is private** (check with
`gh api repos/... --jq .private`; a successful `git ls-remote` proves only that local credentials
work). Pushing and visibility changes need the owner's go-ahead each time.

## 17. First real feedback: phantom rows, and a disproven hypothesis (2026-09-04)

Two people conflated is the threshold's job (raise it, §30.10). Phantom near-empty rows were
noise blips holding a slot: `MainActivity.renderInto` now hides any slot under
`MIN_DISPLAYED_DURATION_MS` (2 s) and computes percentages over the visible speakers only.
**Disproven and recorded so it is not retried**: raising `SegmentAccumulator.MIN_SEGMENT_S`
(0.3-1.3 s swept over the AMI pilot, `research/scripts/sweep_min_segment_s.py`) does nothing for
fragmentation, because the clusterer fills whatever capacity it is given regardless of segment
length (§28).

## 18. Rejected: stereo/multi-mic positional tracking (2026-09-05)

Not worth prototyping. The directly relevant literature (SpeechCompass, CHI 2025 best paper;
LiveLocalizer, UIST 2023) needs a custom four-mic case with its own microcontroller precisely
because a phone's own closely spaced mics cannot do useful direction-of-arrival estimation; Android
exposes no synchronised raw multi-mic PCM to third-party apps; and people around a table move, so
an angle would not be a stable per-speaker feature anyway.

## 19. Live threshold knob and per-speaker colour (2026-09-05)

`OnlineClusterer.similarityThreshold` is a `@Volatile var`; `AudioCaptureService
.updateClusteringThreshold` pushes Settings changes into the running session immediately, so the
Settings menu is reachable while running (VAD sensitivity still applies next session and its radio
group is disabled meanwhile). The control is `RotaryKnobView` (since §46: the `RotaryKnob` composable, `RotaryKnobMath` for the maths), the codebase's one hand-drawn View
(270° sweep, absolute-angle touch with a dead-zone snap, accessibility range info and scroll
actions). Per-speaker colour mirrors names (`speakerColors`, `speakerColor(slot)` resolves the
colour to show) and becomes permanent through `SpeakerProfile.preferredColor` once the speaker is
remembered; the picker is the Dhaval2404 dialog (§8). Fixed alongside: remembered speakers' names
and colours are actually restored on re-match (`AudioCaptureService.seededProfiles`). Owner
confirmed on the Pixel: the knob feels good, the picker works.

## 20. Debug-only battery/thermal logger (2026-09-05)

`BatteryThermalProfiler` has a real implementation under `app/src/debug/java` and a no-op stub
under `app/src/release/java`; the source-set boundary, not a flag, keeps it out of release
(verified in the compiled classes). Opt-in per session via a debug-only Settings checkbox; writes
`timestampMs,batteryPct,tempC,thermalStatus` every 5 s to `noBackupFilesDir/profiling/`,
unencrypted (not audio-derived). Extraction is `adb pull` (§14.1). `BatteryThermalProfilerTest`
confirms the file and header are written.

## 21. Launcher icon seam (2026-09-05)

The bubble tail used to be a separate overlapping triangle with a visible notch; it is now a
V-notch cut into one continuous outline in both the foreground and monochrome vectors, and the
store assets (`ic_launcher_hires_512.png`, `feature_graphic_1024x500.png`) were regenerated from
the corrected layers. Owner: "looks good enough now."

## 22. Threshold calibration sweep (2026-09-05): a negative result

Nine AMI meetings × seven thresholds (0.3-0.6) × two streams, 126 runs: every run found exactly 8
speakers and aggregate DER was flat (0.412-0.425). On this data the threshold is not the lever for
fragmentation; the slot-eviction fix (§25) and later the count-as-prior (§29.7 W2) were. It still
matters for the *other* failure, two people merging (§30.10). Diagnosing the owner's specific
similar-voice pair would need recordings of that pair, which decision 9 rules out.

## 23. Open question: a bespoke small embedding model (2026-09-05)

The owner's unanswered questions: could a much smaller model be distilled for within-session
similarity only; what would training cost; would it be better, not just smaller. Folded into §27
Thread C, still only a literature/cost question. §30.8's model sweep found a *smaller and better*
off-the-shelf model instead, which lowers the urgency.

## 24. Test coverage for §19/§20 (2026-09-05)

Verified on the emulator rather than by reading: found and fixed a stale test id, added
`RotaryKnobViewTest`, `BatteryThermalProfilerTest` and the live-threshold session test. What cannot
be automated here: a remembered speaker's real-voice round trip across two sessions.

## 25. Noise no longer occupies a slot for the whole session (2026-09-05)

`OnlineClusterer.assign(embedding, evictableSlot)`: when every slot is full and nothing matches,
the given slot is overwritten for the new voice instead of folding it into the nearest slot.
`AudioCaptureService.findEvictableSlot` (pure, unit-tested) picks the least-used slot below
`EVICTABLE_SLOT_DURATION_MS` (2 s, the same constant as the display cutoff, so a reclaimed slot can
never have been named or coloured), never a seeded remembered-speaker slot;
`SpeakerTimeAggregator.resetSlot` clears its leftover time. Not yet confirmed in a real noisy room.

## 26. Prior art from two student theses (2026-09-05)

Kept from Khawam 2025, *On-Device Speaker Diarization in Android*: pyannote's
`speaker-diarization-3.1` pipeline reports ~15.9 % DER across five corpora (Bredin's number), the
external reference point for §27; `torch.jit.script()` on a PyTorch-Lightning-attached pyannote
model fails with `PyanNet is not attached to a 'Trainer'`, so export the bare `nn.Module` to ONNX
instead; and sherpa-onnx's asset-based model loading already avoids the copy-to-storage step the raw
ONNX Runtime Java API forces.

## 27. Pyannote-informed improvement plan (2026-09-05) — superseded in ordering by §29

**Why the gap exists**: pyannote's segmentation is a joint model (speech, speaker change, overlap)
where Laberampel has VAD plus fixed chunking; its clustering is offline over the whole recording
where Laberampel commits per segment; its embedding model is in the same tier. **Thread A**
(embedding swap) is done (§30.8/§30.9: ERes2Net). **Thread B** (joint local segmentation) was
measured as a ceiling three times and closed for the product metric (§29.7 W1.1, §30.6): large DER
wins, no share-error win, on three corpora and two microphone geometries. **Thread C**
(distillation) remains a literature/cost question; no training without a separate go-ahead.
Phase 1's question is answered: the vendored `libsherpa-onnx-jni.so` already contains
`OfflineSpeakerDiarization` with pyannote segmentation-3.0 (MIT, sherpa's own conversion,
`research/models/PROVENANCE_pyannote_segmentation.md`).

## 28. Diarization tunables, one table (2026-09-07)

Constants stay next to the class that owns the concept; where one must equal another it
*references* it (`MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS`,
`RETENTION_DAYS` formatted into the consent string) rather than duplicating a literal.

| Constant | Owner | Value | Adjustable | What is known |
|---|---|---|---|---|
| `similarityThreshold` | `OnlineClusterer` | 0.4 | live, rotary knob | The bar a segment must clear to **join** an existing speaker: up splits, down merges. Flat on aggregate DER across 0.3-0.6 (§22); ERes2Net is much less sensitive to it than TitaNet was (§30.9); 0.5-0.55 for a room of children (§30.10). |
| `expectedSpeakers` | `AudioCaptureService`/`MainActivity` | default 3, chips 2-8 | at session start | A prior since §29.7 W2; still the largest user-facing lever, growing with group size (§30.5). |
| `DEFAULT_OVERFLOW_MARGIN` / `DEFAULT_HARD_MAX_SPEAKERS` | `OnlineClusterer` | 0.15 / 8 | no | Past the estimate, each further speaker needs a margin more evidence; 0.15 was swept 0.10-0.30 (`results/speaker_count_prior.md`). 8 is the only absolute ceiling. |
| `MIN/MAX/TARGET_SEGMENT_S` | `SegmentAccumulator` | 0.3 / 2.0 / 1.5 s | no | Segment length is not an independent lever (§17). |
| `EVICTABLE_SLOT_DURATION_MS` | `AudioCaptureService` | 2000 | no | Eviction cutoff, equals the display cutoff by construction (§25). Not swept. |
| `SPEECH/SILENCE_DURATION_MS` | `AudioCaptureService` | 50 / 300 | indirectly, VAD mode | Silero defaults; the VAD loses 29 % of far-field speech at Normal and far more at the aggressive modes (§30.8). |
| `MAX_CONSECUTIVE_READ_ERRORS` | `AudioCaptureService` | 25 | no | Read-error budget; `ERROR_DEAD_OBJECT` aborts at once (§29.7 W4.2). |
| `RECLUSTER_WHOLE_SESSION` | `AudioCaptureService` | false | no | Off since §30.9; wins only at eight speakers. |
| `BlendedSlotDetector` bar | `BlendedSlotDetector` | 0.10 | no | 79 % caught / 1 % false alarms (§30.11). |
| No slot-merge mechanism | `OnlineClusterer` | — | — | Deliberately not ported from the harness; eviction and the prior address the same symptom differently. |

## 29. Product plan: from prototype to a clear product for ~5 people (2026-09-07)

### 29.1 Gap statement (as of 2026-09-07; §30 changed the numbers)
Accuracy was measured only on four-speaker AMI; the screen exposed internals and rebuilt itself
twice a second; no 45-minute instrumented run had happened. Most of this has since been worked
(§29.7, §30.8); the field run has not.

### 29.2 The clustering policy is not the bottleneck
Re-assigning the *same* embeddings with five policies (`research/scripts/compare_clustering_
policies.py`): global re-clustering improved share error only modestly (8.6 → 6.0-6.6 pp mean),
average-linkage AHC on raw embeddings is a trap (21 pp, degenerate clusters), and the table-mic
condition stayed at DER ~0.50 whatever the clusterer. Hence input quality before clustering. The
product metric since then is identity-matched per-speaker share error (`share_error.py`); the first
minute of any session is unreliable by construction and the UI says so.

### 29.3 Definition of done
Accuracy: on a phone-on-table set with 4-6 speakers, after 10 minutes, mean share error ≤ 4 pp and
worst ≤ 8 pp in 8 of 10 sessions, shown speakers = true speakers, DER ≤ 0.30. Clarity: readable
from 1 m, no numeric tuning value visible, stable row order, current speaker shown, honest warm-up,
no internal vocabulary. Reliability: one instrumented 45-minute session on the Pixel and one on a
2023 mid-range device, surviving a phone call and screen-off. Release: signed AAB in closed testing
with five non-owner testers who ran a real session.

### 29.4 Workstreams and their status
- **W0 evaluation**: metric done; 5-6 speaker composed sessions from AMI headset channels done
  (`research/data/composed/`, `male5` is the deliberately hard all-male set); real corpora added
  (§30); **W0.3, the owner's own phone-mic replay recordings, is still open** (~15 minutes:
  play `research/data/composed/*.replay.wav` through a speaker, record with the phone on the
  table, run `scripts/align_replay_recording.py`, which aligns on a 1 kHz burst). W0.4 declined
  (decision 9).
- **W1 segmentation/input**: W1.1 ceiling measured, gate closed for the share metric (§30.6).
  W1.4's offline half done (§30.8: the VAD is where far-field speech is lost); **the on-device
  half (VOICE_RECOGNITION vs UNPROCESSED vs MIC on a real phone) is open**, enabled by the
  debug-only capture-source setting. W1.2/W1.5 (streaming segmentation port) deliberately not
  started.
- **W2 clustering**: count-as-prior shipped and measured; periodic re-clustering shipped, then
  turned off by default after the model swap (§30.9). `SessionClusterer` stays for the blended-row
  detector.
- **W3 clarity**: shipped. Count chips under "Who's in the conversation?"; before/during/after
  states; rows built once and updated in place in stable slot order with animated bars; the
  current speaker outlined in their own colour; "Learning voices…" warm-up; keep-screen-on with
  dimming after three minutes; landscape layout; plain-language copy; since §32 a brand theme, a
  session timer, a listening indicator, and no raw threshold number. Not done: names typed before
  a session. Knob and VAD control stay visible (decision 8).
- **W4 reliability**: mic-silenced detection and read-error handling shipped (§29.7 W4.2);
  `SessionClusterer` bounded at 8000 segments (~3 h, ~6 MB). **Open: the 45-minute instrumented
  run and a second device.**
- **W5 release**: keystore and repo side done (§14.2). Open: owner-side Play Console steps.

### 29.6 Decisions the owner has made
Recording a consented group session: no. Moving the knob/VAD control under Advanced: no. Pyannote
model download, AMI headset fetch, keystore generation, count as prior, ERes2Net swap: yes. Still
undecided: whether the count stays a required input or becomes "up to N" (§30.5 has the numbers).

### 29.7 Execution log (2026-09-07), results that still matter
- Harness on Python 3.13; VAD parity still 0 mismatches over 625 frames.
- **W1.1 ceiling on AMI**: pyannote segmentation cut DER 0.437 → 0.295 overall and 0.503 → 0.344 on
  the table mic, but share error on the table mic was 10.0 pp against the shipped 9.8 pp.
- **W2 count-as-prior**: on the composed 5-6 speaker sessions, left at the default of 3, share
  error fell 14.5 → 9.1 pp and shown speakers rose 3.0 → 4.2. On-device `DiarizationAccuracyTest`
  overlap 0.731 → 0.893 (→ 0.947 with re-clustering, on TitaNet). Trap recorded: a K-selection
  penalty of 0.04 collapsed K onto the estimate every time; 0.01 worked.
- **W4.2**: `captureHealth` (OK / SILENCED / FAILED) from `AudioRecordingCallback` plus a
  read-error budget; a mic problem outranks the speech/silence line.

## 30. Evaluation corpora beyond AMI (2026-09-09)

### 30.1 Why
Every accuracy claim rested on AMI: four speakers always, and a ceiling array as the only far-field
condition.

### 30.2 What was obtained, and the caveats
**Quote nothing without the caveat**: ICSI is a clean close-talk mixdown; AISHELL-4 is Mandarin
under an English model; LibriCSS is replayed read speech, eight speakers, at the app's hard limit.
Each `research/data/<corpus>/PROVENANCE.md` states its own.

| corpus | condition | speakers | size | licence |
|---|---|---|---|---|
| ICSI | close-talk headset mix | 5-7 | 6 meetings, 6.5 h | CC BY 4.0 |
| AISHELL-4 | 8-mic array on a meeting table, three room sizes | 5-7 | 6 sessions, 3.8 h | CC BY-SA 4.0 |
| LibriCSS | 7-mic table array, loudspeaker replay in a real room | 8 | 8 sessions, 1.3 h | CC BY 4.0 |

### 30.3 Fetch layer and scorer
A stdlib-only, resumable, checksummed fetch layer (`research/src/laberampel_research/
dataset_fetch.py`, remote-zip range reads; its tests caught a truncated-download bug), one index
format (`data/<corpus>/index.json`, mono 16 kHz, one array channel never a mix) and one scorer
(`scripts/evaluate_external_corpora.py`). Corpora live on `/media/konrad/xtraspace`, symlinked
in; only `PROVENANCE.md` + `SHA256SUMS.txt` are committed.

### 30.5 Findings (TitaNet era; §30.8 has the ERes2Net numbers)
1. On a real table array with 5-7 people the app scored 4.9 pp mean share error, against AMI's
   ceiling array 5.2 pp with four; the "AMI is the wrong proxy" worry resolved reassuringly.
2. **Room size is the strongest predictor on far-field audio**: small rooms 1.0-2.6 pp, medium and
   large 4.8-8.8 pp. Product guidance ("phone in the middle of the table"), not a clustering knob.
3. Overlap barely moves share error (LibriCSS 0-40 %: 1.9-3.5 pp) though it moves DER.
4. Re-clustering mattered most with more people than the estimate (LibriCSS default-3: 12.1 → 7.5 pp).
5. The count the user gives is the largest user-facing lever (AISHELL-4 4.9 → 6.8 pp; LibriCSS
   2.6 → 7.5 pp).

### 30.6 W1.1 re-tested on real table-mic audio: gate closed
Offline pyannote segmentation vs shipped, told the true count: AISHELL-4 share 7.3 vs 4.9 pp (DER
0.263 vs 0.367); LibriCSS 5.2 vs 2.6 pp (DER 0.273 vs 0.222). Better segmentation wins DER and
loses share on every corpus and geometry. Do not port it for the share metric.

### 30.7 Considered, not pulled
VoxConverse (usable, broadcast acoustics), DiPCo (good acoustics, four speakers), MSDWild (clips too
short), CHiME-6 (four speakers, hundreds of GB), ICSI tabletop PZM channels (`.sph` with shorten
payloads need `ffmpeg`).

### 30.8 The backlog the corpora unblocked (2026-09-09)
- **`ComposedSessionShareErrorTest`**: five displayed speakers for a true five on the 120 s
  composed fixture, share error 6.4 pp mean / 8.0 worst on TitaNet (5.4 / 6.9 on ERes2Net).
- **The VAD is where far-field speech is lost.** Speech recall on AISHELL-4's table array:
  Normal 71.2 %, Aggressive 54.1 %, Very aggressive 36.4 % (LibriCSS 98/93/72 %, ICSI 96/91/82 %).
  Nearly three in ten seconds never reach the embedder; the aggressive modes are a trap, so the
  settings copy frames them as noisy-room choices with a stated cost and nothing defaults to them.
- **A better, smaller embedding model exists**: 3D-Speaker ERes2Net (26.5 MB) beat TitaNet-small
  (38.4 MB) on both far-field sets (LibriCSS 2.6 → 1.5 pp, DER 0.222 → 0.143; AISHELL-4 4.9 → 4.5)
  and on every corpus at the default count; two WeSpeaker models were far worse. Shipped in §30.9.
- **Accuracy does not decay with session length** (`results/session_drift.md`, 12 sessions,
  checkpoints to 102 minutes). The one outlier was the whole-session re-clusterer failing early on
  two sessions (17.6 pp at 15 minutes on ICSI `Bns002`), a per-session risk nothing detects at
  runtime; root cause not finished. Moot while re-clustering is off (§30.9), still an open question
  if it is ever turned back on.
- W3 remainder shipped (see §29.4 W3).

### 30.9 The embedding model swapped (2026-09-09, owner's go-ahead)
The app bundles `3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx` (Apache-2.0 repository
licence; VoxCeleb2 training lineage, the same lineage TitaNet already had). Consequences:
1. **Profiles are stamped with `embeddingModelId` and purged on mismatch**
   (`SpeakerProfileStore.purgeForeignModel`, once per launch, with a one-time explanation dialog).
   Never compare embeddings across models; never "restore" old profiles.
2. **ERes2Net returns 192 NaNs for a too-short segment** where TitaNet refused. One NaN embedding
   collapses every later speaker into slot 0. Both wrappers reject non-finite vectors, with tests.
3. **`RECLUSTER_WHOLE_SESSION = false`**: with ERes2Net, re-clustering roughly doubles share error at
   5-7 speakers (AISHELL-4 at 600 s: 5.4 vs 11.0 pp) and still wins only at eight (LibriCSS 4.0 →
   1.1 pp). `SessionClusterer` stays.
4. The threshold stayed 0.4, swept 0.25-0.50: ERes2Net spans 4.2-5.1 pp across the range.
The harness follows: `speaker_embedding.py` defaults to the shipped model; embedding caches are
keyed by model name.

### 30.10 Children's voices are the hardest real case (2026-09-10)
A copy bug pointed the owner the wrong way: the threshold hint had the direction backwards, fixed
(**up splits, down merges**). Measured on speechocean762 (CC BY 4.0, unrelated children and adults,
no twins): at the shipped 0.4 two unrelated 9-11-year-olds merge in 17 % of pairs against 6 % for
adults; mixed gender does not help before puberty; no pair is unseparable, and **0.5-0.55 is the
band for a room of children**. The 0.4 default stays. Whether the app should *detect* the case is
answered by §30.11.

### 30.11 Blended-row detection (2026-09-10)
`BlendedSlotDetector`: split a slot's embeddings in two, score `(half cohesion) − (similarity
between halves)`, fire above 0.10 (79 % caught, 1 % false alarms, on ground-truth-labelled merged
pairs and clean slots; sampling capped at 200 segments per slot to keep it O(1) in session length).
The UI shows "Might be two people. If so, turn 'Telling voices apart' up in Settings." Advisory
only; never withdrawn mid-session. Weak when one person contributes little of the row, so no flag
certifies nothing. **Methodology warning**: score detectors against ground truth, never against
the system under test — the first measurement labelled every pipeline slot as clean and filed
true positives as false alarms.

### 30.12 APK size: per-ABI slices and R8 (2026-09-15)
ABI splits (`arm64-v8a`, `armeabi-v7a`, `x86_64`, plus the universal APK; no x86 sherpa build
exists) and `isMinifyEnabled = true` on release with `proguard-rules.pro` keeping
`com.k2fsa.sherpa.onnx.**`, `ai.onnxruntime.**` and `com.konovalov.vad.**` whole, because the JNI
side resolves them by name and a stripped class fails at model-load time. Resource shrinking is off
(AGP cannot combine it with splits and a bundle). Arm64 release 78 MB (was 215), debug 91 MB,
bundle 96 MB; the model and native code are the floor. Verify R8 changes by driving the release
build on the emulator, since the instrumented suite tests debug.

## 31. Security and product evaluation: nonprofit launch, kindergarten edition (2026-09-19)

### 31.1 Security
**Verified sound**: four permissions plus androidx's app-private receiver permission, no
`INTERNET`; the only exported component besides the launcher is androidx's `DUMP`-protected
profile-install receiver; the service is not exported, non-sticky, immutable stop intent; profile
storage as §11.2 describes; no log emits audio-derived data; vendored binaries checksum-pinned; no
secrets in the tree.

Findings, ranked, with status:
1. ~~No guard on "no INTERNET"~~ — fixed, §31.4.
2. **Model licence**: §30.9 accepted the 3D-Speaker repository's Apache-2.0. What nobody has read
   is the checkpoint's own model card on ModelScope, which can carry different terms, and whether
   VoxCeleb's research-only dataset terms are claimed to bind derived weights. Confirm in writing
   before any distribution beyond the owner's device, nonprofit or paid.
3. ~~`allowBackup="true"`~~ — fixed, §32.
4. `v0.1.0-alpha` was debug-signed; testers get release builds from now on.
5. The keystore exists in one place (§14.2).
6. ~~Bystanders get no notice~~ — the "For the room" screen, §32.
7. Re-identification can mislabel a stranger under a remembered name; worse for children (§30.10).
8. Minor: `security-crypto` deprecated upstream; expiry sweeps run only at launch (the policy says
   so); ~~no Gradle dependency-verification metadata yet~~ (§36).

### 31.2 Product, and a nonprofit for bike activists
Nothing in the app is bike-specific; a Verein would need a purpose such as democratic participation,
and the lower-overhead path is an existing cycling group adopting it, whose members are the twelve
Play testers. Fit from the measurements: 5-7 people around a table in a medium room ~4.9 pp mean /
10.9 worst (usable as a mirror); small rooms 1-2.6 pp; large rooms 4.8-8.8 pp (marginal); more than
8 speakers unsupported; the VAD drops 29 % of far-field speech. Position it for **working groups of
three to six around a table**, as a mirror, never as evidence. Gaps: ~~German~~ (§32); activists
distrust Play, the repo is private, and F-Droid would want the native library built from source;
organisational use makes the organisation a GDPR controller and "Remember" creates Art. 9
biometric data, so a written legal opinion is advisable and a build flavour without the remember
feature is an option; zero telemetry means zero crash visibility, so plan a manual feedback channel.

### 31.3 A paid kindergarten edition
As imagined (per-child attribution, remembered voices, a larger profile cap) it fails on accuracy
(children merge ~3× as often at ten; three-to-six-year-olds are unmeasured and the model is
adult-trained), law (biometrics of children in an institution: DPIA, per-child parental consent,
and the app's own copy says never to remember a child), licence (§31.1 item 2), and payment
mechanics (Play's billing library requires `INTERNET`, which would fail §31.4; a separate paid
listing or B2B invoicing with managed Play preserves the guarantee). The version worth evaluating:
**educator talk share versus children's talk share**, a two-class adult/child problem with no
per-child identity and no biometrics, reusing capture, VAD and aggregation with a classifier in
place of the clusterer; sold to Träger, framed as a voluntary self-reflection tool, since
measuring an educator's talk time is otherwise employee monitoring.

### 31.4 The permission allowlist (implemented 2026-09-19)
Three independent locks: `tools:node="remove"` for `INTERNET` in `AndroidManifest.xml` (strips a
*library's* declaration; verified with a throwaway library module declaring `INTERNET` and
`ACCESS_NETWORK_STATE`, only the latter survived the merge and the allowlist then rejected it; a
declaration in the app's own manifest is not removed and is caught by the allowlist instead);
`verify<Variant>ManifestPermissions` in `app/build.gradle.kts`, on `SingleArtifact.MERGED_MANIFEST`,
requiring the permission set to *equal* the allowlist, wired into `assemble`, `bundle` and `check`
so CI runs it; and `ManifestPermissionsTest` asserting the same set on the installed APK. A
legitimately new permission means changing the list and the test, and recording why here.

## 32. Design pass, bystander notice, German, and release plumbing (2026-09-20)

Twelve small changes the owner asked for after §31, all verified on the API 36 emulator with the
release x86_64 build (61 unit and 25 instrumented tests pass; screenshot goldens re-recorded):

1. **Brand theme.** `values/themes.xml` and `values-night/themes.xml` set the Material 3 colour
   roles from the launcher's own indigo (`#332B5C`), tones in `colors.xml`. Until now the app was
   the untouched purple template. `colorSurfaceTint` is not an attribute in Material 1.10; the tint
   follows `colorPrimary` on its own.
2. **Session timer and listening indicator.** `tvElapsed` shows the session time in display type
   from `AudioCaptureService.sessionStartedAtMs` (so a recreated Activity shows the real age);
   frozen at stop as `lastKnownElapsedMs`, saved in instance state, and captioned in the summary
   with the speech total. `ivListening` breathes slowly while quiet and turns solid in the primary
   colour while someone speaks, with the state in its content description for TalkBack.
3. **Status line for bystanders**: "Listening", not "Listening — silence" / "speech detected".
   `status_listening_silence`/`_speech` no longer exist.
4. **Notification**: `ic_notification_24` (the monochrome bubble cropped to its bounds) instead of
   the launcher mipmap the status bar flattened to a blob, and a content intent that brings the
   session forward; `MainActivity` is `singleTop` so it does not stack.
5. **The raw threshold number is gone** from Settings (`tvThresholdValue` removed); the knob's
   percentage stays in its accessibility description.
6. **`allowBackup="false"`**; the two template rule files deleted (§5).
7. **`values-de/strings.xml`**: German copy for every string, drafted by a session, **to be
   reviewed by the owner**; `app_name` untranslated. A key missing there falls back to English
   silently, so add German with every new string.
8. **"For the room"** (`ForTheRoomActivity`, toolbar icon left of Settings): five large-type
   paragraphs for the people who did not install the app — what the phone measures, that nothing is
   recorded or sent, that it knows nobody's identity, that it is rough, and how to opt out.
9. **`versionCode` 2 and `verifyVersionCodeBumped`**: `assembleRelease`/`bundleRelease` fail unless
   `versionCode` exceeds the one at the newest `v*` tag (`git describe`/`git show`; skipped with a
   note when no tag is reachable, e.g. a shallow CI checkout). Convention: tag every published
   build `v*`.
10. `tools:targetApi="34"` removed from the manifest.
11. Store screenshots retaken (five, including the new screen), `LISTING.md` updated, and a
    procedure trap recorded there: the pulsing indicator keeps `uiautomator dump` waiting for idle
    forever during a session, so tap by coordinates.
12. The documentation was consolidated (this file, `STATUS.md`, `CLAUDE.md`).

Not changed: the emulator has no microphone, so the summary state with a frozen timer and the
speech caption was verified by reading the code path, not by a screenshot; a real session on the
Pixel is the check.
## 33. Second evaluation: security depth, the family product, kids, market and money (2026-09-20)

_Asked for by the owner after §31/§32: a critical look at security and at the product as a
nonprofit tool for families (fairness among children in particular), with a possible paid
Kita/school edition, plus technology, marketing, competitors and the realistic market. §31 stands;
this section only adds to it. Nothing here is implemented. Items marked **[owner]** are decisions._

### 33.1 Security: what §31.1 did not cover

Re-read on 2026-09-20 (`AudioCaptureService`, `SpeakerProfileStore`, `MainActivity`, manifest,
build script, CI, the privacy audit test). §31.1's "verified sound" list still holds. Additions:

1. **"Nothing can leave the device" is a stronger sentence than "no `INTERNET` permission"
   proves.** Without any permission an Android app can still hand data to another app through an
   implicit `Intent` (share sheet), insert files into the shared `MediaStore` collections (API 29+
   allows an app to insert its own audio into `Music/`/`Recordings/` without storage permission),
   or write the clipboard. `PrivacyStorageAuditTest` watches the app-private directories only.
   For code in this repo that is moot (there is no such call). It matters for the two JitPack
   dependencies (`android-vad`, `Dhaval2404:ColorPicker`): JitPack builds from a GitHub tag on
   demand, tags are movable, and no checksum is verified. Recommended, in order: Gradle
   dependency-verification metadata (`gradle/verification-metadata.xml`, checksums for every
   artifact, JitPack included); extend the audit test to count `MediaStore.Audio` and
   `MediaStore.Downloads` rows before/after; replace the 2021 colour picker with an in-house grid
   of eight fixed swatches (also better for children, see 33.3). Keep the copy: "no internet
   permission at all" is a fact; "nothing is sent anywhere" is the behaviour these three checks
   then cover.
2. **"Remember" is a presence detector.** A remembered voice plus a session makes the phone say
   whether that person spoke in the room, under their name, and `markSeen` keeps the 5-day clock
   from ever firing for anyone who is heard regularly. Inside a household this is the feature
   (GDPR's household exemption, Art. 2(2)(c), applies to purely personal use), but the copy
   "never a child" collides with the family product, whose recurring speakers are the children.
   33.3 proposes a non-biometric answer for families so the recommendation can stay.
3. **Play's foreground-service declaration.** Apps targeting Android 14+ that use a
   `microphone` foreground service must fill in Play Console's FGS declaration with a description
   and a link to a video showing the user steps that trigger the service
   (support.google.com/googleplay/android-developer/answer/13392821). Add it to §14.2's owner
   list; it can block the first closed-testing review.
4. **Recents thumbnail** shows names and percentages; no `FLAG_SECURE`. Acceptable for a
   summary that contains no audio; noted so nobody later calls it an oversight.
5. **Instance state** carries names, colours and durations, never centroids: correct.
6. Still open from §31.1: model-card licence (item 2), keystore backup (5), crash visibility. For
   the last, a debug-info screen that copies a static build/device string to the clipboard on
   request costs nothing privacy-wise and gives testers something to paste.

### 33.2 Institutional law, one level deeper than §31.3

- A Kita is not a household. The Träger becomes controller; per-child attribution with
  remembered voices is Art. 9 biometric processing of children in an institution (DPIA, parental
  consent per child, Landes-Kita law on top). §31.3's verdict stands: **not this product**.
- Session-only clustering with no identity attached is a weaker case than "biometric for the
  purpose of uniquely identifying", but nobody should rely on that reading; the educator edition in
  33.5 is designed to need no such argument.
- Measuring an educator's own talk share is technical monitoring of an employee: §87(1) Nr. 6
  BetrVG / MAVO for church Träger (Mitbestimmung), so it must be voluntary, self-administered, and
  never visible to the Leitung. Design consequence: no history, no export, exactly what the app
  already is.

### 33.3 The family product: where the app is weakest is exactly where the nonprofit points it

The app is measured and tuned for 3-6 adults around a table (§31.2). A family table is 2 adults
plus 1-3 children, and the measurements say children under puberty merge about three times as
often as adults (§30.10), 3-6-year-olds are unmeasured, and the model is adult-trained. So for
the nonprofit's own target the honest status is "unknown, probably worse". Five changes, cheapest
first, that address this without new data collection (decision 9 stands):

1. **A group preset instead of a bare knob.** "Adults / Mixed / Children" chips next to the
   knob, mapping to 0.40 / 0.50 / 0.55 (the measured band, §30.10). Zero research cost; the
   knob stays visible (decision 8) as the fine control.
2. **Session-only enrolment ("say your name").** Before Start, each person taps their colour and
   says one sentence; the embedding seeds their slot for this session only, in RAM, discarded at
   stop, exactly like every other session embedding today. This turns open-set diarization (the
   hard problem) into closed-set verification against known enrolments (a much easier one),
   gives names before the session (the one W3 item never done), and needs no persistence, no
   consent dialog, no biometrics on disk. It is the largest accuracy lever available that does
   not touch privacy, and children enjoy the ritual. **Measure it first** with the harness: seed
   from the first N seconds of each speaker and score share error; the corpora allow this today.
3. **Tap-to-claim as ground truth.** Also on the table: a "chess clock" mode where whoever
   speaks taps their colour. 100 % accurate, no ML, works for a 3-year-old, and every tap is a
   label the clusterer can absorb mid-session (supervised online assignment). The family decides
   how much to automate; a hybrid is honest about the 3-6-year-old gap instead of hiding it.
4. **Turns, not only seconds.** Woolley et al. (Science 2010) found *equality of conversational
   turn-taking* predicts group performance; a 4-year-old's fair share is not 25 % of the seconds
   but a turn whenever they want one. Show turns and longest uninterrupted stretch next to the
   bar; let the family choose which "fair" it means. Turn counting is free from the existing
   segment stream. A gentle "Lena hasn't had a turn in a while" line (advisory, like the
   blended-row hint) is the most useful thing the app could say to a parent, and it never shames
   the talker (decision 5).
5. **A table-readable layout.** A phone lying flat is upside-down for half the table. A ring
   layout (one arc per person, colour only, no oriented text) or a mirrored landscape mode for
   tablets reads from every seat. Cheap in Views.

**[owner] Local history.** Decision 3 says nothing survives closing the app. For a family, the
habit is the product: "this week we had five balanced dinners" is what brings people back, and
it is minutes and names, not audio and not embeddings. Strict no-export (nothing leaves the
phone) is untouched by a local per-session summary list. Worth one explicit decision whether
decision 3 meant "no audio-derived data" or "no data at all"; the second reading caps the
product at a novelty.

### 33.4 Design and copy, from the current screenshots

- The empty and running screens are calm and readable; the timer as the hero and the single
  status word are right. Two gaps: the group icon in the toolbar has no label and nobody will
  guess "For the room" from it (a first-run card that shows it once fixes this); and a running
  session with no rows yet is a lot of white space where a live "sound level" or the enrolment
  circles could live.
- Settings: the rotary knob without a scale is a designer's object; with the presets above it
  becomes usable. "Wipe remembered speakers" as a text button in a settings dialog reads like an
  afterthought for the app's only destructive action; give it its own row with the count.
- "For the room" is the best screen in the app and should be reachable from the notification
  too, since that is where a bystander looks.
- **Name.** "Laberampel" is funny and memorable for families and the owner's bike group; for
  institutions "labern" is disrespectful of children's speech and "Ampel" is precisely the
  visual the app refuses (decision 5), and it carries political baggage in 2026. Keep the name
  for the consumer app; give the educator edition (33.5) a neutral one ("Redezeit" is taken as a
  common word, so something like "Gesprächswaage"). **[owner]**
- Onboarding for kids-first use: pick a colour, say your name, done. No numbers on screen until
  the session ends unless the adult opens them. Consider a "kids view" toggle: bars only.

### 33.5 The Kita/school edition, re-scoped

§31.3's conclusion is kept: sell **educator-vs-children talk share**, not per-child attribution.
Two additions make it both easier to build and more valuable than §31.3 imagined:

1. **Adult/child is learnable from the embeddings the app already computes.** ERes2Net vectors
   encode age and sex strongly; a logistic regression on speechocean762 (children 9-11 and adults,
   already on disk) versus adult corpora gives a first classifier in an afternoon, measurable
   with the harness. 3-6-year-olds remain unmeasured, but a child-vs-adult boundary is far wider
   than a child-vs-child one, which is the whole point. Fallback: pitch/formant statistics.
2. **Wait time.** Rowe (1974, 1986): teachers wait 0.7-1.5 s after a question; at 3 s or more,
   children's answers grow 300-700 % and "I don't know" drops. Measuring the pause after the
   adult stops speaking needs only the VAD plus the adult/child classifier, no diarization, no
   identity. It is the single best-known, best-evidenced metric in classroom talk research, and
   no on-device tool offers it. Educator talk share plus mean wait time plus children's turn
   count is a complete, defensible "Gesprächskultur" mirror with zero biometrics.
3. **Where it fits**: not the classroom lesson but the rituals German institutions already run:
   Morgenkreis and Kinderkonferenz in the Kita, Klassenrat in the Grundschule (bpb, klassenrat.org
   and every Land's Demokratiepädagogik material describe exactly a 5-8 person round with a
   child moderator and a "Zeitwächter"). The app is the Zeitwächter's tool. This is also the
   answer to §31.2's positioning question: the product is a tool for an existing ritual, never a
   new behaviour.
4. **Money.** Play's billing library needs `INTERNET` (§31.3); the alternatives that keep the
   guarantee: a paid Play listing (the purchase happens in the Play Store app, not in ours);
   managed Google Play / invoiced site licences to Träger; and, the model that actually works for
   nonprofit education tech in Germany, **a free app plus paid Fortbildung** (a half-day
   "Gesprächskultur mit Kindern" workshop for a Kita team, with the app as the take-home tool).
   The Träger buys training, which they have a budget line for; nobody has a budget line for a
   €3 app. Price anchor: comparable US classroom-talk analytics (TeachFX) sell per teacher per
   year in the low hundreds of dollars and are cloud-based, which is a non-starter for a German
   school; "the app that cannot phone home" is the sales pitch in that room.

### 33.6 The nonprofit and the money that does not come from users

- Purpose under §52 AO: "Förderung der Erziehung" and "Förderung des demokratischen
  Staatswesens" both fit; the app is the project, the Verein (or an existing one adopting it,
  §31.2) is the vehicle.
- **Prototype Fund**, round 03: applications 1 Oct-30 Nov 2026, up to €95 k for a team /
  €47.5 k for an individual over six months, open source required, Germany-resident, current focus
  data security and infrastructure (prototypefund.de/en/application). A privacy-by-construction
  app with an enforced no-network build is squarely inside that focus; the family/education story
  is the "gesellschaftlicher Nutzen". This requires the repo to be public (§31.2 lists that as an
  open decision; the fund makes it a prerequisite). **[owner]**
  Checked on the fund's own pages 2026-09-20 (prototypefund.de/en/application, /en/tracks): three
  tracks from Class 03 (Innovation, Up and Coming for ≤ 25-year-olds and students, Resilience for
  alternatives to Big Tech; Laberampel is Innovation); funding 1 Jun-30 Nov 2027, optional Second
  Stage Dec 2027-Mar 2028 (up to €31 650 individual / €63 000 team, must be requested in the
  original application); individuals up to €47 500, teams of up to four up to €95 000, paid as a
  95 % grant with 5 % own contribution shown on a bank statement, quarterly in arrears at a
  standard €50/h (more with proof); the applicant is a private person resident in Germany or a
  GbR, never a Verein or company; employed applicants need the employer's release for the hours;
  the fund's own guideline is 80 % of hours on development; FOSS licence required, proprietary
  excluded, no "vibe coding"; existing projects are eligible if the funded part is a clearly
  separable new module; mandatory: a remote application workshop (Feb/Mar 2027), kick-off in
  Berlin (~1 Jun 2027), Demo Day in Berlin (~30 Nov 2027), regular check-ins, travel paid.
  Application = ~15 short form questions in German or English (idea, social issue, technical
  plan, status of the existing project and what is new, similar approaches, users and reach,
  milestones, hours, a public repository link, background).
- NLnet / NGI Zero (EU, privacy and trust technology, small grants €5-50 k) is the second fit.
- **What the money should buy** is worked out in `docs/FUNDING_PROPOSALS.md` (2026-09-21): an
  open children's far-field corpus, a child-aware model, a behaviour study, the institutional
  paper kit, wait time, and reproducible distribution, with packages per funder.
- German education foundations (DKJS, Robert Bosch, Mercator) fund programmes, not apps; the
  Fortbildung model in 33.5 is what they would fund.
- Distribution to activists and educators needs F-Droid (they distrust Play, §31.2); F-Droid
  requires building the native library from source, which is the one piece of engineering the
  nonprofit path adds. A reproducible build is also the strongest form of the privacy claim.

### 33.7 Technology beyond the current pipeline, ranked by measured or measurable value

1. Enrolment seeding (33.3 item 2): measurable now on every corpus. Highest expected value.
2. Group presets (33.3 item 1): measured already, ship.
3. Turn and monologue statistics (33.3 item 4): free.
4. Adult/child classifier and wait time (33.5): a week of research-harness work, no new data.
5. Placement check: the largest accuracy predictor is room size and distance (§30.5). A
   first-minute level/SNR readout per slot ("move the phone toward Lena") is worth more than any
   clustering change and is honest about physics.
6. **A browser version.** sherpa-onnx ships WebAssembly builds including VAD, speaker
   embedding and speaker diarization (k2-fsa's Hugging Face space
   "web-assembly-speaker-diarization-sherpa-onnx" is the demo); Silero VAD runs in WASM too.
   Everything stays on-device in the browser tab, no install, no Play, runs on the Kita's laptop
   and on iPhones (a non-goal for native, not for a page). This is the cheapest route to the
   demo-at-the-Elternabend moment and to the 12-tester problem.
7. Not worth it, confirmed again: better segmentation for share error (§30.6), multi-mic
   positional tracking (§18), whole-session re-clustering at ≤7 speakers (§30.9). Overlap
   detection is a *different* feature (interruption counts) and would need a segmentation
   model; park it until turns are shown and someone asks.

### 33.8 Competitors and the market (web research 2026-09-20; URLs in the session, not repeated)

**Nobody ships this.** No app on any store does automatic per-voice speaking-share bars,
on-device, for a room. The closest living products:

| product | what it is | why it is not this |
|---|---|---|
| OnTime (iOS, 2025) | per-person talk time with a live balance bar, **manual tap** | no microphone; $99/month Pro tier for a stopwatch |
| Equal Time | talk time, interruptions, "inclusion score" for Zoom/Meet/Teams, hybrid in-room via diarization | cloud, $15-18/user/month, no mobile app |
| Krisp, Otter, Read AI, Fireflies | talk ratio as a by-product of cloud transcription | cloud, transcript-first |
| TeachFX | teacher vs student talk %, wait time, questions; teacher enrols a voice sample | cloud, audio stored, $10-30 k per school per year |
| Edthena AI Coach | talk chart from uploaded lesson video | cloud, ~$3,450/school/year |
| Lärmampel apps and hardware (Too Noisy, Bouncy Balls, Schooltools, Merlin) | room loudness only | no speakers; €1-8 per app, ~€100 hardware; crowded |
| Time To Talk, GenderEQ, GenderTimer, Woman Interrupted (2015-2017) | live gender airtime by pitch | all dead by 2017; binary, iOS only |
| Anchorman (Uni Oldenburg 2012), Conversation Moderator (IEEE 2020) | research prototypes of exactly this idea | dead |

Google has the technology (Pixel Recorder's on-device Turn-to-Diarize, SpeechCompass CHI 2025)
and ships it as transcription and accessibility, never as fairness. German search
("Redeanteil App", "Gesprächsanteil", "Sprechzeit Kita") finds forum requests for exactly this
tool and no product.

**Evidence the product rests on** (cite these, not the 30-million-word gap, which is contested:
Sperry et al. 2019 vs Golinkoff et al. 2019):
- Woolley et al., Science 2010: equality of turn-taking predicts collective intelligence.
- Demszky et al., LAK 2024: an RCT with 742 tutors where a live "talk meter" raised the student
  talk ratio 13-14 %. The one study that shows **a live bar changes behaviour**.
- Romeo et al., Psychological Science 2018: conversational *turns*, not word counts, predicted
  children's language scores and brain activation (LENA data). Turns over seconds, again.
- Rowe 1974/1986 on wait time (33.5). Snow & Beals 2006 on dinner-table talk and literacy.

**The lesson of the dead wave**: press loved gender airtime apps, retention was zero, and none
was rebuilt as per-person and child-safe. Laberampel's differences are per-person, children,
privacy that can be verified rather than claimed (Kita apps have a bad record: the 2022
Bochum/MPI study found 40 of 42 tracking users), and, if 33.3's history decision goes that way,
a habit loop.

**Market size, honestly.** The consumer app is a niche with press pull: a family tool that a
few thousand German households will install after one article, and that keeps a few hundred if
history and turns exist. The Verein/meeting use is a long tail. The money, if any, is
institutional: ~55 000 Kitas and ~15 000 Grundschulen in Germany that already run Morgenkreis,
Kinderkonferenz and Klassenrat, buy Lärmampeln per room for ~€100, and cannot buy TeachFX. A
Kita edition priced like a Lärmampel (one-off per room or site licence via managed Play or
invoice) plus paid Fortbildung is the realistic path; it undercuts the US comparables by two
orders of magnitude and fits how Kitas buy. Bavaria's EduCheck Digital and Baden-Württemberg's
app guidance both favour offline apps that process no personal data, which is the pitch.

**Positioning line**: the Lärmampel's sibling, for *who* rather than *how loud*; the app that
cannot phone home. Marketing that follows from the architecture: invite people to check the
manifest; F-Droid; a public repo; one blog post per measured claim (the corpora work is content).
Channels for families: Familienzentren, Elternabende, Erziehungsberatung, the "Familienrat"
method community; for schools: Demokratiepädagogik networks (klassenrat.org, bpb material);
for Kitas: Fachberatungen of the big Träger and the Unfallkassen that already promote
Lärmampeln.

### 33.9 What to do, in order

1. Owner items already listed in `STATUS.md` (model card licence, keystore backup, field run,
   German review, FGS video for Play).
2. Group presets, turn counts, "hasn't had a turn" hint, colour grid replacing the JitPack
   picker, dependency verification: a week, no research risk.
3. Measure enrolment seeding on the harness; if it wins, build "say your name". This is the
   feature that makes the family product credible.
4. **[owner]** decisions: local session history (decision 3's scope), repo public (Prototype
   Fund needs it by 30 Nov 2026), name for the educator edition.
5. Adult/child classifier plus wait time in the harness; then the educator edition as a build
   flavour without "Remember".
6. WebAssembly demo page, for Elternabende and iPhones.

## 34. Work order after §33 (owner, 2026-09-20): the shared specification

_The owner's decisions on §33, and the one specification the Android app, the browser app and
the research harness implement against. Everything numeric here is a default; the harness
measurements in 34.9 may move the enrolment length and the classifier threshold before release.
Agents working on one stream must not edit this file; report back and it gets integrated here._

### 34.1 Decisions taken (also appended to §9)

14. **Group presets** (Adults / Mixed / Children) ship; the knob stays as the fine control.
15. **Turns are recorded and shown next to seconds**, with a rationale page (34.7).
16. **Loudness is measured per speaker**, and a **level-only mode** exists for the school market
    with no speaker discrimination at all. Decision 5 (never a traffic light) is narrowed to the
    *fairness* display: the level-only mode may use the classic Lärmampel colours, because that
    is what a Kita expects from a Lärmampel and there is no person behind the colour.
17. **The browser app is a first-class target with feature parity**, not a preview: teachers
    have laptops and beamers, not work phones. The "no iOS" non-goal (§1) now means "no native
    iOS app"; the browser app runs on iPhones and iPads.
18. **The colour picker is in-house** (regain code control, drop the 2021 JitPack library).
19. **Session-only enrolment ("say your name")** ships; **adult/child classification** ships as
    a mode once the harness has measured it.
20. **The repository will be made public at some point** under a licence still to be chosen
    (34.8 has the analysis); the current MIT stays until then.

### 34.2 Modes

A session runs in exactly one mode, chosen on the setup screen and stored in settings:

| mode | pipeline | display | who it is for |
|---|---|---|---|
| **Voices** (default) | VAD → segments → embedding → clustering → per-slot time, turns, loudness | one row/arc per voice | families, meetings |
| **Adults vs children** | VAD → segments → embedding → adult/child classifier (no clustering, no identity) | two bars: adults, children; turns and wait time later | Kita, Klassenrat, educator self-reflection |
| **Level only** | VAD + frame RMS, embedder never loaded | a level meter with a "too loud" line; classic Lärmampel colours | classrooms; the no-discrimination mode |

No mode persists anything new. Enrolment embeddings live in RAM only (34.4).

### 34.3 Group presets

`groupPreset ∈ {ADULTS, MIXED, CHILDREN, CUSTOM}` → similarity threshold 0.40 / 0.50 / 0.55 /
the knob's value (§30.10's measured band). Selecting a preset sets the knob; touching the knob
sets the preset to CUSTOM. The preset chips sit on the setup screen under the count chips
("Who's talking? Adults / Mixed / Children"); the knob stays in Settings (decision 8). Applies
live like the knob.

### 34.4 Session-only enrolment ("say your name")

- Setup screen, Voices mode: under the count chips, one tile per expected speaker (2-8):
  colour swatch, name field, a microphone button. Tapping the button captures until **3.0 s of
  VAD speech** have accumulated or **8 s** have elapsed (whichever first), embeds the speech in
  ≤ 2 s chunks exactly as the session pipeline does, and stores the **mean of the chunk
  embeddings** as that tile's seed. The tile shows a check mark; tapping again re-records.
- Seeds and names go to the service at Start as Intent extras (192 floats each, ≤ 8) and seed
  the clusterer first, in tile order, count 1 each (same mechanics as remembered profiles).
  Remembered profiles are seeded after them; a remembered profile whose cosine similarity to any
  enrolment seed is ≥ the active threshold is skipped (same person, no second slot). Enrolled
  slots are protected from eviction like remembered slots.
- Lifetime: same as names today (in memory, survives Stop → Start, cleared by "New session"
  only if the person clears the tiles; gone when the app process ends). Never written anywhere;
  `PrivacyStorageAuditTest` gets an enrolment step so this is checked, not asserted.
- The harness measures the enrolment length (34.9); 3.0 s is the default until then.

### 34.5 Turns and loudness

**Turn**: a maximal run of segments assigned to one slot such that consecutive segments of that
slot are separated by less than `TURN_GAP_MS = 2000` (gap = this segment's start − previous
segment's end of the same slot, start = arrival time − duration) and no segment of another slot
lies between them. A turn is counted when it starts. Per slot: `turns`, `longestTurnMs` (sum of
its segments' durations), `currentTurnMs`. A backchannel from someone else ends a turn; the
rationale page says so. Display: "12 turns · longest 1:40" under the time and share; the
"hasn't had a turn in a while" hint fires for a slot with ≥ 1 turn that has had none for
`TURN_SILENCE_HINT_MS = 300_000` while others have; advisory, like the blended-row hint.

**Loudness**: per segment, RMS over the int16 samples → dBFS = 20·log10(rms / 32768). Per
slot a duration-weighted mean. Shown as a relative marker only ("louder than the group by
4 dB"), only when |difference to the duration-weighted session mean| ≥ 3 dB, and only when the
"Show loudness" setting is on (default off for Voices, on for the school modes). Phones apply
AGC unevenly, so the number is a hint, never a measurement; the rationale page says so.

**Level-only mode**: RMS per 512-sample frame, EMA with a 300 ms time constant, in dBFS. A big
meter, a "too loud" line the person sets by tapping "this is too loud" while the room is at
that level (stored per device in settings as dBFS, default −18), three bands (below −6 dB of
the line, within, above) in the classic green/amber/red. Optional short chime above the line
(off by default). Percentage of session time above the line in the summary.

### 34.6 Adult/child classifier

Logistic regression on the L2-normalised ERes2Net embedding: `p(child) = σ(w·x + b)`, weights
exported by the harness to `research/models/adult_child_logreg.json` (`model_id`, `weights[192]`,
`bias`, `threshold`, training-set description, held-out accuracy by age band) and copied into
the app (`assets/`) and the browser app. Per segment: class = p ≥ threshold. Adults-vs-children
mode sums durations and turns per class straight from segments, no clustering. In Voices mode
the classifier is not shown (a wrong "child" tag on a row is worse than nothing).

### 34.7 Layout, colours, rationale page

- **Table view**: a ring (custom View / canvas): one arc per slot, length ∝ share, in the slot's
  colour, turn count as small ticks on the arc, no oriented text inside the ring, the names in a
  legend below. Toggle "Table view" in the toolbar, persisted; landscape defaults to it.
- **Big-screen view** (browser): fullscreen, bars or ring at beamer size, high contrast, no
  controls visible, `F` to toggle.
- **Colour picker**: an in-house dialog with 12 fixed swatches, the eight Okabe-Ito colours
  first (colour-blind safe), then four more from the brand palette; `SPEAKER_COLORS` becomes
  the same list. The JitPack `ColorPicker` dependency is removed.
- **Rationale page**: `docs/rationale/index.html` (English) and `docs/rationale/de.html`
  (German), static HTML with no scripts, written to be shown in a WebView from the app and
  linked from the browser app: why share and turns are both shown, what a turn is, what
  loudness can and cannot tell, the family use, the educator use including §87 BetrVG / MAVO
  (voluntary, self-administered, never visible to the Leitung), the accuracy caveats with the
  §30 numbers, and the privacy design.

### 34.8 Browser app (`web/`)

Static site, no build step required to run (ES modules), deployable as a folder on any host or
opened from disk; PWA manifest and service worker so it works offline after the first load.
Pipeline identical to Android: Silero VAD with the ported state machine (parity-checked against
`research/results/vad_parity_reference.json`), `SegmentAccumulator`, ERes2Net via sherpa-onnx's
WebAssembly build pinned to the app's v1.13.7 (fallback if the wasm bundle does not expose the
embedding extractor: onnxruntime-web on the same `.onnx` with a JS fbank, accepted only with a
parity test of cosine ≥ 0.99 against harness embeddings on a fixture), `OnlineClusterer` with
the count prior, `BlendedSlotDetector`, turns, loudness, all three modes, presets, enrolment,
"For the room", the rationale page, microphone device selection with a note that laptop
microphones are poor and a USB/Bluetooth conference microphone helps, big-screen view.
Privacy: a `Content-Security-Policy` meta tag with `connect-src 'none'` after load (the model
and wasm are same-origin files), no analytics, no storage of audio or embeddings; `localStorage`
only for the same settings Android keeps. Vendored binaries are fetched by
`web/scripts/fetch_vendored_deps.sh` with checksums, mirroring the app. Tests: node's test
runner on the ported pipeline classes, plus the VAD and embedding parity checks. Remembered
speakers: not in the browser app for now (no Keystore equivalent; a WebCrypto-encrypted
IndexedDB store is possible later); everything else has parity.

### 34.9 Harness measurements this work needs

1. **Enrolment seeding** (`scripts/evaluate_enrolment_seeding.py`): for every session in
   AISHELL-4, LibriCSS, ICSI and the composed set, told the true count, seed each true speaker
   from the first N ∈ {2, 3, 5, 10} s of their ground-truth speech (mean of ≤ 2 s chunk
   embeddings), run the shipped online pipeline over the whole session, score identity-matched
   share error and DER against unseeded at the true count and at the default of 3. Report
   whether the count prior and the preset threshold still matter once seeds exist. Caveat to
   record: corpus enrolment is in-session speech, real enrolment is a read sentence before it.
2. **Adult/child classifier** (`scripts/train_adult_child_classifier.py`): speechocean762
   (ages 6-43, children ≤ 12 vs adults ≥ 18, speakers held out by group) plus adult far-field
   segments from AMI/ICSI/AISHELL-4 as extra negatives so the classifier is not a
   recording-condition detector; logistic regression on L2-normalised ERes2Net embeddings;
   report held-out accuracy per age band (6-8, 9-11, 12-14, adults) and the false-child rate on
   far-field adult meetings; export the JSON above. Known limit: 3-6-year-olds are absent from
   every corpus on disk; say so in the results file.

### 34.10 Licence for a public repository (analysis; decision 20 is still open)

The owner wants a licence that makes competition difficult while letting enthusiasts modify the
app. The candidates, with the two constraints that bite (Prototype Fund and F-Droid both require
an OSI/FSF-recognised open-source licence; the vendored Apache-2.0/MIT parts are compatible
with all of them):

| licence | competitors | enthusiasts | OSI | Prototype Fund / F-Droid |
|---|---|---|---|---|
| MIT (current) | free to take everything, including into a closed product | yes | yes | yes |
| **AGPL-3.0** | may sell it, but must publish every modification, including for network use; no closed fork, no quiet feature theft | yes | yes | yes |
| PolyForm Noncommercial 1.0.0 | commercial use forbidden without a separate licence from the Verein | yes (noncommercial) | no | **no** |
| Business Source 1.1 (converts to an open licence after N years) | production use restricted until the change date | yes | no | no |
| Elastic 2.0 / SSPL | forbids offering it as a service, otherwise open-ish | yes | no | no |

Recommendation: **AGPL-3.0 plus a registered word mark on the name**, and a contributor
licence agreement from day one so the Verein can dual-license (AGPL publicly, a commercial
licence to a Träger that wants a white-label build). The mark, not the code, is what stops a
competitor in the market that matters: anyone may ship an AGPL fork, nobody may call it
Laberampel or use the icon. This keeps the Prototype Fund and F-Droid open. If the owner prefers
the stronger PolyForm Noncommercial, the price is those two channels; that trade is the decision.

## 35. Outcomes of the §34 work order (2026-09-20)

### 35.1 Harness: enrolment seeding and the adult/child classifier (§34.9)

Both measured on 2026-09-20; 63 harness tests pass. Results in `research/results/enrolment_seeding.md`
and `research/results/adult_child_classifier.md`; §30.2's corpus caveats apply throughout.

**Enrolment seeding** (24 sessions: AISHELL-4, LibriCSS, ICSI, composed; seeds = mean of ≤ 2 s
chunk embeddings of each speaker's first N s of solo ground-truth speech; shipped pipeline
otherwise):
- Seeding roughly **halves share error**: 4.2 → 2.4 pp mean, 10.2 → 6.1 pp worst speaker, DER
  0.326 → 0.256 (3 s seeds, told the true count). LibriCSS at eight speakers 3.9 → 0.7 pp; the
  composed set barely moves (each voice carries its own room).
- **Length**: identity-matched error is flat from 2 s on, but the *named* error (tile i = slot i,
  no re-matching, which is what the person sees) is 3.5 pp at 2 s (worst 10.0), 2.6 at 3 s
  (worst 6.7), 2.4 at 5 s, 2.3 at 10 s. **3.0 s of VAD speech stays; 5 s if the tile tolerates it;
  never 2 s.** The 8 s cap is fine.
- **Seeds must keep adapting**: frozen seeds are worse at every length (named 7.2 vs 3.5 pp at
  2 s). The running mean stays.
- **The count prior stops mattering once everyone is enrolled** (2.4 pp at the true count vs 2.2
  at the default 3; unseeded 4.2 vs 5.9): the tiles are the count.
- Preset 0.40 vs 0.50 is indistinguishable with seeds on these adult corpora (2.4 vs 2.3 pp);
  the preset's value for children (§30.10) is not testable here, since no corpus with turn labels
  has children.
- Caveat: corpus "enrolment" is in-session speech under the session microphone; real enrolment
  is a read sentence beforehand, possibly at a different distance. Needs the owner's recordings.

**Adult/child classifier** (logistic regression, numpy + scipy L-BFGS, L2 = 1e-3 by grouped CV,
class-balanced, on L2-normalised ERes2Net embeddings; speechocean762 split by speaker, 77 child +
96 adult speakers to train, 27 + 32 held out, seed 20260920; plus 4 500 far-field adult segments
from AMI table array, ICSI and AISHELL-4, with 7 held-out meeting sessions for the far-field
false-child rate):
- **Threshold 0.47**: held-out accuracy 97.8 % overall (81.4 % on speechocean762 alone), child
  recall 92.2 %, child precision 73.8 %, far-field adults called child 0.2 %. Per band: 6-8
  99.3 %, 9-11 83.0 %, 12 90.0 %, 26+ 97.8 %; 13-17 (not trained on) 45.6 % called child.
- The literal §34.9 rule ("max child recall with far-field false-child ≤ 5 %") picks 0.20, which
  calls 57 % of close-talk held-out adults child; the ≤ 5 % constraint was kept and the best
  balanced accuracy within it chosen. Documented in the results file with the sweep.
- **Known weakness: young adult women.** 18-25-year-old women are called child 44.7 % of the time
  (18-25 men 17.5 %, 26+ 2.2 %); the training set fits no better, so it is the embedding, not the
  fit. Kita staff are largely young women. The rationale page says so; the adults-vs-children
  mode is to be read as a trend, not a count, until a pitch feature or a different model fixes it.
- **3-6-year-olds are absent from every corpus on disk**; the Kita end is unmeasured, stated in
  the results file and in the JSON's `trained_on`.
- Exported: `research/models/adult_child_logreg.json` (`model_id` `eres2net-voxceleb-16k-v1`,
  asserted equal to `SpeakerEmbedder.MODEL_ID` by a test; 192 weights, bias, threshold) and
  `adult_child_logreg_examples.json` (three raw embeddings with p(child) 0.9554 / 0.2311 / 0.2296,
  tolerance 1e-6) so the Kotlin and JS ports are checked against the same numbers.
- New harness code: `src/laberampel_research/{enrolment,adult_child}.py`,
  `scripts/{evaluate_enrolment_seeding,train_adult_child_classifier}.py`, 18 tests.

### 35.2 Android app (§34.2-§34.7)

Built 2026-09-20; verified on the API 36 emulator only (no microphone), so every real-audio
behaviour below is unverified until the owner runs it on the Pixel. Unit tests 61 → 97 (JVM,
Paparazzi goldens re-recorded plus four new: ring and colour picker in both themes), instrumented
25 → 26 (the privacy audit gained an enrolment run), all green; permission allowlist unchanged.

What shipped, and the decisions the spec left open:
- **Presets** (`GroupPreset` in `SessionMode.kt`, `AppSettings.applyGroupPreset` /
  `applyKnobThreshold`): chips "Who's talking?" on the setup screen and, because the setup screen
  is hidden while running, mirrored in the Settings dialog next to the knob, which is the live
  path. A knob left exactly on a preset value reads as that preset; anything else is CUSTOM with
  a hint line rather than a fourth chip.
- **Turns and loudness** (`TurnTracker`, `LoudnessMeter`): fed in the service next to the
  aggregator; rows show "N turns · longest m:ss"; the loudness line only at |Δ| ≥ 3 dB with "Show
  loudness" on, which is stored per mode (off Voices, on the school modes); the quiet-slot hint is
  checked on the 1 s elapsed tick and requires another slot to have *started* a turn in the last
  five minutes, so a general pause flags nobody. Turns survive rotation and appear in the summary.
- **Modes** (`SessionMode`): chips with a one-line description. Level-only: `LevelMeter` (EMA on
  power, 300 ms, −60…0 dBFS, frames above the line counted whether or not they are speech),
  `LevelMeterView` (since §46 `LevelMeterBar`) with the classic three colours (only here, decision 16), "This is too loud"
  sets the line to the current level (persisted, live), `ToneGenerator` chime on the notification
  stream, 180 ms, ≥ 3 s apart, upward crossings only, off by default; the embedder is never
  constructed in this mode. Adults vs children: `AdultChildClassifier` (double precision,
  L2-normalised, `model_id` checked against `SpeakerEmbedder.MODEL_ID`, a missing or foreign
  asset disables the chip with "not available in this build"), two fixed non-renamable rows in
  palette colours 1-2, no clustering, no blended-row or more-than-expected hints. The harness's
  weights are in `assets/adult_child_logreg.json`; `AdultChildClassifierTest` reproduces the
  three harness example probabilities to 1e-6 and checks that skipping normalisation fails.
- **Enrolment** (`EnrolmentTilesView` -- since §46 `EnrolmentTiles` + `EnrolmentTilesState` -- `EnrolmentRecorder`, `EnrolmentSession`): tiles with
  swatch, name, microphone/check and clear; recording stops at 3.0 s of VAD speech or 8 s
  ("Didn't hear enough" on timeout); the mean of the chunk embeddings is held in a process-wide
  RAM object, deliberately outside the saved-state Bundle, cleared only by the tile's ✕ or process
  end. Seeds travel as a packed FloatArray extra; the service seeds them first (count 1, still a
  running mean, §35.1), then remembered profiles minus any with cosine ≥ threshold to a seed;
  enrolled slots are protected in `findEvictableSlot`. A named-but-unrecorded tile is assigned to
  the next free slot in speaking order, the same heuristic plain names always had (open question:
  whether it should be assigned at all).
- **Table view** (`ShareRingView`, since §46 `ShareRing`): arcs ∝ share, per-turn ticks with a 3° minimum spacing, the
  current speaker's arc 1.3× thicker, no text inside, TalkBack description listing every slice, a
  legend below with tap-to-rename in Voices; toolbar toggle persisted, landscape defaults to it,
  hidden in level-only.
- **Colour picker** (`SpeakerColorPicker`): twelve 48 dp swatches, Okabe-Ito ×8 then #332B5C
  #4A4290 #7B6BC4 #5F5C72, named content descriptions in both languages, `SPEAKER_COLORS =
  PALETTE`. The `Dhaval2404:ColorPicker` dependency is gone; JitPack stays for `android-vad`;
  notices updated. The launcher icon keeps its literal three dots.
- **Rationale page** (`RationaleActivity`): WebView over `assets/rationale/{index,de}.html`
  (locale-chosen), JavaScript off, `blockNetworkLoads = true` (needs no permission; only
  *allowing* network loads would), file and content access off; `app/scripts/copy_rationale.sh`
  copies from `docs/rationale/`, the source of truth.
- German twins exist for every new string. `LISTING.md` unchanged; store screenshots still show
  the old palette and need retaking.

Not verified (owner's Pixel): enrolment and seeded-slot behaviour with real voices, the
remembered-profile skip at the threshold, turn counts and the quiet hint on real speech, loudness
markers, the level meter and the −18 dBFS default against a real room, whether the chime feeds
back into the meter, the classifier on real children, and TalkBack on the ring.

**R8 release build verified by hand** (same day, x86_64 release slice on the API 36 emulator):
the setup screen renders with the "Adults vs children" chip enabled, which means the classifier
asset loaded and its `model_id` matched under minification; an adults-vs-children session starts
(embedder and classifier constructed), stops into the summary, and the rationale WebView renders
from assets; no errors in logcat. Release slices: arm64 81.7 MB, x86_64 90.9 MB, universal 214.6 MB.

### 35.3 Browser app (`web/`, §34.8)

Built 2026-09-20 as a static ES-module site with no build step and no npm dependencies (runtime
or dev); `cd web && npm test` runs 80 node tests, `web/README.md` has the serve and test commands.
Feature parity with Android except remembered speakers (§34.8): count chips, mode chips, presets,
enrolment tiles, microphone selector with the laptop-microphone note, Voices rows with bars,
turns and loudness, the ring, big-screen mode (`F`/`Esc`), settings, summary, level-only with
meter and line, adults vs children, "For the room", the rationale link, English and German
(`?lang=`, not persisted), light and dark, PWA manifest and service worker.

Verified: **VAD parity 0 mismatches over 625 frames** against `research/results/vad_parity_reference.json`,
in node and in Chrome; **embedding parity cosine 1.000000 on five fixture clips** (bar 0.99),
in node and in Chrome, 66-149 ms per clip single-threaded; the classifier reproduces the three
harness example probabilities to 1e-6; the UI driven end to end in the Browser tool with
`getUserMedia` patched to loop the AMI fixture (no microphone exists here); a privacy scan test
(`test/no_network.test.mjs`, the analogue of `ManifestPermissionsTest`) asserts no absolute URLs,
no network API outside three named same-origin fetches, no storage API outside `settings.js`,
and the CSP directives present.

Decisions: **sherpa-onnx's wasm was not usable**: the v1.13.7 speaker-diarization bundle exports
only the offline diarization API with its own baked-in models, and the VAD bundle is sherpa's VAD
state machine, not android-vad's. So the §34.8 fallback shipped: onnxruntime-web (1.29.0, the
nearest stable to the app's 1.28.0 pin, which has no npm release; §13's telemetry-file concern
has no counterpart in a wasm build behind the CSP) running the app's exact `silero_vad.onnx`
(extracted from the android-vad 2.0.6 AAR) and the same ERes2Net `.onnx`, with a JS port of
kaldi-native-fbank v1.22.3 using sherpa's options for a 3D-Speaker model (80 bins, 25/10 ms,
Povey window, dither 0, DC removal, pre-emphasis 0.97, `snip_edges=false`, high-freq 7600 Hz,
`FLT_EPSILON` log floor, global-mean subtraction from the model metadata), accepted only because
parity passes. Audio runs in an AudioWorklet feeding a Worker; `numThreads = 1` (no COOP/COEP
needed). `getUserMedia` has AGC, noise suppression and echo cancellation off, mirroring
`VOICE_RECOGNITION`. CSP (meta tag): `default-src 'self'; script-src 'self' 'wasm-unsafe-eval';
worker-src 'self'; connect-src 'self'; …; media-src 'none'; object-src 'none'; frame-src 'none';
base-uri 'none'; form-action 'none'`; `connect-src 'self'` rather than `'none'` because the wasm
and models are same-origin fetches and a policy cannot change after load; `for-the-room.html`
uses `'none'`. A meta CSP does not govern Workers, so hosts must send the same policy as a
header (README). Vendored into gitignored `web/vendor/` (41 MB) by
`web/scripts/fetch_vendored_deps.sh` with checksums, listed in `web/THIRD_PARTY_PROVENANCE.md`;
`web/models/adult_child_logreg.json` is a committed copy of the harness file.

Not verified: the service worker (registration fails in the automation browser with a generic
fetch error although `sw.js` serves correctly; check in a normal browser), real microphones and
rooms, Safari/iOS (16 kHz AudioContext, module workers), the resampler on hardware. Open:
`sw.js`'s `CACHE_VERSION` must be bumped by hand per release; whether a laptop in a big room
wants noise suppression on; whether the language choice should persist.

## 36. Supply chain: dependency verification and the MediaStore audit (2026-09-20)

§33.1 item 1: "no `INTERNET` permission" proves nothing leaves over the network, but a
dependency could still hand data to shared storage, and the two JitPack artifacts are built from
movable tags with no checksum. Two locks, both verified to bite:

1. **`gradle/verification-metadata.xml`**: SHA-256 for every artifact Gradle resolves (502
   components, plugins and the JitPack `android-vad` included), generated with
   `./gradlew --write-verification-metadata sha256 assembleDebug assembleRelease
   assembleDebugAndroidTest testDebugUnitTest`. Gradle now refuses any artifact whose checksum
   differs, in CI too (CI runs the same tasks; nothing to configure). Checked by tampering the
   `silero-2.0.6.aar` checksum: `assembleDebug` fails at resolution; restored, it builds.
   Signatures are off (`verify-signatures=false`): JitPack does not sign, and checksums pinned in
   git are the guarantee wanted here. **Any dependency bump means regenerating with the same
   command and reviewing the diff**; a changed checksum for an *unchanged* version is the event
   this file exists to catch, never something to regenerate over.

   **Generate with an empty `GRADLE_USER_HOME`** (2026-09-21). The first metadata was written
   against the warm local cache and missed two parent POMs (`guava-parent-33.5.0-jre.pom`,
   `kotlin-bom-1.8.21.pom`): Gradle records only what it resolves during the writing build,
   and with a warm cache it does not re-read a parent POM it has already parsed, so every CI run
   from the §36 commit to 2026-09-21 failed at `processDebugNavigationResources` before a single
   test ran, while local builds passed. The two entries were added by hand, each checksum
   confirmed against the cached file, a fresh download and Maven Central's own sidecar; then all
   four configurations were built with `GRADLE_USER_HOME` pointing at an empty directory (on the
   spare SSD) and passed. That is the procedure for a bump: `GRADLE_USER_HOME=/media/konrad/
   xtraspace/tmp/gradle-home-fresh ./gradlew --write-verification-metadata sha256 …`, then the
   same tasks once more without `--write-…` from the same empty home, then the diff review.
2. **`PrivacyStorageAuditTest` watches MediaStore**: row counts in `Audio.Media`, `Downloads` and
   `Files` (external volume) before and after each pipeline run must be identical. On API 29+ an
   app needs no permission to insert its own files there and, without media permissions, the
   query returns exactly the rows the app itself contributed, which is the set that must stay
   empty. A third test proves the detector is live: it inserts one pending Downloads row under
   the app's identity, sees both counts rise by one, deletes it, sees them fall. That self-check
   earned its keep on the first run: a plain query does not return pending or trashed rows
   (API 30+), so the first version of the detector saw nothing, and a dependency staging a
   file as pending would have passed the audit. The query now asks for pending and trashed rows
   explicitly (`QUERY_ARG_MATCH_PENDING` / `_TRASHED`; `setIncludePending` on API 29).
   Instrumented tests 26 → 27.

Still outside these locks, by design: the share sheet (an `Intent` the app never sends; a
grep-level review rule), the clipboard (unreadable from a background test on API 29+; the app
never touches `ClipboardManager`), and the vendored binaries, which are checksum-pinned by
`fetch_vendored_deps.sh` already.

## 37. Hosting: laberampel.de (2026-09-20)

The owner registered **laberampel.de** on 2026-09-20 (INWX, via the infrastructure repo's
`dns/inwx.py register`). It replaces `laberampel.konradvoelkel.de` as the privacy-policy URL in
§14.2, `PRIVACY_POLICY.md` and `store_listing/LISTING.md`, and it carries everything the project
needs to publish: the landing page, `/privacy` for Play, `/app/` for the browser app, `/download/`
for the APKs, later the Play link.

**Where it runs.** The owner's Hetzner VPS (Debian 13, Caddy as the only process on the network),
managed exclusively by the infrastructure repo `~/files/work/server` (its README: "this repo is
the only thing that manages the server"; project repos deliver content, never playbooks). That
repo got on 2026-09-20: `dns/zones/laberampel.de.yml` (apex + `www` → the server, CAA for Let's
Encrypt, Null-MX + `v=spf1 -all` + DMARC reject because the domain sends no mail), a role
`laberampel` (docroot `/srv/laberampel/www` owned by `admin` as the rsync target, a Caddy site
`/etc/caddy/sites/laberampel.caddy`, `www` 301 → apex), the inventory entries
`laberampel_domain: laberampel.de` / `laberampel_redirect_domains: [www.laberampel.de]`, and a
`site.yml` entry (`make site TAGS=laberampel`). The rendered site file passed `caddy validate` on
the server. Same shape as `bubatzblick.de` (role `bubatzweb`), which went live the same day.

**Headers.** Two Content-Security-Policies, as disjoint Caddy matchers: under `/app/*` exactly
the policy `web/index.html` carries in its `<meta>` tag (§35.3: a Worker honours only the
header), elsewhere `script-src 'none'; connect-src 'none'` with `style-src 'unsafe-inline'`
because `docs/rationale/*.html` has a `<style>` block for the Android WebView. Plus
`X-Content-Type-Options`, `X-Frame-Options DENY`, `Referrer-Policy no-referrer`, HSTS one year,
`Content-Type application/vnd.android.package-archive` + `Content-Disposition attachment` for
`/download/*.apk`, `Cache-Control` a day for `/download/*`, `/app/vendor/*`, `/app/icons/*` and
`no-cache` for everything else (the app shell and `sw.js` revalidate). No access log: Caddy logs
nothing by default and the role turns nothing on.

**What this repo contributes** (`site/`): `index.html` (English), `de.html` (German draft, same
review caveat as `values-de`), `impressum.html` (§ 5 DDG Anbieterkennzeichnung with the owner's
public address as on bubatzblick.de, the website's own Art. 13 DSGVO notice: no cookies, no
tracking, Hetzner as host, no access log; the e-mail alias `laberampel@konradvoelkel.com` is the
owner's to create), `site.css` (tokens of `web/css/app.css`), `robots.txt`, and two scripts:

- `site/build.sh [OUT]` assembles the tree: the pages; `privacy.html` rendered by pandoc from
  `PRIVACY_POLICY.md` minus its italic maintainers' preamble, so the hosted policy is the file
  by construction (the file's own rule: word-for-word); `docs/rationale/` at the path the
  browser app already links (`../docs/rationale/`); `app/` = `web/` minus tests, scripts and
  package files, with `sw.js`'s `CACHE_VERSION` stamped `laberampel-web-<12 hex of a hash over
  the tree>`, which retires the manual bump §35.3 left open; `download/laberampel-<versionName>-
  {arm64-v8a,universal}.apk` from `app/build/outputs/apk/release/` (refused if
  `output-metadata.json` is not the source tree's `versionName`) with `SHA256SUMS`; the pages'
  placeholders (version, build date, file names, sizes) filled; then zstd/gzip (brotli if
  installed) sidecars for Caddy's `precompressed`. Needs pandoc, rsync, zstd, a release build and
  `web/vendor/`. `.claude/launch.json` config `site` serves the result on port 8766.
- `site/deploy.sh` builds into a temp dir and `rsync -a --delete`s it to `admin@<server>:
  /srv/laberampel/www/` (`site/site.env` names domain, host, path; `DRY_RUN=1` shows the
  transfer). The APKs are copied with their mtimes, so an unchanged release is not re-uploaded.

The landing page states the signing certificate's SHA-256 fingerprint
(`44:2a:ef:db:…:65:4a`, `apksigner verify --print-certs`) so a sideloaded APK can be checked
against the same key a Play install will carry — **provided Play App Signing is enrolled with
this key** ("use existing key", export from the keystore) rather than a Google-generated one;
otherwise a sideloaded install cannot be updated from Play without uninstalling. Owner decision at
Play enrolment time (§14.2).

**Go-live** (done 2026-09-20, 21:30-22:00): steps 1-3 below ran in order; DENIC's `inactive` did
need the nameserver re-save (active at 21:45, resolvable on public resolvers within minutes),
Let's Encrypt issued on the first request, and step 4 passed: every path 200 with zstd
precompression, the strict CSP on `/app/js/audio/pipeline_worker.js`, the APK served as
`application/vnd.android.package-archive` + attachment, `www` 301, `Server` header gone,
`SHA256SUMS` identical to the local build, and **the service worker installs and activates on
the real origin** (scope `/app/`, 39 files cached, no console errors) — closing §35.3's open item.
The owner sideloaded the arm64 APK from the page on the Pixel the same evening: installed and ran
fine. The steps, for the next release:

**Deploy on every CI-green push** was considered the same evening and dropped by the owner: it
would put either the release keystore (to build APKs) or a server SSH key in GitHub secrets, and
the Android CI does not run the browser tests, so the gate would be weaker than it sounds. A
release stays: `./gradlew assembleRelease` locally, then `site/deploy.sh`.
1. `cd ~/files/work/server && dns/inwx.py create-zone laberampel.de --yes && dns/inwx.py plan
   laberampel.de && dns/inwx.py apply laberampel.de --yes`. DENIC listed the domain as
   `inactive` on 2026-09-20 (registered, INWX nameservers named, no zone), so the delegation
   becomes active only once INWX's servers answer; if DENIC still says `inactive` an hour after
   the zone exists, re-save the nameservers (`dns/inwx.py nameservers laberampel.de ns.inwx.de
   ns2.inwx.de ns3.inwx.eu --yes`) to trigger a fresh check. Verify: `dig +short A laberampel.de`.
2. `make site TAGS=laberampel` in the server repo (docroot + Caddy site; Caddy then obtains the
   certificate on the first request — only after step 1, or it retries against NXDOMAIN).
3. `site/deploy.sh` here (after `./gradlew assembleRelease` and `web/scripts/fetch_vendored_deps.sh`).
4. Check `https://laberampel.de/privacy`, `/app/` (service worker in a normal browser — the
   §35.3 open item — and the CSP header on `/app/js/audio/pipeline_worker.js`), `/download/`
   on the Pixel (install from the browser), `www.` redirect, `curl -I` for the headers.
5. §14.2: the Play Console policy URL is `https://laberampel.de/privacy` (live).

Not decided by this: whether the German landing copy and the missing German policy translation
matter for the Play listing (Play accepts an English policy); a licence page for the browser
app beyond `THIRD_PARTY_PROVENANCE.md`; the Play badge once a listing exists; whether the
domain should also carry the future public repository link (§34.10).

## 38. Brand: magenta, derived not picked (2026-09-24)

The owner's six projects (bubatzkarte, laberampel, autokorrektur, datasciencebook, eidlbook,
eipybook) were put on one colour system on 2026-09-22; the ledger lives outside this repo
(`~/files/personal/orga/boxes-ledger.html` § Farbsystem) and the project's own copy is
`BRANDING.md`, gitignored because the owner owns it, not this repo. laberampel's hue is **345°,
magenta**. The system's rule: all six share lightness and chroma and differ only in hue, worked in
OKLCH because equal L and C there also *look* equally light and equally colourful; hues stand at
least 40° apart; **if something does not fit, L or C move for all six, never one hex**.

Why magenta here, in the ledger's words: the app shows speaking shares and has a level mode, so
red, yellow and green are signal colours of the surface and cannot be the brand. Magenta is far
from all three. The old seed — the launcher's indigo `#332B5C`, `oklch(0.32 0.084 288)` — was also
too close to eidlbook's violet 295°.

### 38.1 Three anchors, everything else derived

The ledger fixes three values, and this repo reproduces all three to the last digit
(`tools/brand_palette.py`, which is also where the check lives):

| role | OKLCH | hex | note |
|---|---|---|---|
| brand | `oklch(0.52 0.12 345)` | `#984979` | white on it is **5.89:1**, AA |
| light surface | `oklch(0.95 0.03 345)` | `#FEE7F3` | badges, hints, containers |
| dark accent | `oklch(0.75 0.12 345)` | `#E48EBF` | dark mode |

`L = 0.52` is where white text just clears AA; `C = 0.12` is as colourful as sRGB gets at that
lightness for *every* hue, which is what lets six projects share one number.

Everything else — the Material 3 role ladder, the page furniture for the browser app, the site and
the rationale pages — is generated at hue 345 from a fixed table of lightnesses, with chroma
reduced only where sRGB cannot hold it (L and H stay exact). `python3 tools/brand_palette.py`
prints the table and checks **18 contrast pairs**; all pass, the tightest being white on the brand
at 5.89:1 and `muted` on `surface-2` at 5.36:1. The Material theme builder was deliberately *not*
used: it works in HCT and would have produced a seventh, slightly different magenta.

`oklch()` is written directly in CSS as the ledger asks, each line preceded by its hex fallback;
Chrome resolves the tokens natively (verified: `--brand` computes to `oklch(0.52 0.12 345)`, not
the fallback). Android, being XML, gets the hex.

### 38.2 What did not change

The **Ampel colours of the display stay** (ledger's instruction): `level_below/near/above` and the
browser's band labels are untouched. So are the **Okabe-Ito eight**, the colours the app actually
assigns to speakers (§34.7), and the launcher foreground's three literal dots — they sit inside a
white speech bubble, not on the background, so the background could change freely.

### 38.3 The speaker palette's last four, re-derived (a judgment call)

`speaker_9..12` were "four from the brand indigo family" — literally the old brand's hexes. With
the brand magenta they were dead references, so they were replaced. Two facts shaped what by:

- The clusterer's hard cap is 8 (`OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS`) and `speakerColor()`
  indexes the list by slot, so **slots 9-12 are never assigned automatically**. They are
  hand-pick swatches in `SpeakerColorPicker` and nowhere else.
- Okabe-Ito's reddish purple `#CC79A7` is at hue **346.3°** — 1.3° from the new brand. The brand is
  perceptually a darker twin of a colour the app already uses.

The four were chosen to maximise the smallest Oklab distance between any pair involving one of
them, measured under normal vision and simulated protanopia, deuteranopia and tritanopia (Machado
et al. 2009, severity 1.0). Result **0.0285 → 0.0866**, a 3× improvement, which also retires a real
defect: the old `#7B6BC4` and Okabe's `#0072B2` are 0.029 apart for a protanope, i.e. the same
colour. The new four are `#1A4901` forest, `#602D93` purple, `#D4BB82` sand, `#984979` — the brand
itself, so "the app's own colour" is choosable. Their order keeps the brand out of the 4-column
grid cell directly under `#CC79A7`.

What the search taught us, so nobody repeats it:

- **Lightness, not hue, separates colours that appear together.** A set at equal L and C — the rule
  that governs the six *brands*, which never appear together — scores 0.0365, barely above the old
  four. The cross-project rule is the wrong rule inside one palette.
- A ladder at the brand hue is impossible: above L≈0.8 magenta washes out against white.
- A free optimiser reaches for dark olive (hue ~110), perceptually roomy and visually wrong for
  this app; that band is excluded by hand. Hand-designed alternatives (teal, charcoal) measured
  *worse* than the status quo — 0.013-0.024 — which is why this is recorded as measured, not felt.
- The palette's floor, 0.020 between `#CC79A7` and `#999999` under deuteranopia, is Okabe-Ito's
  own and out of scope.
- **Noted, not fixed here**: `contrastingInk()` puts a white check mark on `#999999` at **2.85:1**,
  just under the 3:1 WCAG 1.4.11 asks of a graphical object. That is an app behaviour change, not a
  branding one, so it was left to the owner — who took it the same day. §38.7 has the fix, and why
  the 0.30 threshold suggested here was the wrong number.

`python3 tools/speaker_palette.py --check` re-measures all of this and fails if either the Android
or the browser list drifts from the other.

### 38.4 Surfaces changed

Android `colors.xml` (brand roles and `speaker_9..12`), `values/themes.xml`,
`values-night/themes.xml`, `ic_launcher_background.xml`; the browser app's token block,
`ui/colours.js`, `icons/icon.svg` and both `theme-color` metas; `site/site.css`; both rationale
pages, recopied into the assets by `app/scripts/copy_rationale.sh`. The eight Paparazzi goldens
that carry brand colour were re-recorded (`shareRing` did not move — it only draws Okabe-Ito).

The Play listing's two brand images are regenerated by `tools/render_store_assets.py`: the 512 px
icon is rendered from the adaptive-icon vectors themselves, so it cannot drift from the launcher,
and the feature graphic is recoloured pixel-wise in OKLCH — old-brand hues moved to 345 keeping
their lightness relationship, so the panel band and every anti-aliased edge survive while the white
text and the three dots, nowhere near the old hue, are left alone.

**Still to do, owner-gated**: the five store screenshots are device captures of the old palette and
need a real run (they were already on STATUS.md's list); and `laberampel.de` serves the old colours
until someone runs `site/deploy.sh`, which is live infrastructure and needs the owner's go-ahead.

### 38.5 Deploying the brand without republishing the app (2026-09-24)

The owner asked for the site; `site/build.sh` always rebuilds `/download/` from
`app/build/outputs/apk/release/` and rewrites `SHA256SUMS`, and `deploy.sh` rsyncs with
`--delete`, so a plain deploy would have republished **different bytes under the same
`laberampel-0.1.0-*.apk` names**. The local release build (2026-09-21) is not the one that went
live (2026-09-20): identical sizes to the byte, different hashes — R8 output is not reproducible
across runs here. Both are pre-branding anyway, so no deploy could have put a magenta APK on the
page without a version bump. The landing page tells people to check the APK against a published
SHA-256, and §14.2's rule is that versionCode rises with every published build; silently changing
what 0.1.0 means would break both. The owner chose **pages only**.

Two switches make that explicit and repeatable:

- `deploy.sh KEEP_DOWNLOAD=1` adds `--exclude=/download/***`. rsync's `--delete` does not remove
  excluded paths, so the server's APKs and `SHA256SUMS` survive untouched.
- `build.sh APK_BUILD_DATE=<date>` keeps the page's "built" line describing the *published* APKs
  rather than the local rebuild. Sizes and file names were already identical, so nothing else on
  the page needed pinning.

Fixed while there: `deploy.sh` piped rsync into `grep` under `set -o pipefail`, so a non-matching
grep returned 1 and the script reported failure after a **successful** upload — this rsync's
`--info=stats1` prints none of the `Number of ...` lines it grepped for. It now keeps rsync's own
exit status and itemises what moved.

Deployed 2026-09-24: 39 files (the pages, `site.css`, the app's CSS/JS/icons/`sw.js` — whose
`CACHE_VERSION` restamped itself to `laberampel-web-c96e2287a46f`, so the offline cache
invalidates — both rationale pages, and the precompressed sidecars). Nothing deleted. Verified
after: the brand live in `site.css`, `/app/css/app.css` (as `oklch(0.52 0.12 345)`) and the
rationale; `/download/`'s two checksums, byte sizes and `Last-Modified` unchanged; `/`, `/privacy`,
`/app/`, the worker, `/docs/rationale/` and `/impressum.html` all 200; `www.` still 301.

**The APK on the download page is still the indigo build.** It catches up at the next version
bump (0.1.1 / versionCode 3, tagged `v*`), which is the owner's release decision — as are the five
store screenshots, still device captures of the old palette.

### 38.6 0.1.1: the magenta app, and the store screenshots retaken (2026-09-24)

The owner asked for the APK to carry the brand too, which §38.5 had deferred as a release
decision. So:

**versionCode 3, versionName 0.1.1.** The comment in `app/build.gradle.kts` now records what each
code was spent on: 1 = the `v0.1.0-alpha` GitHub release, 2 = the 0.1.0 APKs published on
laberampel.de on 2026-09-20, 3 = this one. No Play upload has ever happened; a code is spent by
*publishing*, not by Play. `assembleRelease` is signed with the owner's keystore as before —
verified, `apksigner` reports `442aefdb…654a`, the same certificate the landing page tells people
to check, so the fingerprint published there stays correct.

**The five store screenshots were retaken** on the emulator by the procedure `store_listing/
LISTING.md` records (API 36, release build, `wm size 1344x2680`, `wm density 432`, SystemUI demo
mode, 24-bit RGB), and the emulator's size, density, demo mode and night mode were reset after.
They needed retaking twice over: the old set was the indigo theme *and* predated §34, so it showed
neither the mode chips, nor the group presets, nor the enrolment tiles. `02_main_listening_light`
is still the weak one — the emulator has no microphone, so it shows a running session with no
bars. A screenshot of a real conversation still needs the physical device, and the listing is
thin until it exists.

**Deployed 2026-09-24**, 15 files: the two 0.1.1 APKs, `SHA256SUMS`, and the version
placeholders on the landing, German and privacy pages. Verified after: the published checksums
equal the local build's byte for byte (`e21a0083…` arm64, `ce08dc61…` universal), the 0.1.0 names
404, every path 200, `www.` still 301, and `/app/css/app.css` still serves the brand as
`oklch(0.52 0.12 345)`. Tagged `v0.1.1`, which arms `verifyVersionCodeBumped`: `assembleRelease`
now refuses until versionCode passes 3. CI is unaffected — it builds debug only.

**Publishing 0.1.1 replaces 0.1.0 on the download page**: `rsync --delete` removes the superseded
APKs, so the old file names 404 and their checksums become unverifiable-because-absent rather than
wrong. That is the intended shape — one published version, one set of checksums — and the reason
§38.5 refused to overwrite 0.1.0 in place instead.

## 39. kontakt@laberampel.de (2026-09-24, done)

The Impressum carries `laberampel [at] konradvoelkel [punkt] com`. The owner wants
`kontakt@laberampel.de`, done the way `bubatzblick.de` was on 2026-09-24: **Fastmail**, with the
domain's Null-MX removed and MX/SPF/DKIM in its place, plus a catchall.

Today the zone says the opposite of mail on purpose — `MX "."` (Null-MX, RFC 7505), `v=spf1 -all`,
DMARC reject — so `kontakt@laberampel.de` cannot work until that is replaced. The zone file in the
infrastructure repo (`~/files/work/server/dns/zones/laberampel.de.yml`) has been **prepared and not
applied**: Fastmail MX at priority 10/20, one SPF `include:spf.messagingengine.com -all`, the three
`fm{n}._domainkey` DKIM CNAMEs, DMARC staying at reject with `rua=mailto:kontakt@laberampel.de`.
SPF is `-all`, not the `?all` Fastmail suggests, as on konradvoelkel.com and bubatzblick.de, and
there is exactly one SPF record — two is an RFC 7208 permerror, the bug that had to be fixed on
konradvoelkel.com.

**Two things gate it, neither knowable from a repo:**

1. `laberampel.de` has to exist under Fastmail → Settings → Domains, with `kontakt@` and the
   catchall. Without it Fastmail refuses mail for the domain and the new MX records only move the
   bounce. This is an account action on an external service — the owner's.
2. Fastmail names the MX hosts **per domain**: `eu1`/`eu2` for bubatzblick.de, still `in1`/`in2`
   for konradvoelkel.com. The prepared zone assumes `eu1`/`eu2` (what a domain added now should
   get) and says so in its header; read the real pair off that page and correct it before `apply`.

**Order matters**, and it was followed on 2026-09-24: Fastmail first (domain added, `kontakt@`
plus catchall "sent to me", MX pair read off the instructions page — `eu1`/`eu2`, as the zone
assumed), then `inwx.py apply --prune`, then Fastmail's own check flipped the domain to "Active.
MX records set". Verified before touching the Impressum: an SMTP probe against
`eu1-smtp.messagingengine.com` answers **250 Ok** for `kontakt@laberampel.de` while an unknown
domain gets "Relay access denied" — so the address really accepts mail. Only then was
`site/impressum.html` flipped to `kontakt [at] laberampel [punkt] de` and deployed.

The deploy was a **single-file upload**, not `site/deploy.sh`: `build.sh` insists on release APKs
matching the source version (the tree is at 0.1.2, the published APKs are 0.1.1), and building a
release is not part of an Impressum change. `impressum.html` plus its `.gz`/`.zst` variants went
to `/srv/laberampel/www/` by rsync — the compressed copies matter, Caddy serves `precompressed`
and would otherwise keep handing out the stale text. Next full `deploy.sh` run reproduces the
same page from the repo.

### 39.1 `DOWNLOAD_VERSION`: deploying pages between releases (2026-09-24)

The hand-rsync §39 had to fall back on is now unnecessary. The cause was structural, not a
one-off: since §38.5 the source tree deliberately runs *ahead* of the published release (0.1.2 in
the tree, 0.1.1 on the download page), so `build.sh`'s check that the release APKs carry the
source `versionName` fails for every pages-only deploy — an Impressum fix, a typo, a policy
edit — and demands a release build that has no reason to exist.

`DOWNLOAD_VERSION` names the version the *site describes*, which is the published one:

    DRY_RUN=1 KEEP_DOWNLOAD=1 DOWNLOAD_VERSION=0.1.1 site/deploy.sh

The APK check still bites — it now compares against the release being described instead of
against whatever the tree has moved on to — so a wrong value is refused, with the error naming
`DOWNLOAD_VERSION` as one of the two ways out. Omitted, nothing changes: a full release deploy
behaves exactly as before. `deploy.sh` passes it through and mentions it next to `KEEP_DOWNLOAD`
and `APK_BUILD_DATE`, the three switches that together describe "publish the pages, leave the
release alone".

Checked three ways before use: no override still refuses (0.1.2 vs the 0.1.1 APKs), a nonsense
override refuses, and `DOWNLOAD_VERSION=0.1.1` builds a tree whose landing page names version
0.1.1, the 0.1.1 file names and the published build date, and whose Impressum carries
`kontakt@laberampel.de`. A dry run against the live server then reported **every difference as
timestamp-only**. Note what that does and does not prove: `<f..t` says the *size* matches and the
mtime does not, so a same-length edit — a twelve-character hash, say — itemises exactly like an
untouched file. The bytes were checked separately, by diffing the built pages against what the
server serves; do that rather than reading reproducibility out of the itemisation.

### 39.2 The docroot's permissions, and an rsync flag that did nothing (2026-09-25)

`rsync -a` carries the *local* build directory's permissions to the server, and `site/build.sh`
builds under the owner's umask 002, so every deploy left `/srv/laberampel/www` at 0775/0664 while
`make site` in the infrastructure repo puts it back to 0755/0644. The docroot flipped between the
two depending on who touched it last. Caddy only ever reads these files, so 755/644 is the answer,
and `--chmod=D755,F644` is how rsync is told to write that instead of what the umask produced.

The first attempt paired `--chmod` with `--no-perms` — the server's rights are the server's — and
**that combination normalises nothing**. `--chmod` applies only to files rsync actually transfers,
and `--no-perms` additionally forbids permission-only updates on the ones it skips; a deploy with
no content change therefore touches no mode at all. Measured after such a deploy: still 133 files
at 0664 and 14 directories at 0775, the only 0644 files being the nine `onnxruntime-web` vendor
blobs, which arrive that way from `fetch_vendored_deps.sh`. Dropping `--no-perms` leaves `-p` (from
`-a`) comparing modes on unchanged files too, with `--chmod` supplying the target: the next deploy
itemised 121 `.f...p`, 12 `<f..tp` and 14 directory updates and left 142 files at 0644 and 15
directories at 0755, no outliers. `/download/` keeps 0775/0664 because `KEEP_DOWNLOAD=1` excludes
it; fixing that would mean a deploy that republishes the APKs, which is what the flag prevents.

Two things this cost an extra round trip to notice, worth remembering. `deploy.sh`'s summary
filters itemisation lines beginning with `.`, which is precisely the shape of a permission-only
update, so all 133 of them were invisible in the script's own output and the run still reported
"12 file(s) changed" — the evidence came from a separate dry run and `stat` over ssh. And an
`rsync -n` that prints nothing interesting is not evidence that a flag worked; it is evidence that
rsync found nothing to do, which is a different sentence.

### 38.7 `contrastingInk()`: the threshold is a derivation, not a preference (2026-09-24)

§38.3 left the grey swatch's 2.85:1 check mark to the owner and suggested lowering the luminance
threshold from 0.35 to 0.30. Measuring all twelve swatches before changing anything showed **0.30
would have been a patch, not a fix**: it repairs `#999999` and leaves `#CC79A7` at 3.06:1, over the
bar by luck rather than by construction. Nothing about 0.30 — or 0.35 — was derived.

There is no judgment left in this number. WCAG 2.1 contrast is `(L1+0.05)/(L2+0.05)`, so on a
swatch of relative luminance `Y` white ink scores `1.05/(Y+0.05)` and black scores `(Y+0.05)/0.05`.
The two curves cross where `(Y+0.05)² = 1.05·0.05`, i.e.

    Y = sqrt(1.05 * 0.05) - 0.05 = 0.179128784747792

Above it black is the better ink, below it white is; testing `Y` against this constant *is* the
statement "use whichever ink has more contrast". Both apps now carry it as
`INK_CROSSOVER_LUMINANCE` with the derivation in the comment, and
`tools/speaker_palette.py --check` re-derives it and fails if either copy drifts.

What it did to the palette, measured:

| threshold | ink flips | worst check mark |
|---|---|---|
| 0.35 (before) | — | **2.85:1** `#999999` |
| 0.30 (§38.3's suggestion) | slot 8 | **3.06:1** `#CC79A7` |
| 0.1791 (derived) | slots 3, 6, 7, 8 → black | **5.19:1** `#0072B2` |

Four swatches flip from a white check to a black one: `#009E73` 3.42→6.14, `#D55E00` 3.87→5.43,
`#CC79A7` 3.06→6.86, `#999999` 2.85→7.37. Nothing else in either app reads the threshold, and no
automatically assigned colour is affected in any other place — the check mark is the only ink
`contrastingInk()` draws. `INK_MIN = 3.0` in the checker is therefore now a real bar for all
twelve rather than a note with two exemptions, and the palette clears it with 2.2× headroom.

The Paparazzi goldens for `colorPickerDialog` were re-recorded: the fixture selects slot 2
(`#009E73`), which is one of the four that flips, so light and dark both changed and both verify.


## 40. A refused microphone now says so (2026-09-25)

`MainActivity`'s permission callback held the only code TODO left in the repo: on a denial it set
the status line back to "Not listening" and stopped there. Tapping Start and getting nothing back
is indistinguishable from a broken button, and the app's whole case for itself -- that it listens
without recording -- is exactly the thing a person refusing the microphone has not been told.

Reading the callback to fix it turned up a second, quieter fault in the same four lines. It tested
`results[RECORD_AUDIO] == true`, but `requestPermissionsThenStart()` launches only the permissions
that are *missing*: with the microphone already granted and just `POST_NOTIFICATIONS` outstanding,
the result map has no `RECORD_AUDIO` key at all, the `null == true` read that absence as a refusal,
and the session never started. The user saw a prompt about notifications, answered it, and watched
Start do nothing -- reproducible on the emulator by denying notifications once (Android marks it
`USER_FIXED`, so the second request returns denied without any UI). The callback now asks
`checkSelfPermission` what is actually true instead of inferring it from which keys came back.

What a denial says now:

- **Microphone, still askable** (`shouldShowRequestPermissionRationale` true) -- a dialog: what the
  app measures, that nothing is recorded and that it has no internet permission at all, then *Ask
  again* / *Not now*. Asking again is cheaper for everyone than a trip through Settings.
- **Microphone, permanently denied** -- the same explanation plus the fact that Android will not
  prompt again, then *Open settings* (`ACTION_APPLICATION_DETAILS_SETTINGS` for this package) /
  *Not now*.
- **Either way**, `tvStatus` becomes "Not listening — no microphone permission", so the reason
  survives the dialog being dismissed and is there for a screen reader, next to the other capture
  states (`status_mic_silenced`, `status_mic_failed`) rather than in a new place of its own.
- **Notifications** -- the session starts regardless, because a foreground service runs with or
  without a visible notification; it only loses the Stop action in the shade, and the in-app Stop
  is on screen. That is a one-line Snackbar, not a blocker. Its text needs three lines at a large
  display font in both languages, so `snackbar_text`'s `maxLines` is raised from the default two:
  a clipped half-sentence would be worse than saying nothing.

Verified on the emulator (720x1280, debug build) by revoking both permissions and walking each
path: first denial -> the Ask again dialog; second denial -> the Open settings dialog, whose button
lands on Laberampel's App info page; microphone granted with notifications `USER_FIXED` -> the
session starts and the Snackbar appears, which is the case that used to do nothing at all. Repeated
with the app locale forced to `de-DE` (`cmd locale set-app-locales`) to check the German copy fits.

The TODO was tagged "Phase 5 accessibility pass", a phase numbering this plan no longer uses; there
is no Phase 5 to defer it to, which is part of why it sat there. The repo now has no `TODO`,
`FIXME` or `XXX` markers in any source file.


## 41. Two setup-screen bugs the owner found by turning the phone (2026-09-27)

Reported from real use, and both invisible to every test the repo had: names typed into the
enrolment tiles came back wrong after a rotation, and the settings dialog could not be scrolled, so
its lower half was unreachable. Neither is about the pipeline; both are about what the platform does
with a view tree that was built in code.

### 41.1 One view id for every tile, so every tile got one tile's name

`EnrolmentTilesView` (the View of the time; §46 replaced it with `EnrolmentTiles`, which has no view ids to share and keeps the focused tile through a save-time `Saver`) builds one row per expected speaker, and every row's name field is the same
code, so every one of them carried `R.id.enrolmentTileName`. The view-state map a configuration
change saves into is a `SparseArray` keyed by view id: the rows are saved in order, each writing at
that one key, so only the last tile's `TextView.SavedState` survived -- and on the way back every
tile was restored from it. `EditText.getFreezesText()` is true, so that state carries the text.

Reproduced on the headless emulator (Pixel_9_Pro_XL, debug build) by typing Anna / Bert / Cleo into
the three tiles and setting `user_rotation`: all three read **Cleo** afterwards, and stayed Cleo
back in portrait. Worse than a display glitch, because each restore fires the field's
`doAfterTextChanged`, which writes into `EnrolmentSession` -- so the corrupted names were the ones
that would have gone on to the session's slots, under someone else's voice and colour. A tile named
between two empty ones lost its name entirely: the last (empty) tile won, and the watcher then
removed the entry.

The fix is that the tiles' state is `EnrolmentSession`'s alone: `dispatchFreezeSelfOnly` /
`dispatchThawSelfOnly` stop the platform saving and restoring the children at all. That is the
answer rather than a workaround for two reasons. `EnrolmentSession` is a process-scoped object in
RAM, so it survives a configuration change on its own and `setTileCount` rebuilds every row from it
-- there was nothing for the platform to restore that was not already there. And it keeps the tiles'
promise: the hint says the enrolment is gone when the app closes (§34.4), which stays literally true
if the names never enter a platform Bundle that outlives the process. Giving each tile a unique id
would have fixed the symptom while quietly making the names a persisted thing.

The same shared id misplaced the caret, which is the second half of the bug and the one that could
mush names *after* the rotation: the window restores focus by `findViewById` of the focused view's
id, which finds the first tile whatever tile the user was in, so the keyboard came back on Speaker 1
and the next letters landed on the wrong person. Found while checking the fix by hand -- a stray
gesture over the keyboard appended to the wrong tile. `EnrolmentTilesView` now saves the focused
tile and its caret in its own state and claims focus back in a posted message, since the window's
focus pass runs after the view state is restored.

Tests, both of which fail on the old code:

- `EnrolmentTilesStateTest` (JVM, Paparazzi's layoutlib context, so it runs on every `./gradlew
  test` and in CI) drives `saveHierarchyState`/`restoreHierarchyState` directly, which is the
  mechanism a rotation runs: three names, and the named-tile-between-empty-ones case. Before the
  fix: `expected:<[Anna, Bert, Cleo]> but was:<[Cleo, Cleo, Cleo]>`.
- `MainActivityUiTest.enrolmentNamesStayOnTheirOwnTileAcrossARotation` and
  `theCaretStaysOnTheTileItWasInAcrossARotation` (instrumented) rotate the real Activity both ways
  -- landscape is a second layout file, so each direction rebuilds a different hierarchy -- and
  assert the fields, `EnrolmentSession`, and which tile has focus. Before the fix the caret test
  read `expected:<2> but was:<0>`.

No other view in the app is exposed to this: the enrolment name field is the only `EditText` built
in code, and the speaker-row and legend TextViews that share ids per row hold no saved state (they
are neither editable nor selectable) and are re-rendered from the correctly restored `speakerNames`.
The browser app has no equivalent: its tiles are DOM inputs that no configuration change rebuilds.

### 41.2 `setView` does not scroll, so half the settings dialog was out of reach

The settings dialog is a `LinearLayout` handed to `MaterialAlertDialogBuilder.setView`, and an
AlertDialog does not scroll a custom view for you -- only its own message panel scrolls. The dialog
is taller than the window it gets: on the emulator profile (1344x2992, 480 dpi) it ended at "Wipe
remembered speakers" in **portrait**, with the dimming toggle, the loudness toggle, the chime
toggle, the licences button and the debug-only microphone-path selector inflated but with no way to
reach them. Landscape is strictly worse. The owner hit it as "often something would not be readable
there".

Now a `NestedScrollView` around the content column, the same pattern
`dialog_remember_speaker_consent.xml` already used. Two things it had to not break, both checked on
the emulator: the rotary threshold knob still drags (40 % -> 86 % by a drag across the dial, because
`RotaryKnobView` already asks its parents not to intercept the gesture), and the debug-build rows
are appended to `R.id.settingsContent` rather than the dialog root, since a `ScrollView` takes one
child and the old code cast the root to `LinearLayout`. The Paparazzi goldens are unchanged: the
snapshots render the layout at its natural height, which the wrapper does not alter.

`MainActivityUiTest.theSettingsDialogScrollsToItsLastControlInLandscape` rotates, opens the dialog
and reaches the licences button with Espresso's `scrollTo()`, which only acts on a view inside a
scrolling container -- so it fails outright if the dialog goes back to being a plain column.

The browser app needs no counterpart: its dialogs are native `<dialog>` elements, which the user
agent gives `overflow-y: auto` and a viewport-bounded `max-height` (verified on the settings dialog:
`max-height: calc(100% - 40px)`, `scrollHeight` 1490, and it scrolls).

### 41.3 The lesson

Repeated rows built in code and given the same view id lose their per-row state, and their focus, at
every configuration change -- silently, because nothing crashes and the count is right. Either the
container owns its children's state (`dispatchFreezeSelfOnly`, when the real state lives elsewhere)
or the rows get distinct ids; there is no third option where the platform guesses. The same class of
omission sat in the settings dialog: a custom dialog view is not scrolled for you. Both are now in
`~/files/work/PLAYBOOK.md` for the sibling projects.

## 42. 0.1.2 published (2026-09-27)

The §41 fixes shipped, because a bug the owner hits by turning the phone is not fixed until the
download page serves the fix.

**versionCode 4, versionName 0.1.2**, signed with the owner's keystore: `apksigner` reports
`442aefdb…654a` on both published slices, the same certificate as 0.1.1 and 0.1.0, so the
fingerprint the landing page asks people to check (`44:2a:ef:db:…:65:4a`) is still correct. No Play
upload; a versionCode is spent by publishing, not by Play (§38.6).

**The R8-minified release build was driven by hand on the emulator** (x86_64 slice, debug build
uninstalled first for the signature), which is the rule the instrumented suite cannot cover because
it tests debug: three names typed into the tiles survived a rotation both ways under R8, the
settings dialog scrolled to the licences button, the licences and For-the-room screens opened, and
`logcat -b crash` was empty. Worth doing rather than assuming: the §41.1 fix is a pair of framework
overrides and §41.2 leans on `NestedScrollView`, both the kind of thing shrinking can touch.

**Deployed the same day**, 15 files, the shape §38.6 describes: the two 0.1.2 APKs added,
`SHA256SUMS` rewritten, the two 0.1.1 APKs removed by `rsync --delete` so their names 404 rather
than serve bytes whose published checksums are gone, and the version placeholders on the landing,
German and privacy pages. Verified after: the published checksums equal the local build byte for
byte (`4c844138…` arm64, `4687fd2c…` universal), the sizes on the server match the local files,
every path 200 (`/`, `/privacy`, `/app/`, `/docs/rationale/`, both APKs, `SHA256SUMS`), the 0.1.1
names 404, `www.` still 301, and the landing page reads "Version 0.1.2, built 2026-09-26" -- the
date is UTC (`date -u -r` on the APK, §39.1), and the build happened just after local midnight.

**The tree moved to versionCode 5 / 0.1.3** immediately, by the rule 4 was set under (§38.5): 0.1.2
now names bytes people can checksum, so the source tree must not claim to be it. A pages-only deploy
between releases therefore needs `DOWNLOAD_VERSION=0.1.2 KEEP_DOWNLOAD=1` again (§39.1).

What this release does *not* change: the store listing (no visual change -- the Paparazzi goldens
are unchanged, so the §38.6 screenshots still show the app as it looks), and nothing about the
open verification items in `STATUS.md`. 0.1.2 is 0.1.1 plus two fixed bugs.

## 43. The app says where it comes from (2026-09-29)

Until now the traffic was one-way: `laberampel.de` sends people to the app, and the app named the
site nowhere -- not a string in either locale, not the manifest, not the shipped assets (the only
URLs in the APK were third-party attribution notices on the licences screen). So nobody holding the
app could reach the rationale in its web form, the privacy page as a citable URL, or the browser
version, and nobody they showed it to could be pointed anywhere. Owner's call, filed 2026-09-27,
built now.

### 43.1 Two places, because they address different people

**Settings, "Laberampel on the web"**: a paragraph and one button, `Open laberampel.de`. The
paragraph is where the browser version is named -- laberampel.de/app, "on a laptop or a beamer,
with nothing to install" -- because on a phone that is information, not an action: the person who
wants it is standing at a laptop, not tapping here. The button carries its own content description
("Open laberampel.de in a browser"), since the label read aloud does not say that it leaves the
app, and the `ic_open_in_new_24` arrow is the only such glyph in the app: in an app whose whole
claim is that nothing leaves the phone, the one control that hands something to another app should
not look like every other button.

**"For the room", the last line**: the address in the same large type as the rest of the notice,
in the brand colour, *not* tappable. That screen is held up for the people being measured, on
someone else's phone; what helps them is something they can read across a table and type into their
own phone later. A button there would only take the notice away from the person reading it.

### 43.2 A link that keeps the app's one promise

`ACTION_VIEW` hands the address to a browser and this process opens no connection, so the app still
has no `INTERNET` permission -- the allowlist and `ManifestPermissionsTest` (§31.4) are untouched,
which is what lets the "no internet permission at all" line on the same screens stay true.

Two things followed from that, and both are the point rather than details:

- **No `<queries>` element.** Since Android 11 `resolveActivity` answers only about packages the app
  can see, and this app declares none, so it cannot see browsers at all. Adding the element would
  have let it enumerate them -- a small piece of device fingerprinting, for an app that is supposed
  to learn nothing. So the app does not ask whether a browser exists; it starts the intent and
  catches `ActivityNotFoundException`. A phone with nothing that handles http is rare but real (a
  locked-down school device), and a button that does nothing when tapped is the worst option.
- **The failure message is a `Toast`**, not the `Snackbar` the rest of the app uses: the settings
  dialog is its own window and is on top at that moment, so a Snackbar anchored in the Activity
  below would be delivered behind it.

### 43.3 What is tested, and the one thing that cannot be

`SiteLinksTest` (JVM, in CI) holds the copy to [SiteLinks]: both locales must name the host, and
both must name `laberampel.de/app`. The failure this guards is not a broken URL but a sentence in
one locale that still names an address the code no longer opens -- invisible, because a missing
German key falls back to English silently and nothing crashes. Checked by mutation: dropping
`/app` from the German sentence fails the test.

`MainActivityUiTest.theSettingsDialogOffersTheWebsiteAndNamesTheBrowserVersion` scrolls to the
button, asserts its content description and that the copy still names the browser app. It does
*not* assert that a browser exists -- that was the first version, and it failed on the emulator,
which was the useful failure: `resolveActivity` returned null while `cmd package resolve-activity`
resolved the same intent to Chrome, which is §43.2's package visibility in action. A test cannot
see what the app deliberately cannot see. So the tap itself was verified by hand: on the emulator
the button handed the URL to Chrome and `laberampel.de` loaded.

Also fixed: `theSettingsDialogScrollsToItsLastControlInLandscape` asserted that the chime toggle and
the licences button were visible at the same time. This block pushed them apart, so it now scrolls
to each in turn -- what §41.2 is about is that every control can be *reached*, not that any two
share a screen. The dialog gained a block a week after it was made scrollable; without §41.2 this
one would have been unreachable on the day it shipped.

The German copy was read on the device in both screens (`cmd locale set-app-locales de-DE`), and the
Paparazzi goldens were re-recorded for the two settings snapshots.

### 43.4 Published as 0.1.3 (2026-09-29)

**versionCode 5, versionName 0.1.3**, tagged `v0.1.3` at the commit the APKs were built from,
signed with the owner's keystore: `apksigner` reports `442aefdb…654a` on both slices, unchanged
since 0.1.0, so the fingerprint on the landing page stays correct.

**The R8-minified build was driven by hand on the emulator** (x86_64 slice) before publishing, the
rule §42 followed: three names across a rotation both ways (§41 still holding under R8), the
settings block reachable and labelled in English and German, and the button actually opening
`laberampel.de` in Chrome -- the one thing no test asserts, for §43.3's reason. `logcat -b crash`
empty.

**Deployed the same day**, 19 files rather than §42's 15: the site now also ships Brotli copies
(`2405420`, brotli required rather than optional), and `curl -H "Accept-Encoding: br"` confirms the
server hands them out (5822 B page, 2056 B on the wire). Both 0.1.3 APKs in, `SHA256SUMS` rewritten,
both 0.1.2 APKs removed by `--delete` so their names 404. Verified after: the published checksums
equal the local build byte for byte (`30614ae8…` arm64, `6195a599…` universal), every path 200, the
0.1.2 names 404, `www.` still 301, and the page reads "Version 0.1.3, built 2026-09-29".

**The tree moved to versionCode 6 / 0.1.4** by the same rule as before (§38.5), so a pages-only
deploy between releases now needs `DOWNLOAD_VERSION=0.1.3 KEEP_DOWNLOAD=1`.

## 44. Browser-app UX test, and three fixes it led to (2026-10-03)

A structured think-aloud usability pass (three personas: a rushed teacher on first run, a skeptical
IT coordinator checking privacy claims, a distracted facilitator mid-setup on a tablet) against
`web/`, run with a weaker model so it would stumble where a real novice would rather than reason
past confusing UI. Scenarios, reports and the distilled, ranked findings are in `web/scenarios/`
and `web/reports/` (`improvements-001.adoc`). Three of the findings were fixed the same day.

### 44.1 The in-app rationale link was broken exactly when the README says to run the app

`index.html`'s "Why share and turns?" pointed at `../docs/rationale/index.html`, which only
resolves once `site/build.sh` has assembled `web/` and `docs/rationale/` as siblings. Serving
`web/` standalone -- `web/README.md`'s own quick start, and this repo's `.claude/launch.json` `web`
config -- 404s it. Fixed by giving the browser app its own local copy, the same pattern
`app/scripts/copy_rationale.sh` already used for Android: `web/scripts/copy_rationale.sh` copies
`docs/rationale/*.html` into `web/rationale/` (committed, like the Android copy), and both links in
`index.html`/`js/ui/app.js` now point there instead. `site/build.sh` needed no change -- its
existing `web/` → `/app/` rsync carries the new local copy along for free, and the top-level
`/docs/rationale/` route `site/index.html`/`de.html` link to directly is untouched.

The same gap existed for the privacy policy, which the app never linked at all. Same fix, new
script: `web/scripts/render_privacy.sh` renders `PRIVACY_POLICY.md` with the same pandoc step
`site/build.sh` uses for the hosted `/privacy` page, into `web/privacy.html`, with a line clarifying
that the browser app has no "remember this speaker" feature (that section of the policy is
Android-only). Linked from the header as "Privacy policy" / "Datenschutz". No absolute URL to the
hosted copy is in the page -- `test/no_network.test.mjs` caught the first draft, which had one, and
that test staying strict is correct, so the cross-reference was dropped rather than excepted.

### 44.2 "Learning voices…" was silent for as long as a minute

Nothing on screen distinguished "still warming up, wait" from "the microphone isn't picking anything
up" -- a session could run a full minute with zero speech detected and the UI would say nothing
different than at second two. `js/ui/app.js` now tracks whether the VAD has seen speech at all this
session and shows a live hint under the placeholder (in both list and ring view): a pulsing dot plus
"Someone is speaking" / "Quiet right now" (reusing the existing header-dot strings) while anything
has been heard, escalating to an explicit "No sound heard yet — check that the right microphone is
selected…" (`web_no_sound_yet`, new, both languages) if nothing has been heard at all after 6
seconds.

### 44.3 A recorded-fixture replay mode, for testing without a microphone

Every UX-test persona hit the same wall this repo's own `web/README.md` already names under "Not
verified here": no microphone in the environment, so no scenario could reach real speaker data. The
only way to test the setup → running → summary flow at all was hand-injecting a `getUserMedia`
override each time.

`js/audio/replay_capture.js` adds `ReplayCapture`, a `Capture` subclass that feeds
`test/fixtures/composed5_fixture.wav` (120 s, five real AMI speakers composed onto one timeline,
CC BY 4.0, already used by the Android instrumented suite) through the same worklet/worker path a
real microphone uses, instead of opening one. `?replay=1` switches the app to it: a loud "Test
mode" banner, a disabled mic selector reading "Test fixture", `test/no_network.test.mjs`'s
`FETCH_ALLOWED` extended by one entry with a comment explaining why (the test's own documented
process for a deliberate exception). The fixture and its attribution file were copied into
`web/test/fixtures/`, deliberately under `test/`, which `site/build.sh` already excludes from the
deployed `/app/` tree -- so `?replay=1` ships inert to production (the fixture fetch 404s there) and
never becomes a public download. Verified against the live app: four of the five composed speakers
separated out within 20 seconds, turn counts and the "heard more voices than you estimated" hint
fired correctly, and the session summary correctly reported real, non-zero speech time.

Browser tests: 84 (`npm test` in `web/`), up from 80 -- one new file (`replay_capture.js`) picked up
by the static scan, `privacy.html` and `rationale/{index,de}.html` added to the same scan and
passing it.

## 45. Open Graph: what a shared laberampel.de link looks like (2026-10-06)

Every page of the site had `<title>` and (on the two landing pages) a `<meta name="description">`,
and nothing else. Pasted into Signal, WhatsApp, Mastodon, Slack, LinkedIn or a forum, a
`laberampel.de` link therefore rendered as a bare URL or, at best, a grey favicon chip — which for
a project whose whole pitch has to be made *before* anyone installs anything is the worst place to
be invisible. Fixed across all seven public pages.

### 45.1 The card image is generated, not drawn

`tools/render_social_card.py` renders `site/social/card-en.png` and `card-de.png`, 1200×630 (the
size every crawler scales from; below 600×315 several of them silently fall back to the small
square card). The script builds an SVG and shells out to inkscape, exactly as
`tools/render_store_assets.py` already does for the Play icon, and the PNGs are committed —
`site/build.sh` must not start depending on inkscape, and the cards change about as often as the
launcher icon does.

Not one colour is typed in it (§38). The magenta gradient is `light.primary` → `light.on_primary_container`
from `tools/brand_palette.py`, the quieter lines are `light.primary_container`, and the three bars
are the first three of the Okabe-Ito eight from `tools/speaker_palette.py` — the same three the app
icon draws, in the icon's own proportions. So the picture is the product's own: three voices, three
very unequal shares of the room. Changing the brand hue regenerates the card; it cannot drift.

The first draft had the English tagline running underneath the bars, which is invisible in a
one-line SVG diff and obvious in the PNG. `check_fit()` now measures every line with PIL against
the 600 px text column before rendering and refuses to write a card whose text would collide — the
fonts installed differ per machine, so this is a per-render check, not a one-off. `--check`
re-renders into a temporary directory and compares, so a stale committed PNG is detectable.

### 45.2 The tags, and why `site/build.sh` checks them

All seven pages (`/`, `/de.html`, `/impressum`, `/privacy`, `/docs/rationale/` and its German
twin, and `/app/`) now carry `og:type/site_name/locale/locale:alternate/url/title/description/image`
with `og:image:{type,width,height,alt}`, plus `twitter:card=summary_large_image` and a
`rel="canonical"`. German pages point at `card-de.png` and declare `de_DE`; English ones at
`card-en.png` and `en_GB`. Three pages that had no `<meta name="description">` at all (Impressum,
both rationale pages, the browser app) gained one, since `og:description` would otherwise have had
nothing to agree with. `/privacy` is generated, so its head lives in `site/build.sh`'s heredoc.

Open Graph resolves nothing relative, so each page has to name `https://laberampel.de` in its own
head — the kind of string that rots in silence, because a wrong card is something only a crawler
ever sees. So `site/build.sh` now sources `site/site.env` (the one file that names the domain) and,
before precompressing, re-reads the built tree: the seven pages must each carry a complete card,
and *every* absolute `og:`/canonical URL anywhere in the output must start with
`https://$SITE_DOMAIN` and resolve to a file this build actually produced (with `/privacy` →
`privacy.html`, as Caddy serves it). Both halves were negative-tested: a renamed card and a changed
`SITE_DOMAIN` each fail the build with exit 1.

### 45.3 The one deliberate exception to the browser app's no-URL rule

`web/index.html` and `web/rationale/*.html` are inside `web/`, which `test/no_network.test.mjs`
scans for *any* absolute http(s) URL — and it duly failed on the new tags, which is the whole point
of that test. §44.1 hit the same wall three days earlier and resolved it the other way: a
cross-reference to the hosted privacy policy was **dropped rather than excepted**, and that was
right. This case is genuinely different and the difference is worth naming, because "§44 said no"
is otherwise the obvious objection:

* that link was for a human to follow, and a relative one worked just as well; Open Graph has no
  relative form at all, so the alternative here is not a different URL but no card;
* a `<meta property="og:…">` is read by crawlers off the *served* HTML. The page never fetches it,
  no browser requests it, and the CSP is untouched — nothing about the app's behaviour changes.

The exception is kept narrow and made to pay for itself: `SOCIAL_TAG` cuts only
`<meta property="og:…" content="…">` and `<link rel="canonical" href="…">` out of the per-file
scan, and two new tests then re-read what was cut — every URL let through must be on
`https://laberampel.de`, at least three must exist (so the scan cannot pass by the tags having
quietly vanished), and `index.html` must carry a complete, correctly-sized card. The third-party
script/stylesheet test skips `rel="canonical"`, which is metadata rather than a loaded resource.
Negative-tested: repointing one `og:image` at `evil.example` fails the suite. Browser tests: **86**,
up from 84.

`app/scripts/copy_rationale.sh` and `web/scripts/copy_rationale.sh` warn on external URLs in the
rationale page for the same reason (offline WebView, `default-src 'self'`); both now exclude the
same two tag shapes, with the same argument in a comment. The copies under
`app/src/main/assets/rationale/` and `web/rationale/` therefore carry the tags too — inert in a
WebView with JavaScript and network off, and the canonical tag correctly points the hosted
duplicate at `/docs/rationale/`.

### 45.4 Deployed 2026-10-07, and what the dry run caught first

Verified against the built tree served locally first, then on the owner's go-ahead deployed with
`DOWNLOAD_VERSION=0.1.3 APK_BUILD_DATE=2026-09-29 KEEP_DOWNLOAD=1` — the pages-only shape (§39.1),
since the tree is at 0.1.4 while 0.1.3 is published. 64 files, `/download/` untouched.

**The dry run earned its keep.** It showed `web/reports/` and `web/scenarios/` — §44's think-aloud
UX reports and persona scenarios — going up as `/app/reports/` and `/app/scenarios/`. Nothing links
to them and nothing ever meant to publish them: `site/build.sh`'s rsync exclude list predates
2026-10-03, when §44 added those directories. §44 had been careful about exactly this for the audio
fixture, which it put under `test/` so it would ship inert; that care had no effect on a directory
the denylist had never heard of. Fixed before deploying, and because a denylist cannot be repaired
only by extending it, the build now also fails on any `.md`/`.adoc` left under the assembled
`/app/` — which is a working document that leaked, since the deployed app is HTML, CSS, JS and
binaries. `THIRD_PARTY_PROVENANCE.md` is excepted by name, because `site/impressum.html` links it
as the browser app's licence list. The guard told those two cases apart on its first run.

Confirmed live afterwards: all seven pages return the expected `og:url`, `og:title`, `og:image`,
`og:image:alt` and `twitter:card`; both cards are served as `image/png` (122 kB / 126 kB); the
reports, the scenarios and the audio fixture all 404; `/download/SHA256SUMS` still lists the 0.1.3
APKs unchanged. This deploy also carried §44's browser-app work live for the first time — the
replay mode, `app/privacy.html` and the local rationale copies.

Platforms cache cards aggressively: links shared before today keep their old blank preview until
each platform re-crawls, and Facebook's and LinkedIn's debuggers force that by hand if it matters.

## 46. Jetpack Compose: the whole UI, in one move (2026-10-07)

Decision 21 (§9). The owner asked on 2026-10-07 whether the app should follow Android 17's
Compose-first guidance and whether the migration costs older devices; the answer given first was
"not now", for the reasons in 46.1, and the owner decided to migrate fully anyway. This section is
the plan, then the outcomes as the work lands.

### 46.1 What was weighed

- **Android 17** (June 2026): all new APIs, libraries and guidance are Compose-only; the View
  toolkit is in maintenance mode -- highly critical fixes only, no deprecation, no removal, interop
  supported "for some time". Google's own advice for existing apps is to convert screens as they are
  touched, not wholesale.
- **Older Android versions are not the cost.** Compose BOM 2026.09.00 (ui 1.12.1, material3 1.4.0)
  needs minSdk 24; this app is at 29 and decision 2 sets the device tier at 2023+ mid-range. No
  device is lost.
- **The official tool is a skill, not an MCP server**: `android skills add --skill
  migrate-xml-views-to-jetpack-compose` converts XML layouts and says so -- "this skill migrates UI
  (XML to Jetpack Compose) only". Our seven layouts are the cheap part; the five Canvas-drawn Views
  (knob, ring, level meter, enrolment tiles, colour picker, ~840 lines) and the 1971-line
  `MainActivity` are a hand port.
- **Real costs here**: dozens of new artifacts through the §36 checksum ritual; the Compose compiler
  pinned to Kotlin 2.4.10 under AGP 9.3's built-in Kotlin (a playbook §6-class trap); the ten
  Paparazzi goldens and both Espresso suites rewritten; redraw-at-audio-rate surfaces that must not
  recompose per frame; and churn on a UI that has not yet heard a real microphone.
- **What it buys**: Compose-only future APIs, a state-driven `MainActivity` a fraction of its size,
  and UI code agents edit more reliably than XML plus View wiring.

### 46.2 Scope

Everything the person sees in `app/`: `MainActivity`, `ForTheRoomActivity`,
`OpenSourceLicensesActivity`, `RationaleActivity`, the three dialogs, the five custom Views, the
menu. Out of scope and untouched: `AudioCaptureService` and the pipeline, `SpeakerProfileStore`,
`AppSettings`, `EnrolmentSession`/`EnrolmentRecorder`, `strings.xml` and `values-de` (every key
stays; Compose reads them with `stringResource`), `colors.xml` (the derived brand palette, §38, read
with `colorResource`; nothing is retyped), the vector drawables, the assets, the browser app, the
site, the harness.

Behaviour that must survive, each with the section that made it a requirement:

- Before / during / after as three screens made of one composition (§29.4 W3); setup column beside
  the list in landscape, which also defaults to the table view (§34.7).
- Rows in stable slot order, updated in place, bars that glide (§29.4 W3); the current speaker
  outlined in their own colour; "might be two people" (§30.11) and "hasn't had a turn" (§34.5)
  hints; the hard-limit and more-than-expected footers (§29.4 W2).
- The status line where a microphone problem outranks speech/silence (§29.4 W4.2); the pulsing
  indicator with its TalkBack descriptions (§32); the elapsed figure and its three captions (§32,
  §34.5).
- Refused microphone: dialog plus status line, "Ask again" or the route into Settings (§40); refused
  notifications: one line (§40).
- Keep-screen-on while running, dimming after three minutes, any touch undoes it (§29.4 W3).
- Enrolment tiles: names and seeds in RAM only (§34.4); each name stays on its own tile and the
  caret on the tile it was in across a rotation (§41.1).
- The settings dialog scrolls, so its last control is reachable in landscape (§41.2); the knob
  keeps its drag inside the scrolling body; threshold and presets apply live, VAD mode only at the
  next start (§19, §34.3); the debug-only profiler toggle and capture-source selector.
- The one outbound link, `ACTION_VIEW` with a Toast when no browser exists (§43); still no
  `INTERNET` permission -- the allowlist task and `ManifestPermissionsTest` are the proof and must
  pass unchanged.
- Remember / forget with the consent checkbox (§11.2); the colour picker's check-mark ink from
  `INK_CROSSOVER_LUMINANCE` (§38.7), still in `SpeakerColorPicker.kt` where
  `tools/speaker_palette.py --check` reads it.
- Level-only mode: the meter in the classic colours (decision 16), the band label, "This is too
  loud", the chime toggle (§34.5).
- The rationale WebView with JavaScript off and network loads blocked (§34.7) -- Compose has no
  WebView of its own, so this is the one `AndroidView`, which is the sanctioned interop.

### 46.3 Toolchain

- `org.jetbrains.kotlin.plugin.compose` at the Kotlin version (2.4.10, one `version.ref`), applied
  to `:app` next to AGP 9.3's built-in Kotlin; `buildFeatures.compose = true`.
- `androidx.compose:compose-bom:2026.09.00`; `material3`, `foundation`, `ui`, `ui-graphics`,
  `ui-tooling-preview`, debug `ui-tooling` and `ui-test-manifest`, androidTest `ui-test-junit4`;
  `activity-compose` 1.13.0; `lifecycle-runtime-compose` and `lifecycle-viewmodel-compose` 2.11.0.
  `core-ktx`, `activity` and `lifecycle` move to the versions those need; the 2023-era
  `androidx.test` pins (playbook §7) move with them since both UI suites are rewritten anyway.
- Removed: `appcompat`, `material`, `constraintlayout`, `coordinatorlayout`, `espresso-core`,
  `espresso-accessibility` (Compose's `enableAccessibilityChecks()` runs the same Accessibility Test
  Framework). The Activities become `ComponentActivity`; the window theme becomes a platform
  `android:Theme.Material.*.NoActionBar` pair -- Compose paints every pixel, the XML theme only sets
  the window background.
- During development Gradle runs with `--dependency-verification=lenient` so new artifacts
  resolve; the last step is the §36 ritual from an empty `GRADLE_USER_HOME` on the spare SSD, then
  the same four tasks strict, then a review of the diff.
- `proguard-rules.pro` is unchanged in what it keeps; Compose ships its own consumer rules. The
  release build is still driven by hand on the emulator afterwards (§30.12).

### 46.4 Shape

- `MainViewModel`: one `MainUiState` (running, speech, health, durations, turns, loudness, level,
  quiet and blended slots, current speaker, names, colours, profile ids, elapsed, mode, table view,
  speaker count) plus the collectors over the service's flows, started when the Activity hands it a
  bound service and cancelled when the session stops. The summary and names ride in a
  `SavedStateHandle` under the same keys `onSaveInstanceState` used, so process death loses nothing
  it did not lose before; the ViewModel itself carries everything across a rotation. Enrolment
  seeds stay in `EnrolmentSession`, never in saved state (§34.4).
- `MainActivity`: binding and unbinding, permissions, window flags (keep-screen-on, dimming,
  `onUserInteraction`), `startForegroundService`, `ACTION_VIEW`, `setContent`.
- Composables, flat in the package like the rest of the code: `LaberampelTheme`, `MainScreen`
  (setup block, status, elapsed, level block, ring + legend, speaker list, footers), `RotaryKnob`
  (+ `RotaryKnobMath`, the pure angle/value functions the JVM tests cover), `ShareRing`,
  `LevelMeterBar` (the pipeline already owns the name `LevelMeter`), `EnrolmentTiles`,
  `SpeakerColorGrid` and its dialog inside `SpeakerColorPicker.kt`, `SettingsDialog`,
  `RenameSpeakerDialog`, the consent and forget dialogs, `ForTheRoomScreen`,
  `OpenSourceLicensesScreen`, `RationaleScreen`.
- Drawing: the ring, the knob and the meter are `Canvas`/`drawBehind` on `State` reads, so a new
  level or a new slice redraws without recomposing the tree.

### 46.5 Tests

- Paparazzi renders composables: the same five subjects, light and dark, re-recorded on purpose
  (the Material 3 Compose components are not pixel-identical to their View twins); the main screen
  snapshot renders `MainScreen` with a fixed empty state instead of an inflated layout.
- `RotaryKnobViewTest` becomes `RotaryKnobMathTest` (clamping, dead-zone snapping, step) on the
  plain JVM; the TalkBack range semantics are asserted on device.
- `EnrolmentTilesStateTest` keeps its two cases against the tiles' state holder.
- `MainActivityUiTest` and `MainActivitySessionTest` move to `createAndroidComposeRule`, with
  accessibility checks on, and keep every case including both rotation tests (§41) and the
  real-session test.
- Untouched: `ManifestPermissionsTest`, `PrivacyStorageAuditTest`, the accuracy and parity suites,
  `SiteLinksTest`, every pipeline unit test.

### 46.6 Order of work

1. Decision in §9, this section, toolchain in the build files, a lenient build to prove the
   compiler plugin applies under built-in Kotlin.
2. Theme and the leaf composables (knob, ring, meter, picker, tiles).
3. The three small screens, then the dialogs, then `MainScreen` + `MainViewModel` + the Activity.
4. Delete the layouts, menu, ids, the five View classes; drop the View dependencies.
5. Tests: Paparazzi re-record, JVM suites, Compose UI suites on the emulator.
6. §36 ritual from an empty Gradle home; release build driven on the emulator; APK size compared
   with §30.12; `tools/speaker_palette.py --check`.
7. `STATUS.md`, `CLAUDE.md`, `open_source_notices.txt`, playbook §4/§6/§7.

### 46.7 Outcomes (2026-10-07, same day)

Done in one session, step by step as 46.6 listed, every step verified before the next.

**What landed.** New: `LaberampelTheme` (+ `TestTags`), `MainScreenModel` (the interface the
screen reads; `MainViewModel` implements it, the test source set's `PreviewMainModel` fakes it),
`MainViewModel`, `MainScreen`, `MainDialogs` (with `SettingsDialogBody` and
`RenameSpeakerDialogBody` exposed for snapshots), `RotaryKnob` + `RotaryKnobMath`, `ShareRing` +
`RingSlice`, `LevelMeterBar` + `LevelMeterScale`, `EnrolmentTiles` + `EnrolmentTilesState`,
`SecondaryScreens` (For the room, licences, rationale), `ic_more_vert_24` and the string
`more_options` (EN/DE) for the overflow that holds the rationale page. Rewritten as Compose hosts:
the four Activities. Deleted: the four View classes, eight layouts, the menu, `ids.xml`; the two
`themes.xml` are platform `android:Theme.Material*.NoActionBar` stubs. Gone from the dependency
list: `appcompat`, `material`, `constraintlayout`, `coordinatorlayout`; in: the Compose BOM
2026.09.00 set, `activity-compose`, `lifecycle-runtime/viewmodel-compose`,
`ui-test-junit4(-accessibility)`; `core-ktx`, `activity`, `lifecycle` and the 2023-era
`androidx.test` pins moved up. `open_source_notices.txt` names the new set and no longer Material
Components. 37 source, test, resource and build files changed: about 3 950 lines added and
2 400 removed, the verification metadata (+924/−380) and the ten goldens aside.

**Toolchain.** The compiler plugin at `version.ref = "kotlin"` applied and compiled under AGP
9.3's built-in Kotlin on the first lenient build. Two things only the build could tell: the
vector drawables' `?attr/colorControlNormal` tint stops linking without AppCompat (now
`?android:attr/colorControlNormal`), and R8 reported Tink's compile-only Error Prone annotations
as missing classes -- Material Components had been carrying `error_prone_annotations`
transitively -- so `proguard-rules.pro` gained three `-dontwarn` lines next to the existing
`javax.annotation` ones. Nothing else in the keep rules changed.

**Tests.** 103 unit tests pass, the ten Paparazzi goldens re-recorded over composables (the five
subjects of before, light and dark; checked by eye: the magenta theme, the knob at 0.40, the
picker's black check mark on `#009E73` per §38.7, the ring's ticks). 31 instrumented tests pass
on the emulator, `ManifestPermissionsTest` and `PrivacyStorageAuditTest` untouched and green. The
Compose UI suites kept every case, and five of the eleven failed first for reasons worth keeping
(playbook §3.7): Material 3's extended FAB carries no text in its merged semantics, so the record
button now sets its label as `contentDescription` (the View had to, too) and the tests match on
that; `rememberSaveable` is positional, and the tiles are composed from two call sites (portrait,
landscape), so the saved focus and the fields' `TextFieldValue`s carry explicit keys; which tile
has the caret is written by a `Saver` that reads the live value at save time, because the
teardown's own focus loss arrived before the first attempt's window-focus heuristic could tell it
from a tap elsewhere; a scrolling dialog body needs `performScrollTo()` before
`assertIsDisplayed()` on a small AVD; and a session a failed case leaves running hides the setup
screen from the next case, so the session suite stops the service in `@After`.

**Release, driven by hand (§30.12).** The signed x86_64 slice on the emulator (API 34, a 262 dp
wide window): setup screen, settings dialog (the knob turns when a swipe starts on it and the body
scrolls when it starts beside it -- the §41.2 behaviour, now by Compose's gesture consumption),
For the room, the rationale WebView under R8, the licences screen, a Voices session with the
listening indicator and the ticking figure, the same in landscape with the two columns and the
ring, a Level-only session with the meter in the three bands in portrait and landscape, its
frozen summary ("0% of it above the line") and New session. No crash in logcat. Sizes: arm64
release **77.9 MB** (was 78, §30.12), dex 2.4 MB in total -- Compose replaced Material Components
and AppCompat at no net cost.

**§36 ritual.** The old `verification-metadata.xml` was moved aside and regenerated from scratch
from an empty `GRADLE_USER_HOME` on the spare SSD, so the View-toolkit entries fall out instead of
lingering: 503 → 592 components (+153, −64), **0 artifacts whose checksum changed for an unchanged
version** (checked by script over the 439 shared components), the configuration header identical.
Then the same four tasks strict with `--rerun-tasks` from the same home: green, 103 unit tests.
The two old entries that look like a regression -- `appcompat 1.1.0`, `material 1.2.0-rc01` --
are the instrumented test APK's only: `espresso-accessibility` → Accessibility Test Framework
4.1.1 → Material 1.2.0-rc01 → AppCompat 1.1.0. The app's own debug and release runtime
classpaths carry neither (`:app:dependencies --configuration releaseRuntimeClasspath`).

**Deliberate small changes**, all visible: the consent dialog's Remember button is disabled until
the box is ticked (it used to accept the tap and do nothing); the rationale page sits behind an
overflow button with its own icon and string; the record button's label is also its content
description. Not changed on purpose: the knob stays visible (decision 8), the fairness display
stays colour-per-speaker (decision 5), every string key.

**Not verified, and who can.** The Compose UI has not been on the owner's Pixel; a TalkBack pass
over the new semantics (the knob as a SeekBar range, FilterChips as checkboxes, the merged cards)
has not been done; the rename, colour, remember and forget dialogs ran only in Paparazzi and in
code review, since the emulator has no voices to make a speaker card; the one new German string is
a session's draft. On the 465 dp tall AVD the Level-only band label sits under the floating button
until the page is scrolled, as it did under the CoordinatorLayout's FAB -- a Pixel is taller, but
look once.

### 46.8 Lint and deprecations the migration left behind (2026-10-07, later)

`lintDebug` after the migration: 3 errors, 43 warnings. The errors were all §46's own -- two
indentation leftovers from splitting the dialog bodies out, and the snackbar reading strings
through `LocalContext` (not configuration-aware; `LocalResources` is the Compose way) -- and are
fixed. The compiler's deprecation list, also §46's own, is fixed too: `invisibleToUser()` →
`hideFromAccessibility()`; the deprecated `databaseEnabled` on the WebView dropped; the UI suites
on `junit4.v2.createAndroidComposeRule` (StandardTestDispatcher); and the keyed `rememberSaveable`
the rotation fix relied on is gone -- Compose deprecates the `key` parameter outright. The tiles'
field values and the focused tile now live in `EnrolmentTilesState`, which the ViewModel owns and
which therefore survives the recreation by itself; the one thing a recreation still has to carry
is *which* tile had the caret at save time, and that goes freeze → arm → take: `MainActivity`
freezes it in `onSaveInstanceState` (before the teardown's own focus loss), arms it in `onCreate`
only when `savedInstanceState != null`, and the new composition takes it once. A freeze with no
recreation after it arms nothing, so a backgrounding never focuses a stale tile. Two JVM cases
pin the hand-over and the raw-text-vs-trimmed-name split; 105 unit tests. Lint is now **0 errors,
41 warnings**, almost all older than §46 (§47.1 has the list). The `Service` reference in the
ViewModel is a deliberate `@SuppressLint("StaticFieldLeak")`: released in `detachService()` and
`onSessionStopping()`, it never outlives the binding.

## 47. After Compose: testing, refactoring, modernisation -- an assessment (2026-10-07)

The owner asked, right after §46 landed, what more solid testing, what refactoring and what
further modernising the project could use. This is the survey and a ranked answer; nothing in it
is implemented. Effort estimates are in sessions of a few hours.

### 47.1 Where things stand

**Versions** (stable releases checked 2026-10-07):

| Component | Have | Latest stable | Note |
|---|---|---|---|
| AGP | 9.3.0 | 9.4.1 | |
| Kotlin + Compose compiler plugin | 2.4.10 | 2.4.20 | one `version.ref` |
| Gradle | 9.7.1 | 9.8.1 | |
| Compose BOM | 2026.09.00 | 2026.09.00 | current |
| kotlinx-coroutines | catalog 1.7.3, resolves 1.9.0 | 1.11.0 | the catalog lies by two minors |
| android-vad (JitPack) | 2.0.6 | 2.0.10 | check its onnxruntime transitive against §13 first |
| onnxruntime-android | 1.28.0 | 1.30.0 | pinned by §13; a bump needs the three checks |
| security-crypto | 1.1.0 | 1.1.0 | **the library is deprecated**; `MasterKey`/`EncryptedFile` warn at 9 sites |
| Paparazzi | 2.0.0-alpha05 | 2.0.0-alpha05 | current |
| compileSdk / targetSdk | 37 / 36 | 37 / 37 | lint `OldTargetApi`; Android 17's behaviour changes to read |

**Lint** (`lintDebug`, 0 errors, 41 warnings): `UseKtx` ×12 (every `prefs.edit()` in
`AppSettings`), `UnusedResources` ×9 (`black`, `white`, `ic_add_24`, `ic_remove_24` and five
strings of the old +/− stepper), `PluralsCandidate` ×6 (`%1$d people` is one; `percent`, `days`,
`used` are judgment calls), `NewerVersionAvailable` ×5 and `AndroidGradlePluginVersion` ×2,
`ObsoleteSdkInt` ×3 (minSdk 29 makes two `SDK_INT` checks and the `mipmap-anydpi-v26` folder
redundant), `InlinedApi`, `OldTargetApi`, `DataExtractionRules`, `NotShrinkingResources`
(deliberate, §30.12).
Lint is not part of CI; `lintVitalRelease` runs on release builds only.

**CI** (`android-ci.yml`): unit tests and `assembleDebug` on push to `main`. No lint, no
instrumented run, actions not pinned by SHA (playbook §4). `./gradlew --configuration-cache help`
works today; `gradle.properties` does not enable it and there is no `gradle-daemon-jvm.properties`.

**Shape**: `AudioCaptureService` 787 lines, `MainViewModel` 763, `MainScreen` 727, `MainDialogs`
428; one flat package of 36 files; `org.json` in two classes; `AppSettings` is SharedPreferences
mirrored by hand into ten snapshot-state properties of the ViewModel plus three sync functions.

### 47.2 Testing, ranked by what it would catch

1. **Compose UI tests against a fake model, no service.** `createComposeRule()` +
   `MainScreen(fake)` can drive the flows the emulator cannot reach because it has no voices:
   tap a card → rename → colour → consent (disabled until ticked) → remember → forget; settings
   Save / Reset / Cancel and the live knob; table-view toggle; the level-only block and its
   button. A mutable `FakeMainModel` in `androidTest` (the Paparazzi one in `test/` is fixed by
   design; a small shared source set would serve both). One session; closes the largest hole left
   by §46.7.
2. **A wider Paparazzi matrix.** The fake model takes parameters: running state with three cards,
   bars, the current-speaker outline, a "might be two people" and a quiet hint; the summary; the
   ring with a legend; level-only running; landscape; the rename body of a remembered speaker;
   the consent body. Half a session; the cheapest regression net the project can have.
3. **Locale parity test** (playbook §3.7, AK's `StringResourceLocalizationTest`): key, plural and
   array parity EN↔DE, placeholder parity, no identical copy. Half a session; the one testing ✗ in
   the playbook's LA column.
4. **ViewModel tests on the JVM.** Needs 47.3 item 2 first; then `applyEnrolmentNames`'s slot
   mapping, the start Intent's extras, freeze/clear of the summary, rename/forget bookkeeping, and
   a `SavedStateHandle` round trip -- all pure logic today, all untested. One session with the
   refactor.
5. **CI that runs what exists**: `lintDebug` (0 errors now, so it can gate), the instrumented
   suite on an emulator job (KVM runner; the model fetch step is already there), actions pinned by
   SHA. One session; the biggest gain per hour, because nobody runs the 31 instrumented tests
   locally before a push.
6. **The release drive as a script.** What §46.7 did by hand -- install the slice, grant, walk
   every screen, both orientations, read logcat -- as `app/scripts/drive_release.sh`, so the R8
   check of §30.12 is repeatable. Half a session.
7. **Small additions to the existing UI suite**: the overflow → rationale item (the playbook's
   "menus are untested surface"), the knob's `ProgressBarRangeInfo` and the chips' selectable
   semantics (what TalkBack sees). An hour.

### 47.3 Refactoring, ranked by what it unlocks

1. **Observable settings instead of the mirror.** `AppSettings` keeps SharedPreferences but holds
   its values as snapshot state itself (one `mutableStateOf` per key, written through), and the
   ViewModel reads it directly: about 80 lines of mirror and three sync functions go, and a
   setting can never be stale on screen. DataStore would do the same with a new dependency and an
   async API; not needed. Half a session.
2. **Interfaces for `AppSettings` and `SpeakerProfileStore`**, constructor-injected through a
   `ViewModelProvider.Factory` in `MainActivity` (no DI framework): the ViewModel becomes a plain
   JVM subject (47.2 item 4). Half a session.
3. **Split by concern.** `MainViewModel` → `SpeakerIdentities` (names, colours, profile ids,
   remember/forget), `SessionSummary` (the frozen values and their saved state), the ViewModel as
   coordinator; `MainScreen.kt` → `SetupBlock.kt`, `SpeakerList.kt`, `RingBlock.kt`,
   `LevelBlock.kt`. Hygiene; do it together with 1 and 2. One session.
4. **`SavedStateHandle.saved()` delegates** (lifecycle 2.9+, kotlinx-serialization, which is
   already on the classpath transitively) replace the fifteen keys and five restore functions.
   Half a session, about 100 lines fewer.
5. **`SpeakerProfileStore` off the deprecated Jetpack Security.** The library has no successor;
   the options are Android Keystore AES-GCM directly (about 60 lines, no dependency: `security-
   crypto`, Tink and the four `-dontwarn` rules leave, the metadata loses a dozen components) or
   Tink directly (keeps the dependency). Either needs a migration for existing profiles or a
   purge-and-say-so like §30.9. This is the one consented persistence path (§11.2), so the owner
   decides the route. One session plus the decision. `org.json` → kotlinx-serialization in the
   same pass.
6. **The VAD library's `Mode` enum in the UI contract** (`MainScreenModel.commitSettings(Mode)`):
   wrap in a three-value `VadSensitivity` of the app's own, so the screen depends on no library
   type. An hour.
7. **`AudioCaptureService`'s capture loop as a `SessionPipeline` class** with a frame source
   interface, testable on the JVM with recorded frames (the harness already mirrors it in Python).
   Larger, and §46 left the pipeline untouched on purpose; listed, not recommended now.
8. **Package structure** (`ui`, `session`, `pipeline`, `store`): defer. Comments and this file cite
   class names, and the manifest's `.MainActivity` would need full names.

### 47.4 Modernisation, ranked

1. **One toolchain bump through the §36 ritual**: AGP 9.4.1, Kotlin 2.4.20 with its Compose
   plugin, Gradle 9.8.1, the coroutines catalog aligned to what resolves (or 1.11.0), android-vad
   2.0.10 after its changelog and the §13 checks on its onnxruntime transitive; targetSdk 37 after
   reading Android 17's behaviour changes. Half a session plus the ritual.
2. **Build plumbing**: `gradle-daemon-jvm.properties` (the `JAVA_HOME` trap in CLAUDE.md goes
   away), `org.gradle.configuration-cache=true` (works today), lint in CI. An hour.
3. **Adaptive layout**: `material3-adaptive`'s `WindowSizeClass` instead of
   `LocalConfiguration.orientation` -- tablets, foldables and split screen get the two columns by
   width, a phone in landscape still does. Half a session; a few new artifacts.
4. **Baseline profile** for Compose cold start (a macrobenchmark module, a managed device,
   regenerated per release): the measurable answer to §46.1's startup worry on the 2023 mid-range
   tier of decision 2. One session.
5. **Lint hygiene**: the nine unused resources, `prefs.edit { }` ×12, the two `SDK_INT` checks,
   the plurals worth being plurals; then `warningsAsErrors` or a baseline so it stays clean. Half
   a session.
6. **Material 3 Expressive** (`MaterialExpressiveTheme`): optional and a brand question (§38).
   Predictive back: on by default at targetSdk 36; check the dialogs once. JUnit 5 on the JVM tier:
   not worth the plugin and its supply chain.

### 47.5 Recommended order

1. 47.4 items 1, 2 and 5 with 47.2 item 5: one session -- current toolchain, clean lint, CI
   that runs lint and the instrumented suite.
2. 47.3 items 1-3 with 47.2 items 1, 2 and 4: one to two sessions -- the ViewModel testable and
   smaller, the screens' states all under Paparazzi, the dialog flows under Compose UI tests.
3. 47.3 item 5 after the owner's decision on the Keystore route; 47.3 item 4 alongside.
4. 47.4 items 3 and 4 when a tablet or a slow phone is in reach to measure on.

## 48. Toolchain, lint and CI: §47.5 step 1 (2026-10-07, night)

The first step of §47.5, done the same evening: the toolchain current, lint at zero and gating,
CI running every suite the repo has. Each change below was built, unit-tested, lint-checked and
run through the 31 instrumented tests on the emulator before the next; the release was driven by
hand at the end (§30.12) and the checksums regenerated (§36).

### 48.1 What moved

| | From | To | Checked |
|---|---|---|---|
| AGP | 9.3.0 | 9.4.1 | needs Gradle ≥ 9.6; built-in Kotlin still pinned by the buildscript classpath |
| Kotlin + Compose compiler plugin | 2.4.10 | 2.4.20 | one `version.ref` |
| Gradle | 9.7.1 | 9.8.1 | `distributionSha256Sum` in the wrapper properties now |
| kotlinx-coroutines | 1.7.3 (resolved 1.9.0) | 1.11.0 | the catalog says what resolves |
| android-vad | 2.0.6 | 2.0.10 | its POM asks for onnxruntime 1.22.0; the 1.28.0 pin still wins (§13); `VadSileroParityTest` 0/625 mismatches, so the Silero model it ships is unchanged |
| targetSdk | 36 | 37 | Android 17's targeting changes read: the audio-in-background one wants a while-in-use foreground service, which the microphone-typed service already is; the large-screen orientation rule and the rest do not touch this app |
| Daemon JVM | `JAVA_HOME` by hand | `gradle/gradle-daemon-jvm.properties`, version 25 | written by hand with no download URLs, so Gradle uses the installed JDK 25 or fails loudly; `./gradlew` needs no `JAVA_HOME` any more |
| Configuration cache | off | on | the custom tasks already read git and the merged manifest through Providers; "entry stored" first try |

onnxruntime stays at 1.28.0 (1.30.0 exists; §13's three checks first). Paparazzi and the Compose
BOM were current already.

### 48.2 Lint to zero, then gating

Before: 0 errors, 41 warnings (§47.1). The fixes, by kind: the five strings and two drawables of
the old +/− stepper and the template's `black`/`white` colours removed; `prefs.edit { }` (core-ktx)
at all twelve sites in `AppSettings`; the two `SDK_INT` checks minSdk 29 made constant -- the
notification channel is created unconditionally, and the foreground-service type is now gated at
API 30, where `FOREGROUND_SERVICE_TYPE_MICROPHONE` exists (lint's `InlinedApi` was right: the
old `>= Q` check passed an API-30 constant on API 29); `mipmap-anydpi-v26` is `mipmap-anydpi`;
`speaker_count_chip_description` is a plural in both languages and read with
`pluralStringResource`; the five other `PluralsCandidate`s -- a percentage, five days, "N of M
used", a limit of eight, the ring's TalkBack line -- carry `tools:ignore` with the reason;
`android:dataExtractionRules` and `android:fullBackupContent` say in Android 12+'s and 11's forms
what `allowBackup="false"` already said: nothing is backed up or transferred, every domain
excluded. Then `lint { warningsAsErrors = true; abortOnError = true }`, with four checks disabled
for reasons written next to them: `NotShrinkingResources` (deliberate, §30.12) and the three
version-currency checks, which would fail every build the day any dependency publishes.

### 48.3 CI

`android-ci.yml` now has two jobs on push and pull request to `main`: **build** (JDK 25 to match
the daemon pin, SDK platform 37 and build-tools 36.0.0, the vendored fetch, `lintDebug`,
`testDebugUnitTest`, `assembleDebug`) and **instrumented** (the same setup, KVM enabled through the
udev rule, `reactivecircus/android-emulator-runner` on an API 34 x86_64 AOSP image,
`connectedDebugAndroidTest`). Every action is pinned by commit SHA with the tag in a comment. No
artifact is uploaded (quota, §36). The emulator job is the first time the privacy audit, the
permission allowlist, the accuracy fixtures and the Compose UI suites run anywhere but a laptop.

### 48.4 Verified

105 unit tests, lint 0/0, 31 instrumented tests on the emulator, all green on the new toolchain.
The signed release under AGP 9.4.1's R8: arm64 slice 77.9 MB, dex 2.4 MB (unchanged), driven on the
emulator through setup, settings, a session and its stop without a crash. Checksums regenerated
from an empty `GRADLE_USER_HOME` on the spare SSD and the strict `--rerun-tasks` pass: **592 → 482
components, 0 checksums changed for an unchanged version**, 94 added (AGP 9.4.1, Kotlin 2.4.20,
coroutines 1.11.0, android-vad 2.0.10 and their trees) and 204 removed -- the 9.3.0/2.4.10 trees,
and 64 artifacts with no version left at all: the gRPC/Netty/protobuf-based Unified Test Platform
stack (`com.android.tools.utp`, `com.google.testing.platform`, `io.grpc`, `io.netty`) that AGP 9.4
no longer uses to drive instrumented tests. That looked like a hole first, so the write run was
repeated with `lintDebug` and `connectedDebugAndroidTest` on the emulator, and the strict run too:
nothing came back, 31 tests green, lint green -- the stack is simply gone from the toolchain.
The ritual's task list is now `assembleDebug assembleRelease assembleDebugAndroidTest
testDebugUnitTest lintDebug`, plus `connectedDebugAndroidTest` when an emulator is up, so a CI
job never resolves something the file does not know.

Two traps for the playbook (§3.1 there): `gradle.properties` is ISO-8859-1 and a `§` in a
comment arrives as mojibake, and an append onto a last line without its newline glued the comment
onto `android.nonTransitiveRClass=true`, which Gradle refused to parse as a boolean; and
`updateDaemonJvm` writes JDK download URLs, which a checksum-pinned repo does not want -- write the
version by hand.

### 48.5 Left for the next steps

§47.5 step 2 (observable settings, injected store and settings, ViewModel tests, the wider
Paparazzi matrix, Compose UI tests against a fake model) and step 3 (the deprecated Jetpack
Security library under `SpeakerProfileStore`, the owner's route). Lint's `OldTargetApi` will fire
again when Android 18 ships, by design: a build that fails until someone has read the behaviour
changes is the point of the gate.

## 49. The ViewModel testable and smaller: §47.5 step 2 (2026-10-08)

The second step of §47.5 -- 47.3 items 1 to 3 and 47.2 items 1, 2 and 4 -- in one session the
morning after §48. The screen looks the same; what changed is what sits behind it and what the
tests can reach.

### 49.1 Four interfaces, two holders, one coordinator

- **`Settings`** (47.3 item 1): the preferences as an interface whose every property is snapshot
  state. `AppSettings` implements it on SharedPreferences, reading each key once and writing
  through on set, so the one instance the ViewModel owns is what the screen observes. The ten
  mirrored properties, three sync functions and the `tableViewOverride` detour left the
  ViewModel; a composable reads `vm.settings.sessionMode` and recomposes when it changes. Other
  `AppSettings` instances (the service's, the recorder's) still read the preferences fresh.
- **`ProfileStore`**, **`Strings`**, **`SavedValues`**, **`EnrolmentRecording`** (47.3 item 2):
  `SpeakerProfileStore`, `AndroidStrings`, `HandleSavedValues` (a `SavedStateHandle`) and
  `EnrolmentRecorder` implement them; the test fakes are a list, an echo of the resource id, a map
  and a canned result. The ViewModel takes all of them in its constructor and is a plain
  `ViewModel`, no `Application` -- `MainViewModel.factory(application)` builds the real stack for
  `by viewModels { }`. The start Intent became a `SessionStart` value with `toIntent(context)` on
  the Activity's side, so the JVM can ask what a session would start with.
- **`SessionState`** and **`SpeakerIdentities`** (47.3 item 3): the figures of the running or last
  session with their saved-state keys, and the names, colours and remembered slots with theirs.
  Both are owned by the ViewModel and exposed through `MainScreenModel` as `session` and
  `speakers`; the enrolment-name mapping of §34.4 is `SpeakerIdentities.applyEnrolmentNames`, pure,
  and `SessionState.begin/freeze/clear` are the three moments of a session. `MainViewModel` went
  from 763 lines to 458 and is a coordinator: lifecycle as the screen sees it, dialogs,
  collectors. `MainScreen.kt` split into `MainScreen`, `SetupBlock`, `ResultsBlock`, `RingBlock`,
  `SpeakerList` (727 lines → 292 + four files under 200), each with only the imports it uses.

### 49.2 Tests

- **Shared fakes** in `src/sharedTest/kotlin`, compiled into both the JVM and the instrumented
  suites (`sourceSets.getByName("test").kotlin.srcDir(…)` -- `java.srcDir` compiles no Kotlin
  under AGP 9's built-in Kotlin, silently): `FakeSettings`, `FakeProfileStore`, `FakeStrings`,
  `MapSavedValues`, `FakeEnrolmentRecording`, and `PreviewMainModel`, which now sits on the real
  `SessionState` and `SpeakerIdentities` over fakes and carries the scenarios (`threeVoices`,
  `runningList`, `summary`, `runningRing`, `runningLevelOnly`).
- **JVM** (47.2 item 4): `MainViewModelTest` (16 cases: the model purge on start, what a session
  starts with and that only tiles within the count seed it, the classifier fallback, saved state
  into a fresh ViewModel, rename/clear, consent → remember → forget with a missing centroid and a
  full store, wipe, knob/Save/preset/reset, the refused microphone, table view by orientation,
  stop without a service, the too-loud line clamped), `SessionStateTest` (6), `SpeakerIdentitiesTest`
  (8: the §34.4 slot mapping, persistence, remember/forget/wipe, seeding, display names). 105 → 149
  unit tests.
- **Paparazzi** (47.2 item 2): 10 → 24 goldens. Besides the five subjects of before: the running
  list with Anna renamed, the current speaker outlined, turns, the loudness marker, the
  "might be two people" and the quiet hint; the summary; the ring with its legend; the level-only
  meter in the amber band; the rename body of a remembered speaker; the consent body ticked; and
  the setup screen and the ring in landscape. Every state the screen can be in has a picture now.
- **Compose UI flows** (47.2 item 1): `MainScreenFlowsTest`, six cases on the real `MainViewModel`
  over fakes with a two-speaker summary put into `SessionState` the way the service would -- the
  flows the emulator cannot reach through the Activity because it has no voices: rename from the
  card; the colour picker; consent (Remember dead until the box is ticked) → remember → forget;
  Save / Cancel / Reset of the settings dialog; the table-view toggle; the level-only block
  through a scenario. 31 → 37 instrumented tests. Three of the six failed first on the 262 dp AVD
  for geometry alone -- a dialog body's checkbox below the fold, a button under the floating record
  button -- and now scroll first or act through the semantics action; the cases themselves were
  right, the lesson is in the playbook (§3.7).

### 49.3 Verified

149 unit tests, lint 0/0 (warnings are errors), 37 instrumented on the emulator. No dependency
changed, so the checksums stand. Not touched on purpose: §47.3 item 4 (`saved()` delegates) and
item 5 (the deprecated Jetpack Security library under `SpeakerProfileStore`, the owner's route),
which are §47.5 step 3.

## 50. The profile store on the Keystore directly: §47.5 step 3 (2026-10-08)

The owner's route for §47.3 item 5: Android Keystore directly, no library, and the old store
purged with a word to the person rather than migrated. `SpeakerProfileStore` keeps its contract
(§11.2: cap 8, no-backup directory, 5-day expiry, model-stamped, consent-gated) and its JSON
inside; what changed is the forty lines that encrypt and decrypt, and what they depend on.

### 50.1 What the library did, and what replaces it

Jetpack Security's `EncryptedFile` kept a Tink keyset in a SharedPreferences file
(`__androidx_security_crypto_encrypted_file_pref__`), itself encrypted under a Keystore master key
(`_androidx_security_master_key_`), and streamed AES-256-GCM-HKDF in 4 KB segments. For a file of at
most eight small JSON objects that machinery is more than the job: the store now asks the
Keystore for one AES-256 key of its own (`de.konradvoelkel.laberampel.profiles`, GCM, no padding,
randomised encryption so the Keystore draws the IV), encrypts the whole JSON in one `Cipher`
call with the file name as associated data, and writes one format byte, the 12-byte IV and the
ciphertext with its 128-bit tag to `speaker_profiles.gcm` -- to a temp file first, renamed into
place, so a crash mid-write leaves the previous store rather than half a file. Decryption of
anything that is not that -- a tampered byte, a key lost to a factory reset, the old format --
reads as "nothing remembered", as before. The key never leaves the Keystore; the app holds a
handle.

### 50.2 Purge and say so

The old file cannot be read without the library, so on first launch `purgeLegacyStorage()`
deletes it, the keyset preferences and the library's master key, once, and reports that there
was one. `MainViewModel` turns that into a dialog in the words of the §30.9 model change
(`remembered_speakers_storage_changed_body`, EN and DE): the remembered voices could not be carried
over and are gone, remember those people again next session. The storage dialog takes precedence
over the model-purge one -- after it there is nothing left to count. The number of lost profiles
is not shown, because it cannot be known without reading the file; the sentence says "the voices
you had remembered", which is true and enough.

### 50.3 What left with it

`androidx.security:security-crypto` and, transitively, Tink and its compile-only annotations; the
five `-dontwarn` lines in `proguard-rules.pro` that existed for them; the notice line. R8 built
the release without a word. Checksums regenerated from an empty `GRADLE_USER_HOME`: **482 → 478
components** -- `security-crypto` 1.1.0, `tink-android` 1.8.0, `gson` 2.8.9 and its parent gone,
nothing added, **0 checksums changed for an unchanged version**; the strict `--rerun-tasks` pass
with lint included was green, 150 unit tests.
The release's arm64 slice is 77.7 MB (77.9 before), the dex 2.24 MB (2.4).

### 50.4 Verified

150 unit tests (one new: the storage purge wins the dialog and is idempotent), lint 0/0, 40
instrumented -- `SpeakerProfileStoreTest` grew three cases: the legacy purge removes the file and
the keyset preferences and reports once, a tampered file reads as empty and the next save starts
over, a save leaves no temp file behind; the ten existing cases, the plaintext-not-on-disk one
included, pass against the new bytes. The one thing a test cannot show is the first launch on the
owner's Pixel, where a real pre-§50 store exists: the dialog should appear once, Settings should
say "0 of 8 used", and "Remember this speaker" should work again. `PrivacyStorageAuditTest` still
holds: the store's file is the only thing in `noBackupFilesDir` the app writes outside a debug
profiling run.

### 50.5 Not done

§47.3 item 4, `SavedStateHandle.saved()` delegates, which §47.5 listed alongside: it would tie
`SessionState` and `SpeakerIdentities` back to a `SavedStateHandle`, whose encoding goes through a
`Bundle` at save time -- and §49 just made both testable on the plain JVM through `SavedValues`,
with round-trip tests that a `Bundle` would end. The hundred lines it would save are not worth
those tests; dropped, not deferred.

## 51. The §47 leftovers: parity test, drive script, two UI cases, an own sensitivity type (2026-10-08)

The four small items §47 ranked but §47.5 did not schedule, done after step 3 in one go.

- **Locale parity test** (§47.2 item 3; playbook §3.7, the one testing ✗ left for this project).
  `StringResourceParity` is a pure checker over two `strings.xml` texts: same keys per type
  (strings, plurals, string-arrays), the same plural quantities, arrays of the same length, the
  same placeholder multiset per string (the `%1$d` versus `%1$s` crash AK shipped), and no copy
  that reads the same in both languages unless the key is on the allowlist of words that are the
  same word in German -- `app_name`, "Start", "Name", "OK". `StringResourceParityTest` runs it on
  the real files (142 keys each side, zero problems), checks there is no `values-en`, and feeds it
  a hand-made bad pair it must reject with exactly seven findings, so the "no problems" answer is
  known to be able to say otherwise (playbook: a checker needs a known-bad input).
  `src/main/res` is declared an input of the test tasks, so an edited string re-runs it instead
  of reporting a stale pass.
- **`app/scripts/drive_release.sh`** (§47.2 item 6): the §30.12 by-hand check of an R8 build as a
  script -- install the slice, grant the two permissions, walk settings to its end and into the
  licences, For the room, the rationale through the overflow, a Voices session in both
  orientations with the ring, a Level-only session with its summary, fourteen screenshots, logcat
  read for a crash, the app uninstalled afterwards so the next debug suite does not meet a signature
  mismatch. Taps go by content description or text through `uiautomator dump`, with a retry; the
  mode chip row is scrolled from the height of a chip that is on screen. First run on the 262 dp
  AVD found two blind spots in the script itself (a dialog left open behind a screen; a blind swipe
  at a guessed height) and none in the app. Exit status says whether every screen was reached.
- **Two cases in `MainActivityUiTest`** (§47.2 item 7): the overflow opens the rationale page and
  the people icon the notice for the room, each a second Activity the Compose rule sees and
  Espresso's back press leaves; and the knob reads as a 0 to 100 percent range at the stored
  threshold, takes TalkBack's set-progress action, and says the new value -- with Cancel leaving
  the stored threshold alone, since nothing was running.
- **`VadSensitivity`** (§47.3 item 6): the three background-noise choices as the app's own enum,
  each carrying the library's `Mode` and its label. `Settings`, the ViewModel, the dialog and
  `SessionStart` speak this type; only `SessionStart.toIntent` and the stored preference use the
  library's name -- the preference stores exactly what it stored before, so an existing install
  reads back unchanged. The screen contract now depends on no library type.

Verified: 154 unit tests, lint 0/0, 42 instrumented on the emulator, the drive script green on the
release slice. The §47 list now has nothing left in it that needs no hardware; what remains is
§47.5 step 4 -- adaptive layout and a baseline profile, when a tablet or a slow phone is there to
measure on -- and the owner's own items in STATUS.md.

## 52. The Compose build on the Pixel, and what the drive script learned there (2026-10-08)

The first time the Compose UI (§46) ran on a phone: the owner's Pixel 10 Pro ("Chiff", Android 17,
1080x2410 = 411 dp, German), over wireless debugging, with the signed arm64 slice of 0.1.4
(versionCode 6, unpublished; the phone had carried 0.1.2 since 2026-09-27, not the 0.1.0 STATUS.md
recorded). Also the morning's small work: the three `AutoboxingStateCreation` lint hints in
`AppSettings` fixed (`mutableFloatStateOf` / `mutableIntStateOf`), lint now at zero of every
severity.

**What the Pixel showed.** First launch: the setup screen in German, no crash, and no §50 storage
dialog -- `purgeLegacyStorage` found no old store, so the dialog stays unobserved until a phone
with a pre-§50 store comes along; Settings reads "0 von 8 belegt". `drive_release.sh --abi
arm64-v8a --keep`, once it worked (below): settings scrolled to its end in two swipes, the licences
screen, For the room, the rationale WebView under R8, a Voices session in both orientations with
the ring, a Level-only session with the meter, its summary ("davon 0 % über der Linie") and New
session; fourteen screenshots, no crash, process alive. §46.7's open question about the Level-only
band label is answered: on the taller screen it sits directly under the meter. The magenta dark
theme on the OLED looks as the goldens do. Between two script runs the owner ran a real Voices
session on the phone -- an enrolled "Konrad" ("Passt"), a typed "Ravi", turn counts, the ring --
which is the first time the 2026-09-20 enrolment and turn features met a microphone.

**A finding from that session.** The ring showed "Konrad" and two rows both named "Ravi" in the
same blue. `SpeakerIdentities` restores names and colours per slot at construction and
`applyEnrolmentNames` writes only the slots it assigns, so a name that landed on slot 2 in an
earlier session (typed-only names go to the next free slot after the enrolled and remembered
ones) survives into a session where the same name is typed into tile 1. Read from the code, not
reproduced by script. Two ways out, for the owner to pick: clear persisted names whenever the
tiles carry any, or drop a persisted name from every other slot when a tile assigns it.

**What the drive script got wrong on a phone**, each fixed and re-verified on both the Pixel
(German, arm64) and the 262 dp AVD (English, x86_64), both green at the end:

1. It tapped English labels. The taps go through `uiautomator dump` by text or content
   description, so they follow the device's language: `--lang en|de`, default from
   `persist.sys.locale`, with the two label tables next to the string keys they mirror.
2. Its dialog scroll swiped at an eighth of the screen width, which on 411 dp is the dialog's
   own padding (nothing scrolls) or the scrim (the dialog closes); a quarter of the width is on
   the 140 dp knob on the AVD, which turns instead (§41.2). The lane now comes from the scrollable
   node's bounds in the dump -- a twelfth of its width in, nine tenths to one tenth of its height
   -- and swipes until a dump no longer changes: seven swipes on the AVD, where every hint wraps,
   two on the Pixel.
3. A missed tap was followed by a blind back press: it closed the settings dialog and then left
   the app, so every later step photographed the launcher. `tap` now records whether it landed
   and each back press is guarded by that.
4. The display went dark: the Pixel's timeout is 30 s, only a running session holds
   keep-screen-on, and the script's missed-tap retries inject no input. Every look now starts with
   `KEYCODE_WAKEUP` and a swipe past the keyguard if it came up.
5. The table view is a remembered preference and was on from the owner's session, so "Table
   view" was not on screen and "List view" was; the script now takes either start state and
   leaves the preference as it found it. (The already-on branch ran on the Pixel's first full
   pass only in its old form; the new branch is symmetric and has not been exercised by itself.)
6. `--keep` matters on a phone: without it the script uninstalls the owner's app at the end.

**Machine lessons.** The arm64 slice on the x86_64 emulator installs (the image advertises
`arm64-v8a` through `libndk_translation`) and walks the static screens, then segfaults in
translated native code the moment a session starts -- twice, `SIGSEGV` at `0x8` in an anonymous
mapping -- while the x86_64 slice walks the same path; that is the translation layer, not the
build, and the Pixel runs the arm64 slice natively. Debian's `/usr/bin/adb` (34.0.4) on PATH has
no working mDNS here; the SDK's 37.0.1 finds the phone. `adb connect` failing with
`SSLV3_ALERT_CERTIFICATE_UNKNOWN` (visible in `/tmp/adb.1000.log`, not on the console) means the
wireless-debugging pairing is gone, and only the owner can read the pairing code. And the phone
may be in the owner's hand while a script taps it -- screenshot before injecting input.

Verified: 154 unit tests, 24 goldens, 42 instrumented on the emulator, lint 0/0/0, 86 browser,
63 harness, CI green; the drive green on both devices. Not verified: TalkBack, the rename /
colour / remember / forget dialogs on a real card, the knob under a finger, the light theme on
the Pixel, names across a rotation under R8 on a phone.

### 52.1 CI went red on the push, with the commit that had passed the night before (2026-10-08)

The §52 push failed the instrumented job twice; the §51 commit, green at 23:47, failed the same
job when rerun at 07:00, so the runner changed, not the tree. Both logs show the same emulator
(37.2.12.0, build 16428233) and the same package name for the API 34 `default` x86_64 image,
which the action installs at its latest revision with the output discarded -- the one moving part
left, and unprovable from the logs. Gradle's console named no test ("there were failing tests"
and a report path on a runner), so the job now uploads `app/build/reports/androidTests/connected`
and the XML results on failure (seven days, a few hundred kB; `feb86a0`). The report named
`MainActivityUiTest.theOverflowOpensTheRationalePageAndThePeopleIconTheNoticeForTheRoom`:
`Espresso.pressBack()` waits ten seconds for a root with window focus, and on the headless
emulator the rationale Activity's window reported `has-window-focus=false` for all of them. The
test now leaves both secondary screens through their own up button (`navigate_up`, the
`BackTopAppBar` in `SecondaryScreens`), which the Compose rule clicks by dispatching to the view
directly, and waits for the setup headline before asserting it; the `Espresso` import is gone from
that suite. 42 instrumented green on the 262 dp API 34 AVD and, earlier, on the 448 dp API 36
one; lint at zero. What the test no longer covers: the system back press out of those screens,
which the Pixel drive exercises by hand (`drive_release.sh` presses `KEYCODE_BACK` out of both).

### 52.2 Published as 0.1.4 (2026-10-08)

**versionCode 6, versionName 0.1.4**, tagged `v0.1.4` (annotated, like `v0.1.3`) at `1e44319`,
the commit the APKs were rebuilt from that afternoon; `apksigner` reports `442aefdb…654a` on
both slices, unchanged since 0.1.0. The rebuilt x86_64 slice was driven once more on the AVD
before the deploy (fourteen screens, no crash); the arm64 slice on the Pixel is the morning's
build from the same sources (§52), and the phone had dropped off wireless debugging by then, so
the published bytes themselves have not been on a phone -- the §43.4 standard, no better.

**Deployed the same afternoon**, 19 files as in §43.4: both 0.1.4 APKs in, `SHA256SUMS`
rewritten, both 0.1.3 APKs removed by `--delete`, the three pages and their compressed copies,
`app/sw.js` by timestamp only (the app cache hash `laberampel-web-08b9bd289d88` is unchanged,
`web/` has not moved since §45). Verified after: the live `SHA256SUMS` equal the local build byte
for byte (`62870621…` arm64, 81 522 948 B; `10cde975…` universal, 214 516 336 B), both paths
200, the 0.1.3 names 404, `www.` still 301, Brotli still served (2 346 B on the wire for the
landing page), both landing pages read "version 0.1.4".

**The tree moved to versionCode 7 / 0.1.5** (§38.5); `verifyVersionCodeBumped` says "7 > 6 at
v0.1.4", goldens and unit tests unchanged (no screen renders the version name). A pages-only
deploy between releases now needs `DOWNLOAD_VERSION=0.1.4 KEEP_DOWNLOAD=1`.

### 52.3 The published bytes on the Pixel, and one more thing the script assumed (2026-10-08, evening)

The phone came back on wireless debugging (a new port each time; the pairing held). Its slice
was the morning's build, `c05e0a4f…`, not the published `62870621…`: R8 and signing do not
reproduce byte for byte across two builds of the same sources. `drive_release.sh --keep`
installed the published arm64 APK over it -- `pm path` + `pull` + `sha256sum` then equal the
live `SHA256SUMS` -- and walked it: settings, licences, For the room, rationale, a Voices session
in both orientations with the ring, no crash. Then the Level-only block missed every tap: the
room was not silent, so the stop showed the frozen Voices summary (§32: "0:29 Sitzungsdauer ·
davon 0:10 gesprochen", one card, five turns, "Neue Sitzung") instead of the setup screen the
silent AVD always returns to. The summary state was on STATUS.md's unverified list and is now
seen on a phone. The script taps "New session" when it is there (green on the AVD, where the
summary now appears as well); the rerun on the Pixel met a fingerprint lock screen and then the
owner's own use, so the Level-only block of the published bytes is still the morning's build's
word. One lesson for the service check: `dumpsys activity services` lists the bound
`AudioCaptureService` whenever the Activity is up; "a session is capturing" is
`isForeground=true` on that record.
The push of this section went red once more, for a third reason: the emulator action's
`sdkmanager --install emulator` ended in "Premature EOF" (a truncated download), so no emulator
came up, no test ran, and the report upload had nothing to carry; a rerun was green. The job
downloads the emulator afresh on every run, so this class recurs by itself and is answered by
`gh run rerun --failed`, not by a change in the tree.
Later that night, with the phone unlocked for it (its keyguard now asked for a fingerprint,
which the script's swipe cannot give), the published bytes went through the whole drive: summary
→ New session → Level-only session, both orientations, its summary → New session, fourteen
screenshots, no crash. The §43.4 standard -- the published release driven by hand on the
emulator only -- is surpassed for the first time.

### 52.4 The duplicate name the ring showed, fixed (2026-10-20)

The owner picked the second of §52's two ways out: drop a persisted name from every other slot
when a tile assigns it. `SpeakerIdentities.applyEnrolmentNames` now records which slots it wrote
and, before persisting, removes the name from every *other* slot that carries the same one --
trimmed, case-insensitively -- together with that slot's colour, since a row left with a shade
that now belongs to someone else is the other half of what the ring showed ("Konrad" and two
"Ravi"s in the same blue). The alternative -- clear every persisted name as soon as any tile
carries one -- would have thrown away the names of people who are in the room but not in a tile,
which is the case the per-slot memory exists for (owner feedback 2026-09-04, §11.1).

Two slots are deliberately left alone. A **remembered** slot (`profileIdsBySlot`, seeded by
`seedFromService` just before this call) keeps its name: it came from the consented store and is
a real identity match, so a duplicate there means the same person is both enrolled and
remembered -- visible on the card and renameable, not a leftover to delete silently. And a slot
the tiles did not claim keeps any *different* name, which is the §11.1 behaviour unchanged.

Three unit tests pin it (`SpeakerIdentitiesTest`, 157 unit tests now): the §52 scenario itself,
the same name in another case (both sides arrive trimmed, so case is the difference a person
actually produces; the comparison trims anyway), and the remembered exemption. The negative
control was run -- with the one new call commented out, exactly the first two fail and the
exemption test still passes, so it guards against the fix overreaching rather than against the
bug. Verified: 157 unit tests, 24 goldens unchanged (no visual change), lint 0/0/0.

**Not verified**: the §52 sighting itself was read from the code, never reproduced by script, and
the fix has not been on a phone. What would close it is two sessions in a row on the Pixel with
the same name typed into a different tile the second time -- part of the owner's ten minutes in
STATUS.md's next step 0.

## 53. The build job on the owner's runner (2026-11-06)

The owner runs a self-hosted GitHub Actions runner for his private repos (`ci-eu`: a Hetzner
virtual server with 16 vCPU and 32 GB, built and owned by the repo `~/files/work/ci-server`; its
README is the manual). On 2026-11-05 he decided to move three repos onto it, this one second. No
change to the app; this section is about `android-ci.yml` only.

### 53.1 What moved, and what did not

**`build`** (`lintDebug`, `testDebugUnitTest`, `assembleDebug`) runs on `[self-hosted, ci-eu]`.
**`instrumented`** stays on `ubuntu-latest`: the emulator needs KVM and that machine has none --
no `/dev/kvm`, no `vmx`/`svm` flag in `/proc/cpuinfo`, measured 2026-11-05. It is a virtual server
without nested virtualisation, so this is not something a setting changes.

Two lines the runner's README asks for, because a repo has exactly one runner there and jobs
queue instead of running side by side: `timeout-minutes: 30` on `build` (GitHub's default of 360
would let a hung job block the lane for six hours), and a workflow-level `concurrency` group that
cancels the older run for the same ref. The group covers both jobs, so a second push also stops
the first push's emulator job.

### 53.2 In a container, not on the host

The runner offers two ways to run a job: directly on the host, as an unprivileged user capped at
**4 cores and 6 GB**, or in a container, which is not capped. `build` runs in a container, for
three reasons.

1. **The cap does not fit.** `nproc` reports 16 inside the cap, so Gradle would size its workers
   for 16 cores on 4; and the Gradle daemon (2 GB heap), the Kotlin daemon, lint and the Paparazzi
   test JVMs leave no margin under 6 GB. Measured in the container on the owner's desktop: the
   job's cgroup peaked at **10,157 MiB** (`memory.peak`, which counts page cache as well as heaps
   -- so it shows there is no margin, not that 6 GB must fail). The runner's README has its own
   measurement of that cap, on a C++ test suite: 6.7 times slower, and an OOM kill in a 16-way
   parallel run.
2. **Every run starts cold.** The runner is persistent: same `$HOME`, same work directory as the
   last run. A Gradle home that survives between runs is exactly what §36 warns about -- a warm
   cache hides a parent POM missing from `gradle/verification-metadata.xml`, and CI was the one
   place that caught it (red from the §36 commit until 2026-09-21). The container starts from the
   same image every time, with `GRADLE_USER_HOME` inside it.
3. **The host has no JDK, no `unzip` and no `sudo`**, by design; its answer to "I need a package"
   is a container.

The image is Docker Hub's official `gradle:9.8.1-jdk25-noble`, pinned by digest
(`sha256:1105bc1a…`, resolved 2026-11-05): Temurin 25.0.4.1 on Ubuntu 24.04. Its Gradle is not
used -- `./gradlew` still fetches the distribution the wrapper pins by checksum. It is chosen for
what it carries besides the JDK, namely `git` and `unzip`, which `eclipse-temurin` lacks; and the
JDK build is now pinned by the digest instead of being whatever `setup-java` resolves "25" to that
day, so the `setup-java` step is gone from this job. **A Gradle bump now has three places**: the
wrapper URL, its checksum, the image line.

Four things the container needs that GitHub's runner did not:

- **`apt-get install bzip2`** as the first step. The image has none, and
  `fetch_vendored_deps.sh` unpacks sherpa-onnx's `.tar.bz2` with `tar xjf`. This is the one
  unpinned download in the job (Ubuntu's archive, signature-checked by apt).
- **`git config --system --add safe.directory`** after the checkout. The checkout belongs to the
  runner's user, the job is root, and git refuses such a repository ("detected dubious
  ownership"); `actions/checkout` lifts that for its own step only. The versionCode check calls
  `git describe` with `isIgnoreExitValue`, so without this it would be skipped because git
  failed rather than because a shallow checkout has no tag -- the same outcome today, for a
  reason that would stop being true the day CI fetches tags.
- **`GRADLE_USER_HOME`, `ANDROID_SDK_ROOT` and `ANDROID_USER_HOME` under `/opt/ci`.** In a
  container job `$HOME` is a directory mounted from the runner. Anything under it stays on the
  host as root-owned trees the runner's user cannot delete, and the next run finds them -- a warm
  Gradle home by accident, which would quietly undo reason 2. `setup-android` reads
  `ANDROID_SDK_ROOT` and otherwise installs to `$HOME/.android/sdk`.
- **Only ever build in the container.** The build output in the work directory is root's. The
  next container run cleans it; a job run directly on the host could not.

### 53.3 Verified, and not

Before the push, the job was run on the owner's desktop the way the runner will run it: the same
image by digest, as root, on a `--depth 1` clone without tags owned by another user, `$HOME` on a
mount, the three paths under `/opt/ci`. Lint 2 min 57 s, unit tests with the Paparazzi goldens
25 s, `assembleDebug` 22 s, 290 s in all on 16 threads; BUILD SUCCESSFUL three times, four debug
APKs, nothing left under `$HOME`; Gradle home 2.1 GB and SDK 507 MB, both gone with the
container. One substitution: the SDK's command-line tools were unpacked by hand (the same build
15859902 that `setup-android` installs), because a JavaScript action does not run outside a
runner.

For comparison, the last run on GitHub's runner (39911394312, 2026-10-23): `build` 7 min 0 s --
lint 4 min 1 s, unit tests 55 s, `assembleDebug` 1 min 41 s; `instrumented` 11 min 6 s.

**The first run on `ci-eu`** (42128696650, 2026-11-06, the push of this section) was green in
both jobs, first try:

| | GitHub's runner (39911394312) | `ci-eu`, in the container |
|---|---|---|
| `build`, whole job | 7 min 0 s | **3 min 19 s** |
| Lint | 4 min 1 s | 1 min 50 s |
| Unit tests | 55 s | 24 s |
| `assembleDebug` | 1 min 41 s | 17 s |
| Job start to the first Gradle task | 21 s | 42 s, of which 18 s image pull and 4 s `apt` |
| `instrumented` (GitHub's runner both times) | 11 min 6 s | 11 min 17 s |

So the job is a little over twice as fast, and the whole workflow is no faster at all: it waits
for the emulator job either way. What the move buys is the lint and unit-test answer four
minutes earlier, and no GitHub minutes for `build`. `setup-android` ran inside the container
without a change. On the host afterwards the runner's temp directory was empty -- nothing had
been written under the mounted `$HOME` -- and the work directory was root's (1.9 GB), as §53.2
says it would be. The 18 s image pull is a first-run cost; it returns after the runner's Sunday
cleanup.

**Left open by this section**: whether a second run is green too -- the image already on the
host, the work directory already root-owned from the run before -- and what the job does when
the image has just been pruned. The push that carries this paragraph is that second run, so the
check mark on its commit settles the first of the two.

Two things to expect later. The runner's weekly cleanup removes images by age, not by last use,
so the image is pulled again after a Sunday (359 MB). And the runner takes **private repos
only**: the day this repo's visibility changes, the runner has to be removed first.

## 54. Toolchain: Gradle 9.8.2, AGP 9.5.1, and the warning that read backwards (2026-11-06)

The owner read the `build` job of the first `ci-eu` run (42128696650, §53) and asked whether the
line *"Deprecated Gradle features were used in this build, making it incompatible with Gradle 10"*
meant the project could move to Gradle 10. It means the opposite -- this build would break *on*
Gradle 10 -- and there is no Gradle 10 to move to: `services.gradle.org/versions/all` has 9.8.2 as
the current final (19.10.2026) and `9.9.0-rc-1` in flight, and no 10.x at all, not even a
milestone. The summary line always names the next major; the individual warning named Gradle 11.

**Where the one deprecation came from.** `-Dorg.gradle.deprecation.trace=true` with
`--warning-mode all` put it on AGP, not on this repo:

    Configuration.setVisible(boolean) … scheduled to be removed in Gradle 11
      at com.android.build.gradle.internal.plugins.BasePlugin$Companion$createAndroidJdkImageConfiguration
      at com.android.build.gradle.internal.dependency.SourceSetManager.createConfiguration

`setVisible` appears in no `.kts` or `.toml` here. **Under AGP 9.5.1 it is gone**: a
`--warning-mode all` run prints neither the deprecation nor the summary line. That answers the
question the bump was partly for.

**What moved.**

| | from | to | |
|---|---|---|---|
| Gradle | 9.8.1 | 9.8.2 | wrapper URL, `distributionSha256Sum`, **and** the CI image (§53) |
| AGP | 9.4.1 | 9.5.1 | 9.6.0 is alphas only |
| Kotlin | 2.4.20 | 2.4.20 | already the newest (07.09.2026) |
| CI image | `gradle:9.8.1-jdk25-noble@sha256:1105bc1a…` | `gradle:9.8.2-jdk25-noble@sha256:a586c97f…` | digest, never a tag |

A Gradle bump has three pins here since §53, and the image digest came from the registry API
(`auth.docker.io` token, then `Docker-Content-Digest` on the manifest). The method was checked
before it was trusted: asking it for `9.8.1-jdk25-noble` returned exactly the digest the workflow
already pinned.

**Two deprecations that were ours**, both in the job log the owner read, both silent until then:
`app/build.gradle.kts:110-111`, `srcDir(Any)` → `kotlin.directories.add("src/sharedTest/kotlin")`
for `test` and `androidTest`. §49's trap is unchanged and still the reason this exists: `kotlin`,
not `java`, or kotlinc never sees the shared fakes. That both suites still compile them is proved
by the suites, not by reading: 157 unit and 42 instrumented green.

**Checksums** (§36's ritual, old file moved aside first, write pass from an empty
`GRADLE_USER_HOME` on the spare SSD over `assembleDebug assembleRelease assembleDebugAndroidTest
testDebugUnitTest lintDebug connectedDebugAndroidTest`, then the same six with `--rerun-tasks` and
without `--write-…`): **478 → 479 components, 0 checksums changed for an unchanged version.** 47
replaced -- the AGP tree from 9.4.1/32.4.1 to 9.5.1/32.5.1 (`gradle`, `aapt2`, `lint*`, `sdklib`,
`manifest-merger`, `signflinger`, …) and `com.android.tools.androidtest:*` from 1.0.1 to 1.0.8 --
and one genuinely new entry, `org.bouncycastle:bc-jdk18on-bom 1.80.2`, which AGP 9.5 pulls in.
Write pass 6 min 23 s, strict pass 2 min 11 s, both BUILD SUCCESSFUL.

**One finding this did not fix.** `MainScreenFlowsTest.kt:39` calls a deprecated
`createComposeRule`; the fix is `androidx.compose.ui.test.junit4.v2.createComposeRule`, which
swaps `UnconfinedTestDispatcher` for `StandardTestDispatcher` -- so tests that rely on immediate
execution may need explicit synchronisation. It is older than this bump (it is in the instrumented
job of 2026-11-05, before any of this) and it can change how the six dialog-flow cases behave, so
it is its own pass and the owner's call, not a drive-by.

**And the gap that let all three sit there.** Lint gates CI with warnings as errors (§48), but
Kotlin *compile* warnings -- of the build script and of the test sources -- are not lint and fail
nothing. Three of them had been printing into every job log for a month, and what surfaced them
was the owner reading one.

**Verified.** 157 unit tests including the 24 Paparazzi goldens, all unchanged -- a toolchain that
moves a golden is a finding, and none moved; 42 instrumented on the API 36 AVD; `lintDebug` with 0
issues of any severity under its warnings-as-errors gate; `assembleDebug`; `assembleRelease`. The
signed release under AGP 9.5.1's R8 through `app/scripts/drive_release.sh` on the emulator
(x86_64 slice, English): fourteen screenshots -- settings to its end in two swipes, licences, For
the room, the rationale WebView, a Voices session in both orientations and the ring, a Level-only
session in both orientations and its summary, New session -- no crash, process alive, uninstalled
again. The arm64 slice is **77.7 MB**, the same as 0.1.4's under AGP 9.4.1 (§52), so R8's output
did not grow.

**Not verified.** Nothing of this has been on a phone: the arm64 slice under AGP 9.5.1 has not
run on the Pixel, which needs the owner. (The `createComposeRule` migration it left open is done
in §54.2.)

### 54.1 CI confirms it, and the log is down to one warning (2026-11-06)

Pushed as `b177d65`; run 42144306412 is green in both jobs. The `build` job pulled
`gradle:9.8.2-jdk25-noble` by the pinned digest -- "Downloaded newer image", 16 s, so the digest
was right and this was its first use -- and finished in **3 min 17 s**, within noise of §53.3's
3 min 19 s on the old image. `instrumented` took 11 min 34 s on GitHub's runner, which is the one
place `connectedDebugAndroidTest` meets a cold cache.

What the push was really for is the log. The `build` job now prints **zero** kotlinc warnings and
**no** Gradle deprecation summary at all; before the bump it carried the two `srcDir` lines and
"Deprecated Gradle features were used in this build, making it incompatible with Gradle 10."
One warning is left in the whole run, in `instrumented`: the `createComposeRule` deprecation from
§54's reading, deliberately unfixed. `WARNING: A terminally deprecated method in sun.misc.Unsafe
has been called` appears three times in the unit-test step and appeared three times before the
bump too, so it is a JDK 25 artefact of a dependency, not ours and not new -- the same run on
the emulator names the dependency: `com.google.protobuf.UnsafeUtil$MemoryAccessor` in
protobuf-java 3.25.5, on the Gradle side, nothing the app ships.

### 54.2 The last warning: the v2 compose rule, with a negative control (2026-11-06)

The migration §54 left for its own pass turned out to be one import line. Two of the three
instrumented classes were **already** on the v2 rule -- `MainActivityUiTest` and
`MainActivitySessionTest` have used `junit4.v2.createAndroidComposeRule` since §46 (§46.8 records
why) -- so `MainScreenFlowsTest` was the one that lagged, and the v2 package has a content-less
`createComposeRule(CoroutineContext)` returning the same `ComposeContentTestRule`
(checked with `javap` against the cached `ui-test-junit4` classes). `StandardTestDispatcher` had
therefore been driving most of this suite all along; the worry in §54 was larger than the fact.

Nothing else in the file needed touching. The six cases assert either through the rule's own
finders, which synchronise, or on `vm`/`store` state after a click whose handler is synchronous
(the rename, colour, remember and forget paths launch no coroutine; the one `LaunchedEffect` in
reach is the settings dialog's `refreshRememberedCount`, which no case asserts on).

**Verified, and the negative control is the point.** The reason to be careful here is that a
queuing dispatcher could make a case pass without exercising anything, so a green run alone proves
little. `"Anna"` in the rename assertion was changed to `"Bea"` and the class re-run: it failed
with `expected:<[Be]a> but was:<[Ann]a>`, i.e. the rename genuinely happened under the v2 rule and
the assertion is live. Restored, the full suite is **42 instrumented, 0 failures** on the
Pixel_9_Pro_XL AVD, `lintDebug` clean, and `compileDebugAndroidTestKotlin` prints **no warning at
all** -- the whole tree, build script and both test source sets, is now at zero Kotlin compile
warnings, which is what §54's gap paragraph asked for. Still not verified: nothing on a phone.

## 55. The build job cleans up after itself (2026-11-08)

§53 moved the build job onto a persistent machine and nothing in the job said so. `ci-eu` keeps
`_work/<repo>` between runs and the container job is root, so every build output, the
project-local `.gradle` and the fetched model and native libs stayed behind as a root-owned tree:
**1.9 GB after the very first run**, measured on the host on 2026-11-06 and recorded in
ci-server's CHRONIK as an observation, not as something to fix.

It wants fixing on a 601 GB disk that four repos now build on. The host does have a weekly
`ci-prune` (Sundays 04:00 UTC, `ci_prune_keep_hours: 168`), but a calendar is not a brake, and it
is weaker here than it looks: it deletes a `_work` entry only once **that directory's own mtime**
is seven days old, and a checkout into an existing subdirectory never touches it. Between two
Sundays nothing reclaims a byte. ci-server's own `group_vars` says why that is the wrong thing to
lean on -- "ein einzelner Build kann an einem Dienstag 100 GB belegen ... ein Aufraeumen nach
Kalender ist kein Schutz, sondern eine Hoffnung".

So the job that fills the workspace empties it, in a final step:

```
git clean -xdff -e '/app/src/main/jniLibs/' -e '/app/src/main/assets/*.onnx'
```

Four decisions in that step:

* **`if: always()`.** The run that leaves the most behind is the one that failed, and
  `concurrency: cancel-in-progress` cancels this job whenever a newer push arrives -- `always()`
  still runs the step there, `success()` would not. `continue-on-error: true` on top, so a job
  that broke before the checkout is not reported as failed by its own cleanup.
* **`git clean -x`, not `rm -rf` of named directories.** It catches what a future module or a new
  Gradle output directory adds; a hand-kept list silently stops being complete.
* **Nothing is spared for the next run, because nothing can be.** The first version of this step
  excluded the embedding model and the sherpa-onnx libs, on the theory that they are verified
  immutable *inputs* and that keeping them takes a 90 MB third-party download off every build.
  That theory was wrong and §55.3 is its post-mortem: `actions/checkout` cleans the workspace
  itself. The excludes are gone; the checkout and its `.git` are all that `-x` leaves standing.

The step prints `du -sh` before and after, so the log says what it reclaimed rather than
asserting it. **Measured on its first run** (42527079207, 2026-11-08, `build` green in 3 min 7 s):
**1.2 GB before, 117 MB after**, removing `.gradle/`, `.kotlin/`, `app/build/` and `build/`. Of
those 117 MB, 90 were the two downloads the first version excluded; without the excludes it is the
checkout and its shallow `.git`. Why this run's workspace was 1.2 GB where §53's first run left
1.9 GB is not established -- different measuring points, and nothing depends on it.

**A warning that belongs with the command:** never run that line in a working checkout. `-x`
removes ignored files, and here those include `BRANDING.md`, `app/keystore.properties`,
`local.properties` and the research corpora symlinks -- a dry run in this tree listed all four.
It is safe in the job because that workspace holds nothing but a checkout and what the job made.
The workflow comment says so at the call site.

**Two things this repo cannot fix, for ci-server's list:**

* The pinned container image falls out every Sunday and is re-pulled. `ci-prune` filters images by
  `until=168h`, which for images means *created before*, not *unused since* (ci-server's own B7
  note, with the moby source), and the `ci.keep` exception is a label applied at build time -- a
  `container:` image the workflow only consumes cannot carry one. A weekly ~1 GB pull, so a cost
  rather than a bug.
* `_work/_actions` and `_work/_tool` are shared between runs and small; deliberately left alone.

**Verified** on run 42527079207, both jobs green, with the figures above. What the first run also
showed is a hazard the step itself created, fixed in §55.2.

### 55.1 The fetch step's unreliable host, and two readings that were too confident (2026-11-08)

Run 42474613805 (§54.2's push) failed in **both** jobs at `Fetch vendored native deps`, before any
Gradle work: `instrumented` on curl 504, `build` on curl 503, both against the ERes2Net asset at
`github.com/k2-fsa/sherpa-onnx/releases/download/...`. Two machines at once read like an upstream
outage, and that was the first reading here. The re-run separated them:

| time | job | runner | result |
|---|---|---|---|
| 11:13 | `instrumented` | GitHub-hosted | curl 504 |
| 11:13 | `build` | ci-eu | curl 503 |
| 11:17 | `instrumented` | GitHub-hosted | **asset fetched, suite green** |
| 11:18 | `build` | ci-eu | curl 503 |
| 21:49 | `build` | ci-eu | **asset fetched, job green** (§55's run) |

The middle of that table was read twice here, and both readings were too confident. Two machines
failing at once looked like an upstream outage; then GitHub's runner succeeding a minute before
ci-eu failed again looked like ci-eu's egress, and that is what the first draft of this section
said. The evening run settles it in the dull direction: **the asset host is intermittent**, ci-eu
reached it nine hours later without anything being changed on that host, and the morning's
clustering on ci-eu is three data points, not a diagnosis. Nothing was ruled out further from
here, because this machine has no direct outbound network to test the URL against -- `curl
https://github.com` returns status 000 here, which says nothing about the asset.

Two consequences that are this repo's business, and both are now acted on. The step was a single
`curl -fsSL` with **no retry** against a third-party release asset, gating both jobs -- a retry
with backoff would have made every one of today's runs green without a human (§55.2). And §55's
cleanup deliberately keeps the fetched model and libs, which takes this download off the critical
path of every `build` run on the persistent runner: not a fix for an unreliable host, but one
fewer thing depending on it each run.

The green `instrumented` job is also the second-machine, cold-cache verification §54.2 was
missing: the v2 compose rule passes on a different machine with a different dispatcher timing.

### 55.2 The model lands beside its target, and both downloads retry (2026-11-08)

§55's first green run exposed a hazard §55 itself created. `fetch_vendored_deps.sh` downloaded the
embedding model **straight to its final path**, while the sherpa tarball below it has always gone
into a temp directory and been copied out only once its checksum held. That asymmetry was harmless
while the workspace was disposable. It stops being harmless the moment a cleanup step keeps that
file on purpose: a transfer dying mid-stream -- the case `-f` does not cover, because there is no
HTTP status to fail on -- leaves a part-file at the final path, the next run takes the
`skip (exists)` branch, and the checksum fails.

**That last step was overstated, and §55.3 is the correction:** `actions/checkout` cleans the
workspace at the start of every run, so in CI a part-file never survives to be skipped over. What
stays true is the fix and the place it does bite -- a developer's own checkout, where nobody runs
`actions/checkout` and where this script is the one that advertises itself as safe to re-run. The
reasoning below was written believing CI was at stake; the change it made is right either way.

Fixed on the same day, in the same shape the tarball path already had: one scratch directory and
one `trap` for the whole script (two `trap ... EXIT` lines do not stack -- the second replaces the
first and the first directory leaks), download beside the target, verify, `mv` into place. The
checksum on the skip path stays, and its comment now says what it is for: it is the only thing
between a damaged file from an earlier run and an APK built around it.

Retries came with it, which §55.1 had already argued for: `--retry 5 --retry-delay 2
--retry-all-errors`, on both downloads. `--retry` alone covers the 503/504 of that morning;
`--retry-all-errors` covers the dropped connection, i.e. exactly the case that produces a
part-file (curl >= 7.71; both CI images carry 8.x, checked).

**Verified, with the negative control for the guard that matters.** A tree with a truncated model
file (the first 1000 bytes) makes the script print `skip (exists)` and then
`CHECKSUM MISMATCH ... exit 1` -- so the failure mode is a loud red run and never a quietly
model-less APK. On the real tree the skip path still prints two `checksum OK` lines and exits 0.
The download path itself is **not** exercised here: this machine has no outbound network, so the
`mv`-after-verify and the retry flags are read, not run, until the next CI run that finds an empty
workspace.

### 55.3 `actions/checkout` cleans the workspace, which unmakes half of §55's reasoning (2026-11-10)

The first run after §55.2 (42719948374) was green, and its log said something §55 had assumed
away. The two excludes were supposed to keep the embedding model and the native libs across runs.
They do -- until the next run starts:

```
##[group]Cleaning the repository
[command]/usr/bin/git clean -ffdx
Removing app/src/main/assets/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx
Removing app/src/main/jniLibs/
[command]/usr/bin/git reset --hard HEAD
```

`actions/checkout` does that itself, and has all along: its `clean` input defaults to true and
means `git clean -ffdx && git reset --hard HEAD` before fetching. Two steps later the fetch script
duly printed `fetching ERes2Net speaker-embedding ONNX model...`, not `skip (exists)`. So the
excludes held 90 MB on the runner through every idle window for no benefit whatsoever, and two
claims made in §55 and §55.2 were simply false: that keeping those files takes a download off the
critical path, and that a part-file would wedge `build` until someone cleared it by hand. The
checkout clears it, every run, before the script ever looks.

**Fixed by deletion.** The excludes are gone and the step is a plain `git clean -xdff`, which is
the whole of what §55 was asked for: the workspace does not sit at 1.2 GB while the runner idles.
**Measured on run 42772222014** (both jobs green, `build` 3 min 51 s): 1.2 GB before, **28 MB
after** -- the checkout and its shallow `.git`, where the version with the excludes left 117 MB.
That run's log also shows the mechanism from the other side: its *checkout* begins by removing the
model and `jniLibs/` that the previous run had parked there, and the fetch step downloads both
again. §55.2's atomic download and
its retries stay -- the first is right for a developer's checkout and costs nothing, the second is
the only thing here that actually addressed the unreliable host of §55.1.

**The lesson, which is the part worth carrying** (playbook §3.2 and §3.7): a persistent runner's
workspace survives between runs, but `actions/checkout` wipes it at the start of the next one. A
cleanup step therefore buys idle-window disk and never a warm cache, and nothing can be kept
across runs without `clean: false` -- which also turns off the `git reset --hard` and would let a
previous run's modifications to tracked files survive, so it is not a free switch. Read the
action's own log before building on what it leaves behind; it was in the log the whole time, four
lines above the step that was supposedly saving the download.

## 56. A flake in the menu test: a `waitUntil` predicate that threw instead of retrying (2026-11-10)

Run **42879613815**, on commit `87931e5`, which changed two Markdown files and nothing else: `build`
green, `instrumented` red, **one** of 42 tests. The report artifact (uploaded by the `if: failure()`
step §52 added for exactly this, because Gradle's console still says only "There were failing
tests") named it:

```
com.example.laberampel.MainActivityUiTest#theOverflowOpensTheRationalePageAndThePeopleIconTheNoticeForTheRoom
java.lang.IllegalStateException: No compose hierarchies found in the app
	at androidx.compose.ui.test.TestOwnerKt.getAllSemanticsNodes(TestOwner.kt:117)
	at ...SemanticsNodeInteractionCollection.fetchSemanticsNodes(SemanticsNodeInteraction.kt:249)
	at ...MainActivityUiTest.…$lambda$3(MainActivityUiTest.kt:211)
	at ...AndroidComposeUiTestEnvironment$AndroidComposeUiTestImpl.waitUntil(ComposeUiTest.android.kt:893)
```

**The mechanism.** Line 211 was the wait after the up button of the "For the room" screen: *the main
screen's headline is back*. The Compose test API looks at every composition in the process, and
between two Activities there is a moment with none at all -- the second one's is gone, the first
one's is not yet attached. `fetchSemanticsNodes()` does not return an empty list for that state, it
throws; and `waitUntil` retries a predicate that returns **false**, while an exception goes straight
through it and fails the test. So the four waits in that test were each a lottery whose odds were
only ever good: sample the predicate inside that window and the test fails, with no bug anywhere
near it. It took from §46 (2026-10-07) until now to be sampled once.

**Why that run.** The emulator was fighting its GL stack the whole way through -- `Failed to find
ColorBuffer: 133`, `bad color buffer handle 432`, eight such lines across the suite -- which is the
kind of thing that stretches a between-Activities gap from microseconds into something a poll can
land in. Nothing about the commit, and nothing about the app.

**The fix** is one private helper, `waitThroughActivityChange`, that catches `IllegalStateException`
from the predicate and treats it as "not yet", like any node that has not composed. It replaces the
four waits in the menu test and the one after the rotation in
`theCaretStaysOnTheTileItWasInAcrossARotation` -- a rotation recreates the Activity, so the same gap
exists there; that one also moved from `fetchSemanticsNode()` to `onAllNodesWithTag(...)
.fetchSemanticsNodes().firstOrNull()`, because the single-node form throws an `AssertionError` when
the node is merely absent, which `waitUntil` would likewise not retry. `rotateTo`'s own wait reads
`configuration.orientation` and never touches the composition, so it stays as it is.

**Nothing else is swallowed**, and that is the half worth guarding: a helper that caught everything
would turn a genuinely broken screen into a ten-second timeout naming no cause. The gap is retried,
any other exception still fails the test.

**The negative control** is a test, `waitingThroughAnActivityChangeToleratesTheGapAndNothingElse`,
because the race cannot be summoned on demand -- it needs the process to be between two compositions
at the moment the predicate is sampled. So the predicate stands in for the race: one that throws the
gap's exception twice and then succeeds has to be retried to completion, and one that throws an
`IllegalArgumentException` has to come through. This is the honest limit of the verification: the
suite passing does not prove the flake is gone, since the flake was never reproducible here. What is
proven is the helper's behaviour on both inputs, and that the five rewritten waits still do their job.

**Verified** on the Pixel_9_Pro_XL AVD (Android 16) on 2026-11-10: **43 instrumented tests, 0
failures** in 1 min 42 s, among them the menu test (5.8 s), the rotation test (3.8 s) and the new
negative control (1.1 s). CI's emulator is API 34, so the suite has now run on both.

**The lesson** (playbook §3.7): a `waitUntil` predicate is only a retry for the values it returns.
Any predicate that queries Compose across an Activity boundary -- a second screen, a rotation -- has
to survive the moment when there is no composition in the process at all, and the single-node
`fetchSemanticsNode()` has to survive a node that is not there yet. This is the second time this
one test's Activity transitions have cost a CI run: §52 is the first, where `Espresso.pressBack()`
waited ten seconds for a window focus the headless emulator never gave it.

## 57. A dependency survey, and Kotlin 2.4.21 (2026-11-15)

The owner passed on a dependency review of the sibling projects and asked for this repo's own:
what is behind, what makes a bump riskier than it looks, and a plan. Lint's three version-currency
checks are off on purpose (§48), `web/` has no npm dependencies and `research/` is a
`requirements.txt`, so no ecosystem command answers the question here; the registries were asked
directly (Google Maven, Maven Central, JitPack, `services.gradle.org`, npm, PyPI, GitHub releases).

### 57.1 What the survey found

| | pinned | newest stable | |
|---|---|---|---|
| Kotlin + Compose compiler plugin | 2.4.20 | 2.4.21 | bumped below |
| Gradle | 9.8.2 | 9.9.1 (2026-11-10) | three pins (§53); image `gradle:9.9.1-jdk25-noble` exists; not done |
| Paparazzi | 2.0.0-alpha05 | alpha05.1 | new render model, its notes announce changed goldens; not done |
| onnxruntime-android | 1.28.0 | 1.32.0 (2026-11-13) | held, §13 -- and see §57.3 |
| sherpa-onnx (native lib, research pin) | 1.13.7 | 2.0.1 | a major; nothing asks for it |
| onnxruntime-web | 1.29.0 | 1.31.1 | ships to browsers; no advisory against 1.29.0 |
| research: scipy / simpleder | 1.17.1 / 0.0.5 | 1.18.1 / 0.0.8 | move only with a re-run of the measurements |
| CI actions | checkout v5, setup-java v5, setup-android v4 | v7.0.1, v6.3.0, v4.0.4 | majors crossed: read notes and `runs.using` first |

AGP 9.5.1, Compose BOM 2026.09.00, core-ktx, activity, lifecycle, coroutines, JUnit, the three
androidx.test artifacts and android-vad 2.0.10 were the newest stable that day.

**Advisories** (`~/files/work/server/bin/osv-check` over all time): research (17 packages as
`uv pip compile` resolves the requirements today) 0 hits, onnxruntime-web 1.29.0 0 hits, the 479
Gradle components 18 packages with hits -- Guava, protobuf-javalite, commons-compress,
commons-lang3, httpclient, jose4j, Bouncy Castle, jdom2, jsoup. **None of them is on
`releaseRuntimeClasspath`** (103 coordinates resolved and compared; besides androidx it holds
android-vad, onnxruntime-android, the Kotlin stdlib, coroutines, serialization-core, annotations,
jspecify and the empty `listenablefuture` stub). They are build and test tooling and move only
when AGP or Paparazzi do. What OSV cannot see is native code: the APK carries
`libonnxruntime.so` 1.28.0 and a second onnxruntime, **1.27.1, linked statically into
`libsherpa-onnx-jni.so`** (read from the binary's strings); neither was checked against
onnxruntime's own advisories.

**Three things the survey turned up beside versions.** `web/vendor/` and `research/.venv` are
absent from this checkout, so neither the web suite nor the research suite can run until the fetch
script and a venv are redone -- and neither suite runs in CI. `soundfile`, `pytest` and `numpy` in
`research/requirements.txt` float: a fresh venv gets numpy 2.5.4, not the 2.5.3 the file's comment
names. And nine places still said the app uses android-vad 2.0.6, which §48 moved to 2.0.10; the
texts that claimed it are corrected, the ones that say what a port was *written from* are left.
The model did not move with that bump: `silero_vad.onnx` inside the 2.0.10 AAR has the sha256 the
web fetch pins for the one from 2.0.6 (`a35ebf52…`), so the browser still runs the app's bytes.

### 57.2 Kotlin 2.4.20 → 2.4.21

A patch release, one `version.ref` for the Gradle plugin and the Compose compiler plugin. §54's
table called 2.4.20 "already the newest" on 2026-11-06; that was wrong -- Maven Central's
`kotlin-gradle-plugin-2.4.21.pom` is dated 2026-10-08, four weeks before.

**Checksums** (§36's ritual): **479 → 479 components, 28 replaced one for one** -- every one in
`org.jetbrains.kotlin` or `org.jetbrains.kotlin.plugin.compose`, 2.4.20 out and 2.4.21 in, none
without a successor or a predecessor -- **and 0 checksums changed for an unchanged version**; the
`<configuration>` block is identical. The run did not go by the book, and the difference is worth
recording: the first write pass was killed with the session that ran it, mid
`connectedDebugAndroidTest`, before Gradle writes the file. The second started from the same
directory with everything but the wrapper's distribution deleted, so the dependency cache was
empty -- but the first run's outputs were still in `app/build`, and 130 of 142 tasks were
up-to-date (3 min 43 s). An up-to-date task still resolves its inputs, and the component-level
diff above shows nothing went missing; what settles it is the strict pass, which ran
`--rerun-tasks` without `--write-…` from the same home: **142 of 142 tasks executed**, 2 min 26 s,
BUILD SUCCESSFUL. Anything an executing task resolves that the write pass had not seen would have
been a fresh download with no entry, and failed there.

**Verified** on 2026-11-15: `lintDebug` with no issues under warnings-as-errors and no Kotlin
compile warning in the log; 157 unit tests; `verifyPaparazziDebug` with all 24 goldens unchanged;
43 instrumented tests on the Pixel_9_Pro_XL AVD (API 36), 0 failures; `assembleDebug`;
`assembleRelease`, the arm64 slice at 81,490,180 bytes (77.7 MiB, as in §54); and the signed
x86_64 release through `app/scripts/drive_release.sh` on that emulator, English: fourteen
screenshots, a Voices session listening in both orientations and the ring, a Level-only session
and its summary, no crash, process alive, uninstalled again.

**Not verified.** CI has not seen it: the change is local and uncommitted at the time of writing,
by the owner's instruction. Nothing of it has been on a phone.

### 57.3 The onnxruntime pin: a switch §13 never tried

The owner pointed at onnxruntime's `docs/Privacy.md`. It says what §13 found -- official Android
builds carry the 1DS telemetry SDK, on by default -- and names three ways off. The API
(`setTelemetry(false)`, the one §13 tried) is the weakest by the document's own words: "may
already have emitted a minimal initialization event before the API can be called". The one §13 did
not try is **`ORT_DISABLE_TELEMETRY=1` in the process environment before onnxruntime
initialises**, which the document says keeps the uploader, the events and the persistent device
identifier from being created at all. It is not new: the sentence and
`onnxruntime/core/platform/telemetry_environment.h` are both in the `v1.29.0` tag, the very
version §13 rejected. The same document confirms that WebAssembly builds contain no telemetry,
which is what `web/` already assumed.

So a newer onnxruntime-android is *possibly* open, and nothing here had tested it when this was
written; §58 is the test, run the same evening. What it had to cover, beyond §13's three checks:

- The variable has to be set (`android.system.Os.setenv`) before the first `OrtEnvironment`, which
  android-vad creates inside `VadSilero` -- two call sites (`AudioCaptureService`,
  `EnrolmentRecorder`) and no `Application` class today. A guard that depends on call order needs
  its own negative control: the same run without the variable has to turn the privacy test red.
- `PrivacyStorageAuditTest` watches five directories (files, cache, no-backup, the two external
  ones). Since 1.31 the document says the SDK uses "native SQLite storage on Android" and that
  "SDK logging is compiled out" -- so the `mat-debug` file §13 caught may be gone while a database
  appears somewhere the test does not look. Widen it to the whole data directory first.
- The SDK brings Java classes for its HTTP client. `INTERNET` is removed in the manifest and the
  allowlist would catch a permission the AAR adds; whether R8 needs a keep rule for classes JNI
  resolves by name is unknown until a release build is driven.
- An SDK that is present but switched off is still in the APK: the privacy policy, the Play
  data-safety form and the rationale page say what the app *does*, and stay true; whether Play's
  SDK scan asks about it is unknown.
- `libsherpa-onnx-jni.so` has its own onnxruntime inside; the switch is read by each copy, and a
  sherpa bump would have to be checked for the same SDK separately.

AutoKorrektur sits on the same pin under the same rule (playbook §3.3), without a storage audit of
its own; a result here is what it would rest on. Its strings check of 1.30.0 on 2026-10-09 had
already seen the knob's name in the binary -- next to `mat-debug-` and 45 telemetry strings -- and
read it as proof the SDK was still in, which it is; nobody set it.

## 58. onnxruntime's telemetry: two locks, tested both ways (2026-11-15)

§57.3 left a question: does the switch onnxruntime documents let a newer `onnxruntime-android` in
past §13? The owner said to test it. It does -- and the test found three things nobody was looking
for. **The pin itself is unchanged at 1.28.0**; what moved is that the two locks, the wider audit
and their tests are in the tree, so the bump is the owner's one-line decision instead of an open
question.

### 58.1 What the library ships since 1.29.0

Read from the AARs on Maven Central (1.29.0, 1.31.1, 1.32.0; sha1 checked against the repository's
sidecar) and from the source at the `v1.31.1` tag:

- The AAR's own manifest asks for `INTERNET` and `ACCESS_NETWORK_STATE` and declares a
  **ContentProvider, `ai.onnxruntime.TelemetryInitializer`**. A provider runs at process start,
  before `Application.onCreate` and before any code of the app: it loads `libonnxruntime.so` and
  constructs the telemetry SDK's `HttpClient` with the application context. 1.28.0's manifest has
  neither permission nor component.
- `OneDsTelemetry::Initialize()` returns before creating anything if `ORT_DISABLE_TELEMETRY` is
  truthy in the environment, **or** -- on Android only -- if that Java `HttpClient` was never
  constructed ("Android telemetry is unavailable because the 1DS Java HttpClient was not
  initialized"). So there are two independent switches, and one of them is a build-time fact.
- All `libonnxruntime.so` of 1.31.1 are 16 KB-aligned (`0x4000`, four ABIs), and the x86_64 ones of
  1.29.0 and 1.32.0.
- **§13's second check has expired.** `strings | grep mat-debug` finds the SDK in 1.29.0 and
  finds nothing in 1.31.1 and 1.32.0, where the SDK's logging is compiled out and the SDK is still
  there. What does find it in all of them: the AAR's `AndroidManifest.xml` (the provider and the
  two permissions) and `events.data.microsoft.com` in the binary's strings.
- **1.31.1 and 1.32.0 cannot start their telemetry on Android at all.** The Java class declares
  `native boolean isDeviceIdCollectionEnabled()`, and `libonnxruntime.so` exports no such function
  on any ABI looked at; the provider's `onCreate` dies in an `UnsatisfiedLinkError`, logs "Unable
  to initialize telemetry" and the SDK never gets its client. That is a packaging defect upstream,
  not a property: the release that repairs it will have telemetry that runs. It also means a
  green privacy test on 1.31.1 proves nothing about any switch, which is why the control below is
  1.29.0.

### 58.2 The audit had three holes

`PrivacyStorageAuditTest` watched five directories and compared a snapshot before with one after.

1. **It did not watch where a library might write.** `databases/`, `shared_prefs/` and any
   `app_*` directory were outside the list. It now walks the whole data directory, its
   device-protected twin, and the app's whole directory on external storage.
2. **A diff has no answer for what was written before its first line** -- by a provider at
   process start, or by an `OrtEnvironment` an earlier test in the same process created (it is a
   singleton). So there is now an absolute check beside the diff: the app keeps no SQLite database
   anywhere, therefore any file with SQLite's 16-byte header is a dependency's store (WebView's
   own profile directory excepted). A new test plants such a file in `databases/` and requires
   both detectors to see it, the way the MediaStore audit proves itself.
3. **It was red or green by timing.** Run alone on a fresh install, the second case failed on
   `files/profileInstalled` -- the 24-byte marker androidx.profileinstaller writes a few seconds
   after first launch. In the full suite it lands before this class runs, which is the only
   reason CI never showed it. It is the one file the audit now knows by name and lets pass.

### 58.3 The runs

Debug build, x86_64, Pixel_9_Pro_XL AVD (API 36); each run a fresh install plus `pm clear`, the
audit class alone, then the data directory listed from outside with `run-as` and logcat read.
`INTERNET` is removed by the app's manifest in every row.

| onnxruntime | telemetry provider + `ACCESS_NETWORK_STATE` | env switch | audit | data directory after |
|---|---|---|---|---|
| 1.28.0 | not in the AAR | -- | green | empty |
| 1.29.0 | as shipped | -- | **red**: `cache/mat-debug-<pid>.log` | that file |
| 1.29.0 | as shipped | set | green | empty |
| 1.29.0 | removed | -- | green | empty; logcat has the "HttpClient was not initialized" line |
| 1.31.1 | as shipped | -- | green apart from hole 3 | `files/profileInstalled`; logcat has the `UnsatisfiedLinkError` |
| 1.31.1 | removed | set | green | empty |

The second row is §13's finding reproduced, and the reason the rest means anything: on the
version where the telemetry runs, the widened audit goes red, and **each switch alone turns it
green**.

### 58.4 What is in the tree now

- **Lock one, build time.** `AndroidManifest.xml` removes the provider and `ACCESS_NETWORK_STATE`
  (`tools:node="remove"`, beside the existing rule for `INTERNET`). The removal is held by an
  allowlist, not by the line: `verify<Variant>ManifestPermissions` now also requires the merged
  manifest's providers to be exactly `androidx.startup.InitializationProvider`, and
  `ManifestPermissionsTest` reads the same from the installed package.
- **Lock two, run time.** `LaberampelApp.attachBaseContext` sets `ORT_DISABLE_TELEMETRY=1` --
  the earliest code of the app's own in the process, before any provider. A test in the app's
  process reads the variable back.
- **Negative controls, all run:** with the provider left in, the build stops and names
  `ai.onnxruntime.TelemetryInitializer`; with the build check skipped, the installed-provider test
  fails; without the `android:name` on `<application>`, the switch test fails; with
  `ACCESS_NETWORK_STATE` left in, the permission allowlist stops the build as it always would have.

**The candidate, 1.31.1 with both locks** (dependency verification lenient for these runs, the
only complaints being the two 1.31.1 artifacts): `lintDebug` clean, 157 unit tests, **46
instrumented** on the API 36 AVD -- 43 plus the detector test and the two lock tests, the VAD
parity and accuracy fixtures among them, so the newer runtime computes what the committed
reference expects -- `assembleRelease`, and the signed x86_64 release through
`drive_release.sh`: fourteen screenshots, no crash, uninstalled. The arm64 slice is 87,097,590
bytes, **5.4 MiB more** than with 1.28.0.

**The tree as left, 1.28.0 with both locks**, strict verification: see §58.6.

### 58.5 Not done, and the owner's to decide

- **The bump itself.** One line in the catalog, then §36's ritual, `research/requirements.txt`
  (which mirrors the app's runtime on purpose) and the web/research suites once they can run
  again (§57.1). Take 1.31.1, not the two-day-old 1.32.0.
- **What it means to ship it.** The APK would contain a telemetry SDK that is switched off twice
  and cannot reach a network. The privacy policy and the Play data-safety form describe what the
  app does and stay true; whether Play's SDK scan asks about it is unknown.
- **Nothing on a phone**, and nothing on arm64: every run here is x86_64 on an emulator.
- **The release build's storage was not looked at.** `run-as` needs a debuggable build; the
  release drive shows no crash, not an empty data directory.
- **1.31.1's own telemetry could not be switched on to test against** (§58.1). The proof of both
  switches is 1.29.0's. When upstream repairs the missing JNI function, rerun the second row of
  §58.3 on that version before trusting the locks there.
- **sherpa-onnx carries its own onnxruntime** (1.27.1, before the SDK). A sherpa bump has to be
  checked for the SDK on its own: its build may or may not include it, and it has no AAR manifest
  to read.

### 58.6 Verified as left

The tree ends the day on **1.28.0 with both locks**, dependency verification strict, on the API 36
AVD: `lintDebug` with no issues, 157 unit tests, `verifyPaparazziDebug` with the 24 goldens
unchanged, **46 instrumented tests, 0 failures**, `assembleDebug`, `assembleRelease` (arm64 slice
81,490,196 bytes, 16 more than §57.2's) and the signed x86_64 release through `drive_release.sh`:
fourteen screenshots, no crash, uninstalled.

That run was the second attempt, and the first is worth a line: with the pin back on 1.28.0,
`lintDebug` failed on `MissingClass` -- the manifest's removal rule names
`ai.onnxruntime.TelemetryInitializer`, which 1.28.0 does not contain. The rule carries
`tools:ignore="MissingClass"` with the reason beside it (it has to be in place before a version
that has the class arrives, not after), and lint is clean on 1.28.0 and on 1.31.1. The manifest
merger notes on every build that the three removal rules found nothing to remove; under 1.28.0
that is the expected state and not a warning lint counts.

CI had seen none of §57 and §58 when this was written, and CI's emulator is API 34: the wider audit
has only run on API 36 so far.

## 59. onnxruntime 1.32.0, and the harness that had a network (2026-11-15)

The owner read §58 and moved the pin: **`onnxruntime-android` 1.28.0 → 1.32.0**, two days after
its release, with both locks in place. The research pin moved with it, and that half found the
more serious thing.

### 59.1 The app

**The library** (AAR from Maven Central, sha256 `8e8dbb41…`, the value Gradle then wrote into
`verification-metadata.xml`): every `.so` on all four ABIs is 16 KB-aligned; the manifest and the
consumer R8 rules are identical to 1.31.1's (the provider, `INTERNET`, `ACCESS_NETWORK_STATE`);
no `mat-debug` string, the collector URL twice; and the packaging defect of §58.1 is still there on
arm64, armeabi-v7a and x86_64 -- `isDeviceIdCollectionEnabled` declared in Java, exported nowhere.
So 1.32.0's telemetry cannot start on Android either, and the locks are what will matter on the
day upstream repairs that.

**Checksums** (§36's ritual): **479 → 479 components, one replaced** -- `onnxruntime-android`
1.28.0 out, 1.32.0 in, an AAR and a POM -- **and 0 checksums changed for an unchanged version**.
Write pass with `--rerun-tasks` from an empty dependency cache, 142 of 142 tasks executed,
5 min 41 s; strict pass, the same six task groups with `--rerun-tasks` and without `--write-…`,
142 of 142, 2 min 15 s; the file identical before and after it.

**Three stumbles on the way, each a small lesson:**

1. `services.gradle.org` delivered the wrapper's distribution at 34 MB in a quarter of an hour.
   The fresh home was seeded with the distribution from `~/.gradle/wrapper/dists` instead -- it is
   the dependency cache that has to be empty, and the distribution there was verified against
   `distributionSha256Sum` when it was downloaded.
2. The first write pass failed in `processDebugMainManifest` with nothing but "Error parsing
   AndroidManifest.xml": a comment written that evening contained ` -- `, which XML forbids inside
   a comment. Worth knowing: the failed build still wrote a complete checksum file, byte-identical
   to the one the successful run wrote afterwards -- write mode resolves every configuration
   whether or not the build gets that far.
3. Between the write pass and the strict pass, Gradle's own cleanup deleted the seeded
   distribution: it had been copied with its old timestamps into a home whose usage journal had
   just been deleted. The strict pass then tried to download it and died on the wrapper's 10 s
   `networkTimeout`. Copied again without preserving timestamps, it stayed.

**Verified**, API 36 AVD, strict verification: `lintDebug` clean, 157 unit tests,
`verifyPaparazziDebug` with the 24 goldens unchanged, **46 instrumented, 0 failures** (the VAD
parity fixture and the accuracy fixture among them); `PrivacyStorageAuditTest` **alone on a fresh
install plus `pm clear`**: 4 of 4, the data directory empty afterwards, no telemetry line in
logcat; the signed x86_64 release through `drive_release.sh`, fourteen screenshots, no crash,
logcat cleared beforehand and free of telemetry lines afterwards. The arm64 slice is 89,211,126
bytes, **7.4 MiB more** than with 1.28.0.

**CI closed one of §58's caveats meanwhile**: run 43757047850 on §57/§58 was green on both jobs,
so the wider audit also holds on the API 34 emulator.

### 59.2 The research harness

`research/.venv` did not exist (§57.1). Recreated from the committed requirements first, as the
baseline: 63 tests passed on onnxruntime 1.28.0, and `gen_parity_reference.py` wrote a
`vad_parity_reference.json` byte-identical to the committed one. Then `onnxruntime==1.32.0`: 63
passed, the reference **byte-identical again** (625 frames, 256 speech) -- the newer runtime
computes what the device reference expects, on both sides.

**But the Linux wheel's telemetry works.** Before importing it, the wheel was read:
`libonnxruntime.so.1.32.0` carries the collector URL and the switch; 1.28.0's had neither. Then
the suite was run with networking cut off (`unshare -r -n`) and `HOME` pointing at an empty
temporary directory:

| | left in `HOME` |
|---|---|
| no switch | `.cache/Microsoft/DeveloperTools/.onnxruntime/onnxruntime.db` and `…/deviceid` |
| `ORT_DISABLE_TELEMETRY=1` | nothing |

On Android this SDK has no network permission, no provider and, for now, a defect that keeps it
from starting. On the machine the harness runs on it has all it needs: a persistent identifier
and a queue of events for `mobile.events.data.microsoft.com`. So the switch is now part of the
harness, not of the shell: **`laberampel_research/__init__.py` sets it on import**, which every
module and script here goes through before it builds a session (the variable is read when the
runtime initialises, not when the module loads), and `tests/test_telemetry_switch.py` holds it
with two cases in a child process -- the variable after import, and an empty `HOME` after a VAD
run. Their negative control was run by hand, again without a network: with the line removed both
fail, the second one naming the two files above. 65 tests, with the variable absent from the
shell.

What this does not cover is onnxruntime run any other way -- a one-off `python -c`, a notebook,
another project's virtualenv. `research/README.md` says so.

### 59.3 Not done

- **Nothing on a phone, nothing on arm64**; the published build at `/download/` is still 0.1.4
  with onnxruntime 1.28.0.
- **`onnxruntime-web` stays at 1.29.0.** It was chosen as the nearest release to the app's 1.28.0;
  npm's newest is 1.31.1 and has no 1.32.0. The wasm build has no telemetry (§57.3).
- **The web parity fixture's provenance line** still says it was generated on onnxruntime 1.28.0,
  which is true of the file; it was not regenerated.
- **Play's view** of an APK that contains a disabled SDK (§58.5) is as unknown as before.
- sherpa-onnx's own onnxruntime inside `libsherpa-onnx-jni.so` is untouched by this: §60.

## 60. A look at sherpa-onnx 2.0.1 (2026-11-15)

Asked for after §59: is the bump from 1.13.7 worth doing, and what would it cost. Nothing was
changed for it; the libraries were swapped in for one trial run and put back, checksums verified.
§57.1 filed this under "not worth it". **That was wrong, for a reason that is not technical.**

**The reason to do it: the licence.** sherpa-onnx 2.0.0 removed espeak-ng and piper-phonemize
(upstream PR 4055, whose description says "That library is GPL, so it stays optional: sherpa-onnx
is GPL-free after this PR"). The prebuilt `libsherpa-onnx-jni.so` is one library for every feature
sherpa has, text-to-speech included, so 1.13.7's contains that code although this app never calls
it: its strings include `ESPEAK_DATA_PATH`, "Failed to set eSpeak-ng voice" and espeak-ng's
phoneme-table names; 2.0.1's contain none of them. The app is MIT-licensed and its published APK
carries the 1.13.7 library. Whether that is a problem is the owner's judgement and a lawyer's,
not this file's; the bump makes the question go away.

**The cost looks small.** Between `v1.13.7` and `v2.0.1` (111 commits):

- Every source file this app depends on is **byte-identical**: `kotlin-api/Speaker.kt` and
  `OnlineStream.kt` (what the three vendored Kotlin files are cut from), the JNI glue for both
  (`jni/speaker-embedding-extractor.cc`, `jni/online-stream.cc`),
  `csrc/speaker-embedding-extractor-general-impl.h` and `csrc/features.cc` -- the last two being
  what `web/js/pipeline/` is a port of.
- What did move underneath: kaldi-native-fbank 1.22.3 → 1.22.4 (the log-zero guard became
  configurable) and the onnxruntime linked in, 1.27.1 → 1.28.2, upstream's own static build, with
  none of the telemetry strings.
- The Android archive (sha256 `fe1c9cef…`, equal to the digest GitHub publishes for the asset):
  the three ABIs the app ships are 16 KB-aligned, about 0.5 MB larger each, and export the same
  thirteen JNI functions for `SpeakerEmbeddingExtractor` and `OnlineStream`.
- **Embeddings, Python, Linux x86_64:** four speech segments of the parity fixture through all
  four models in `research/models` (ERes2Net, TitaNet-small, two WeSpeaker), under sherpa-onnx
  1.13.7 and 2.0.1 -- **16 of 16 vectors byte-identical.** The harness's 65 tests pass under 2.0.1.
- **On the emulator**, libraries swapped in under onnxruntime 1.32.0: `lintDebug` clean, 46
  instrumented tests with 0 failures, the release drive with fourteen screenshots and no crash.
  The arm64 slice would be 89,738,030 bytes.

**What the bump would touch:** `app/scripts/fetch_vendored_deps.sh` (URL and checksums) and
`app/THIRD_PARTY_PROVENANCE.md`; the version in the three vendored Kotlin files' headers and in
`open_source_notices.txt`; `research/requirements.txt`; the comments in `web/` that cite 1.13.7's
source; `CLAUDE.md`. CI needs nothing: both jobs go through the fetch script. And a release, since
the point is the published APK.

**Not verified:** arm64 and a phone -- the byte-identical embeddings are x86_64, and a different
onnxruntime underneath can round differently on another architecture, so the accuracy fixture on
the Pixel is the check that counts; the corpus measurements of §29-§30 were not re-run, and with
identical embeddings on the machine that produced them there is no reason they would move.

## 61. sherpa-onnx 2.0.1 (2026-11-16)

The owner's decision after §60. The native library the app vendors, the research pin and the
comments of the browser port move from 1.13.7 to 2.0.1; the reason is §60's (the GPL code linked
into 1.13.7's all-features library). The bump itself published nothing; the release that
carries it is §61.4, the next morning.

### 61.1 What changed

- **`app/scripts/fetch_vendored_deps.sh`**: the archive (`v2.0.1`, sha256 `fe1c9cef…`), and a
  defect the bump would have walked into. The script's skip path for the libraries asked only
  whether the three files existed -- the model next to it has had its checksum on the skip path
  since §55.2, the libraries never did. So on any checkout that already had libraries, raising the
  URL would have printed "skip (exists)" and built an APK around 1.13.7 with every document saying
  2.0.1. (CI would not have shown it: `actions/checkout` cleans the workspace, §55.3.) The script
  now pins one SHA-256 per ABI, treats a library that fails it as absent, checks the freshly
  unpacked one before moving it into place, and verifies all three at the end on both paths.
  Exercised here on exactly that case: the 1.13.7 libraries were replaced on the first run, the
  second run took the skip path with three "checksum OK" lines.
- **The vendored Kotlin** did not change beyond the version in `Speaker.kt`'s header. Upstream's
  `Speaker.kt`, `SpeakerEmbeddingExtractorConfig.kt`, `OnlineStream.kt` and the JNI glue for them
  are byte-identical between the two tags, and the vendored copies equal 2.0.1's text.
- **`research/requirements.txt`**: `sherpa-onnx==2.0.1`. The wheel brings its own
  `libonnxruntime.so` (1.28.2; 1.27.1 before), separate from the pinned `onnxruntime` and without
  the telemetry SDK's strings.
- **`web/`**: no code. `js/pipeline/fbank.js` is a port of kaldi-native-fbank 1.22.3 with sherpa's
  options; 2.0.1 builds against 1.22.4. sherpa's `features.{h,cc}` and
  `speaker-embedding-extractor-general-impl.h` are byte-identical between the tags, and
  1.22.3 → 1.22.4 is two commits whose only change in the ported files makes the log floor
  configurable (`use_log_floor`, `eps`), defaulting to the old `log(max(e, FLT_EPSILON))` that the
  port implements; sherpa sets neither. The comments and `THIRD_PARTY_PROVENANCE.md` say so. The
  parity fixture was regenerated (below), which changed one line of its JSON.

### 61.2 Verified

**On the Pixel 10 Pro (arm64, Android 17), the check §60 named as the one that counts.** The
owner's release-signed 0.1.4 is installed there and a debug build cannot replace it, so the
debug build ran beside it under an `applicationIdSuffix` set from a Gradle init script -- kept
afterwards as `app/scripts/side_by_side.init.gradle`, with a different suffix than the run used.
The owner's app and its data were not touched, and the side-by-side package is gone again. Same
tree, same build, once with each set of libraries:

- A scratch instrumented test (not committed) embedded 28 three-second windows -- 11 from
  `diarization_accuracy_fixture.wav`, 17 from `composed5_fixture.wav` -- and logged the SHA-256 of
  each vector's float bits. **28 of 28 identical between 1.13.7 and 2.0.1 on arm64.**
- `DiarizationAccuracyTest`, `ComposedSessionShareErrorTest`, `SpeakerEmbedderTest` and
  `VadSileroParityTest` passed under both, and the two accuracy tests' log lines are identical to
  the last printed digit: on the 120 s composed fixture (five AMI speakers, one clip, §30.2's
  caveat applies to any wider reading) 5 displayed speakers for a true 5, mean share error
  5.4 pp, worst 6.9 pp; on the 75 s ES2002a clip an overlap of 0.915. The x86_64 emulator
  logged the same three lines digit for digit the same night, so on these fixtures every segment
  lands in the same slot on both architectures. (That compares attributions, not vectors: the
  embeddings were compared before and after on each architecture, not across them.)
- The arm64 debug APK that ran the second pass was opened afterwards: the library inside it is
  2.0.1's (`491b1b6e…`).
- A by-product: this was the first time the tree's onnxruntime-android 1.32.0 (§59) and Kotlin
  2.4.21 (§57) ran on arm64 at all. `VadSileroParityTest` passing there says the 1.32.0 library
  loads and decides every frame as the reference does. The privacy audit and the two lock tests
  of §58 were not among the five classes, so they remain emulator-only.

**On the emulator** (Pixel_9_Pro_XL AVD, API 36, x86_64): `lintDebug` with no issues, 46
instrumented tests with 0 failures, `assembleRelease`, and the signed x86_64 release through
`app/scripts/drive_release.sh`: fourteen screenshots, both session modes, both orientations, no
crash, process alive, uninstalled. The 157 unit tests and the 24 goldens were up to date in that
run -- none of their inputs changed -- and ran again after the header edit in `Speaker.kt`. The
three release slices were opened: each holds 2.0.1's library. The libraries are 16 KB-aligned on
all three ABIs.

**Size.** The arm64 release slice is 89,738,030 bytes, 526,904 more than with 1.13.7 (§59).

**Research harness:** 65 tests pass under 2.0.1. `web/test/fixtures/gen_embedding_fixture.py` was
run twice: under 1.13.7 it reproduced the committed clips and JSON byte for byte, under 2.0.1 all
five embeddings are bit for bit the same and only the `harness` line differs (it now names 2.0.1,
and no longer names the pip `onnxruntime`, which that path never used).

**Browser app:** `web/vendor/` was fetched again (§57.1 had left it absent), and `npm test`
passes 86 of 86, the embedding parity against the regenerated fixture among them. This is the
browser suite's first run since 2026-10-08.

### 61.3 Not verified

- **The release build on a phone.** arm64 was tested as a debug build, R8 as an x86_64 release;
  the two together -- the arm64 release slice on the Pixel -- were not, because installing it
  would replace the owner's 0.1.4 with an unpublished build that cannot be rolled back without
  losing the app's data. The ProGuard rules and the bound classes are unchanged.
  *(Later the same night, after CI run 43777623452 passed on both jobs, the owner asked for it:
  the arm64 release slice of commit `bf663d8` -- 0.1.5, versionCode 7, sha256 `b17514cc…` -- was
  installed over 0.1.4 as an update, so the app's data stayed. A cold start took 544 ms with no
  crash line in the log, and the installed package requests no network permission. That is a
  start, not a session: the embedding library loads when a session begins, and nobody has
  started one on this build on the phone. The build is untagged and unpublished.)*
- **armeabi-v7a** has never run anywhere, before or after.
- **A session with real voices**, and the corpus measurements of §29-§30 (not re-run; with
  bit-identical embeddings on both architectures there is nothing for them to measure).
- **CI** had not seen it at the time of writing. Both jobs fetch through the changed script, so
  its first run is also the first run of that script on a clean checkout.
- **The licence question itself** is not answered by this file: the bump removes the GPL code
  from the tree and from the next build, not from the 0.1.4 that is published.

### 61.4 Published as 0.1.5 (2026-11-16)

On the owner's word the next morning. **versionCode 7, versionName 0.1.5**, tagged `v0.1.5`
(annotated, like `v0.1.4`) at `c584bea`, the commit the APKs were built from; `apksigner` reports
`442aefdb…654a` on both published files, unchanged since 0.1.0. Against 0.1.4 it carries
everything since §52.2 -- among it §52.4's fix, Kotlin 2.4.21 (§57), onnxruntime-android 1.32.0
with its telemetry switched off twice (§58, §59) and sherpa-onnx 2.0.1 (§61).

**The published bytes were driven before the deploy, on both architectures**, which §52.2 could
not say. Release packaging is not byte-reproducible here (the arm64 slice installed the night
before was `b17514cc…`, the morning's rebuild of the same sources `47da8803…`), so the morning's
files are the ones that were tested and shipped, compared by `cmp` at each step:

- x86_64 on the Pixel_9_Pro_XL AVD through `app/scripts/drive_release.sh`: fourteen screens, no
  crash.
- **arm64 on the Pixel 10 Pro**, German, `--keep`, installed over the previous night's build:
  fourteen screens, a Voices session ("Hört zu", learning voices) in both orientations, a
  Level-only session, no crash, process alive. This is the first session the R8 build of this
  tree ran on arm64, i.e. the first time 2.0.1's library loaded there outside a debug build.
  The first attempt had three steps "MISSING": the phone was dozing behind its lock screen and
  the script's wake-then-swipe came too early to dismiss it, so the settings dialog was looked
  for on the keyguard; the screenshots show exactly that. The second run started from an
  unlocked screen and is the one counted. The script's `awake()` wants a pause between the two.

**Deployed**, 42 files by rsync's count: both 0.1.5 APKs in, `SHA256SUMS` rewritten, both 0.1.4
APKs removed by `--delete`, the three pages and their compressed copies, and under `/app/` the
changed `fbank.js` (comments only, §61.1) and `THIRD_PARTY_PROVENANCE.md`, hence a new app cache
hash `laberampel-web-d54882db5927`; the vendored files went up again by timestamp only, because
`web/vendor/` was refetched (§61.2). Verified after: the live `SHA256SUMS` equals the local build
byte for byte and both downloaded APKs pass `sha256sum -c` (`47da8803…` arm64, 89 738 030 B;
`c6b275b6…` universal, 248 106 258 B), both paths 200, the 0.1.4 names 404, `/`, `/de`,
`/privacy`, `/app/`, `/docs/rationale/` 200, `www.` still 301, Brotli still served (2 346 B on
the wire for the landing page), both landing pages read "Version 0.1.5", built 2026-11-16.

**The tree moved to versionCode 8 / 0.1.6** (§38.5); `verifyVersionCodeBumped` passes, lint, unit
tests and goldens unchanged. A pages-only deploy between releases now needs
`DOWNLOAD_VERSION=0.1.5 KEEP_DOWNLOAD=1`.

**Not looked at, and the owner's to weigh:**

- The privacy policy says there is "no analytics" and the landing page that nothing can leave
  the phone. Both remain true of what the app does -- no network permission, the SDK's start
  removed and its switch set, each proven in §58 -- but since 0.1.5 the APK *contains*
  Microsoft's telemetry SDK inside onnxruntime, and neither page nor
  `open_source_notices.txt` says so. Someone who unpacks the APK will find the strings.
- A session with real voices on 0.1.5; armeabi-v7a, which ships inside the universal APK and
  has never run anywhere.

### 61.5 A disclosure of the switched-off SDK (2026-11-16)

§61.4's first open point, drafted at the owner's request, **approved by the owner and deployed
the same day** (below). Three files:

- **`PRIVACY_POLICY.md`**: a new section, "A switched-off component inside the app", after "What
  we (the developer) can see", and one sentence in that section pointing to it. It says what the
  component is (Microsoft's telemetry inside ONNX Runtime's Android library since 1.29, in the
  app's files from 0.1.5), the three reasons it cannot run or send (no internet permission; the
  starting provider and the two network permissions removed at build time; the off switch set
  before the library's code runs), what the tests check, that someone unpacking the APK will
  find the code and a Microsoft server address, and that the browser app's web build does not
  contain it (no such string in the vendored wasm or its two modules). The file's preamble,
  which is not rendered, records the approval. `web/privacy.html` is regenerated from it.
- **`app/src/main/assets/open_source_notices.txt`**: a note under ONNX Runtime, and three
  entries for what its Android library links in since 1.29 -- Microsoft's 1DS C/C++ telemetry
  SDK (`cpp_client_telemetry`, Apache-2.0), nlohmann/json (MIT) and SQLite (public domain, a
  new heading). Licences and copyright lines were looked up, not remembered: the SDK's and
  nlohmann's from their repositories, the set from onnxruntime 1.32.0's `ThirdPartyNotices.txt`
  and from the strings in `libonnxruntime.so`.

**The policy is live.** A pages-only deploy (`DOWNLOAD_VERSION=0.1.5 KEEP_DOWNLOAD=1
APK_BUILD_DATE=2026-11-16`) moved 20 files: `/privacy` and the browser app's `/app/privacy.html`
with their compressed copies, `app/sw.js` with the new cache hash `laberampel-web-9bee2f5769de`,
the two landing pages by timestamp only. Verified after: both pages 200 and carrying the section,
the repo-only preamble on neither, `SHA256SUMS` byte for byte as before, both APKs 200 at their
published sizes, the landing page still "Version 0.1.5, built 2026-11-16".

**The notices are not live**: they are an app asset, so they reach users with the next release
(0.1.6), not before. Until then 0.1.5's in-app licence list does not name the SDK. Checked: lint,
unit tests and goldens pass with the changed asset, the browser suite passes, the rendered
section reads as written. Not done: a German version (there is none of the policy at all), and
the landing pages, whose sentence "nothing can leave the phone" stays true and was left alone.

## 62. Google Search Console: a Domain property, verified by DNS (2026-11-17/18)

Asked for by the owner with a brief written for all his sites. That brief knows two cases -- a
subdomain of `konradvoelkel.com`, which verifies itself, and a foreign host, which takes an HTML
file -- and `laberampel.de` is neither: it is its own domain. Asked, the owner chose the Domain
property over a URL-prefix one, the way `klimawendehammer.de` is done.

- **Before:** the account's property list had no entry for this site.
- **Added:** `sc-domain:laberampel.de`, through "Add a website" → Domain, then "Verify later". It
  is in the list, unverified.
- **What verifies it** is this TXT record at the apex, which Google showed for this account and
  domain:

      google-site-verification=peifkVH2-doYzEH2ySwj4fJz2EXAw5kL6j6e31eZROE

  DNS belongs to `~/files/work/server` alone, so nothing was changed there from here. In the
  form of the neighbouring zone file, the line for `dns/zones/laberampel.de.yml` is

      - {name: "@",  type: TXT,  content: google-site-verification=peifkVH2-doYzEH2ySwj4fJz2EXAw5kL6j6e31eZROE, ttl: 600}

  next to the SPF record, which stays (two TXT records at one name are fine). Once it resolves
  (`dig +short TXT laberampel.de`), open the property in the Console and press Verify.
- **Indexable: yes.** `robots.txt` is `Allow: /`; `/`, `/de`, `/privacy`, `/impressum`,
  `/docs/rationale/` and `/app/` carry no robots meta tag and no `X-Robots-Tag` header, and each
  has a canonical link.
- **Sitemap: not submitted, there is none.** `/sitemap.xml` answers 404 and `site/build.sh`
  builds no such file. It would be six URLs; writing it there, deploying it and submitting it
  in the Console is the step after verification, and a deploy needs the owner's word.

**Verified on 2026-11-18.** It took three rounds, and the first two are worth a line. Twice the
owner reported the record as live when it was not: all three INWX name servers returned only
the SPF record and the zone's serial stood at `2026092409`, unchanged since September, and
Google's own check said the same ("We couldn't find your verification token ... We found these
DNS TXT records instead: v=spf1 ..."). A serial that has not moved is the quickest proof that
nothing was saved in a zone. The owner then had the session that owns the infrastructure repo
redo the INWX call; it added the line to `dns/zones/laberampel.de.yml` and applied it without
`--prune`. After that the three name servers returned both TXT records at serial `2026111800`,
and the Console answered "Ownership auto verified", method "Domain name provider"; the
ownership page reads "You are a verified owner". Two public resolvers (8.8.8.8, 9.9.9.9) were
still serving the old answer at that moment, and Google verified regardless.

The record has to stay in that zone file: the DNS tool there deletes what the file does not
name when run with `--prune`, and Google re-checks ownership. Still open: the sitemap.

## 63. The site and the browser app against Google's "Modern Web Guidance" (2026-11-21)

The owner wants every web project checked against
`https://github.com/GoogleChrome/modern-web-guidance`. This is that check for `site/`,
`docs/rationale/` and `web/`; the Android app is outside the guides. **Nothing was changed in the
code**: this section is the finding list, `STATUS.md` carries what is open.

### 63.1 What was checked, and how

Source: commit `64a6d708f5a43f2cd3fde5d4d7db3905ba1bdf65` (2026-11-16, Apache-2.0), the Markdown
under `skills/modern-web-guidance/guides/`, read through `gh api`. The package's own tool
(`npx modern-web-guidance`) was **not run**: the session that asked for the audit had been refused
it, and the guides name it as `@latest`, which the playbook's pinning rule would not allow anyway.

Guides read (24; their prose and rules, the code samples mostly skipped, and `forms/forms`,
`forms/slider`, `ui-components/dialog`, `ui-components/progress` and `ui-atoms/responsive-table`
by their rule lines only): `html/html`, `css/css`, `css/responsive-design`,
`accessibility/accessibility`, `accessibility/accessible-generated-content`,
`accessibility/respect-os-text-scale`, `performance/performance`,
`performance/efficient-background-processing`, `performance/break-up-long-tasks`,
`security/security`, `privacy/privacy`, `js/js`, `forms/forms`, `forms/slider`,
`wasm/cpp-on-the-web`, `ui-behaviors/motion`, `ui-components/dialog`, `ui-components/progress`,
`ui-atoms/responsive-table`, `visual-design/color`, `visual-design/typography`,
`visual-design/dark-mode`, `visual-design/browser-ui-theming`, `pwa/install-web-app`. Fetched
but **not read**, because the pattern is absent or another guide covers it: `css/css-layout`,
`ui-components/progress-ring`, `ui-components/dark-mode-toggle`, `ui-atoms/icons`. Left to the
infrastructure repo, which owns the headers: `security/restrict-outbound-connections`,
`security/trusted-types`, `security/secure-external-subresources`. The other roughly 180 guides
describe patterns these pages do not have (carousels, passkeys, view transitions, built-in AI,
web components, payment and address forms, scroll effects).

Method: every own source file under `site/`, `docs/rationale/` and `web/` read (not `web/vendor/`,
not the built tree); contrast ratios computed from the hex values; the response headers of the
live site read with `curl -I`; the browser app run from the `web` launch config in replay mode
(Chrome 156) for the claims marked *verified*. **Not done**: no screen reader, no forced-colours
browser, no Firefox or Safari, no Lighthouse or axe run. Findings about those are from reading
the code.

### 63.2 Deviations (24), each with its fix

**Items 1 to 8 were fixed on 2026-11-22 (§65).** The list below is the finding as it was made.

Bugs and keyboard use in the browser app, worth doing first:

1. **Enter in the rename dialog cancels the rename.** The form's first submit button is Cancel,
   so implicit submission picks it. *Verified*: typed a name, pressed Enter, `returnValue` was
   `cancel` and the name was not applied. Fix: Cancel becomes `type="button"` that closes with
   `cancel`, leaving OK the only submit button. (`html` §4, `forms` §1, `dialog`)
2. **The chips are `<button role="radio">` without the radio behaviour.** No arrow keys, seven tab
   stops in one group, and every click rebuilds the group, so keyboard focus drops to `<body>`
   (*verified*). Fix: native `<input type="radio">` inside `<label>`, styled with
   `label:has(:checked)`, updated in place. (`html` §1, `accessibility` §2, `browser-ui-theming`)
3. **Focus is lost wherever a view changes or a list is rebuilt**: Start, Stop and New session
   hide the button that had focus; the enrolment tiles are rebuilt on every microphone or clear
   click; the colour grid on every pick; the ring's legend buttons every 250 ms, which makes
   renaming from the table view unreachable by keyboard. Fix: move focus to the new view's
   heading or main control, and update these lists in place as the rows already are.
   (`html` §6, `accessibility` §5)
4. **`#listView` is an `aria-live="polite"` region whose figures change every second.** A screen
   reader would be read the whole list continuously. Fix: no live attribute on the list; one
   polite region for the rare events (a new voice, "hasn't had a turn", the blended hint, a
   microphone problem). The Android app has no live region at all, so this brings the two closer.
   (`accessibility` §8)
5. **The focus ring is invisible in the top bar**: `#0072B2` on `#984979` is 1.14:1 where 3:1 is
   required; on the dark `--surface-2` it is 2.85:1. Fix: a white ring inside `.topbar`, a lighter
   `--focus` in the dark scheme. (`accessibility` §5, `color`)
6. **No visible `<h1>` during a session**, nor on the setup screen in the two modes that hide the
   head-count question; `document.title` never changes between setup, session and summary.
   (`html` §1, `accessibility` §1 and §4)
7. **No skip link** in front of the app's toolbar of seven controls; the site header has none
   either, with three links. (`accessibility` §1)
8. **Forced-colours mode would empty the display**: share bars, swatches, the level fill and the
   colour grid are background colours, which that mode replaces; `.btn` has `border: 0` and loses
   its outline there. Fix: `forced-color-adjust: none` where colour is the information, a
   transparent border on buttons. From reading the CSS, not observed. (`color`)

Colour, type and motion:

9. **Control borders are below 3:1**: `--outline` against its backgrounds is 1.8 to 2.2:1 in both
   schemes (inputs, chips, selects, tiles); `--danger` as text on the dark background is 2.91:1
   where 4.5:1 is required. These are brand tokens (§38), so the fix is a decision for the
   cross-project system, not a nudge here. (`color`, `forms` §6)
10. **Font sizes are set in `px` on `body`** (17 px in the app, 18 px on the site and the
    rationale pages), which overrides the reader's browser font size. Fix: `rem` or percent. It is
    also the precondition for `<meta name="text-scale">`. (`typography`, `respect-os-text-scale`)
11. **No `<meta name="color-scheme" content="light dark">`** on any page, which the guide calls
    mandatory; the CSS property is there. `renderRing` reads
    `matchMedia('(prefers-color-scheme: dark)')` without a `change` listener, so a summary ring
    keeps the old scheme's track. (`dark-mode`)
12. **Reduced motion covers one of two pulses**: `.tile .mic.recording` still animates; the share
    bars and the level fill animate `width`, a layout property, where a transform would do.
    (`motion`)

Forms and semantics:

13. **Settings dialog**: the third fieldset's legend is `hidden`, so the group has no name (and
    its key, `web_summary_speech_total`, says something else); hints are not tied to their
    controls with `aria-describedby`; several controls are named through hidden spans and
    `aria-labelledby` where a `<label for>` would do; `#langSelect` and the `<nav>` carry English
    `aria-label`s ("Language", "Toolbar") that override the translated label. (`forms` §1 and §2,
    `accessibility` §3)
14. **`for-the-room.html` navigates when the language select changes**, a change of context on
    input. Fix: translate in place, as the main page does. (`forms` §1, `accessibility` §7)
15. **The share bars are `role="progressbar"`**; they are measures, not progress (`<meter>`).
    `#listeningDot` is `role="img"` with an empty name while idle. (`html` §1, `progress`)

Installing and caching:

16. **The manifest is half rebranded and has no `id`**: `theme_color` and `background_color` are
    the old indigo `#332B5C`, and so are `icon-192.png` and `icon-512.png`, while `icon.svg` and
    the `theme-color` metas are magenta; `web/scripts/gen_icons.py` would write indigo again.
    Whoever installs the app gets an indigo icon and title bar. An `id` has to be stamped by
    `site/build.sh`, since it resolves against the origin and `web/` is meant to work from any
    folder. (`pwa/install-web-app`)
17. **The service worker's install swallows the failure of every precache entry**, not only of
    the optional classifier: a model download that fails still ends in "Ready for offline use",
    and that file then comes from the network on every load. Fix: only the classifier is
    optional. Seen on the way: the unstamped `laberampel-web-v1` of a local checkout served a
    stale `index.html` against a current `app.js`, and the page did not boot. That cannot happen
    on the site, where `build.sh` stamps a content hash, but it is what a developer meets first.
    (`performance`, service workers)

The site and the rationale pages:

18. **The landing page scrolls sideways at 320 CSS px**: the header's `<nav>` does not wrap
    (*measured* on the live page, 381 px wide). Fix: `flex-wrap`. The cards grid should use
    `minmax(min(100%, 14rem), 1fr)` for the same reason once type is in `rem`. (`typography`,
    `respect-os-text-scale` §4)
19. **The rationale pages have no `<main>`**, their language link has no `lang`/`hreflang`, and
    their inline `<style>` is the reason the server sends `style-src 'unsafe-inline'` for the
    whole static site. Fix: `<main>`, and a stylesheet file that both copy scripts carry along
    (it also has to load from the Android assets). (`html` §1, `security`)
20. **The download table** has `<th>` without `scope` and no `<caption>`. (`accessibility` §1)

Small things:

21. **CSS hygiene**: `* { box-sizing }` is a global reset; literal colours outside the tokens
    (`#F0E442`, `#B5A6AE`, `#E48EBF`, the band colours), and the ring's track in `app.js` is still
    the old indigo as `rgba(51,43,92,0.12)`; physical properties where logical ones fit;
    `min-height: 100vh` where `100dvh` is meant; `.visually-hidden` uses the deprecated `clip`;
    the brand `<img>` in the app has no `width`/`height`; no `accent-color`, so native radios,
    checkboxes and the slider show the system's blue. (`css`, `browser-ui-theming`)
22. **The 250 ms render timer runs while the page is hidden**, and the `resize` handler is not
    debounced. (`performance`, `efficient-background-processing`)
23. **`returnValue` is read but never reset** on the rename dialog. Chrome 156 clears it on Esc
    (*verified*); the guide says browsers differ. No `autofocus` on either dialog. (`dialog`)
24. **Tap targets**: the tile buttons are 40 px and the toolbar buttons about 36 px high. That
    meets the 24 px of `accessibility` §5 and misses the 48 px of `forms` §5.

### 63.3 Deliberately different (12), with the reason

1. No inlined critical CSS: the CSP is `style-src 'self'` and the stylesheet is 14 KB.
2. No bundling, minification or tree-shaking: static ES modules with no build step, so what is
   served is what is in the repository; the server compresses with Brotli.
3. The service worker is cache-first for HTML too, where the guide wants network-first: the app
   promises to work without a network after the first load, and the content-hashed
   `CACHE_VERSION` renews the shell.
4. Single-threaded WebAssembly, no cross-origin isolation (`web/js/pipeline/ort.js`): the folder
   has to run from any host, and one thread is enough.
5. `script-src 'self' 'wasm-unsafe-eval'` rather than nonces or hashes with `'strict-dynamic'`: a
   static origin with no third-party script, no JSONP and no redirect endpoint; hashes for
   external module scripts are not interoperable.
6. `autocomplete="off"` on the rename field: the names of the people in the room must not enter
   the browser's form history.
7. The big-screen view sizes its type in `vh` alone: it is a projector mode, sized to the screen;
   the normal view scales with zoom.
8. The pulsing listening dot has no pause control: it is the state, not decoration, it is static
   under reduced motion, and the Android app shows the same. The owner should confirm this one.
9. No `@layer`, `@scope` or nesting: one stylesheet of 210 lines.
10. No install button in the page: the Web Install API is in no browser yet and
    `beforeinstallprompt` is Chromium only; browsers offer their own install entry.
11. `scheduler.yield()`, `<permission>`, `closedby`, `command`/`commandfor`, `light-dark()`,
    `text-wrap: balance`, `content-visibility`: not Baseline Widely available; nothing here needs
    them.
12. `#loadNotice` announces "Loading…" as a status although the guide discourages interstitial
    announcements: the model load takes seconds and Start is disabled until it ends.

### 63.4 Fulfilled (41)

Document: (1) doctype, (2) `lang` on every page, set by script in the app, (3) viewport without
zoom lock, (4) one `<main>`, header, nav and footer on the app, landing, privacy and Impressum
pages, (5) heading order without skips, (6) unique titles on the site, (7) `alt=""` on decorative
images, (8) no inline event handlers or inline styles in the app, enforced by its CSP, (9) state
passed to CSS through custom properties.
Dialogs and forms: (10) native `<dialog>` with `showModal()`, (11) `<form method="dialog">` and
`returnValue`, (12) `::backdrop`, (13) `aria-labelledby` on both, (14) one heading level for
dialog titles, (15) no hand-made focus trap, (16) native range with `<output>` and
`aria-valuetext`, (17) `type="button"` on helper buttons, (18) `font: inherit` on controls,
(19) fieldset and legend on the first two groups.
Accessibility: (20) `:focus-visible` outline with offset, never `outline: none`, (21) the ring is
a `role="img"` canvas with a text alternative and a legend that carries the same data, (22) text
contrast passes for body, muted text, links and buttons in both schemes (computed), (23) the level
band is colour plus a word, (24) the app reflows at 320 CSS px (*measured*), (25) no positive
`tabindex`, no `aria-hidden` on focusable elements.
CSS: (26) tokens on `:root`, (27) `color-scheme: light dark` on `:root` with a
`prefers-color-scheme` block, (28) unitless line heights, (29) system fonts, no web font,
(30) reduced motion handled for the listening dot.
Performance: (31) module scripts, no `@import`, nothing from a third party, (32) the pipeline
runs in a module worker with transferred buffers, per frame and per segment rather than per
sample, (33) the embedder model loads only for the modes that use it, (34) cache-first for
content-hashed static files, a fixed precache list.
Security and privacy: (35) no HTML sink in own code (`innerHTML`, `document.write`, `eval`:
none; `textContent` and `createElement` throughout), (36) no cookies, no cross-window
`postMessage`, (37) `localStorage` holds settings only and every access is guarded, (38) feature
detection, no user-agent sniffing, device enumeration only for the microphone picker,
(39) the microphone is requested on a click, with the note beside it, (40) `no-referrer`, and
`web/test/no_network.test.mjs` holds the no-request promise.
JavaScript: (41) `URLSearchParams`, `replaceChildren()`, no legacy clone, sort-copy or
`createEvent` patterns.

### 63.5 What the live server sends, and what would have to change there

Read on 2026-11-21: HSTS (`max-age=31536000`, no `includeSubDomains`), `nosniff`,
`frame-ancestors 'none'` with `X-Frame-Options: DENY`, `Cross-Origin-Opener-Policy: same-origin`,
`Referrer-Policy: no-referrer`, Brotli, `.wasm` as `application/wasm`. Not sent:
`Permissions-Policy`, `Cross-Origin-Resource-Policy`. These belong to the infrastructure repo;
from this side:

- **`/app/manifest.webmanifest` comes without any `Content-Type`**, under `nosniff`. It should be
  `application/manifest+json`.
- A `Permissions-Policy` has to keep `microphone=(self)` and `fullscreen=(self)` for `/app/`.
- `web/index.html` and `for-the-room.html` carry the CSP as a `<meta>` too. A change to the
  header for `/app/` has to be mirrored there, or the browser applies the stricter of the two.
- `style-src 'unsafe-inline'` on the static pages can go once item 19 has moved the rationale's
  CSS into a file; the repository has to go first.
- Trusted Types: own code has no HTML sink but two script-URL sinks (`new Worker(url)`,
  `serviceWorker.register(url)`), and the vendored onnxruntime-web was not read for sinks.
  Enforcing `require-trusted-types-for 'script'` therefore needs a policy in `app.js` and a
  report-only period first.

### 63.6 Browser support: a proposal, not a decision

The repository has no stated policy; the landing page says "Chrome, Firefox or Edge on a laptop"
and does not name Safari. The newest features the code relies on are `color-mix()`, `oklch()`
(both with hex fallbacks) and module workers, which puts the real floor at browsers of mid-2023.
Proposal: **Baseline Widely available** as the floor, newer features only as progressive
enhancement and never through an unpinned polyfill, and a sentence on whether
Safari is supported or merely not tested.

## 64. The speaker model changed upstream under its name; repinned (2026-11-22)

### 64.1 What happened

The push of §63, a commit of two Markdown files, failed both CI jobs (run 44951683004,
2026-11-21) in the fetch step: `CHECKSUM MISMATCH for the downloaded embedding model`. On
2026-11-19 the sherpa-onnx maintainer had re-uploaded a batch of files in the
`speaker-recongition-models` release, among them
`3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx`. The name and the URL stayed; the bytes did
not. GitHub's release API shows it without downloading anything: the asset's `updated_at` and its
`digest`.

| | pinned since 2026-09-09, in every build up to 0.1.5 | upstream since 2026-11-19 |
|---|---|---|
| SHA-256 | `c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5` | `c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee` |
| size | 26,485,263 bytes | 26,485,264 bytes |

Nothing that already existed was affected: the published 0.1.5, the Pixel, and any checkout that
had the file. What broke was every fresh fetch, so every CI run and every new clone, for the
Android app and for the browser app, which pins the same file.

### 64.2 What differs

Compared byte by byte: the first 12 bytes and the last 26,485,248 bytes are the same. In between
the old file has `2.4.1` and the new one `2.14.1`, with the length byte in front going from 5 to 6.
That is field 3 of the ONNX `ModelProto`, `producer_version`, next to the producer name
`pytorch`. The graph, the weights, the opset and the metadata at the end are byte-identical.

Checked by running it, not only by reading bytes: `web/test/fixtures/gen_embedding_fixture.py`
regenerates the browser app's parity fixture through the research harness (sherpa-onnx 2.0.1).
With the new file its output differs from the committed one in the `model_sha256` line and
nowhere else, so the five embeddings are bit-identical and the five clips unchanged. Because the
weights are the same, `SpeakerEmbedder.MODEL_ID` stays, remembered speakers stay valid, and the
measurements of §29 and §30 carry over.

### 64.3 What was changed

- Both fetch scripts pin the new digest. **Both now refetch a copy that fails the pin**, as §61
  did for the sherpa libraries: until now an existing model was only checked, so after this repin
  every checkout would have stopped at `CHECKSUM MISMATCH` until someone deleted the file by hand.
  The download goes beside the target and replaces it only once its checksum holds; the browser
  app's script used to download straight onto the target.
- The three provenance files name the new digest and size and keep the old one, because it is
  what 0.1.5 and everything before it contains.
- The parity fixture and its generator carry the new digest.
- The model was refetched for `app/`, `web/vendor/` and `research/models/`.

Verified on this machine: both scripts on the refetch path and again on the skip path; 86 web
tests, which run the new file through onnxruntime-web against the fixture; 65 research tests; 157
Android unit tests; a debug build whose APK contains the new digest. The instrumented tests
first met the new file in CI: run 45020346082, on the commit of this section, fetched it on both
runners ("checksum OK") and passed both jobs. **Not run with the new file**: anything on the
Pixel.

### 64.4 What it means

- **0.1.6 will ship a model file that differs from 0.1.5's by one header string.** Nobody can
  fetch the earlier bytes from upstream any more; they exist in the published APKs.
- A release asset is not immutable, and a name is not a version. The pin did what it is for: it
  turned a silent substitution into a red build. The rule of §36 holds here too -- a checksum
  that moves under an unchanged name is looked at before it is touched -- and "looked at" meant
  the byte comparison and the regenerated fixture, in that order.
- Of the two other candidates in `research/models/PROVENANCE_embedding_candidates.md`,
  `wespeaker_en_voxceleb_CAM++_LM.onnx` changed upstream too, and by more than a header
  (29,292,687 -> 29,281,639 bytes); the ResNet34 file was re-uploaded with the same digest.
  Neither ships. The local copies were left as they are and the file says so.
- A mirror of the model under the owner's control would remove the dependency on that release.
  Not done, and not proposed without a reason beyond this one event.

## 65. The browser app's keyboard and screen-reader faults, fixed (2026-11-22)

Items 1 to 8 of §63.2, on the owner's word. `web/index.html`, `web/css/app.css`,
`web/js/ui/app.js` and three strings in `web/js/i18n.js`; nothing in the pipeline, nothing in the
Android app. Deployed the same afternoon, on the owner's word (§65.5).

### 65.1 What changed

1. **Enter in the rename dialog confirms.** Cancel is a `type="button"` that closes the dialog
   with `cancel`, so OK is the form's only submit button. The close handler reads `returnValue`
   once and resets it, which also settles item 23's stale value.
2. **The chips are native radio buttons**: `<label class="chip"><input type="radio"><span>`, the
   span being the visible chip. Arrow keys, one tab stop per group and the checked state come
   from the browser. Styled with sibling selectors (`input:checked + span`), not `:has()`, so the
   checked look does not depend on a 2023 selector. `renderChoices` builds a group once and
   updates it in place.
3. **Focus survives.** Start, Stop and New session move focus to the heading of the view that
   appears. The enrolment tiles, the colour grid and the ring's legend are built once and updated
   in place; `syncChildren` inserts a new row without re-inserting the others (the old code
   re-inserted every row whenever a new voice appeared, and a re-inserted button loses focus).
   Focus goes to the heading, not
   to Stop: a held Enter on Start would otherwise stop the session it had just started.
4. **The list is no live region.** One `role="status"` region, `#announcer`, says what should be
   heard without focus moving, each event once: a new voice (Voices mode), the "hasn't had a turn"
   and "might be two people" hints when they appear on a row, the no-sound warning, a microphone
   error, and the outcome of an enrolment. Messages of one moment are written together, and held
   back while a modal dialog is open, because the page behind it is inert.
5. **The focus ring is visible everywhere**: white inside the magenta top bar (5.89:1), and
   `--focus` is Okabe-Ito's sky blue `#56B4E9` in the dark scheme and in the big-screen view (6.4:1
   or better on every dark surface). Both blues are outside the brand (§38), like the speaker
   colours they come from.
6. **Every view has one `<h1>`.** Setup: the head-count question in the Voices mode; in the other
   two modes, which have no head count, the mode question takes its place and its `<h2>` is
   hidden. Session: "Session in progress", then "Session summary", which replaces the small grey
   label. `document.title` follows: "Session in progress – Laberampel". In the big-screen view the
   running heading is kept for screen readers and hidden from the projector.
7. **A skip link** is the first tab stop and goes to the current view's heading.
8. **Forced colours**: a `@media (forced-colors: active)` block keeps the colours that are the
   information (swatches, share bars, level fill, colour picker, listening dot) and draws
   boundaries and states with system colours (buttons, dialog, the current row, bar and meter
   tracks, the checked chip).

### 65.2 What a user sees that was not there before

- In "Adults vs children" and "Level only" the setup screen begins with "What should it measure?"
  as the page heading, where it was a smaller heading before.
- A heading above the timer: "Session in progress" / "Session summary".
- The tab title changes with the phase.
- The skip link appears when Tab is pressed first.

Three new strings, German included and like the rest awaiting the owner's review:
`web_skip_to_content`, `web_session_running_title`, `web_announce_new_voice`.

### 65.3 Verified, and not

Run from the `web` launch config in replay mode, Chrome 156, with real key presses: arrow keys
move the head count and the mode and focus stays on the radio; Enter on Start puts focus on the
heading and sets the title; the announcer received "New voice: Speaker 2" and the others, and
"Speaker 2: Got it" after an enrolment; Enter in the rename dialog applied the name and focus
returned to the row's button; a colour picked and Esc pressed changed nothing; a legend button
kept identity and focus across 1.5 s of renders; Stop and New session put focus on the headings;
clear and microphone buttons on a tile kept focus; the first Tab showed the skip link and Enter
went to the heading; a toolbar link's ring computed white; `--focus` computed `#56B4E9` in the dark
scheme; no horizontal overflow at 320 px; the console stayed empty; German loaded. 86 web tests
pass; none of them exercises the UI.

**Not verified**: a screen reader (whether the announcements are heard as intended, and not too
often, is the point of item 4 and has only been observed as DOM changes); a forced-colours
browser (item 8 is written from the specification); Firefox and Safari; the big-screen view; a
real microphone.

### 65.4 A trap met while testing

The first test run showed the old page. `python3 -m http.server` sends `Last-Modified` and no
`Cache-Control`, so the browser keeps a file for a tenth of its age; a file last edited a week ago
is "fresh" for most of a day. The service worker's install then fills its cache from that HTTP
cache, and from there on serves it. Unregistering the worker and deleting its cache is not
enough, and `fetch(url, { cache: 'no-store' })` from the page goes through the worker and returns
the same old file. What worked: unregister, delete the cache, refetch every own file with
`{ cache: 'reload' }`, then navigate. `127.0.0.1` and `localhost` are separate origins with
separate stale copies. This is §63.2's item 17 from the developer's side, and still open.

### 65.5 Deployed

2026-11-22, 13:26 UTC, pages only: `DOWNLOAD_VERSION=0.1.5 KEEP_DOWNLOAD=1
APK_BUILD_DATE=2026-11-16 site/deploy.sh`, after the same command with `DRY_RUN=1` had listed
38 files and no deletion. Verified live: `app.js`, `app.css`, `i18n.js` and `index.html` hash the
same as the repository's; the app cache is `laberampel-web-b88d8f86648e` (it was `…9bee2f5769de`);
`/download/SHA256SUMS` is unchanged and the landing page still says 0.1.5, built 2026-11-16; nine
paths answer 200. The speaker model under `/app/vendor/` is now the repinned file of §64.

In Chrome 156, in a profile that had the previous version cached: **the first load after the
deploy still showed the old page**, served from the old cache while the new worker installed; the
second load showed the new one, with all 39 files in the new cache, the models loaded, the arrow
keys working on the chips and an empty console. That is what a returning visitor gets: the fix on
the visit after next, and with it the response headers of 2026-11-22, which their cached page
did not carry. Still not done on the live app: a session with a real microphone, and a screen
reader.

## 66. A sitemap, generated by the site build (2026-11-26)

§62 left it open. `site/build.sh` now writes `sitemap.xml` and adds
`Sitemap: https://<SITE_DOMAIN>/sitemap.xml` to the built `robots.txt`.

- **The URLs are not typed.** The step collects every `<link rel="canonical">` of the built
  pages; §45's check, which runs just before, has already held each one against `SITE_DOMAIN`
  and against a file in the tree. Copies of a page under `/app/` point their canonical at the
  original or have none, so nothing appears twice. If one of the seven pages that must have a
  card loses its canonical, the build fails rather than shrink the sitemap silently.
- **Seven URLs**: `/`, `/app/`, `/de.html`, `/docs/rationale/`, `/docs/rationale/de.html`,
  `/impressum`, `/privacy`. On 2026-11-26 each answered 200 without a redirect and named itself
  as canonical, which matters since the server redirects `index.html` to its directory
  (2026-11-22, `STATUS.md` next steps 5a): a sitemap entry that redirects is one a crawler
  reports.
- **No `<lastmod>`.** A build knows when it ran, not when a page last changed; a wrong date is
  worse than none, and seven URLs do not need crawl hints.
- **No `hreflang` alternates** in the sitemap: the pages declare none either. The English and
  German pages link to each other; telling crawlers they are translations of one another is a
  separate, small change to the page heads.
- The `Sitemap:` line is written by the build, not kept in `site/robots.txt`, because it carries
  the domain and `site/site.env` is the one place that names it; the build refuses a
  `site/robots.txt` that already has one.

Verified: the file is well-formed, the app's cache hash is unchanged by the step
(`laberampel-web-b88d8f86648e`), no built page has a robots meta tag.

**Deployed and submitted the same evening**, on the owner's word. Pages-only deploy at 18:18 UTC
(24 files in the dry run: the sitemap and `robots.txt` with their compressed copies, the rest
timestamps); live, `/sitemap.xml` answers 200 as `text/xml; charset=utf-8`, also to a Googlebot
user agent, over HTTP/1.1 and uncompressed, and `robots.txt` ends with the `Sitemap:` line; the
app cache name and `/download/SHA256SUMS` are unchanged. In the Search Console, property
`sc-domain:laberampel.de`, `https://laberampel.de/sitemap.xml` was submitted: "Sitemap submitted
successfully". The row first read "Couldn't fetch", which is what the Console shows before it
has fetched anything; a reload a few seconds later read **Type Sitemap, Last read 26 Nov 2026,
Status Success, Discovered pages 7**. Whether and when Google indexes the seven pages is a
separate matter that the Console's Pages report will show in the following days.

## 67. Language links between the English and German pages (2026-11-26)

§66 left it open: the English and German pages linked to each other for readers, and nothing told
a crawler that they are translations of one another.

- **Two pairs**: `/` with `/de.html`, and `/docs/rationale/` with `/docs/rationale/de.html`. Each
  of the four pages carries the same three `<link rel="alternate" hreflang="…">` elements in its
  head: `en`, `de`, and `x-default` pointing at the English page. `/privacy` exists in English
  only and `/impressum` in German only, so they have none. The browser app is one address that
  switches language by script and gets none either.
- The visible language links gained `lang` and `hreflang` where they lacked them (both footers
  of the landing pages, the one link on each rationale page). That settles the part of §63.2's
  item 19 that concerns the language link; the missing `<main>` and the inline style are open.
- **The site build holds them.** The absolute URLs go through §45's check like the canonical
  ones (own domain, a file in the tree), and a new check requires what crawlers require: a page
  that declares language links names its own canonical among them, has an `x-default`, and every
  page it names declares the identical set. A one-sided link is worth nothing to a crawler and
  would otherwise fail silently. Tried: with the `x-default` line removed from `de.html` the
  build stopped with three messages naming both pages.
- **A privacy test was widened, deliberately.** `web/test/no_network.test.mjs` allows absolute
  URLs in `web/` only inside Open Graph and canonical tags. The rationale pages are copied into
  `web/rationale/` and into the Android assets, so the test now also cuts out
  `<link rel="alternate" hreflang>`; the URLs it cuts out are held to the site's own origin as
  before. Tried: a foreign address in such a link fails the test. The two copy scripts' warning
  about external URLs skips these links for the same reason. No renderer fetches a language
  link, and the Android app has no network permission in any case.
- The copies were refreshed with both copy scripts and are byte-identical to the source. The
  copies under `/app/rationale/` carry the links too; their canonical points at the original, so
  crawlers disregard them.
- Because `web/rationale/` changed, the browser app's cache name changes with the next deploy
  (`laberampel-web-4f949d2ddac6` in a trial build), and returning visitors refetch the app once.

Verified: 86 web tests, 157 Android unit tests, a site build with three links on each of the
four pages and an unchanged seven-URL sitemap.

**Deployed the same evening**, on the owner's word: pages only, 18:42 UTC, after a dry run that
listed the six pages, `sw.js` and their compressed copies and no deletion. Live, each of the
four pages answers 200 and carries its three links; both rationale pages hash the same as the
repository's; the app cache is `laberampel-web-4f949d2ddac6`; the sitemap still has seven URLs
and `/download/SHA256SUMS` is unchanged. Whether Google honours the links shows in the Search
Console only after it has recrawled both pages of a pair.

## 68. Gradle 9.9.3; Compose 1.13 waits for compileSdk 37.1 (2026-12-10)

**Done on branch `deps-gradle-9.9.3-bom-2026.12`, not pushed.** Gradle 9.8.2 -> 9.9.3: wrapper URL,
`distributionSha256Sum` (from `services.gradle.org`), the wrapper jar (its SHA-256 equals the
published `gradle-9.9.3-wrapper.jar.sha256`), and the CI image
`gradle:9.9.3-jdk25-noble@sha256:4de4eebd...` (the registry-API method was run first on
`9.8.2-jdk25-noble` and returned the digest already pinned). §36's ritual from an empty Gradle home:
479 -> 478 components, **0 checksums changed for an unchanged version**, one replaced
(`kotlin-reflect` 2.4.10 + `kotlin-stdlib` 2.4.10 out, `kotlin-reflect` 2.4.21 in: Gradle 9.9.3's own
classpath). The strict second pass from a fresh empty home with `--rerun-tasks`, without
`--write-...`: `assembleDebug`, `assembleRelease`, `assembleDebugAndroidTest`, `testDebugUnitTest`
(goldens included), `lintDebug` green; the only warnings are the test JVM's (`sun.misc.Unsafe` in
bytebuddy, a native-access note from layoutlib). Not run: `connectedDebugAndroidTest`, the web and
research suites, anything on a device.

**Compose BOM not bumped.** 2026.12.00 (Compose 1.13.1) and 2026.11.01 (1.13.0) both fail
`checkDebugAarMetadata`: six Compose artifacts require compiling against Android API 37.1, the tree
is at `compileSdk = 37` and only `android-37.0` is installed. Moving needs the 37.1 platform here
and on both CI jobs, then `compileSdk` as `release(37) { minorApiLevel = 1 }` or its AGP 9.5
spelling -- an owner decision, with its own checksum ritual. Others looked at on 2026-12-10 and
left: sherpa-onnx 2.0.4 (nothing needed), Kotlin 2.5.0, AGP 9.6.0 (alpha only), onnxruntime-web
1.31.1 (parity tests first).

## 69. Compose BOM 2026.12.00 and compileSdk 37.1 (2026-12-10)

§68's open point, done at the owner's word. Compose 1.13 (ui/foundation/animation 1.13.1,
material3 1.5.0) requires compiling against API 37.1; `compileSdk` is now
`release(37) { minorApiLevel = 1 }`, **`targetSdk` stays 37** (compiling against a newer API level
changes no runtime behaviour). The platform `platforms;android-37.1` was installed locally with
`sdkmanager` and both `sdkmanager` lines of `.github/workflows/android-ci.yml` name it now
instead of `37.0`; nothing else in the workflow changed.

Checksums, §36's ritual from an empty Gradle home: 478 -> 491 components, **0 changed for an
unchanged version**; 64 out, 77 in -- Compose/androidx for the most part, plus Guava, protobuf,
jsoup and checker-qual versions of the build tooling and a new `netty-bom`. Strict second pass with
`--rerun-tasks`, no `--write-...`: `assembleDebug`, `assembleRelease`, `assembleDebugAndroidTest`,
`testDebugUnitTest` (the 24 Paparazzi goldens **unchanged**, not re-recorded) and `lintDebug`
green. Not run: `connectedDebugAndroidTest`, anything on a device or the emulator.

**Not looked at yet:** whether material3 1.5.0 changes anything on screen that a golden cannot
see (the goldens render `PreviewMainModel`, not the dialogs on a device), and the release R8 build
on a device (`drive_release.sh`). The `instrumented` CI job is the first run of the instrumented
suite on Compose 1.13.

## 70. onnxruntime-web 1.29.0 -> 1.31.1 (2026-12-10)

The browser app's runtime was three minors behind the npm newest (1.32.0 exists for Android and
PyPI only). Pin moved in `web/scripts/fetch_vendored_deps.sh`, `web/THIRD_PARTY_PROVENANCE.md` and
`web/README.md`: tarball sha256 `bdccdb9f...` (sha1 equals the registry's `shasum`, published
2026-10-26, so six weeks old), and the three vendored files have new checksums under unchanged
names (`ort.wasm.min.mjs`, `ort-wasm-simd-threaded.mjs`, `ort-wasm-simd-threaded.wasm`). **The
fetch script now refetches a vendored onnxruntime file that fails its pin** instead of failing on
the old copy (§64's rule, which §64 applied to the Android script and the model only).

Checked: none of `events.data.microsoft`, `aria.microsoft`, `mat-debug`, `cpp_client_telemetry`,
`OneDsTelemetry` in the three files, so §61.5's sentence that the web build does not contain the
telemetry component still holds. `ort.wasm.min.mjs` carries one documentation link
(`https://web.dev/cross-origin-isolation-guide/`) in a warning string, nothing it fetches.
`cd web && npm test`: 86 of 86, VAD parity 0 mismatches over 625 frames, embedding parity
unchanged. In Chrome (Browser tool, `?replay=1`): a session ran through setup, running and summary
with a detected speaker and no new console error. Not done: Firefox, Safari, a real microphone.
The deployed site still serves 1.29.0 until the next pages deploy (service-worker cache version
changes with it).

**A trap met again (§65.4):** the first page load on `localhost:8765` served the old HTML with
new scripts (`Cannot set properties of null (setting 'hidden')`), because a service worker and the
HTTP cache from the earlier session were still there; unregister, delete the `laberampel-web*`
caches, refetch with `cache: 'reload'`, navigate.

## 71. Kotlin 2.4.21 -> 2.5.0 (2026-12-10)

`kotlin = "2.5.0"` in the version catalog; the Compose compiler plugin follows it. Checksums
(§36's ritual from an empty Gradle home): 491 -> 492 components, **0 changed for an unchanged
version**; the Kotlin plugin/compiler family replaced one for one, plus
`typescript-export-standalone-embeddable` 2.5.0, `kotlin-stdlib` 2.4.20 and 2.2.21 swapped for
2.5.0. Strict second pass green: `assembleDebug`, `assembleRelease`, `assembleDebugAndroidTest`,
`testDebugUnitTest` (goldens unchanged), `lintDebug`.

**Kotlin 2.5 warns about an unused return value of `runCatching`** (and of any call whose result
is a `Result`/marked type), which broke the tree's zero-warnings rule in three places in `main`
and two in the androidTest sources. Fixed by `try`/`catch (_: Exception)` around the three
best-effort calls (`EnrolmentRecorder` stop, the two legacy-storage deletions in
`SpeakerProfileStore.purgeLegacyStorage`) and by `check(it(75f))` on the two
`SemanticsActions.SetProgress` calls of the knob tests -- which asserts, now, that the action was
accepted. `getOrNull()` and `; Unit` do not silence the warning. Not run: `connectedDebugAndroidTest`
(CI does), anything on a device.

## 72. sherpa-onnx 2.0.1 -> 2.0.4 (2026-12-10)

Released 2026-12-09; the previous patch releases (2.0.2 on 11-19, 2.0.3 on 11-22) were skipped.
`app/scripts/fetch_vendored_deps.sh` (version, archive checksum `f2959b88...`, the three per-ABI
checksums), `app/THIRD_PARTY_PROVENANCE.md`, `research/requirements.txt` and the header of the
vendored `Speaker.kt` moved; the archive's sha256 equals the digest GitHub publishes (updated
2026-12-09), and the same query for the 2.0.1 asset returned the digest already pinned, which is
the control. The three ABIs are 16 KB-aligned (`0x4000`), each about 2.3 MB larger (arm64
26,528,000 bytes; the signed arm64 slice is 92,181,692 bytes now), no telemetry strings, the
statically linked onnxruntime is still 1.28.2, and the only `espeak-ng` text left is a warning
that it "is no longer used" (my first `grep -i espeak` also matched `OfflineSpeaker...`: the
letters run together there).

**Upstream between the tags** (208 commits, read from a blobless clone): the Kotlin API files
`Speaker.kt`, `SpeakerEmbeddingExtractorConfig.kt` and `OnlineStream.kt` are byte-identical to
2.0.1's. What moved in the native code this app calls: `jni/speaker-embedding-extractor.cc` now
validates the model path (also through the `AssetManager`) before loading and turns a failed
construction into a Java `RuntimeException` instead of returning a null pointer (the vendored
`require(ptr != 0L)` is then dead code, and neither call site catches either exception, so the
behaviour for the app is "throws" before and after); `session.cc` gained provider options and
`GetProbeSessionOptions()` (one thread, same as before) and `CapNumThreads`, none of which a
one-thread CPU session reaches; **kaldi-native-fbank moved 1.22.4 -> 1.23.3** and `features.cc`
gained a NeMo buffered mode. That jump touches the files `web/js/pipeline/fbank.js` is a port of
(mel-computations, feature-window, rfft, online-feature) and **was not read line by line**.

**Checked by output instead:** 96 embeddings (1 s and 2 s windows over the two accuracy fixtures)
through the 2.0.1 and 2.0.4 Python wheels, Linux x86_64: **byte-identical**; the web parity
fixture regenerated under 2.0.4 is byte-for-byte the committed file; harness 65 of 65 and web
86 of 86; on the emulator (API 36, x86_64) with the new libraries, Compose 1.13 and Kotlin 2.5.0
together: **46 of 46 instrumented tests**, the accuracy and share-error ones among them, and
`assembleRelease` plus `drive_release.sh --abi x86_64`: fourteen screenshots, no crash.

**Not verified:** the Pixel (arm64, where NEON paths differ from the x86_64 ones all of the above
ran on), armeabi-v7a, a session with real voices. Per §61.2's recipe the five pipeline tests of a
debug build beside the owner's app (`side_by_side.init.gradle`) are the check that counts; it
needs the owner's wireless debugging. This tree is unpublished: 0.1.5 carries 2.0.1.

## 73. Pages-only deploys no longer read the local APKs (2026-12-10)

The first pages-only deploy of §70 (onnxruntime-web 1.31.1) went out with the landing page saying
88 MB and 243 MB for the downloads: `build.sh` took the sizes from the local release build, which
was already 0.1.6, while `/download/` (kept by `KEEP_DOWNLOAD=1`) holds 0.1.5 at 89,738,030 and
248,106,258 bytes, i.e. 86 and 237 MB. Found by comparing the page to `curl -sI`, not by any check;
a second deploy corrected it the same day. The first deploy had also needed the local
`output-metadata.json` rewritten to 0.1.5 to get past the stale-APK guard, which is the same defect
seen from the other side.

`build.sh` with `KEEP_DOWNLOAD=1` now ignores the local APKs altogether (no existence check, no
metadata check, no copy, no `SHA256SUMS`) and requires `APK_BUILD_DATE`, `APK_ARM64_BYTES` and
`APK_UNIVERSAL_BYTES`, failing without them; the MB figures come from those bytes. Without
`KEEP_DOWNLOAD` nothing changed. Still no check that the given bytes match the server: they are
read by hand from the `content-length` headers.


## 74. CI back on GitHub's runner (2026-12-17)

`build` moved from the self-hosted `ci-eu` (§53) to `ubuntu-latest`, the same machine the
`instrumented` job always used, because the repo is to become public some day and a self-hosted
runner must not run a public repo's pull requests (ci-server's README says so, and CLAUDE.md
named it a precondition of the visibility decision). The job is now `checkout`, `setup-java` 25,
the Android SDK steps, the vendored-deps fetch, `lintDebug`, `testDebugUnitTest`, `assembleDebug`:
no container, no digest, no `bzip2` install, no `safe.directory`, no workspace cleanup (§55 was
about a persistent host; a GitHub runner is fresh every run). What this costs: the job took 7 min
on GitHub's runner against 3 min 19 s on `ci-eu` (§53). What it keeps: an empty Gradle home on every
run, which is what exposes a hole in `gradle/verification-metadata.xml` (§36). A Gradle bump
touches the wrapper and its checksum only.

**Not done here:** the runner's registration and the machine itself are `~/files/work/ci-server`'s
(deregister it for this repo there; until then it idles). The repo stays private; this is only a
precondition. Whether the first run on the new job is green is recorded below once it has run.

## 75. Making the repo ready to go public (2026-12-17)

An audit of the tree and of all 141 commits (every added line, 6.8 MB of diff) found no keys,
tokens, passwords or keystores, no third-party e-mail addresses, no device serials or pairing
codes, and nothing embarrassing in commit messages; the only large blobs are three AMI-derived WAV
fixtures (CC BY 4.0, attributed) and the MIT-licensed Silero model. What changed: `README.md`
written (the repo had none); `site/site.env` untracked and gitignored, because it names the VPS
(`site/site.env.example` is the template; `build.sh` and `tools/render_social_card.py` fall back to
it, `deploy.sh` refuses without the real file); the four simulated-persona UX reports under
`web/reports/` untracked and gitignored (they stay on disk; `build.sh` already refused to publish
them, §44); a committed `.pyc` untracked; the merged remote branch `deps-gradle-9.9.3-bom-2026.12`
deleted. **History is not rewritten:** it still contains the VPS address (also in DNS), the
reports, and the author address `mail@konradvoelkel.com`; none of it is secret. **Still open
before the visibility switch:** the
runner `ci-eu` deregistered for this repo in `ci-server`, and a look at the GitHub-side settings
(issues, Actions secrets, branch rules).

## 76. Patch round: AGP 9.5.3, Gradle 9.9.4, core-ktx 1.20.0, lifecycle 2.11.1, Actions (2026-12-17)

Looked up on 2026-12-17 against Maven Central, Google Maven and the GitHub releases: AGP 9.5.1 ->
9.5.3 (9.6.0-rc01 is a release candidate and stays out), Gradle 9.9.3 -> 9.9.4, core-ktx 1.19.1 ->
1.20.0, lifecycle 2.11.0 -> 2.11.1; Kotlin, Compose BOM, coroutines, activity, onnxruntime-android,
onnxruntime-web, sherpa-onnx, Paparazzi and the VAD library were already current. The Gradle
wrapper checksum `b2e94884...` is the one `downloads.gradle.org` publishes (`services.gradle.org`
only redirects, and `curl` without `-L` prints an HTML page) and equals the hash of the downloaded
zip; the wrapper jar is byte-identical to 9.9.3's. Of the workflow's Actions only `checkout` (v5 ->
v7.0.1, `3d3c42e5...`) and `setup-java` (v5 -> v6.3.0, `d1374f8a...`) had a newer release;
`setup-android` v4 and `android-emulator-runner` v2 already pointed at the SHAs of their newest
tags (v4.0.4, v2.38.0), so only the comments changed.

Checksums regenerated by §36's ritual from an empty Gradle home with all six tasks, the emulator
up: 492 components before and after, 65 versions swapped (AGP's 43 artifacts, lifecycle's 20, core's
2) and **0 checksums changed for an unchanged version**; the strict pass from a second empty home
with `--rerun-tasks`: green, 141 tasks. On the emulator: all 46 instrumented tests green in the
regeneration run, and `drive_release.sh --abi x86_64` **passed three times out of four**; the one
failure (the app's process had vanished after the ring/list toggle, no crash in the script's
logcat check) came first, directly after the long Gradle runs, and did not repeat in three reruns
with logcat captured (the one fatal signal in those logs is the emulator's own Bluetooth process).
Cause unknown, so it is a watch item, not a finding. No code change. Not on a phone.

## 77. The speaker model's licence is settled (2026-12-17)

The one item STATUS.md listed as gating any distribution -- the ERes2Net checkpoint's own terms on
ModelScope, which could differ from the repository's Apache-2.0 -- is closed. ModelScope's metadata
for `iic/speech_eres2net_sv_en_voxceleb_16k`, the checkpoint behind the shipped
`3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx`, says Apache License 2.0, and the owner pointed
at modelscope/3D-Speaker issue #268, where a maintainer confirms Apache-2.0 for the weights, ONNX
conversion, public and commercial use and runtime download, on condition of the licence text and an
attribution line in the app's licence section. Two limits, stated so nobody over-reads it: the
issue is about the zh-cn sibling, so for our checkpoint the metadata is the evidence, and the
answer is a maintainer's comment on GitHub, not a signed statement. The VoxCeleb training data's
own terms are a separate question this section does not settle; model weights are not normally
bound by them, but nobody here is a lawyer. `app/src/main/assets/open_source_notices.txt` already
lists the model under "components under the Apache License, version 2.0" with the copyright line
and source, and carries the full licence text, which is what the maintainer asks for; no change
was needed there.

## 78. Linters in every language, more checks in CI, a faster CI (2026-12-17)

**What was linted before:** Android Lint only (Kotlin and XML resources, warnings as errors, at
zero). Python, JavaScript, shell and the workflow had no linter, and CI ran neither the browser
app's tests, nor the harness's 65 tests, nor the palette checks. An ad-hoc survey found: ruff
(pyflakes rules) 10 real findings in 65 files (unused imports, f-strings without placeholders, two
unused variables), ShellCheck 16 (five of them `grep -q` at the end of a pipe under `pipefail`,
which can fail by SIGPIPE race), ESLint 2 in 32 files (a `let` that is never reassigned, an unused
import), actionlint none, ktlint 1,508 formatting remarks of which 3 matter (a wildcard import, an
unused import, missing final newlines). All fixed; `ExampleUnitTest.kt` (Android Studio's
`2 + 2` template, the wildcard import's home) deleted.

**What runs now** (all pinned; downloaded binaries checked against their SHA-256): ruff with only
`F` and `E9` (`ruff.toml`), ShellCheck at warning level, ESLint 9 with core rules only
(`tools/eslint.config.mjs`, nothing added to `package.json`; it cannot live in `web/`, where `no_network.test.mjs` would flag the API names it lists), actionlint, ktlint 2.0.0 with all
formatting rules off (`.editorconfig`: unused and wildcard imports, trailing spaces, final newline
and a few more; the vendored sherpa-onnx sources excluded). Formatting is not enforced on purpose:
it would touch ~1,500 places. Separate job `portable-tests`: `npm test` in `web/`, the research
harness's pytest, `speaker_palette.py` and `brand_palette.py --check` (not `render_social_card.py --check`: it re-renders PNGs with the machine's fonts). The harness's speaker model is gitignored, so the job downloads it with the pinned checksum; a fresh clone showed two tests failing without it.

**Speed.** Measured on run 50030049355: `instrumented` 11 min (SDK and emulator boot 1.4 min,
Gradle start and dependency resolution 1.6, `compileDebugKotlin` 2.2, the 46 tests 3.2),
`build` 8 min (lint 4.8, unit tests 1, `assembleDebug` 2). Changes: docs-only pushes start nothing
(`paths-ignore`); `build` runs its three tasks in one Gradle invocation with `--continue`;
`gradle/actions/setup-gradle` caches dependencies and build outputs (main writes, pull requests
read); `org.gradle.parallel` and `org.gradle.caching` in `gradle.properties`. **Cost of the caches:**
§36's reason for building from an empty Gradle home was that a warm cache hides a missing parent POM
in the verification metadata. `cold-verify.yml` restores that guarantee weekly (and on demand) with
the CI's tasks plus the test-APK and the unsigned release build, no caches. **Not done:** an AVD
snapshot cache for the emulator (saves under a minute; snapshots trade speed for flakiness, and
`drive_release.sh` already lost a process once unexplained, §76), and sharding the instrumented
suite (compile and boot would be paid twice for 3 minutes of tests). A public repo also gets larger
GitHub runners, which may help the Kotlin compile on its own.

Whether the new workflow is green and what it saves is recorded below once it has run.

## 79. The tree goes public as 0.1.7 (2026-12-17)

The repository was made public after §75's audit, §77's licence settlement and §78's CI. The tag
`v0.1.7` marks that source state; **no APK has been published at 0.1.7 yet**, `/download/` still
serves 0.1.5. `versionCode` moved 8 -> 9 and `versionName` 0.1.6 -> 0.1.7 in the same commit,
because a `v*` tag makes `verifyVersionCodeBumped` demand a higher code for every release build
after it, and 0.1.6 (code 8) was never built for users. Consequence to remember: the in-app licence
list and the sherpa-onnx 2.0.4 / ORT changes in the tree reach users with the next published build,
which now carries 0.1.7, and its deploy command still needs `DOWNLOAD_VERSION=0.1.5 KEEP_DOWNLOAD=1`
and the three `APK_*` variables until then (§73). The history was not rewritten (still contains the
VPS address, the removed UX reports and the author address, §75).

## 80. 0.1.8 published (2026-12-17)

The first build published after the repository went public. **Why 0.1.8 and not 0.1.7:** the tag
`v0.1.7` (§79) sits on a commit with versionCode 9, and `verifyVersionCodeBumped` refuses a
release build whose code is not above the last `v*` tag's, so the next build had to be 10; a tag
that names a source state and not bytes costs a version number. `versionName` follows the code
(0.1.8); `v0.1.8` tags the commit that was built.

**Content since 0.1.5** (all in the tree before, §61 onwards): sherpa-onnx 2.0.4 (§72), Kotlin
2.5.0 (§71), AGP 9.5.3 and Gradle 9.9.4 (§76), core-ktx 1.20.0, lifecycle 2.11.1, the model's
re-uploaded header (§64), the in-app licence list naming the telemetry SDK (§61.5), and §78's
lint-driven clean-ups. **Checks run:** lint, unit tests, the 46 instrumented tests (CI, emulator),
the signed x86_64 release build driven through every screen on the emulator (`drive_release.sh`,
14 screenshots, no crash). Signature: CN=Konrad Voelkel, the same certificate as before
(SHA-256 442aefdb...0654a). **Not done, by decision of the owner** (he tests right after a
release and problems are fixed afterwards): the arm64 slice on the Pixel, and with it the §61.2
comparison of embeddings before and after sherpa 2.0.4 on a phone. `/download/` serves arm64
(92,181,880 bytes, sha256 78a740e6...e858c) and universal (254,590,140 bytes, 274bcc35...43831),
checksums verified live by downloading the arm64 file; the 0.1.5 files are gone from the server
(`deploy.sh` deletes what is not in the build), and `v0.1.5` stays as the tag. armeabi-v7a and
x86_64 are built but not published.
