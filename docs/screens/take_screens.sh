#!/bin/bash
# Screenshots of the four Android apps for the user manuals, on an emulator (.github/workflows/manual-screens.yml).
# Installs bin/*.apk, walks through each app's screens by tapping labels, and writes docs/img/android/*.png.
OUT=${1:-docs/img/android}
mkdir -p "$OUT"
D=$(mktemp -d)
W=$(adb shell wm size | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1 \2/p'); set -- $W; SW=${1:-1080}; SH=${2:-2400}
UI=""
dump() {   # (a failed dump leaves the old file behind: remove it first, and try again)
  for k in 1 2 3; do
    adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    UI=$(adb shell cat /sdcard/ui.xml 2>/dev/null); case "$UI" in *"<hierarchy"*) return 0;; esac; sleep 1
  done
  echo "  (couldn't read the screen)"; UI=""
}
bounds() { echo "$UI" | tr '>' '\n' | grep -m1 -F "text=\"$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'; }
tap() {   # tap the first label starting with $1
  local label="$1" b
  dump; b=$(bounds "$label"); set -- $b
  if [ -n "${1:-}" ]; then adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); sleep 1.2; return 0; fi
  echo "  (no \"$label\" on the screen)"; return 1
}
scroll_to() {   # scroll until the label starting with $1 is near the top
  local label="$1" b
  for i in $(seq 1 12); do
    dump; b=$(bounds "$label"); set -- $b
    if [ -n "${1:-}" ]; then
      local y=$(( ($2 + $4) / 2 )) top=$(( SH * 16 / 100 ))
      [ $y -gt $((top + 40)) ] && adb shell input swipe $((SW / 2)) $y $((SW / 2)) $top 1500 && sleep 1.2
      return 0
    fi
    adb shell input swipe $((SW / 2)) $((SH * 75 / 100)) $((SW / 2)) $((SH * 30 / 100)) 1200; sleep 0.8
  done
  echo "  (couldn't find \"$label\")"; return 1
}
top() { for i in 1 2 3 4; do adb shell input swipe $((SW / 2)) $((SH * 30 / 100)) $((SW / 2)) $((SH * 85 / 100)) 200; done; sleep 1; }
shot() { sleep 1.5; adb exec-out screencap -p > "$OUT/$1.png"; echo "  shot $1"; }
alive() {   # is $1 still running? if not, why
  if [ -z "$(adb shell pidof "$1" | tr -d '\r')" ]; then
    echo "  !! $1 is not running ($2)"; adb logcat -d -b crash | tail -40; adb logcat -d | grep -E "ANR in|FATAL|AndroidRuntime|F DEBUG|F libc" | tail -20
  fi
}
launch() { adb shell am force-stop "$1"; adb shell monkey -p "$1" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; }

for apk in bin/ISO226Loudness-Android.apk bin/ISO226Loudness-Android-Car.apk bin/HeadphoneVirtualiser-Android.apk bin/ISO226Player-Android.apk; do
  adb install -r -g "$apk" >/dev/null && echo "installed $apk"
done
for p in com.willpaulsmith.iso226loudness com.willpaulsmith.iso226loudness.car com.willpaulsmith.hpvirt com.willpaulsmith.iso226player; do
  adb shell pm grant $p android.permission.POST_NOTIFICATIONS 2>/dev/null
done
adb shell pm grant com.willpaulsmith.hpvirt android.permission.RECORD_AUDIO 2>/dev/null
adb shell pm grant com.willpaulsmith.iso226player android.permission.READ_MEDIA_AUDIO 2>/dev/null
adb shell settings put system screen_off_timeout 1800000
adb shell media volume --stream 3 --set 6 >/dev/null 2>&1

# ---------------------------------------------------------------- ISO 226 Loudness
echo "---- ISO 226 Loudness"
P=com.willpaulsmith.iso226loudness
launch $P
shot loud-settings
scroll_to "Curve"; shot loud-curve
scroll_to "Vinyl"; tap "Vinyl tone"; shot loud-vinyl
top; tap "About"; shot loud-about

echo "---- ISO 226 Loudness Car"
launch $P.car
scroll_to "Android Auto"; shot car-auto

# ---------------------------------------------------------------- Headphone Virtualiser
echo "---- Headphone Virtualiser"
P=com.willpaulsmith.hpvirt
launch $P
shot hpv-top
scroll_to "Headphone virtualisation"; shot hpv-modelled
tap "Measured: full"; sleep 2; scroll_to "Room model"; shot hpv-measured
tap "Modelled: a head"
scroll_to "Loudness (ISO 226)"; tap "Loudness compensation"; scroll_to "Loudness (ISO 226)"; shot hpv-loudness
scroll_to "Vinyl feel"; tap "Vinyl feel (before"; scroll_to "Vinyl feel"; shot hpv-vinyl
top; tap "About"; shot hpv-about

# ---------------------------------------------------------------- ISO 226 Player
echo "---- ISO 226 Player"
P=com.willpaulsmith.iso226player
mkdir -p "$D/lib"
titles=("Harbour Lights" "Slow Tide" "Paper Lanterns" "Northern Line" "Glass Orchard" "The Long Field" "Copper Sky" \
        "Low Sun" "Willow Street" "Night Ferry" "Salt and Cedar" "Last Light")
artists=("The Quiet Hours" "Mara Lind" "The Quiet Hours" "Eastbound" "Mara Lind" "Eastbound")
albums=("Coastline" "Field Notes" "Coastline" "Night Crossing" "Field Notes" "Night Crossing")
types=(linear radial circular spiral linear radial)
for a in 0 1 2 3 4 5; do
  ffmpeg -nostdin -loglevel error -f lavfi -i "gradients=s=800x800:seed=$((a * 7 + 3)):type=${types[$a]}:nb_colors=3" -frames:v 1 -q:v 3 "$D/cover$a.jpg"
done
for n in $(seq 0 11); do
  a=$((n % 6)); f=$((110 + n * 15))
  ffmpeg -nostdin -y -loglevel error -f lavfi -i "sine=f=$f:d=200,volume=0.05" -ac 2 -ar 44100 -sample_fmt s16 -c:a flac "$D/t.flac"
  ffmpeg -nostdin -loglevel error -i "$D/t.flac" -i "$D/cover$a.jpg" -map 0 -map 1 -c copy -disposition:v attached_pic \
    -metadata title="${titles[$n]}" -metadata artist="${artists[$a]}" -metadata album="${albums[$a]}" \
    -metadata track=$((n / 6 + 1)) "$D/lib/$(printf %02d $n).flac"
done
adb shell mkdir -p /sdcard/Music/demo
adb push "$D/lib/." /sdcard/Music/demo/ >/dev/null
adb shell content call --method scan_volume --uri content://media --arg external_primary >/dev/null 2>&1
sleep 5
adb logcat -c
launch $P
tap "Library"; sleep 2; tap "Phone's music"; sleep 3; shot player-library
tap "Harbour Lights"; sleep 4
tap "Playing"; sleep 3; shot player-playing
# the rest without playback (a playing screen keeps changing, which upsets the screen reader)
adb shell am force-stop $P; launch $P
tap "Sound"; sleep 1; shot player-sound
tap "Measured: full"; sleep 2; alive $P "after Measured"; scroll_to "Headphone virtualiser"; shot player-measured
dump; echo "$UI" | tr '>' '\n' | grep -F 'text="Modelled: a head' | sed -n 's/.*\(bounds="[^"]*"\).*/  Modelled radio: \1/p'
tap "Modelled: a head"; sleep 3; alive $P "after Modelled"
echo "  in front: $(adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity|topResumedActivity' | tr -s ' ')"
adb exec-out screencap -p > "$OUT/zz-debug-1-after-modelled.png"
for k in 2 3 4; do
  adb shell input swipe $((SW / 2)) $((SH * 75 / 100)) $((SW / 2)) $((SH * 30 / 100)) 1200; sleep 1.5
  echo "  after swipe $k: $(adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity' | tr -s ' ')"
  adb exec-out screencap -p > "$OUT/zz-debug-$k-swipe.png"
done
adb logcat -d | grep -E "ActivityTaskManager|ActivityManager: (Start|Kill)|START u0|WindowManager.*(home|Home)|Launcher" | tail -12
adb logcat -d | grep -E "ActivityTaskManager|ActivityManager: (Start|Kill)|Displayed|START u0" | tail -8
scroll_to "Loudness (ISO 226)"; tap "Loudness compensation"; scroll_to "Loudness (ISO 226)"; shot player-loudness
scroll_to "Vinyl feel"; tap "Vinyl feel (shapes"; scroll_to "Vinyl feel"; shot player-vinyl
scroll_to "Decoder"; shot player-decoder
top; tap "About"; shot player-about
alive $P "at the end"
adb logcat -d | grep -E "ISO226Player" | grep -vE "diag:" | tail -30
adb shell am force-stop $P
ls -la "$OUT"
