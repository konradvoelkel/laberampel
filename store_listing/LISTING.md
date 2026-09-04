# Laberampel — Play Store listing draft

_Draft, prepared 2026-09-04 as launch prep (`DEVELOPMENT_PLAN.md` §14.2). Ready to copy into Play
Console once the owner has a developer account set up — nothing here has been submitted anywhere.
Character counts are checked against Play Console's current limits at time of writing; re-verify
if those limits have changed by the time this is actually used._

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

- **Does your app collect or share any of the required user data types?** Collects: audio (via
  microphone), processed transiently for the app's core function, never leaves the device, no
  option to share it, deleted when the app is closed. One additional, narrower case: if a user
  explicitly opts in per-speaker (see above), a derived voice-embedding value is stored locally
  (never raw audio, never transmitted) until deleted or auto-expired.
- **Is data encrypted in transit?** Not applicable — no data transmission occurs; the app has no
  `INTERNET` permission.
- **Can users request data deletion?** Yes — everything is deleted by closing the app (ordinary
  case) or via the in-app "Wipe remembered speakers" control (opt-in case); there is nothing on
  any server to request deletion from.
- **Is data collection required or optional?** Microphone access is required for the app's core
  function (with an in-app explanation, `privacy_note` string). The remembered-speaker feature is
  entirely optional/opt-in.

## Privacy policy URL

Source text: `PRIVACY_POLICY.md` (repo root). A designed page of the same content is published at
https://claude.ai/code/artifact/747474eb-60c1-4cc8-8985-58303301462c — **currently private**; it
needs to be shared from the page's own share menu (or the content moved to a more permanent host
like GitHub Pages) before it's usable as this field's value, and still needs the owner's own
review of the wording first either way.

## Screenshots

`store_listing/screenshots/` (from the emulator, API 36, 2026-09-04):
- `01_main_empty_light.png` — empty state, light theme
- `02_main_listening_light.png` — a live session ("Listening — silence"; the emulator has no real
  mic, so this doesn't show live multi-speaker bars — that screenshot needs the physical device
  with a real conversation, still open, see `STATUS.md`)
- `03_settings_light.png` — Settings, including the remembered-speakers section
- `04_main_empty_dark.png` — empty state, dark theme

Still needed before submission: a real live-session screenshot with actual multi-speaker bars
(needs the physical device + real speech), and ideally a larger-screen/tablet screenshot per
Play's current screenshot requirements at submission time.

## Graphic assets

`store_listing/assets/`:
- `ic_launcher_hires_512.png` — 512x512 hi-res icon, composited from the real launcher icon layers
  (`ic_launcher_background.xml` + `ic_launcher_foreground.xml`), not hand-drawn separately, so it
  stays in sync with the actual app icon.
- `feature_graphic_1024x500.png` — draft feature graphic/banner. Tagline is a first pass, worth
  the owner's own review before use.

## Release track

"Alpha version" per the owner's framing — Play Console's **Closed testing** track is the closest
fit (Play no longer uses the literal "Alpha/Beta" track names, but Closed testing is the
successor: a defined list of testers via email list or Google Group, not publicly listed). Needs
from the owner: the tester list/group, and a decision on whether to also set up **Internal
testing** first (fastest review, good for the very first upload before inviting anyone).
