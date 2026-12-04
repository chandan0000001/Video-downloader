#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../../../.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK_VERSION="29.0.14206865"
NDK="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/$NDK_VERSION}"
WORK="${PULSE_NATIVE_WORK:-$ROOT/.native-build}"
VERSION="1.6.0"
SHA256="e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564"
mkdir -p "$WORK/src" "$WORK/webp"
cd "$WORK/src"
if [[ ! -f "libwebp-$VERSION.tar.gz" ]]; then
  curl -fL "https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-$VERSION.tar.gz" -o "libwebp-$VERSION.tar.gz"
fi
echo "$SHA256  libwebp-$VERSION.tar.gz" | sha256sum -c -
[[ -d "libwebp-$VERSION" ]] || tar -xzf "libwebp-$VERSION.tar.gz"

for ABI in arm64-v8a armeabi-v7a x86_64; do
  BUILD="$WORK/webp-$ABI"
  DEST="$ROOT/app/src/main/jniLibs/$ABI"
  cmake -S "$WORK/src/libwebp-$VERSION" -B "$BUILD" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-24 -DANDROID_NDK="$NDK" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$WORK/webp/install-$ABI" \
    -DBUILD_SHARED_LIBS=ON -DWEBP_LINK_STATIC=OFF \
    -DWEBP_BUILD_ANIM_UTILS=OFF -DWEBP_BUILD_CWEBP=OFF -DWEBP_BUILD_DWEBP=OFF \
    -DWEBP_BUILD_GIF2WEBP=OFF -DWEBP_BUILD_IMG2WEBP=OFF -DWEBP_BUILD_VWEBP=OFF \
    -DWEBP_BUILD_WEBPINFO=OFF -DWEBP_BUILD_LIBWEBPMUX=ON -DWEBP_BUILD_WEBPMUX=OFF \
    -DWEBP_BUILD_EXTRAS=OFF -DWEBP_BUILD_FUZZTEST=OFF \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" \
    -DCMAKE_PLATFORM_NO_VERSIONED_SONAME=ON
  cmake --build "$BUILD" --target install --parallel "${JOBS:-2}"
  mkdir -p "$DEST"
  STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
  for name in libsharpyuv.so libwebp.so libwebpdecoder.so libwebpdemux.so libwebpmux.so; do
    file=$(find "$WORK/webp/install-$ABI" -type f -name "$name" -print -quit)
    test -n "$file"
    cp "$file" "$DEST/$name"
    "$STRIP" --strip-unneeded "$DEST/$name"
  done
done
printf 'libwebp %s source SHA-256: %s\n' "$VERSION" "$SHA256" >> "$ROOT/app/src/main/cpp/DEPENDENCIES.txt"
