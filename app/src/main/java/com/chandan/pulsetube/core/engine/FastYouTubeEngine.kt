package com.chandan.pulsetube.core.engine

import com.chandan.pulsetube.core.model.AudioBitrateOption
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.MediaPreview
import com.chandan.pulsetube.core.model.RestrictionNotice
import com.chandan.pulsetube.core.model.RestrictionType
import com.chandan.pulsetube.core.model.SearchResultItem
import com.chandan.pulsetube.core.model.VideoFormatOption
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException

private class OkHttpNewPipeDownloader(
    private val client: OkHttpClient
) : Downloader() {

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: NpRequest): NpResponse {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val reqBuilder = Request.Builder().url(url)
        var hasUa = false
        for ((key, values) in headers) {
            if (key.equals("User-Agent", ignoreCase = true)) hasUa = true
            values.forEach { v -> reqBuilder.addHeader(key, v) }
        }
        if (!hasUa) {
            reqBuilder.header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
        }

        val body = dataToSend?.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
        when (httpMethod.uppercase()) {
            "HEAD" -> reqBuilder.head()
            "POST" -> reqBuilder.post(body ?: ByteArray(0).toRequestBody(null))
            "PUT" -> reqBuilder.put(body ?: ByteArray(0).toRequestBody(null))
            else -> reqBuilder.get()
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 429) {
                throw ReCaptchaException("reCAPTCHA challenge requested", url)
            }
            val respBody = resp.body?.string()
            val latestUrl = resp.request.url.toString()
            return NpResponse(
                resp.code,
                resp.message,
                resp.headers.toMultimap(),
                respBody,
                latestUrl
            )
        }
    }
}

sealed class FastYouTubeResult {
    data class Success(val preview: MediaPreview) : FastYouTubeResult()
    data class LiveBlocked(val notice: RestrictionNotice) : FastYouTubeResult()
    data class FallbackToYtDlp(val reason: String) : FastYouTubeResult()
}

object FastYouTubeEngine {

    @Volatile
    private var initialized = false

    @Synchronized
    fun ensureInitialized(httpClient: OkHttpClient) {
        if (initialized) return
        NewPipe.init(OkHttpNewPipeDownloader(httpClient), Localization("en", "IN"), ContentCountry("IN"))
        initialized = true
    }

    fun search(httpClient: OkHttpClient, query: String, platform: MediaPlatform): List<SearchResultItem> {
        ensureInitialized(httpClient)
        val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query)
        val searchInfo = SearchInfo.getInfo(ServiceList.YouTube, qh)
        return searchInfo.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .filter { it.streamType != StreamType.LIVE_STREAM && it.streamType != StreamType.AUDIO_LIVE_STREAM }
            .take(10)
            .map { item ->
                val watchUrl = item.url
                val thumb = item.thumbnails.maxByOrNull { it.width }?.url
                val targetUrl = if (platform == MediaPlatform.YOUTUBE_MUSIC) {
                    watchUrl.replace("https://www.youtube.com", "https://music.youtube.com")
                } else watchUrl

                SearchResultItem(
                    id = watchUrl.substringAfter("v=").substringBefore("&").ifBlank { watchUrl.hashCode().toString() },
                    title = item.name ?: "Track",
                    subtitle = "${item.uploaderName ?: "YouTube"} • ${platform.displayName}",
                    durationText = formatDuration(item.duration),
                    platformName = platform.name,
                    url = targetUrl,
                    thumbnailUrl = thumb
                )
            }
    }

    fun extractPreview(httpClient: OkHttpClient, canonicalUrl: String, platform: MediaPlatform): FastYouTubeResult {
        ensureInitialized(httpClient)
        return try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)

            if (info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) {
                return FastYouTubeResult.LiveBlocked(
                    RestrictionNotice(
                        type = RestrictionType.LIVE_STREAM,
                        title = "Active Live Stream / Premiere",
                        message = "Ongoing live streams and upcoming premieres don't have a finished file yet. Wait until the broadcast ends, then download the replay.",
                        platform = platform
                    )
                )
            }

            if (info.contentAvailability == ContentAvailability.MEMBERSHIP) {
                return FastYouTubeResult.FallbackToYtDlp("members-only content")
            }

            val bestAudio = pickBestAudio(info.audioStreams)
            val audioUrl = bestAudio?.takeIf { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }?.content
            val audioExt = bestAudio?.format?.suffix ?: "m4a"
            val audioBytes = bestAudio?.itagItem?.contentLength?.takeIf { it > 0L } ?: 0L

            val durationSec = info.duration.coerceAtLeast(0L)
            val videoId = canonicalUrl.substringAfter("v=").substringBefore("&").ifBlank { null }
            val thumb = info.thumbnails
                .filter { it.url.startsWith("http") }
                .sortedByDescending { it.width }
                .firstOrNull { !it.url.contains("maxresdefault", ignoreCase = true) }?.url
                ?: info.thumbnails.maxByOrNull { it.width }?.url
                ?: videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

            val videoOptions = buildVideoOptions(
                videoOnly = info.videoOnlyStreams,
                muxed = info.videoStreams,
                bestAudioUrl = audioUrl,
                bestAudioExt = audioExt,
                bestAudioBytes = audioBytes,
                durationSec = durationSec
            )

            val onlyLowMuxed = videoOptions.all { it.height <= 360 } && info.videoOnlyStreams.none {
                it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
            }
            if (videoOptions.isEmpty() || onlyLowMuxed) {
                return FastYouTubeResult.FallbackToYtDlp("Adaptive HD streams incomplete in NewPipe")
            }

            FastYouTubeResult.Success(
                MediaPreview(
                    url = canonicalUrl,
                    canonicalUrl = canonicalUrl,
                    platform = platform,
                    title = info.name ?: "YouTube Media",
                    uploader = "${info.uploaderName ?: "YouTube"} • ${platform.displayName}",
                    durationSeconds = durationSec,
                    durationText = formatDuration(durationSec),
                    thumbnailUrl = thumb,
                    videoFormats = videoOptions,
                    audioBitrates = listOf(
                        AudioBitrateOption(320, "320kbps Studio", estimateSizeText(durationSec, 320)),
                        AudioBitrateOption(192, "192kbps High", estimateSizeText(durationSec, 192)),
                        AudioBitrateOption(128, "128kbps Standard", estimateSizeText(durationSec, 128))
                    ),
                    directBestAudioUrl = audioUrl,
                    directBestAudioExt = audioExt
                )
            )
        } catch (cna: ContentNotAvailableException) {
            FastYouTubeResult.FallbackToYtDlp(cna.message ?: "Content unavailable / restricted")
        } catch (t: Throwable) {
            FastYouTubeResult.FallbackToYtDlp(t.message ?: "NewPipe fallback")
        }
    }

    private fun pickBestAudio(streams: List<AudioStream>): AudioStream? {
        val progressive = streams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("http") }
        // Prefer M4A (AAC) for instant zero-reencode MP4 muxing, then highest bitrate
        return progressive
            .sortedWith(
                compareByDescending<AudioStream> { it.format?.suffix.equals("m4a", ignoreCase = true) }
                    .thenByDescending { it.averageBitrate }
            )
            .firstOrNull()
    }

    private fun buildVideoOptions(
        videoOnly: List<VideoStream>,
        muxed: List<VideoStream>,
        bestAudioUrl: String?,
        bestAudioExt: String,
        bestAudioBytes: Long,
        durationSec: Long
    ): List<VideoFormatOption> {
        val candidates = (videoOnly + muxed).filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("http")
        }
        val buckets = listOf(
            2160 to Triple("4K 2160p UHD", "MP4 / WebM + AAC", "UHD"),
            1440 to Triple("2K 1440p", "VP9 / MP4 + AAC", "2K"),
            1080 to Triple("1080p Full HD", "H.264 / VP9 + AAC", "FHD"),
            720 to Triple("720p HD", "H.264 + AAC", null),
            480 to Triple("480p", "Compact MP4", null),
            360 to Triple("360p", "Data Saver MP4", null)
        )

        val options = mutableListOf<VideoFormatOption>()
        for ((targetTier, meta) in buckets) {
            val matching = candidates
                .filter { VideoResolutionTier.classify(it.width, it.height, it.resolution) == targetTier }
                .sortedWith(
                    compareByDescending<VideoStream> { it.format?.suffix.equals("mp4", ignoreCase = true) }
                        .thenByDescending { it.fps }
                        .thenByDescending { it.bitrate }
                )
            val chosen = matching.firstOrNull() ?: continue
            val isMuxed = chosen in muxed && targetTier <= 720
            val needsAudio = !isMuxed || bestAudioUrl != null
            if (!isMuxed && bestAudioUrl == null) continue

            val vLen = chosen.itagItem?.contentLength?.takeIf { it > 0L } ?: 0L
            val estSize = if (vLen > 0L) {
                val total = if (isMuxed) vLen else vLen + bestAudioBytes
                formatSize(total)
            } else {
                val kbps = when (targetTier) {
                    2160 -> 14000
                    1440 -> 8000
                    1080 -> 4000
                    720 -> 2000
                    480 -> 1000
                    else -> 600
                }
                estimateSizeText(durationSec, kbps)
            }

            val dimCap = VideoResolutionTier.maxDimForTier(targetTier)
            options += VideoFormatOption(
                resolution = "${targetTier}p",
                label = meta.first,
                techDetail = "${chosen.fps}fps • ${chosen.codec ?: meta.second}",
                estimatedSizeText = estSize,
                formatSelector = "bestvideo[width<=$dimCap][height<=$dimCap]+bestaudio/bestvideo[height<=$targetTier]+bestaudio/best",
                badge = meta.third,
                height = targetTier,
                directVideoUrl = chosen.content,
                directVideoExt = chosen.format?.suffix ?: "mp4",
                directAudioUrl = if (isMuxed) null else if (needsAudio) bestAudioUrl else null,
                directAudioExt = if (isMuxed) null else bestAudioExt
            )
        }
        return options
    }

    private fun estimateSizeText(durationSeconds: Long, totalKbps: Int): String {
        if (durationSeconds <= 0L) return "Auto"
        val bytes = (durationSeconds * totalKbps * 1000L) / 8L
        return "~${formatSize(bytes)}"
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0) else String.format("%.1f MB", mb.coerceAtLeast(0.1))
    }

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "N/A"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }
}

object VideoResolutionTier {
    private val labelRegex = Regex("(\\d{3,4})p", RegexOption.IGNORE_CASE)

    fun maxDimForTier(tier: Int): Int = when (tier) {
        2160 -> 3840
        1440 -> 2560
        1080 -> 1920
        720 -> 1280
        480 -> 854
        else -> 640
    }

    /**
     * Classifies a video stream into standard tiers (2160, 1440, 1080, 720, 480, 360)
     * across ALL aspect ratios (16:9, 2:1 cinema, 21:9 ultrawide, 4:3, 9:16 portrait Shorts).
     */
    fun classify(width: Int, height: Int, resolutionLabel: String? = null): Int? {
        val labelNum = labelRegex.find(resolutionLabel.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (labelNum != null) {
            when (labelNum) {
                2160 -> return 2160
                1440 -> return 1440
                1080 -> return 1080
                720 -> return 720
                480 -> return 480
                360 -> return 360
            }
        }
        val w = width.coerceAtLeast(0)
        val h = height.coerceAtLeast(0)
        if (w == 0 && h == 0) return null

        val maxDim = maxOf(w, h)
        val minDim = if (w > 0 && h > 0) minOf(w, h) else h

        return when {
            maxDim >= 3600 || minDim >= 1900 -> 2160
            maxDim >= 2400 || minDim >= 1250 -> 1440
            maxDim >= 1800 || minDim >= 940 -> 1080
            maxDim >= 1200 || minDim >= 620 -> 720
            maxDim >= 800 || minDim >= 410 -> 480
            maxDim >= 600 || minDim >= 310 -> 360
            else -> null
        }
    }
}
