package com.chandan.pulsetube.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.chandan.pulsetube.core.model.MediaMode
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.core.model.SearchResultItem
import com.chandan.pulsetube.ui.InputMode
import com.chandan.pulsetube.ui.PulseUiState
import com.chandan.pulsetube.ui.components.PressScaleBox
import com.chandan.pulsetube.ui.components.PulseTubeHeader
import com.chandan.pulsetube.ui.components.ShimmerLoadingCard
import com.chandan.pulsetube.ui.theme.PulseColors

@Composable
fun HomeSearchScreen(
    uiState: PulseUiState,
    recentSearches: List<SearchResultItem>,
    onSetInputMode: (InputMode) -> Unit,
    onQueryChange: (String) -> Unit,
    onPasteClipboard: (String?) -> Unit,
    onSubmitQuery: () -> Unit,
    onSelectPlatform: (MediaPlatform) -> Unit,
    onQuickSelectItem: (SearchResultItem, MediaMode) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val displayItems = uiState.searchResults.ifEmpty { recentSearches }
    val isShowingSearch = uiState.searchResults.isNotEmpty()
    val isUrlMode = uiState.inputMode == InputMode.URL
    val canSubmit = if (isUrlMode) {
        uiState.queryInput.isNotBlank() && uiState.urlValidation.isValid && !uiState.isBusyExtracting
    } else {
        uiState.queryInput.isNotBlank() && !uiState.isBusyExtracting
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.Surface),
        contentPadding = PaddingValues(bottom = 110.dp)
    ) {
        item {
            PulseTubeHeader(rightBadgeText = "On-Device • Unlimited")
        }

        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                // Hero Input Card with explicit URL-only vs Song Search switch
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        // Mode Segmented Bar
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = PulseColors.SurfaceLow,
                            border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                        ) {
                            Row(modifier = Modifier.padding(3.dp)) {
                                InputModePill(
                                    modifier = Modifier.weight(1f),
                                    selected = isUrlMode,
                                    icon = Icons.Rounded.Link,
                                    label = "Paste URL",
                                    onClick = { onSetInputMode(InputMode.URL) }
                                )
                                InputModePill(
                                    modifier = Modifier.weight(1f),
                                    selected = !isUrlMode,
                                    icon = Icons.Rounded.Search,
                                    label = "Song Search",
                                    onClick = { onSetInputMode(InputMode.SEARCH) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedTextField(
                            value = uiState.queryInput,
                            onValueChange = onQueryChange,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    text = if (isUrlMode) {
                                        "https://youtube.com/... or instagram.com/... or x.com/..."
                                    } else {
                                        "Type song, artist, or video name…"
                                    },
                                    color = PulseColors.OnSurfaceVariant,
                                    fontSize = 13.sp
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isUrlMode) Icons.Rounded.Link else Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = if (isUrlMode && uiState.urlValidation.isValid) PulseColors.Success else PulseColors.Secondary
                                )
                            },
                            trailingIcon = {
                                if (uiState.queryInput.isNotEmpty()) {
                                    IconButton(onClick = { onQueryChange("") }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Clear",
                                            tint = PulseColors.OnSurfaceVariant
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(
                                imeAction = if (isUrlMode) ImeAction.Done else ImeAction.Search,
                                keyboardType = if (isUrlMode) KeyboardType.Uri else KeyboardType.Text
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (canSubmit) {
                                        keyboard?.hide()
                                        onSubmitQuery()
                                    }
                                },
                                onSearch = {
                                    if (canSubmit) {
                                        keyboard?.hide()
                                        onSubmitQuery()
                                    }
                                }
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = when {
                                    isUrlMode && uiState.queryInput.isNotBlank() && uiState.urlValidation.isValid -> PulseColors.Success
                                    isUrlMode && uiState.queryInput.isNotBlank() && !uiState.urlValidation.isValid -> PulseColors.Error
                                    else -> PulseColors.Primary
                                },
                                unfocusedBorderColor = when {
                                    isUrlMode && uiState.queryInput.isNotBlank() && uiState.urlValidation.isValid -> PulseColors.Success.copy(alpha = 0.7f)
                                    isUrlMode && uiState.queryInput.isNotBlank() && !uiState.urlValidation.isValid -> PulseColors.Error.copy(alpha = 0.7f)
                                    else -> PulseColors.OutlineVariant
                                },
                                focusedContainerColor = PulseColors.SurfaceLow,
                                unfocusedContainerColor = PulseColors.SurfaceLow,
                                focusedTextColor = PulseColors.OnSurface,
                                unfocusedTextColor = PulseColors.OnSurface
                            )
                        )

                        // Live URL validation indicator BEFORE clicking Fetch
                        AnimatedVisibility(
                            visible = isUrlMode && uiState.urlValidation.message.isNotBlank(),
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            val ok = uiState.urlValidation.isValid
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp, start = 4.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (ok) PulseColors.Success else PulseColors.Error,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = uiState.urlValidation.message,
                                    color = if (ok) PulseColors.OnSuccessContainer else PulseColors.OnErrorContainer,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PressScaleBox(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val clip = clipboard.getText()?.text
                                    keyboard?.hide()
                                    onPasteClipboard(clip)
                                }
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                    shape = RoundedCornerShape(13.dp),
                                    color = PulseColors.SurfaceHigh,
                                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentPaste,
                                            contentDescription = null,
                                            tint = PulseColors.Secondary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Paste URL",
                                            color = PulseColors.OnSurface,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }

                            PressScaleBox(
                                modifier = Modifier
                                    .weight(1f)
                                    .alpha(if (canSubmit) 1f else 0.45f),
                                onClick = {
                                    if (canSubmit) {
                                        keyboard?.hide()
                                        onSubmitQuery()
                                    }
                                }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                colors = if (canSubmit) {
                                                    listOf(PulseColors.Primary, Color(0xFF5D46FF))
                                                } else {
                                                    listOf(PulseColors.SurfaceHigh, PulseColors.SurfaceHigh)
                                                }
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = if (isUrlMode) Icons.Rounded.Link else Icons.Rounded.Search,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (isUrlMode) "Fetch Media" else "Search",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 4-Pill Platform Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlatformChip(
                        label = "YouTube",
                        icon = Icons.Rounded.SmartDisplay,
                        accent = Color(0xFFFF4D4D),
                        selected = uiState.selectedSearchPlatform == MediaPlatform.YOUTUBE,
                        onClick = { onSelectPlatform(MediaPlatform.YOUTUBE) }
                    )
                    PlatformChip(
                        label = "YT Music",
                        icon = Icons.Rounded.MusicNote,
                        accent = PulseColors.Secondary,
                        selected = uiState.selectedSearchPlatform == MediaPlatform.YOUTUBE_MUSIC,
                        onClick = { onSelectPlatform(MediaPlatform.YOUTUBE_MUSIC) }
                    )
                    PlatformChip(
                        label = "Instagram",
                        icon = Icons.Rounded.PhotoCamera,
                        accent = PulseColors.Magenta,
                        selected = uiState.selectedSearchPlatform == MediaPlatform.INSTAGRAM,
                        onClick = { onSelectPlatform(MediaPlatform.INSTAGRAM) }
                    )
                    PlatformChip(
                        label = "X",
                        icon = Icons.Rounded.Tag,
                        accent = Color.White,
                        selected = uiState.selectedSearchPlatform == MediaPlatform.TWITTER,
                        onClick = { onSelectPlatform(MediaPlatform.TWITTER) }
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Share-to-Download Tip Banner
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = PulseColors.SurfaceLow,
                    border = BorderStroke(1.dp, PulseColors.Primary.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.IosShare,
                            contentDescription = null,
                            tint = PulseColors.Secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Tip: Share any video directly from YouTube, IG, or X to PulseTube",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                }

                // Animated Shimmer when analyzing link/search
                AnimatedVisibility(
                    visible = uiState.isBusyExtracting,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(14.dp))
                        ShimmerLoadingCard(statusText = uiState.busyStatusText)
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isShowingSearch) "Search Results" else "Recent Searches",
                        color = PulseColors.OnSurface,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isShowingSearch) "${displayItems.size} found" else "Local search history",
                        color = PulseColors.OnSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        if (displayItems.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = PulseColors.SurfaceCard,
                    border = BorderStroke(1.dp, PulseColors.OutlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Ready on your device",
                            color = PulseColors.OnSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Paste a validated YouTube, Instagram, or X URL above — or switch to Song Search. Everything runs locally on your phone.",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        } else {
            items(displayItems, key = { "${it.id}_${it.url}" }) { item ->
                MediaSuggestionRow(
                    item = item,
                    onAudioClick = { onQuickSelectItem(item, MediaMode.AUDIO) },
                    onVideoClick = { onQuickSelectItem(item, MediaMode.VIDEO) }
                )
            }
        }
    }
}

@Composable
private fun InputModePill(
    modifier: Modifier,
    selected: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) PulseColors.Primary else Color.Transparent,
        label = "inputModeBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) Color.White else PulseColors.OnSurfaceVariant,
        label = "inputModeFg"
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(modifier = Modifier.width(5.dp))
        Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PlatformChip(
    label: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) accent.copy(alpha = 0.16f) else PulseColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (selected) accent.copy(alpha = 0.65f) else PulseColors.OutlineVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = accent, modifier = Modifier.size(15.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color = if (selected) Color.White else PulseColors.OnSurface,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun MediaSuggestionRow(
    item: SearchResultItem,
    onAudioClick: () -> Unit,
    onVideoClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp),
        shape = RoundedCornerShape(16.dp),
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
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp),
                    shape = RoundedCornerShape(4.dp),
                    color = Color.Black.copy(alpha = 0.8f)
                ) {
                    Text(
                        text = item.durationText,
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(11.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = PulseColors.OnSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subtitle,
                    color = PulseColors.OnSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(7.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickActionPill(text = "Audio", tint = PulseColors.Secondary, onClick = onAudioClick)
                    QuickActionPill(text = "Video", tint = PulseColors.Primary, onClick = onVideoClick)
                }
            }
        }
    }
}

@Composable
private fun QuickActionPill(text: String, tint: Color, onClick: () -> Unit) {
    PressScaleBox(onClick = onClick) {
        Surface(
            shape = CircleShape,
            color = tint.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, tint.copy(alpha = 0.45f))
        ) {
            Text(
                text = text,
                color = tint,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
            )
        }
    }
}
