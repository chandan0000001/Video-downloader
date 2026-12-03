package com.chandan.pulsetube

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.chandan.pulsetube.ui.MainTab
import com.chandan.pulsetube.ui.PulseTubeViewModel
import com.chandan.pulsetube.ui.components.BlockedNoticeSheet
import com.chandan.pulsetube.ui.components.MediaFetchDialog
import com.chandan.pulsetube.ui.components.PulseNavigationBar
import com.chandan.pulsetube.ui.components.InAppLoginWebView
import com.chandan.pulsetube.ui.components.LoginPromptSheet
import com.chandan.pulsetube.ui.components.PrivacyPolicySheet
import com.chandan.pulsetube.ui.components.QualityPickerSheet
import com.chandan.pulsetube.ui.components.SavedAlbumViewerDialog
import com.chandan.pulsetube.ui.screens.DownloadsQueueScreen
import com.chandan.pulsetube.ui.screens.HomeLinkScreen
import com.chandan.pulsetube.ui.screens.SettingsAccountsScreen
import com.chandan.pulsetube.ui.theme.PulseColors
import com.chandan.pulsetube.ui.theme.PulseTubeTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PulseTubeViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        handleShareIntent(intent)

        setContent {
            PulseTubeTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val cookieStatuses by viewModel.cookieStatuses.collectAsStateWithLifecycle()
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }

                val activeCount by viewModel.activeDownloadCount.collectAsStateWithLifecycle(initialValue = 0)

                LaunchedEffect(uiState.bannerMessage) {
                    val msg = uiState.bannerMessage
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.dismissBanner()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    Scaffold(
                        containerColor = PulseColors.Surface,
                        snackbarHost = {
                            SnackbarHost(hostState = snackbarHostState) { data ->
                                Snackbar(
                                    snackbarData = data,
                                    containerColor = PulseColors.SurfaceHighest,
                                    contentColor = Color.White
                                )
                            }
                        },
                        bottomBar = {
                            PulseNavigationBar(
                                selectedTab = uiState.selectedTab,
                                activeDownloadCount = activeCount,
                                onSelectTab = viewModel::selectTab
                            )
                        }
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            // Motion-graphics shared-axis transition across screens
                            AnimatedContent(
                                targetState = uiState.selectedTab,
                                transitionSpec = {
                                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                    val enter = slideInHorizontally(
                                        animationSpec = tween(320, easing = FastOutSlowInEasing)
                                    ) { width -> dir * (width / 5) } +
                                        fadeIn(tween(260)) +
                                        scaleIn(initialScale = 0.97f, animationSpec = tween(300))

                                    val exit = slideOutHorizontally(
                                        animationSpec = tween(260, easing = FastOutSlowInEasing)
                                    ) { width -> -dir * (width / 6) } +
                                        fadeOut(tween(200)) +
                                        scaleOut(targetScale = 0.97f, animationSpec = tween(260))

                                    enter togetherWith exit
                                },
                                label = "mainNavTransition"
                            ) { tab ->
                                when (tab) {
                                    MainTab.HOME -> HomeLinkScreen(
                                        uiState = uiState,
                                        onPrivacyClick = viewModel::openPrivacyPolicy,
                                        onLinkChange = viewModel::updateLinkInput,
                                        onPasteClipboard = viewModel::pasteUrlFromClipboard,
                                        onSubmitLink = viewModel::submitLink
                                    )

                                    MainTab.DOWNLOADS -> {
                                        val downloads by viewModel.downloads.collectAsStateWithLifecycle()
                                        DownloadsQueueScreen(
                                            downloads = downloads,
                                            onPrivacyClick = viewModel::openPrivacyPolicy,
                                            onCancel = viewModel::cancelDownload,
                                            onRetry = viewModel::retryDownload,
                                            onDelete = viewModel::deleteDownload,
                                            onDeleteMultiple = viewModel::deleteDownloads,
                                            onPlay = viewModel::playCompleted,
                                            onShare = viewModel::shareCompleted
                                        )
                                    }

                                    MainTab.SETTINGS -> {
                                        val appUpdate by viewModel.appUpdate.collectAsStateWithLifecycle()
                                        SettingsAccountsScreen(
                                            appUpdate = appUpdate,
                                            onCheckAppUpdate = viewModel::checkAppUpdate,
                                            onInstallAppUpdate = viewModel::installAppUpdate,
                                            cookieStatuses = cookieStatuses,
                                            settings = settings,
                                            isUpdatingEngine = uiState.isUpdatingYtDlp,
                                            onPrivacyClick = viewModel::openPrivacyPolicy,
                                            onSignInPlatform = viewModel::openWebViewLogin,
                                            onClearPlatform = viewModel::clearCookies,
                                            onImportCookiesFile = viewModel::importCookiesText,
                                            onSetConcurrency = viewModel::setMaxConcurrentDownloads,
                                            onSetDownloadFolder = viewModel::setDownloadFolder,
                                            onSetWifiOnly = viewModel::setWifiOnly,
                                            onSetEmbedThumbs = viewModel::setAutoEmbedThumbnails,
                                            onUpdateEngine = viewModel::updateYtDlpEngine
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Quality & Format Picker Sheet
                    val preview = uiState.activePreview
                    if (preview != null) {
                        QualityPickerSheet(
                            preview = preview,
                            initialMode = uiState.preferredSheetMode,
                            defaultEmbedCover = settings.autoEmbedThumbnails,
                            onDismiss = viewModel::dismissPreviewSheet,
                            onConfirmDownload = { mode, vFmt, aCodec, aBr, embed, plIdx, cIdx ->
                                viewModel.startDownload(preview, mode, vFmt, aCodec, aBr, embed, plIdx, cIdx)
                            }
                        )
                    }

                    // Multi-Photo / Mixed Video+Photo Saved Album Viewer
                    val albumRecord = uiState.activeAlbumRecord
                    if (albumRecord != null) {
                        SavedAlbumViewerDialog(
                            record = albumRecord,
                            onOpenItem = viewModel::openSavedMediaItem,
                            onShareAll = { viewModel.shareCompleted(albumRecord) },
                            onDismiss = viewModel::dismissAlbumViewer
                        )
                    }

                    // Privacy Policy Modal Sheet
                    if (uiState.showPrivacyPolicy) {
                        PrivacyPolicySheet(onDismiss = viewModel::closePrivacyPolicy)
                    }

                    // Login Prompt Sheet (when anonymous fetch hits login/story/member/age wall)
                    val authNotice = uiState.authPromptNotice
                    if (authNotice != null) {
                        LoginPromptSheet(
                            notice = authNotice,
                            onSignInClick = viewModel::openWebViewLogin,
                            onDismiss = viewModel::dismissAuthPrompt
                        )
                    }

                    // Hard Blocked Notice Sheet (Live / DRM / Unavailable)
                    val blocked = uiState.blockedNotice
                    if (blocked != null) {
                        BlockedNoticeSheet(
                            notice = blocked,
                            onDismiss = viewModel::dismissBlockedNotice
                        )
                    }

                    // App-Link Locked In-App WebView Login Modal
                    val loginPlatform = uiState.webViewLoginPlatform
                    AnimatedVisibility(
                        visible = loginPlatform != null,
                        enter = slideInVertically(tween(340, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(240)),
                        exit = slideOutVertically(tween(280, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(200))
                    ) {
                        if (loginPlatform != null) {
                            InAppLoginWebView(
                                platform = loginPlatform,
                                initialUrl = viewModel.getInitialLoginUrl(loginPlatform),
                                tryCaptureCookies = { viewModel.tryCaptureWebViewCookies(loginPlatform) },
                                onCompleted = { captured -> viewModel.onWebViewLoginCaptured(loginPlatform, captured) },
                                onCancel = viewModel::closeWebViewLogin
                            )
                        }
                    }

                    if (uiState.isBusyExtracting) {
                        MediaFetchDialog(uiState.busyStatusText, viewModel::cancelActiveFetch)
                    }

                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            viewModel.handleIncomingSharedText(sharedText)
            intent.removeExtra(Intent.EXTRA_TEXT)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
