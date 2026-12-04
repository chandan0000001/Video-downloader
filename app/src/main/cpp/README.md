# PulseTube native media bridge

`NativeMediaBridge` is a narrow JNI packet-copy muxer. It currently muxes one selected video track and one selected audio track without decoding. Android `MediaExtractor`/`MediaMuxer` stays first choice; the native bridge handles Android muxer capability failures; the bundled full FFmpeg runtime remains a last compatibility path. Audio conversions and metadata/cover-art editing still use the existing FFmpeg path.

## Reproducible build

Install Android NDK `29.0.14206865`, CMake, and the Android SDK platform/build tools configured by the project, then run:

```sh
app/src/main/cpp/scripts/build-native-media.sh
```

The script downloads FFmpeg 8.1.4 from `https://ffmpeg.org/releases/`, verifies SHA-256 `8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac`, and builds arm64-v8a, armeabi-v7a, and x86_64 with the NDK. It enables only local file I/O, selected MP4/WebM/MP3/WAV containers and parsers/codecs, static FFmpeg libraries, PIC, and 16 KB maximum ELF page alignment. It disables network protocols, programs, GPL and nonfree components. FFmpeg reports LGPL 2.1-or-later for this configuration. The bridge uses no SnapTube code or binaries.

The second script downloads WebP 1.6.0 from the official WebM project archive and verifies SHA-256 `e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564`. It rebuilds `libsharpyuv`, `libwebp`, `libwebpdecoder`, `libwebpdemux`, and `libwebpmux` with the same ABIs and 16 KB alignment. `LegacyRuntimeDependencies` stages these ABI-matched libraries over the corresponding 4 KB nested copies before launching the legacy FFmpeg process.

Build output under `cpp/ffmpeg` and `src/main/jniLibs` is generated and ignored. Run both scripts before packaging a release. CI does this explicitly. Review `DEPENDENCIES.txt` after a successful build. Keep the exact upstream source archive and configuration available for LGPL compliance and rebuilds.

## Current native coverage and limits

The first JNI operation copies packets to a container selected by the output extension. The extraction formats and output codec combinations are limited by this build's enabled FFmpeg demuxers, muxers, parsers, and Android's post-mux validator. It does not transcode, create MP3, embed artwork, isolate native crashes, or replace the legacy runtime. Those operations remain routed through the existing engine until independent tests and equivalent feature coverage exist.

The NDK r29 linker is asked for 16 KB ELF LOAD alignment; this is a build setting, not proof of runtime compatibility. The connected Samsung A33 is a 4 KB device. 16 KB runtime validation still requires a 16 KB emulator/device.
