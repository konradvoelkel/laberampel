# AMI Corpus pilot subset — provenance

Recorded 2026-09-03. Reproduce this exact pull with `research/scripts/fetch_ami_pilot.sh`.

## Source

[The AMI Meeting Corpus](https://groups.inf.ed.ac.uk/ami/corpus/), University of Edinburgh.
Citation: J. Carletta et al., "The AMI Meeting Corpus: A Pre-announcement," *Machine Learning for
Multimodal Interaction*, 2005.

## License

**CC BY 4.0** (audio signals and manual annotations alike — see
[groups.inf.ed.ac.uk/ami/corpus/license.shtml](https://groups.inf.ed.ac.uk/ami/corpus/license.shtml)).
Permits commercial use with attribution, which fits this project's public-distribution goal
(`DEVELOPMENT_PLAN.md` §9). Attribution to the AMI Corpus / Carletta et al. is required in any
report or publication using this data.

## Consent

Recordings were made under AMI's own ethics and consent process for its participants (see
[groups.inf.ed.ac.uk/ami/corpus/ethicsandconsent.shtml](https://groups.inf.ed.ac.uk/ami/corpus/ethicsandconsent.shtml)).
This is *not* the same as this project's own consent obligation for any future self-recorded
pilot sessions (`DEVELOPMENT_PLAN.md` §3.2 step 2) — that consent is separate and still needed
when this project records its own people.

## What was pulled, and why this subset

Three scenario meetings, chosen from three different recording sites (Edinburgh, IDIAP, TNO) for
some room/hardware diversity within a small pilot, rather than downloading the full corpus:

| Meeting | Site | Duration | Speakers |
|---|---|---|---|
| ES2002a | Edinburgh | 21.2 min | 4 (A/B/C/D) |
| IS1000a | IDIAP | 26.4 min | 4 (A/B/C/D) |
| TS3003a | TNO | 25.1 min | 4 (A/B/C/D) |

For each meeting, two audio conditions (both already 16kHz mono PCM — no resampling needed to
match this project's capture format):

- **`Mix-Headset.wav`** — single-channel mixdown of all 4 close-talk headset mics. The cleaner
  condition; closest to "everyone's headset audio combined," not what a single phone mic on a
  table actually hears.
- **`Array1-01.wav`** — one channel from a table-top microphone array. Noisier, far-field,
  meaningfully closer to how Laberampel's phone-on-the-table use case actually sounds than the
  headset mix is.

Plus the **manual annotations** (`ami_public_manual_1.6.2.zip`, 22MB, one download covering the
whole corpus — only the three pilot meetings' `segments/*.xml` and `corpusResources/*` were
extracted). Format is NXT XML; each `segments/<meeting>.<speaker>.segments.xml` file gives
per-speaker segment start/end timestamps in seconds (`transcriber_start`/`transcriber_end`
attributes) — the ground truth this pilot exists to provide. Not yet converted to RTTM or fed
into any scoring script; that's the next step (see `research/README.md`).

## Exact files and checksums

See `data/ami/SHA256SUMS.txt` (also re-verified automatically by `fetch_ami_pilot.sh`). Source
URLs follow the pattern:

```
https://groups.inf.ed.ac.uk/ami/AMICorpusMirror/amicorpus/<meeting>/audio/<meeting>.<stream>.wav
https://groups.inf.ed.ac.uk/ami/AMICorpusAnnotations/ami_public_manual_1.6.2.zip
```

Downloaded 2026-09-03. Total ~302MB on disk (audio + annotations zip + extracted segments).

## Not committed to git

`research/data/` is gitignored — large binary corpora don't belong in version control. What *is*
committed: this provenance doc, the checksums, and the fetch script, so the exact same bytes can
be re-obtained by anyone with access to the AMI corpus mirror, without depending on any single
machine's local disk.
