#!/usr/bin/env bash
# Installs an APK on a fresh Android emulator, uses it a little and takes pictures.
# Made for GitHub's Linux runners, which have the Android SDK.
set -euo pipefail
apk=$1 out=$2 android=${3:-34} gpu=${4:-lavapipe}
mkdir -p "$out"
sdk=${ANDROID_HOME:?}
tools="$sdk/cmdline-tools/latest/bin"
image="system-images;android-$android;google_apis;x86_64"
app=com.darwinmaps.app
# The two tools do not agree on where this is by default.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"

sudo chmod 666 /dev/kvm
set +o pipefail
yes | "$tools/sdkmanager" --install "$image" emulator platform-tools > /dev/null
set -o pipefail
echo no | "$tools/avdmanager" create avd -n try -k "$image" -d pixel_6 --force > /dev/null
# Here a processor plays the graphics chip, and can't keep up with as many pixels as a phone has.
# Later entries win over earlier ones, so those that are there go first.
config="$ANDROID_AVD_HOME/try.avd/config.ini"
sed -i -E '/^(hw\.lcd\.(width|height|density)|skin\.|showDeviceFrame)/d' "$config"
printf 'hw.lcd.width=540\nhw.lcd.height=1200\nhw.lcd.density=210\n' >> "$config"
"$sdk/emulator/emulator" -avd try -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu "$gpu" -memory 4096 -cores 4 > "$out/emulator.txt" 2>&1 &
# When the emulator dies, adb would wait for it for ever.
adb() { timeout 120 "$sdk/platform-tools/adb" "$@"; }
timeout 300 "$sdk/platform-tools/adb" wait-for-device
until [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; do sleep 3; done

finish() {
  # What every thread was doing whenever something didn't answer.
  adb root > /dev/null 2>&1 && sleep 3 && adb pull /data/anr "$out/" > /dev/null 2>&1 || true
}
trap finish EXIT
# Android closes what does not answer for five seconds, and here the graphics alone can take that long.
alive() {
  adb shell pidof $app > /dev/null && return
  echo "::warning::The app was gone before $1, and is started again"
  adb shell am start -W -n $app/.MainActivity
  sleep 15
}
shot() { sleep "$1"; alive "$2"; adb exec-out screencap -p > "$out/$2.png"; }
# A step that didn't happen fails the run at its end, after all the pictures have been taken.
missed=0
miss() { echo "::error::$1"; missed=1; }
# A letter at a time: the keyboard here takes seconds over one, and Android throws away what waits too long.
letters() {
  local i c
  for ((i = 0; i < ${#1}; i++)); do
    c=${1:i:1}
    [[ $c != ' ' ]] || c=%s
    adb shell input text "$c"
    sleep 1
  done
}
dump() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
  adb exec-out cat /sdcard/ui.xml > "$out/ui.xml" || true
}
# Waits for the screen to say something.
see() {
  for _ in 1 2 3 4; do
    dump
    grep -qF -- "$1" "$out/ui.xml" && return
    sleep 3
  done
  miss "The screen never said \"$1\""
}

# Google's own services often don't answer in time here, and saying so would cover the app.
adb shell settings put global hide_error_dialogs 1
adb install "$apk"
# The keyboard here takes seconds over a letter and loses some. Without it they go straight to the app.
adb shell pm disable-user --user 0 com.google.android.inputmethod.latin > /dev/null || true
adb shell pm grant $app android.permission.ACCESS_FINE_LOCATION
adb shell pm grant $app android.permission.ACCESS_COARSE_LOCATION
adb emu geo fix -122.4075 37.7879
adb shell cmd location set-location-enabled true
[[ $android -lt 33 ]] || adb shell pm grant $app android.permission.POST_NOTIFICATIONS
# A fresh phone has much to do at first.
for _ in $(seq 24); do
  [[ $(adb shell cat /proc/loadavg | cut -d. -f1) -lt 3 ]] && break
  sleep 10
done
adb logcat -c
# Written down as it comes, as it would be lost if the phone started anew.
(while true; do "$sdk/platform-tools/adb" logcat -b main,system,crash -T 1 || true; sleep 2; done >> "$out/log.txt" 2>&1) &
adb shell am start -W -n $app/.MainActivity
shot 25 1-start
read -r w h < <(adb shell wm size | tr -d '\r' | tail -1 | sed 's/.*: //; s/x/ /')

# Taps the first thing on the screen whose text or description starts with the given one, or else has it inside.
tap() {
  local at
  for _ in 1 2 3 4 5; do
    dump
    at=$(python3 - "$out/ui.xml" "$1" <<'PY'
import re, sys, xml.etree.ElementTree as X
try: nodes = X.parse(sys.argv[1]).iter('node')
except Exception: sys.exit()
want = sys.argv[2]
said = [(n, n.get(k, '')) for n in nodes for k in ('text', 'content-desc')]
for n in [n for n, t in said if t.startswith(want)] + [n for n, t in said if want in t]:
    l, t, r, b = map(int, re.findall(r'\d+', n.get('bounds')))
    print((l + r) // 2, (t + b) // 2)
    break
PY
    )
    if [[ -n $at ]]; then
      # shellcheck disable=SC2086
      adb shell input tap $at
      return
    fi
    sleep 3
  done
  # What there was instead.
  cp "$out/ui.xml" "$out/missed-$(date +%H%M%S).xml" || true
  miss "Nothing on the screen says \"$1\""
}

# A finger that goes from one place to another in steps, each of which even a slow emulator notices.
drag() {
  local steps="input motionevent DOWN $1 $2;" i
  for i in 1 2 3 4 5 6 7 8; do steps+="input motionevent MOVE $(($1 + ($3 - $1) * i / 8)) $(($2 + ($4 - $2) * i / 8));"; done
  adb shell "$steps input motionevent UP $3 $4"
}

# Thrown, the map goes on by itself: the second picture must show it further than the first.
# In less time than this, a slow emulator lifts the finger before it has moved.
adb shell input swipe $((w * 7 / 10)) $((h * 3 / 10)) $((w * 3 / 10)) $((h * 3 / 10)) 300
shot 0 1b-thrown
shot 3 1c-later
adb shell input swipe $((w * 3 / 10)) $((h * 3 / 10)) $((w * 7 / 10)) $((h * 3 / 10)) 300
sleep 4
# Keeps a small country, and then looks at it without a connection.
# On a busy emulator a swipe can pass for a finger held still, which drops a pin over the sheet.
dump
if grep -qF 'Dropped Pin' "$out/ui.xml"; then tap "Close"; sleep 3; fi
tap "Offline Maps"
shot 3 16-offline
tap "City, state or country"
# Until the keyboard is there, letters get lost.
sleep 5
# Not the whole name, or the next tap would find the field itself.
letters "Monac"
shot 6 17-areas
see "Monac\""
tap "Monaco"
sleep 2
tap "All Roads"
shot 2 18-detail
tap "Download"
# A small country is there within seconds.
for _ in 1 2 3 4 5 6; do adb shell dumpsys activity services $app; done | grep "isForeground=true" | uniq | grep . || echo "::warning::Nothing keeps the download going"
shot 1 19-loading
shot 60 20-kept
adb shell cmd connectivity airplane-mode enable
# The search was cleared by the download, so this is the map on the phone.
tap "Monaco"
shot 12 21-without-connection
# Directions there and then, with no connection, over the map just kept.
adb emu geo fix 7.4197 43.7311
sleep 3
sleep 3
tap "My location"
sleep 4
adb shell input swipe $((w * 80 / 100)) $((h * 15 / 100)) $((w * 80 / 100)) $((h * 15 / 100)) 1200
shot 8 24-offline-place
tap " min"
shot 15 25-offline-directions
see "Offline, without traffic"
tap "Start navigation"
shot 12 26-offline-navigation
adb shell input keyevent BACK
sleep 3
tap "Close"
sleep 2
tap "Close"
adb shell cmd connectivity airplane-mode disable
adb emu geo fix -122.4075 37.7879

sleep 5
# Once to the user, and again to turn with the phone. A touch of the map first, so that it isn't
# following already, and time for the sheet to get out of the way, taking the buttons with it.
drag $((w / 2)) $((h * 3 / 10)) $((w * 7 / 10)) $((h * 3 / 10))
sleep 3
tap "My location"
sleep 6
tap "My location"
sleep 6
shot 8 27-heading
tap "2D"
shot 6 28-heading-flat
tap "3D"
sleep 2
tap "My location"
sleep 3
tap "Map modes"
shot 4 2-modes
tap "Close"
sleep 2
tap "Search Maps"
sleep 5
# A point has one answer, whatever places have such numbers in their names.
letters "37.8080, -122.4177"
shot 5 22-coordinates
see "37.8080, -122.4177"
tap "Marked Location"
shot 15 23-point
# A pin can be given a name of one's own.
tap "More"
tap "Edit"
sleep 5
letters " Bench"
shot 4 29-edit
tap "Save"
shot 3 30-edited
see "Marked Location Bench"
tap "Close"
sleep 3
tap "Search Maps"
shot 5 3-search
letters "Golden Gate Bridge"
shot 6 4-typed
see "Golden Gate Bridge"
tap "San Francisco CA"
shot 15 5-place
drag $((w / 2)) $((h * 6 / 10)) $((w / 2)) $((h / 10))
shot 5 6-place-open
drag $((w / 2)) $((h / 8)) $((w / 2)) $((h * 6 / 10))
sleep 2
# The button for directions says how long the way takes, if Apple will tell.
dump
if grep -qF ' min"' "$out/ui.xml"; then tap " min"; else tap "Directions"; fi
shot 20 7-directions
adb shell cmd uimode night yes
shot 12 8-night
adb shell cmd uimode night no
sleep 5
tap "Start navigation"
shot 15 9-navigation
adb shell input keyevent BACK
shot 5 10-back
tap "Close"
sleep 2
tap "Close"
sleep 3
adb shell input swipe $((w / 2)) $((h * 3 / 10)) $((w / 2)) $((h * 3 / 10)) 1200
shot 8 11-pin
drag $((w / 2)) $((h * 55 / 100)) $((w / 2)) $((h * 95 / 100))
shot 4 12-low
tap "Close"
sleep 2
# The sheet stays as low as it was.
drag $((w / 2)) $((h * 93 / 100)) $((w / 2)) $((h * 2 / 10))
sleep 3
tap "Mark My Location"
shot 8 13-marked
drag $((w / 2)) $((h * 55 / 100)) $((w / 2)) $((h * 95 / 100))
shot 4 14-marked-low

# Android makes the screen anew when the size of its writing changes.
before=$(adb shell pidof $app || true)
adb shell settings put system font_scale 1.1
shot 20 15-again
[[ $(adb shell pidof $app || true) == "$before" ]] || echo "::warning::The app did not live through being made anew"

grep "ANR in $app" "$out/log.txt" && echo "::warning::The app did not answer in time"
if grep -A40 -E "FATAL EXCEPTION|Fatal signal" "$out/log.txt" | grep "$app"; then echo "::error::The app crashed"; exit 1; fi
exit $missed
