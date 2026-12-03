package com.chandan.pulsetube.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class MediaPlatform(val displayName: String, val domainHint: String) {
    YOUTUBE("YouTube", "youtube.com"),
    YOUTUBE_MUSIC("YT Music", "music.youtube.com"),
    INSTAGRAM("Instagram", "instagram.com"),
    TWITTER("X", "x.com");
}

enum class MediaMode {
    VIDEO,
    AUDIO
}

enum class AudioCodecFormat(val label: String, val ext: String, val ytDlpFormat: String) {
    MP3("MP3", "mp3", "mp3"),
    M4A("M4A", "m4a", "m4a"),
    WAV("WAV", "wav", "wav")
}

enum class DownloadStage(val label: String, val isTerminal: Boolean = false) {
    QUEUED("Queued...", false),
    DOWNLOADING("Downloading video...", false),
    DOWNLOADING_AUDIO("Downloading audio...", false),
    MERGING_FFMPEG("Merging with FFmpeg...", false),
    SAVING("Saving to device...", false),
    PAUSED("Paused", false),
    COMPLETED("Saved", true),
    FAILED("Failed", true),
    CANCELLED("Cancelled", true)
}

enum class RestrictionType(val canRetryWithLogin: Boolean) {
    LIVE_STREAM(false),
    MEMBERS_ONLY(true),
    PRIVATE_OR_PROTECTED(true),
    AGE_RESTRICTED(true),
    BOT_CHECK(true),
    COOKIE_EXPIRED(true),
    STORY_OR_HIGHLIGHT_LOGIN(true),
    DRM_OR_PAID(false),
    UNAVAILABLE_OR_COPYRIGHT(false),
    UNKNOWN(false)
}

data class RestrictionNotice(
    val type: RestrictionType,
    val title: String,
    val message: String,
    val platform: MediaPlatform,
    val usedSavedCookies: Boolean = false
)

data class VideoFormatOption(
    val resolution: String,
    val label: String,
    val techDetail: String,
    val estimatedSizeText: String,
    val formatSelector: String,
    val badge: String? = null,
    val height: Int = 720,
    val directVideoUrl: String? = null,
    val directVideoExt: String? = null,
    val directAudioUrl: String? = null,
    val directAudioExt: String? = null
)

data class AudioBitrateOption(
    val bitrateKbps: Int,
    val label: String,
    val estimatedSizeText: String
)

data class CarouselItem(
    val index: Int,
    val url: String,
    val isVideo: Boolean,
    val thumbnailUrl: String? = null
)

data class PlaylistEntry(
    val index: Int,
    val videoId: String,
    val title: String,
    val durationText: String,
    val uploader: String,
    val url: String,
    val thumbnailUrl: String?
)

data class MediaPreview(
    val url: String,
    val canonicalUrl: String,
    val platform: MediaPlatform,
    val title: String,
    val uploader: String,
    val durationSeconds: Long,
    val durationText: String,
    val thumbnailUrl: String?,
    val videoFormats: List<VideoFormatOption> = emptyList(),
    val audioBitrates: List<AudioBitrateOption> = emptyList(),
    val carouselItems: List<CarouselItem> = emptyList(),
    val playlistEntries: List<PlaylistEntry> = emptyList(),
    val isPlaylist: Boolean = false,
    val isAudioOnlyPlatform: Boolean = false,
    val usedLocalCookies: Boolean = false,
    val directBestAudioUrl: String? = null,
    val directBestAudioExt: String? = null
)

@Serializable
data class SearchResultItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val durationText: String,
    val platformName: String,
    val url: String,
    val thumbnailUrl: String? = null
)

@Serializable
data class SavedMediaItem(
    val uri: String,
    val mimeType: String,
    val label: String,
    val isVideo: Boolean
)

private val recordJson = Json { ignoreUnknownKeys = true }

@Serializable
data class DownloadRecord(
    val id: String,
    val url: String,
    val title: String,
    val uploader: String,
    val platformName: String,
    val mediaMode: String,
    val formatLabel: String,
    val qualityTag: String,
    val thumbnailUrl: String? = null,
    val stageName: String,
    val progressPercent: Float = 0f,
    val speedText: String = "",
    val etaSeconds: Long = 0L,
    val fileSizeText: String = "",
    val savedFolderLabel: String = "Movies/PulseTube",
    val savedUriString: String? = null,
    val localTempPath: String? = null,
    val errorMessage: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val savedMediaJson: String? = null
) {
    val stage: DownloadStage
        get() = runCatching { DownloadStage.valueOf(stageName) }.getOrDefault(DownloadStage.QUEUED)

    val platform: MediaPlatform
        get() = runCatching { MediaPlatform.valueOf(platformName) }.getOrDefault(MediaPlatform.YOUTUBE)

    val savedItems: List<SavedMediaItem>
        get() {
            val rawJson = savedMediaJson
            val parsed = if (!rawJson.isNullOrBlank()) {
                runCatching { recordJson.decodeFromString<List<SavedMediaItem>>(rawJson) }.getOrNull()
            } else null
            if (!parsed.isNullOrEmpty()) return parsed
            val fallbackUri = savedUriString ?: return emptyList()
            val isImg = formatLabel.equals("Photo", true) || formatLabel.equals("Album", true)
            val isAudio = formatLabel.uppercase() in setOf("MP3", "M4A", "WAV")
            val mime = when {
                formatLabel.equals("MP3", true) -> "audio/mpeg"
                formatLabel.equals("M4A", true) -> "audio/mp4"
                formatLabel.equals("WAV", true) -> "audio/wav"
                isImg -> "image/*"
                else -> "video/*"
            }
            return listOf(SavedMediaItem(uri = fallbackUri, mimeType = mime, label = title, isVideo = !isImg && !isAudio))
        }
}

data class CookieAccountStatus(
    val platform: MediaPlatform,
    val isConnected: Boolean,
    val accountLabel: String,
    val isExpired: Boolean = false,
    val updatedAtMillis: Long = 0L
)

data class AppSettings(
    val downloadSubfolder: String = "PulseTube",
    val maxConcurrentDownloads: Int = 3,
    val wifiOnly: Boolean = false,
    val autoEmbedThumbnails: Boolean = true
)

sealed class ExtractionOutcome {
    data class Success(val preview: MediaPreview) : ExtractionOutcome()
    data class AuthRequired(
        val notice: RestrictionNotice,
        val targetUrl: String
    ) : ExtractionOutcome()
    data class Blocked(val notice: RestrictionNotice) : ExtractionOutcome()
    data class Error(val message: String) : ExtractionOutcome()
}

data class PendingDownloadRequest(
    val preview: MediaPreview,
    val mode: MediaMode,
    val selectedVideoFormat: VideoFormatOption?,
    val selectedAudioCodec: AudioCodecFormat,
    val selectedAudioBitrate: Int,
    val embedCoverArt: Boolean,
    val selectedPlaylistIndices: Set<Int> = emptySet(),
    val selectedCarouselIndices: Set<Int> = emptySet()
)
