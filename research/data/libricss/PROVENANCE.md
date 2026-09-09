# LibriCSS subset — provenance

Recorded 2026-09-09. Reproduce this exact pull with
`PYTHONPATH=src .venv/bin/python research/scripts/fetch_libricss.py`.

## Source

LibriCSS. Citation: Z. Chen et al., "Continuous Speech Separation: Dataset and Analysis,"
*ICASSP*, 2020. LibriSpeech utterances (Panayotov et al., 2015) arranged into 10-minute
eight-speaker "meetings" at six controlled overlap ratios, played through loudspeakers positioned
around a real conference room and re-recorded on a seven-channel microphone array on the table.

Fetched from the Hugging Face mirror
[`uglyducking/libri_css`](https://huggingface.co/datasets/uglyducking/libri_css), which hosts the
authors' `for_release.zip` (6.0 GB, 1265 members) as a single file. The authors' own distribution
is a Google Drive folder, which is not fetchable from a script without a browser flow — see
"Mirror caveat" below.

## License

LibriCSS is derived from **LibriSpeech, CC BY 4.0**; the mirror's dataset card states
`apache-2.0`. Either way attribution is required and use here (evaluation, no redistribution) is
permitted. As with the other corpora, nothing derived from it is committed to this repository.

## Consent

LibriSpeech is read public-domain text recorded by LibriVox volunteers who published their
recordings; LibriCSS added no new human recordings — the "speakers" in these sessions are
loudspeakers. This is the one corpus in this project with essentially no consent question
attached, which is part of why it is here.

## What was pulled, and why this subset

Eight of the 60 sessions, spanning all six overlap conditions, with a second session in the two
that bracket a normal conversation:

| Session | Overlap condition | Speakers | Duration | Speech (incl. overlap) |
|---|---|---|---|---|
| 0S_session0 | 0 %, short silences | 8 | 10.1 min | 7.4 min |
| 0S_session1 | 0 %, short silences | 8 | 10.1 min | 7.4 min |
| 0L_session0 | 0 %, long silences | 8 | 10.1 min | 7.4 min |
| OV10_session0 | 10 % | 8 | 10.1 min | 10.3 min |
| OV20_session0 | 20 % | 8 | 10.1 min | 11.0 min |
| OV20_session1 | 20 % | 8 | 10.0 min | 10.9 min |
| OV30_session0 | 30 % | 8 | 10.1 min | 11.6 min |
| OV40_session0 | 40 % | 8 | 10.1 min | 12.4 min |

1.3 hours in total. **Why this corpus: it is `DEVELOPMENT_PLAN.md` §29.4 W0.3's replay experiment,
already performed by someone else, at a scale nobody here would attempt.** W0.3 asks for public
corpus audio replayed through a loudspeaker into a normal room and re-recorded with the phone on
the table, so that the labels stay exact while the acoustics become the product's. LibriCSS is
exactly that construction — and because the timeline was authored before it was played, the
ground truth survives the acoustic round trip by definition. It also varies overlap, the one
parameter §29.4 W1.2 predicts matters most once five people are in a room, from 0 % to 40 %.

Only 470 MB crossed the network for those eight sessions, out of a 6.0 GB archive: the fetcher
reads the remote zip over HTTP range requests (`dataset_fetch.open_remote_zip`) and extracts only
the two members it needs per session.

Audio: `record/raw_recording.wav`, the 7-channel far-field recording. **Channel 0 only**, for the
same reason as AISHELL-4 — a phone has one microphone.

Labels: `transcription/meeting_info.txt` (TSV: start, end, speaker, utterance id, transcription),
converted to RTTM.

## The alignment check, and why it is not decoration

Everything scored on this corpus rests on the assumption that the published utterance boundaries
sit on the same timeline as the recording. The fetcher verifies rather than assumes it: it
cross-correlates a frame-energy speech proxy against the reference mask over ±5 s and refuses to
write the index if the best offset exceeds 0.25 s. Measured offsets on this pull were **−0.06 s to
−0.12 s** across the eight sessions — consistent, tiny, and well inside the tolerance. A test
(`tests/test_corpus_labels.py`) confirms the check actually detects a deliberately shifted label
set, so a pass means something.

## Caveats that must accompany any number from this corpus

1. **These are not conversations.** Nobody interrupts a loudspeaker, nobody adapts to anyone,
   turn-taking is scripted, and "overlap" is a dialled-in ratio rather than an argument. Read
   LibriCSS as an *acoustic* test — far-field, reverberant, a device on a table — not a
   behavioural one. ICSI and AISHELL-4 are where real conversational dynamics live.
2. **Eight speakers per session**, which is the app's `MAX_SPEAKER_COUNT`/`HARD_MAX` boundary
   rather than the 4–6 the product targets. That makes it a stress case, not a typical one.
3. **Read speech**, from audiobooks: no filler words, no false starts, longer fluent utterances
   than a real meeting produces.

## Mirror caveat, stated honestly

This is a third-party mirror, not the authors' own host, so the usual "same bytes as the
publisher" guarantee does not strictly hold. What *is* verified: the archive's internal structure
matches the authors' documented layout (`redme.txt` included, six conditions × ten sessions,
`clean/`, `record/`, `transcription/` per session), the session directory names encode the
published overlap ratios, and — the strongest evidence — the labels align with the audio to within
0.12 s, which a corrupted or substituted recording would not do. `SHA256SUMS.txt` records what was
actually downloaded, so any future re-fetch that differs will be caught.

## Exact files and checksums

`SHA256SUMS.txt`, covering the eight `raw_recording.wav` extracts and their `meeting_info.txt`
labels. Source:

```
https://huggingface.co/datasets/uglyducking/libri_css/resolve/main/for_release.zip
  → for_release/<condition>/overlap_ratio_..._session<N>_actual.../record/raw_recording.wav
  → for_release/<condition>/overlap_ratio_..._session<N>_actual.../transcription/meeting_info.txt
```

## Not committed to git

`raw/` (1.0 GB), `audio/` (the derived mono WAVs), `rttm/` and `index.json`. `raw/` and `audio/`
are symlinks to `/media/konrad/xtraspace/laberampel-research-data/libricss/` on the owner's
machine.
