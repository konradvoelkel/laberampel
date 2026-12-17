#!/usr/bin/env bash
# Drive a signed release build on a connected device or emulator and look at what it does
# (DEVELOPMENT_PLAN.md §30.12, §46.7, §51). The instrumented suite tests the debug variant; this is
# the by-hand check of an R8-minified build made repeatable: install the slice, grant the two
# runtime permissions, walk every screen in both orientations, run a Voices and a Level-only
# session, screenshot each step, and read logcat for a crash. Exit status 1 on a crash or a
# missing screen.
#
#   app/scripts/drive_release.sh [--abi x86_64|arm64-v8a] [--out DIR] [--keep] [--lang en|de]
#
# Needs: a release build (./gradlew assembleRelease), adb on PATH or ANDROID_SDK_ROOT, one device
# (set ANDROID_SERIAL if several). --keep leaves the app installed; otherwise it is uninstalled at
# the end so the next connectedDebugAndroidTest does not hit a signature mismatch (CLAUDE.md).
# The taps find controls by their visible text or content description, so the labels follow the
# device's locale: --lang picks the table, the default reads persist.sys.locale (en or de; anything
# else falls back to en with a warning). An English-only run on a German phone misses every tap.
set -euo pipefail

ABI=x86_64; OUT=""; KEEP=0; LANG_UI=auto
while [ $# -gt 0 ]; do
  case "$1" in
    --abi) ABI="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --keep) KEEP=1; shift ;;
    --lang) LANG_UI="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APK="$ROOT/app/build/outputs/apk/release/app-$ABI-release.apk"
[ -f "$APK" ] || { echo "no release slice at $APK -- run ./gradlew assembleRelease first" >&2; exit 2; }
ADB="${ADB:-$(command -v adb || echo "${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}/platform-tools/adb")}"
OUT="${OUT:-$ROOT/build/drive-$(date +%Y%m%d-%H%M%S)}"; mkdir -p "$OUT"
PKG=de.konradvoelkel.laberampel
FAIL=0
size=$("$ADB" shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+'); W=${size%x*}; H=${size#*x}

# A phone's display times out between two steps that inject no input (30 s on the owner's Pixel),
# and only a running session holds the keep-screen-on flag; a dump of a dark screen finds nothing
# and every later tap misses. Wake before each look, and swipe the keyguard away if it came up.
awake() { "$ADB" shell input keyevent KEYCODE_WAKEUP
  if grep -q "isKeyguardShowing=true" <<<"$("$ADB" shell dumpsys window 2>/dev/null)"; then
    "$ADB" shell input swipe $((W/2)) $((H*4/5)) $((W/2)) $((H/3)) 300; sleep 1; fi; }
shot() { awake; "$ADB" exec-out screencap -p > "$OUT/$1.png"; echo "  shot $1"; }
dump() { "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; "$ADB" shell cat /sdcard/ui.xml; }
# Centre of the first node whose attribute equals the value, after up to three dumps.
centre() {
  local attr="$1" val="$2" c
  awake >/dev/null 2>&1
  for _ in 1 2 3; do
    c=$(dump | python3 -c '
import sys, re
xml = sys.stdin.read(); attr = sys.argv[1]; val = re.escape(sys.argv[2])
m = re.search(r"<node[^>]*" + attr + r"=\"" + val + r"\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", xml)
print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}" if m else "")' "$attr" "$val")
    [ -n "$c" ] && { echo "$c"; return 0; }
    sleep 1
  done
  return 1
}
# TAPPED says whether the last tap found its control: a back press that follows a missed tap would
# close whatever was open instead, or leave the app.
# Scroll the settings dialog: the swipe runs in the left lane of its scrollable body, found in the
# dump, so it starts inside the content (an eighth of the screen width lands in the dialog's own
# padding on the Pixel's 411 dp and scrolls nothing, or on the scrim and dismisses it) and beside
# the knob, which a swipe starting on it would turn instead (§41.2; a quarter of the width is on
# the knob on the 262 dp AVD). Falls back to an eighth of the screen when no scrollable is listed.
scroll_dialog() {
  local lane prev cur n; lane=$(dump | python3 -c '
import sys, re
m = re.search(r"<node[^>]*scrollable=\"true\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", sys.stdin.read())
if m:
    l, t, r, b = map(int, m.groups()); print(f"{l + (r - l) // 12} {t + (b - t) * 9 // 10} {t + (b - t) // 10}")')
  [ -n "$lane" ] || { echo "  no scrollable in the dump, swiping at W/8" >&2; lane="$((W/8)) $((H*3/5)) $((H/4))"; }
  set -- $lane
  # Swipe the body's full height until a dump no longer changes: the content is long on a narrow
  # screen, where every hint wraps into many lines, and short on a tall one.
  prev=""; for n in $(seq 1 25); do
    "$ADB" shell input swipe "$1" "$2" "$1" "$3" 200; sleep 0.6
    cur=$(dump | md5sum); [ "$cur" = "$prev" ] && break; prev=$cur
  done; echo "  scrolled the dialog in $n swipes"; sleep 1
}
tap() { local c; if c=$(centre "$1" "$2"); then "$ADB" shell input tap $c; echo "  tap '$2'"; TAPPED=1; else echo "  MISSING: '$2' not on screen" >&2; FAIL=1; TAPPED=0; fi; }
rotate() { "$ADB" shell cmd window user-rotation lock "$1" >/dev/null 2>&1 || "$ADB" shell settings put system user_rotation "$1"; sleep 3; }
back() { "$ADB" shell input keyevent KEYCODE_BACK; sleep 1; }
# The labels the taps look for, per locale: the string keys are in the comment, values/strings.xml
# and values-de/strings.xml hold the text. Keep both columns in step with those files.
if [ "$LANG_UI" = auto ]; then
  LANG_UI=$("$ADB" shell getprop persist.sys.locale | tr -d '\r' | cut -c1-2)
  [ -n "$LANG_UI" ] || LANG_UI=$("$ADB" shell getprop ro.product.locale | tr -d '\r' | cut -c1-2)
fi
case "$LANG_UI" in
  de) L_SETTINGS="Einstellungen"; L_LICENCES="Open-Source-Lizenzen"; L_FOR_ROOM="Für alle im Raum"
      L_MORE="Weitere Optionen"; L_RATIONALE="Warum Anteil und Redebeiträge?"; L_START="Start"
      L_TABLE="Tischansicht"; L_LIST="Listenansicht"; L_VOICES="Stimmen"; L_LEVEL="Nur Lautstärke"
      L_NEW="Neue Sitzung" ;;
  en) ;;
  *) echo "no label table for locale '$LANG_UI', using English" >&2; LANG_UI=en ;;
esac
if [ "$LANG_UI" = en ]; then
      L_SETTINGS="Settings"; L_LICENCES="Open source licenses"; L_FOR_ROOM="For the room"  # settings, open_source_licenses, for_the_room_title
      L_MORE="More options"; L_RATIONALE="Why share and turns?"; L_START="Start"           # more_options, rationale_title, record
      L_TABLE="Table view"; L_LIST="List view"; L_VOICES="Voices"; L_LEVEL="Level only"     # action_table_view, action_list_view, mode_voices, mode_level_only
      L_NEW="New session"                                                                   # new_session
fi
# Scroll the mode chip row so a chip comes into view: swipe along the row at the height of a chip
# that is visible, leftwards to reach the chips on the right, rightwards for the ones on the left.
scroll_chips() { local visible="$1" dir="$2" c y; c=$(centre text "$visible") || { echo "  MISSING: '$visible' not on screen" >&2; FAIL=1; return; }; y=${c#* }
  if [ "$dir" = left ]; then "$ADB" shell input swipe $((W*5/6)) "$y" $((W/12)) "$y" 300; else "$ADB" shell input swipe $((W/12)) "$y" $((W*5/6)) "$y" 300; fi; sleep 1; }

echo "== $PKG from $APK on $("$ADB" shell getprop ro.product.model | tr -d '\r') (${W}x${H}, labels: $LANG_UI) -> $OUT"
"$ADB" install -r "$APK" | tail -1
"$ADB" shell pm grant $PKG android.permission.RECORD_AUDIO
"$ADB" shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
"$ADB" logcat -c
"$ADB" shell settings put system accelerometer_rotation 0
rotate 0
"$ADB" shell am start -W -n $PKG/com.example.laberampel.MainActivity | grep -E "TotalTime" | sed 's/^/  /'
sleep 3; shot 01-setup

echo "-- settings dialog, scrolled to its end, licences"
tap content-desc "$L_SETTINGS"; sleep 1.5; shot 02-settings; SETTINGS_OPEN=$TAPPED
scroll_dialog; shot 03-settings-end
# One back out of the licences screen if it opened, one to close the settings dialog if it did.
tap text "$L_LICENCES"; if [ $TAPPED = 1 ]; then sleep 2; shot 04-licences; back; fi
[ $SETTINGS_OPEN = 1 ] && back

echo "-- for the room, rationale"
tap content-desc "$L_FOR_ROOM"; sleep 1.5; shot 05-for-the-room; [ $TAPPED = 1 ] && back
# The back closes the rationale screen, or the overflow menu if its item was not found.
tap content-desc "$L_MORE"; sleep 1
if [ $TAPPED = 1 ]; then tap text "$L_RATIONALE"; sleep 3; shot 06-rationale; back; fi

echo "-- a Voices session, both orientations, table view"
START=$(centre content-desc "$L_START") || { echo "  MISSING: $L_START" >&2; FAIL=1; START="$((W/2)) $((H*85/100))"; }
"$ADB" shell input tap $START; sleep 5; shot 07-running-list
rotate 1; shot 08-running-landscape; rotate 0
# The table view is a remembered preference, so a phone may already show the ring; either way
# both views get a shot and the preference is left as it was found.
if centre content-desc "$L_TABLE" >/dev/null; then
  tap content-desc "$L_TABLE"; sleep 1.5; shot 09-running-ring; tap content-desc "$L_LIST"; sleep 1
else
  echo "  table view already on"; tap content-desc "$L_LIST"; sleep 1.5; shot 09-running-list; tap content-desc "$L_TABLE"; sleep 1
fi
"$ADB" shell input tap $START; sleep 2; shot 10-after-stop
# On a silent AVD the stop returns to the setup screen; in a room with voices it shows the frozen
# summary first (§32), and "New session" is the way back to the mode chips.
if centre text "$L_NEW" >/dev/null; then tap text "$L_NEW"; sleep 1; fi

echo "-- a Level-only session"
scroll_chips "$L_VOICES" left
tap text "$L_LEVEL"; sleep 1; shot 11-level-setup
"$ADB" shell input tap $START; sleep 5; shot 12-level-running
rotate 1; shot 13-level-landscape; rotate 0
"$ADB" shell input tap $START; sleep 2; shot 14-level-summary
tap text "$L_NEW"; sleep 1
# A new composition starts the chip row at its beginning, so "Voices" is usually in view already.
if ! centre text "$L_VOICES" >/dev/null; then scroll_chips "$L_LEVEL" right; fi
tap text "$L_VOICES"; sleep 1

echo "-- logcat"
if [ -n "$("$ADB" logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|Process: $PKG|E AndroidRuntime")" ]; then
  "$ADB" logcat -d | grep -E -A 20 "FATAL EXCEPTION" > "$OUT/crash.log"; echo "  CRASH -- see $OUT/crash.log" >&2; FAIL=1
else
  echo "  no crash"
fi
[ -n "$("$ADB" shell pidof $PKG)" ] && echo "  process alive" || { echo "  process GONE" >&2; FAIL=1; }

"$ADB" shell cmd window user-rotation free >/dev/null 2>&1 || true
"$ADB" shell settings put system accelerometer_rotation 1
if [ $KEEP -eq 0 ]; then "$ADB" shell am force-stop $PKG; "$ADB" uninstall $PKG >/dev/null && echo "  uninstalled"; fi
echo "== $( [ $FAIL -eq 0 ] && echo OK || echo FAILED ): $(ls "$OUT"/*.png | wc -l) screenshots in $OUT"
exit $FAIL
