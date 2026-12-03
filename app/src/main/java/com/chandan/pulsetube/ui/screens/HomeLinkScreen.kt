package com.chandan.pulsetube.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.chandan.pulsetube.R
import com.chandan.pulsetube.ui.PulseUiState
import com.chandan.pulsetube.ui.components.GlassButton
import com.chandan.pulsetube.ui.components.PulseTubeHeader
import com.chandan.pulsetube.ui.theme.PulseColors
import kotlinx.coroutines.launch

@Composable
fun HomeLinkScreen(
    uiState: PulseUiState,
    onPrivacyClick: () -> Unit,
    onLinkChange: (String) -> Unit,
    onPasteClipboard: (String?) -> Unit,
    onSubmitLink: () -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val validation = uiState.urlValidation
    val canSubmit = validation.isValid && !uiState.isBusyExtracting
    val submit = {
        if (canSubmit) {
            keyboard?.hide()
            onSubmitLink()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(PulseColors.Surface).verticalScroll(rememberScrollState())
    ) {
        PulseTubeHeader(onPrivacyClick = onPrivacyClick)

        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(18.dp),
            color = PulseColors.SurfaceCard,
            border = BorderStroke(1.dp, PulseColors.OutlineVariant)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1.5f).padding(start = 14.dp, top = 14.dp, bottom = 14.dp)) {
                    Text("Download media", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(4.dp))
                    Text("YouTube, Instagram, and X", style = MaterialTheme.typography.bodySmall)
                }
                Image(
                    painter = painterResource(R.drawable.pulsetube_media_art),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.weight(1f).padding(6.dp).height(88.dp).clip(RoundedCornerShape(12.dp))
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            shape = RoundedCornerShape(20.dp),
            color = PulseColors.SurfaceCard,
            border = BorderStroke(1.dp, PulseColors.OutlineVariant)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = uiState.linkInput,
                    onValueChange = onLinkChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Media link") },
                    placeholder = { Text("https://…") },
                    leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.linkInput.isNotEmpty()) {
                            IconButton(onClick = { onLinkChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear link")
                            }
                        }
                    },
                    supportingText = {
                        if (validation.message.isNotBlank()) Text(validation.message)
                    },
                    isError = validation.message.isNotBlank() && !validation.isValid,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() })
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassButton(
                        outlined = true,
                        modifier = Modifier.weight(1f).height(48.dp),
                        onClick = {
                            scope.launch {
                                val clip = clipboard.getClipEntry()?.clipData
                                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                                keyboard?.hide()
                                onPasteClipboard(text)
                            }
                        }
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Paste link")
                    }
                    GlassButton(
                        onClick = submit,
                        enabled = canSubmit,
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Find media")
                    }
                }
            }
        }
    }
}
