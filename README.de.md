# Laberampel

**Deutsch** · [English](README.md)

Redezeit-Fairness-Messer auf dem Gerät: Er hört einem Gespräch zu, unterscheidet die Stimmen und
zeigt live, wie sich Redezeit und Anzahl der Redebeiträge verteilen. Die Android-App (Kotlin,
Jetpack Compose) und die Browser-App (statische ES-Module) nutzen dieselbe Pipeline; ein
Python-Harness misst, wie gut sie funktioniert. Anwender:innen starten unter
<https://laberampel.de>; diese Datei ist für alle, die am Code arbeiten. Die übrigen Entwicklungs-
dokumente (CLAUDE.md, DEVELOPMENT_PLAN.md, STATUS.md) sind englisch.

Die Randbedingungen, die alles prägen: **keine Netzwerkberechtigung** in der Android-App, **kein
Audio auf dem Datenträger**, nichts wird gespeichert außer freiwillig, mit Einwilligung und
verschlüsselt abgelegten Stimm-Embeddings ([PRIVACY_POLICY.md](PRIVACY_POLICY.md)). Beides
erzwingen Build und Tests, nicht Konvention (siehe [Invarianten](#invarianten-und-wer-sie-durchsetzt)).

## Wie es funktioniert

```
Mikro 16 kHz ─► VAD (Silero) ─► SegmentAccumulator ─► SpeakerEmbedder ─► OnlineClusterer ─┐
                                 Sprechphasen →        ERes2Net über      Kosinus, Leader-  │ ein Slot
                                 kurze Segmente        sherpa-onnx        Follower, ohne    │ je Stimme
                                                                          Vorausschau       ▼
              SessionClusterer (periodisches globales Neu-Clustern) ─► SpeakerTimeAggregator + TurnTracker
              BlendedSlotDetector, AdultChildClassifier (logistische Regression auf dem Embedding)
                                         ▼
                      SessionState ─► MainViewModel ─► Compose-Screens / Ring / Liste
```

- Die Android-Pipeline liegt in `app/src/main/java/com/example/laberampel/` und wird von
  `AudioCaptureService` (einem Vordergrunddienst) getrieben. `MainViewModel` koordiniert
  `SessionState`, `SpeakerIdentities`, `Settings` und Schnittstellen für Profilspeicher, Texte und
  Recorder; so ist er ein reines JVM-Testobjekt. Die Screens rendern über die Schnittstelle
  `MainScreenModel`.
- **Dieselben Algorithmen gibt es dreimal**: Kotlin (`app/`), JavaScript (`web/js/pipeline/`) und
  Python (`research/src/laberampel_research/`). Sie bleiben deckungsgleich durch Fixtures und
  Paritätstests, nicht durch gemeinsamen Code: Eine Änderung am Clustering, an der Segmentierung
  oder an der Merkmalsextraktion gehört in alle drei, und die Paritätstests zeigen, wenn sie
  auseinanderlaufen.
- Modi: *Stimmen* (wer redet wie viel), *Erwachsene vs. Kinder*, *Nur Lautstärke* (gar keine
  Sprecher-Embeddings). Die Sprecheranzahl ist ein Prior (Standard 3), keine harte Grenze. Die
  Ähnlichkeitsschwelle ist die Hürde, um einem bestehenden Sprecher beizutreten: **hoch trennt
  Stimmen, runter verschmilzt sie**.

## Verzeichnisse

| | |
|---|---|
| `app/` | Android-App. `src/main` (Pipeline und Compose-UI), `src/test` (JVM-Unit- und Paparazzi-Tests), `src/androidTest` (instrumentiert), `src/sharedTest` (Fakes und `PreviewMainModel`, in beide Suiten kompiliert), `scripts/` (Abruf der Fremdbinaries, Release-Treiber). |
| `web/` | Browser-App ohne Build-Schritt. `js/pipeline` ist die Portierung der Android-Pipeline, `test/` läuft unter Node. |
| `research/` | Python-Harness: Korpora, Auswertungsskripte, die Genauigkeitsberichte in `results/`, Klassifikatortraining, Modellherkunft. Die Korpora liegen nicht im Repo. |
| `site/` | Baut und liefert laberampel.de aus (Startseite, Datenschutz, Begründung, Browser-App, Downloads). |
| `docs/rationale/` | Die Seite, die erklärt, was die Anzeige bedeutet; wird per Skript in die App-Assets und die Web-App kopiert, nur hier bearbeiten. |
| `tools/` | Markenpalette, Prüfungen der Sprecherfarben, Renderer für die Teilen-Karten. |
| `store_listing/` | Entwürfe und Screenshots für den Play-Eintrag. |

## Einrichtung

Gebraucht werden JDK 25 (der Gradle-Daemon ist über `gradle/gradle-daemon-jvm.properties` darauf
festgelegt), Android-SDK-Plattform 37.1 und Build-Tools 36.0.0. Binaries von Dritten sind **nicht
eingecheckt**; die Abrufskripte laden sie herunter und prüfen eine festgelegte SHA-256:

```bash
app/scripts/fetch_vendored_deps.sh   # Sprechermodell, native sherpa-onnx-Bibliotheken
web/scripts/fetch_vendored_deps.sh   # onnxruntime-web, ONNX-Modelle
```

## Bauen und testen

| Ebene | Befehl | Braucht |
|---|---|---|
| Android-Build, Lint (Warnungen sind Fehler), JVM-Unit-Tests, Paparazzi-Screenshots | `./gradlew assembleDebug lintDebug testDebugUnitTest` | |
| Screenshot-Referenzen nach gewollter optischer Änderung neu aufnehmen | `./gradlew recordPaparazziDebug` | |
| Instrumentierte Suite (46 Tests: Compose-UI mit Barrierefreiheitsprüfung, Datenschutz-Audit, Berechtigungs-Allowlist, Genauigkeits- und Paritäts-Fixtures) | `./gradlew connectedDebugAndroidTest` | Emulator oder Gerät; vorher jedes release-signierte Build deinstallieren |
| R8-verkleinerter Release-Build, durch alle Screens gefahren | `./gradlew assembleRelease && app/scripts/drive_release.sh` | Gerät oder Emulator |
| Unit- und Paritätstests der Browser-App | `cd web && npm test` | `web/vendor/` geladen |
| Browser-App im Browser | `cd web && npm run serve`, `localhost:8765` öffnen | |
| Python-Harness | `cd research && PYTHONPATH=src .venv/bin/python -m pytest tests/` | Python-3.13-venv, siehe [research/README.md](research/README.md) |

Die CI (`.github/workflows/android-ci.yml`) läuft auf GitHubs `ubuntu-latest` für Pushes und Pull
Requests auf `main` (nicht bei reinen Doku-Änderungen): Linter (ruff, ShellCheck, ESLint,
actionlint, ktlint), die Tests der Browser-App und des Harness samt Palettenprüfungen, Android-Lint
mit den Unit-Tests und `assembleDebug` sowie die instrumentierte Suite. `cold-verify.yml` baut
wöchentlich alles ohne Caches neu. Actions sind per Commit-SHA festgelegt.

## Invarianten und wer sie durchsetzt

| Invariante | Durchgesetzt durch |
|---|---|
| Keine `INTERNET`-Berechtigung, keine neue Berechtigung oder kein neuer ContentProvider unbemerkt | eine Allowlist beim Build in `app/build.gradle.kts`, `ManifestPermissionsTest` |
| Kein Audio und nichts außer dem eingewilligten Embedding-Speicher auf dem Datenträger | `PrivacyStorageAuditTest` über das ganze Datenverzeichnis |
| Der Quelltext der Browser-App enthält keine externe URL, keine Netzwerk-API außer `fetch` auf dieselbe Origin, keinen Speicher außerhalb von `settings.js` und behält seine CSP | `web/test/no_network.test.mjs` (eine statische Suche) |
| Die Telemetrie von onnxruntime kann nicht starten | Manifest-Entfernungen plus `ORT_DISABLE_TELEMETRY=1`, durch Tests gehalten; das Python-Wheel setzt es beim Import |
| Abhängigkeiten sind das, was geprüft wurde | `gradle/verification-metadata.xml`, die Prüfsummen der Abrufskripte |
| Gleiches Verhalten in Kotlin, JS und Python | die Fixture-Paritätstests unter `app/src/androidTest`, `web/test`, `research/tests` |
| Englische und deutsche Texte stimmen überein | `StringResourceParityTest` (Android); `web/js/i18n.js` hat keinen solchen Test |
| Marken- und Sprecherfarben werden abgeleitet, nicht getippt | `tools/brand_palette.py`, `tools/speaker_palette.py --check` |

## Mitarbeit

Lies zuerst [CLAUDE.md](CLAUDE.md): Trotz des Namens ist es die Orientierung für Mitwirkende
(Randbedingungen, Umgebungsfallen, das Prüfsummen-Ritual bei Abhängigkeits-Updates). Entscheidungen
stehen in [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md); die Abschnittsnummern werden aus
Code-Kommentaren zitiert, also vor einer Änderung den betreffenden Abschnitt lesen.
[STATUS.md](STATUS.md) ist der aktuelle Stand samt der Liste dessen, was noch nicht verifiziert ist.

Einige Regeln, an denen man sich stößt: Ein Abhängigkeits-Update erzeugt die Verifikations-Metadaten
aus einem leeren Gradle-Home neu; neue sichtbare Texte brauchen auch Deutsch; eine optische
Änderung braucht `recordPaparazziDebug`; `docs/rationale/*.html` bearbeiten und die Kopierskripte
erneut laufen lassen, nicht die Kopien. Das Repository wurde mit einem KI-Coding-Assistenten
entwickelt, und seine Arbeitsnotizen gehören dazu.

## Lizenz

MIT, siehe [LICENSE](LICENSE). Code, Modelle und Testaudio von Dritten behalten ihre eigenen
Lizenzen: [app/THIRD_PARTY_PROVENANCE.md](app/THIRD_PARTY_PROVENANCE.md),
[web/THIRD_PARTY_PROVENANCE.md](web/THIRD_PARTY_PROVENANCE.md), `research/models/PROVENANCE*.md`
und die `*_ATTRIBUTION.md`-Dateien neben den Audio-Fixtures (AMI Meeting Corpus, CC BY 4.0). Das
Sprecher-Embedding-Modell ist 3D-Speakers ERes2Net unter Apache-2.0, in der Lizenzliste der App
genannt. Kontakt: kontakt@laberampel.de. Siehe [CONTRIBUTING.md](CONTRIBUTING.md) und [SECURITY.md](SECURITY.md) (englisch).
