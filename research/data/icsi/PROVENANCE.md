# ICSI Meeting Corpus subset — provenance

Recorded 2026-09-09. Reproduce this exact pull with
`PYTHONPATH=src .venv/bin/python research/scripts/fetch_icsi.py`.

## Source

[The ICSI Meeting Corpus](https://groups.inf.ed.ac.uk/ami/icsi/), hosted by the same University of
Edinburgh group that hosts AMI. Citation: A. Janin et al., "The ICSI Meeting Corpus," *ICASSP*,
2003.

## License

**CC BY 4.0** — signals and annotations alike
([groups.inf.ed.ac.uk/ami/icsi/license.shtml](https://groups.inf.ed.ac.uk/ami/icsi/license.shtml)),
the same terms as AMI, so the same reasoning in `data/ami/PROVENANCE.md` applies: commercial use
with attribution is permitted, which fits this project's public-distribution goal
(`DEVELOPMENT_PLAN.md` §9). Attribution to the ICSI corpus / Janin et al. is required in any
report using it.

## Consent

Recorded under ICSI's own ethics process for its participants — real research-group meetings at
ICSI Berkeley, not staged scenarios. Separate, as always, from this project's own consent
obligation if it ever records its own people (`DEVELOPMENT_PLAN.md` §3.2, §7).

## What was pulled, and why this subset

Six meetings, one from each of six different meeting series — six different groups of people
rather than six recordings of the same team:

| Meeting | Participants | Duration | Annotated talk (incl. overlap) |
|---|---|---|---|
| Bed003 | 5 | 74.1 min | 55.2 min |
| Bmr009 | 5 | 50.0 min | 53.7 min |
| Bns002 | 6 | 102.6 min | 94.3 min |
| Bro010 | 6 | 48.4 min | 43.5 min |
| Bmr013 | 7 | 48.5 min | 46.3 min |
| Btr001 | 7 | 66.3 min | 90.2 min |

6.5 hours in total. Why this corpus: **it is real conversation at the group size the app targets.**
AMI's scenario meetings all have exactly four participants, which is why `DEVELOPMENT_PLAN.md`
§29.4 W0.2 had to *compose* 5–6 speaker sessions out of AMI's headset channels. Composed sessions
have exact labels but no genuine interruption, no genuine cross-talk and no shared room. ICSI is
75 real meetings of 3–11 people (14 with 5, 21 with 6, 17 with 7, and 19 with 8 or more), in the
same NXT annotation format as AMI, so it cost one parser (`src/laberampel_research/icsi_labels.py`)
to use.

Talk shares are strikingly unequal — in Bmr013 the quietest participant speaks 1.4 minutes against
the most talkative one's 11.2 — which is exactly the distribution the product metric
(`share_error.py`) cares about and the one AMI's four-way scenario meetings never produce.

Audio: the **"Headset mix"** (`<meeting>.interaction.wav`), ICSI's mixdown of the close-talk
channels and the direct analogue of AMI's `Mix-Headset.wav`. Already 16 kHz mono; converted only
to normalise the container.

Annotations: `ICSI_core_NXT.zip` (19 MB, whole corpus, one download). Per-participant
`ICSI/Segments/<meeting>.<channel>.segs.xml`, `starttime`/`endtime` in seconds, with the real
participant id (`me013`, `fe008`) on every segment — so a speaker stays identifiable across
meetings, unlike AMI's per-meeting A/B/C/D letters.

## Two caveats that must accompany any number from this corpus

1. **This is a clean, close-talk condition.** It widens the *speaker-count* axis; AISHELL-4 and
   LibriCSS widen the *far-field* axis. An ICSI number is not evidence about phone-on-a-table
   performance — that conflation is precisely the mistake §29.7 warns about.
2. **The read-aloud digit task is included** in the reference. ICSI meetings contain a segment
   where each participant reads digit strings in turn; those segments are genuine, correctly
   labelled speech that is really present in the audio, so excluding them would manufacture
   phantom false alarms. They are unnaturally easy, though — one speaker at a time, reading, no
   interruption — and they inflate every method's apparent accuracy a little.
   `icsi_labels.parse_segments(..., drop_digit_task=True)` exists to re-run any result without
   them; the shipped set was built with `DROP_DIGIT_TASK = False`.

## What was *not* pulled, and what it would cost

ICSI's individual channels, including its **tabletop PZM microphones** (`chanE`, `chanF`, `chan6`,
`chan7`), would give a genuine far-field condition on these same 5–7 person meetings. They are
distributed as `.sph` files whose payload is `pcm,embedded-shorten-v2.00` — shorten-compressed,
which neither `soundfile`/libsndfile nor any pure-Python decoder in this environment can read.
Decoding them needs `ffmpeg` (present on the owner's machine, absent from the "python alone"
constraint this fetcher was written under). If a real far-field ICSI condition ever becomes worth
having, that is the price: an ffmpeg dependency in the fetch path, roughly 350 MB per meeting, and
a note in `research/README.md` that the harness is no longer Python-only.

## Exact files and checksums

`SHA256SUMS.txt`, covering the annotation zip and the six `.interaction.wav` files as downloaded.
Source URL patterns:

```
https://groups.inf.ed.ac.uk/ami/ICSIsignals/NXT/<meeting>.interaction.wav
https://groups.inf.ed.ac.uk/ami/ICSICorpusAnnotations/ICSI_core_NXT.zip
```

## Not committed to git

`raw/` (750 MB of WAV plus the annotation zip), `audio/` (the derived mono WAVs), `rttm/` and
`index.json` — all regenerable by re-running the fetch script. `raw/` and `audio/` are symlinks to
`/media/konrad/xtraspace/laberampel-research-data/icsi/` on the owner's machine.
