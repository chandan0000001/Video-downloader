package com.chandan.pulsetube.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chandan.pulsetube.PulseTubeApp
import com.chandan.pulsetube.core.model.AppSettings
import com.chandan.pulsetube.core.model.AudioCodecFormat
import com.chandan.pulsetube.core.model.CookieAccountStatus
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.ExtractionOutcome
import com.chandan.pulsetube.core.model.MediaMode
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.MediaPreview
import com.chandan.pulsetube.core.model.PendingDownloadRequest
import com.chandan.pulsetube.core.model.RestrictionNotice
import com.chandan.pulsetube.core.model.SearchResultItem
import com.chandan.pulsetube.core.model.VideoFormatOption
import com.chandan.pulsetube.core.storage.MediaStoreSaver
import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MainTab {
    HOME,
    DOWNLOADS,
    SETTINGS
}

data class PulseUiState(
    val selectedTab: MainTab = MainTab.HOME,
    val queryInput: String = "",
    val selectedSearchPlatform: MediaPlatform = MediaPlatform.YOUTUBE_MUSIC,
    val isBusyExtracting: Boolean = false,
    val busyStatusText: String = "",
    val searchResults: List<SearchResultItem> = emptyList(),
    val activePreview: MediaPreview? = null,
    val preferredSheetMode: MediaMode = MediaMode.VIDEO,
    val authPromptNotice: RestrictionNotice? = null,
    val pendingRetryUrl: String? = null,
    val blockedNotice: RestrictionNotice? = null,
    val webViewLoginPlatform: MediaPlatform? = null,
    val isUpdatingYtDlp: Boolean = false,
    val bannerMessage: String? = null
)

class PulseTubeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PulseTubeApp

    val downloads: StateFlow<List<DownloadRecord>> = app.database.downloads
    val recentSearches: StateFlow<List<SearchResultItem>> = app.database.recentSearches
    val cookieStatuses: StateFlow<Map<MediaPlatform, CookieAccountStatus>> = app.cookieVault.statuses
    val settings: StateFlow<AppSettings> = app.settingsStore.settings

    private val _uiState = MutableStateFlow(PulseUiState())
    val uiState: StateFlow<PulseUiState> = _uiState.asStateFlow()

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun updateQueryInput(value: String) {
        _uiState.update { it.copy(queryInput = value) }
    }

    fun selectSearchPlatform(platform: MediaPlatform) {
        _uiState.update { it.copy(selectedSearchPlatform = platform) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun dismissBlockedNotice() {
        _uiState.update { it.copy(blockedNotice = null) }
    }

    fun dismissAuthPrompt() {
        _uiState.update { it.copy(authPromptNotice = null, pendingRetryUrl = null) }
    }

    fun dismissPreviewSheet() {
        _uiState.update { it.copy(activePreview = null) }
    }

    fun handleIncomingSharedText(sharedText: String) {
        val url = MediaUrlValidator.extractFirstUrl(sharedText) ?: sharedText.trim()
        if (url.isBlank()) return
        _uiState.update { it.copy(queryInput = url, selectedTab = MainTab.HOME) }
        submitInputOrUrl(url, preferredMode = MediaMode.VIDEO)
    }

    fun onQuickResultSelected(item: SearchResultItem, mode: MediaMode) {
        app.database.saveRecentSearch(item)
        submitInputOrUrl(item.url, preferredMode = mode)
    }

    fun submitCurrentInput() {
        val raw = _uiState.value.queryInput.trim()
        if (raw.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "Paste a YouTube, Instagram, or X link — or type a song name to search.") }
            return
        }
        submitInputOrUrl(raw, preferredMode = MediaMode.VIDEO)
    }

    fun submitInputOrUrl(rawInput: String, preferredMode: MediaMode = MediaMode.VIDEO) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        if (MediaUrlValidator.looksLikeUrl(trimmed) || MediaUrlValidator.extractFirstUrl(trimmed) != null) {
            extractLink(trimmed, preferredMode)
        } else {
            runSearch(trimmed)
        }
    }

    private suspend fun awaitEngineReady(): Boolean {
        var waited = 0L
        while (!app.isEngineReady && waited < 15_000L) {
            delay(200L)
            waited += 200L
        }
        return app.isEngineReady
    }

    private fun runSearch(query: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusyExtracting = true,
                    busyStatusText = "Searching on-device...",
                    bannerMessage = null
                )
            }
            if (!awaitEngineReady()) {
                _uiState.update {
                    it.copy(isBusyExtracting = false, bannerMessage = "On-device media engine is still warming up. Please try again.")
                }
                return@launch
            }
            val filter = _uiState.value.selectedSearchPlatform
            val targetPlatform = if (filter == MediaPlatform.YOUTUBE) MediaPlatform.YOUTUBE else MediaPlatform.YOUTUBE_MUSIC
            val res = app.mediaExtractor.searchMedia(query, targetPlatform)
            res.onSuccess { items ->
                _uiState.update {
                    it.copy(
                        isBusyExtracting = false,
                        busyStatusText = "",
                        searchResults = items,
                        bannerMessage = if (items.isEmpty()) "No matching results found." else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusyExtracting = false,
                        busyStatusText = "",
                        bannerMessage = err.message ?: "Search failed. Check your connection."
                    )
                }
            }
        }
    }

    private fun extractLink(rawUrl: String, preferredMode: MediaMode) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusyExtracting = true,
                    busyStatusText = "Inspecting media formats on-device...",
                    bannerMessage = null,
                    blockedNotice = null,
                    authPromptNotice = null
                )
            }
            if (!awaitEngineReady()) {
                _uiState.update {
                    it.copy(isBusyExtracting = false, bannerMessage = "On-device engine is still initializing. Try in 2 seconds.")
                }
                return@launch
            }

            when (val outcome = app.mediaExtractor.extractPreview(rawUrl)) {
                is ExtractionOutcome.Success -> {
                    val p = outcome.preview
                    app.database.saveRecentSearch(
                        SearchResultItem(
                            id = p.canonicalUrl.hashCode().toString(),
                            title = p.title,
                            subtitle = p.uploader,
                            durationText = p.durationText,
                            platformName = p.platform.name,
                            url = p.canonicalUrl,
                            thumbnailUrl = p.thumbnailUrl
                        )
                    )
                    val mode = if (p.isAudioOnlyPlatform && p.videoFormats.isEmpty()) MediaMode.AUDIO else preferredMode
                    _uiState.update {
                        it.copy(
                            isBusyExtracting = false,
                            busyStatusText = "",
                            activePreview = p,
                            preferredSheetMode = mode
                        )
                    }
                }

                is ExtractionOutcome.AuthRequired -> {
                    _uiState.update {
                        it.copy(
                            isBusyExtracting = false,
                            busyStatusText = "",
                            authPromptNotice = outcome.notice,
                            pendingRetryUrl = outcome.targetUrl
                        )
                    }
                }

                is ExtractionOutcome.Blocked -> {
                    _uiState.update {
                        it.copy(
                            isBusyExtracting = false,
                            busyStatusText = "",
                            blockedNotice = outcome.notice
                        )
                    }
                }

                is ExtractionOutcome.Error -> {
                    _uiState.update {
                        it.copy(
                            isBusyExtracting = false,
                            busyStatusText = "",
                            bannerMessage = outcome.message
                        )
                    }
                }
            }
        }
    }

    fun startDownload(
        preview: MediaPreview,
        mode: MediaMode,
        videoFormat: VideoFormatOption?,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCoverArt: Boolean,
        selectedPlaylistIndices: Set<Int>
    ) {
        val req = PendingDownloadRequest(
            preview = preview,
            mode = mode,
            selectedVideoFormat = videoFormat,
            selectedAudioCodec = audioCodec,
            selectedAudioBitrate = audioBitrate,
            embedCoverArt = embedCoverArt,
            selectedPlaylistIndices = selectedPlaylistIndices
        )
        app.downloadController.enqueueDownload(req)
        _uiState.update {
            it.copy(
                activePreview = null,
                selectedTab = MainTab.DOWNLOADS,
                bannerMessage = "Queued on-device download"
            )
        }
    }

    fun cancelDownload(recordId: String) {
        app.downloadController.cancelDownload(recordId)
    }

    fun deleteDownload(recordId: String) {
        app.downloadController.deleteDownloadRecord(recordId)
    }

    fun retryDownload(record: DownloadRecord) {
        app.database.deleteDownload(record.id)
        submitInputOrUrl(record.url, preferredMode = runCatching { MediaMode.valueOf(record.mediaMode) }.getOrDefault(MediaMode.VIDEO))
    }

    fun playCompleted(record: DownloadRecord) {
        val uri = record.savedUriString ?: return
        val mime = when {
            record.formatLabel.equals("MP3", true) -> "audio/mpeg"
            record.formatLabel.equals("M4A", true) -> "audio/mp4"
            record.formatLabel.equals("WAV", true) -> "audio/wav"
            record.formatLabel.equals("Photo", true) -> "image/*"
            else -> "video/mp4"
        }
        if (!MediaStoreSaver.openMedia(app, uri, mime)) {
            _uiState.update { it.copy(bannerMessage = "No player app found for this file.") }
        }
    }

    fun shareCompleted(record: DownloadRecord) {
        val uri = record.savedUriString ?: return
        val mime = when {
            record.formatLabel.equals("MP3", true) -> "audio/mpeg"
            record.formatLabel.equals("M4A", true) -> "audio/mp4"
            record.formatLabel.equals("WAV", true) -> "audio/wav"
            record.formatLabel.equals("Photo", true) -> "image/*"
            else -> "video/mp4"
        }
        MediaStoreSaver.shareMedia(app, uri, mime, record.title)
    }

    fun openWebViewLogin(platform: MediaPlatform) {
        _uiState.update {
            it.copy(
                authPromptNotice = null,
                webViewLoginPlatform = platform
            )
        }
    }

    fun closeWebViewLogin() {
        _uiState.update { it.copy(webViewLoginPlatform = null) }
    }

    fun onWebViewLoginCaptured(platform: MediaPlatform, captured: Boolean) {
        val retryUrl = _uiState.value.pendingRetryUrl
        _uiState.update {
            it.copy(
                webViewLoginPlatform = null,
                pendingRetryUrl = null,
                bannerMessage = if (captured) {
                    "${platform.displayName} cookies saved privately on your phone."
                } else {
                    "Could not detect a completed ${platform.displayName} session yet."
                }
            )
        }
        if (captured && !retryUrl.isNullOrBlank()) {
            extractLink(retryUrl, _uiState.value.preferredSheetMode)
        }
    }

    fun importCookiesText(platform: MediaPlatform, netscapeText: String) {
        val ok = app.cookieVault.importNetscapeCookies(platform, netscapeText)
        _uiState.update {
            it.copy(
                bannerMessage = if (ok) {
                    "Imported ${platform.displayName} cookies locally on device."
                } else {
                    "File did not contain valid ${platform.displayName} session cookies."
                }
            )
        }
    }

    fun clearCookies(platform: MediaPlatform) {
        app.cookieVault.clearCookies(platform)
        _uiState.update {
            it.copy(bannerMessage = "Cleared ${platform.displayName} cookies from device.")
        }
    }

    fun setMaxConcurrentDownloads(count: Int) {
        app.settingsStore.setMaxConcurrentDownloads(count)
    }

    fun setWifiOnly(enabled: Boolean) {
        app.settingsStore.setWifiOnly(enabled)
    }

    fun setAutoEmbedThumbnails(enabled: Boolean) {
        app.settingsStore.setAutoEmbedThumbnails(enabled)
    }

    fun updateYtDlpEngine() {
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingYtDlp = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                }
            }
            _uiState.update {
                it.copy(
                    isUpdatingYtDlp = false,
                    bannerMessage = result.fold(
                        onSuccess = { status -> "Extractor engine status: $status" },
                        onFailure = { e -> "Could not update yt-dlp: ${e.message}" }
                    )
                )
            }
        }
    }

    fun getInitialLoginUrl(platform: MediaPlatform): String = app.cookieVault.getInitialLoginUrl(platform)

    fun tryCaptureWebViewCookies(platform: MediaPlatform): Boolean =
        app.cookieVault.captureFromWebViewCookieManager(platform)
}
