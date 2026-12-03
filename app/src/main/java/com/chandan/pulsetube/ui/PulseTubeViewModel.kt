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
import com.chandan.pulsetube.core.model.SavedMediaItem
import com.chandan.pulsetube.core.model.SearchResultItem
import com.chandan.pulsetube.core.model.VideoFormatOption
import com.chandan.pulsetube.core.storage.MediaStoreSaver
import com.chandan.pulsetube.core.url.MediaUrlValidator
import com.chandan.pulsetube.core.url.ParsedMediaLink
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

enum class InputMode {
    URL,
    SEARCH
}

data class UrlValidationUi(
    val isValid: Boolean = false,
    val platformLabel: String = "",
    val message: String = ""
)

data class PulseUiState(
    val selectedTab: MainTab = MainTab.HOME,
    val inputMode: InputMode = InputMode.URL,
    val queryInput: String = "",
    val urlValidation: UrlValidationUi = UrlValidationUi(),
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
    val showPrivacyPolicy: Boolean = false,
    val activeAlbumRecord: DownloadRecord? = null,
    val isUpdatingYtDlp: Boolean = false,
    val bannerMessage: String? = null
)

class PulseTubeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PulseTubeApp

    val downloads: StateFlow<List<DownloadRecord>> = app.database.downloads
    val recentSearches: StateFlow<List<SearchResultItem>> = app.database.recentSearches
    val cookieStatuses: StateFlow<Map<MediaPlatform, CookieAccountStatus>> = app.cookieVault.statuses
    val settings: StateFlow<AppSettings> = app.settingsStore.settings
    val isEngineReady: StateFlow<Boolean> = app.engineReadyFlow

    private val _uiState = MutableStateFlow(PulseUiState())
    val uiState: StateFlow<PulseUiState> = _uiState.asStateFlow()

    private var activeOperationJob: Job? = null

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun openPrivacyPolicy() {
        _uiState.update { it.copy(showPrivacyPolicy = true) }
    }

    fun closePrivacyPolicy() {
        _uiState.update { it.copy(showPrivacyPolicy = false) }
    }

    fun cancelActiveFetch() {
        activeOperationJob?.cancel()
        activeOperationJob = null
        _uiState.update { it.copy(isBusyExtracting = false, busyStatusText = "") }
    }

    fun setInputMode(mode: InputMode) {
        _uiState.update { state ->
            val validation = if (mode == InputMode.URL && state.queryInput.isNotBlank()) {
                validateUrl(state.queryInput)
            } else {
                UrlValidationUi()
            }
            state.copy(inputMode = mode, urlValidation = validation)
        }
    }

    fun updateQueryInput(value: String) {
        val currentMode = _uiState.value.inputMode
        val extracted = MediaUrlValidator.extractFirstUrl(value)
        if (currentMode == InputMode.URL) {
            val cleaned = extracted ?: value.trim()
            val validation = if (cleaned.isNotEmpty()) validateUrl(cleaned) else UrlValidationUi()
            _uiState.update {
                it.copy(queryInput = cleaned, urlValidation = validation)
            }
        } else {
            if (extracted != null) {
                val validation = validateUrl(extracted)
                _uiState.update {
                    it.copy(inputMode = InputMode.URL, queryInput = extracted, urlValidation = validation)
                }
            } else {
                _uiState.update {
                    it.copy(queryInput = value, urlValidation = UrlValidationUi())
                }
            }
        }
    }

    fun pasteUrlFromClipboard(rawClipboard: String?) {
        val clip = rawClipboard?.trim().orEmpty()
        if (clip.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "Clipboard is empty.") }
            return
        }
        val cleanUrl = MediaUrlValidator.extractFirstUrl(clip)
            ?: clip.takeIf { MediaUrlValidator.looksLikeUrl(it) }?.let {
                if (it.startsWith("http", ignoreCase = true)) it else "https://$it"
            }

        if (cleanUrl == null) {
            _uiState.update {
                it.copy(
                    inputMode = InputMode.URL,
                    urlValidation = UrlValidationUi(
                        isValid = false,
                        message = "Clipboard text is not a valid URL. Copy a YouTube, Instagram, or X link first."
                    ),
                    bannerMessage = "Only valid links can be pasted in URL mode."
                )
            }
            return
        }

        val validation = validateUrl(cleanUrl)
        _uiState.update {
            it.copy(
                inputMode = InputMode.URL,
                queryInput = cleanUrl,
                urlValidation = validation,
                bannerMessage = if (!validation.isValid) validation.message else null
            )
        }
    }

    private fun validateUrl(raw: String): UrlValidationUi {
        return when (val parsed = MediaUrlValidator.parseLink(raw)) {
            is ParsedMediaLink.YouTubeVideo -> UrlValidationUi(
                isValid = true,
                platformLabel = if (parsed.isMusic) "YT Music" else "YouTube",
                message = if (parsed.isMusic) "Valid YouTube Music link • Ready to fetch" else "Valid YouTube video link • Ready to fetch"
            )
            is ParsedMediaLink.YouTubePlaylist -> UrlValidationUi(
                isValid = true,
                platformLabel = "Playlist",
                message = "Valid YouTube Playlist • Ready to pick tracks"
            )
            is ParsedMediaLink.InstagramMedia -> UrlValidationUi(
                isValid = true,
                platformLabel = "Instagram",
                message = "Valid Instagram ${parsed.category} link • Ready to fetch"
            )
            is ParsedMediaLink.InstagramAudio -> UrlValidationUi(
                isValid = true,
                platformLabel = "IG Audio",
                message = "Valid Instagram Audio link • Ready to fetch"
            )
            is ParsedMediaLink.InstagramProfile -> UrlValidationUi(
                isValid = true,
                platformLabel = "IG Profile",
                message = "Valid Instagram Profile link • Ready to fetch HD DP"
            )
            is ParsedMediaLink.InstagramLive -> UrlValidationUi(
                isValid = false,
                platformLabel = "IG Live",
                message = "Active Instagram Live broadcasts cannot be downloaded until saved as a Replay."
            )
            is ParsedMediaLink.TwitterStatus -> UrlValidationUi(
                isValid = true,
                platformLabel = "X",
                message = "Valid X (Twitter) post link • Ready to fetch"
            )
            is ParsedMediaLink.Unsupported -> UrlValidationUi(
                isValid = false,
                message = parsed.reason
            )
        }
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
        val url = MediaUrlValidator.extractFirstUrl(sharedText) ?: return
        val validation = validateUrl(url)
        _uiState.update {
            it.copy(
                inputMode = InputMode.URL,
                queryInput = url,
                urlValidation = validation,
                selectedTab = MainTab.HOME
            )
        }
        if (validation.isValid) {
            extractLink(url, preferredMode = MediaMode.VIDEO)
        } else {
            _uiState.update { it.copy(bannerMessage = validation.message) }
        }
    }

    fun onQuickResultSelected(item: SearchResultItem, mode: MediaMode) {
        app.database.saveRecentSearch(item)
        extractLink(item.url, preferredMode = mode)
    }

    fun deleteRecentSearch(id: String) {
        app.database.deleteRecentSearch(id)
        _uiState.update { it.copy(bannerMessage = "Removed from search history.") }
    }

    fun deleteRecentSearches(ids: Set<String>) {
        app.database.deleteRecentSearches(ids)
        _uiState.update { it.copy(bannerMessage = "Deleted ${ids.size} search item(s).") }
    }

    fun clearAllRecentSearches() {
        app.database.clearRecentSearches()
        _uiState.update { it.copy(bannerMessage = "Local search history cleared.") }
    }

    fun submitCurrentInput() {
        val state = _uiState.value
        val raw = state.queryInput.trim()
        if (state.inputMode == InputMode.URL) {
            if (raw.isEmpty()) {
                _uiState.update {
                    it.copy(
                        urlValidation = UrlValidationUi(false, message = "Paste a YouTube, Instagram, or X URL first.")
                    )
                }
                return
            }
            val cleanUrl = MediaUrlValidator.extractFirstUrl(raw) ?: raw
            val validation = validateUrl(cleanUrl)
            _uiState.update { it.copy(queryInput = cleanUrl, urlValidation = validation) }
            if (!validation.isValid) {
                _uiState.update { it.copy(bannerMessage = validation.message) }
                return
            }
            extractLink(cleanUrl, preferredMode = MediaMode.VIDEO)
        } else {
            if (raw.isEmpty()) {
                _uiState.update { it.copy(bannerMessage = "Type a song or video title to search.") }
                return
            }
            val maybeUrl = MediaUrlValidator.extractFirstUrl(raw)
            if (maybeUrl != null) {
                val validation = validateUrl(maybeUrl)
                _uiState.update { it.copy(inputMode = InputMode.URL, queryInput = maybeUrl, urlValidation = validation) }
                if (validation.isValid) extractLink(maybeUrl, MediaMode.VIDEO)
                return
            }
            runSearch(raw)
        }
    }

    private suspend fun awaitEngineReady(): Boolean {
        var waited = 0L
        while (!app.isEngineReady && waited < 15_000L) {
            delay(150L)
            waited += 150L
        }
        return app.isEngineReady
    }

    private fun runSearch(query: String) {
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusyExtracting = true,
                    busyStatusText = "Searching tracks on-device...",
                    bannerMessage = null
                )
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
        activeOperationJob?.cancel()
        activeOperationJob = viewModelScope.launch {
            val label = if (preferredMode == MediaMode.AUDIO) "Preparing audio formats..." else "Fetching media formats..."
            _uiState.update {
                it.copy(
                    isBusyExtracting = true,
                    busyStatusText = label,
                    bannerMessage = null,
                    blockedNotice = null,
                    authPromptNotice = null
                )
            }
            val parsed = MediaUrlValidator.parseLink(rawUrl)
            // Non-YouTube links or playlists may need yt-dlp ready
            if (parsed !is ParsedMediaLink.YouTubeVideo) {
                awaitEngineReady()
            }

            when (val outcome = app.mediaExtractor.extractPreview(rawUrl)) {
                is ExtractionOutcome.Success -> {
                    val p = outcome.preview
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
        selectedPlaylistIndices: Set<Int>,
        selectedCarouselIndices: Set<Int> = emptySet()
    ) {
        val req = PendingDownloadRequest(
            preview = preview,
            mode = mode,
            selectedVideoFormat = videoFormat,
            selectedAudioCodec = audioCodec,
            selectedAudioBitrate = audioBitrate,
            embedCoverArt = embedCoverArt,
            selectedPlaylistIndices = selectedPlaylistIndices,
            selectedCarouselIndices = selectedCarouselIndices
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

    fun deleteDownload(recordId: String, deleteDeviceFile: Boolean = false) {
        app.downloadController.deleteDownloadRecord(recordId, deleteDeviceFile)
        _uiState.update { it.copy(bannerMessage = if (deleteDeviceFile) "Removed record & deleted device file." else "Removed from list.") }
    }

    fun deleteDownloads(recordIds: Set<String>, deleteDeviceFiles: Boolean = false) {
        recordIds.forEach { id ->
            app.downloadController.deleteDownloadRecord(id, deleteDeviceFiles)
        }
        _uiState.update {
            it.copy(
                bannerMessage = if (deleteDeviceFiles) {
                    "Deleted ${recordIds.size} item(s) and device files."
                } else {
                    "Removed ${recordIds.size} item(s) from list."
                }
            )
        }
    }

    fun retryDownload(record: DownloadRecord) {
        app.database.deleteDownload(record.id)
        extractLink(record.url, preferredMode = runCatching { MediaMode.valueOf(record.mediaMode) }.getOrDefault(MediaMode.VIDEO))
    }

    fun playCompleted(record: DownloadRecord) {
        val items = record.savedItems
        if (items.size > 1) {
            _uiState.update { it.copy(activeAlbumRecord = record) }
            return
        }
        val first = items.firstOrNull()
        val uri = first?.uri ?: record.savedUriString ?: return
        val mime = first?.mimeType ?: when {
            record.formatLabel.equals("MP3", true) -> "audio/mpeg"
            record.formatLabel.equals("M4A", true) -> "audio/mp4"
            record.formatLabel.equals("WAV", true) -> "audio/wav"
            record.formatLabel.equals("Photo", true) || record.formatLabel.equals("Album", true) -> "image/*"
            else -> "video/*"
        }
        val err = MediaStoreSaver.openMedia(app, uri, mime)
        if (err != null) {
            _uiState.update { it.copy(bannerMessage = err) }
        }
    }

    fun dismissAlbumViewer() {
        _uiState.update { it.copy(activeAlbumRecord = null) }
    }

    fun openSavedMediaItem(item: SavedMediaItem) {
        val err = MediaStoreSaver.openMedia(app, item.uri, item.mimeType)
        if (err != null) {
            _uiState.update { it.copy(bannerMessage = err) }
        }
    }

    fun shareCompleted(record: DownloadRecord) {
        val items = record.savedItems
        if (items.size > 1) {
            MediaStoreSaver.shareMultipleMedia(
                context = app,
                uriStrings = items.map { it.uri },
                hasVideo = items.any { it.isVideo },
                hasImage = items.any { !it.isVideo },
                title = record.title
            )
            return
        }
        val uri = items.firstOrNull()?.uri ?: record.savedUriString ?: return
        val mime = items.firstOrNull()?.mimeType ?: when {
            record.formatLabel.equals("MP3", true) -> "audio/mpeg"
            record.formatLabel.equals("M4A", true) -> "audio/mp4"
            record.formatLabel.equals("WAV", true) -> "audio/wav"
            record.formatLabel.equals("Photo", true) || record.formatLabel.equals("Album", true) -> "image/*"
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
