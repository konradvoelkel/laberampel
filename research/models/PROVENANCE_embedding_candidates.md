# Embedding-model candidates (§27 Thread A) — provenance

Recorded 2026-09-09. Fetched automatically by
`research/scripts/compare_embedding_models.py` (which downloads any missing candidate before it
sweeps). **Research-harness only: none of these ships in the app**, which still bundles
`nemo_en_titanet_small.onnx` (see `PROVENANCE_titanet.md`). Shipping one is an open decision with
a real user-visible consequence — see "Before any of these could ship" below.

## What these are, and why these three

`DEVELOPMENT_PLAN.md` §27 Thread A named ECAPA-TDNN as the candidate to compare against
TitaNet-small. sherpa-onnx's model zoo has no ECAPA export, so the comparison is against the
models that *are* loadable through the `SpeakerEmbeddingExtractor` the app already uses — i.e.
swappable without touching the native layer or adding a dependency. All three happen to be
smaller than the incumbent's 38.4 MB, which matters for an APK that is already large.

| File | Size | Upstream project | Upstream licence |
|---|---|---|---|
| `3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx` | 26,485,264 B | [3D-Speaker](https://github.com/modelscope/3D-Speaker) (Alibaba/ModelScope), ERes2Net trained on VoxCeleb | **Apache 2.0** (fetched from the repository's own `LICENSE`, 2026-09-09) |
| `wespeaker_en_voxceleb_CAM++_LM.onnx` | 29,292,687 B | [WeSpeaker](https://github.com/wenet-e2e/wespeaker), CAM++ with large-margin fine-tuning | Apache 2.0 (WeSpeaker's repository licence) |
| `wespeaker_en_voxceleb_resnet34_LM.onnx` | 26,530,550 B | WeSpeaker, ResNet34 with large-margin fine-tuning | Apache 2.0 (WeSpeaker's repository licence) |

All three were downloaded from sherpa-onnx's own release, the same host and the same
already-vetted conversion path the shipped TitaNet file came from:

```
https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/<file>
```

## Checksums

```
c4947caf150b8502fdd75bbe4089b971ab1ec42e90ee3ba547faca2cde44d9ee  3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx
e197af7e9d473030cf486b3124149a19bf37014d0e4485e4c70c483b0ec10cb2  wespeaker_en_voxceleb_CAM++_LM.onnx
e9848563da86f263117134dfd7ad63c92355b37de492b55e325400c9d9c39012  wespeaker_en_voxceleb_resnet34_LM.onnx
```

The ERes2Net line was repinned on 2026-11-22: upstream re-uploaded the file under the same name on 2026-11-19; until then it was `c59158379255ad66e161679cca6af8d52d51e389e3224ab7d7a7baae295c2db5`, 26,485,263 bytes, which is what every build up to 0.1.5 contains. The two differ only in the `producer_version` string of the ONNX header ("2.4.1" became "2.14.1"); graph and weights are byte-identical and the embeddings bit-identical (`DEVELOPMENT_PLAN.md` §64). The measurements in this file were made
with the earlier bytes; they carry over because the weights are the same.

Upstream re-uploaded the two WeSpeaker files on the same day. The ResNet34 file kept its digest.
`wespeaker_en_voxceleb_CAM++_LM.onnx` did not: upstream now serves 29,281,639 bytes,
`231fe146b6ee64ffc39042e9953a1640fa3bd28c043ff3fcf0ea619e3aacb7ae`. The local copy and the line
above are the file the measurements were made with; it was not refetched and not compared.

Not committed to git (`.gitignore` covers `models/wespeaker_*.onnx` and `models/3dspeaker_*.onnx`),
same treatment as the TitaNet file: this document plus the fetch script is what makes them
re-obtainable.

## Results

`research/results/embedding_model_sweep.md` (cheap sweep, four models × four thresholds) and
`research/results/embedding_model_confirmation.md` / `.csv` (the two finalists under the full
shipped policy). Summary: **ERes2Net beats the shipped TitaNet-small on far-field audio by a wide
margin** and is even or slightly behind on clean close-talk. See `DEVELOPMENT_PLAN.md` §30.8.

## Before any of these could ship

1. **Every remembered speaker profile would be invalidated.** `SpeakerProfileStore` holds
   embeddings produced by the *current* model; vectors from a different model are not comparable,
   so a swap silently turns every saved voice into noise that matches nobody — or, worse, matches
   the wrong person. A swap needs an explicit migration: wipe stored profiles on upgrade, tell the
   person why, and have them re-remember. That is a user-facing decision, not an implementation
   detail (§11.2's consent design is what makes it one).
2. **The licence line above needs a second look at the exact checkpoint**, not just the upstream
   repository: VoxCeleb-trained models carry the corpus's own non-commercial research terms in
   some redistributions, which would matter for this project's public-distribution goal (§9).
   The repository licence is Apache 2.0; the *checkpoint*'s terms were not independently confirmed
   here, and that is exactly the §27 Phase 0 check that has to pass first.
3. **On-device latency and APK size** would need measuring, not assuming — smaller file does not
   automatically mean faster inference on a phone.

## Licence of the chosen checkpoint, confirmed 2026-12-17 (DEVELOPMENT_PLAN.md §77)

`iic/speech_eres2net_sv_en_voxceleb_16k` on ModelScope: its metadata (`modelscope.cn/api/v1/models/…`)
names **Apache License 2.0**, as it does for the sibling `iic/speech_eres2net_base_sv_zh-cn_3dspeaker_16k`.
modelscope/3D-Speaker issue #268 (asked 2026-10-15 by a third party about the zh-cn sibling and its
ONNX conversion; answered 2026-10-19 by a maintainer, `yfchenlucky`, closed) says the pretrained
weights on ModelScope are Apache-2.0 and that converting to ONNX, public and commercial use and a
runtime download are permitted, with a copy of the licence and attribution ("Derived from / based on
3D-Speaker by ModelScope, licensed under Apache-2.0") in the app's licence section. The answer
names the zh-cn checkpoint, not ours; for ours the metadata above is the direct evidence.
