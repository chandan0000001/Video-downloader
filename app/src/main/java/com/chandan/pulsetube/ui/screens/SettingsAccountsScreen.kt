package com.chandan.pulsetube.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.chandan.pulsetube.ui.components.GlassButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chandan.pulsetube.core.model.AppSettings
import com.chandan.pulsetube.core.model.CookieAccountStatus
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.update.AppUpdateState
import com.chandan.pulsetube.ui.components.PulseTubeHeader
import com.chandan.pulsetube.ui.theme.PulseColors

@Composable
internal fun SettingsAccountsScreen(
    appUpdate: AppUpdateState,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    cookieStatuses: Map<MediaPlatform, CookieAccountStatus>,
    settings: AppSettings,
    isUpdatingEngine: Boolean,
    onPrivacyClick: () -> Unit,
    onSignInPlatform: (MediaPlatform) -> Unit,
    onClearPlatform: (MediaPlatform) -> Unit,
    onImportCookiesFile: (MediaPlatform, String) -> Unit,
    onSetConcurrency: (Int) -> Unit,
    onSetDownloadFolder: (Uri?) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetEmbedThumbs: (Boolean) -> Unit,
    onUpdateEngine: () -> Unit
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var showSupport by rememberSaveable { mutableStateOf(false) }
    var importTargetPlatform by remember { mutableStateOf(MediaPlatform.INSTAGRAM) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onSetDownloadFolder(uri)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (!content.isNullOrBlank()) {
                onImportCookiesFile(importTargetPlatform, content)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.Surface),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            PulseTubeHeader(onPrivacyClick = onPrivacyClick)
        }

        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text = "Settings",
                    color = PulseColors.OnSurface,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "Connected Accounts (Optional)",
                    color = PulseColors.OnSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Unlocks IG Stories/Highlights, private posts, and age-restricted or member clips via locked in-app WebView (never opens external IG/YT APKs).",
                    color = PulseColors.OnSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(12.dp))

                AccountConnectionCard(
                    title = "Instagram",
                    icon = Icons.Rounded.PhotoCamera,
                    accent = PulseColors.Magenta,
                    status = cookieStatuses[MediaPlatform.INSTAGRAM],
                    onSignIn = { onSignInPlatform(MediaPlatform.INSTAGRAM) },
                    onClear = { onClearPlatform(MediaPlatform.INSTAGRAM) },
                    onImportFile = {
                        importTargetPlatform = MediaPlatform.INSTAGRAM
                        filePicker.launch(arrayOf("text/plain", "*/*"))
                    }
                )
                Spacer(modifier = Modifier.height(10.dp))
                AccountConnectionCard(
                    title = "YouTube",
                    icon = Icons.Rounded.SmartDisplay,
                    accent = Color(0xFFFF4D4D),
                    status = cookieStatuses[MediaPlatform.YOUTUBE],
                    onSignIn = { onSignInPlatform(MediaPlatform.YOUTUBE) },
                    onClear = { onClearPlatform(MediaPlatform.YOUTUBE) },
                    onImportFile = {
                        importTargetPlatform = MediaPlatform.YOUTUBE
                        filePicker.launch(arrayOf("text/plain", "*/*"))
                    }
                )
                Spacer(modifier = Modifier.height(10.dp))
                AccountConnectionCard(
                    title = "X (Twitter)",
                    icon = Icons.Rounded.Tag,
                    accent = Color.White,
                    status = cookieStatuses[MediaPlatform.TWITTER],
                    onSignIn = { onSignInPlatform(MediaPlatform.TWITTER) },
                    onClear = { onClearPlatform(MediaPlatform.TWITTER) },
                    onImportFile = {
                        importTargetPlatform = MediaPlatform.TWITTER
                        filePicker.launch(arrayOf("text/plain", "*/*"))
                    }
                )

                Spacer(modifier = Modifier.height(22.dp))

                Text(
                    text = "Preferences",
                    color = PulseColors.OnSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Folder, contentDescription = null, tint = PulseColors.Secondary)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text("Download folder", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    settings.downloadTreeLabel ?: "Default · Movies, Music, and Pictures / ${settings.downloadSubfolder}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassButton(outlined = true, onClick = { folderPicker.launch(settings.downloadTreeUri?.let(Uri::parse)) }) {
                                Text("Choose folder")
                            }
                            if (settings.downloadTreeUri != null) {
                                TextButton(onClick = { onSetDownloadFolder(null) }) { Text("Use default") }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Concurrent Downloads Selector (1..5)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Concurrent Downloads",
                                color = PulseColors.OnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${settings.maxConcurrentDownloads}",
                                color = PulseColors.Secondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            (1..5).forEach { num ->
                                val isSel = settings.maxConcurrentDownloads == num
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSetConcurrency(num) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSel) PulseColors.Primary else PulseColors.SurfaceLow,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSel) PulseColors.Primary else PulseColors.OutlineVariant
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "$num",
                                            color = if (isSel) Color.White else PulseColors.OnSurfaceVariant,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Toggles
                PreferenceSwitchRow(
                    icon = Icons.Rounded.Wifi,
                    title = "Wi-Fi Only",
                    subtitle = "Pause queue on cellular data",
                    checked = settings.wifiOnly,
                    onCheckedChange = onSetWifiOnly
                )
                Spacer(modifier = Modifier.height(10.dp))
                PreferenceSwitchRow(
                    icon = Icons.Rounded.Image,
                    title = "Auto-Embed Thumbnails",
                    subtitle = "Write ID3 cover art into MP3/M4A",
                    checked = settings.autoEmbedThumbnails,
                    onCheckedChange = onSetEmbedThumbs
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Update On-Device Extractor
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "On-Device Extractor Engine",
                                color = PulseColors.OnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Keep yt-dlp fresh on your phone",
                                color = PulseColors.OnSurfaceVariant,
                                fontSize = 12.sp
                            )
                        }
                        GlassButton(
                            outlined = true,
                            onClick = onUpdateEngine,
                            enabled = !isUpdatingEngine,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, PulseColors.Secondary.copy(alpha = 0.5f))
                        ) {
                            if (isUpdatingEngine) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = PulseColors.Secondary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = PulseColors.Secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Update", color = PulseColors.Secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
                shape = RoundedCornerShape(16.dp),
                color = PulseColors.SurfaceCard,
                border = BorderStroke(1.dp, PulseColors.OutlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("App updates", style = MaterialTheme.typography.titleMedium)
                    val status = when (appUpdate) {
                        AppUpdateState.Idle -> "Check GitHub for a newer version of PulseTube."
                        AppUpdateState.Checking -> "Checking GitHub…"
                        is AppUpdateState.Downloading -> "Downloading update · ${appUpdate.percent}%"
                        is AppUpdateState.Ready -> "Update downloaded. If Android asks to allow installs, enable it and tap Install update again."
                        is AppUpdateState.Message -> appUpdate.text
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    if (appUpdate is AppUpdateState.Downloading) {
                        LinearProgressIndicator(
                            progress = { appUpdate.percent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (appUpdate is AppUpdateState.Ready) {
                        GlassButton(onClick = onInstallAppUpdate) { Text("Install update") }
                    } else {
                        GlassButton(
                            outlined = true,
                            onClick = onCheckAppUpdate,
                            enabled = appUpdate != AppUpdateState.Checking && appUpdate !is AppUpdateState.Downloading
                        ) { Text("Check for updates") }
                    }
                }
            }
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                shape = RoundedCornerShape(16.dp),
                color = PulseColors.SurfaceCard,
                border = BorderStroke(1.dp, PulseColors.OutlineVariant)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Support PulseTube", style = MaterialTheme.typography.titleMedium)
                        Text("Open-source project", style = MaterialTheme.typography.bodySmall)
                    }
                    GlassButton(outlined = true, onClick = { showSupport = true }) {
                        Icon(Icons.Rounded.FavoriteBorder, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Support")
                    }
                }
            }
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                shape = RoundedCornerShape(16.dp),
                color = PulseColors.SurfaceCard,
                border = BorderStroke(1.dp, PulseColors.OutlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Contact the developer", style = MaterialTheme.typography.titleMedium)
                    GlassButton(
                        outlined = true,
                        onClick = { uriHandler.openUri("https://x.com/Chandan87123804") }
                    ) {
                        Text("X · @Chandan87123804")
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    GlassButton(
                        outlined = true,
                        onClick = { uriHandler.openUri("https://github.com/chandan0000001") }
                    ) {
                        Text("GitHub · chandan0000001")
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    if (showSupport) {
        SupportPaymentDialog(onDismiss = { showSupport = false })
    }
}

@Composable
private fun AccountConnectionCard(
    title: String,
    icon: ImageVector,
    accent: Color,
    status: CookieAccountStatus?,
    onSignIn: () -> Unit,
    onClear: () -> Unit,
    onImportFile: () -> Unit
) {
    val connected = status?.isConnected == true
    val expired = status?.isExpired == true

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PulseColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            when {
                expired -> PulseColors.Amber.copy(alpha = 0.5f)
                connected -> PulseColors.Success.copy(alpha = 0.4f)
                else -> PulseColors.OutlineVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(imageVector = icon, contentDescription = title, tint = accent, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                color = PulseColors.OnSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = CircleShape,
                                color = when {
                                    expired -> PulseColors.Amber.copy(alpha = 0.2f)
                                    connected -> PulseColors.SuccessContainer
                                    else -> PulseColors.SurfaceHigh
                                }
                            ) {
                                Text(
                                    text = when {
                                        expired -> "Session Expired"
                                        connected -> "Connected"
                                        else -> "Not Connected"
                                    },
                                    color = when {
                                        expired -> PulseColors.Amber
                                        connected -> PulseColors.OnSuccessContainer
                                        else -> PulseColors.OnSurfaceVariant
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = status?.accountLabel ?: "Optional browser sign-in",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassButton(
                    onClick = onSignIn,
                    modifier = Modifier.weight(1.3f).height(38.dp),
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (connected && !expired) PulseColors.SurfaceHigh else PulseColors.Primary
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (expired) "Re-Sign In" else if (connected) "Refresh Login" else "Sign In via Browser",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                GlassButton(
                    outlined = true,
                    onClick = onImportFile,
                    modifier = Modifier.height(38.dp),
                    shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = "Import cookies.txt",
                        tint = PulseColors.OnSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                if (connected) {
                    GlassButton(
                        outlined = true,
                        onClick = onClear,
                        modifier = Modifier.height(38.dp),
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, PulseColors.Error.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear Cookies",
                            tint = PulseColors.Error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PulseColors.SurfaceCard,
        border = BorderStroke(1.dp, PulseColors.OutlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(imageVector = icon, contentDescription = null, tint = PulseColors.Secondary)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(text = title, color = PulseColors.OnSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(text = subtitle, color = PulseColors.OnSurfaceVariant, fontSize = 12.sp)
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = PulseColors.Primary)
            )
        }
    }
}
