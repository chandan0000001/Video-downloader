# PulseTube

![PulseTube glass media artwork](app/src/main/res/drawable-nodpi/pulsetube_media_art.webp)

PulseTube is a native Android downloader for YouTube, YouTube Music, Instagram, and X. It uses Kotlin, Jetpack Compose, NewPipe, yt-dlp, and FFmpeg. The phone downloads and processes the media. Public X previews can use the FxTwitter and VxTwitter metadata services.

## Download PulseTube 1.1.4

GitHub Actions release publishing is temporarily unavailable because GitHub has locked the account due to a billing issue. The production-signed APKs are available directly from this repository while that is resolved. Choose the APK for your device's CPU architecture:

- [ARM64 APK](downloads/v1.1.4/pulsetube-arm64-v8a-1.1.4.apk)
- [32-bit ARM APK](downloads/v1.1.4/pulsetube-armeabi-v7a-1.1.4.apk)
- [x86-64 APK](downloads/v1.1.4/pulsetube-x86_64-1.1.4.apk)
- [SHA-256 checksums](downloads/v1.1.4/SHA256SUMS)

Download and verify the checksum before installing. Android may ask you to allow installation from the browser or file manager you used. This is a sideloaded APK, so install only if you trust this project. This version also makes **Pay now** available immediately in the Support QR dialog; choosing it opens Android’s UPI app chooser without a five-second wait.

- Paste or share a supported link to pick video quality, audio format, playlist entries, or Instagram and X post items.
- Public links usually start without sign-in. For account-restricted media, sign in within PulseTube or import cookies for an account that can access the content. Saved Netscape cookie jars are AES-GCM encrypted with an Android Keystore key. yt-dlp receives a short-lived plaintext copy in app-private cache only while it runs; it is deleted when the operation ends and stale copies are cleared at next launch.
- By default, downloads appear under `Movies/PulseTube`, `Music/PulseTube`, or `Pictures/PulseTube`. Choose a different location under **Settings → Download folder**. The new folder applies to downloads queued after you select it.

## How downloads work

![Animated download flow showing a link moving through preview, queue, transfer, processing, and saving](design/download-flow.gif)

### 1. Open a link and select media

```mermaid
flowchart TD
    Input["Paste or share a media link"] --> Validate["Validate the link and identify its source"]
    Validate -->|Unsupported| Invalid["Show a link or availability message"]
    Validate -->|Supported| Cache{"Recent public preview available?"}
    Cache -->|Yes| Pick["Show preview and format picker"]
    Cache -->|No| Source{"Which source?"}

    Source -->|YouTube or YouTube Music video| NewPipe["Try NewPipe for metadata and streams"]
    Source -->|YouTube playlist| Playlist["List entries with yt-dlp"]
    Source -->|Instagram public post or reel| Embed["Try the public Instagram embed"]
    Source -->|Instagram profile| Profile["Look up the public profile photo"]
    Source -->|X post| XMeta["Try VxTwitter, then FxTwitter metadata"]
    Source -->|Instagram Story, Highlight, or audio| YtDlp["Get media metadata with yt-dlp"]

    NewPipe -->|Preview ready| Pick
    Embed -->|Preview ready| Pick
    Profile -->|Photo found| Pick
    Playlist -->|Entries found| Pick
    XMeta -->|Preview ready| Pick
    NewPipe -->|Additional extraction needed| YtDlp
    Embed -->|Additional extraction needed| YtDlp
    XMeta -->|Additional extraction needed| YtDlp

    YtDlp -->|Preview ready| Pick
    YtDlp -->|Account access required| SignIn["Use eligible saved cookies or prompt for sign-in"]
    SignIn -->|Try again| YtDlp
    YtDlp -->|Live, DRM, unavailable, or request limited| Notice["Show the platform restriction or error"]
    Pick --> Confirm["Confirm a format and any selected items"]

    classDef result fill:#193449,stroke:#72BBE2,color:#F4FAFD
    class Pick,Confirm result
```

| Source | What you can choose |
| --- | --- |
| YouTube and YouTube Music | Available video quality or an audio export in MP3, M4A, or WAV |
| YouTube playlist | Individual entries from the preview. Each selected entry becomes a separate queue job. |
| Instagram | Available video, photo, profile photo, or supported Story and Highlight media. Select the items you want from a multi-item post. |
| X | Available video or photos. Select individual items when a post has multiple attachments. |

For public YouTube videos, the app can check available video and audio streams without loading the full watch page. It uses a compatibility lookup for links that need more formats or account access. The worker can reuse recent yt-dlp metadata from the preview to start the transfer. Successful public previews may be reused for up to five minutes. Instagram Stories and Highlights can use saved cookies on the first attempt. A saved session grants the app the same access the account already has on the platform.

### 2. Queue, transfer, and process

```mermaid
flowchart TD
    Confirm["Confirm media selection"] --> Record["Create a local record and capture format, items, network setting, and destination"]
    Record --> Ready{"Network requirement and a download slot available?"}
    Ready -->|Waiting| Queued["Keep the job in the WorkManager queue"]
    Queued --> Ready
    Ready -->|Yes| Mode{"What will the worker transfer?"}

    Mode -->|Selected items from a post| Items["Stage selected photos and videos"]
    Items -->|Item link expired| Refresh["Refresh the post and recover the selected item links"]
    Refresh --> Items
    Mode -->|Single media item with a direct link| HTTP["Download through OkHttp"]
    Mode -->|Single media item without a direct link| DLP["Download with yt-dlp"]

    HTTP -->|Small file or range unsupported| Single["Use one HTTP stream"]
    HTTP -->|Large file with valid byte ranges| Parallel["Write into one temporary file with up to four concurrent ranges"]
    HTTP -->|Eligible transfer failure| DLP
    HTTP -->|Server asks the app to wait| RetryLater["Show the server response in Downloads"]

    Single --> Process{"Media needs processing?"}
    Parallel --> Process
    Items --> Store["Save finished files"]
    DLP --> Process
    Process -->|Compatible stream-copy mux| AndroidMux["Android MediaExtractor + MediaMuxer"]
    Process -->|Android cannot handle this container| NativeMux["Minimal JNI FFmpeg packet-copy engine"]
    Process -->|Audio conversion or advanced fallback| Legacy["Bundled legacy FFmpeg runtime"]
    Process -->|File ready| Store
    AndroidMux --> Validate["Validate tracks and output"]
    NativeMux --> Validate
    Legacy --> Validate
    Validate --> Store

    classDef result fill:#173C38,stroke:#78D6BD,color:#F3FFFB
    class Store result
```

- The concurrency setting controls simultaneous jobs. **Wi-Fi only** requires an unmetered connection before a job can start.
- For separate YouTube tracks, the video and audio can transfer concurrently. The direct downloader validates byte ranges and can switch to a full stream when range requests fail. PulseTube sets no fixed bandwidth cap. Transfer speed depends on the media server, your connection, and your phone.
- Selected photos and videos from a post are staged before the app saves them. If a supported item link expires, the worker can request fresh links once and continue using the original selection.

### 3. Follow progress or recover from a stop

```mermaid
sequenceDiagram
    participant WM as WorkManager
    participant Worker as Download worker
    participant Engine as HTTP, yt-dlp, or FFmpeg
    participant UI as Downloads screen
    participant Android as Android notification

    WM->>Worker: Start the queued job
    Worker->>Engine: Transfer the selected media
    loop While a stage is active
        Engine-->>Worker: Report bytes, ETA, or stage changes
        par Show the current stage and available percentage
            Worker-->>UI: Update the download record
        and
            Worker-->>Android: Update the foreground notification
        end
    end
    alt Files saved
        Worker-->>UI: Mark saved and retain file links
        Worker-->>Android: Show completion
    else Android interrupts the job
        Worker-->>UI: Show waiting to resume
        WM->>Worker: Start a fresh attempt when scheduled again
    else Cancelled or failed
        Worker-->>UI: Show the result and remove temporary files
        Worker-->>Android: Dismiss the active notification
    end
```

The app shows separate stages for video, audio, processing, and saving. Percentages describe the active transfer or batch. A moving progress bar appears when the total is unknown or the app is processing or saving. **Retry** reopens the media preview so you can confirm a new attempt. Cancellation and invalid or corrupt inputs do not trigger another media-processing engine; fallback is limited to supported capability or native-load failures.

### 4. Save, open, and share

```mermaid
flowchart TD
    Ready["Finished media"] --> Destination{"Destination captured when queued"}
    Destination -->|Custom folder| Chosen["Write into the chosen folder with Android's Storage Access Framework"]
    Destination -->|Default folders| Type{"File type"}
    Type -->|Video| Video["Movies/PulseTube"]
    Type -->|Audio| Audio["Music/PulseTube"]
    Type -->|Photo| Photo["Pictures/PulseTube"]
    Video --> Saved["Store file URIs in the local download record"]
    Audio --> Saved
    Photo --> Saved
    Chosen --> Saved
    Saved --> Actions["Open or share from Downloads"]

    classDef result fill:#173C38,stroke:#78D6BD,color:#F3FFFB
    class Saved,Actions result
```

Use **Settings → Download folder → Choose folder** to grant access to a writable location. **Use default** restores the standard folders for future downloads. On Android 10 and later, PulseTube uses MediaStore for the default locations. Saved downloads remain accessible through their recorded file links.

## Support PulseTube

PulseTube is open source under the [MIT License](LICENSE). If you'd like to support development, scan the QR code below or open **Settings → Support** in the app. After five seconds, you can also tap **Open payment app** to open the same UPI destination.

<img src="app/src/main/res/drawable-nodpi/support_pulsetube_qr.png" alt="Support PulseTube QR code" width="340">

Reach the developer on [X as @Chandan87123804](https://x.com/Chandan87123804) or on [GitHub as chandan0000001](https://github.com/chandan0000001).

## Build and install

```bash
app/src/main/cpp/scripts/build-native-media.sh
app/src/main/cpp/scripts/build-webp-compat.sh
./gradlew app:testMediaTestUnitTest app:assembleOptimized
adb shell getprop ro.product.cpu.abilist
adb install -r app/build/outputs/apk/optimized/app-arm64-v8a-optimized.apk
```

The optimized local build uses the debug signing key and produces separate APKs for ARM64, 32-bit ARM, and x86-64. Install the APK for your device’s CPU architecture.

The current Android application ID is `com.pulsetube`. Android treats it as a separate app from the previous `com.chandan.pulsetube` ID, so its private database, settings, and cookies do not transfer. Keep the previous app installed until you have confirmed the new installation; shared downloads remain in their chosen storage location.

## Privacy and issue reporting

Cookies, download records, and settings stay on the device. PulseTube does not upload diagnostics or collect GitHub credentials. In **Settings → Contact the developer → Report an issue**, PulseTube opens the repository's issue form in your browser. Sign in to GitHub there, describe the issue yourself, and submit it when you are ready. No report is assembled or submitted in the background.

The yt-dlp executable is bundled with the signed app. PulseTube compares its installed file to the packaged resource using SHA-256 before initialization and replaces an unexpected runtime copy with the bundled one. There is no separate executable download/update channel; extractor updates ship inside signed PulseTube releases.

## GitHub app updates

Open **Settings → App updates → Check for updates**. PulseTube checks the latest public GitHub release, chooses the APK for the device, and downloads it if its version code is newer. It verifies the package name and signing certificate before offering to open Android's installer. yt-dlp updates ship inside those signed app releases.

```mermaid
flowchart TD
    Tag["Push a matching version tag"] --> Build["GitHub Actions tests and signs one APK per CPU architecture"]
    Build --> Release["Publish the APKs to GitHub Releases"]
    Check["Tap Check for updates"] --> Release
    Release --> Match{"Compatible APK with a newer version code?"}
    Match -->|Yes| Validate["Download and verify the app ID, version, and signing certificate"]
    Match -->|No| Status["Show up-to-date or release availability"]
    Validate -->|Verified| Installer["Install update opens the Android installer"]
    Validate -->|Verification failed| Fail["Show an update error"]
```

The [release workflow](.github/workflows/release.yml) builds three ABI APKs when a matching version tag such as `v1.1.3` is pushed. It requires these GitHub repository secrets: `PULSETUBE_KEYSTORE_B64`, `PULSETUBE_STORE_PASSWORD`, `PULSETUBE_KEY_ALIAS`, and `PULSETUBE_KEY_PASSWORD`. Set the public repository variable `PULSETUBE_SIGNING_CERT_SHA256` to the permanent certificate fingerprint. The workflow checks 16 KB ZIP alignment, v2/v3 APK signatures, and the expected certificate, then publishes `SHA256SUMS` beside the APKs. Keep two protected backups of the release keystore and never commit it.

The `debug` build uses `com.pulsetube.debug`; `mediaTest` uses `com.pulsetube.mediatest`. The local optimized build keeps the production ID `com.pulsetube` but uses the Android debug certificate for device testing. **Do not publish that optimized build.** The `release` build uses the permanent production key. Android will reject an update if the installed package has a different signing certificate; changing the test-installed debug certificate to the production certificate requires a planned migration before uninstalling, because uninstalling removes PulseTube's private data. Increment `versionCode` for each release.

Before distributing outside Google Play, register the verified developer identity, `com.pulsetube` package, and signing certificate in Android Developer Console when applicable. This is separate from Play Protect malware verdicts.
