package com.chandan.pulsetube.core.engine

import com.chandan.pulsetube.core.cookies.CookieVault
import com.chandan.pulsetube.core.error.MediaRestrictionClassifier
import com.chandan.pulsetube.core.model.AudioBitrateOption
import com.chandan.pulsetube.core.model.CarouselItem
import com.chandan.pulsetube.core.model.ExtractionOutcome
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.MediaPreview
import com.chandan.pulsetube.core.model.PlaylistEntry
import com.chandan.pulsetube.core.model.RestrictionNotice
import com.chandan.pulsetube.core.model.RestrictionType
import com.chandan.pulsetube.core.model.SearchResultItem
import com.chandan.pulsetube.core.model.VideoFormatOption
import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.chandan.pulsetube.core.url.ParsedMediaLink
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class MediaExtractor(
    private val cookieVault: CookieVault
) {
    private val json = Json { ignoreUnknownKeys = true }

    // 10-minute in-memory preview cache so clicking Audio / Video on recent items is instant (0 ms)
    private val previewCache = object : LinkedHashMap<String, Pair<Long, MediaPreview>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, MediaPreview>>?): Boolean {
            return size > 30
        }
    }

    @Synchronized
    private fun getCachedPreview(key: String): MediaPreview? {
        val entry = previewCache[key] ?: return null
        if (System.currentTimeMillis() - entry.first > 10L * 60L * 1000L) {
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
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 12
        })
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun searchMedia(query: String, platformFilter: MediaPlatform = MediaPlatform.YOUTUBE_MUSIC): Result<List<SearchResultItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanQuery = query.trim()
                require(cleanQuery.isNotEmpty()) { "Enter a song or video name to search." }

                // Fast pure-Kotlin NewPipe search (~0.4s, zero Python startup delay)
                val fastResults = runCatching {
                    FastYouTubeEngine.search(httpClient, cleanQuery, platformFilter)
                }.getOrNull()
                if (!fastResults.isNullOrEmpty()) {
                    return@runCatching fastResults
                }

                val searchExpr = if (platformFilter == MediaPlatform.YOUTUBE_MUSIC) {
                    "ytsearch8:$cleanQuery official audio"
                } else {
                    "ytsearch8:$cleanQuery"
                }

                val req = YoutubeDLRequest(searchExpr).apply {
                    addOption("--dump-single-json")
                    addOption("--flat-playlist")
                    addOption("--no-warnings")
                    addOption("--ignore-config")
                    addOption("--socket-timeout", "12")
                }

                val resp = YoutubeDL.getInstance().execute(req, "search_${System.currentTimeMillis()}", null)
                val root = json.parseToJsonElement(resp.out).jsonObject
                val entries = root["entries"]?.jsonArray ?: JsonArray(emptyList())

                entries.mapIndexedNotNull { _, el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Track $id"
                    val uploader = obj["uploader"]?.jsonPrimitive?.contentOrNull
                        ?: obj["channel"]?.jsonPrimitive?.contentOrNull
                        ?: platformFilter.displayName
                    val dur = obj["duration"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L
                    val thumb = pickThumbnail(obj) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                    val watchUrl = if (platformFilter == MediaPlatform.YOUTUBE_MUSIC) {
                        "https://music.youtube.com/watch?v=$id"
                    } else {
                        "https://www.youtube.com/watch?v=$id"
                    }
                    SearchResultItem(
                        id = id,
                        title = title,
                        subtitle = "$uploader • ${platformFilter.displayName}",
                        durationText = formatDuration(dur),
                        platformName = platformFilter.name,
                        url = watchUrl,
                        thumbnailUrl = thumb
                    )
                }
            }
        }

    suspend fun extractPreview(rawInput: String): ExtractionOutcome = withContext(Dispatchers.IO) {
        when (val parsed = MediaUrlValidator.parseLink(rawInput)) {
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
                getCachedPreview(parsed.canonicalUrl)?.let { return@withContext ExtractionOutcome.Success(it) }

                when (val fast = FastYouTubeEngine.extractPreview(httpClient, parsed.canonicalUrl, platform)) {
                    is FastYouTubeResult.Success -> {
                        putCachedPreview(parsed.canonicalUrl, fast.preview)
                        ExtractionOutcome.Success(fast.preview)
                    }
                    is FastYouTubeResult.LiveBlocked -> ExtractionOutcome.Blocked(fast.notice)
                    is FastYouTubeResult.FallbackToYtDlp -> {
                        extractWithAuthFallback(
                            url = parsed.canonicalUrl,
                            platform = platform,
                            isPlaylist = false,
                            isStoryOrHighlight = false
                        ).also { out ->
                            if (out is ExtractionOutcome.Success) putCachedPreview(parsed.canonicalUrl, out.preview)
                        }
                    }
                }
            }

            is ParsedMediaLink.YouTubePlaylist -> extractYouTubePlaylist(parsed.canonicalUrl)

            is ParsedMediaLink.TwitterStatus -> extractTwitter(parsed.username, parsed.statusId, parsed.canonicalUrl)

            is ParsedMediaLink.InstagramAudio -> extractWithAuthFallback(
                url = parsed.canonicalUrl,
                platform = MediaPlatform.INSTAGRAM,
                isPlaylist = false,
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
    }

    private fun extractYouTubePlaylist(canonicalUrl: String): ExtractionOutcome {
        return try {
            val req = YoutubeDLRequest(canonicalUrl).apply {
                addOption("--dump-single-json")
                addOption("--flat-playlist")
                addOption("--playlist-end", "35")
                addOption("--no-warnings")
                addOption("--ignore-config")
            }
            cookieVault.getCookieFile(MediaPlatform.YOUTUBE)?.let {
                req.addOption("--cookies", it.absolutePath)
            }
            val resp = YoutubeDL.getInstance().execute(req, "pl_${System.currentTimeMillis()}", null)
            val root = json.parseToJsonElement(resp.out).jsonObject
            val entries = root["entries"]?.jsonArray?.mapIndexedNotNull { index, item ->
                val obj = item.jsonObject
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
                return ExtractionOutcome.Error("Playlist appears empty or private.")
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
                    isPlaylist = true
                )
            )
        } catch (t: Throwable) {
            handleExtractionError(
                rawError = t.message,
                platform = MediaPlatform.YOUTUBE,
                targetUrl = canonicalUrl,
                usedSavedCookies = cookieVault.getCookieFile(MediaPlatform.YOUTUBE) != null,
                isStoryOrHighlight = false
            )
        }
    }

    private fun extractTwitter(username: String, statusId: String, canonicalUrl: String): ExtractionOutcome {
        // Strategy 1: Fast vxtwitter / fxtwitter public JSON endpoints (no cookies required)
        val fastPreview = tryFetchVxOrFxTwitter(username, statusId, canonicalUrl)
        if (fastPreview != null) {
            return ExtractionOutcome.Success(fastPreview)
        }

        // Strategy 2: yt-dlp anonymous -> retry with local X cookies if needed
        return extractWithAuthFallback(
            url = canonicalUrl,
            platform = MediaPlatform.TWITTER,
            isPlaylist = false,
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
                httpClient.newCall(req).execute().use { resp ->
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
                                        formatSelector = "best",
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
                                        formatSelector = "best",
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
            httpClient.newCall(req).execute().use { resp ->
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

    private fun extractInstagramMedia(
        category: String,
        identifier: String,
        canonicalUrl: String,
        isStoryOrHighlight: Boolean
    ): ExtractionOutcome {
        // For public Posts & Reels, try fast embed extraction first (~0.3s, no Python spawn);
        // Stories/Highlights or restricted reels seamlessly fall back to yt-dlp (+ cookies).
        if (!isStoryOrHighlight && category in setOf("p", "reel", "reels", "tv")) {
            val embedPreview = tryInstagramEmbed(identifier, canonicalUrl)
            if (embedPreview != null) {
                putCachedPreview(canonicalUrl, embedPreview)
                return ExtractionOutcome.Success(embedPreview)
            }
        }

        return extractWithAuthFallback(
            url = canonicalUrl,
            platform = MediaPlatform.INSTAGRAM,
            isPlaylist = false,
            isStoryOrHighlight = isStoryOrHighlight
        )
    }

    private fun tryInstagramEmbed(shortcode: String, canonicalUrl: String): MediaPreview? {
        return try {
            val embedUrl = "https://www.instagram.com/p/$shortcode/embed/captioned/"
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = resp.body?.string().orEmpty()
                val rawHtml = html
                // Parse mixed IG sidecar slides cleanly: find GraphVideo nodes vs GraphImage nodes, avoiding duplicating a video's cover thumbnail as a photo
                val items = mutableListOf<CarouselItem>()
                val videoCoverUrls = mutableSetOf<String>()

                val nodeRegex = Regex("\"__typename\":\"(GraphVideo|GraphImage)\"[\\s\\S]{0,2000}?\"display_url\":\"(https:[^\"]+)\"(?:[\\s\\S]{0,1200}?\"video_url\":\"(https:[^\"]+)\")?")
                nodeRegex.findAll(rawHtml).forEach { match ->
                    val type = match.groupValues[1]
                    val dispUrl = match.groupValues[2].replace("\\u0026", "&").replace("\\/", "/")
                    val vidUrl = match.groupValues.getOrNull(3).orEmpty().replace("\\u0026", "&").replace("\\/", "/")
                    if (type == "GraphVideo" && vidUrl.isNotBlank() && MediaUrlValidator.isSafeExternalUrl(vidUrl)) {
                        videoCoverUrls += dispUrl
                        val thumb = dispUrl.takeIf { MediaUrlValidator.isSafeExternalUrl(it) }
                        if (items.none { it.url == vidUrl }) {
                            items += CarouselItem(items.size, vidUrl, isVideo = true, thumbnailUrl = thumb)
                        }
                    } else if (type == "GraphImage" && MediaUrlValidator.isSafeExternalUrl(dispUrl)) {
                        if (dispUrl !in videoCoverUrls && items.none { it.url == dispUrl }) {
                            items += CarouselItem(items.size, dispUrl, isVideo = false, thumbnailUrl = dispUrl)
                        }
                    }
                }

                // Fallback regex scan if IG changed typename layout, still merging videos + standalone photos
                if (items.isEmpty()) {
                    val videoMatches = Regex("\"video_url\":\"(https:[^\"]+)\"").findAll(rawHtml)
                        .map { it.groupValues[1].replace("\\u0026", "&").replace("\\/", "/") }
                        .distinct()
                        .toList()
                    val imgMatches = Regex("\"display_url\":\"(https:[^\"]+)\"").findAll(rawHtml)
                        .map { it.groupValues[1].replace("\\u0026", "&").replace("\\/", "/") }
                        .distinct()
                        .toList()

                    videoMatches.forEach { vUrl ->
                        if (MediaUrlValidator.isSafeExternalUrl(vUrl)) {
                            items += CarouselItem(items.size, vUrl, isVideo = true, thumbnailUrl = imgMatches.firstOrNull())
                        }
                    }
                    // If single video + matching cover, don't duplicate thumbnail; only include extra distinct photos when multiple photos exist or no videos exist
                    if (videoMatches.isEmpty()) {
                        imgMatches.forEach { iUrl ->
                            if (MediaUrlValidator.isSafeExternalUrl(iUrl)) {
                                items += CarouselItem(items.size, iUrl, isVideo = false, thumbnailUrl = iUrl)
                            }
                        }
                    } else if (imgMatches.size > videoMatches.size) {
                        imgMatches.drop(videoMatches.size).forEach { iUrl ->
                            if (MediaUrlValidator.isSafeExternalUrl(iUrl)) {
                                items += CarouselItem(items.size, iUrl, isVideo = false, thumbnailUrl = iUrl)
                            }
                        }
                    }
                }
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
                            formatSelector = "best",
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
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Core Try-Anonymous-First -> Auto-Retry-With-Local-Cookies -> AuthRequired Prompt flow.
     */
    private fun extractWithAuthFallback(
        url: String,
        platform: MediaPlatform,
        isPlaylist: Boolean,
        isStoryOrHighlight: Boolean,
        audioOnlyHint: Boolean = false
    ): ExtractionOutcome {
        val savedCookieFile = cookieVault.getCookieFile(platform)

        // Attempt 1: If IG Story/Highlight and we already have cookies, use them straightaway; otherwise try anonymous first!
        val firstPassUsesCookies = isStoryOrHighlight && savedCookieFile != null
        val firstAttempt = runCatching {
            fetchYtDlpPreview(url, platform, if (firstPassUsesCookies) savedCookieFile else null, audioOnlyHint)
        }

        if (firstAttempt.isSuccess) {
            return ExtractionOutcome.Success(firstAttempt.getOrThrow())
        }

        val firstErr = firstAttempt.exceptionOrNull()?.message
        val firstNotice = MediaRestrictionClassifier.classify(
            rawError = firstErr,
            platform = platform,
            usedSavedCookies = firstPassUsesCookies,
            isStoryOrHighlight = isStoryOrHighlight
        )

        // Never retry Live streams or DRM with cookies
        if (firstNotice != null && !firstNotice.type.canRetryWithLogin) {
            return ExtractionOutcome.Blocked(firstNotice)
        }

        // Attempt 2: Anonymous failed on an auth-gated resource, and user has saved cookies locally -> auto-retry!
        if (!firstPassUsesCookies && savedCookieFile != null) {
            val secondAttempt = runCatching {
                fetchYtDlpPreview(url, platform, savedCookieFile, audioOnlyHint)
            }
            if (secondAttempt.isSuccess) {
                return ExtractionOutcome.Success(secondAttempt.getOrThrow())
            }
            val secondErr = secondAttempt.exceptionOrNull()?.message
            val secondNotice = MediaRestrictionClassifier.classify(
                rawError = secondErr,
                platform = platform,
                usedSavedCookies = true,
                isStoryOrHighlight = isStoryOrHighlight
            )
            if (secondNotice != null) {
                if (secondNotice.type == RestrictionType.COOKIE_EXPIRED || secondNotice.type == RestrictionType.BOT_CHECK) {
                    cookieVault.markSessionExpired(platform)
                    return ExtractionOutcome.AuthRequired(secondNotice, url)
                }
                return if (secondNotice.type.canRetryWithLogin) {
                    ExtractionOutcome.AuthRequired(secondNotice, url)
                } else {
                    ExtractionOutcome.Blocked(secondNotice)
                }
            }
            return ExtractionOutcome.Error(cleanErrorMessage(secondErr))
        }

        // No saved cookies yet -> prompt user cleanly if login can unlock this
        if (firstNotice != null) {
            return if (firstNotice.type.canRetryWithLogin) {
                ExtractionOutcome.AuthRequired(firstNotice, url)
            } else {
                ExtractionOutcome.Blocked(firstNotice)
            }
        }

        if (isStoryOrHighlight) {
            return ExtractionOutcome.AuthRequired(
                RestrictionNotice(
                    type = RestrictionType.STORY_OR_HIGHLIGHT_LOGIN,
                    title = "Instagram Sign-In Needed",
                    message = "Instagram requires a signed-in account to fetch Stories and Highlights. Sign in inside PulseTube (stored strictly on your phone).",
                    platform = MediaPlatform.INSTAGRAM
                ),
                url
            )
        }

        return ExtractionOutcome.Error(cleanErrorMessage(firstErr))
    }

    private fun fetchYtDlpPreview(
        url: String,
        platform: MediaPlatform,
        cookieFile: File?,
        audioOnlyHint: Boolean
    ): MediaPreview {
        val req = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--socket-timeout", "15")
            if (cookieFile != null && cookieFile.exists()) {
                addOption("--cookies", cookieFile.absolutePath)
            }
        }

        val resp = YoutubeDL.getInstance().execute(req, "probe_${System.currentTimeMillis()}", null)
        val root = json.parseToJsonElement(resp.out).jsonObject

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

        // Handle multi-item IG / X entries from yt-dlp
        val entries = root["entries"]?.jsonArray
        if (entries != null && entries.isNotEmpty()) {
            val carousel = entries.mapIndexedNotNull { idx, elem ->
                val itemObj = elem.jsonObject
                val directUrl = itemObj["url"]?.jsonPrimitive?.contentOrNull
                val itemThumb = pickThumbnail(itemObj) ?: thumb
                if (directUrl != null && MediaUrlValidator.isSafeExternalUrl(directUrl)) {
                    val vcodec = itemObj["vcodec"]?.jsonPrimitive?.contentOrNull ?: "none"
                    CarouselItem(idx, directUrl, isVideo = vcodec != "none", thumbnailUrl = itemThumb)
                } else null
            }
            return MediaPreview(
                url = url,
                canonicalUrl = url,
                platform = platform,
                title = title,
                uploader = "$uploader • ${platform.displayName}",
                durationSeconds = duration,
                durationText = if (duration > 0) formatDuration(duration) else "${entries.size} items",
                thumbnailUrl = thumb,
                videoFormats = listOf(
                    VideoFormatOption("best", "Best Quality MP4", "FFmpeg Auto-Merge", "Auto", "bestvideo+bestaudio/best", "HD", 1080)
                ),
                audioBitrates = defaultAudioOptions(duration),
                carouselItems = carousel,
                isAudioOnlyPlatform = audioOnlyHint,
                usedLocalCookies = cookieFile != null
            )
        }

        val formats = root["formats"]?.jsonArray ?: JsonArray(emptyList())
        val videoOptions = buildVideoFormatOptions(formats, duration, platform)
        val audioOptions = defaultAudioOptions(duration)

        return MediaPreview(
            url = url,
            canonicalUrl = url,
            platform = platform,
            title = title,
            uploader = "$uploader • ${platform.displayName}",
            durationSeconds = duration,
            durationText = formatDuration(duration),
            thumbnailUrl = thumb,
            videoFormats = videoOptions,
            audioBitrates = audioOptions,
            isAudioOnlyPlatform = audioOnlyHint || videoOptions.isEmpty(),
            usedLocalCookies = cookieFile != null
        )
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
                    formatSelector = "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best",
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
            availableTiers.isEmpty() || tier in availableTiers || availableTiers.any { it >= tier }
        }.map { (tier, meta) ->
            val sizeBytes = estimateHeightBytes(formats, tier, durationSeconds)
            val dimCap = VideoResolutionTier.maxDimForTier(tier)
            val selector = "bestvideo[width<=$dimCap][height<=$dimCap][ext=mp4]+bestaudio[ext=m4a]/bestvideo[width<=$dimCap][height<=$dimCap]+bestaudio/best[height<=$tier]/best"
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
                VideoFormatOption("720p", "720p HD", "MP4 Auto", "Auto", "bestvideo[height<=720]+bestaudio/best", null, 720)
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
        VideoFormatOption("2160p", "4K 2160p UHD", "Best up to 4K + AAC", estimateSizeText(durationSeconds, 14000), "bestvideo[height<=2160]+bestaudio/best[height<=2160]/best", "UHD", 2160),
        VideoFormatOption("1080p", "1080p Full HD", "Best up to 1080p + AAC", estimateSizeText(durationSeconds, 4000), "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best", "FHD", 1080),
        VideoFormatOption("720p", "720p HD", "H.264 + AAC", estimateSizeText(durationSeconds, 2000), "bestvideo[height<=720]+bestaudio/best[height<=720]/best", null, 720),
        VideoFormatOption("480p", "480p", "Compact MP4", estimateSizeText(durationSeconds, 1000), "bestvideo[height<=480]+bestaudio/best[height<=480]/best", null, 480)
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

    private fun cleanErrorMessage(raw: String?): String {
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
