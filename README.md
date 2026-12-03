# PulseTube (`com.chandan.pulsetube`)

100% on-device Android media & music downloader (YouTube, YouTube Music, Instagram, and X / Twitter) built with **Kotlin**, **Jetpack Compose**, **Material 3**, and **`youtubedl-android`** (`yt-dlp` + `ffmpeg` + `aria2c`).

Everything runs strictly on the user's phone — zero server relay, zero quotas, and private on-device cookie handling.

## Key Features
- **100% On-Device Extraction & Merging:** Downloads `144p`–`4K 2160p` MP4 videos and extracts `MP3` (`128k`–`320k`), `M4A`, and `WAV` audio locally via embedded `FFmpeg` + `Aria2c`.
- **Try-Anonymous-First + Controlled In-App WebView Login:**
  - Public YouTube, YT Music, X, and public IG Reels/Posts download without any login.
  - Only when blocked by IG Stories/Highlights, Private accounts, Members-only videos, Age gates, or bot checks does PulseTube prompt for local sign-in.
  - Built-in WebView blocks `intent://`, `instagram://`, `vnd.youtube://`, and `twitter://` redirects so installed IG/YT APKs never hijack sign-in, and strips `; wv` from the User-Agent for Google login compatibility.
  - Cookies stay strictly inside app-private storage (`filesDir/cookies/`).
- **Edge-Case Handling:** Live/Premiere blocking, Members-only / Private / Age-restricted classification, Expired session detection, DRM/Copyright notices, Playlist batch selection, and automatic `.part`/temp cleanup on cancel/failure.
- **Share-to-Download (`ACTION_SEND`) & MediaStore Saving:** Share any link from YouTube/Instagram/X straight to PulseTube; completed files save directly to `/Movies/PulseTube`, `/Music/PulseTube`, or `/Pictures/PulseTube` with one-tap Play & OS Share.

## Build in Android Studio or CLI
```bash
./gradlew testDebugUnitTest assembleDebug
```
The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
