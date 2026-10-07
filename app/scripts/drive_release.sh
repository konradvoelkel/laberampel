#!/usr/bin/env bash
# Drive a signed release build on a connected device or emulator and look at what it does
# (DEVELOPMENT_PLAN.md §30.12, §46.7, §51). The instrumented suite tests the debug variant; this is
# the by-hand check of an R8-minified build made repeatable: install the slice, grant the two
# runtime permissions, walk every screen in both orientations, run a Voices and a Level-only
# session, screenshot each step, and read logcat for a crash. Exit status 1 on a crash or a
# missing screen.
#
#   app/scripts/drive_release.sh [--abi x86_64|arm64-v8a] [--out DIR] [--keep]
#
# Needs: a release build (./gradlew assembleRelease), adb on PATH or ANDROID_SDK_ROOT, one device
# (set ANDROID_SERIAL if several). --keep leaves the app installed; otherwise it is uninstalled at
# the end so the next connectedDebugAndroidTest does not hit a signature mismatch (CLAUDE.md).
set -euo pipefail

ABI=x86_64; OUT=""; KEEP=0
while [ $# -gt 0 ]; do
  case "$1" in
    --abi) ABI="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --keep) KEEP=1; shift ;;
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

shot() { "$ADB" exec-out screencap -p > "$OUT/$1.png"; echo "  shot $1"; }
dump() { "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; "$ADB" shell cat /sdcard/ui.xml; }
# Centre of the first node whose attribute equals the value, after up to three dumps.
centre() {
  local attr="$1" val="$2" i c
  for i in 1 2 3; do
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
tap() { local c; if c=$(centre "$1" "$2"); then "$ADB" shell input tap $c; echo "  tap '$2'"; else echo "  MISSING: '$2' not on screen" >&2; FAIL=1; fi; }
rotate() { "$ADB" shell cmd window user-rotation lock "$1" >/dev/null 2>&1 || "$ADB" shell settings put system user_rotation "$1"; sleep 3; }
back() { "$ADB" shell input keyevent KEYCODE_BACK; sleep 1; }
size=$("$ADB" shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+'); W=${size%x*}; H=${size#*x}
# Scroll the mode chip row so a chip comes into view: swipe along the row at the height of a chip
# that is visible, leftwards to reach the chips on the right, rightwards for the ones on the left.
scroll_chips() { local visible="$1" dir="$2" c y; c=$(centre text "$visible") || { echo "  MISSING: '$visible' not on screen" >&2; FAIL=1; return; }; y=${c#* }
  if [ "$dir" = left ]; then "$ADB" shell input swipe $((W*5/6)) "$y" $((W/12)) "$y" 300; else "$ADB" shell input swipe $((W/12)) "$y" $((W*5/6)) "$y" 300; fi; sleep 1; }

echo "== $PKG from $APK on $("$ADB" shell getprop ro.product.model | tr -d '\r') (${W}x${H}) -> $OUT"
"$ADB" install -r "$APK" | tail -1
"$ADB" shell pm grant $PKG android.permission.RECORD_AUDIO
"$ADB" shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
"$ADB" logcat -c
"$ADB" shell settings put system accelerometer_rotation 0
rotate 0
"$ADB" shell am start -W -n $PKG/com.example.laberampel.MainActivity | grep -E "TotalTime" | sed 's/^/  /'
sleep 3; shot 01-setup

echo "-- settings dialog, scrolled along its edge, licences"
tap content-desc Settings; sleep 1.5; shot 02-settings
for _ in 1 2 3 4 5 6 7 8 9 10; do "$ADB" shell input swipe $((W/8)) $((H*3/5)) $((W/8)) $((H/4)) 200; done; sleep 1; shot 03-settings-end
# Two backs: one out of the licences screen, one to close the settings dialog it was opened from.
tap text "Open source licenses"; sleep 2; shot 04-licences; back; back

echo "-- for the room, rationale"
tap content-desc "For the room"; sleep 1.5; shot 05-for-the-room; back
tap content-desc "More options"; sleep 1; tap text "Why share and turns?"; sleep 3; shot 06-rationale; back

echo "-- a Voices session, both orientations, table view"
START=$(centre content-desc Start) || { echo "  MISSING: Start" >&2; FAIL=1; START="$((W/2)) $((H*85/100))"; }
"$ADB" shell input tap $START; sleep 5; shot 07-running-list
rotate 1; shot 08-running-landscape; rotate 0
tap content-desc "Table view"; sleep 1.5; shot 09-running-ring; tap content-desc "List view"; sleep 1
"$ADB" shell input tap $START; sleep 2; shot 10-after-stop

echo "-- a Level-only session"
scroll_chips "Voices" left
tap text "Level only"; sleep 1; shot 11-level-setup
"$ADB" shell input tap $START; sleep 5; shot 12-level-running
rotate 1; shot 13-level-landscape; rotate 0
"$ADB" shell input tap $START; sleep 2; shot 14-level-summary
tap text "New session"; sleep 1
# A new composition starts the chip row at its beginning, so "Voices" is usually in view already.
if ! centre text "Voices" >/dev/null; then scroll_chips "Level only" right; fi
tap text "Voices"; sleep 1

echo "-- logcat"
if "$ADB" logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|Process: $PKG|E AndroidRuntime" | grep -q .; then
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
