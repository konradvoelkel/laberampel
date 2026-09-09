# composed5_fixture.wav -- attribution and provenance

Derived from **The AMI Meeting Corpus** (https://groups.inf.ed.ac.uk/ami/corpus/),
University of Edinburgh, licensed **CC BY 4.0**. Citation: J. Carletta et al., "The AMI
Meeting Corpus: A Pre-announcement," *Machine Learning for Multimodal Interaction*, 2005.

Specifically: a 120 s window (starting 70.0 s) of the composed session
`mixed5`, which `research/src/laberampel_research/compose_sessions.py` builds by scheduling
real utterances from five different real AMI participants -- taken from their individual
close-talk headset channels across two meetings -- onto a single timeline
(DEVELOPMENT_PLAN.md §29.4 W0.2). The ground truth is therefore exact by construction, not
annotated.

Speakers and their share of this window's speech:

- `ES2002a_A` -- 26.3%
- `ES2002a_B` -- 22.2%
- `ES2002a_C` -- 20.9%
- `IS1000a_A` -- 14.4%
- `IS1000a_B` -- 16.2%

Regenerate with `research/scripts/make_composed_fixture.py`. This notice lives beside the
binary so it travels with the file if it is ever extracted on its own.
