# Laberampel: what outside funding should pay for

_Written 2026-09-21 for later use in applications (NLnet / NGI Zero, Prototype Fund, foundations)
and for deciding what a funded student or the owner's own funded hours would do. Context:
`DEVELOPMENT_PLAN.md` §33 (evaluation), §35 (what exists), §33.6 (funders, checked on their own
pages 2026-09-20). Costs are estimates for planning, not quotes._

## 1. Starting point

The software is close to done for what it claims. Two apps share one on-device pipeline (Android
and browser), the privacy guarantee is enforced by build and by test, and the accuracy picture is
measured on four public corpora. What is *not* done is everything that would let anyone other
than the owner trust it and adopt it:

- **Evidence on children.** No corpus on disk contains a child under nine, none has children at
  table-microphone distance, and the adult/child classifier calls young women "child" almost half
  the time (§30.10, §35.1). The family and Kita products are aimed exactly at this gap.
- **Evidence that the display changes anything.** One RCT exists for tutors (Demszky et al. 2024);
  none for families or Kita circles.
- **The paper an institution needs** before it may use a microphone-based tool: data-protection
  impact assessment, staff co-determination, parental information, training material.
- **Distribution that matches the privacy claim**: reproducible builds, F-Droid, the browser app
  proven on real laptops and phones.

Funding should buy those four things. It should not buy more diarization tuning (§29.2 measured
that the clustering policy is not the bottleneck), multi-device tracking (§18), or a native iOS
app (the browser app covers it).

## 2. The proposals

### P1. An open children's far-field speech corpus

**Problem.** Every child-related claim in the app rests on speechocean762: read English sentences,
ages six and up, close microphone. The app's target is German-speaking 3-to-6-year-olds around a
table. Nobody has such data in the open; LENA's is closed.

**Work.** A consented, ethics-reviewed collection in two or three Kitas during Morgenkreis and
free play: phone on the table plus one close reference microphone per child for ground truth,
parental consent per child covering release, a Kita agreement, a DPIA for the collection itself.
Target about 20 hours of audio, 40-60 children, ages three to six, annotated with speaker turns.
Released under CC BY 4.0 like speechocean762 **or**, if consent for open release proves hard to
get, gated through a university repository with a data-use agreement; decide with the ethics
board, not alone.

**Why it comes first.** It unblocks P2 and P3, it is the only way to state an honest accuracy
number for the product's own target group, and it is infrastructure other projects can use, which
is what NLnet and the Prototype Fund say they fund. It also requires revisiting decision 9 (no
consented group recordings): that decision was about the owner recording friends for a hobby
project; a funded, reviewed collection is a different question and should be re-decided as such.

**Who.** A student in linguistics, speech science or early education (collection, consent,
annotation) with a data-protection advisor; the owner for the recording setup and the alignment
tooling, which exists (`research/scripts/align_replay_recording.py`).

**Effort and cost.** Student 300-400 h; owner 60 h; ethics/DPO advice €1-2k; microphones and
recorders €500-800; Kita and family thank-yous €1-2k. **About €10-14k** plus owner time.

**Deliverable.** The corpus with `PROVENANCE.md` and checksums in the harness's existing index
format; a results file with the app's share error on it, the first number for this age group.

### P2. A child-aware embedding model

**Problem.** The shipped ERes2Net is adult-trained; two unrelated ten-year-olds merge three times
as often as adults, and younger children are unmeasured (§30.10). The classifier's weakness on
young women is the same root cause (§35.1).

**Work.** Fine-tune ERes2Net, or distil a smaller model, on P1 plus speechocean762 plus the adult
corpora, targeting child-child separability and the adult/child boundary; add a pitch feature to
the classifier. Everything is measurable with the existing harness (`compare_embedding_models.py`,
`measure_child_voice_separability.py`, `train_adult_child_classifier.py`). Ship only if it wins on
the adult corpora too; profiles are purged on model change by design (§30.9).

**Who.** A CS master's thesis supervised by the owner, or the owner's own funded hours.

**Effort and cost.** 300-500 h; GPU time €300-1000 (or a university cluster). **Under €2k** cash.

**Deliverable.** A model checkpoint with provenance and licence recorded, the measurement, and
the app and browser app switched to it behind the `MODEL_ID` guard.

### P3. Does the display change behaviour? A small field study

**Problem.** The product's premise is that seeing the balance changes it. The only evidence is a
tutoring RCT. For a Kita to adopt the tool, and for any foundation to fund it, this is the
question they will ask.

**Work.** Twenty families (or eight Kita groups), two weeks with the display visible and two
weeks with the app measuring but showing nothing, counterbalanced; outcome is turn balance and
share balance computed on the device and reported by the participant from the summary screen
(nothing leaves the device; the study collects the numbers the participant reads off, not audio).
Pre-registered. A university partner for the ethics vote and the analysis.

**Who.** A psychology or education student; a university chair as partner; the owner adds a
"study mode" that hides the live display but keeps the summary (a day's work).

**Effort and cost.** Student 300 h; participant thank-yous €50 × 20 = €1k; owner 40 h.
**About €7-9k.**

**Deliverable.** A short paper or preprint and the one sentence every Kita pitch needs.

### P4. The institutional paper kit

**Problem.** A Kita or school cannot use the app without documents nobody has written: a DPIA
template for the level-only and adults-vs-children modes, a template Dienstvereinbarung for §87(1)
Nr. 6 BetrVG (and the MAVO equivalent for church Träger), an Elternbrief, a one-page "For the
room" poster, and a half-day Fortbildung "Gesprächskultur mit Kindern" with the app as the
take-home tool (§33.5).

**Work.** A written legal opinion on the three modes under the GDPR and the Landes-Kita laws of
two or three Länder; the templates; the training material; pilot the Fortbildung in one Kita.

**Who.** A lawyer for the opinion (an afternoon to a day); the owner or a pedagogue for the
training material; a Fachberatung of one Träger as the pilot partner.

**Effort and cost.** Legal €2-4k; writing 80-120 h; pilot travel €300. **About €4-7k.**

**Deliverable.** `docs/institutional/` in the repo, German and English, CC BY; one pilot
Fortbildung delivered and its feedback recorded. This is the entire product for the paid
Kita edition; everything else is already built.

### P5. Wait time and interruptions

**Problem.** The adults-vs-children mode shows share and turns. The best-evidenced metric in
classroom-talk research, Rowe's wait time (the pause after an adult stops before a child starts),
is missing, and it needs only the VAD and the classifier that exist. Interruption counts need
overlap detection, which needs a segmentation model (§30.6 rejected it for share error; it is a
different feature here).

**Work.** Wait time: a few weeks. Interruptions: evaluate pyannote-style segmentation on-device
for overlap only, ship if the cost is acceptable, otherwise document why not.

**Who.** The owner, or a strong CS student.

**Effort and cost.** 80-160 h. No cash.

**Deliverable.** Both apps show mean wait time; the rationale page gains the section it already
promises.

### P6. Distribution that matches the privacy claim

**Problem.** The privacy claim is strongest when anyone can rebuild the app and get the same
bytes. Today the native library is a prebuilt binary from sherpa-onnx's release, F-Droid would not
accept it, and the browser app's service worker and iOS behaviour are unverified (§35.3).

**Work.** Build `libsherpa-onnx-jni.so` from source reproducibly; an F-Droid metadata recipe;
reproducible-build check for the APK; the browser app tested on real laptops, iPhones and iPads
with a written test protocol; the store screenshots retaken; a signed release on laberampel.de.

**Who.** The owner or a CS student comfortable with NDK builds.

**Effort and cost.** 100-150 h; test devices borrowed. No cash beyond that.

**Deliverable.** F-Droid listing, a reproducible-build statement on the website, a browser
compatibility table.

## 3. Packages

| funder | size | package | rationale |
|---|---|---|---|
| **NLnet / NGI Zero** | €5-50k, milestone-paid, no entity, no hours tracking, rolling calls | **P1 + P4**, P6 as a stretch | Infrastructure (an open corpus) plus the documents that make a privacy-preserving tool adoptable; pays on deliverables, so a student can be paid from it (check the grant agreement's subcontracting terms) |
| **Prototype Fund, Innovation track, as a team** | up to €95k, 1 Jun-30 Nov 2027, GbR of 2-4 | **P1 + P2 + P3**, P5 by the owner | A coherent six-month story for Demo Day: the only open children's far-field corpus, a model trained on it, and the first evidence that a talk meter changes a Kita circle. The student must be a GbR member; subcontracting is not permitted |
| **Prototype Fund, solo** | up to €47.5k | P2 + P5 + P6 | Only if the owner wants Laberampel to be the main job for six months; otherwise the hours come out of the startup |
| **Education foundation (DKJS, Bosch, Mercator)** | programme, not app | **P3 + P4** with a university and a Träger | They fund programmes and evidence, not software; the app is the instrument |
| **No funding** | owner's evenings | P5, then P6 | The two items that need no cash and no partner |

## 4. What each package needs from the owner before applying

- **Decision 9 revisited** for P1 (a funded, ethics-reviewed collection is a different question
  from the hobby recording it declined).
- **The repository public** under the licence chosen in §34.10 (AGPL-3.0 plus a word mark is the
  recommendation; every funder above requires a FOSS licence).
- **The model-card licence check** on the ERes2Net checkpoint (§31.1 item 2), since P2 builds on
  it and every funder asks about third-party terms.
- **A university contact** for P1 and P3 (ethics vote, student supply, credibility).
- **One Träger or Fachberatung** willing to host P1's collection and P4's pilot Fortbildung.

## 5. What not to fund

Clustering or threshold work (§29.2, §30.9), multi-microphone positional tracking (§18), a native
iOS app, whole-session re-clustering below eight speakers (§30.9), cloud anything.
