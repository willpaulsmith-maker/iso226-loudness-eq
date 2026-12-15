#!/bin/bash
# Plays test files on an Android emulator through ISO 226 Player ("Open with") and checks, from the player's own log,
# that the audio is decoded, processed and played: the output plays, its position moves, and the level isn't silent.
# bash emulator_test.sh <apk>      (needs adb with one emulator, and ffmpeg)
set -u
APK=$1
PKG=com.willpaulsmith.iso226player
D=$(mktemp -d)
fails=0
# test files: 10 s, 440 Hz left / 660 Hz right at -12 dBFS
ffmpeg -nostdin -loglevel error -f lavfi -i "sine=f=440:d=10,volume=0.25" -f lavfi -i "sine=f=660:d=10,volume=0.25" \
  -filter_complex "[0][1]join=inputs=2:channel_layout=stereo" -ar 44100 "$D/t.wav"
ffmpeg -nostdin -loglevel error -i "$D/t.wav" -c:a flac "$D/t.flac"
ffmpeg -nostdin -loglevel error -i "$D/t.wav" -c:a libmp3lame -b:a 192k "$D/t.mp3" || ffmpeg -nostdin -loglevel error -i "$D/t.wav" "$D/t.mp3"
ffmpeg -nostdin -loglevel error -i "$D/t.wav" -c:a aac -b:a 192k "$D/t.m4a"
ffmpeg -nostdin -loglevel error -f lavfi -i "sine=f=300:d=10,volume=0.25" -ac 6 -c:a flac "$D/t51.flac"
# WavPack in Matroska: Android reads the container (so the file is readable as audio) but has no WavPack decoder, so
# the player hands it to FFmpeg (and with FFmpeg first, FFmpeg plays it straight away)
ffmpeg -nostdin -loglevel error -i "$D/t.wav" -c:a wavpack "$D/t_wv.mka"
ls -la "$D"
adb install -r -g "$APK" || exit 1
adb shell appops set $PKG POST_NOTIFICATION allow >/dev/null 2>&1
adb shell mkdir -p /sdcard/Music
# name:decoder (0 FFmpeg first, 1 Android's first)
for spec in t.flac:0 t.mp3:0 t.m4a:0 t.wav:0 t51.flac:0 t_wv.mka:0 t.flac:1 t.wav:1 t.m4a:1 t51.flac:1 t_wv.mka:1; do
  f=${spec%%:*}; dec=${spec##*:}
  dir=/sdcard/Music
  adb push "$D/$f" $dir/$f >/dev/null
  case $f in *.flac) mt=audio/flac;; *.mp3) mt=audio/mpeg;; *.m4a) mt=audio/mp4;; *.wav) mt=audio/wav;; *.mka) mt=audio/x-matroska;; esac
  adb shell am force-stop $PKG
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -t $mt -d file://$dir/$f --ei decoder $dec -n $PKG/.MainActivity >/dev/null
  sleep 9
  LOG=$(adb logcat -d -s ISO226Player:V)
  echo "---- $f ($([ $dec = 0 ] && echo "FFmpeg first" || echo "Android's decoders first"))"
  echo "$LOG" | grep -E "format|diag:|playback|Exception|decoder|output:" | tail -8
  last=$(echo "$LOG" | grep "diag:" | tail -1)
  played=$(echo "$last" | sed -n 's/.*played \([0-9.]*\) s.*/\1/p')
  if echo "$last" | grep -q "output playing" && echo "$last" | grep -q "out -" && \
     awk -v p="${played:-0}" 'BEGIN { exit !(p >= 2.0) }'; then
    echo "  ok    $f ($(echo "$last" | sed -n 's/.*diag: \([A-Za-z]*\) decoder.*/\1/p')): playing, ${played} s played, $(echo "$last" | sed -n 's/.*\(in [^;]*\).*/\1/p')"
  else
    echo "  FAIL  $f: ${last:-no diagnostics in the log}"
    fails=$((fails + 1))
  fi
done
# ---- the screen while playing: taps must be answered, nothing may stall the main thread
echo "---- screen responsiveness while playing"
adb shell am force-stop $PKG
adb logcat -c
adb shell am start -a android.intent.action.VIEW -t audio/flac -d file:///sdcard/Music/t.flac --ei decoder 0 -n $PKG/.MainActivity >/dev/null
sleep 4
W=$(adb shell wm size | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1 \2/p'); set -- $W; SW=${1:-1080}; SH=${2:-2400}
for k in 1 2 3 4 5 6; do adb shell input tap $((SW / 8 * (k % 4 * 2 + 1))) $((SH / 40 * 3)); sleep 0.7; done   # the tabs
adb shell input tap $((SW / 2)) $((SH / 2)); sleep 3
PID=$(adb shell pidof $PKG | tr -d '\r')
LOG=$(adb logcat -d)
skipped=$(echo "$LOG" | grep -c "Skipped [0-9]* frames")
anr=$(echo "$LOG" | grep -E "ANR in $PKG|Input dispatching timed out" | head -3)
echo "$LOG" | grep -E "Skipped [0-9]* frames|ANR in|Input dispatching timed out|Davey" | head -10
# the main thread's stack (the emulator image allows root)
adb root >/dev/null 2>&1; sleep 2
PID=$(adb shell pidof $PKG | tr -d '\r')
if [ -n "$PID" ]; then
  adb shell kill -3 $PID; sleep 3
  T=$(adb shell 'ls -t /data/anr/ 2>/dev/null | head -1' | tr -d '\r')
  [ -n "$T" ] && adb shell cat /data/anr/$T | awk '/^"main"/,/^$/' | head -40
fi
if [ -n "$anr" ] || [ "$skipped" -gt 5 ]; then echo "  FAIL  screen: ${anr:-$skipped stalls of the screen}"; fails=$((fails + 1)); else echo "  ok    screen: answered every tap ($skipped stalls)"; fi
adb shell am force-stop $PKG
if [ $fails -eq 0 ]; then echo "ALL PASSED"; else echo "$fails FAILED"; adb logcat -d | grep -iE "ISO226|AndroidRuntime|AudioTrack|MediaCodec" | tail -60; fi
exit $fails
