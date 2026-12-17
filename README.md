# Laberampel

A speaking-time fairness meter for conversations: put a phone (or a browser tab) in the middle of
the table and see, live, roughly how much each voice has been talking relative to the others. It
is meant for meetings, classes, family tables and anyone who wants a more even discussion.

Everything is computed on the device. The Android app has **no `INTERNET` permission** (enforced
by a build-time allowlist and an instrumented test), writes **no audio to storage** (checked by a
test over the whole data directory), and keeps nothing between sessions except voice embeddings of
speakers you explicitly ask it to remember, behind a consent dialog, encrypted, capped at eight and
expired after five days. The full policy is in [PRIVACY_POLICY.md](PRIVACY_POLICY.md); the build
also contains onnxruntime's telemetry code, switched off by three independent locks, which
[DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) §58 and §59 describe.

- Website, browser app and downloads: <https://laberampel.de> (German: <https://laberampel.de/de.html>)
- Contact: kontakt@laberampel.de

## What is in here

| | |
|---|---|
| `app/` | The Android app: Kotlin, Jetpack Compose, voice activity detection and speaker embeddings through sherpa-onnx and onnxruntime. |
| `web/` | The browser app: static ES modules, no build step, the same pipeline through onnxruntime-web. |
| `research/` | The Python harness that measures accuracy on public corpora and trains the adult/child classifier. Results are in `research/results/`. |
| `site/` | Builds and deploys the website (landing page, privacy policy, rationale, browser app, downloads). |
| `docs/rationale/` | The page that explains what the display means and why it shows shares and turns. |
| `store_listing/`, `tools/` | Play listing drafts and the scripts that derive the brand colours and sharing cards. |

## Status

A working pre-release: 0.1.5 is on the website. It has not been tested at length with real groups,
and the accuracy picture is honest about its limits: numbers come from public meeting corpora, not
from a phone on a kitchen table, and children are the weakest spot. Read
[STATUS.md](STATUS.md) for what is verified and what is not before relying on anything.

## Building

Android (JDK 25 is pinned by `gradle/gradle-daemon-jvm.properties`; Android SDK platform 37.1):

```bash
app/scripts/fetch_vendored_deps.sh   # embedding model and sherpa-onnx libraries, checksum-pinned, not committed
./gradlew assembleDebug testDebugUnitTest lintDebug
```

Browser app:

```bash
web/scripts/fetch_vendored_deps.sh   # onnxruntime-web and the ONNX models, checksum-pinned
cd web && npm test
python3 -m http.server               # then open http://localhost:8000
```

Research harness: see [research/README.md](research/README.md). The corpora are not in the repo.

Dependency versions are pinned by checksum (`gradle/verification-metadata.xml`, the fetch scripts);
a version bump has a ritual, described in [CLAUDE.md](CLAUDE.md).

## Contributing

The design decisions are logged in [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md), whose section
numbers are cited from code comments, so please read the relevant section before proposing a
change to something it settles. [CLAUDE.md](CLAUDE.md) lists the constraints that always apply
(no audio on disk, no network permission, pinned dependencies). The repository has been developed
with the help of an AI coding assistant, and its working notes are part of the repository.

## Licence

MIT, see [LICENSE](LICENSE). Third-party components, models and test audio keep their own
licences: [app/THIRD_PARTY_PROVENANCE.md](app/THIRD_PARTY_PROVENANCE.md),
[web/THIRD_PARTY_PROVENANCE.md](web/THIRD_PARTY_PROVENANCE.md), `research/models/PROVENANCE*.md`
and the `*_ATTRIBUTION.md` files next to the audio fixtures (AMI Meeting Corpus, CC BY 4.0). The
licence of the speaker-embedding checkpoint's model card is still to be confirmed
([STATUS.md](STATUS.md)).
