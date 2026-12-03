package com.chandan.pulsetube

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.chandan.pulsetube.core.cookies.CookieVault
import com.chandan.pulsetube.core.engine.DownloadConcurrencyGate
import com.chandan.pulsetube.core.engine.DownloadController
import com.chandan.pulsetube.core.engine.MediaExtractor
import com.chandan.pulsetube.core.storage.PulseDatabase
import com.chandan.pulsetube.core.storage.SettingsStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PulseTubeApp : Application() {

    companion object {
        const val CHANNEL_DOWNLOADS = "pulsetube_downloads"
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    private val engineReady = CompletableDeferred<Unit>()

    suspend fun awaitEngineReady() = engineReady.await()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        cookieVault = CookieVault(this)
        settingsStore = SettingsStore(this)
        database = PulseDatabase(this)
        mediaExtractor = MediaExtractor(cookieVault, cacheDir, ::awaitEngineReady)
        downloadController = DownloadController(this)

        DownloadConcurrencyGate.updateLimit(settingsStore.settings.value.maxConcurrentDownloads)

        appScope.launch {
            runCatching {
                YoutubeDL.getInstance().init(this@PulseTubeApp)
                FFmpeg.getInstance().init(this@PulseTubeApp)
                engineReady.complete(Unit)
                Log.i("PulseTubeApp", "yt-dlp and FFmpeg initialized")
            }.onFailure { err ->
                Log.e("PulseTubeApp", "Engine initialization failed", err)
                engineReady.completeExceptionally(IllegalStateException("The media engine could not start.", err))
            }
        }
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
