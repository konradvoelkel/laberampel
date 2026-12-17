# Security policy

Laberampel promises that nothing leaves the device and no audio is stored (see
[PRIVACY_POLICY.md](PRIVACY_POLICY.md)). A report that breaks either promise is the most important
kind, and a report that the promise is not *enforced* (a test or build check that would not catch a
regression) is nearly as welcome.

## Reporting a vulnerability

Please report privately, not in a public issue:

- **GitHub:** the repository's *Security* tab, "Report a vulnerability"
  (<https://github.com/konradvoelkel/laberampel/security/advisories/new>), or
- **E-mail:** kontakt@laberampel.de

Write in English or German. Useful details: the affected version (Settings dialog or `/app/`), the
platform (Android version and device, or browser), steps to reproduce, and what you expect the
impact to be. There is no bug bounty. This is a one-person project: expect an answer within about a
week, not within hours, and a fix timeline that depends on the severity.

## What counts

- Network traffic, an added permission or ContentProvider, or telemetry from the Android app or the
  browser app, including from a dependency (the build is supposed to fail on these).
- Audio or voice data reaching persistent storage, logs or backups, or the remembered-speaker store
  (`SpeakerProfileStore`) being readable outside the app, surviving past its 5-day expiry, or being
  written without the consent dialog.
- A supply-chain gap: a dependency, model or native library that is not pinned by checksum
  (`gradle/verification-metadata.xml`, the fetch scripts), or a release artifact on laberampel.de
  that differs from its published `SHA256SUMS`.
- Vulnerabilities in the website at laberampel.de (it is static files; the browser app has a strict
  CSP, `web/test/no_network.test.mjs` holds it).
- Anything in CI configuration that lets a pull request from a fork read secrets or write to the
  repository.

Out of scope: accuracy of the speaker separation (that is a quality matter, measured in
`research/results/`; open an issue), attacks that need a rooted or already compromised device, and
findings in third-party software that Laberampel does not ship.

## Supported versions

Only the newest published build (see `/download/` on laberampel.de) and the current `main` receive
fixes. The in-app update path is the website; there is no auto-update.
