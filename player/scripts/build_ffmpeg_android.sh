#!/bin/bash
# Static FFmpeg for ISO 226 Player on Android: audio decoding only (LGPL; no GPL parts, no network, no video).
#   build_ffmpeg_android.sh <ndk dir> [abi ...]   -> player/ffmpeg/<abi>/{include,lib}
# The same FFmpeg release as Surround Player and Surround Bridge.
set -euo pipefail
trap 'echo "build_ffmpeg_android.sh failed at line $LINENO"' ERR
VERSION=9.0.2
NDK=$1; shift
ABIS=("$@"); [ ${#ABIS[@]} -eq 0 ] && ABIS=(arm64-v8a armeabi-v7a x86_64)
API=29
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=${WORK:-$HERE/.ffbuild}
mkdir -p "$WORK"
TAR="$WORK/ffmpeg-$VERSION.tar.xz"
[ -f "$TAR" ] || curl -fL --proto '=https' --retry 3 -o "$TAR" "https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz"
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64

# Wanted components; only those this FFmpeg has are enabled (names change between releases).
DEC="aac aac_fixed aac_latm ac3 ac3_fixed eac3 alac als ape atrac3 atrac3p cook dca dsd_lsbf dsd_lsbf_planar dsd_msbf
     dsd_msbf_planar dst flac mlp truehd mp1 mp1float mp2 mp2float mp3 mp3float mp3adu mp3adufloat mp3on4 mp3on4float
     mpc7 mpc8 opus vorbis tak tta wavpack wmalossless wmapro wmav1 wmav2 wmavoice shorten amrnb amrwb ra_144 ra_288
     ralf qdm2 qdmc gsm gsm_ms adpcm_ima_wav adpcm_ms adpcm_ima_qt pcm_alaw pcm_mulaw pcm_f32be pcm_f32le pcm_f64be
     pcm_f64le pcm_s16be pcm_s16be_planar pcm_s16le pcm_s16le_planar pcm_s24be pcm_s24le pcm_s24le_planar pcm_s32be
     pcm_s32le pcm_s32le_planar pcm_s8 pcm_s8_planar pcm_u8 pcm_u16le pcm_u16be pcm_u24le pcm_u24be pcm_u32le
     pcm_u32be pcm_bluray pcm_dvd s302m sbc aptx aptx_hd ac4"
DMX="aac ac3 eac3 aiff amr ape asf asf_o caf dsf iff flac matroska mov mp3 mpc mpc8 ogg tak tta wav w64 wv truehd mlp
     dts dtshd shorten au wsaud xwma loas latm rm pcm_s16le pcm_s24le pcm_f32le sbc aptx aptx_hd mpegts mpegps avi
     gsm voc ac4"
PAR="aac aac_latm ac3 dca flac mlp mpegaudio opus vorbis tak gsm sbc ac4"

for ABI in "${ABIS[@]}"; do
  OUT=$HERE/ffmpeg/$ABI
  case $ABI in
    arm64-v8a)   ARCH=aarch64; CPU=armv8-a;  TRIPLE=aarch64-linux-android;     ASM=() ;;
    armeabi-v7a) ARCH=arm;     CPU=armv7-a;  TRIPLE=armv7a-linux-androideabi;  ASM=(--disable-asm) ;;
    x86_64)      ARCH=x86_64;  CPU=x86-64;   TRIPLE=x86_64-linux-android;      ASM=(--disable-x86asm) ;;
    *) echo "unknown ABI $ABI"; exit 1 ;;
  esac
  B=$WORK/build-$ABI
  rm -rf "$B"; mkdir -p "$B"
  tar -xf "$TAR" -C "$B" --strip-components 1
  cd "$B"
  pick() {   # the wanted names this FFmpeg has
    local have n
    have=" $(./configure "--list-$1" | tr -s ' \t\n' '   ') "
    for n in $2; do case "$have" in *" $n "*) echo "--enable-$3=$n" ;; esac; done
    return 0
  }
  ENABLE=($(pick decoders "$DEC" decoder) $(pick demuxers "$DMX" demuxer) $(pick parsers "$PAR" parser))
  ./configure --prefix="$OUT" --target-os=android --arch=$ARCH --cpu=$CPU --enable-cross-compile \
    --cc="$TC/bin/${TRIPLE}${API}-clang" --cxx="$TC/bin/${TRIPLE}${API}-clang++" \
    --nm="$TC/bin/llvm-nm" --ar="$TC/bin/llvm-ar" --ranlib="$TC/bin/llvm-ranlib" --strip="$TC/bin/llvm-strip" \
    --sysroot="$TC/sysroot" --enable-pic --enable-static --disable-shared \
    --disable-programs --disable-doc --disable-avdevice --disable-avfilter --disable-swscale --disable-network \
    --disable-debug --disable-everything --enable-zlib --enable-protocol=file \
    "${ASM[@]}" "${ENABLE[@]}" --extra-cflags="-O2 -fPIC" > "$WORK/configure-$ABI.log" 2>&1 \
    || { tail -40 "$WORK/configure-$ABI.log"; exit 1; }
  make -j"$(nproc)" > "$WORK/make-$ABI.log" 2>&1 || { tail -40 "$WORK/make-$ABI.log"; exit 1; }
  make install > /dev/null
  echo "$ABI: $(echo "${ENABLE[@]}" | tr ' ' '\n' | grep -c decoder) decoders, $(echo "${ENABLE[@]}" | tr ' ' '\n' | grep -c demuxer) demuxers"
  cd "$HERE"
done
