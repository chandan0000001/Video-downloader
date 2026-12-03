package com.chandan.pulsetube.core.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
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
import com.chandan.pulsetube.core.model.CarouselItem
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.DownloadStage
import com.chandan.pulsetube.core.model.MediaMode
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.PendingDownloadRequest
import com.chandan.pulsetube.core.model.SavedMediaItem
import com.chandan.pulsetube.core.storage.MediaStoreSaver
import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class DirectStreamSpec(
    val videoUrl: String? = null,
    val videoExt: String = "mp4",
    val audioUrl: String? = null,
    val audioExt: String = "m4a",
    val thumbnailUrl: String? = null
)

data class CarouselDownloadSpec(
    val items: List<CarouselItem>
)

object DirectStreamRegistry {
    private val streamMap = ConcurrentHashMap<String, DirectStreamSpec>()
    private val carouselMap = ConcurrentHashMap<String, CarouselDownloadSpec>()

    fun put(recordId: String, spec: DirectStreamSpec) { streamMap[recordId] = spec }
    fun take(recordId: String): DirectStreamSpec? = streamMap.remove(recordId)

    fun putCarousel(recordId: String, spec: CarouselDownloadSpec) { carouselMap[recordId] = spec }
    fun takeCarousel(recordId: String): CarouselDownloadSpec? = carouselMap.remove(recordId)
}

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
                    formatLabelOverride = null,
                    folderLabelOverride = null,
                    audioCodec = req.selectedAudioCodec,
                    audioBitrate = req.selectedAudioBitrate,
                    embedCoverArt = req.embedCoverArt,
                    carouselSpec = null,
                    directSpec = null,
                    subfolder = settings.downloadSubfolder,
                    wifiOnly = settings.wifiOnly
                )
            }
        } else {
            val selectedCarousel = if (req.mode == MediaMode.VIDEO && req.preview.carouselItems.isNotEmpty()) {
                val filtered = if (req.selectedCarouselIndices.isNotEmpty()) {
                    req.preview.carouselItems.filter { it.index in req.selectedCarouselIndices }
                } else {
                    req.preview.carouselItems
                }
                // Use carousel pipeline whenever there are photos OR >1 items (supports mixed video+photo posts)
                if (filtered.any { !it.isVideo } || filtered.size > 1) filtered else emptyList()
            } else emptyList()

            if (selectedCarousel.isNotEmpty()) {
                val vidCount = selectedCarousel.count { it.isVideo }
                val imgCount = selectedCarousel.count { !it.isVideo }
                val qTag = when {
                    vidCount > 0 && imgCount > 0 -> "$vidCount Video • $imgCount Photo"
                    imgCount > 1 -> "$imgCount Photos"
                    imgCount == 1 -> "HD Photo"
                    else -> "$vidCount Videos"
                }
                val fLabel = when {
                    vidCount > 0 && imgCount > 0 -> "Mixed"
                    imgCount > 1 -> "Album"
                    imgCount == 1 -> "Photo"
                    else -> "MP4"
                }
                val folderLabel = when {
                    vidCount > 0 && imgCount > 0 -> "Movies & Pictures/${settings.downloadSubfolder}"
                    imgCount > 0 -> "Pictures/${settings.downloadSubfolder}"
                    else -> "Movies/${settings.downloadSubfolder}"
                }

                records += createAndEnqueueSingle(
                    url = req.preview.canonicalUrl,
                    title = req.preview.title,
                    uploader = req.preview.uploader,
                    platform = req.preview.platform,
                    thumbnailUrl = selectedCarousel.firstOrNull()?.thumbnailUrl ?: req.preview.thumbnailUrl,
                    mode = req.mode,
                    formatSelector = req.selectedVideoFormat?.formatSelector ?: "best",
                    qualityTag = qTag,
                    formatLabelOverride = fLabel,
                    folderLabelOverride = folderLabel,
                    audioCodec = req.selectedAudioCodec,
                    audioBitrate = req.selectedAudioBitrate,
                    embedCoverArt = req.embedCoverArt,
                    carouselSpec = CarouselDownloadSpec(selectedCarousel),
                    directSpec = null,
                    subfolder = settings.downloadSubfolder,
                    wifiOnly = settings.wifiOnly
                )
            } else {
                val vidUrl = if (req.mode == MediaMode.VIDEO) req.selectedVideoFormat?.directVideoUrl else null
                val audUrl = if (req.mode == MediaMode.VIDEO) req.selectedVideoFormat?.directAudioUrl else req.preview.directBestAudioUrl
                val directSpec = if (vidUrl != null || audUrl != null) {
                    DirectStreamSpec(
                        videoUrl = vidUrl,
                        videoExt = req.selectedVideoFormat?.directVideoExt ?: "mp4",
                        audioUrl = audUrl,
                        audioExt = (if (req.mode == MediaMode.VIDEO) req.selectedVideoFormat?.directAudioExt else req.preview.directBestAudioExt) ?: "m4a",
                        thumbnailUrl = req.preview.thumbnailUrl
                    )
                } else null

                records += createAndEnqueueSingle(
                    url = req.preview.canonicalUrl,
                    title = req.preview.title,
                    uploader = req.preview.uploader,
                    platform = req.preview.platform,
                    thumbnailUrl = req.preview.thumbnailUrl,
                    mode = req.mode,
                    formatSelector = req.selectedVideoFormat?.formatSelector
                        ?: "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best",
                    qualityTag = if (req.mode == MediaMode.VIDEO) {
                        req.selectedVideoFormat?.label ?: "Best MP4"
                    } else {
                        "${req.selectedAudioBitrate}k ${req.selectedAudioCodec.label}"
                    },
                    formatLabelOverride = null,
                    folderLabelOverride = null,
                    audioCodec = req.selectedAudioCodec,
                    audioBitrate = req.selectedAudioBitrate,
                    embedCoverArt = req.embedCoverArt,
                    carouselSpec = null,
                    directSpec = directSpec,
                    subfolder = settings.downloadSubfolder,
                    wifiOnly = settings.wifiOnly
                )
            }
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
        formatLabelOverride: String?,
        folderLabelOverride: String?,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCoverArt: Boolean,
        carouselSpec: CarouselDownloadSpec?,
        directSpec: DirectStreamSpec?,
        subfolder: String,
        wifiOnly: Boolean
    ): DownloadRecord {
        val app = context.applicationContext as PulseTubeApp
        val id = "dl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        if (directSpec != null) {
            DirectStreamRegistry.put(id, directSpec)
        }
        if (carouselSpec != null) {
            DirectStreamRegistry.putCarousel(id, carouselSpec)
        }

        val folderPrefix = folderLabelOverride ?: if (mode == MediaMode.AUDIO) "Music/$subfolder" else "Movies/$subfolder"
        val formatLabel = formatLabelOverride ?: if (mode == MediaMode.VIDEO) "MP4" else audioCodec.label
        val record = DownloadRecord(
            id = id,
            url = url,
            title = title,
            uploader = uploader,
            platformName = platform.name,
            mediaMode = mode.name,
            formatLabel = formatLabel,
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
        DirectStreamRegistry.take(recordId)
        DirectStreamRegistry.takeCarousel(recordId)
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

    fun deleteDownloadRecord(recordId: String, deleteDeviceFile: Boolean = false) {
        val app = context.applicationContext as PulseTubeApp
        val existing = app.database.downloads.value.firstOrNull { it.id == recordId }
        cancelDownload(recordId)
        if (deleteDeviceFile && existing != null) {
            val allUris = (existing.savedItems.map { it.uri } + listOfNotNull(existing.savedUriString)).distinct()
            allUris.forEach { uriStr ->
                MediaStoreSaver.deleteMediaFromDevice(app, uriStr)
            }
        }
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
        const val KEY_SUBFOLDER = "subfolder"

        private const val CHUNK_SIZE_BYTES = 5L * 1024L * 1024L // 5 MB parallel segments
        private const val PARALLEL_CONNECTIONS = 6
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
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
        val subfolder = inputData.getString(KEY_SUBFOLDER) ?: "PulseTube"

        val directSpec = DirectStreamRegistry.take(recordId)
        val carouselSpec = DirectStreamRegistry.takeCarousel(recordId)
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

                fun reportProgress(stage: DownloadStage, pct: Float, speedText: String, etaSec: Long, force: Boolean = false) {
                    val now = System.currentTimeMillis()
                    if (force || now - lastUiUpdateMs >= 140L) {
                        lastUiUpdateMs = now
                        updateRecord { cur ->
                            cur.copy(
                                stageName = stage.name,
                                progressPercent = maxOf(cur.progressPercent, pct.coerceIn(0f, 99f)),
                                speedText = if (speedText.isNotBlank()) speedText else cur.speedText,
                                etaSeconds = etaSec
                            )
                        }
                        runCatching {
                            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            nm.notify(notifId, buildProgressNotification(title, pct.toInt(), stage.label))
                        }
                    }
                }

                if (carouselSpec != null && carouselSpec.items.isNotEmpty()) {
                    // Mixed or multi-item carousel (Photos + Videos on X / Instagram)
                    reportProgress(DownloadStage.DOWNLOADING, 4f, "6x Multi-Part", 0L, force = true)
                    val savedEntries = mutableListOf<SavedMediaItem>()
                    var totalBytes = 0L
                    val items = carouselSpec.items

                    items.forEachIndexed { idx, cItem ->
                        if (isStopped) throw CancellationException("Cancelled")
                        val itemStart = (idx.toFloat() / items.size.toFloat()) * 94f + 2f
                        val itemEnd = ((idx + 1).toFloat() / items.size.toFloat()) * 94f + 2f
                        val desiredName = if (items.size > 1) "${title}_${idx + 1}" else title

                        if (cItem.isVideo) {
                            val safeBase = MediaUrlValidator.sanitizeFilename(desiredName)
                            val videoTemp = File(tempDir, "${safeBase}_${idx + 1}.mp4")
                            downloadParallelChunksWithProgress(
                                extractor = app.mediaExtractor,
                                url = cItem.url,
                                destFile = videoTemp,
                                workSubdir = File(tempDir, "parts_$idx"),
                                stage = DownloadStage.DOWNLOADING,
                                startPct = itemStart,
                                endPct = itemEnd,
                                reportProgress = ::reportProgress
                            )
                            val saved = MediaStoreSaver.saveFileToDeviceStorage(
                                context = applicationContext,
                                sourceFile = videoTemp,
                                desiredTitle = desiredName,
                                subfolder = subfolder
                            )
                            savedEntries += SavedMediaItem(
                                uri = saved.contentUri.toString(),
                                mimeType = saved.mimeType,
                                label = "Video #${idx + 1}",
                                isVideo = true
                            )
                            totalBytes += saved.sizeBytes
                        } else {
                            val ext = if (cItem.url.contains(".png", true)) "png" else "jpg"
                            val outFile = File(tempDir, "item_${idx + 1}.$ext")
                            downloadDirectFile(app.mediaExtractor, cItem.url, outFile)
                            val saved = MediaStoreSaver.saveFileToDeviceStorage(
                                context = applicationContext,
                                sourceFile = outFile,
                                desiredTitle = desiredName,
                                subfolder = subfolder
                            )
                            savedEntries += SavedMediaItem(
                                uri = saved.contentUri.toString(),
                                mimeType = saved.mimeType,
                                label = "Photo #${idx + 1}",
                                isVideo = false
                            )
                            totalBytes += saved.sizeBytes
                        }
                        reportProgress(DownloadStage.SAVING, itemEnd.coerceAtMost(98f), "", 0L, force = true)
                    }

                    val vidCount = savedEntries.count { it.isVideo }
                    val imgCount = savedEntries.count { !it.isVideo }
                    val folderLabel = when {
                        vidCount > 0 && imgCount > 0 -> "Saved to Movies & Pictures/$subfolder"
                        imgCount > 0 -> "Saved to Pictures/$subfolder"
                        else -> "Saved to Movies/$subfolder"
                    }
                    val savedJson = Json.encodeToString(savedEntries)

                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.COMPLETED.name,
                            progressPercent = 100f,
                            speedText = "",
                            etaSeconds = 0L,
                            fileSizeText = formatBytes(totalBytes),
                            savedFolderLabel = folderLabel,
                            savedUriString = savedEntries.firstOrNull()?.uri,
                            savedMediaJson = savedJson
                        )
                    }
                    showCompletionNotification(notifId, title, folderLabel)
                } else {
                    // Strategy 1: Parallel 5 MB Multi-Connection OkHttp Range Stream + Direct Native FFmpeg
                    val finalDirectFile = tryDirectOkHttpPipeline(
                        app = app,
                        spec = directSpec,
                        mode = mode,
                        title = title,
                        tempDir = tempDir,
                        audioCodec = audioCodec,
                        audioBitrate = audioBitrate,
                        embedCover = embedCover,
                        reportProgress = ::reportProgress
                    )

                    val finalFile: File = if (finalDirectFile != null && finalDirectFile.exists() && finalDirectFile.length() > 0L) {
                        finalDirectFile
                    } else {
                        Log.i("DownloadEngine", "Falling back to yt-dlp for $recordId ($platform)")
                        tempDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                        runYtDlpFallbackPipeline(
                            app = app,
                            recordId = recordId,
                            url = url,
                            title = title,
                            platform = platform,
                            mode = mode,
                            formatSelector = formatSelector,
                            audioCodec = audioCodec,
                            audioBitrate = audioBitrate,
                            embedCover = embedCover,
                            tempDir = tempDir,
                            reportProgress = ::reportProgress
                        )
                    }

                    if (isStopped) throw CancellationException("Cancelled")

                    reportProgress(DownloadStage.SAVING, 98f, "Finalizing", 0L, force = true)
                    val saved = MediaStoreSaver.saveFileToDeviceStorage(
                        context = applicationContext,
                        sourceFile = finalFile,
                        desiredTitle = title,
                        subfolder = subfolder
                    )
                    val singleItemJson = Json.encodeToString(
                        listOf(
                            SavedMediaItem(
                                uri = saved.contentUri.toString(),
                                mimeType = saved.mimeType,
                                label = title,
                                isVideo = saved.mimeType.startsWith("video/")
                            )
                        )
                    )

                    updateRecord {
                        it.copy(
                            stageName = DownloadStage.COMPLETED.name,
                            progressPercent = 100f,
                            speedText = "",
                            etaSeconds = 0L,
                            fileSizeText = formatBytes(saved.sizeBytes),
                            savedFolderLabel = saved.folderLabel,
                            savedUriString = saved.contentUri.toString(),
                            savedMediaJson = singleItemJson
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
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private suspend fun tryDirectOkHttpPipeline(
        app: PulseTubeApp,
        spec: DirectStreamSpec?,
        mode: MediaMode,
        title: String,
        tempDir: File,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCover: Boolean,
        reportProgress: (DownloadStage, Float, String, Long, Boolean) -> Unit
    ): File? {
        if (spec == null) return null
        val safeBase = MediaUrlValidator.sanitizeFilename(title)

        return runCatching {
            if (mode == MediaMode.AUDIO) {
                val audUrl = spec.audioUrl ?: return null
                if (!MediaUrlValidator.isSafeExternalUrl(audUrl)) return null
                val rawAudio = File(tempDir, "raw_audio.${spec.audioExt}")
                downloadParallelChunksWithProgress(
                    extractor = app.mediaExtractor,
                    url = audUrl,
                    destFile = rawAudio,
                    workSubdir = File(tempDir, "aud_parts"),
                    stage = DownloadStage.DOWNLOADING_AUDIO,
                    startPct = 2f,
                    endPct = 86f,
                    reportProgress = reportProgress
                )

                var coverFile: File? = null
                if (embedCover && !spec.thumbnailUrl.isNullOrBlank() && MediaUrlValidator.isSafeExternalUrl(spec.thumbnailUrl)) {
                    val candidateCover = File(tempDir, "cover.jpg")
                    if (runCatching { downloadDirectFile(app.mediaExtractor, spec.thumbnailUrl, candidateCover) }.isSuccess) {
                        coverFile = candidateCover
                    }
                }

                reportProgress(DownloadStage.MERGING_FFMPEG, 92f, "FFmpeg", 0L, true)
                val outAudio = File(tempDir, "$safeBase.${audioCodec.ext}")
                NativeFfmpegRunner.convertAudio(
                    context = applicationContext,
                    inputAudio = rawAudio,
                    coverImage = coverFile,
                    outputFile = outAudio,
                    codec = audioCodec,
                    bitrateKbps = audioBitrate
                )
                outAudio
            } else {
                val vidUrl = spec.videoUrl ?: return null
                if (!MediaUrlValidator.isSafeExternalUrl(vidUrl)) return null
                val audUrl = spec.audioUrl

                if (audUrl == null) {
                    // Single muxed stream
                    val outMp4 = File(tempDir, "$safeBase.${spec.videoExt}")
                    downloadParallelChunksWithProgress(
                        extractor = app.mediaExtractor,
                        url = vidUrl,
                        destFile = outMp4,
                        workSubdir = File(tempDir, "vid_parts"),
                        stage = DownloadStage.DOWNLOADING,
                        startPct = 2f,
                        endPct = 95f,
                        reportProgress = reportProgress
                    )
                    outMp4
                } else {
                    if (!MediaUrlValidator.isSafeExternalUrl(audUrl)) return null
                    val rawVideo = File(tempDir, "raw_video.${spec.videoExt}")
                    val rawAudio = File(tempDir, "raw_audio.${spec.audioExt}")

                    // Download Video (6 parallel 5MB chunks) & Audio track concurrently!
                    coroutineScope {
                        val vidJob = async(Dispatchers.IO) {
                            downloadParallelChunksWithProgress(
                                extractor = app.mediaExtractor,
                                url = vidUrl,
                                destFile = rawVideo,
                                workSubdir = File(tempDir, "vid_parts"),
                                stage = DownloadStage.DOWNLOADING,
                                startPct = 2f,
                                endPct = 91f,
                                reportProgress = reportProgress
                            )
                        }
                        val audJob = async(Dispatchers.IO) {
                            downloadParallelChunksWithProgress(
                                extractor = app.mediaExtractor,
                                url = audUrl,
                                destFile = rawAudio,
                                workSubdir = File(tempDir, "aud_parts"),
                                stage = DownloadStage.DOWNLOADING,
                                startPct = 2f,
                                endPct = 91f,
                                silentProgress = true,
                                reportProgress = reportProgress
                            )
                        }
                        vidJob.await()
                        audJob.await()
                    }

                    reportProgress(DownloadStage.MERGING_FFMPEG, 95f, "FFmpeg", 0L, true)
                    val mergedMp4 = File(tempDir, "$safeBase.mp4")
                    NativeFfmpegRunner.mergeVideoAndAudio(
                        context = applicationContext,
                        videoFile = rawVideo,
                        audioFile = rawAudio,
                        outputMp4 = mergedMp4
                    )
                    mergedMp4
                }
            }
        }.onFailure { err ->
            Log.w("DownloadEngine", "Direct OkHttp pipeline failed: ${err.message}")
        }.getOrNull()
    }

    /**
     * Probing + Parallel 5 MB Chunk Downloader -> Part File Combine.
     * Saturates high-speed Wi-Fi links (e.g. 40+ Mbps) by opening 6 concurrent Range sockets
     * and stitching all 5 MB parts sequentially once fetched.
     */
    private suspend fun downloadParallelChunksWithProgress(
        extractor: MediaExtractor,
        url: String,
        destFile: File,
        workSubdir: File,
        stage: DownloadStage,
        startPct: Float,
        endPct: Float,
        silentProgress: Boolean = false,
        reportProgress: (DownloadStage, Float, String, Long, Boolean) -> Unit
    ) {
        val probe = probeRemoteStream(extractor, url)
        val totalLen = probe.totalLength
        val supportsRange = probe.supportsRange

        if (!supportsRange || totalLen <= CHUNK_SIZE_BYTES) {
            downloadSingleStream(extractor, url, destFile, totalLen, stage, startPct, endPct, silentProgress, reportProgress)
            return
        }

        workSubdir.mkdirs()
        val chunkRanges = mutableListOf<Triple<Int, Long, Long>>()
        var start = 0L
        var chunkIdx = 0
        while (start < totalLen) {
            val end = minOf(start + CHUNK_SIZE_BYTES - 1L, totalLen - 1L)
            chunkRanges += Triple(chunkIdx, start, end)
            start = end + 1L
            chunkIdx++
        }

        Log.i(
            "DownloadEngine",
            "Starting parallel 5MB download: ${chunkRanges.size} chunks (${formatBytes(totalLen)}), concurrency=$PARALLEL_CONNECTIONS"
        )

        val downloadedAtomic = AtomicLong(0L)
        val startedNs = System.nanoTime()
        val partGate = Semaphore(PARALLEL_CONNECTIONS)

        coroutineScope {
            chunkRanges.map { (idx, rangeStart, rangeEnd) ->
                async(Dispatchers.IO) {
                    partGate.withPermit {
                        val partFile = File(workSubdir, String.format("chunk_%04d.part", idx))
                        downloadRangePartWithRetry(
                            extractor = extractor,
                            url = url,
                            rangeStart = rangeStart,
                            rangeEnd = rangeEnd,
                            partFile = partFile
                        ) { deltaBytes ->
                            val totalDone = downloadedAtomic.addAndGet(deltaBytes)
                            if (!silentProgress) {
                                val frac = (totalDone.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f)
                                val pct = startPct + (endPct - startPct) * frac
                                val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.15)
                                val bps = totalDone / elapsedSec
                                val speedStr = formatSpeed(bps)
                                val eta = if (totalLen > totalDone && bps > 1024.0) {
                                    ((totalLen - totalDone) / bps).toLong()
                                } else 0L
                                reportProgress(stage, pct, speedStr, eta, false)
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        val dlElapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        Log.i("DownloadEngine", "Parallel 5MB chunks complete in ${dlElapsedMs}ms — combining ${chunkRanges.size} parts")

        if (!silentProgress) {
            reportProgress(stage, endPct, "Combining chunks", 0L, true)
        }

        // Sequentially combine all 5 MB .part files into final destFile using a 1 MB buffer
        BufferedOutputStream(FileOutputStream(destFile), 1024 * 1024).use { out ->
            val buf = ByteArray(512 * 1024)
            for ((idx, _, _) in chunkRanges) {
                if (isStopped) throw CancellationException("Cancelled")
                val partFile = File(workSubdir, String.format("chunk_%04d.part", idx))
                FileInputStream(partFile).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                    }
                }
                partFile.delete()
            }
            out.flush()
        }
        runCatching { workSubdir.deleteRecursively() }
    }

    private data class StreamProbe(val totalLength: Long, val supportsRange: Boolean)

    private fun probeRemoteStream(extractor: MediaExtractor, url: String): StreamProbe {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-0")
            .build()
        return extractor.httpClient.newCall(req).execute().use { resp ->
            val code = resp.code
            if (!resp.isSuccessful && code != 206) {
                throw IllegalStateException("HTTP $code on stream probe")
            }
            val cr = resp.header("Content-Range")
            val totalFromCr = cr?.substringAfter("/", "")?.toLongOrNull() ?: -1L
            val contentLen = resp.body?.contentLength() ?: -1L
            val total = if (totalFromCr > 0L) totalFromCr else contentLen
            StreamProbe(totalLength = total, supportsRange = (code == 206 && total > 0L))
        }
    }

    private fun downloadRangePartWithRetry(
        extractor: MediaExtractor,
        url: String,
        rangeStart: Long,
        rangeEnd: Long,
        partFile: File,
        onBytes: (Long) -> Unit
    ) {
        val expectedLen = rangeEnd - rangeStart + 1L
        var attempt = 0
        var lastErr: Throwable? = null

        while (attempt < 3) {
            if (isStopped) throw CancellationException("Cancelled")
            attempt++
            var writtenThisTry = 0L
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Range", "bytes=$rangeStart-$rangeEnd")
                    .build()

                extractor.httpClient.newCall(req).execute().use { resp ->
                    if (resp.code != 206 && !resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code} on chunk $rangeStart-$rangeEnd")
                    }
                    val stream = resp.body?.byteStream() ?: throw IllegalStateException("Empty chunk body")
                    val buf = ByteArray(64 * 1024)
                    FileOutputStream(partFile).use { fos ->
                        while (true) {
                            if (isStopped) throw CancellationException("Cancelled")
                            val n = stream.read(buf)
                            if (n == -1) break
                            fos.write(buf, 0, n)
                            writtenThisTry += n
                            onBytes(n.toLong())
                        }
                    }
                }
                if (partFile.length() >= expectedLen || expectedLen <= 0L) {
                    return
                }
                throw IllegalStateException("Short chunk read: ${partFile.length()}/$expectedLen")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                lastErr = t
                // Roll back byte counter for failed retry so progress percentage stays accurate
                if (writtenThisTry > 0L) onBytes(-writtenThisTry)
                partFile.delete()
                if (attempt < 3) Thread.sleep(250L * attempt)
            }
        }
        throw lastErr ?: IllegalStateException("Chunk download failed")
    }

    private fun downloadSingleStream(
        extractor: MediaExtractor,
        url: String,
        destFile: File,
        knownLength: Long,
        stage: DownloadStage,
        startPct: Float,
        endPct: Float,
        silentProgress: Boolean,
        reportProgress: (DownloadStage, Float, String, Long, Boolean) -> Unit
    ) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        val startedNs = System.nanoTime()
        var written = 0L

        extractor.httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} on stream")
            val body = resp.body ?: throw IllegalStateException("Empty stream body")
            val totalLen = if (knownLength > 0L) knownLength else body.contentLength()
            val buf = ByteArray(64 * 1024)
            FileOutputStream(destFile).use { fos ->
                body.byteStream().use { input ->
                    while (true) {
                        if (isStopped) throw CancellationException("Cancelled")
                        val n = input.read(buf)
                        if (n == -1) break
                        fos.write(buf, 0, n)
                        written += n
                        if (!silentProgress) {
                            val frac = if (totalLen > 0L) (written.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f) else 0.4f
                            val pct = startPct + (endPct - startPct) * frac
                            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.1)
                            val bps = written / elapsedSec
                            val eta = if (totalLen > written && bps > 1024.0) ((totalLen - written) / bps).toLong() else 0L
                            reportProgress(stage, pct, formatSpeed(bps), eta, false)
                        }
                    }
                }
            }
        }
    }

    private fun runYtDlpFallbackPipeline(
        app: PulseTubeApp,
        recordId: String,
        url: String,
        title: String,
        platform: MediaPlatform,
        mode: MediaMode,
        formatSelector: String,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCover: Boolean,
        tempDir: File,
        reportProgress: (DownloadStage, Float, String, Long, Boolean) -> Unit
    ): File {
        reportProgress(
            if (mode == MediaMode.AUDIO) DownloadStage.DOWNLOADING_AUDIO else DownloadStage.DOWNLOADING,
            3f,
            "Starting...",
            0L,
            true
        )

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
                addOption("--concurrent-fragments", "6")
                addOption("--retries", "5")
                addOption("--fragment-retries", "5")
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
                if (rawPct >= 0f) {
                    reportProgress(stage, rawPct, speedMatch, etaInSeconds.coerceAtLeast(0L), isMerging)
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

            tempDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
            reportProgress(DownloadStage.DOWNLOADING, 3f, "Switching client...", 0L, true)
            app.forceUpdateYtDlpNow()
            try {
                runYtDlp(buildRequest(playerClientOverride = "android_vr,tv_embedded,web_safari", includeCookies = false))
            } catch (secondErr: Throwable) {
                if (isStopped || cookieFile == null) throw secondErr
                tempDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                runYtDlp(buildRequest(playerClientOverride = "mweb,web_safari", includeCookies = true))
            }
        }

        val outputFiles = tempDir.listFiles()
            ?.filter {
                it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    ((mode == MediaMode.AUDIO && it.extension.lowercase() == audioCodec.ext) ||
                        (mode == MediaMode.VIDEO && it.extension.lowercase() in setOf("mp4", "mkv", "webm")))
            }
            ?.sortedByDescending { it.length() }
            .orEmpty()

        return outputFiles.firstOrNull()
            ?: tempDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Output file was not created by FFmpeg/yt-dlp.")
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

    private fun formatSpeed(bytesPerSec: Double): String {
        val mb = bytesPerSec / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB/s", mb) else String.format("%.0f KB/s", (bytesPerSec / 1024.0).coerceAtLeast(1.0))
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
