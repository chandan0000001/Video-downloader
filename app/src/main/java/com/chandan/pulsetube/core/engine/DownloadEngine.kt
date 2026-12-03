package com.chandan.pulsetube.core.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chandan.pulsetube.MainActivity
import com.chandan.pulsetube.PulseTubeApp
import com.chandan.pulsetube.core.error.MediaRestrictionClassifier
import com.chandan.pulsetube.core.model.AudioCodecFormat
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.DownloadStage
import com.chandan.pulsetube.core.model.MediaMode
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.PendingDownloadRequest
import com.chandan.pulsetube.core.storage.MediaStoreSaver
import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object DownloadConcurrencyGate {
    @Volatile
    private var maxPermits: Int = 3
    @Volatile
    private var semaphore: Semaphore = Semaphore(3)

    fun updateLimit(limit: Int) {
        val clamped = limit.coerceIn(1, 5)
        if (clamped != maxPermits) {
            maxPermits = clamped
            semaphore = Semaphore(clamped)
        }
    }

    suspend fun <T> withSlot(block: suspend () -> T): T = semaphore.withPermit { block() }
}

class DownloadController(private val context: Context) {

    private val workManager = WorkManager.getInstance(context.applicationContext)
    private val activeWorkIds = ConcurrentHashMap<String, UUID>()

    fun enqueueDownload(req: PendingDownloadRequest): List<DownloadRecord> {
        val app = context.applicationContext as PulseTubeApp
        val settings = app.settingsStore.settings.value
        DownloadConcurrencyGate.updateLimit(settings.maxConcurrentDownloads)

        val records = mutableListOf<DownloadRecord>()
        if (req.preview.isPlaylist && req.preview.playlistEntries.isNotEmpty()) {
            val selected = req.preview.playlistEntries.filter {
                req.selectedPlaylistIndices.isEmpty() || it.index in req.selectedPlaylistIndices
            }
            for (entry in selected) {
                records += createAndEnqueueSingle(
                    url = entry.url,
                    title = entry.title,
                    uploader = entry.uploader,
                    platform = req.preview.platform,
                    thumbnailUrl = entry.thumbnailUrl,
                    mode = req.mode,
                    formatSelector = req.selectedVideoFormat?.formatSelector ?: "bestvideo+bestaudio/best",
                    qualityTag = if (req.mode == MediaMode.VIDEO) (req.selectedVideoFormat?.resolution ?: "720p") else "${req.selectedAudioBitrate}k ${req.selectedAudioCodec.label}",
                    audioCodec = req.selectedAudioCodec,
                    audioBitrate = req.selectedAudioBitrate,
                    embedCoverArt = req.embedCoverArt,
                    directMediaUrls = emptyList(),
                    subfolder = settings.downloadSubfolder,
                    wifiOnly = settings.wifiOnly
                )
            }
        } else {
            val directItems = if (req.mode == MediaMode.VIDEO && req.preview.carouselItems.isNotEmpty() &&
                (req.preview.platform == MediaPlatform.INSTAGRAM || req.preview.platform == MediaPlatform.TWITTER) &&
                req.preview.carouselItems.all { !it.isVideo }
            ) {
                req.preview.carouselItems.map { it.url }
            } else emptyList()

            records += createAndEnqueueSingle(
                url = req.preview.canonicalUrl,
                title = req.preview.title,
                uploader = req.preview.uploader,
                platform = req.preview.platform,
                thumbnailUrl = req.preview.thumbnailUrl,
                mode = req.mode,
                formatSelector = req.selectedVideoFormat?.formatSelector
                    ?: "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best",
                qualityTag = when {
                    directItems.isNotEmpty() -> if (directItems.size > 1) "${directItems.size} Photos" else "HD Photo"
                    req.mode == MediaMode.VIDEO -> req.selectedVideoFormat?.label ?: "Best MP4"
                    else -> "${req.selectedAudioBitrate}k ${req.selectedAudioCodec.label}"
                },
                audioCodec = req.selectedAudioCodec,
                audioBitrate = req.selectedAudioBitrate,
                embedCoverArt = req.embedCoverArt,
                directMediaUrls = directItems,
                subfolder = settings.downloadSubfolder,
                wifiOnly = settings.wifiOnly
            )
        }
        return records
    }

    private fun createAndEnqueueSingle(
        url: String,
        title: String,
        uploader: String,
        platform: MediaPlatform,
        thumbnailUrl: String?,
        mode: MediaMode,
        formatSelector: String,
        qualityTag: String,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCoverArt: Boolean,
        directMediaUrls: List<String>,
        subfolder: String,
        wifiOnly: Boolean
    ): DownloadRecord {
        val app = context.applicationContext as PulseTubeApp
        val id = "dl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val folderPrefix = if (mode == MediaMode.AUDIO) "Music/$subfolder" else if (directMediaUrls.isNotEmpty()) "Pictures/$subfolder" else "Movies/$subfolder"
        val record = DownloadRecord(
            id = id,
            url = url,
            title = title,
            uploader = uploader,
            platformName = platform.name,
            mediaMode = mode.name,
            formatLabel = if (directMediaUrls.isNotEmpty()) "Photo" else if (mode == MediaMode.VIDEO) "MP4" else audioCodec.label,
            qualityTag = qualityTag,
            thumbnailUrl = thumbnailUrl,
            stageName = DownloadStage.QUEUED.name,
            progressPercent = 0f,
            savedFolderLabel = folderPrefix
        )
        app.database.upsertDownload(record)

        val input = Data.Builder()
            .putString(DownloadWorker.KEY_RECORD_ID, id)
            .putString(DownloadWorker.KEY_URL, url)
            .putString(DownloadWorker.KEY_TITLE, title)
            .putString(DownloadWorker.KEY_PLATFORM, platform.name)
            .putString(DownloadWorker.KEY_MODE, mode.name)
            .putString(DownloadWorker.KEY_FORMAT_SELECTOR, formatSelector)
            .putString(DownloadWorker.KEY_AUDIO_CODEC, audioCodec.name)
            .putInt(DownloadWorker.KEY_AUDIO_BITRATE, audioBitrate)
            .putBoolean(DownloadWorker.KEY_EMBED_COVER, embedCoverArt)
            .putStringArray(DownloadWorker.KEY_DIRECT_URLS, directMediaUrls.toTypedArray())
            .putString(DownloadWorker.KEY_SUBFOLDER, subfolder)
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        val workReq = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(input)
            .setConstraints(constraints)
            .addTag(id)
            .build()

        activeWorkIds[id] = workReq.id
        workManager.enqueueUniqueWork(id, ExistingWorkPolicy.REPLACE, workReq)
        return record
    }

    fun cancelDownload(recordId: String) {
        val app = context.applicationContext as PulseTubeApp
        runCatching { YoutubeDL.getInstance().destroyProcessById(recordId) }
        workManager.cancelUniqueWork(recordId)
        activeWorkIds.remove(recordId)
        val existing = app.database.downloads.value.firstOrNull { it.id == recordId }
        if (existing != null && !existing.stage.isTerminal) {
            app.database.upsertDownload(
                existing.copy(
                    stageName = DownloadStage.CANCELLED.name,
                    speedText = "",
                    etaSeconds = 0L,
                    errorMessage = "Cancelled by user"
                )
            )
        }
    }

    fun deleteDownloadRecord(recordId: String) {
        val app = context.applicationContext as PulseTubeApp
        cancelDownload(recordId)
        app.database.deleteDownload(recordId)
    }
}

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_RECORD_ID = "record_id"
        const val KEY_URL = "url"
        const val KEY_TITLE = "title"
        const val KEY_PLATFORM = "platform"
        const val KEY_MODE = "mode"
        const val KEY_FORMAT_SELECTOR = "format_selector"
        const val KEY_AUDIO_CODEC = "audio_codec"
        const val KEY_AUDIO_BITRATE = "audio_bitrate"
        const val KEY_EMBED_COVER = "embed_cover"
        const val KEY_DIRECT_URLS = "direct_urls"
        const val KEY_SUBFOLDER = "subfolder"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as PulseTubeApp
        val recordId = inputData.getString(KEY_RECORD_ID) ?: return@withContext Result.failure()
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: "PulseTube Media"
        val platform = runCatching { MediaPlatform.valueOf(inputData.getString(KEY_PLATFORM) ?: "YOUTUBE") }
            .getOrDefault(MediaPlatform.YOUTUBE)
        val mode = runCatching { MediaMode.valueOf(inputData.getString(KEY_MODE) ?: "VIDEO") }
            .getOrDefault(MediaMode.VIDEO)
        val formatSelector = inputData.getString(KEY_FORMAT_SELECTOR) ?: "bestvideo+bestaudio/best"
        val audioCodec = runCatching { AudioCodecFormat.valueOf(inputData.getString(KEY_AUDIO_CODEC) ?: "MP3") }
            .getOrDefault(AudioCodecFormat.MP3)
        val audioBitrate = inputData.getInt(KEY_AUDIO_BITRATE, 320)
        val embedCover = inputData.getBoolean(KEY_EMBED_COVER, true)
        val directUrls = inputData.getStringArray(KEY_DIRECT_URLS)?.toList().orEmpty()
        val subfolder = inputData.getString(KEY_SUBFOLDER) ?: "PulseTube"

        val tempDir = File(applicationContext.cacheDir, "jobs/$recordId").apply { mkdirs() }
        val notifId = recordId.hashCode()

        setForeground(createForegroundInfo(notifId, title, 0, "Waiting for download slot..."))

        var waited = 0L
        while (!app.isEngineReady && waited < 15_000L && !isStopped) {
            kotlinx.coroutines.delay(200L)
            waited += 200L
        }

        try {
            DownloadConcurrencyGate.withSlot {
                var lastUiUpdateMs = 0L
                fun updateRecord(transform: (DownloadRecord) -> DownloadRecord) {
                    val cur = app.database.downloads.value.firstOrNull { it.id == recordId } ?: return
                    if (cur.stage == DownloadStage.CANCELLED) return
                    app.database.upsertDownload(transform(cur))
                }

                if (directUrls.isNotEmpty()) {
                    // Direct photo / image carousel stream via OkHttp
                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.DOWNLOADING.name,
                            progressPercent = 10f,
                            speedText = "Direct CDN"
                        )
                    }
                    var lastResultUri: String? = null
                    var lastFolderLabel = "Saved to Pictures/$subfolder"
                    var totalBytes = 0L

                    directUrls.forEachIndexed { idx, mediaUrl ->
                        if (isStopped) throw CancellationException("Cancelled")
                        val ext = if (mediaUrl.contains(".png", true)) "png" else "jpg"
                        val outFile = File(tempDir, "item_${idx + 1}.$ext")
                        downloadDirectFile(app.mediaExtractor, mediaUrl, outFile)
                        val saved = MediaStoreSaver.saveFileToDeviceStorage(
                            context = applicationContext,
                            sourceFile = outFile,
                            desiredTitle = if (directUrls.size > 1) "${title}_${idx + 1}" else title,
                            subfolder = subfolder
                        )
                        lastResultUri = saved.contentUri.toString()
                        lastFolderLabel = saved.folderLabel
                        totalBytes += saved.sizeBytes
                        val pct = (((idx + 1).toFloat() / directUrls.size.toFloat()) * 100f)
                        updateRecord { it.copy(progressPercent = pct) }
                        setForeground(createForegroundInfo(notifId, title, pct.toInt(), "Saving photo ${idx + 1}/${directUrls.size}"))
                    }

                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.COMPLETED.name,
                            progressPercent = 100f,
                            speedText = "",
                            etaSeconds = 0L,
                            fileSizeText = formatBytes(totalBytes),
                            savedFolderLabel = lastFolderLabel,
                            savedUriString = lastResultUri
                        )
                    }
                    showCompletionNotification(notifId, title, lastFolderLabel)
                } else {
                    // Full yt-dlp + FFmpeg + Aria2c pipeline on-device
                    updateRecord {
                        it.copy(
                            stageName = if (mode == MediaMode.AUDIO) DownloadStage.DOWNLOADING_AUDIO.name else DownloadStage.DOWNLOADING.name,
                            progressPercent = 2f
                        )
                    }

                    val safeBase = MediaUrlValidator.sanitizeFilename(title)
                    val outputTemplate = "${tempDir.absolutePath}/$safeBase.%(ext)s"
                    val cookieFile = app.cookieVault.getCookieFile(platform)

                    fun buildRequest(playerClientOverride: String?, includeCookies: Boolean): YoutubeDLRequest {
                        return YoutubeDLRequest(url).apply {
                            addOption("-o", outputTemplate)
                            addOption("--no-playlist")
                            addOption("--no-warnings")
                            addOption("--ignore-config")
                            addOption("--newline")
                            addOption("--progress")
                            addOption("--retries", "5")
                            addOption("--fragment-retries", "5")
                            addOption("--concurrent-fragments", "4")
                            if (includeCookies && cookieFile != null && cookieFile.exists()) {
                                addOption("--cookies", cookieFile.absolutePath)
                            }
                            if (!playerClientOverride.isNullOrBlank()) {
                                addOption("--extractor-args", "youtube:player_client=$playerClientOverride")
                            }

                            if (mode == MediaMode.AUDIO) {
                                addOption("-f", "bestaudio/best")
                                addOption("-x")
                                addOption("--audio-format", audioCodec.ytDlpFormat)
                                addOption("--audio-quality", "${audioBitrate}K")
                                if (embedCover && audioCodec != AudioCodecFormat.WAV) {
                                    addOption("--embed-thumbnail")
                                    addOption("--add-metadata")
                                }
                            } else {
                                addOption("-f", formatSelector)
                                addOption("--merge-output-format", "mp4")
                            }
                        }
                    }

                    val pctLineRegex = Regex("\\[download\\]\\s+([0-9]+\\.?[0-9]*)%")
                    val speedRegex = Regex("([0-9]+\\.?[0-9]*\\s*[KMG]i?B/s)")

                    fun runYtDlp(req: YoutubeDLRequest) {
                        YoutubeDL.getInstance().execute(req, recordId) { progress, etaInSeconds, line ->
                            val lower = line.lowercase()
                            val isMerging = "[merger]" in lower || "[extractaudio]" in lower || "[ffmpeg]" in lower || "merging formats" in lower
                            val parsedPct = pctLineRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()
                            val rawPct = when {
                                isMerging -> 96f
                                progress >= 0f -> progress.coerceIn(0f, 95f)
                                parsedPct != null -> parsedPct.coerceIn(0f, 95f)
                                else -> -1f
                            }
                            val speedMatch = speedRegex.find(line)?.groupValues?.getOrNull(1) ?: ""
                            val stage = when {
                                isMerging -> DownloadStage.MERGING_FFMPEG
                                mode == MediaMode.AUDIO -> DownloadStage.DOWNLOADING_AUDIO
                                else -> DownloadStage.DOWNLOADING
                            }

                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs > 220L || isMerging || rawPct >= 95f) {
                                lastUiUpdateMs = now
                                updateRecord { cur ->
                                    val nextPct = if (rawPct >= 0f) maxOf(cur.progressPercent, rawPct) else cur.progressPercent
                                    cur.copy(
                                        stageName = stage.name,
                                        progressPercent = nextPct,
                                        speedText = if (speedMatch.isNotEmpty()) speedMatch else cur.speedText,
                                        etaSeconds = etaInSeconds.coerceAtLeast(0L)
                                    )
                                }
                                runCatching {
                                    val curPct = app.database.downloads.value.firstOrNull { it.id == recordId }?.progressPercent?.toInt() ?: 0
                                    val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                                    nm.notify(notifId, buildProgressNotification(title, curPct, stage.label))
                                }
                            }
                        }
                    }

                    try {
                        runYtDlp(buildRequest(playerClientOverride = null, includeCookies = true))
                    } catch (firstErr: Throwable) {
                        if (isStopped) throw firstErr
                        val msgLow = firstErr.message?.lowercase().orEmpty()
                        val isYt403OrStreamErr = (platform == MediaPlatform.YOUTUBE || platform == MediaPlatform.YOUTUBE_MUSIC) &&
                            ("403" in msgLow || "forbidden" in msgLow || "unable to download video data" in msgLow)
                        if (!isYt403OrStreamErr) throw firstErr

                        // Clean partial chunks, ensure yt-dlp is latest, and retry with Android VR / TV / Web Safari clients
                        tempDir.listFiles()?.forEach { runCatching { it.delete() } }
                        updateRecord { it.copy(progressPercent = 2f, speedText = "Switching YT client...") }
                        app.forceUpdateYtDlpNow()
                        try {
                            runYtDlp(buildRequest(playerClientOverride = "android_vr,tv_embedded,web_safari", includeCookies = false))
                        } catch (secondErr: Throwable) {
                            if (isStopped || cookieFile == null) throw secondErr
                            tempDir.listFiles()?.forEach { runCatching { it.delete() } }
                            runYtDlp(buildRequest(playerClientOverride = "mweb,web_safari", includeCookies = true))
                        }
                    }

                    if (isStopped) throw CancellationException("Cancelled")

                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.SAVING.name,
                            progressPercent = 98f,
                            speedText = "Finalizing"
                        )
                    }

                    val outputFiles = tempDir.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".webp") && !it.name.endsWith(".jpg") || (mode == MediaMode.VIDEO && it.extension.lowercase() in setOf("mp4", "mkv", "webm")) }
                        ?.sortedByDescending { it.length() }
                        .orEmpty()

                    val finalFile = outputFiles.firstOrNull {
                        if (mode == MediaMode.AUDIO) it.extension.lowercase() == audioCodec.ext else it.extension.lowercase() in setOf("mp4", "mkv", "webm")
                    } ?: tempDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.maxByOrNull { it.length() }
                    ?: throw IllegalStateException("Output file was not created by FFmpeg/yt-dlp.")

                    val saved = MediaStoreSaver.saveFileToDeviceStorage(
                        context = applicationContext,
                        sourceFile = finalFile,
                        desiredTitle = title,
                        subfolder = subfolder
                    )

                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.COMPLETED.name,
                            progressPercent = 100f,
                            speedText = "",
                            etaSeconds = 0L,
                            fileSizeText = formatBytes(saved.sizeBytes),
                            savedFolderLabel = saved.folderLabel,
                            savedUriString = saved.contentUri.toString()
                        )
                    }
                    showCompletionNotification(notifId, title, saved.folderLabel)
                }
            }
            Result.success()
        } catch (ce: CancellationException) {
            val cur = app.database.downloads.value.firstOrNull { it.id == recordId }
            if (cur != null && cur.stage != DownloadStage.CANCELLED) {
                app.database.upsertDownload(
                    cur.copy(stageName = DownloadStage.CANCELLED.name, speedText = "", errorMessage = "Cancelled")
                )
            }
            Result.failure()
        } catch (t: Throwable) {
            val notice = MediaRestrictionClassifier.classify(
                rawError = t.message,
                platform = platform,
                usedSavedCookies = app.cookieVault.getCookieFile(platform) != null
            )
            if (notice?.type?.name == "COOKIE_EXPIRED") {
                app.cookieVault.markSessionExpired(platform)
            }
            val friendlyMsg = notice?.message ?: (t.message?.take(200) ?: "Download failed.")
            val cur = app.database.downloads.value.firstOrNull { it.id == recordId }
            if (cur != null && cur.stage != DownloadStage.CANCELLED) {
                app.database.upsertDownload(
                    cur.copy(
                        stageName = DownloadStage.FAILED.name,
                        speedText = "",
                        errorMessage = friendlyMsg
                    )
                )
            }
            Result.failure()
        } finally {
            // Guaranteed temp/partial file cleanup on every exit path
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun downloadDirectFile(extractor: MediaExtractor, url: String, destFile: File) {
        if (!MediaUrlValidator.isSafeExternalUrl(url)) {
            throw SecurityException("Blocked unsafe redirect or media URL")
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .build()
        extractor.httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} while downloading media")
            val body = resp.body ?: throw IllegalStateException("Empty media body")
            destFile.outputStream().use { out ->
                body.byteStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
        }
    }

    private fun createForegroundInfo(notifId: Int, title: String, progress: Int, stageText: String): ForegroundInfo {
        val notification = buildProgressNotification(title, progress, stageText)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildProgressNotification(title: String, progress: Int, stageText: String): Notification {
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(applicationContext, PulseTubeApp.CHANNEL_DOWNLOADS)
            .setContentTitle(title.take(48))
            .setContentText("$stageText ($progress%)")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun showCompletionNotification(notifId: Int, title: String, folderLabel: String) {
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notifId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(applicationContext, PulseTubeApp.CHANNEL_DOWNLOADS)
            .setContentTitle("Saved: ${title.take(40)}")
            .setContentText(folderLabel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId + 1000, notif)
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0) else String.format("%.1f MB", mb.coerceAtLeast(0.1))
    }
}
