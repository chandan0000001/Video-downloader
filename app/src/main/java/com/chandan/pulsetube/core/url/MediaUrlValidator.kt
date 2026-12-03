package com.chandan.pulsetube.core.url

import com.chandan.pulsetube.core.model.MediaPlatform
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed class ParsedMediaLink {
    data class YouTubeVideo(val videoId: String, val canonicalUrl: String, val isMusic: Boolean) : ParsedMediaLink()
    data class YouTubePlaylist(val listId: String, val canonicalUrl: String) : ParsedMediaLink()
    data class InstagramMedia(val category: String, val identifier: String, val canonicalUrl: String) : ParsedMediaLink()
    data class InstagramProfile(val username: String, val canonicalUrl: String) : ParsedMediaLink()
    data class InstagramAudio(val audioId: String, val canonicalUrl: String) : ParsedMediaLink()
    data class InstagramLive(val url: String) : ParsedMediaLink()
    data class TwitterStatus(val username: String, val statusId: String, val canonicalUrl: String) : ParsedMediaLink()
    data class Unsupported(val reason: String) : ParsedMediaLink()
}

object MediaUrlValidator {

    private val YOUTUBE_DOMAINS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com"
    )
    private val TWITTER_DOMAINS = setOf(
        "twitter.com", "www.twitter.com", "mobile.twitter.com", "x.com", "www.x.com", "vxtwitter.com", "fxtwitter.com"
    )
    private val INSTAGRAM_DOMAINS = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am"
    )

    private val LOCAL_HOSTNAMES = setOf(
        "localhost", "0.0.0.0", "127.0.0.1", "::1", "169.254.169.254", "169.254.170.2", "100.100.100.200"
    )

    private val YT_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    private val PLAYLIST_ID_REGEX = Regex("^[a-zA-Z0-9_-]{8,64}$")
    private val TWITTER_STATUS_REGEX = Regex("^/([a-zA-Z0-9_]{1,30})/status/([0-9]+)/?$")
    private val TWITTER_WEB_STATUS_REGEX = Regex("^/i/web/status/([0-9]+)/?$")
    private val IG_MEDIA_REGEX = Regex("^/(p|reel|reels|tv|share)/([a-zA-Z0-9_-]+)/?$")
    private val IG_USER_POST_REGEX = Regex("^/[a-zA-Z0-9_.]+/(p|reel|reels)/([a-zA-Z0-9_-]+)/?$")
    private val IG_STORY_REGEX = Regex("^/stories/([a-zA-Z0-9_.]+)/([0-9]+)/?$")
    private val IG_STORY_USER_REGEX = Regex("^/stories/([a-zA-Z0-9_.]+)/?$")
    private val IG_HIGHLIGHT_REGEX = Regex("^/stories/highlights/([0-9]+)/?$")
    private val IG_HIGHLIGHT_S_REGEX = Regex("^/s/([a-zA-Z0-9_=-]+)/?$")
    private val IG_LIVE_REGEX = Regex("^/([a-zA-Z0-9_.]+)/live/?$|^/live/([0-9]+)/?$")
    private val IG_AUDIO_REGEX = Regex("^/(?:reels?/)?(?:audio|music)/([0-9]+)/?$")
    private val IG_PROFILE_REGEX = Regex("^/([a-zA-Z0-9_.]{1,30})/?$")
    private val IG_RESERVED_PATHS = setOf(
        "explore", "accounts", "direct", "reels", "reel", "p", "tv", "stories",
        "audio", "music", "live", "s", "share", "about", "developer", "legal", "privacy"
    )

    fun extractFirstUrl(text: String): String? {
        val trimmed = text.trim()
        val match = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE).find(trimmed)
        return match?.value?.trimEnd('.', ',', ')', ']')
    }

    fun looksLikeUrl(text: String): Boolean {
        val trimmed = text.trim().lowercase()
        if (trimmed.contains(" ")) return false
        return trimmed.startsWith("http://") ||
            trimmed.startsWith("https://") ||
            YOUTUBE_DOMAINS.any { trimmed.contains(it) } ||
            INSTAGRAM_DOMAINS.any { trimmed.contains(it) } ||
            TWITTER_DOMAINS.any { trimmed.contains(it) }
    }

    fun isSafeExternalUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val rawAuthority = uri.rawAuthority ?: return false
            if (rawAuthority.contains("@") || rawAuthority.contains("\\") || uri.userInfo != null) {
                return false
            }
            val host = uri.host?.substringBefore("%")?.lowercase() ?: return false
            if (host in LOCAL_HOSTNAMES || host.endsWith(".local") || host.endsWith(".internal")) {
                return false
            }
            if (isPrivateOrReservedIpv4Literal(host) || host.startsWith("[") || host.contains(":")) {
                return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isPrivateOrReservedIpv4Literal(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            a >= 224
    }

    fun parseLink(rawInput: String): ParsedMediaLink {
        val candidate = extractFirstUrl(rawInput) ?: rawInput.trim().let {
            if (looksLikeUrl(it) && !it.startsWith("http", ignoreCase = true)) "https://$it" else it
        }
        if (!isSafeExternalUrl(candidate)) {
            return ParsedMediaLink.Unsupported("Unsupported or unsafe URL. Paste a YouTube, Instagram, or X link.")
        }

        val uri = try {
            URI(candidate)
        } catch (_: Exception) {
            return ParsedMediaLink.Unsupported("Could not parse link format.")
        }

        val host = uri.host?.lowercase() ?: return ParsedMediaLink.Unsupported("Missing host.")
        val path = (uri.path ?: "/").trimEnd('/').ifEmpty { "/" }
        val query = parseQueryParams(uri.rawQuery)

        if (host in YOUTUBE_DOMAINS) {
            return parseYouTube(host, path, query)
        }

        if (host in INSTAGRAM_DOMAINS) {
            return parseInstagram(path, candidate)
        }

        if (host in TWITTER_DOMAINS) {
            return parseTwitter(path)
        }

        return ParsedMediaLink.Unsupported("Only YouTube, YouTube Music, Instagram, and X (Twitter) links are supported.")
    }

    private fun parseYouTube(host: String, path: String, query: Map<String, String>): ParsedMediaLink {
        val isMusic = host == "music.youtube.com"
        if (host == "youtu.be") {
            val id = path.trim('/').split("/").firstOrNull() ?: ""
            if (YT_ID_REGEX.matches(id)) {
                return ParsedMediaLink.YouTubeVideo(id, "https://www.youtube.com/watch?v=$id", false)
            }
        }

        val vParam = query["v"]
        if (vParam != null && YT_ID_REGEX.matches(vParam)) {
            val canonical = if (isMusic) {
                "https://music.youtube.com/watch?v=$vParam"
            } else {
                "https://www.youtube.com/watch?v=$vParam"
            }
            return ParsedMediaLink.YouTubeVideo(vParam, canonical, isMusic)
        }

        val segments = path.trim('/').split("/").filter { it.isNotEmpty() }
        if (segments.size >= 2 && segments[0] in setOf("shorts", "v", "embed", "track", "live")) {
            val id = segments[1]
            if (YT_ID_REGEX.matches(id)) {
                val canonical = if (isMusic) {
                    "https://music.youtube.com/watch?v=$id"
                } else {
                    "https://www.youtube.com/watch?v=$id"
                }
                return ParsedMediaLink.YouTubeVideo(id, canonical, isMusic)
            }
        }

        val listId = query["list"]
        if (listId != null && PLAYLIST_ID_REGEX.matches(listId) && (path == "/playlist" || path == "/watch")) {
            return ParsedMediaLink.YouTubePlaylist(listId, "https://www.youtube.com/playlist?list=$listId")
        }

        return ParsedMediaLink.Unsupported("Could not find a valid YouTube video or playlist ID.")
    }

    private fun parseInstagram(path: String, rawUrl: String): ParsedMediaLink {
        if (IG_LIVE_REGEX.matches(path)) {
            return ParsedMediaLink.InstagramLive(rawUrl)
        }
        IG_AUDIO_REGEX.find(path)?.let {
            val id = it.groupValues[1]
            return ParsedMediaLink.InstagramAudio(id, "https://www.instagram.com/reels/audio/$id/")
        }
        IG_HIGHLIGHT_REGEX.find(path)?.let {
            val id = it.groupValues[1]
            return ParsedMediaLink.InstagramMedia("highlight", id, "https://www.instagram.com/stories/highlights/$id/")
        }
        IG_HIGHLIGHT_S_REGEX.find(path)?.let {
            val id = it.groupValues[1]
            return ParsedMediaLink.InstagramMedia("highlight", id, "https://www.instagram.com/s/$id/")
        }
        IG_STORY_REGEX.find(path)?.let {
            val user = it.groupValues[1]
            val storyId = it.groupValues[2]
            return ParsedMediaLink.InstagramMedia("story", "$user/$storyId", "https://www.instagram.com/stories/$user/$storyId/")
        }
        IG_STORY_USER_REGEX.find(path)?.let {
            val user = it.groupValues[1]
            if (user.lowercase() != "highlights") {
                return ParsedMediaLink.InstagramMedia("story", user, "https://www.instagram.com/stories/$user/")
            }
        }
        IG_MEDIA_REGEX.find(path)?.let {
            val cat = if (it.groupValues[1] == "reels") "reel" else it.groupValues[1]
            val code = it.groupValues[2]
            return ParsedMediaLink.InstagramMedia(cat, code, "https://www.instagram.com/$cat/$code/")
        }
        IG_USER_POST_REGEX.find(path)?.let {
            val cat = if (it.groupValues[1] == "reels") "reel" else it.groupValues[1]
            val code = it.groupValues[2]
            return ParsedMediaLink.InstagramMedia(cat, code, "https://www.instagram.com/$cat/$code/")
        }
        IG_PROFILE_REGEX.find(path)?.let {
            val username = it.groupValues[1]
            if (username.lowercase() !in IG_RESERVED_PATHS) {
                return ParsedMediaLink.InstagramProfile(username, "https://www.instagram.com/$username/")
            }
        }
        return ParsedMediaLink.Unsupported("Unrecognized Instagram link. Try a Post, Reel, Story, Highlight, or Audio URL.")
    }

    private fun parseTwitter(path: String): ParsedMediaLink {
        TWITTER_WEB_STATUS_REGEX.find(path)?.let {
            val id = it.groupValues[1]
            return ParsedMediaLink.TwitterStatus("i", id, "https://x.com/i/web/status/$id")
        }
        TWITTER_STATUS_REGEX.find(path)?.let {
            val user = it.groupValues[1]
            val id = it.groupValues[2]
            return ParsedMediaLink.TwitterStatus(user, id, "https://x.com/$user/status/$id")
        }
        return ParsedMediaLink.Unsupported("Could not find a valid X (Twitter) post status ID.")
    }

    fun inferPlatform(url: String): MediaPlatform {
        return when (parseLink(url)) {
            is ParsedMediaLink.YouTubeVideo -> {
                if (url.contains("music.youtube.com", ignoreCase = true)) MediaPlatform.YOUTUBE_MUSIC else MediaPlatform.YOUTUBE
            }
            is ParsedMediaLink.YouTubePlaylist -> MediaPlatform.YOUTUBE
            is ParsedMediaLink.InstagramMedia,
            is ParsedMediaLink.InstagramProfile,
            is ParsedMediaLink.InstagramAudio,
            is ParsedMediaLink.InstagramLive -> MediaPlatform.INSTAGRAM
            is ParsedMediaLink.TwitterStatus -> MediaPlatform.TWITTER
            is ParsedMediaLink.Unsupported -> MediaPlatform.YOUTUBE
        }
    }

    fun sanitizeFilename(name: String, maxLength: Int = 90): String {
        val cleaned = name
            .replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_")
            .replace("..", "_")
            .trim(' ', '.', '_', '-')
            .ifEmpty { "pulsetube_media" }
        return if (cleaned.length > maxLength) cleaned.take(maxLength).trimEnd(' ', '.', '_', '-') else cleaned
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                out[key] = value
            }
        }
        return out
    }
}
