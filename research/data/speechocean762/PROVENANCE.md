# speechocean762 — provenance

Recorded 2026-09-10, in response to the owner's field report that the app could not tell their
ten-year-old twins apart.

## Source

[speechocean762](https://www.openslr.org/101/) (SLR101), Speech Ocean / Xiaomi.
Citation: J. Zhang et al., "speechocean762: An Open-Source Non-native English Speech Corpus For
Pronunciation Assessment," *Interspeech*, 2021.

```
https://www.openslr.org/resources/101/speechocean762.tar.gz   (520,810,923 bytes)
```

## License

**CC BY 4.0**, per the openslr resource page. Attribution required; commercial use permitted, which
matters for §9's public-distribution goal even though this corpus is only ever used for evaluation.

## Why this corpus, when it is not a meeting corpus at all

It is the control group the field report needed. 250 speakers read English sentences under one
recording setup, **ages 6 to 43**, with age and gender per speaker and 20 utterances each — so
children and adults are directly comparable without recording conditions confounding the answer.
The band that matters here is ages 9–11: 38 speakers, 21 male and 17 female.

The question was whether the app failed because *twins* are unusually similar or because
*children* are outside what an adult-trained embedding model can separate. **None of these speakers
are twins**, which is exactly what makes them the right test: if unrelated same-age children
separate as cleanly as unrelated adults, the field report is about twins; if they do not, it is
about children. `research/results/child_voice_separability.md` has the answer.

## What is used, and what is deliberately not

Used: `spk2age`, `spk2gender`, `utt2spk` and the per-speaker WAV files (16 kHz mono, ~2–6 s each,
matching the segment lengths the app's own pipeline produces).

Not used: the pronunciation scores that are the corpus's actual purpose, and the transcripts. This
project is not assessing pronunciation; it is measuring how far apart two voices sit in embedding
space.

Two caveats that must accompany any number from this corpus: the speakers are **non-native**
English readers (Mandarin L1), and this is **read speech**, not conversation. Neither undermines a
*relative* comparison between its own children and its own adults, which is all it is used for.

## Not committed to git

`raw/` (the tarball and its extracted contents) and the embedding caches under
`data/cache/speechocean762_embeddings/`. `raw/` is a symlink to
`/media/konrad/xtraspace/laberampel-research-data/speechocean762/` on the owner's machine.
Re-obtain with the URL above; this file and the analysis script are what make that reproducible.
