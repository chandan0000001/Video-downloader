package com.chandan.pulsetube.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.SavedMediaItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chandan.pulsetube.R
import com.chandan.pulsetube.ui.MainTab
import com.chandan.pulsetube.ui.theme.PulseColors

@Composable
fun PulseTubeHeader(onPrivacyClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Image(painterResource(R.drawable.ic_launcher_background), null, modifier = Modifier.matchParentSize())
            Image(painterResource(R.drawable.ic_launcher_foreground), null, modifier = Modifier.fillMaxSize().scale(1.3f))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "PulseTube",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        TextButton(onClick = onPrivacyClick) {
            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Privacy")
        }
    }
}

@Composable
fun PressScaleBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tapScale"
    )

    Box(
        modifier = modifier
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        content()
    }
}

@Composable
fun MediaFetchDialog(statusText: String, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(statusText) },
        text = { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

@Composable
fun DeleteWarningDialog(
    title: String,
    message: String,
    showDeleteFileCheckbox: Boolean = false,
    deleteFilesChecked: Boolean = false,
    onDeleteFilesCheckedChange: (Boolean) -> Unit = {},
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PulseColors.SurfaceCard,
        titleContentColor = PulseColors.OnSurface,
        textContentColor = PulseColors.OnSurfaceVariant,
        icon = {
            Surface(
                shape = CircleShape,
                color = PulseColors.ErrorContainer,
                border = BorderStroke(1.dp, PulseColors.Error.copy(alpha = 0.4f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = PulseColors.Error,
                    modifier = Modifier.padding(10.dp).size(24.dp)
                )
            }
        },
        title = {
            Text(text = title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        },
        text = {
            Column {
                Text(text = message, fontSize = 13.sp, lineHeight = 19.sp)
                if (showDeleteFileCheckbox) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(PulseColors.SurfaceHigh)
                            .clickable { onDeleteFilesCheckedChange(!deleteFilesChecked) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = deleteFilesChecked,
                            onCheckedChange = onDeleteFilesCheckedChange,
                            colors = CheckboxDefaults.colors(
                                checkedColor = PulseColors.Error,
                                uncheckedColor = PulseColors.Outline
                            )
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Also delete downloaded file(s) from device storage",
                            color = PulseColors.OnSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        },
        confirmButton = {
            GlassButton(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = PulseColors.Error)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteForever,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = PulseColors.OnSurfaceVariant, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicySheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = PulseColors.SurfaceLow,
        contentColor = PulseColors.OnSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = PulseColors.SecondaryContainer,
                    border = BorderStroke(1.dp, PulseColors.Secondary.copy(alpha = 0.45f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = PulseColors.Secondary,
                        modifier = Modifier.padding(10.dp).size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Privacy Policy",
                        color = PulseColors.OnSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "100% On-Device • Zero Tracking",
                        color = PulseColors.Secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            PrivacyPointCard(
                title = "Network requests",
                body = "Your phone contacts media platforms directly. Public X previews can also use FxTwitter or VxTwitter. PulseTube has no developer backend or analytics."
            )
            PrivacyPointCard(
                title = "Local Cookie Vault",
                body = "If you sign in to YouTube, Instagram, or X inside the built-in browser to download subscriber or private media, session cookies stay in app-private storage and can be wiped anytime in Settings."
            )
            PrivacyPointCard(
                title = "Local download history",
                body = "Download records are stored in your local SQLite database. You can long-press or delete individual items, multi-select, or wipe all history anytime."
            )
            PrivacyPointCard(
                title = "Media Ownership & Fair Use",
                body = "All files are saved directly to Android Movies/PulseTube and Music/PulseTube folders. Download only content you have permission or personal rights to save."
            )

            Spacer(modifier = Modifier.height(14.dp))
            GlassButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PulseColors.Primary)
            ) {
                Text("Got It", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun PrivacyPointCard(title: String, body: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        shape = RoundedCornerShape(14.dp),
        color = PulseColors.SurfaceCard,
        border = BorderStroke(1.dp, PulseColors.OutlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                color = PulseColors.OnSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = body,
                color = PulseColors.OnSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedAlbumViewerDialog(
    record: DownloadRecord,
    onOpenItem: (SavedMediaItem) -> Unit,
    onShareAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val items = record.savedItems
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = PulseColors.SurfaceLow,
        contentColor = PulseColors.OnSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = PulseColors.PrimaryContainer,
                        border = BorderStroke(1.dp, PulseColors.Primary.copy(alpha = 0.45f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = PulseColors.OnPrimaryContainer,
                            modifier = Modifier.padding(10.dp).size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = record.title,
                            color = PulseColors.OnSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${items.size} saved files • ${record.savedFolderLabel}",
                            color = PulseColors.Secondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            items.forEachIndexed { idx, mediaItem ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenItem(mediaItem) },
                    shape = RoundedCornerShape(14.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(PulseColors.SurfaceHigh)
                        ) {
                            AsyncImage(
                                model = android.net.Uri.parse(mediaItem.uri),
                                contentDescription = mediaItem.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize()
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mediaItem.label.ifBlank { "Media #${idx + 1}" },
                                color = PulseColors.OnSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (mediaItem.isVideo) PulseColors.PrimaryContainer else PulseColors.SecondaryContainer
                            ) {
                                Text(
                                    text = if (mediaItem.isVideo) "Video • Movies/PulseTube" else "Photo • Pictures/PulseTube",
                                    color = if (mediaItem.isVideo) PulseColors.OnPrimaryContainer else PulseColors.OnSecondaryContainer,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        PressScaleBox(onClick = { onOpenItem(mediaItem) }) {
                            Surface(
                                shape = CircleShape,
                                color = PulseColors.Primary.copy(alpha = 0.18f)
                            ) {
                                Icon(
                                    imageVector = if (mediaItem.isVideo) Icons.Rounded.PlayArrow else Icons.Rounded.Image,
                                    contentDescription = "Open",
                                    tint = PulseColors.Primary,
                                    modifier = Modifier.padding(9.dp).size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassButton(
                    outlined = true,
                    onClick = onShareAll,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, PulseColors.Secondary.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        tint = PulseColors.Secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share All (${items.size})", color = PulseColors.Secondary, fontWeight = FontWeight.Bold)
                }
                GlassButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PulseColors.Primary)
                ) {
                    Text("Done", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun PulseNavigationBar(
    selectedTab: MainTab,
    activeDownloadCount: Int,
    onSelectTab: (MainTab) -> Unit
) {
    NavigationBar(
        modifier = Modifier.background(
            Brush.verticalGradient(listOf(PulseColors.SurfaceHighest, PulseColors.SurfaceLow))
        ),
        containerColor = Color.Transparent,
        tonalElevation = 0.dp
    ) {
        listOf(
            Triple(MainTab.HOME, "Home", Icons.Rounded.Home),
            Triple(MainTab.DOWNLOADS, "Downloads", Icons.Rounded.Download),
            Triple(MainTab.SETTINGS, "Settings", Icons.Rounded.Settings)
        ).forEach { (tab, label, icon) ->
            NavigationBarItem(
                selected = tab == selectedTab,
                onClick = { onSelectTab(tab) },
                colors = NavigationBarItemDefaults.colors(indicatorColor = PulseColors.Primary.copy(alpha = 0.24f)),
                icon = {
                    BadgedBox(badge = {
                        if (tab == MainTab.DOWNLOADS && activeDownloadCount > 0) {
                            Badge { Text(activeDownloadCount.toString()) }
                        }
                    }) {
                        Icon(icon, contentDescription = null)
                    }
                },
                label = { Text(label) }
            )
        }
    }
}
