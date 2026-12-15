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
cp "$D/t.flac" "$D/t44_heavy.flac"
# high resolution: 24-bit 96 and 192 kHz stereo, 96 and 192 kHz 5.1
for r in 96000 192000; do
  ffmpeg -nostdin -loglevel error -f lavfi -i "sine=f=440:d=10:r=$r,volume=0.25" -f lavfi -i "sine=f=660:d=10:r=$r,volume=0.25" \
    -filter_complex "[0][1]join=inputs=2:channel_layout=stereo" -sample_fmt s32 -ar $r -c:a flac "$D/t$((r / 1000)).flac"
  # 5.1 music-like (compresses like real recordings), and 5.1 noise (incompressible: FLAC's worst case)
  ffmpeg -nostdin -loglevel error -f lavfi -i "sine=f=300:d=10:r=$r,volume=0.25" -f lavfi -i "anoisesrc=d=10:c=pink:r=$r:a=0.02" \
    -filter_complex "[0][1]amix=inputs=2:normalize=0,asplit=6[a][b][c][d][e][f];[a][b][c][d][e][f]join=inputs=6:channel_layout=5.1" \
    -sample_fmt s32 -ar $r -c:a flac "$D/t$((r / 1000))_51.flac"
  ffmpeg -nostdin -loglevel error -f lavfi -i "anoisesrc=d=10:c=pink:r=$r:a=0.2" -filter_complex "[0]asplit=6[a][b][c][d][e][f];[a][b][c][d][e][f]join=inputs=6:channel_layout=5.1" \
    -sample_fmt s32 -ar $r -c:a flac "$D/t$((r / 1000))_51noise.flac"
done
ls -la "$D"
adb install -r -g "$APK" || exit 1
adb shell appops set $PKG POST_NOTIFICATION allow >/dev/null 2>&1
adb shell mkdir -p /sdcard/Music
# name:decoder (0 FFmpeg first, 1 Android's first)
# name:decoder[:options] (decoder 0 FFmpeg first, 1 Android's first; options, joined by +: heavy = large room,
# loudness, vinyl with wow; brir = the measured room model, BRIR convolution)
for spec in t44_heavy.flac:0:heavy t.flac:0 t.mp3:0 t.m4a:0 t.wav:0 t51.flac:0 t_wv.mka:0 t.flac:1 t.wav:1 t.m4a:1 t51.flac:1 t_wv.mka:1 \
            t96.flac:0 t192.flac:0 t96_51.flac:0 t192_51.flac:0 t192.flac:1 t96_51noise.flac:0 t192_51noise.flac:0 \
            t96_51.flac:0:heavy t192_51.flac:0:heavy t44_heavy.flac:0:heavy \
            t.flac:0:brir t.mp3:1:brir t51.flac:0:brir t96_51.flac:0:heavy+brir t192_51.flac:0:heavy+brir t192.flac:0:brir \
            t44_heavy.flac:0:heavy+brir; do
  f=${spec%%:*}; rest=${spec#*:}; dec=${rest%%:*}; opts=; [ "$rest" != "$dec" ] && opts=${rest#*:}
  heavy=false; model=0
  case "+$opts+" in *+heavy+*) heavy=true;; esac
  case "+$opts+" in *+brir+*) model=1;; esac
  dir=/sdcard/Music
  adb push "$D/$f" $dir/$f >/dev/null
  case $f in *.flac) mt=audio/flac;; *.mp3) mt=audio/mpeg;; *.m4a) mt=audio/mp4;; *.wav) mt=audio/wav;; *.mka) mt=audio/x-matroska;; esac
  adb shell am force-stop $PKG
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -t $mt -d file://$dir/$f --ei decoder $dec --ez heavy $heavy --ei model $model -n $PKG/.MainActivity >/dev/null
  sleep 9
  PID=$(adb shell pidof $PKG | tr -d '\r')
  cpu=$(adb shell top -b -n 1 -H -p $PID 2>/dev/null | awk '/ decode /{print $9 "%"; exit}')
  LOG=$(adb logcat -d -s ISO226Player:V)
  echo "---- $f ($([ $dec = 0 ] && echo "FFmpeg first" || echo "Android's decoders first")$($heavy && echo ", large room + loudness + vinyl")$([ $model = 1 ] && echo ", measured room (BRIR)"))"
  echo "$LOG" | grep -E "format|diag:|playback|Exception|decoder|output:|brir:" | tail -9
  last=$(echo "$LOG" | grep "diag:" | tail -1)
  played=$(echo "$last" | sed -n 's/.*played \([0-9.]*\) s.*/\1/p')
  under=$(echo "$last" | sed -n 's/.*, \([0-9]*\) underruns.*/\1/p')
  brirok=true
  [ $model = 1 ] && ! echo "$LOG" | grep -q "brir: Built in" && brirok=false   # the set reached the engine
  if $brirok && echo "$last" | grep -q "output playing" && echo "$last" | grep -q "out -" && [ "${under:-99}" -le 2 ] && \
     awk -v p="${played:-0}" 'BEGIN { exit !(p >= 3.0) }'; then
    echo "  ok    $f ($(echo "$last" | sed -n 's/.*diag: \([A-Za-z]*\) decoder.*/\1/p')): playing, ${played} s played, $(echo "$last" | sed -n 's/.*\(in [^;]*\).*/\1/p'), ${under} underruns, decode thread ${cpu:-?} CPU, $(echo "$last" | sed -n 's/.*output playing, \([0-9]*\) Hz.*/\1/p') Hz"
  else
    echo "  FAIL  $f: ${last:-no diagnostics in the log}"
    adb logcat -d | grep -iE "AndroidRuntime|F DEBUG|F libc|ISO226" | grep -vE "diag:" | tail -20
    adb root >/dev/null 2>&1; sleep 3; adb wait-for-device   # root only for the dump: files copied as root aren't readable
    P2=$(adb shell pidof $PKG | tr -d '\r')
    if [ -n "$P2" ]; then
      adb shell kill -3 $P2; sleep 3
      T=$(adb shell 'ls -t /data/anr/ 2>/dev/null | head -1' | tr -d '\r')
      echo "  main thread:"; [ -n "$T" ] && adb shell cat /data/anr/$T | awk '/^"main"/,/^$/' | grep -E "^  at |^  - |^\"main|state=" | head -40
      echo "  other app threads not waiting:"; [ -n "$T" ] && adb shell cat /data/anr/$T | grep -E '^"' | grep -vE "Waiting|Sleeping|Native" | head -10
    else
      echo "  (the app isn't running)"
    fi
    adb unroot >/dev/null 2>&1; sleep 3; adb wait-for-device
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
# the room size, on the Playing tab, several times (two copies of it once froze the screen)
adb shell input tap $((SW / 8)) $((SH / 40 * 3)); sleep 1
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; UIR=$(adb shell cat /sdcard/ui.xml)
for name in Large Small Medium Large; do
  b=$(echo "$UIR" | tr '>' '\n' | grep -m1 "text=\"$name\"" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  set -- $b; [ -n "${1:-}" ] && adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )) && echo "  tapped $name"; sleep 1
done
adb shell input tap $((SW / 2)) $((SH / 2)); sleep 3
PID=$(adb shell pidof $PKG | tr -d '\r')
LOG=$(adb logcat -d)
skipped=$(echo "$LOG" | grep -c "Skipped [0-9]* frames")
anr=$(echo "$LOG" | grep -E "ANR in $PKG|Input dispatching timed out" | head -3)
echo "$LOG" | grep -E "Skipped [0-9]* frames|ANR in|Input dispatching timed out|Davey" | head -10
echo "$LOG" | grep -A14 "ISO226Player: stall:" | grep -E "stall:|  at (com\\.willpaulsmith|android\\.(media|widget|graphics|app\\.Notif))|stuck about" | head -30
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

# ---- like a phone: a library of 200 FLAC tracks with large embedded covers, played from the Library tab
echo "---- library of 200 tracks with covers, played from the Library tab"
ffmpeg -nostdin -loglevel error -f lavfi -i "mandelbrot=s=3000x3000" -frames:v 1 -q:v 3 "$D/cover.jpg"
ffmpeg -nostdin -loglevel error -f lavfi -i "sine=f=440:d=30,volume=0.25" -ac 2 -c:a flac "$D/base.flac"
mkdir -p "$D/lib"
for n in $(seq 1 200); do
  ffmpeg -nostdin -loglevel error -i "$D/base.flac" -i "$D/cover.jpg" -map 0 -map 1 -c copy -disposition:v attached_pic \
    -metadata title="Song $n" -metadata artist="Artist $((n % 7))" -metadata album="Album $((n / 12))" -metadata track=$((n % 12 + 1)) \
    "$D/lib/song$n.flac"
done
adb shell mkdir -p /sdcard/Music/lib
adb push "$D/lib/." /sdcard/Music/lib/ >/dev/null
adb shell content call --method scan_volume --uri content://media --arg external_primary >/dev/null 2>&1 || \
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/lib >/dev/null
sleep 5
echo "  media library: $(adb shell content query --uri content://media/external/audio/media --projection _id | grep -c Row) tracks"
adb shell am force-stop $PKG
adb logcat -c
adb shell am start -n $PKG/.MainActivity >/dev/null
sleep 5
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
UI=$(adb shell cat /sdcard/ui.xml)
# the Library tab, then the first song
tap_text() { local b; b=$(echo "$UI" | tr '>' '\n' | grep -m1 "text=\"$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'); set -- $b; [ -n "${1:-}" ] && adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); }
tap_text "Library"; sleep 3
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; UI=$(adb shell cat /sdcard/ui.xml)
tap_text "Song "; sleep 6
for k in 1 2 3 4 5 6 7 8; do adb shell input tap $((SW / 8 * (k % 4 * 2 + 1))) $((SH / 40 * 3)); sleep 0.8; done
adb shell input swipe $((SW / 2)) $((SH / 2)) $((SW / 2)) $((SH / 4)) 300; sleep 2
LOG=$(adb logcat -d)
echo "$LOG" | grep -E "ISO226Player: (format|diag)" | tail -3
echo "$LOG" | grep -A14 "ISO226Player: stall:" | grep -E "stall:|  at (com\\.willpaulsmith|android\\.(media|widget|graphics|app\\.Notif))|stuck about" | head -30
echo "$LOG" | grep -E "Skipped [0-9]* frames|ANR in|Input dispatching timed out|Davey|TransactionTooLarge|OutOfMemory|FATAL" | head -12
PID=$(adb shell pidof $PKG | tr -d '\r')
echo "  threads by CPU:"; adb shell top -b -n 1 -H -p $PID 2>/dev/null | head -14 | tail -8
skipped=$(echo "$LOG" | grep -c "Skipped [0-9]* frames")
anr=$(echo "$LOG" | grep -E "ANR in $PKG|Input dispatching timed out" | head -3)
if [ -n "$PID" ]; then
  adb shell kill -3 $PID; sleep 3
  T=$(adb shell 'ls -t /data/anr/ 2>/dev/null | head -1' | tr -d '\r')
  [ -n "$T" ] && adb shell cat /data/anr/$T | awk '/^"main"/,/^$/' | grep -E "^  at |^\"main" | head -25
fi
if [ -n "$anr" ] || [ "$skipped" -gt 5 ]; then echo "  FAIL  library screen: ${anr:-$skipped stalls of the screen}"; fails=$((fails + 1)); else echo "  ok    library screen: answered every tap ($skipped stalls)"; fi
adb shell am force-stop $PKG
if [ $fails -eq 0 ]; then echo "ALL PASSED"; else echo "$fails FAILED"; adb logcat -d | grep -iE "ISO226|AndroidRuntime|AudioTrack|MediaCodec" | tail -60; fi
exit $fails
