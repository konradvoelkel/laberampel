# Laberampel Privacy Policy

_Draft, prepared 2026-09-04 as prep for a future Play Store listing (see `DEVELOPMENT_PLAN.md`
§14.2). **Reviewed and approved by the app's owner on 2026-09-15.** The Play Console privacy-policy URL will be
**https://laberampel.de/privacy**, hosted by the owner (domain registered 2026-09-20, replacing the
`laberampel.konradvoelkel.de` plan of 2026-09-16; `DEVELOPMENT_PLAN.md` §37; `site/build.sh` renders this
file into that page, so the hosted text is this file by construction). A designed version of this same text also exists as a private artifact page,
https://claude.ai/code/artifact/747474eb-60c1-4cc8-8985-58303301462c, usable as a starting point
for that page. Whatever is hosted must stay word-for-word in sync with this file. Reflects the app's actual
behavior as of this commit; keep
this in sync with `CLAUDE.md`'s privacy guarantee and `DEVELOPMENT_PLAN.md` §5/§11.2 as the app
changes, don't let it drift into an inaccurate claim in either direction — over- or under-stating
what the app does is equally a problem for something making a privacy claim to strangers via an
app store. **The section "A switched-off component inside the app" and the sentence pointing to it
were added on 2026-11-16 (`DEVELOPMENT_PLAN.md` §61.5) and approved by the owner the same day.**_

## What Laberampel does

Laberampel listens to nearby speech through your device's microphone while a session is running,
and shows you, live, roughly how much each distinct voice in the room has spoken relative to the
others. It does this entirely on the device it's running on.

## What is never stored, under any circumstance

- Raw audio. Nothing your microphone picks up is ever written to a file, a database, or any other
  form of storage, on this device or anywhere else, at any point.
- Anything derived from audio during an ordinary session (voice activity detection results, the
  numerical "voice fingerprint" features used to tell speakers apart, per-speaker speaking-time
  totals). All of this exists only in memory while a session is running and is discarded the
  moment the app is closed.

## The one exception: choosing to remember a specific speaker

If you tap "Remember this speaker" on a speaker's name and confirm the consent screen that
follows, that one speaker's voice fingerprint is saved on your device, so the app can recognize
that same voice automatically in a future session without you re-entering their name.

- **This is opt-in, per speaker, every time.** Nothing is ever remembered automatically.
- **It never leaves your device.** Laberampel has no permission to access the internet at all — it
  cannot send data anywhere even if it tried, in airplane mode or otherwise.
- **It requires that person's consent.** The app asks you to confirm the person being remembered
  has agreed to it, and recommends against remembering anyone other than yourself, and against
  ever remembering a child.
- **It's encrypted on your device** using your device's own secure hardware-backed key storage,
  and stored somewhere the operating system itself excludes from backups.
- **It expires automatically.** A remembered speaker is deleted on the app's next launch if that
  voice hasn't been recognized again within 5 days.
- **You can delete it all at any time**, immediately, from Settings → "Wipe remembered speakers."
- **There's a limit of 8 remembered speakers** at a time in this version of the app.
- **An update that changes how the app analyses voices deletes them too.** A remembered voice is
  only meaningful to the version of the analysis that produced it, so if an app update replaces
  that analysis, every remembered speaker is deleted on first launch and the app tells you so.
  You can remember them again, with their consent, as before.

## What we (the developer) can see

Nothing. There is no server, no analytics, no crash reporting, and no account. We have no visibility
into how you use the app, what it detects, or who you (or it) remember. One library inside the
app contains a statistics component from its maker that is switched off; the next section says
what it is and why it cannot run.

## A switched-off component inside the app

Laberampel runs its speech models with ONNX Runtime, a library from Microsoft. Since its version
1.29 the Android edition of that library includes a Microsoft component for sending usage
statistics ("telemetry") to Microsoft. From Laberampel 0.1.5 on, that component's code is part
of the app's files. It does not run, and it could not send anything if it did:

- **The app has no permission to use the internet.** That applies to every part of it, this
  component included.
- **The piece that would start the component is removed** from the app when it is built, along
  with the two network permissions the library asks for.
- **The library's own off switch for telemetry is set** before any of the library's code runs.

Automated tests check that the starting piece is absent from the installed app, that the switch
is set, and that after a session the app's storage holds no file from the component. If you
unpack the app you will still find the component's code and the address of a Microsoft server in
it: that is the unused code described here. The browser app uses the web edition of ONNX
Runtime, which does not contain the component.

## Permissions this app requests, and why

- **Microphone**: required for the app's core function — detecting speech and telling voices
  apart. Only used while a session is actively running.
- **Notifications**: used only to show the "Laberampel is listening" persistent notification
  required while a session runs in the background, per Android's own rules for apps using the
  microphone continuously.

This app does **not** request internet access, contacts, location, storage, or any other
permission beyond the two above.

## Changes to this policy

If this policy changes, the updated version will be reflected here and in the app's own listing
before the change takes effect.
