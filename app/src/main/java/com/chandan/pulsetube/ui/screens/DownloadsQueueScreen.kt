package com.chandan.pulsetube.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.chandan.pulsetube.core.model.DownloadRecord
import com.chandan.pulsetube.core.model.DownloadStage
import com.chandan.pulsetube.ui.components.DeleteWarningDialog
import com.chandan.pulsetube.ui.components.PressScaleBox
import com.chandan.pulsetube.ui.components.PulseTubeHeader
import com.chandan.pulsetube.ui.components.PulsingDot
import com.chandan.pulsetube.ui.theme.PulseColors

private data class DownloadDeletePrompt(
    val records: List<DownloadRecord>,
    val hasCompletedFiles: Boolean
)

@Composable
fun DownloadsQueueScreen(
    downloads: List<DownloadRecord>,
    onPrivacyClick: () -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (DownloadRecord) -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onDeleteMultiple: (Set<String>, Boolean) -> Unit,
    onPlay: (DownloadRecord) -> Unit,
    onShare: (DownloadRecord) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val activeItems = remember(downloads) { downloads.filter { !it.stage.isTerminal } }
    val completedItems = remember(downloads) { downloads.filter { it.stage == DownloadStage.COMPLETED } }
    val failedOrCancelled = remember(downloads) {
        downloads.filter { it.stage == DownloadStage.FAILED || it.stage == DownloadStage.CANCELLED }
    }

    var selectedSegment by remember { mutableIntStateOf(if (activeItems.isNotEmpty()) 0 else 1) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var deletePrompt by remember { mutableStateOf<DownloadDeletePrompt?>(null) }
    var deleteDeviceFilesChecked by remember { mutableStateOf(false) }

    val activeSpeedText = remember(activeItems) {
        if (activeItems.isEmpty()) null
        else activeItems.firstOrNull { it.speedText.isNotBlank() }?.speedText ?: "${activeItems.size} active"
    }

    val currentSelectableItems = if (selectedSegment == 0) failedOrCancelled else completedItems
    val inMultiSelect = selectedIds.isNotEmpty()

    LaunchedEffect(downloads, selectedSegment) {
        val validIds = currentSelectableItems.map { it.id }.toSet()
        val pruned = selectedIds.intersect(validIds)
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    fun requestDelete(records: List<DownloadRecord>) {
        if (records.isEmpty()) return
        deleteDeviceFilesChecked = false
        deletePrompt = DownloadDeletePrompt(
            records = records,
            hasCompletedFiles = records.any { it.stage == DownloadStage.COMPLETED && !it.savedUriString.isNullOrBlank() }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.Surface),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        item {
            PulseTubeHeader(
                onPrivacyClick = onPrivacyClick,
                activeSpeedText = activeSpeedText
            )
        }

        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Downloads",
                        color = PulseColors.OnSurface,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (currentSelectableItems.isNotEmpty() && !inMultiSelect) {
                        Text(
                            text = "Hold item to multi-select",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Row(modifier = Modifier.padding(4.dp)) {
                        QueueTabButton(
                            modifier = Modifier.weight(1f),
                            label = "Active (${activeItems.size})",
                            selected = selectedSegment == 0,
                            onClick = {
                                selectedSegment = 0
                                selectedIds = emptySet()
                            }
                        )
                        QueueTabButton(
                            modifier = Modifier.weight(1f),
                            label = "Completed (${completedItems.size})",
                            selected = selectedSegment == 1,
                            onClick = {
                                selectedSegment = 1
                                selectedIds = emptySet()
                            }
                        )
                    }
                }

                if (inMultiSelect) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = PulseColors.PrimaryContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, PulseColors.Primary.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${selectedIds.size} selected",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    selectedIds = if (selectedIds.size == currentSelectableItems.size) {
                                        emptySet()
                                    } else {
                                        currentSelectableItems.map { it.id }.toSet()
                                    }
                                }) {
                                    Text(
                                        text = if (selectedIds.size == currentSelectableItems.size) "None" else "All",
                                        color = PulseColors.Secondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                TextButton(onClick = {
                                    val targets = currentSelectableItems.filter { it.id in selectedIds }
                                    requestDelete(targets)
                                }) {
                                    Text(
                                        text = "Delete",
                                        color = PulseColors.Error,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                IconButton(
                                    onClick = { selectedIds = emptySet() },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Cancel selection",
                                        tint = PulseColors.OnSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
            }
        }

        if (selectedSegment == 0) {
            if (activeItems.isEmpty() && failedOrCancelled.isEmpty()) {
                item {
                    EmptyQueueCard(
                        title = "No active downloads",
                        subtitle = "Paste or share any YouTube, Instagram, or X link to download straight onto your device."
                    )
                }
            } else {
                items(activeItems, key = { it.id }) { item ->
                    ActiveDownloadCard(item = item, onCancel = { onCancel(item.id) })
                }
                if (failedOrCancelled.isNotEmpty()) {
                    item {
                        Text(
                            text = "Stopped / Needs Attention",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                    items(failedOrCancelled, key = { it.id }) { item ->
                        val isSelected = item.id in selectedIds
                        FailedDownloadCard(
                            item = item,
                            inMultiSelect = inMultiSelect,
                            isSelected = isSelected,
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedIds = selectedIds + item.id
                            },
                            onToggleSelect = {
                                selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                            },
                            onRetry = { onRetry(item) },
                            onDelete = { requestDelete(listOf(item)) }
                        )
                    }
                }
            }
        } else {
            if (completedItems.isEmpty()) {
                item {
                    EmptyQueueCard(
                        title = "No saved files yet",
                        subtitle = "Finished MP4 videos and MP3/M4A tracks will appear here with instant Play & Share controls."
                    )
                }
            } else {
                items(completedItems, key = { it.id }) { item ->
                    val isSelected = item.id in selectedIds
                    CompletedDownloadCard(
                        item = item,
                        inMultiSelect = inMultiSelect,
                        isSelected = isSelected,
                        onLongPress = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            selectedIds = selectedIds + item.id
                        },
                        onToggleSelect = {
                            selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                        },
                        onPlay = { onPlay(item) },
                        onShare = { onShare(item) },
                        onDelete = { requestDelete(listOf(item)) }
                    )
                }
            }
        }
    }

    val prompt = deletePrompt
    if (prompt != null) {
        val count = prompt.records.size
        val title = if (count == 1) "Delete Download?" else "Delete $count Downloads?"
        val message = if (count == 1) {
            "Remove \"${prompt.records.first().title}\" from your downloads list?"
        } else {
            "Remove $count selected downloads from your downloads list?"
        }
        DeleteWarningDialog(
            title = title,
            message = message,
            showDeleteFileCheckbox = prompt.hasCompletedFiles,
            deleteFilesChecked = deleteDeviceFilesChecked,
            onDeleteFilesCheckedChange = { deleteDeviceFilesChecked = it },
            onConfirm = {
                val ids = prompt.records.map { it.id }.toSet()
                if (ids.size == 1) {
                    onDelete(ids.first(), deleteDeviceFilesChecked)
                } else {
                    onDeleteMultiple(ids, deleteDeviceFilesChecked)
                }
                selectedIds = emptySet()
                deletePrompt = null
            },
            onDismiss = { deletePrompt = null }
        )
    }
}

@Composable
private fun QueueTabButton(
    modifier: Modifier,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) PulseColors.Primary else Color.Transparent
    ) {
        Box(
            modifier = Modifier.padding(vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (selected) Color.White else PulseColors.OnSurfaceVariant,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun ActiveDownloadCard(
    item: DownloadRecord,
    onCancel: () -> Unit
) {
    val animatedProgress by animateFloatAsState(
        targetValue = (item.progressPercent / 100f).coerceIn(0f, 1f),
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "dlProgress"
    )
    val stage = item.stage

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        color = PulseColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (stage == DownloadStage.MERGING_FFMPEG) PulseColors.Secondary.copy(alpha = 0.55f)
            else PulseColors.Primary.copy(alpha = 0.4f)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PulseColors.SurfaceHigh)
                ) {
                    if (!item.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.thumbnailUrl,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${item.platform.displayName} • ${item.qualityTag}",
                        color = PulseColors.Secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.title,
                        color = PulseColors.OnSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onCancel) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cancel",
                        tint = PulseColors.Error
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Smooth animated gradient progress bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(CircleShape)
                    .background(PulseColors.SurfaceHighest)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedProgress.coerceAtLeast(0.03f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(PulseColors.Primary, PulseColors.Secondary)
                            )
                        )
                )
            }

            Spacer(modifier = Modifier.height(9.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(
                        color = if (stage == DownloadStage.MERGING_FFMPEG) PulseColors.Secondary else PulseColors.Primary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AnimatedContent(
                        targetState = stage.label,
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                        label = "stageMorph"
                    ) { label ->
                        Text(
                            text = label,
                            color = PulseColors.OnSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                val meta = buildString {
                    if (item.speedText.isNotBlank()) append("${item.speedText} • ")
                    append("${item.progressPercent.toInt()}%")
                }
                Text(
                    text = meta,
                    color = PulseColors.OnSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompletedDownloadCard(
    item: DownloadRecord,
    inMultiSelect: Boolean,
    isSelected: Boolean,
    onLongPress: () -> Unit,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (inMultiSelect) onToggleSelect() else onPlay() },
                onLongClick = onLongPress
            ),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) PulseColors.PrimaryContainer.copy(alpha = 0.35f) else PulseColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (isSelected) PulseColors.Primary else PulseColors.OutlineVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (inMultiSelect) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                    contentDescription = null,
                    tint = if (isSelected) PulseColors.Secondary else PulseColors.OnSurfaceVariant,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(22.dp)
                )
            }

            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(PulseColors.SurfaceHigh)
            ) {
                if (!item.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = PulseColors.OnSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${item.qualityTag} • ${item.fileSizeText}",
                    color = PulseColors.Secondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = item.savedFolderLabel,
                    color = PulseColors.OnSuccessContainer,
                    fontSize = 11.sp
                )
            }

            if (!inMultiSelect) {
                val primaryIcon = when {
                    item.savedItems.size > 1 ||
                        item.formatLabel.equals("Album", true) ||
                        item.formatLabel.equals("Mixed", true) -> Icons.Rounded.PhotoLibrary
                    item.formatLabel.equals("Photo", true) -> Icons.Rounded.Image
                    item.formatLabel.uppercase() in setOf("MP3", "M4A", "WAV") -> Icons.Rounded.MusicNote
                    else -> Icons.Rounded.PlayArrow
                }
                PressScaleBox(onClick = onPlay) {
                    Surface(shape = CircleShape, color = PulseColors.Primary.copy(alpha = 0.18f)) {
                        Icon(
                            imageVector = primaryIcon,
                            contentDescription = if (item.savedItems.size > 1) "View Album" else "Open",
                            tint = PulseColors.Primary,
                            modifier = Modifier.padding(8.dp).size(18.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                PressScaleBox(onClick = onShare) {
                    Surface(shape = CircleShape, color = PulseColors.Secondary.copy(alpha = 0.16f)) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share",
                            tint = PulseColors.Secondary,
                            modifier = Modifier.padding(8.dp).size(18.dp)
                        )
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remove entry",
                        tint = PulseColors.OnSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FailedDownloadCard(
    item: DownloadRecord,
    inMultiSelect: Boolean,
    isSelected: Boolean,
    onLongPress: () -> Unit,
    onToggleSelect: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (inMultiSelect) onToggleSelect() },
                onLongClick = onLongPress
            ),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) PulseColors.PrimaryContainer.copy(alpha = 0.35f) else PulseColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (isSelected) PulseColors.Primary else PulseColors.Error.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (inMultiSelect) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                    contentDescription = null,
                    tint = if (isSelected) PulseColors.Secondary else PulseColors.OnSurfaceVariant,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = PulseColors.OnSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = item.errorMessage ?: item.stage.label,
                    color = PulseColors.OnErrorContainer,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!inMultiSelect) {
                IconButton(onClick = onRetry) {
                    Icon(imageVector = Icons.Rounded.Refresh, contentDescription = "Retry", tint = PulseColors.Secondary)
                }
                IconButton(onClick = onDelete) {
                    Icon(imageVector = Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = PulseColors.OnSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun EmptyQueueCard(title: String, subtitle: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(18.dp),
        color = PulseColors.SurfaceCard,
        border = BorderStroke(1.dp, PulseColors.OutlineVariant)
    ) {
        Column(modifier = Modifier.padding(24.dp)) {
            Text(text = title, color = PulseColors.OnSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = subtitle, color = PulseColors.OnSurfaceVariant, fontSize = 12.sp)
        }
    }
}
