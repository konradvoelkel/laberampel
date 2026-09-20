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
| 1 Capture backbone | foreground service, ring buffer, Silero VAD (JitPack `android-vad` 2.0.6; upgrading is unblocked but needs a VAD-parity re-check) | `AudioCaptureService` |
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
| Model licensing | Silero MIT, sherpa-onnx Apache-2.0, ERes2Net repo Apache-2.0; **the checkpoint's own model-card terms on ModelScope have not been read** (§31.1) |
| Platform tightening of background mic | `targetSdk` 36; re-test the foreground-service path on each bump |
| Device fragmentation | Only one physical device so far |

## 8. Dependencies

`gradle/libs.versions.toml` is the source of truth. Load-bearing pins: `onnxruntime-android`
1.28.0 (§13), `android-vad:silero` 2.0.6 (JitPack), `security-crypto` 1.1.0 (deprecated upstream,
still sound), `Dhaval2404:ColorPicker` 2.3 (JitPack, last released 2021; plan B is a hand-rolled
palette grid). Vendored, not in git: the ERes2Net model and `libsherpa-onnx-jni.so` v1.13.7, fetched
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
7. **Views, not Compose** (2026-09-04): keeps Espresso and Paparazzi; revisit explicitly if ever.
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
`evenOdd` holes; the tail is a V-notch in the outline (§21). `HOW-TO-ANDROID-ONNX.md` (owner-
provided) is general Android/ONNX guidance.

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
- Owner side: host the policy at `https://laberampel.konradvoelkel.de/privacy` (Play requires it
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
group is disabled meanwhile). The control is `RotaryKnobView`, the codebase's one hand-drawn View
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
   so); no Gradle dependency-verification metadata yet.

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
- NLnet / NGI Zero (EU, privacy and trust technology, small grants €5-50 k) is the second fit.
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
