# AISHELL-4 test subset — provenance

Recorded 2026-09-09. Reproduce this exact pull with
`PYTHONPATH=src .venv/bin/python research/scripts/fetch_aishell4.py`.

## Source

[AISHELL-4](https://www.openslr.org/111/) (SLR111), Beijing Shell Shell Technology Co., Ltd.
Citation: Y. Fu et al., "AISHELL-4: An Open Source Dataset for Speech Enhancement, Separation,
Recognition and Speaker Diarization in Conference Scenario," *Interspeech*, 2021.

Fetched from the Hugging Face mirror
[`AISHELL/AISHELL-4`](https://huggingface.co/datasets/AISHELL/AISHELL-4) rather than the openslr
tarballs, because the mirror exposes each session as an individual file: a 1.5 GB six-session
subset is possible there, where openslr only offers a 5.2 GB `test.tar.gz`.

## License

**CC BY-SA 4.0**, as stated on the openslr resource page. (The Hugging Face mirror's card says
`apache-2.0`; where the two disagree this project follows the more restrictive statement from the
corpus's own distribution page.) Share-alike is why **nothing derived from this corpus is
committed to this repository** — not the RTTM labels, not the converted audio. Only this file and
`SHA256SUMS.txt` are tracked, which is the same treatment `data/ami/` already gets for size
reasons.

## Consent

Recorded by the corpus provider under its own process; participants are the provider's, not this
project's. As with AMI, this says nothing about this project's own obligations if it ever records
its own sessions (`DEVELOPMENT_PLAN.md` §3.2, §7).

## What was pulled, and why this subset

Six of the 20 test sessions — two per room size, spanning 5, 6 and 7 speakers:

| Session | Room | Speakers | Duration |
|---|---|---|---|
| S_R003S01C01 | small | 5 | 37.0 min |
| S_R004S02C01 | small | 5 | 38.7 min |
| M_R003S02C01 | medium | 6 | 38.7 min |
| M_R003S04C01 | medium | 6 | 37.6 min |
| L_R004S01C01 | large | 7 | 36.6 min |
| L_R004S03C01 | large | 7 | 37.1 min |

3.8 hours in total. Why this corpus at all: it is the closest public data to what Laberampel
actually is — a microphone lying on a meeting table with 5–7 people around it, in ordinary rooms
of three sizes, with real overlap, real turn-taking and real room noise. Every accuracy number
this project had published before 2026-09-09 came from AMI, whose far-field condition is a
*ceiling-mounted* array in a purpose-built instrumented room, and whose scenario meetings always
have exactly four participants (`DEVELOPMENT_PLAN.md` §29.7 explicitly flagged that the AMI array
may be the wrong proxy for a phone on a table).

Ground truth ships with the corpus as RTTM (`test/TextGrid/<session>.rttm`), so no conversion was
needed; the fetcher only checks that the speaker count matches what the selection expects, which
would catch an upstream file changing under us.

Audio: the corpus records 8 channels from a circular array on the table. **Only channel 0 is
kept**, resampled to nothing (it is already 16 kHz) and written as mono 16-bit PCM — the app's own
capture format. Mixing the channels would be a crude beamformer and would flatter the far-field
condition this data exists to measure honestly.

## Caveat that must accompany any number from this corpus

**AISHELL-4 is Mandarin.** Speaker embeddings and the clustering over them are close to
language-independent for a share-of-talk-time metric, but `nemo_en_titanet_small.onnx` was trained
on English, so a gap on this corpus may be a language-transfer effect rather than a far-field
effect. Treat a Mandarin-versus-English difference as a real possibility, not a ruled-out one —
LibriCSS (English, also far-field) exists in this repo partly to separate those two explanations.

## Exact files and checksums

`SHA256SUMS.txt`, covering the six `.flac` sources and their `.rttm` labels as downloaded. Source
URL pattern:

```
https://huggingface.co/datasets/AISHELL/AISHELL-4/resolve/main/test/wav/<session>.flac
https://huggingface.co/datasets/AISHELL/AISHELL-4/resolve/main/test/TextGrid/<session>.rttm
```

## Not committed to git

`raw/` (1.5 GB of FLAC), `audio/` (the derived mono WAVs), `rttm/` and `index.json`. `raw/` and
`audio/` are symlinks to `/media/konrad/xtraspace/laberampel-research-data/aishell4/` on the
owner's machine, to keep the primary disk free; re-running the fetch script on any machine
recreates all of it from the URLs above.
