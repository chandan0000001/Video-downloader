package com.pulsetube

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.pulsetube.core.cookies.CookieVault
import com.pulsetube.core.engine.DownloadConcurrencyGate
import com.pulsetube.core.engine.DownloadController
import com.pulsetube.core.engine.EngineDiagnostics
import com.pulsetube.core.engine.EngineReadinessGate
import com.pulsetube.core.engine.EngineState
import com.pulsetube.core.engine.MediaEngineId
import com.pulsetube.core.engine.MediaExtractor
import com.pulsetube.core.storage.PulseDatabase
import com.pulsetube.core.storage.SettingsStore
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.security.MessageDigest

class PulseTubeApp : Application() {

    companion object {
        const val CHANNEL_DOWNLOADS = "pulsetube_downloads"
    }

    lateinit var cookieVault: CookieVault
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var database: PulseDatabase
        private set
    internal lateinit var mediaExtractor: MediaExtractor
        private set
    lateinit var downloadController: DownloadController
        private set

    val ytDlpEngine = EngineReadinessGate(MediaEngineId.YT_DLP) { state, category ->
        EngineDiagnostics.report(this, MediaEngineId.YT_DLP, "initialize", state, category)
    }
    val legacyFfmpegEngine = EngineReadinessGate(MediaEngineId.LEGACY_FFMPEG) { state, category ->
        EngineDiagnostics.report(this, MediaEngineId.LEGACY_FFMPEG, "initialize", state, category)
    }
    val nativeMediaEngine = EngineReadinessGate(MediaEngineId.NATIVE_MEDIA) { state, category ->
        EngineDiagnostics.report(this, MediaEngineId.NATIVE_MEDIA, "initialize", state, category)
    }

    suspend fun awaitYtDlpReady() = ytDlpEngine.await {
        val bundledExecutable = resources.openRawResource(com.yausername.youtubedl_android.R.raw.ytdlp)
            .use(::sha256)
        val runtimeExecutable = File(noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        if (runtimeExecutable.isFile && !sha256(runtimeExecutable).contentEquals(bundledExecutable)) {
            check(runtimeExecutable.delete()) { "Could not replace the unverified yt-dlp runtime." }
        }
        YoutubeDL.getInstance().init(this)
        check(runtimeExecutable.isFile && sha256(runtimeExecutable).contentEquals(bundledExecutable)) {
            "Bundled yt-dlp integrity verification failed."
        }
    }

    suspend fun awaitLegacyFfmpegReady() = legacyFfmpegEngine.await { com.yausername.ffmpeg.FFmpeg.getInstance().init(this) }

    suspend fun awaitNativeMediaReady() = nativeMediaEngine.await { com.pulsetube.core.engine.NativeMediaBridge.initialize() }

    private fun sha256(file: File): ByteArray = file.inputStream().use(::sha256)

    private fun sha256(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        cookieVault = CookieVault(this)
        settingsStore = SettingsStore(this)
        database = PulseDatabase(this)
        mediaExtractor = MediaExtractor(this, cookieVault, cacheDir, ::awaitYtDlpReady)
        downloadController = DownloadController(this)

        DownloadConcurrencyGate.updateLimit(settingsStore.settings.value.maxConcurrentDownloads)

        EngineDiagnostics.report(this, MediaEngineId.NEW_PIPE, "lazy_init", EngineState.NOT_REQUESTED, null)
        EngineDiagnostics.report(this, MediaEngineId.YT_DLP, "lazy_init", EngineState.NOT_REQUESTED, null)
        EngineDiagnostics.report(this, MediaEngineId.QUICK_JS, "yt_dlp_optional_runtime", EngineState.NOT_REQUESTED, null)
        EngineDiagnostics.report(this, MediaEngineId.DIRECT_HTTP, "stateless", EngineState.READY, null)
        EngineDiagnostics.report(this, MediaEngineId.ANDROID_MEDIA, "capability_probe_on_demand", EngineState.READY, null)
        EngineDiagnostics.report(this, MediaEngineId.NATIVE_MEDIA, "lazy_init", EngineState.NOT_REQUESTED, null)
        EngineDiagnostics.report(this, MediaEngineId.LEGACY_FFMPEG, "lazy_init", EngineState.NOT_REQUESTED, null)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_DOWNLOADS,
                "PulseTube Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time on-device download and FFmpeg merge progress"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }
}
