package com.pulsetube.core.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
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
import com.pulsetube.MainActivity
import com.pulsetube.PulseTubeApp
import com.pulsetube.core.error.MediaRestrictionClassifier
import com.pulsetube.core.model.AppSettings
import com.pulsetube.core.model.AudioCodecFormat
import com.pulsetube.core.model.CarouselItem
import com.pulsetube.core.model.DownloadRecord
import com.pulsetube.core.model.DownloadStage
import com.pulsetube.core.model.ExtractionOutcome
import com.pulsetube.core.model.MediaMode
import com.pulsetube.core.model.MediaPlatform
import com.pulsetube.core.model.PendingDownloadRequest
import com.pulsetube.core.model.SavedMediaItem
import com.pulsetube.core.storage.MediaStoreSaver
import com.pulsetube.core.url.MediaUrlValidator
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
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
    fun get(recordId: String): DirectStreamSpec? = streamMap[recordId]

    fun putCarousel(recordId: String, spec: CarouselDownloadSpec) { carouselMap[recordId] = spec }
    fun getCarousel(recordId: String): CarouselDownloadSpec? = carouselMap[recordId]

    fun remove(recordId: String) {
        streamMap.remove(recordId)
        carouselMap.remove(recordId)
    }
}

object DownloadConcurrencyGate {
    private data class Slots(val limit: Int = 3, val active: Int = 0)
    private val slots = MutableStateFlow(Slots())

    fun updateLimit(limit: Int) {
        slots.update { it.copy(limit = limit.coerceIn(1, 5)) }
    }

    suspend fun <T> withSlot(block: suspend () -> T): T {
        while (true) {
            val available = slots.first { it.active < it.limit }
            if (slots.compareAndSet(available, available.copy(active = available.active + 1))) break
        }
        try {
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            slots.update { it.copy(active = it.active - 1) }
        }
    }
}

class DownloadController(private val context: Context) {

    private val workManager = WorkManager.getInstance(context.applicationContext)

    fun enqueueDownload(req: PendingDownloadRequest): List<DownloadRecord> {
        val app = context.applicationContext as PulseTubeApp
        val settings = app.settingsStore.settings.value
        DownloadConcurrencyGate.updateLimit(settings.maxConcurrentDownloads)

        val records = mutableListOf<DownloadRecord>()
        if (req.preview.isPlaylist && req.preview.playlistEntries.isNotEmpty()) {
            val selected = req.preview.playlistEntries.filter {
                it.index in req.selectedPlaylistIndices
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
                    useSavedCookies = req.preview.usedLocalCookies,
                    directSpec = null,
                    settings = settings
                )
            }
        } else {
            val selectedCarousel = if (req.mode == MediaMode.VIDEO && req.preview.carouselItems.isNotEmpty()) {
                val filtered = req.preview.carouselItems.filter { it.index in req.selectedCarouselIndices }
                if (filtered.isEmpty()) return emptyList()
                // Preserve the item identity for photos and selections from a multi-item post.
                if (filtered.any { !it.isVideo } || req.preview.carouselItems.size > 1 ||
                    req.preview.videoFormats.none { it.directVideoUrl != null }
                ) filtered else emptyList()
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
                    useSavedCookies = req.preview.usedLocalCookies,
                    directSpec = null,
                    settings = settings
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
                    useSavedCookies = req.preview.usedLocalCookies,
                    directSpec = directSpec,
                    settings = settings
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
        useSavedCookies: Boolean,
        directSpec: DirectStreamSpec?,
        settings: AppSettings
    ): DownloadRecord {
        val app = context.applicationContext as PulseTubeApp
        val id = "dl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        if (directSpec != null) {
            DirectStreamRegistry.put(id, directSpec)
        }
        if (carouselSpec != null) {
            DirectStreamRegistry.putCarousel(id, carouselSpec)
        }

        val subfolder = settings.downloadSubfolder
        val folderPrefix = settings.downloadTreeLabel ?: folderLabelOverride
            ?: if (mode == MediaMode.AUDIO) "Music/$subfolder" else "Movies/$subfolder"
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
            .putString(DownloadWorker.KEY_TREE_URI, settings.downloadTreeUri)
            .putString(DownloadWorker.KEY_TREE_LABEL, settings.downloadTreeLabel)
            .putBoolean(DownloadWorker.KEY_USE_SAVED_COOKIES, useSavedCookies)
            .putIntArray(DownloadWorker.KEY_CAROUSEL, carouselSpec?.items?.map { it.index }?.toIntArray() ?: intArrayOf())
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        val workReq = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(input)
            .setConstraints(constraints)
            .addTag(id)
            .build()

        workManager.enqueueUniqueWork(id, ExistingWorkPolicy.REPLACE, workReq)
        return record
    }

    fun cancelDownload(recordId: String) {
        val app = context.applicationContext as PulseTubeApp
        DirectStreamRegistry.remove(recordId)
        app.database.updateActiveDownload(recordId) {
            it.copy(stageName = DownloadStage.CANCELLED.name, speedText = "", etaSeconds = 0L, errorMessage = "Cancelled by user")
        }
        workManager.cancelUniqueWork(recordId)
    }

    fun deleteDownloadRecord(recordId: String, deleteDeviceFile: Boolean = false) {
        val app = context.applicationContext as PulseTubeApp
        cancelDownload(recordId)
        val existing = app.database.downloads.value.firstOrNull { it.id == recordId }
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
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_TREE_LABEL = "tree_label"

        const val KEY_CAROUSEL = "carousel_indices"
        const val KEY_USE_SAVED_COOKIES = "use_saved_cookies"
        private val activeAttempts = ConcurrentHashMap<String, File>()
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
        val treeUri = inputData.getString(KEY_TREE_URI)
        val treeLabel = inputData.getString(KEY_TREE_LABEL)

        val useSavedCookies = inputData.getBoolean(KEY_USE_SAVED_COOKIES, true)
        val carouselIndices = inputData.getIntArray(KEY_CAROUSEL)?.toList().orEmpty()
        val tempDir = File(applicationContext.cacheDir, "jobs/$recordId-${UUID.randomUUID()}")
        val notifId = tempDir.name.hashCode()
        val notificationManager = applicationContext.getSystemService(NotificationManager::class.java)
        val publishedUris = mutableListOf<String>()
        var completed = false

        if (!app.database.hasActiveDownload(recordId)) return@withContext Result.success()

        try {
            DownloadConcurrencyGate.withSlot {
                if (!app.database.hasActiveDownload(recordId)) return@withSlot
                activeAttempts[recordId] = tempDir
                app.database.updateActiveDownload(recordId) {
                    it.copy(stageName = DownloadStage.PREPARING.name, progressPercent = -1f, speedText = "", etaSeconds = 0L)
                }
                check(tempDir.mkdirs()) { "Cannot create temporary download directory." }
                notificationManager.cancel(recordId.hashCode())
                setForeground(createForegroundInfo(notifId, title, TransferProgress(DownloadStage.PREPARING)))
                val directSpec = DirectStreamRegistry.get(recordId)
                val transport = app.mediaExtractor.directDownloader

                val progressUpdates = Channel<TransferProgress>(Channel.CONFLATED)
                fun reportProgress(progress: TransferProgress) {
                    progressUpdates.trySend(progress)
                }

                coroutineScope {
                    val publisher = launch {
                        for (progress in progressUpdates) {
                            if (activeAttempts[recordId] != tempDir) break
                            val displaySpeed = when {
                                progress.speed.isNotBlank() -> progress.speed
                                progress.bytesPerSecond >= 1024.0 -> formatSpeed(progress.bytesPerSecond)
                                else -> ""
                            }
                            val updated = app.database.updateActiveDownload(recordId, persistProgress = false) { record ->
                                record.copy(
                                    stageName = progress.stage.name,
                                    progressPercent = progress.percent?.toFloat() ?: -1f,
                                    speedText = displaySpeed,
                                    etaSeconds = progress.etaSeconds,
                                    errorMessage = null
                                )
                            }
                            if (!updated) break
                            setForeground(createForegroundInfo(notifId, title, progress))
                            delay(750L)
                        }
                    }
                    try {
                        suspend fun refreshCarousel(indices: List<Int>): CarouselDownloadSpec {
                            reportProgress(TransferProgress(DownloadStage.PREPARING, speed = "Refreshing media links"))
                            val preview = when (val result = app.mediaExtractor.extractPreview(url, useCache = false)) {
                                is ExtractionOutcome.Success -> result.preview
                                is ExtractionOutcome.AuthRequired -> error(result.notice.message)
                                is ExtractionOutcome.Blocked -> error(result.notice.message)
                                is ExtractionOutcome.Error -> error(result.message)
                            }
                            val byIndex = preview.carouselItems.associateBy { it.index }
                            return CarouselDownloadSpec(indices.map { index ->
                                byIndex[index] ?: error("A selected item is no longer available. Open the post and select it again.")
                            })
                        }

                        val carouselSpec = DirectStreamRegistry.getCarousel(recordId)
                            ?: carouselIndices.takeIf { it.isNotEmpty() }?.let { refreshCarousel(it) }

                        fun complete(result: (DownloadRecord) -> DownloadRecord, folderLabel: String) {
                            completed = app.database.updateActiveDownload(recordId, transform = result)
                            if (completed) runCatching { showCompletionNotification(notifId, title, folderLabel) }
                        }

                        if (carouselSpec != null && carouselSpec.items.isNotEmpty()) {
                            val savedEntries = mutableListOf<SavedMediaItem>()
                            var totalBytes = 0L
                            var items = carouselSpec.items
                            var refreshed = false
                            val selectedIndices = items.map { it.index }
                            val stagedFiles = selectedIndices.indices.map { idx ->
                                val itemStart = idx * 100f / items.size
                                val itemEnd = (idx + 1) * 100f / items.size
                                val staged = File(tempDir, "item_$idx.download")
                                suspend fun transfer(): String? {
                                    val item = items[idx]
                                    return transferMedia(
                                        transport, item.url, staged, DownloadStage.DOWNLOADING,
                                        itemStart, itemEnd, ::reportProgress, allowParallel = item.isVideo
                                    )
                                }
                                val type = try {
                                    transfer()
                                } catch (e: MediaHttpException) {
                                    if (refreshed || !e.mayBeExpired) throw e
                                    items = refreshCarousel(selectedIndices).items
                                    refreshed = true
                                    transfer()
                                }
                                val ext = carouselExtension(items[idx], type)
                                val output = File(tempDir, "item_$idx.$ext")
                                check(staged.renameTo(output)) { "Unable to prepare a downloaded item." }
                                output
                            }

                            reportProgress(TransferProgress(DownloadStage.SAVING))
                            for ((idx, file) in stagedFiles.withIndex()) {
                                currentCoroutineContext().ensureActive()
                                val desiredName = if (items.size > 1) "${title}_${idx + 1}" else title
                                val saved = MediaStoreSaver.saveFileToDeviceStorage(
                                    applicationContext, file, desiredName, subfolder, treeUri, treeLabel
                                )
                                publishedUris += saved.contentUri.toString()
                                file.delete()
                                savedEntries += SavedMediaItem(
                                    uri = saved.contentUri.toString(),
                                    mimeType = saved.mimeType,
                                    label = if (items[idx].isVideo) "Video ${idx + 1}" else "Photo ${idx + 1}",
                                    isVideo = items[idx].isVideo
                                )
                                totalBytes += saved.sizeBytes
                            }

                            val vidCount = savedEntries.count { it.isVideo }
                            val imgCount = savedEntries.count { !it.isVideo }
                            val folderLabel = when {
                                treeUri != null -> "Saved to ${treeLabel ?: "selected folder"}"
                                vidCount > 0 && imgCount > 0 -> "Saved to Movies & Pictures/$subfolder"
                                imgCount > 0 -> "Saved to Pictures/$subfolder"
                                else -> "Saved to Movies/$subfolder"
                            }
                            val savedJson = Json.encodeToString(savedEntries)

                            complete({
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
                            }, folderLabel)
                        } else {
                            val finalDirectFile = tryDirectOkHttpPipeline(
                                transport = transport,
                                awaitLegacyFfmpegReady = app::awaitLegacyFfmpegReady,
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
                                    url = url,
                                    title = title,
                                    platform = platform,
                                    mode = mode,
                                    formatSelector = formatSelector,
                                    audioCodec = audioCodec,
                                    audioBitrate = audioBitrate,
                                    embedCover = embedCover,
                                    useSavedCookies = useSavedCookies,
                                    tempDir = tempDir,
                                    reportProgress = ::reportProgress
                                )
                            }

                            currentCoroutineContext().ensureActive()

                            reportProgress(TransferProgress(DownloadStage.SAVING))
                            val saved = MediaStoreSaver.saveFileToDeviceStorage(
                                context = applicationContext,
                                sourceFile = finalFile,
                                desiredTitle = title,
                                subfolder = subfolder,
                                treeUriString = treeUri,
                                treeLabel = treeLabel
                            )
                            publishedUris += saved.contentUri.toString()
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

                            complete({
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
                            }, saved.folderLabel)
                        }
                    } finally {
                        progressUpdates.close()
                        publisher.cancel()
                    }
                }
            }
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (activeAttempts[recordId] != tempDir) return@withContext Result.retry()
            val notice = if (e is MediaHttpException) null else MediaRestrictionClassifier.classify(
                rawError = e.message,
                platform = platform,
                usedSavedCookies = useSavedCookies && app.cookieVault.hasCookies(platform)
            )
            if (notice?.type?.name == "COOKIE_EXPIRED") app.cookieVault.markSessionExpired(platform)
            app.database.updateActiveDownload(recordId) {
                it.copy(
                    stageName = DownloadStage.FAILED.name,
                    speedText = "",
                    etaSeconds = 0L,
                    errorMessage = notice?.message ?: e.message?.take(200) ?: "Download failed."
                )
            }
            Result.failure()
        } finally {
            val interrupted = !currentCoroutineContext().isActive || isStopped
            if (activeAttempts.remove(recordId, tempDir)) {
                if (interrupted) {
                    app.database.updateActiveDownload(recordId) {
                        it.copy(
                            stageName = DownloadStage.QUEUED.name,
                            progressPercent = -1f,
                            speedText = "Waiting to resume",
                            etaSeconds = 0L
                        )
                    }
                    Log.i("DownloadEngine", "Android interrupted $recordId. Waiting for WorkManager to resume it.")
                } else {
                    DirectStreamRegistry.remove(recordId)
                }
            }
            notificationManager.cancel(notifId)
            if (!completed) publishedUris.forEach { MediaStoreSaver.deleteMediaFromDevice(applicationContext, it) }
            tempDir.deleteRecursively()
        }
    }

    private fun carouselExtension(item: CarouselItem, type: String?): String {
        if (item.isVideo) {
            check(type == null || type == "application/octet-stream" || type.startsWith("video/")) {
                "The server returned an unexpected file type for a video."
            }
            return when (type) {
                "video/webm" -> "webm"
                "video/x-matroska" -> "mkv"
                else -> "mp4"
            }
        }
        return when (type) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/jpeg" -> "jpg"
            "image/avif" -> "avif"
            "image/gif" -> "gif"
            null, "application/octet-stream" -> item.url.substringBefore('?').substringAfterLast('.')
                .lowercase().takeIf { it in setOf("png", "webp", "jpg", "jpeg", "avif", "gif") } ?: "jpg"
            else -> error("The server returned an unexpected file type for a photo.")
        }
    }

    private suspend fun tryDirectOkHttpPipeline(
        transport: DirectMediaDownloader,
        awaitLegacyFfmpegReady: suspend () -> Unit,
        spec: DirectStreamSpec?,
        mode: MediaMode,
        title: String,
        tempDir: File,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCover: Boolean,
        reportProgress: (TransferProgress) -> Unit
    ): File? {
        if (spec == null) return null
        val safeBase = MediaUrlValidator.sanitizeFilename(title)
        EngineDiagnostics.begin(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams")

        try {
            if (mode == MediaMode.AUDIO) {
                val url = spec.audioUrl ?: return null
                val raw = File(tempDir, "raw_audio.${spec.audioExt}")
                val cover = if (embedCover && audioCodec != AudioCodecFormat.WAV) spec.thumbnailUrl else null
                val coverFile = coroutineScope {
                    val coverJob = async {
                        if (cover == null) return@async null
                        val candidate = File(tempDir, "cover.jpg")
                        try {
                            transport.download(cover, candidate, allowParallel = false)
                            candidate
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                    transferMedia(transport, url, raw, DownloadStage.DOWNLOADING_AUDIO, 0f, 100f, reportProgress, allowParallel = true)
                    coverJob.await()
                }
                EngineDiagnostics.success(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams")

                reportProgress(TransferProgress(DownloadStage.MERGING_FFMPEG))
                val outAudio = File(tempDir, "$safeBase.${audioCodec.ext}")
                awaitLegacyFfmpegReady()
                MediaProcessingRouter.convertAudio(applicationContext, raw, coverFile, outAudio, audioCodec, audioBitrate)
                return outAudio
            }

            val videoUrl = spec.videoUrl ?: return null
            val audioUrl = spec.audioUrl
            val rawVideo = File(tempDir, "$safeBase.${spec.videoExt}")
            if (audioUrl == null) {
                transferMedia(transport, videoUrl, rawVideo, DownloadStage.DOWNLOADING, 0f, 100f, reportProgress)
                    EngineDiagnostics.success(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams")
                return rawVideo
            }
            val rawAudio = File(tempDir, "raw_audio.${spec.audioExt}")
            val trackProgress = VideoTrackProgress()
            val started = SystemClock.elapsedRealtime()
            reportProgress(TransferProgress(DownloadStage.DOWNLOADING))
            coroutineScope {
                val audio = async {
                    transport.download(audioUrl, rawAudio, allowParallel = true) { bytes, total ->
                        reportProgress(trackProgress.update(isAudio = true, bytes, total, elapsedMs = SystemClock.elapsedRealtime() - started))
                    }
                    reportProgress(trackProgress.update(isAudio = true, rawAudio.length(), rawAudio.length(), finished = true))
                }
                transport.download(videoUrl, rawVideo, allowParallel = true) { bytes, total ->
                    reportProgress(trackProgress.update(isAudio = false, bytes, total, elapsedMs = SystemClock.elapsedRealtime() - started))
                }
                reportProgress(trackProgress.update(isAudio = false, rawVideo.length(), rawVideo.length(), finished = true))
                audio.await()
            }
            EngineDiagnostics.success(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams")

            reportProgress(TransferProgress(DownloadStage.MERGING_FFMPEG))
            val mergedMp4 = File(tempDir, "merged.mp4")
            return MediaProcessingRouter.mergeVideoAndAudio(applicationContext, rawVideo, rawAudio, mergedMp4)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediaHttpException) {
            EngineDiagnostics.report(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams", EngineState.FAILED, EngineErrorCategory.IO)
            if (e.serverAskedToWait) throw e
            Log.i("DownloadEngine", "Direct media request returned HTTP ${e.status}")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            EngineDiagnostics.failure(applicationContext, MediaEngineId.DIRECT_HTTP, "download_streams", e)
            Log.i("DownloadEngine", "Direct media transfer unavailable: ${e.javaClass.simpleName}")
        }
        return null
    }

    private suspend fun transferMedia(
        transport: DirectMediaDownloader,
        url: String,
        file: File,
        stage: DownloadStage,
        startPct: Float,
        endPct: Float,
        reportProgress: (TransferProgress) -> Unit,
        allowParallel: Boolean = true
    ): String? {
        val started = SystemClock.elapsedRealtime()
        val nextSample = AtomicLong(started + 250L)
        reportProgress(TransferProgress(stage))
        return transport.download(url, file, allowParallel) { written, total ->
            val now = SystemClock.elapsedRealtime()
            val due = nextSample.get()
            if (now < due || !nextSample.compareAndSet(due, now + 250L)) return@download
            val progress = transferPercent(written, total)?.let { fraction ->
                (startPct + (endPct - startPct) * fraction / 100f).toInt()
            }
            val seconds = (now - started).coerceAtLeast(100) / 1000.0
            val speed = written / seconds
            val eta = if (total > written && speed > 0) ((total - written) / speed).toLong() else 0L
            reportProgress(TransferProgress(stage, progress, if (speed >= 1024) formatSpeed(speed) else "", eta))
        }
    }

    private suspend fun runYtDlpFallbackPipeline(
        app: PulseTubeApp,
        url: String,
        title: String,
        platform: MediaPlatform,
        mode: MediaMode,
        formatSelector: String,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCover: Boolean,
        useSavedCookies: Boolean,
        tempDir: File,
        reportProgress: (TransferProgress) -> Unit
    ): File = app.cookieVault.withCookieFile(platform, useSavedCookies) { cookieFile ->
        reportProgress(TransferProgress(DownloadStage.PREPARING))
        app.awaitYtDlpReady()
        app.awaitLegacyFfmpegReady()

        val safeBase = MediaUrlValidator.sanitizeFilename(title).replace("%", "%%")
        val outputTemplate = "${tempDir.absolutePath}/$safeBase.%(ext)s"
        val isYouTube = platform == MediaPlatform.YOUTUBE || platform == MediaPlatform.YOUTUBE_MUSIC
        val cachedInfo = if (isYouTube) {
            app.mediaExtractor.getYouTubeInfo(url, cookieFile != null)
        } else null
        val infoFile = cachedInfo?.let { info ->
            File(tempDir, "source.info.json").apply { writeText(info) }
        }
        val request = if (infoFile != null) {
            Log.i("DownloadEngine", "Reusing YouTube preview metadata")
            YoutubeDLRequest(emptyList<String>()).addOption("--load-info-json", infoFile.absolutePath)
        } else {
            YoutubeDLRequest(url)
        }

        request.apply {
            addOption("-o", outputTemplate)
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--newline")
            addOption("--progress")
            addOption("--progress-delta", "0.75")
            addOption("--cache-dir", app.mediaExtractor.ytDlpCacheDir)
            addOption("--progress-template", YtDlpTransferSample.TEMPLATE)
            addOption("--socket-timeout", "10")
            addOption("--extractor-retries", "1")
            addOption("--concurrent-fragments", "4")
            addOption("--retries", "2")
            addOption("--fragment-retries", "2")
            addOption("--retry-sleep", "http:exp=1:4")
            addOption("--retry-sleep", "fragment:exp=1:4")
            addOption("--abort-on-unavailable-fragments")
            if (cookieFile != null && cookieFile.exists()) {
                addOption("--cookies", cookieFile.absolutePath)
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
                addOption("--remux-video", "mp4")
            }
        }

        val startupTimeout = when {
            infoFile != null -> 65_000L
            isYouTube -> 150_000L
            else -> 35_000L
        }
        executeYtDlp(request, tempDir.name, startupTimeoutMs = startupTimeout, stallTimeoutMs = 75_000L) { _, _, line ->
            val sample = YtDlpTransferSample.parse(line, mode == MediaMode.AUDIO)
            if (sample != null) {
                reportProgress(
                    TransferProgress(
                        sample.stage,
                        sample.percent,
                        if (sample.bytesPerSecond > 0) formatSpeed(sample.bytesPerSecond) else "",
                        sample.etaSeconds
                    )
                )
            } else if (line.startsWith("[download] Destination:")) {
                val stage = if (mode == MediaMode.AUDIO) DownloadStage.DOWNLOADING_AUDIO else DownloadStage.DOWNLOADING
                reportProgress(TransferProgress(stage, speed = "Connecting to media server"))
            } else if (line.startsWith("[Merger]") || line.startsWith("[ExtractAudio]") ||
                line.startsWith("[VideoRemuxer]") || line.startsWith("[ffmpeg]")
            ) {
                reportProgress(TransferProgress(DownloadStage.MERGING_FFMPEG))
            }
        }

        val outputFiles = tempDir.listFiles()
            ?.filter {
                it.isFile && it.length() > 0L && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    ((mode == MediaMode.AUDIO && it.extension.lowercase() == audioCodec.ext) ||
                        (mode == MediaMode.VIDEO && it.extension.lowercase() in setOf("mp4", "mkv", "webm")))
            }
            ?.sortedByDescending { it.length() }
            .orEmpty()

        outputFiles.firstOrNull()
            ?: throw IllegalStateException("The downloader did not produce the selected media format.")
    }

    private fun formatSpeed(bytesPerSec: Double): String {
        val mb = bytesPerSec / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB/s", mb) else String.format("%.0f KB/s", (bytesPerSec / 1024.0).coerceAtLeast(1.0))
    }

    private fun createForegroundInfo(notifId: Int, title: String, progress: TransferProgress): ForegroundInfo {
        val notification = buildProgressNotification(title, progress)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildProgressNotification(title: String, progress: TransferProgress): Notification {
        val status = when {
            progress.percent != null -> "${progress.stage.label} · ${progress.percent}%"
            progress.speed.isNotBlank() -> "${progress.stage.label} · ${progress.speed}"
            else -> progress.stage.label
        }
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(applicationContext, PulseTubeApp.CHANNEL_DOWNLOADS)
            .setContentTitle(title.take(48))
            .setContentText(status)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.percent ?: 0, progress.percent == null)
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
