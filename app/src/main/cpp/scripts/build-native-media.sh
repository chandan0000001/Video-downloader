#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../../../.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK_VERSION="29.0.14206865"
NDK="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/$NDK_VERSION}"
WORK="${PULSE_NATIVE_WORK:-$ROOT/.native-build}"
FFMPEG_VERSION="8.1.4"
FFMPEG_SHA256="8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac"
mkdir -p "$WORK/src" "$WORK/out"
cd "$WORK/src"
if [[ ! -f "ffmpeg-$FFMPEG_VERSION.tar.xz" ]]; then
  curl -fL "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" -o "ffmpeg-$FFMPEG_VERSION.tar.xz"
fi
echo "$FFMPEG_SHA256  ffmpeg-$FFMPEG_VERSION.tar.xz" | sha256sum -c -
[[ -d "ffmpeg-$FFMPEG_VERSION" ]] || tar -xf "ffmpeg-$FFMPEG_VERSION.tar.xz"

for ABI in arm64-v8a armeabi-v7a x86_64; do
  case "$ABI" in
    arm64-v8a) TRIPLE=aarch64-linux-android; HOST=aarch64-linux-android; ARCH=aarch64; CPU=armv8-a ;;
    armeabi-v7a) TRIPLE=armv7a-linux-androideabi; HOST=arm-linux-androideabi; ARCH=arm; CPU=armv7-a ;;
    x86_64) TRIPLE=x86_64-linux-android; HOST=x86_64-linux-android; ARCH=x86_64; CPU=x86-64 ;;
  esac
  API=24
  TOOL="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
  DEST="$ROOT/app/src/main/cpp/ffmpeg/$ABI"
  BUILD="$WORK/build-$ABI"
  mkdir -p "$DEST/include" "$DEST/lib" "$BUILD"
  cd "$BUILD"
  "$WORK/src/ffmpeg-$FFMPEG_VERSION/configure" \
    --prefix="$DEST" --target-os=android --arch="$ARCH" --cpu="$CPU" --cc="$TOOL/$TRIPLE$API-clang" \
    --cxx="$TOOL/$TRIPLE$API-clang++" --ar="$TOOL/llvm-ar" --ranlib="$TOOL/llvm-ranlib" \
    --strip="$TOOL/llvm-strip" --nm="$TOOL/llvm-nm" --enable-cross-compile --cross-prefix="$TOOL/$TRIPLE-" \
    --sysroot="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot" --enable-pic --enable-small \
    --disable-programs --disable-doc --disable-debug --disable-network --disable-autodetect \
    --disable-avdevice --disable-avfilter --disable-swscale --disable-swresample \
    --disable-x86asm \
    --disable-everything --enable-avformat --enable-avcodec --enable-avutil --enable-protocol=file \
    --enable-demuxer=mov,matroska,mp3,wav,aac,ogg --enable-muxer=mp4,webm,mp3,wav,ipod \
    --enable-parser=h264,hevc,aac,opus,vp9,vp8,vorbis,mpegaudio,mpeg4video,av1 \
    --enable-encoder=pcm_s16le,aac --enable-decoder=aac,pcm_s16le,pcm_s24le,pcm_f32le \
    --enable-static --disable-shared --extra-cflags="-O2 -fPIC -fvisibility=hidden" \
    --extra-ldflags="-Wl,-z,max-page-size=16384" --disable-gpl --disable-nonfree
  if [[ "${CLEAN_NATIVE:-0}" == "1" ]]; then make clean; fi
  make -j"${JOBS:-2}" libavformat/libavformat.a libavcodec/libavcodec.a libavutil/libavutil.a
  make install-libs
  make install-headers
  cmake -S "$ROOT/app/src/main/cpp" -B "$WORK/cmake-$ABI" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$API" -DANDROID_NDK="$NDK" \
    -DCMAKE_BUILD_TYPE=Release
  cmake --build "$WORK/cmake-$ABI" --parallel "${JOBS:-2}"
  mkdir -p "$ROOT/app/src/main/jniLibs/$ABI"
  cp "$WORK/cmake-$ABI/libpulsemedia.so" "$ROOT/app/src/main/jniLibs/$ABI/libpulsemedia.so"
  cd "$WORK/src"
done

printf 'FFmpeg %s source SHA-256: %s\nNDK: %s\nABIs: arm64-v8a armeabi-v7a x86_64\n' "$FFMPEG_VERSION" "$FFMPEG_SHA256" "$NDK_VERSION" > "$ROOT/app/src/main/cpp/DEPENDENCIES.txt"
printf 'Build completed. Review ELF LOAD alignment and package with zipalign -P 16 before distribution.\n'
