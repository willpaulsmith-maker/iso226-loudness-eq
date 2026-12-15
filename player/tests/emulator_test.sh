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
ffmpeg -nostdin -loglevel error -i "$D/t.wav" -c:a wavpack "$D/t.wv"   # Android can't: FFmpeg plays it
ls -la "$D"
adb install -r -g "$APK" || exit 1
adb shell appops set $PKG POST_NOTIFICATION allow >/dev/null 2>&1
adb shell mkdir -p /sdcard/Music
# name:decoder (0 FFmpeg first, 1 Android's first). WavPack goes in the app's own folder: Android doesn't count .wv
# as audio, so it isn't readable by path elsewhere (on a phone it comes through Open folder or Open with instead).
APPDIR=/sdcard/Android/data/$PKG/files
adb shell mkdir -p $APPDIR
for spec in t.flac:0 t.mp3:0 t.m4a:0 t.wav:0 t51.flac:0 t.wv:0 t.flac:1 t.wav:1 t.m4a:1 t51.flac:1; do
  f=${spec%%:*}; dec=${spec##*:}
  dir=/sdcard/Music; [ "$f" = t.wv ] && dir=$APPDIR
  adb push "$D/$f" $dir/$f >/dev/null
  case $f in *.flac) mt=audio/flac;; *.mp3) mt=audio/mpeg;; *.m4a) mt=audio/mp4;; *.wav) mt=audio/wav;; *.wv) mt=audio/x-wavpack;; esac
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
adb shell am force-stop $PKG
if [ $fails -eq 0 ]; then echo "ALL PASSED"; else echo "$fails FAILED"; adb logcat -d | grep -iE "ISO226|AndroidRuntime|AudioTrack|MediaCodec" | tail -60; fi
exit $fails
