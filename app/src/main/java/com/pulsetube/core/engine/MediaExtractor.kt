package com.pulsetube.core.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.pulsetube.core.cookies.CookieVault
import com.pulsetube.core.error.MediaRestrictionClassifier
import com.pulsetube.core.model.AudioBitrateOption
import com.pulsetube.core.model.CarouselItem
import com.pulsetube.core.model.ExtractionOutcome
import com.pulsetube.core.model.MediaPlatform
import com.pulsetube.core.model.MediaPreview
import com.pulsetube.core.model.PlaylistEntry
import com.pulsetube.core.model.RestrictionNotice
import com.pulsetube.core.model.RestrictionType
import com.pulsetube.core.model.VideoFormatOption
import com.pulsetube.core.url.MediaUrlValidator
import com.pulsetube.core.url.ParsedMediaLink
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class MediaExtractor(
    private val appContext: Context,
    private val cookieVault: CookieVault,
    cacheDirectory: File,
    private val awaitYtDlpReady: suspend () -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }
    val ytDlpCacheDir = File(cacheDirectory, "yt-dlp").absolutePath
    private val youtubeInfo = YouTubePreviewInfo(SystemClock::elapsedRealtime)
    private val newPipeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(3))

    internal fun getYouTubeInfo(url: String, authenticated: Boolean): String? = youtubeInfo.get(url, authenticated)
    internal fun clearYouTubeInfo() = youtubeInfo.clear()

    private val previewCache = object : LinkedHashMap<String, Pair<Long, MediaPreview>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, MediaPreview>>?): Boolean {
            return size > 30
        }
    }

    @Synchronized
    private fun getCachedPreview(key: String): MediaPreview? {
        val entry = previewCache[key] ?: return null
        if (System.currentTimeMillis() - entry.first > 5L * 60L * 1000L) {
            previewCache.remove(key)
            return null
        }
        return entry.second
    }

    @Synchronized
    private fun putCachedPreview(key: String, preview: MediaPreview) {
        previewCache[key] = System.currentTimeMillis() to preview
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val directDownloader = DirectMediaDownloader(httpClient)
    private val publicPreviewClient = httpClient.newBuilder()
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private suspend fun <T> tryNewPipe(timeoutMs: Long = 9_000L, block: () -> T): T? {
        // The synchronous extractor can still be unwinding after its network call is interrupted.
        val operation = newPipeScope.async { runInterruptible(block = block) }
        return try {
            withTimeoutOrNull(timeoutMs) { operation.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            operation.cancel()
        }
    }

    suspend fun extractPreview(
        rawInput: String,
        useCache: Boolean = true,
        onStatus: (String) -> Unit = {}
    ): ExtractionOutcome = withContext(Dispatchers.IO) {
        val parsed = MediaUrlValidator.parseLink(rawInput)
        val key = when (parsed) {
            is ParsedMediaLink.YouTubeVideo -> parsed.canonicalUrl
            is ParsedMediaLink.YouTubePlaylist -> parsed.canonicalUrl
            is ParsedMediaLink.InstagramMedia -> parsed.canonicalUrl
            is ParsedMediaLink.InstagramProfile -> parsed.canonicalUrl
            is ParsedMediaLink.InstagramAudio -> parsed.canonicalUrl
            is ParsedMediaLink.TwitterStatus -> parsed.canonicalUrl
            else -> null
        }
        if (useCache && key != null) {
            getCachedPreview(key)?.let { return@withContext ExtractionOutcome.Success(it) }
        }
        val outcome = when (parsed) {
            is ParsedMediaLink.Unsupported -> ExtractionOutcome.Error(parsed.reason)

            is ParsedMediaLink.InstagramLive -> ExtractionOutcome.Blocked(
                RestrictionNotice(
                    type = RestrictionType.LIVE_STREAM,
                    title = "Active Instagram Live Broadcast",
                    message = "Instagram Live streams cannot be downloaded while live. Wait until the creator saves the replay as a Reel or Video, then paste that link.",
                    platform = MediaPlatform.INSTAGRAM
                )
            )

            is ParsedMediaLink.YouTubeVideo -> {
                val platform = if (parsed.isMusic) MediaPlatform.YOUTUBE_MUSIC else MediaPlatform.YOUTUBE
                val started = SystemClock.elapsedRealtime()
                EngineDiagnostics.begin(appContext, MediaEngineId.NEW_PIPE, "youtube_preview")
                val fast = tryNewPipe(timeoutMs = 5_000L) {
                    FastYouTubeEngine.extractPreview(publicPreviewClient, parsed.canonicalUrl, platform)
                }
                when (fast) {
                    is FastYouTubeResult.Success, is FastYouTubeResult.LiveBlocked ->
                        EngineDiagnostics.success(appContext, MediaEngineId.NEW_PIPE, "youtube_preview")
                    is FastYouTubeResult.FallbackToYtDlp ->
                        EngineDiagnostics.report(appContext, MediaEngineId.NEW_PIPE, "youtube_preview", EngineState.UNAVAILABLE, EngineErrorCategory.UNSUPPORTED_FORMAT)
                    null ->
                        EngineDiagnostics.report(appContext, MediaEngineId.NEW_PIPE, "youtube_preview", EngineState.UNAVAILABLE, EngineErrorCategory.IO)
                }
                when (fast) {
                    is FastYouTubeResult.Success -> ExtractionOutcome.Success(fast.preview)
                    is FastYouTubeResult.LiveBlocked -> ExtractionOutcome.Blocked(fast.notice)
                    is FastYouTubeResult.FallbackToYtDlp, null -> {
                        Log.i("MediaExtractor", "YouTube preview falling back after ${SystemClock.elapsedRealtime() - started}ms")
                        extractWithAuthFallback(
                            url = parsed.canonicalUrl,
                            platform = platform,
                            isStoryOrHighlight = false,
                            onStatus = onStatus
                        )
                    }
                }
            }

            is ParsedMediaLink.YouTubePlaylist -> extractYouTubePlaylist(parsed.canonicalUrl)

            is ParsedMediaLink.TwitterStatus -> extractTwitter(parsed.username, parsed.statusId, parsed.canonicalUrl)

            is ParsedMediaLink.InstagramAudio -> extractWithAuthFallback(
                url = parsed.canonicalUrl,
                platform = MediaPlatform.INSTAGRAM,
                isStoryOrHighlight = false,
                audioOnlyHint = true
            )

            is ParsedMediaLink.InstagramProfile -> extractInstagramProfile(parsed.username, parsed.canonicalUrl)

            is ParsedMediaLink.InstagramMedia -> {
                val isStoryOrHighlight = parsed.category in setOf("story", "highlight")
                extractInstagramMedia(
                    category = parsed.category,
                    identifier = parsed.identifier,
                    canonicalUrl = parsed.canonicalUrl,
                    isStoryOrHighlight = isStoryOrHighlight
                )
            }
        }
        currentCoroutineContext().ensureActive()
        if (key != null && outcome is ExtractionOutcome.Success && !outcome.preview.usedLocalCookies) {
            putCachedPreview(key, outcome.preview)
        }
        outcome
    }

    private suspend fun extractYouTubePlaylist(canonicalUrl: String): ExtractionOutcome =
        cookieVault.withCookieFile(MediaPlatform.YOUTUBE) { cookieFile ->
          try {
            val req = YoutubeDLRequest(canonicalUrl).apply {
                addOption("--dump-single-json")
                addOption("--flat-playlist")
                addOption("--playlist-end", "35")
                addOption("--socket-timeout", "12")
                addOption("--extractor-retries", "1")
                addOption("--no-warnings")
                addOption("--ignore-config")
            }
            cookieFile?.let {
                req.addOption("--cookies", it.absolutePath)
            }
            awaitYtDlpReady()
            val resp = executeYtDlp(req, "pl_${UUID.randomUUID()}", startupTimeoutMs = 28_000L)
            val root = json.parseToJsonElement(resp.out).jsonObject
            val entries = root["entries"]?.jsonArray?.mapIndexedNotNull { index, item ->
                val obj = item as? JsonObject ?: return@mapIndexedNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Video ${index + 1}"
                val dur = obj["duration"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L
                val uploader = obj["uploader"]?.jsonPrimitive?.contentOrNull ?: "YouTube"
                PlaylistEntry(
                    index = index,
                    videoId = id,
                    title = title,
                    durationText = formatDuration(dur),
                    uploader = uploader,
                    url = "https://www.youtube.com/watch?v=$id",
                    thumbnailUrl = pickThumbnail(obj) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                )
            }.orEmpty()

            if (entries.isEmpty()) {
                return@withCookieFile ExtractionOutcome.Error("Playlist appears empty or private.")
            }

            val title = root["title"]?.jsonPrimitive?.contentOrNull ?: "YouTube Playlist"
            val uploader = root["uploader"]?.jsonPrimitive?.contentOrNull ?: "YouTube"

            ExtractionOutcome.Success(
                MediaPreview(
                    url = canonicalUrl,
                    canonicalUrl = canonicalUrl,
                    platform = MediaPlatform.YOUTUBE,
                    title = "$title (${entries.size} items)",
                    uploader = "$uploader • Playlist",
                    durationSeconds = 0L,
                    durationText = "${entries.size} items",
                    thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
                    videoFormats = defaultVideoOptions(0L),
                    audioBitrates = defaultAudioOptions(0L),
                    playlistEntries = entries,
                    isPlaylist = true,
                usedLocalCookies = cookieFile != null
                )
            )
        } catch (t: Exception) {
            if (t is CancellationException) throw t
            handleExtractionError(
                rawError = t.message,
                platform = MediaPlatform.YOUTUBE,
                targetUrl = canonicalUrl,
                usedSavedCookies = cookieFile != null,
                isStoryOrHighlight = false
            )
          }
        }

    private suspend fun extractTwitter(username: String, statusId: String, canonicalUrl: String): ExtractionOutcome {
        // Strategy 1: Fast vxtwitter / fxtwitter public JSON endpoints (no cookies required)
        val fastPreview = tryFetchVxOrFxTwitter(username, statusId, canonicalUrl)
        if (fastPreview != null) {
            return ExtractionOutcome.Success(fastPreview)
        }

        // Strategy 2: yt-dlp anonymous -> retry with local X cookies if needed
        return extractWithAuthFallback(
            url = canonicalUrl,
            platform = MediaPlatform.TWITTER,
            isStoryOrHighlight = false
        )
    }

    private fun tryFetchVxOrFxTwitter(username: String, statusId: String, canonicalUrl: String): MediaPreview? {
        val endpoints = listOf(
            "https://api.vxtwitter.com/$username/status/$statusId",
            "https://api.fxtwitter.com/$username/status/$statusId"
        )
        for (endpoint in endpoints) {
            try {
                val req = Request.Builder()
                    .url(endpoint)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .build()
                publicPreviewClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use
                    val obj = json.parseToJsonElement(body).jsonObject

                    // vxtwitter format: media_extended
                    val mediaExtended = obj["media_extended"]?.jsonArray
                    if (mediaExtended != null && mediaExtended.isNotEmpty()) {
                        val carousel = mediaExtended.mapIndexedNotNull { idx, elem ->
                            val m = elem.jsonObject
                            val type = m["type"]?.jsonPrimitive?.contentOrNull ?: ""
                            val rawUrl = m["url"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                            val isVid = type == "video" || type == "gif"
                            val finalUrl = if (!isVid && rawUrl.contains("pbs.twimg.com")) {
                                makeTwitterOrigUrl(rawUrl)
                            } else rawUrl
                            val thumb = m["thumbnail_url"]?.jsonPrimitive?.contentOrNull ?: finalUrl
                            CarouselItem(index = idx, url = finalUrl, isVideo = isVid, thumbnailUrl = thumb)
                        }
                        if (carousel.isNotEmpty()) {
                            val author = obj["user_name"]?.jsonPrimitive?.contentOrNull
                                ?: obj["user_screen_name"]?.jsonPrimitive?.contentOrNull
                                ?: "@$username"
                            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.take(80)?.ifBlank { "X Media Post" }
                                ?: "X Media Post"
                            val dur = mediaExtended.firstOrNull()?.jsonObject?.get("duration_millis")
                                ?.jsonPrimitive?.longOrNull?.div(1000L) ?: 0L
                            val hasVideo = carousel.any { it.isVideo }
                            val firstVidUrl = carousel.firstOrNull { it.isVideo }?.url
                            return MediaPreview(
                                url = canonicalUrl,
                                canonicalUrl = canonicalUrl,
                                platform = MediaPlatform.TWITTER,
                                title = text,
                                uploader = "$author • X",
                                durationSeconds = dur,
                                durationText = if (dur > 0) formatDuration(dur) else "${carousel.size} item(s)",
                                thumbnailUrl = carousel.firstOrNull()?.thumbnailUrl,
                                videoFormats = if (hasVideo) listOf(
                                    VideoFormatOption(
                                        resolution = "original",
                                        label = "Original Quality MP4",
                                        techDetail = "Direct X CDN",
                                        estimatedSizeText = "Best",
                                        formatSelector = "best[ext=mp4]/bestvideo+bestaudio/best",
                                        badge = "ORIG",
                                        height = 1080,
                                        directVideoUrl = firstVidUrl,
                                        directVideoExt = "mp4"
                                    )
                                ) else emptyList(),
                                audioBitrates = if (hasVideo) defaultAudioOptions(dur) else emptyList(),
                                carouselItems = carousel,
                                directBestAudioUrl = firstVidUrl,
                                directBestAudioExt = if (firstVidUrl != null) "mp4" else null
                            )
                        }
                    }

                    // fxtwitter format: tweet.media.all
                    val tweet = obj["tweet"]?.jsonObject
                    val mediaAll = tweet?.get("media")?.jsonObject?.get("all")?.jsonArray
                    if (mediaAll != null && mediaAll.isNotEmpty()) {
                        val carousel = mediaAll.mapIndexedNotNull { idx, elem ->
                            val m = elem.jsonObject
                            val type = m["type"]?.jsonPrimitive?.contentOrNull ?: ""
                            val rawUrl = m["url"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                            val isVid = type == "video" || type == "gif"
                            val finalUrl = if (!isVid && rawUrl.contains("pbs.twimg.com")) makeTwitterOrigUrl(rawUrl) else rawUrl
                            val thumb = m["thumbnail_url"]?.jsonPrimitive?.contentOrNull ?: finalUrl
                            CarouselItem(index = idx, url = finalUrl, isVideo = isVid, thumbnailUrl = thumb)
                        }
                        if (carousel.isNotEmpty()) {
                            val author = tweet["author"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "@$username"
                            val text = tweet["text"]?.jsonPrimitive?.contentOrNull?.take(80)?.ifBlank { "X Media Post" } ?: "X Media Post"
                            val hasVideo = carousel.any { it.isVideo }
                            val firstVidUrl = carousel.firstOrNull { it.isVideo }?.url
                            return MediaPreview(
                                url = canonicalUrl,
                                canonicalUrl = canonicalUrl,
                                platform = MediaPlatform.TWITTER,
                                title = text,
                                uploader = "$author • X",
                                durationSeconds = 0L,
                                durationText = "${carousel.size} item(s)",
                                thumbnailUrl = carousel.firstOrNull()?.thumbnailUrl,
                                videoFormats = if (hasVideo) listOf(
                                    VideoFormatOption(
                                        resolution = "original",
                                        label = "Original Quality MP4",
                                        techDetail = "Direct X CDN",
                                        estimatedSizeText = "Best",
                                        formatSelector = "best[ext=mp4]/bestvideo+bestaudio/best",
                                        badge = "ORIG",
                                        height = 1080,
                                        directVideoUrl = firstVidUrl,
                                        directVideoExt = "mp4"
                                    )
                                ) else emptyList(),
                                audioBitrates = if (hasVideo) defaultAudioOptions(0L) else emptyList(),
                                carouselItems = carousel,
                                directBestAudioUrl = firstVidUrl,
                                directBestAudioExt = if (firstVidUrl != null) "mp4" else null
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // fallback to next strategy
            }
        }
        return null
    }

    private fun makeTwitterOrigUrl(photoUrl: String): String {
        val base = photoUrl.substringBefore("?")
        return if (photoUrl.contains("format=")) {
            photoUrl.replace(Regex("name=[^&]+"), "name=orig")
        } else {
            "$base?name=orig"
        }
    }

    private fun extractInstagramProfile(username: String, canonicalUrl: String): ExtractionOutcome {
        return try {
            val req = Request.Builder()
                .url(canonicalUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .build()
            publicPreviewClient.newCall(req).execute().use { resp ->
                val html = resp.body?.string().orEmpty()
                val imgMatch = Regex("<meta\\s+property=[\"']og:image[\"']\\s+content=[\"']([^\"']+)[\"']").find(html)
                    ?: Regex("content=[\"']([^\"']+)[\"']\\s+property=[\"']og:image[\"']").find(html)
                val dpUrl = imgMatch?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
                if (dpUrl != null && MediaUrlValidator.isSafeExternalUrl(dpUrl)) {
                    ExtractionOutcome.Success(
                        MediaPreview(
                            url = canonicalUrl,
                            canonicalUrl = canonicalUrl,
                            platform = MediaPlatform.INSTAGRAM,
                            title = "@$username Profile Photo (HD)",
                            uploader = "@$username • Instagram Profile",
                            durationSeconds = 0L,
                            durationText = "HD Photo",
                            thumbnailUrl = dpUrl,
                            carouselItems = listOf(CarouselItem(0, dpUrl, isVideo = false, thumbnailUrl = dpUrl))
                        )
                    )
                } else {
                    ExtractionOutcome.Error("Could not retrieve profile picture for @$username.")
                }
            }
        } catch (t: Throwable) {
            ExtractionOutcome.Error("Failed to look up Instagram profile @$username: ${t.message ?: "Network error"}")
        }
    }

    private suspend fun extractInstagramMedia(
        category: String,
        identifier: String,
        canonicalUrl: String,
        isStoryOrHighlight: Boolean
    ): ExtractionOutcome {
        // For public Posts & Reels, try fast embed extraction first (~0.3s, no Python spawn);
        // Stories/Highlights or restricted reels seamlessly fall back to yt-dlp (+ cookies).
        if (!isStoryOrHighlight && category in setOf("p", "reel", "reels", "tv")) {
            val embedPreview = try {
                tryInstagramEmbed(identifier, canonicalUrl)
            } catch (e: MediaHttpException) {
                return ExtractionOutcome.Error(e.message ?: rateLimitMessage)
            }
            if (embedPreview != null) {
                return ExtractionOutcome.Success(embedPreview)
            }
        }

        return extractWithAuthFallback(
            url = canonicalUrl,
            platform = MediaPlatform.INSTAGRAM,
            isStoryOrHighlight = isStoryOrHighlight
        )
    }

    private fun tryInstagramEmbed(shortcode: String, canonicalUrl: String): MediaPreview? {
        return try {
            val embedUrl = "https://www.instagram.com/p/$shortcode/embed/"
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36")
                .build()
            publicPreviewClient.newCall(req).execute().use { resp ->
                if (resp.code == 429) throw MediaHttpException(resp.code, resp.header("Retry-After"))
                if (!resp.isSuccessful) return null
                val html = resp.body?.string().orEmpty()
                val items = parseInstagramMedia(html)
                if (items.isEmpty()) return null

                val hasVideo = items.any { it.isVideo }
                val firstVidUrl = items.firstOrNull { it.isVideo }?.url
                MediaPreview(
                    url = canonicalUrl,
                    canonicalUrl = canonicalUrl,
                    platform = MediaPlatform.INSTAGRAM,
                    title = if (items.size > 1) "Instagram Carousel (${items.size} items)" else "Instagram Media",
                    uploader = "Instagram",
                    durationSeconds = 0L,
                    durationText = if (items.size > 1) "${items.size} items" else "HD",
                    thumbnailUrl = items.firstOrNull()?.thumbnailUrl,
                    videoFormats = if (hasVideo) listOf(
                        VideoFormatOption(
                            resolution = "original",
                            label = "Original IG Video",
                            techDetail = "Direct IG CDN • MP4",
                            estimatedSizeText = "Original",
                            formatSelector = "best[ext=mp4]/bestvideo+bestaudio/best",
                            badge = "ORIG",
                            height = 1080,
                            directVideoUrl = firstVidUrl,
                            directVideoExt = "mp4"
                        )
                    ) else emptyList(),
                    audioBitrates = if (hasVideo) defaultAudioOptions(0L) else emptyList(),
                    carouselItems = items,
                    directBestAudioUrl = firstVidUrl,
                    directBestAudioExt = if (firstVidUrl != null) "mp4" else null
                )
            }
        } catch (e: MediaHttpException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun parseInstagramMedia(html: String): List<CarouselItem> {
        val text = html.replace("\\\"", "\"")
        val typePattern = Regex(""""__typename"\s*:\s*"(GraphVideo|GraphImage|GraphSidecar)"""")
        val urlPattern = Regex(""""(display_url|video_url)"\s*:\s*"(https:[^"]+)"""")
        fun urls(data: String): List<Pair<String, String>> = urlPattern.findAll(data).mapNotNull { match ->
            val url = match.groupValues[2].replace("\\u0026", "&").replace("\\/", "/")
            url.takeIf(MediaUrlValidator::isSafeExternalUrl)?.let { match.groupValues[1] to it }
        }.toList()

        val nodes = typePattern.findAll(text).toList()
        if (nodes.isNotEmpty()) {
            val items = nodes.mapIndexedNotNull { idx, node ->
                val end = minOf(nodes.getOrNull(idx + 1)?.range?.first ?: text.length, node.range.last + 5000)
                val links = urls(text.substring(node.range.last + 1, end))
                val thumbnail = links.firstOrNull { it.first == "display_url" }?.second
                when (node.groupValues[1]) {
                    "GraphVideo" -> {
                        val video = links.firstOrNull { it.first == "video_url" }?.second ?: return emptyList()
                        CarouselItem(idx, video, true, thumbnail)
                    }
                    "GraphImage" -> thumbnail?.let { CarouselItem(idx, it, false, it) } ?: return emptyList()
                    else -> null
                }
            }
            if (items.isNotEmpty()) return items.distinctBy { it.url }.mapIndexed { idx, item -> item.copy(index = idx) }
        }
        val links = urls(text)
        val videos = links.filter { it.first == "video_url" }.map { it.second }.distinct()
        val images = links.filter { it.first == "display_url" }.map { it.second }.distinct()
        return when {
            videos.size == 1 && images.size <= 1 -> listOf(CarouselItem(0, videos.single(), true, images.firstOrNull()))
            videos.isEmpty() && images.size == 1 -> listOf(CarouselItem(0, images.single(), false, images.single()))
            else -> emptyList()
        }
    }

    private suspend fun extractWithAuthFallback(
        url: String,
        platform: MediaPlatform,
        isStoryOrHighlight: Boolean,
        audioOnlyHint: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): ExtractionOutcome = cookieVault.withCookieFile(platform) { savedCookieFile ->

        // Attempt 1: If IG Story/Highlight and we already have cookies, use them straightaway; otherwise try anonymous first!
        val firstPassUsesCookies = isStoryOrHighlight && savedCookieFile != null
        val firstAttempt = runCatching {
            fetchYtDlpPreview(url, platform, if (firstPassUsesCookies) savedCookieFile else null, audioOnlyHint, onStatus)
        }

        if (firstAttempt.isSuccess) {
            return@withCookieFile ExtractionOutcome.Success(firstAttempt.getOrThrow())
        }

        val firstFailure = firstAttempt.exceptionOrNull()
        if (firstFailure is CancellationException) throw firstFailure
        val firstErr = firstFailure?.message
        if (isRateLimited(firstErr)) return@withCookieFile ExtractionOutcome.Error(rateLimitMessage)
        val firstNotice = MediaRestrictionClassifier.classify(
            rawError = firstErr,
            platform = platform,
            usedSavedCookies = firstPassUsesCookies,
            isStoryOrHighlight = isStoryOrHighlight
        )

        // Never retry Live streams or DRM with cookies
        if (firstNotice != null && !firstNotice.type.canRetryWithLogin) {
            return@withCookieFile ExtractionOutcome.Blocked(firstNotice)
        }

        // Attempt 2: Anonymous failed on an auth-gated resource, and user has saved cookies locally -> auto-retry!
        if (!firstPassUsesCookies && savedCookieFile != null && firstNotice?.type?.canRetryWithLogin == true) {
            val secondAttempt = runCatching {
                fetchYtDlpPreview(url, platform, savedCookieFile, audioOnlyHint, onStatus)
            }
            if (secondAttempt.isSuccess) {
                return@withCookieFile ExtractionOutcome.Success(secondAttempt.getOrThrow())
            }
            val secondFailure = secondAttempt.exceptionOrNull()
            if (secondFailure is CancellationException) throw secondFailure
            val secondErr = secondFailure?.message
            if (isRateLimited(secondErr)) return@withCookieFile ExtractionOutcome.Error(rateLimitMessage)
            val secondNotice = MediaRestrictionClassifier.classify(
                rawError = secondErr,
                platform = platform,
                usedSavedCookies = true,
                isStoryOrHighlight = isStoryOrHighlight
            )
            if (secondNotice != null) {
                if (secondNotice.type == RestrictionType.COOKIE_EXPIRED || secondNotice.type == RestrictionType.BOT_CHECK) {
                    cookieVault.markSessionExpired(platform)
                    return@withCookieFile ExtractionOutcome.AuthRequired(secondNotice, url)
                }
                return@withCookieFile if (secondNotice.type.canRetryWithLogin) {
                    ExtractionOutcome.AuthRequired(secondNotice, url)
                } else {
                    ExtractionOutcome.Blocked(secondNotice)
                }
            }
            return@withCookieFile ExtractionOutcome.Error(cleanErrorMessage(secondErr))
        }

        // No saved cookies yet -> prompt user cleanly if login can unlock this
        if (firstNotice != null) {
            if (firstPassUsesCookies && firstNotice.type == RestrictionType.COOKIE_EXPIRED) {
                cookieVault.markSessionExpired(platform)
            }
            return@withCookieFile if (firstNotice.type.canRetryWithLogin) {
                ExtractionOutcome.AuthRequired(firstNotice, url)
            } else {
                ExtractionOutcome.Blocked(firstNotice)
            }
        }

        if (isStoryOrHighlight) {
            return@withCookieFile ExtractionOutcome.AuthRequired(
                RestrictionNotice(
                    type = RestrictionType.STORY_OR_HIGHLIGHT_LOGIN,
                    title = "Instagram Sign-In Needed",
                    message = "Instagram requires a signed-in account to fetch Stories and Highlights. Sign in inside PulseTube (stored strictly on your phone).",
                    platform = MediaPlatform.INSTAGRAM
                ),
                url
            )
        }

        ExtractionOutcome.Error(cleanErrorMessage(firstErr))
    }

    private suspend fun fetchYtDlpPreview(
        url: String,
        platform: MediaPlatform,
        cookieFile: File?,
        audioOnlyHint: Boolean,
        onStatus: (String) -> Unit
    ): MediaPreview {
        val isYouTube = platform == MediaPlatform.YOUTUBE || platform == MediaPlatform.YOUTUBE_MUSIC
        awaitYtDlpReady()
        val started = SystemClock.elapsedRealtime()

        suspend fun readInfo(quick: Boolean): Pair<YoutubeDLResponse, JsonObject> {
            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--ignore-config")
                addOption("--cache-dir", ytDlpCacheDir)
                addOption("--socket-timeout", if (quick) "10" else "12")
                addOption("--extractor-retries", if (quick) "0" else "1")
                if (quick) {
                    addOption("--no-check-formats")
                    addOption("--extractor-args", "youtube:player_client=android_sdkless;skip=hls,dash;player_skip=webpage,configs")
                }
                if (cookieFile != null && cookieFile.exists()) {
                    addOption("--cookies", cookieFile.absolutePath)
                }
            }
            val deadline = if (quick) 34_000L else if (isYouTube) 145_000L else 25_000L
            val response = executeYtDlp(request, "probe_${UUID.randomUUID()}", startupTimeoutMs = deadline)
            return response to json.parseToJsonElement(response.out).jsonObject
        }

        val preview = if (isYouTube && cookieFile == null) {
            onStatus("Checking YouTube formats")
            try {
                readInfo(quick = true).takeIf { (_, data) ->
                    hasQuickYouTubeFormats(data)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRateLimited(e.message)) throw e
                val reason = when {
                    e.message?.contains("timed out", ignoreCase = true) == true -> "request timed out"
                    e is java.io.IOException -> "lookup deadline"
                    else -> e.javaClass.simpleName
                }
                Log.i("MediaExtractor", "Quick YouTube preview needs compatibility lookup ($reason)")
                null
            }
        } else null

        val (resp, root) = preview ?: run {
            if (isYouTube) onStatus("Checking additional YouTube formats")
            readInfo(quick = false)
        }
        Log.i("MediaExtractor", "${platform.name} yt-dlp preview ready in ${SystemClock.elapsedRealtime() - started}ms")

        // Pre-flight live stream / upcoming premiere check
        val isLive = root["is_live"]?.jsonPrimitive?.booleanOrNull == true
        val liveStatus = root["live_status"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
        if (isLive || liveStatus == "is_live" || liveStatus == "is_upcoming") {
            throw IllegalStateException("This video is currently live")
        }

        val title = root["title"]?.jsonPrimitive?.contentOrNull ?: "Media"
        val uploader = root["uploader"]?.jsonPrimitive?.contentOrNull
            ?: root["channel"]?.jsonPrimitive?.contentOrNull
            ?: platform.displayName
        val duration = root["duration"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L
        val thumb = pickThumbnail(root)

        val formats = root["formats"] as? JsonArray ?: JsonArray(emptyList())
        val direct = if (!isYouTube && cookieFile == null) progressiveVideo(root) else null
        val entries = root["entries"] as? JsonArray
        val carousel = entries?.mapIndexedNotNull { index, entry ->
            val item = entry as? JsonObject ?: return@mapIndexedNotNull null
            val imageExt = item["ext"]?.jsonPrimitive?.contentOrNull
            val imageUrl = item["url"]?.jsonPrimitive?.contentOrNull
            val video = progressiveVideo(item)
            when {
                video != null -> CarouselItem(index, video, isVideo = true, thumbnailUrl = pickThumbnail(item) ?: thumb)
                imageExt in setOf("jpg", "jpeg", "png", "webp", "avif", "gif") &&
                    imageUrl != null && MediaUrlValidator.isSafeExternalUrl(imageUrl) ->
                    CarouselItem(index, imageUrl, isVideo = false, thumbnailUrl = pickThumbnail(item) ?: thumb)
                else -> null
            }
        }.orEmpty()
        if (entries != null && entries.size > 1 && carousel.size != entries.size) {
            error("Some items in this post are unavailable as downloadable files.")
        }

        val options = if (carousel.isNotEmpty()) {
            if (carousel.any { it.isVideo }) listOf(
                VideoFormatOption("best", "Original quality", "MP4", "Auto", "best")
            ) else emptyList()
        } else {
            buildVideoFormatOptions(formats, duration, platform).map { option ->
                if (direct != null) option.copy(techDetail = "MP4", directVideoUrl = direct, directVideoExt = "mp4")
                else option
            }
        }

        if (isYouTube && entries == null && formats.isNotEmpty()) {
            val retained = youtubeInfo.store(url, cookieFile != null, resp.out)
            Log.i("MediaExtractor", "YouTube preview metadata retained: $retained")
        }
        return MediaPreview(
            url = url,
            canonicalUrl = url,
            platform = platform,
            title = title,
            uploader = "$uploader • ${platform.displayName}",
            durationSeconds = duration,
            durationText = if (duration > 0 || entries == null) formatDuration(duration) else "${entries.size} items",
            thumbnailUrl = thumb,
            videoFormats = options,
            audioBitrates = if (carousel.isEmpty() || carousel.any { it.isVideo }) defaultAudioOptions(duration) else emptyList(),
            carouselItems = carousel,
            isAudioOnlyPlatform = audioOnlyHint || options.isEmpty(),
            usedLocalCookies = cookieFile != null,
            directBestAudioUrl = direct ?: carousel.firstOrNull { it.isVideo }?.url,
            directBestAudioExt = if (direct != null || carousel.any { it.isVideo }) "mp4" else null
        )
    }

    private fun hasQuickYouTubeFormats(info: JsonObject): Boolean {
        val formats = (info["formats"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val hasVideo = formats.any { format ->
            format["vcodec"]?.jsonPrimitive?.contentOrNull?.let { it != "none" } == true
        }
        val hasAudio = formats.any { format ->
            format["acodec"]?.jsonPrimitive?.contentOrNull?.let { it != "none" } == true
        }
        return hasVideo && hasAudio
    }

    private fun progressiveVideo(info: JsonObject): String? {
        fun isMuxedMp4(format: JsonObject): Boolean {
            val protocol = format["protocol"]?.jsonPrimitive?.contentOrNull
            val headers = format["http_headers"] as? JsonObject
            val needsHeaders = headers?.keys?.any {
                it.equals("Cookie", true) || it.equals("Authorization", true) ||
                    it.equals("Referer", true) || it.equals("Origin", true)
            } == true
            return !needsHeaders && protocol in setOf("https", "http") &&
                format["ext"]?.jsonPrimitive?.contentOrNull == "mp4" &&
                format["vcodec"]?.jsonPrimitive?.contentOrNull?.let { it != "none" } == true &&
                format["acodec"]?.jsonPrimitive?.contentOrNull?.let { it != "none" } == true
        }
        val selected = if (isMuxedMp4(info)) info else (info["formats"] as? JsonArray)
            ?.asReversed()?.filterIsInstance<JsonObject>()?.firstOrNull(::isMuxedMp4)
        return selected?.get("url")?.jsonPrimitive?.contentOrNull?.takeIf(MediaUrlValidator::isSafeExternalUrl)
    }

    private fun buildVideoFormatOptions(
        formats: JsonArray,
        durationSeconds: Long,
        platform: MediaPlatform
    ): List<VideoFormatOption> {
        if (platform != MediaPlatform.YOUTUBE && platform != MediaPlatform.YOUTUBE_MUSIC) {
            return listOf(
                VideoFormatOption(
                    resolution = "best",
                    label = "Original / Best HD",
                    techDetail = "FFmpeg Auto-Merge • MP4",
                    estimatedSizeText = estimateSizeText(durationSeconds, 3500),
                    formatSelector = "best[ext=mp4]/bestvideo+bestaudio/best",
                    badge = "BEST",
                    height = 1080
                )
            )
        }

        val availableTiers = formats.mapNotNull { el ->
            val f = el.jsonObject
            val vcodec = f["vcodec"]?.jsonPrimitive?.contentOrNull ?: "none"
            if (vcodec == "none") return@mapNotNull null
            val w = f["width"]?.jsonPrimitive?.intOrNull ?: 0
            val h = f["height"]?.jsonPrimitive?.intOrNull ?: 0
            val note = f["format_note"]?.jsonPrimitive?.contentOrNull
            VideoResolutionTier.classify(w, h, note)
        }.toSet()

        val targets = listOf(
            2160 to Triple("4K 2160p UHD", "60fps • H.265/VP9 + AAC", "UHD"),
            1440 to Triple("2K 1440p", "60fps • VP9 + Opus", "2K"),
            1080 to Triple("1080p Full HD", "60fps • H.264 + AAC", "FHD"),
            720 to Triple("720p HD", "H.264 + AAC", null),
            480 to Triple("480p", "Compact MP4", null),
            360 to Triple("360p", "Data Saver MP4", null)
        )

        val matched = targets.filter { (tier, _) ->
            tier in availableTiers
        }.map { (tier, meta) ->
            val sizeBytes = estimateHeightBytes(formats, tier, durationSeconds)

            val selector = VideoResolutionTier.formatSelector(tier)
            VideoFormatOption(
                resolution = "${tier}p",
                label = meta.first,
                techDetail = meta.second,
                estimatedSizeText = sizeBytes,
                formatSelector = selector,
                badge = meta.third,
                height = tier
            )
        }

        return matched.ifEmpty {
            listOf(
                VideoFormatOption("best", "Best available", "Automatic format", "Auto", "bestvideo+bestaudio/best")
            )
        }
    }

    private fun estimateHeightBytes(formats: JsonArray, targetHeight: Int, durationSeconds: Long): String {
        val bestVideo = formats
            .map { it.jsonObject }
            .filter {
                val w = it["width"]?.jsonPrimitive?.intOrNull ?: 0
                val h = it["height"]?.jsonPrimitive?.intOrNull ?: 0
                val note = it["format_note"]?.jsonPrimitive?.contentOrNull
                val v = it["vcodec"]?.jsonPrimitive?.contentOrNull ?: "none"
                v != "none" && VideoResolutionTier.classify(w, h, note) == targetHeight
            }
            .maxByOrNull { it["filesize"]?.jsonPrimitive?.longOrNull ?: it["filesize_approx"]?.jsonPrimitive?.longOrNull ?: 0L }

        val bestAudio = formats
            .map { it.jsonObject }
            .filter {
                val v = it["vcodec"]?.jsonPrimitive?.contentOrNull ?: "none"
                val a = it["acodec"]?.jsonPrimitive?.contentOrNull ?: "none"
                v == "none" && a != "none"
            }
            .maxByOrNull { it["abr"]?.jsonPrimitive?.doubleOrNull ?: 0.0 }

        val vBytes = bestVideo?.get("filesize")?.jsonPrimitive?.longOrNull
            ?: bestVideo?.get("filesize_approx")?.jsonPrimitive?.longOrNull
            ?: 0L
        val aBytes = bestAudio?.get("filesize")?.jsonPrimitive?.longOrNull
            ?: bestAudio?.get("filesize_approx")?.jsonPrimitive?.longOrNull
            ?: 0L

        if (vBytes > 0L) {
            return formatSize(vBytes + aBytes)
        }
        val kbps = when (targetHeight) {
            2160 -> 14000
            1440 -> 8000
            1080 -> 4000
            720 -> 2000
            480 -> 1000
            else -> 600
        }
        return estimateSizeText(durationSeconds, kbps)
    }

    private fun defaultVideoOptions(durationSeconds: Long): List<VideoFormatOption> = listOf(
        VideoFormatOption("2160p", "4K 2160p UHD", "Best up to 4K + AAC", estimateSizeText(durationSeconds, 14000), VideoResolutionTier.formatSelector(2160), "UHD", 2160),
        VideoFormatOption("1080p", "1080p Full HD", "Best up to 1080p + AAC", estimateSizeText(durationSeconds, 4000), VideoResolutionTier.formatSelector(1080), "FHD", 1080),
        VideoFormatOption("720p", "720p HD", "H.264 + AAC", estimateSizeText(durationSeconds, 2000), VideoResolutionTier.formatSelector(720), null, 720),
        VideoFormatOption("480p", "480p", "Compact MP4", estimateSizeText(durationSeconds, 1000), VideoResolutionTier.formatSelector(480), null, 480)
    )

    private fun handleExtractionError(
        rawError: String?,
        platform: MediaPlatform,
        targetUrl: String,
        usedSavedCookies: Boolean,
        isStoryOrHighlight: Boolean
    ): ExtractionOutcome {
        val notice = MediaRestrictionClassifier.classify(
            rawError = rawError,
            platform = platform,
            usedSavedCookies = usedSavedCookies,
            isStoryOrHighlight = isStoryOrHighlight
        )
        if (notice != null) {
            if (usedSavedCookies && (notice.type == RestrictionType.COOKIE_EXPIRED || notice.type == RestrictionType.BOT_CHECK)) {
                cookieVault.markSessionExpired(platform)
            }
            return if (notice.type.canRetryWithLogin) {
                ExtractionOutcome.AuthRequired(notice, targetUrl)
            } else {
                ExtractionOutcome.Blocked(notice)
            }
        }
        return ExtractionOutcome.Error(cleanErrorMessage(rawError))
    }

    private fun defaultAudioOptions(durationSeconds: Long): List<AudioBitrateOption> = listOf(
        AudioBitrateOption(320, "320kbps Studio", estimateSizeText(durationSeconds, 320)),
        AudioBitrateOption(192, "192kbps High", estimateSizeText(durationSeconds, 192)),
        AudioBitrateOption(128, "128kbps Standard", estimateSizeText(durationSeconds, 128))
    )

    private fun estimateSizeText(durationSeconds: Long, totalKbps: Int): String {
        if (durationSeconds <= 0L) return "Auto"
        val bytes = (durationSeconds * totalKbps * 1000L) / 8L
        return "~${formatSize(bytes)}"
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format("%.2f GB", mb / 1024.0)
        } else {
            String.format("%.1f MB", mb.coerceAtLeast(0.1))
        }
    }

    private fun pickThumbnail(obj: JsonObject): String? {
        obj["thumbnail"]?.jsonPrimitive?.contentOrNull?.let { if (it.startsWith("http")) return it }
        val thumbs = obj["thumbnails"]?.jsonArray ?: return null
        return thumbs.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
    }

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "LIVE / N/A"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    private val rateLimitMessage = "The media server is limiting requests. Try again later."

    private fun isRateLimited(message: String?): Boolean =
        message?.contains(Regex("HTTP(?: Error)? 429|too many requests", RegexOption.IGNORE_CASE)) == true

    private fun cleanErrorMessage(raw: String?): String {
        if (isRateLimited(raw)) return rateLimitMessage
        if (raw.isNullOrBlank()) return "Could not extract media from this link."
        return raw.lineSequence()
            .filter { it.contains("ERROR:", ignoreCase = true) || !it.startsWith("[") }
            .joinToString(" ")
            .replace("ERROR:", "", ignoreCase = true)
            .trim()
            .take(260)
            .ifEmpty { "Could not extract media from this link." }
    }
}
