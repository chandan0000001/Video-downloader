package com.chandan.pulsetube.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.chandan.pulsetube.core.model.AudioCodecFormat
import com.chandan.pulsetube.core.model.MediaMode
import com.chandan.pulsetube.core.model.MediaPreview
import com.chandan.pulsetube.core.model.VideoFormatOption
import com.chandan.pulsetube.ui.theme.PulseColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualityPickerSheet(
    preview: MediaPreview,
    initialMode: MediaMode,
    defaultEmbedCover: Boolean,
    onDismiss: () -> Unit,
    onConfirmDownload: (
        mode: MediaMode,
        videoFormat: VideoFormatOption?,
        audioCodec: AudioCodecFormat,
        audioBitrate: Int,
        embedCoverArt: Boolean,
        selectedPlaylistIndices: Set<Int>,
        selectedCarouselIndices: Set<Int>
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedMode by remember(preview.canonicalUrl) {
        mutableStateOf(if (preview.videoFormats.isEmpty()) MediaMode.AUDIO else initialMode)
    }
    var selectedVideo by remember(preview.canonicalUrl) {
        mutableStateOf(
            preview.videoFormats.firstOrNull { it.height <= 1080 } ?: preview.videoFormats.firstOrNull()
        )
    }
    var selectedCodec by remember(preview.canonicalUrl) { mutableStateOf(AudioCodecFormat.MP3) }
    var selectedBitrate by remember(preview.canonicalUrl) { mutableIntStateOf(320) }
    var embedCover by remember(preview.canonicalUrl) { mutableStateOf(defaultEmbedCover) }
    var selectedPlaylistIndices by remember(preview.canonicalUrl) {
        mutableStateOf(preview.playlistEntries.take(5).map { it.index }.toSet())
    }
    var selectedCarouselIndices by remember(preview.canonicalUrl) {
        mutableStateOf(preview.carouselItems.map { it.index }.toSet())
    }

    val selectedCarousel = remember(preview.carouselItems, selectedCarouselIndices) {
        preview.carouselItems.filter { it.index in selectedCarouselIndices }
    }
    val hasMultipleCarousel = preview.carouselItems.size > 1
    val isMixedCarousel = preview.carouselItems.any { it.isVideo } && preview.carouselItems.any { !it.isVideo }
    val isPhotoOnly = preview.videoFormats.isEmpty() && preview.carouselItems.isNotEmpty() &&
        preview.carouselItems.all { !it.isVideo }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = PulseColors.SurfaceLow,
        contentColor = PulseColors.OnSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            // Media Preview Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(126.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PulseColors.SurfaceHigh)
                ) {
                    if (!preview.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = preview.thumbnailUrl,
                            contentDescription = preview.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.78f)
                    ) {
                        Text(
                            text = preview.durationText,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preview.title,
                        color = PulseColors.OnSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = preview.uploader,
                        color = PulseColors.OnSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (preview.usedLocalCookies) {
                        Spacer(modifier = Modifier.height(5.dp))
                        Surface(
                            shape = CircleShape,
                            color = PulseColors.SuccessContainer
                        ) {
                            Text(
                                text = "Unlocked via local session",
                                color = PulseColors.OnSuccessContainer,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (isPhotoOnly && !hasMultipleCarousel) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.Secondary.copy(alpha = 0.35f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Original HD Photo Ready",
                            color = PulseColors.OnSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Saved directly in original resolution to Pictures/PulseTube.",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                }
            } else if (hasMultipleCarousel && (selectedMode == MediaMode.VIDEO || isPhotoOnly)) {
                val vidCount = selectedCarousel.count { it.isVideo }
                val imgCount = selectedCarousel.count { !it.isVideo }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (isMixedCarousel) PulseColors.Primary.copy(alpha = 0.5f) else PulseColors.Secondary.copy(alpha = 0.4f)
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = if (isMixedCarousel) "Mixed Media Carousel" else "Multi-Item Post (${preview.carouselItems.size})",
                                    color = PulseColors.OnSurface,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = buildString {
                                        if (vidCount > 0) append("$vidCount Video -> Movies")
                                        if (vidCount > 0 && imgCount > 0) append(" • ")
                                        if (imgCount > 0) append("$imgCount Photo -> Pictures")
                                        if (vidCount == 0 && imgCount == 0) append("Select at least 1 slide")
                                    },
                                    color = PulseColors.Secondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                text = if (selectedCarouselIndices.size == preview.carouselItems.size) "Clear" else "Select All",
                                color = PulseColors.Primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable {
                                    selectedCarouselIndices = if (selectedCarouselIndices.size == preview.carouselItems.size) {
                                        emptySet()
                                    } else {
                                        preview.carouselItems.map { it.index }.toSet()
                                    }
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        preview.carouselItems.forEach { cItem ->
                            val checked = cItem.index in selectedCarouselIndices
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (checked) PulseColors.Primary.copy(alpha = 0.12f) else PulseColors.SurfaceLow)
                                    .clickable {
                                        selectedCarouselIndices = if (checked) {
                                            selectedCarouselIndices - cItem.index
                                        } else {
                                            selectedCarouselIndices + cItem.index
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedCarouselIndices = if (checked) {
                                            selectedCarouselIndices - cItem.index
                                        } else {
                                            selectedCarouselIndices + cItem.index
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = PulseColors.Primary)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(PulseColors.SurfaceHigh)
                                ) {
                                    val thumb = cItem.thumbnailUrl ?: if (!cItem.isVideo) cItem.url else null
                                    if (!thumb.isNullOrBlank()) {
                                        AsyncImage(
                                            model = thumb,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.matchParentSize()
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (cItem.isVideo) "Video Slide #${cItem.index + 1}" else "Photo Slide #${cItem.index + 1}",
                                        color = PulseColors.OnSurface,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (cItem.isVideo) "Saves to Movies/PulseTube (MP4)" else "Saves to Pictures/PulseTube (HD)",
                                        color = PulseColors.OnSurfaceVariant,
                                        fontSize = 11.sp
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (cItem.isVideo) PulseColors.PrimaryContainer else PulseColors.SecondaryContainer
                                ) {
                                    Text(
                                        text = if (cItem.isVideo) "VIDEO" else "PHOTO",
                                        color = if (cItem.isVideo) PulseColors.OnPrimaryContainer else PulseColors.OnSecondaryContainer,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        if (preview.videoFormats.isNotEmpty() && preview.audioBitrates.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Extract Audio Only (MP3 / M4A) instead ->",
                                color = PulseColors.Secondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clickable { selectedMode = MediaMode.AUDIO }
                                    .padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            } else {
                // Segmented Mode Toggle (Video MP4 vs Audio MP3/M4A/WAV)
                if (preview.videoFormats.isNotEmpty() && preview.audioBitrates.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = PulseColors.SurfaceCard,
                        border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                    ) {
                        Row(modifier = Modifier.padding(4.dp)) {
                            ModePillTab(
                                modifier = Modifier.weight(1f),
                                selected = selectedMode == MediaMode.VIDEO,
                                icon = Icons.Rounded.SmartDisplay,
                                label = "Video (MP4)",
                                onClick = { selectedMode = MediaMode.VIDEO }
                            )
                            ModePillTab(
                                modifier = Modifier.weight(1f),
                                selected = selectedMode == MediaMode.AUDIO,
                                icon = Icons.Rounded.MusicNote,
                                label = "Audio (MP3/M4A)",
                                onClick = { selectedMode = MediaMode.AUDIO }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                // Animated content transition between Video & Audio selectors
                AnimatedContent(
                    targetState = selectedMode,
                    transitionSpec = {
                        val dir = if (targetState == MediaMode.AUDIO) 1 else -1
                        (slideInHorizontally(tween(240)) { dir * it / 4 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(200)) { -dir * it / 4 } + fadeOut(tween(180)))
                    },
                    label = "modeSwitch"
                ) { mode ->
                    if (mode == MediaMode.VIDEO) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Select Resolution",
                                    color = PulseColors.OnSurface,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = PulseColors.PrimaryContainer
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoAwesome,
                                            contentDescription = null,
                                            tint = PulseColors.OnPrimaryContainer,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "FFmpeg Auto-Merge",
                                            color = PulseColors.OnPrimaryContainer,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))

                            preview.videoFormats.forEach { option ->
                                val isSelected = selectedVideo?.resolution == option.resolution
                                val borderColor by animateColorAsState(
                                    targetValue = if (isSelected) PulseColors.Primary else PulseColors.OutlineVariant,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "optBorder"
                                )
                                val bgColor by animateColorAsState(
                                    targetValue = if (isSelected) PulseColors.Primary.copy(alpha = 0.14f) else PulseColors.SurfaceCard,
                                    label = "optBg"
                                )
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { selectedVideo = option },
                                    shape = RoundedCornerShape(14.dp),
                                    color = bgColor,
                                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = option.label,
                                                    color = PulseColors.OnSurface,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                if (option.badge != null) {
                                                    Spacer(modifier = Modifier.width(7.dp))
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = PulseColors.SecondaryContainer
                                                    ) {
                                                        Text(
                                                            text = option.badge,
                                                            color = PulseColors.OnSecondaryContainer,
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = option.techDetail,
                                                color = PulseColors.OnSurfaceVariant,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = option.estimatedSizeText,
                                                color = PulseColors.OnSurfaceVariant,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            if (isSelected) {
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = "Selected",
                                                    tint = PulseColors.Secondary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Column {
                            Text(
                                text = "Format",
                                color = PulseColors.OnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AudioCodecFormat.entries.forEach { codec ->
                                    val isSel = selectedCodec == codec
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { selectedCodec = codec },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isSel) PulseColors.Primary.copy(alpha = 0.2f) else PulseColors.SurfaceCard,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSel) PulseColors.Primary else PulseColors.OutlineVariant
                                        )
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = codec.label,
                                                color = if (isSel) Color.White else PulseColors.OnSurfaceVariant,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Bitrate",
                                color = PulseColors.OnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            preview.audioBitrates.forEach { br ->
                                val isSel = selectedBitrate == br.bitrateKbps
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { selectedBitrate = br.bitrateKbps },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSel) PulseColors.Primary.copy(alpha = 0.14f) else PulseColors.SurfaceCard,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSel) PulseColors.Primary else PulseColors.OutlineVariant
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = br.label,
                                            color = PulseColors.OnSurface,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = br.estimatedSizeText,
                                                color = PulseColors.OnSurfaceVariant,
                                                fontSize = 12.sp
                                            )
                                            if (isSel) {
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    tint = PulseColors.Secondary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = PulseColors.SurfaceCard,
                                border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "Embed Cover Art",
                                            color = PulseColors.OnSurface,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Write album thumbnail & tags into MP3/M4A",
                                            color = PulseColors.OnSurfaceVariant,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Switch(
                                        checked = embedCover,
                                        onCheckedChange = { embedCover = it },
                                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = PulseColors.Primary)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (preview.isPlaylist && preview.playlistEntries.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Playlist Tracks (${selectedPlaylistIndices.size}/${preview.playlistEntries.size})",
                        color = PulseColors.OnSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (selectedPlaylistIndices.size == preview.playlistEntries.size) "Clear All" else "Select All",
                        color = PulseColors.Secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            selectedPlaylistIndices = if (selectedPlaylistIndices.size == preview.playlistEntries.size) {
                                emptySet()
                            } else {
                                preview.playlistEntries.map { it.index }.toSet()
                            }
                        }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                preview.playlistEntries.forEach { entry ->
                    val checked = entry.index in selectedPlaylistIndices
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedPlaylistIndices = if (checked) {
                                    selectedPlaylistIndices - entry.index
                                } else {
                                    selectedPlaylistIndices + entry.index
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = {
                                selectedPlaylistIndices = if (checked) {
                                    selectedPlaylistIndices - entry.index
                                } else {
                                    selectedPlaylistIndices + entry.index
                                }
                            },
                            colors = CheckboxDefaults.colors(checkedColor = PulseColors.Primary)
                        )
                        Text(
                            text = "${entry.index + 1}. ${entry.title}",
                            color = PulseColors.OnSurface,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = entry.durationText,
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Primary Gradient CTA Button
            PressScaleBox(
                onClick = {
                    if (hasMultipleCarousel && selectedCarouselIndices.isEmpty() && selectedMode == MediaMode.VIDEO) {
                        return@PressScaleBox
                    }
                    val effectiveMode = if (isPhotoOnly) MediaMode.VIDEO else selectedMode
                    onConfirmDownload(
                        effectiveMode,
                        selectedVideo,
                        selectedCodec,
                        selectedBitrate,
                        embedCover,
                        selectedPlaylistIndices,
                        selectedCarouselIndices
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(PulseColors.Primary, Color(0xFF5A45FF), PulseColors.Secondary)
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                preview.isPlaylist -> "Queue Selected (${selectedPlaylistIndices.size}) to Device"
                                hasMultipleCarousel && selectedMode == MediaMode.VIDEO -> "Download Selected (${selectedCarouselIndices.size}) to Device"
                                else -> "Download to Device"
                            },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModePillTab(
    modifier: Modifier,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) PulseColors.Primary else Color.Transparent,
        label = "tabBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) Color.White else PulseColors.OnSurfaceVariant,
        label = "tabFg"
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
