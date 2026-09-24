# Laberampel — Play Store listing draft

_Draft, prepared 2026-09-04 as launch prep (`DEVELOPMENT_PLAN.md` §14.2); updated 2026-09-16 when
the owner got a Play developer account (§14.2 has the 2026-09-16 state). Ready to copy into Play
Console — nothing here has been submitted anywhere yet. Character counts are checked against Play
Console's current limits at time of writing; re-verify if those limits have changed by the time
this is actually used._

## Package name

**`de.konradvoelkel.laberampel`** (`applicationId` in `app/build.gradle.kts`, set 2026-09-16). Play
Console refuses `com.example.*`, which is what the app had until then. The Kotlin `namespace` is
still `com.example.laberampel` on purpose; only the Play identity changed. Permanent from the
first upload onward.

## App name

**Laberampel**

## Short description (80 chars max — currently 80)

> Speaking-time fairness for meetings — 100% on-device, nothing leaves your phone.

## Full description (4000 chars max)

> Laberampel shows you, live, roughly how much each person in the room has been talking relative
> to everyone else — a simple fairness check for meetings, classes, or any conversation where you
> want a more even discussion.
>
> **How it works**
> Tell Laberampel how many people are speaking (or accept the default of 3), tap Start, and set
> your phone down. It listens for speech, tells the different voices apart, and shows a live,
> proportional bar for each speaker — updated continuously, with a summary once you stop.
>
> **Everything happens on your device**
> Laberampel has no internet permission at all — it cannot send anything anywhere, ever, even in
> airplane mode. Audio is never recorded or saved. There's no account, no server, no analytics.
> What you see on screen is the only place the information ever exists, and it's gone the moment
> you close the app.
>
> **Optional: remember a specific voice**
> If you want, you can tap "Remember this speaker" on someone's name to have Laberampel recognize
> that same voice automatically next time — useful for a recurring meeting group. This is entirely
> opt-in, per person, every time: it requires that person's consent, is encrypted on your device,
> limited to 8 remembered speakers, automatically forgotten after 5 days if that voice isn't heard
> again, and can be wiped instantly from Settings. Nobody is ever remembered without an explicit
> action from you.
>
> **Built for real conversations**
> - Adjustable expected speaker count and listening sensitivity
> - Editable speaker names, both live and in the after-session summary
> - Clear, distinguishable colors per speaker — not a pass/fail traffic light, since fairness
>   isn't a single number
> - Works with the screen off or the phone in your pocket while a session runs
>
> This is an early alpha release. Diarization (telling voices apart) is inherently approximate,
> especially with overlapping speech, similar-sounding voices, or a lot of background noise —
> treat it as a rough live indicator, not a precise transcript-grade measurement.

## Category

Suggested: **Productivity** (alternatives: Tools, Communication — pick based on how Play Console's
current category list is structured at submission time).

## Content rating questionnaire — likely answers, not final

Play's IARC questionnaire is filled out inside Play Console itself, not via a document, but the
likely honest answers given what this app actually does:
- No user-generated content shared with others (nothing leaves the device)
- No in-app purchases, ads, or data collection for advertising
- Uses the microphone — flag this accurately when asked; explain (if there's a free-text field)
  that audio is processed transiently on-device and never transmitted or stored, except the
  narrow opt-in voice-embedding case described above
- Should land in the lowest general rating tier baring anything about the current questionnaire's
  specific wording that changes this

## Data safety form — answers based on actual app behavior

- **Does your app collect or share any of the required user data types?** Probably **No** — and
  this is a correction (2026-09-16) of the earlier draft, which answered "collects: audio". Play's
  Data safety form defines *collection* as transmitting data off the device; data processed only
  in memory ("ephemeral processing") and data stored only on the device, never sent anywhere,
  are explicitly *not* collection under that definition. Laberampel has no `INTERNET` permission,
  so nothing can leave the device — the audio is processed in memory, and the opt-in
  remembered-speaker embeddings are stored on-device only. Declaring "collects audio" would put
  a "This app collects audio" label on the listing, which would be false under Play's own
  definition. **Re-read the form's definitions when actually filling it in** and answer from
  them, not from this note; the microphone permission itself is declared in the manifest and
  needs no extra declaration here.
- **Is data encrypted in transit?** Not applicable — no data transmission occurs; the app has no
  `INTERNET` permission.
- **Can users request data deletion?** Yes — everything is deleted by closing the app (ordinary
  case) or via the in-app "Wipe remembered speakers" control (opt-in case); there is nothing on
  any server to request deletion from.
- **Is data collection required or optional?** Microphone access is required for the app's core
  function (with an in-app explanation, `privacy_note` string). The remembered-speaker feature is
  entirely optional/opt-in.

## Privacy policy URL

**https://laberampel.de/privacy** — the owner's own domain and server (registered 2026-09-20,
replacing the `laberampel.konradvoelkel.de` plan of 2026-09-16; hosting in `DEVELOPMENT_PLAN.md`
§37; the owner hosts it themselves, deliberately not GitHub Pages). Source text: `PRIVACY_POLICY.md` (repo root), owner-reviewed 2026-09-15. Play requires
this field for any track, closed testing included, because `RECORD_AUDIO` is a sensitive
permission — the page has to be reachable before the first release can be rolled out.

## Screenshots

`store_listing/screenshots/` — retaken 2026-09-24 on the emulator (API 36, release build 0.1.1,
`de.konradvoelkel.laberampel`) against the current UI: the magenta brand (§38) and, new since the
2026-09-20 set, the mode chips, the group presets and the enrolment tiles, none of which the
earlier screenshots showed. Captured as real renders with no pixel editing: the emulator display
set to 1344x2680 (`wm size`, under Play's 2:1 ceiling) at density 432 (`wm density`), SystemUI demo
mode for a clean status bar (10:00, wifi, full battery), saved as 24-bit RGB, which Play requires.
The procedure is repeatable: boot the AVD, `adb install` the release x86_64 APK, `pm grant` the
microphone and notification permissions, apply the `wm`/demo-mode settings, `screencap` each state,
then `wm size reset`/`wm density reset`. One trap: while a session runs, the pulsing listening
indicator keeps `uiautomator dump` waiting for idle forever, so tap by coordinates during a session.
- `01_main_empty_light.png` — empty state, light theme
- `02_main_listening_light.png` — a live session ("Listening", the session timer, "Learning
  voices…"; the emulator has no real mic, so this does not show live multi-speaker bars — that
  screenshot needs the physical device with a real conversation, still open, see `STATUS.md`).
  This is the one screenshot that does not sell the app: it shows an empty session. The set is
  submittable without it (Play's minimum is two), but the listing is weak until a real
  conversation has been photographed.
- `03_settings_light.png` — Settings, including the remembered-speakers section
- `04_main_empty_dark.png` — empty state, dark theme
- `05_for_the_room_light.png` — the "For the room" notice screen

Still needed before submission: a real live-session screenshot with actual multi-speaker bars (needs the physical device + real speech);
and ideally a larger-screen/tablet screenshot per Play's current screenshot requirements at
submission time. Play's hard minimum is two phone screenshots, which the five above satisfy.

## Graphic assets

`store_listing/assets/`:
- `ic_launcher_hires_512.png` — 512x512 hi-res icon, composited from the real launcher icon layers
  (`ic_launcher_background.xml` + `ic_launcher_foreground.xml`), not hand-drawn separately, so it
  stays in sync with the actual app icon.
- `feature_graphic_1024x500.png` — recoloured to the magenta brand on 2026-09-24 by
  `tools/render_store_assets.py` (§38.4), pixel-wise in OKLCH so the text and the three dots are
  untouched. Draft feature graphic/banner. Tagline is a first pass, worth
  the owner's own review before use.

## Release track

"Alpha version" per the owner's framing — Play Console's **Closed testing** track is the closest
fit (Play no longer uses the literal "Alpha/Beta" track names, but Closed testing is the
successor: a defined list of testers via email list or Google Group, not publicly listed). Needs
from the owner: the tester list/group, and a decision on whether to also set up **Internal
testing** first (fastest review, good for the very first upload before inviting anyone).

Worth knowing when choosing the tester list (2026-09-16): personal developer accounts created
after November 2023 must run a closed test with **at least 12 opted-in testers for 14 continuous
days** before they can apply for production access. Irrelevant to the closed beta itself, but it
sets the floor on how many people to invite if the app is ever to leave testing. The first
closed-testing release is reviewed by Google before it reaches testers (hours to days), and
`versionCode` must go up with every upload, including within the same track.
