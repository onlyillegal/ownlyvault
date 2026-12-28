package com.onlyillegal.reelvault.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.onlyillegal.reelvault.data.db.DownloadStatus
import com.onlyillegal.reelvault.data.db.DownloadTaskEntity
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.UrlUtils
import com.onlyillegal.reelvault.data.share.SharePackCodec
import com.onlyillegal.reelvault.data.share.SharePackItem
import com.onlyillegal.reelvault.ui.components.BentoArrowBadge
import com.onlyillegal.reelvault.ui.components.BentoScreenTitle
import com.onlyillegal.reelvault.ui.components.FormatUtils
import com.onlyillegal.reelvault.ui.components.LocalGlassConfig
import com.onlyillegal.reelvault.ui.components.WhiteActionCircleButton
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultMotion
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick

@Composable
fun AddScreen(
    tasks: List<DownloadTaskEntity>,
    onEnqueue: (url: String, category: VaultCategory) -> Unit,
    onEnqueueGallery: (url: String) -> Unit = {},
    onOpenBulkImport: () -> Unit = {},
    onOpenBrowser: () -> Unit,
    onOpenYouTube: () -> Unit = {},
    onRetry: (DownloadTaskEntity) -> Unit,
    onRefreshAll: () -> Unit = {},
    onDismiss: (DownloadTaskEntity) -> Unit,
    onShowMessage: (String) -> Unit,
    onImportPack: (items: List<SharePackItem>, overrideCategory: VaultCategory?) -> Unit = { _, _ -> }
) {
    val config = LocalGlassConfig.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    var inputVisible by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }
    var requestFocusTick by remember { mutableStateOf(0) }
    var logTask by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var pendingPackItems by remember { mutableStateOf<List<SharePackItem>?>(null) }

    LaunchedEffect(requestFocusTick) {
        if (requestFocusTick > 0 && inputVisible) {
            runCatching {
                focusRequester.requestFocus()
                keyboard?.show()
            }
        }
    }

    val detectedPackCode = remember(urlText) { SharePackCodec.extractPackCode(urlText) }
    val isUrlValid = UrlUtils.extractFirstUrl(urlText) != null
    val activeTasks = remember(tasks) {
        tasks.filter { it.status != DownloadStatus.COMPLETED }
    }

    fun openPackPreview(rawCode: String): Boolean {
        return SharePackCodec.decode(rawCode).fold(
            onSuccess = { items ->
                pendingPackItems = items
                keyboard?.hide()
                true
            },
            onFailure = { err ->
                onShowMessage(err.message ?: "Invalid pack code")
                false
            }
        )
    }

    fun triggerAddLink() {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val clip = clipboard.getText()?.text
        val packCode = SharePackCodec.extractPackCode(clip)
        if (packCode != null) {
            urlText = packCode
            inputVisible = true
            openPackPreview(packCode)
            return
        }
        val foundUrl = UrlUtils.extractFirstUrl(clip)
        if (foundUrl != null) {
            urlText = foundUrl
            inputVisible = true
        } else {
            inputVisible = true
            requestFocusTick++
        }
    }

    fun submitCategory(category: VaultCategory) {
        if (detectedPackCode != null) {
            openPackPreview(detectedPackCode)
            return
        }
        val cleaned = UrlUtils.extractFirstUrl(urlText)
        if (cleaned == null) {
            onShowMessage("Paste a valid link first")
            requestFocusTick++
            return
        }
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onEnqueue(cleaned, category)
        urlText = ""
        inputVisible = false
        keyboard?.hide()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(config.canvasColor)
            .statusBarsPadding()
            .imePadding()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .animateContentSize(animationSpec = VaultMotion.contentSizeSpring),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 114.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "add_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    BentoScreenTitle(
                        title = "ADD",
                        subtitle = "Save links, packs & streams offline",
                        accentColor = VaultColors.PopIndigo,
                        leadingIcon = Icons.Rounded.Add,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .bounceClick(pressedScale = 0.93f, haptic = true) {
                                onRefreshAll()
                            }
                            .clip(CircleShape)
                            .background(VaultColors.PopWhite)
                            .padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh All",
                            tint = VaultColors.DarkInk,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Refresh All",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = VaultColors.DarkInk,
                            maxLines = 1
                        )
                    }
                }
            }

            // 1x4 Full-Width Pop-Color Vertical Bento Stack
            item(key = "bento_tile_browser") {
                // 1) BROWSER (Marigold #F9C952)
                BentoActionCard(
                    title = "BROWSER",
                    subtitle = "Browse & Grab streams",
                    icon = Icons.Rounded.Public,
                    containerColor = VaultColors.PopMarigold,
                    contentColor = VaultColors.DarkInk,
                    subtitleColor = VaultColors.DarkInkMuted,
                    iconBadgeColor = VaultColors.DarkInk.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(124.dp),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenBrowser()
                    }
                )
            }

            item(key = "bento_tile_youtube") {
                // 2) YOUTUBE (Coral #FF6550)
                BentoActionCard(
                    title = "YOUTUBE",
                    subtitle = "Chromeless mode",
                    icon = Icons.Rounded.SmartDisplay,
                    containerColor = VaultColors.PopCoral,
                    contentColor = VaultColors.DarkInk,
                    subtitleColor = VaultColors.DarkInkMuted,
                    iconBadgeColor = VaultColors.DarkInk.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(124.dp),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenYouTube()
                    }
                )
            }

            item(key = "bento_tile_add_link") {
                // 3) ADD LINK (Indigo #6B73FF)
                BentoActionCard(
                    title = "ADD LINK",
                    subtitle = if (inputVisible) "Paste link or RV1:" else "Links, playlists, RV1:",
                    icon = if (inputVisible) Icons.Rounded.ContentPaste else Icons.Rounded.Add,
                    containerColor = VaultColors.PopIndigo,
                    contentColor = VaultColors.LightInk,
                    subtitleColor = Color.White.copy(alpha = 0.84f),
                    iconBadgeColor = Color.White.copy(alpha = 0.20f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(124.dp),
                    onClick = ::triggerAddLink
                )
            }

            item(key = "bento_tile_bulk_import") {
                // 4) BULK IMPORT (Sage #C8D9CE)
                BentoActionCard(
                    title = "BULK IMPORT",
                    subtitle = "Reddit & YouTube presets",
                    icon = Icons.Rounded.LibraryAdd,
                    containerColor = VaultColors.PopSage,
                    contentColor = VaultColors.DarkInk,
                    subtitleColor = VaultColors.DarkInkMuted,
                    iconBadgeColor = VaultColors.DarkInk.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(124.dp),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenBulkImport()
                    }
                )
            }

            // Collapsible URL Input Bar + 1-Tap Category Pop Pills
            item(key = "add_input_drawer") {
                AnimatedVisibility(
                    visible = inputVisible,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaultShapes.BentoCard)
                            .background(VaultColors.CharcoalCard)
                            .border(1.dp, config.specularBorderColor, VaultShapes.BentoCard)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .clip(CircleShape)
                                .background(VaultColors.CharcoalDock)
                                .border(
                                    width = 1.dp,
                                    color = if (isUrlValid) VaultColors.PopSage else config.defaultBorderColor,
                                    shape = CircleShape
                                )
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    if (urlText.isEmpty()) {
                                        Text(
                                            text = "https://...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = VaultColors.SubtleInk
                                        )
                                    }
                                    BasicTextField(
                                        value = urlText,
                                        onValueChange = { urlText = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = VaultColors.LightInk
                                        ),
                                        cursorBrush = SolidColor(VaultColors.PopMarigold),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Uri,
                                            imeAction = ImeAction.Done
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onDone = { keyboard?.hide() }
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(focusRequester)
                                    )
                                }

                                if (urlText.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable { urlText = "" },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Clear",
                                            tint = VaultColors.MutedInk,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                clipboard.getText()?.text?.let { urlText = it.trim() }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentPaste,
                                            contentDescription = "Paste",
                                            tint = VaultColors.PopIceBlue,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        val extractedPreviewUrl = UrlUtils.extractFirstUrl(urlText)
                        if (detectedPackCode != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bounceClick(pressedScale = 0.97f) { openPackPreview(detectedPackCode) }
                                    .clip(VaultShapes.BentoInner)
                                    .background(VaultColors.PopIceBlue)
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "RV1 Pack Code detected · Tap to preview & import",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = VaultColors.DarkInk
                                )
                            }
                        } else if (extractedPreviewUrl != null && UrlUtils.isYouTubePlaylistUrl(extractedPreviewUrl)) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(VaultColors.PopMarigold.copy(alpha = 0.18f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (UrlUtils.isMusicYouTubeUrl(extractedPreviewUrl)) {
                                        "YouTube Music playlist · defaults to Music"
                                    } else {
                                        "YouTube playlist detected · queues all items"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                    color = VaultColors.PopMarigold
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SaveTargetPill(
                                icon = Icons.Rounded.SmartDisplay,
                                contentDescription = "Save to Main Vault",
                                enabled = isUrlValid,
                                activeColor = VaultColors.PopIndigo,
                                activeInk = VaultColors.LightInk,
                                modifier = Modifier.weight(1f),
                                onClick = { submitCategory(VaultCategory.SFW) }
                            )
                            SaveTargetPill(
                                icon = Icons.Rounded.MusicNote,
                                contentDescription = "Save to Music",
                                enabled = isUrlValid,
                                activeColor = VaultColors.PopMarigold,
                                activeInk = VaultColors.DarkInk,
                                modifier = Modifier.weight(1f),
                                onClick = { submitCategory(VaultCategory.MUSIC) }
                            )
                            SaveTargetPill(
                                icon = Icons.Rounded.Lock,
                                contentDescription = "Save privately",
                                enabled = isUrlValid,
                                activeColor = VaultColors.PopCoral,
                                activeInk = VaultColors.DarkInk,
                                modifier = Modifier.weight(1f),
                                onClick = { submitCategory(VaultCategory.NSFW) }
                            )
                            SaveTargetPill(
                                icon = Icons.Rounded.Download,
                                contentDescription = "Save to Gallery",
                                enabled = isUrlValid,
                                activeColor = VaultColors.PopSage,
                                activeInk = VaultColors.DarkInk,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (detectedPackCode != null) {
                                        openPackPreview(detectedPackCode)
                                    } else {
                                        val cleaned = UrlUtils.extractFirstUrl(urlText)
                                        if (cleaned == null) {
                                            onShowMessage("Paste a valid link first")
                                            requestFocusTick++
                                        } else {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onEnqueueGallery(cleaned)
                                            urlText = ""
                                            inputVisible = false
                                            keyboard?.hide()
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }

            if (activeTasks.isNotEmpty()) {
                item(key = "queue_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "QUEUE",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.8.sp,
                                fontSize = 14.sp
                            ),
                            color = VaultColors.LightInk
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(VaultColors.PopIceBlue)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${activeTasks.size}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = VaultColors.DarkInk
                            )
                        }
                    }
                }

                items(activeTasks, key = { it.id }) { task ->
                    DownloadQueueRow(
                        task = task,
                        onRetry = { onRetry(task) },
                        onDismiss = { onDismiss(task) },
                        onViewLog = { logTask = task }
                    )
                }
            }
        }
    }

    // Full Copyable Error Log Modal
    logTask?.let { failed ->
        val fullLogText = failed.errorLog?.takeIf { it.isNotBlank() }
            ?: failed.errorMessage
            ?: "No error details available."
        Dialog(
            onDismissRequest = { logTask = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .clickable(onClick = { logTask = null }),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 20.dp)
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoHero)
                        .background(VaultColors.CharcoalElevated)
                        .border(1.dp, VaultColors.PopCoral.copy(alpha = 0.55f), VaultShapes.BentoHero)
                        .clickable(enabled = false) {}
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "DOWNLOAD ERROR LOG",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.5.sp
                        ),
                        color = VaultColors.PopCoral
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .clip(VaultShapes.BentoInner)
                            .background(VaultColors.CharcoalDock)
                            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoInner)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = fullLogText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            ),
                            color = VaultColors.MutedInk
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .bounceClick(pressedScale = 0.95f) {
                                    clipboard.setText(AnnotatedString(fullLogText))
                                    onShowMessage("Error log copied")
                                }
                                .clip(CircleShape)
                                .background(VaultColors.CharcoalCard)
                                .border(1.dp, config.defaultBorderColor, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    tint = VaultColors.LightInk,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Copy Log",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VaultColors.LightInk
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .bounceClick(pressedScale = 0.95f) {
                                    logTask = null
                                    onRetry(failed)
                                }
                                .clip(CircleShape)
                                .background(VaultColors.PopCoral),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = VaultColors.DarkInk,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Retry",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = VaultColors.DarkInk
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // RV1 Share Pack Preview & Import Dialog
    pendingPackItems?.let { items ->
        Dialog(
            onDismissRequest = { pendingPackItems = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .clickable(onClick = { pendingPackItems = null }),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 22.dp)
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoHero)
                        .background(VaultColors.CharcoalElevated)
                        .border(1.dp, config.specularBorderColor, VaultShapes.BentoHero)
                        .clickable(enabled = false) {}
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (items.size == 1) "Import 1 item from pack?" else "Import ${items.size} items from pack?",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = VaultColors.LightInk
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                            .clip(VaultShapes.BentoInner)
                            .background(VaultColors.CharcoalDock)
                            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoInner)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items.take(12).forEach { packItem ->
                            Text(
                                text = "• ${packItem.title} (${packItem.category.name})",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.MutedInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (items.size > 12) {
                            Text(
                                text = "+${items.size - 12} more items",
                                style = MaterialTheme.typography.labelMedium,
                                color = VaultColors.PopIceBlue
                            )
                        }
                    }
                    Text(
                        text = "Duplicates already in your vault will be skipped.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.SubtleInk
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PackImportTargetButton(
                            label = "Keep original",
                            containerColor = VaultColors.PopWhite,
                            contentColor = VaultColors.DarkInk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                pendingPackItems = null
                                urlText = ""
                                inputVisible = false
                                onImportPack(items, null)
                            }
                        )
                        PackImportTargetButton(
                            label = "Vault",
                            containerColor = VaultColors.PopIndigo,
                            contentColor = VaultColors.LightInk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                pendingPackItems = null
                                urlText = ""
                                inputVisible = false
                                onImportPack(items, VaultCategory.SFW)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PackImportTargetButton(
                            label = "Private",
                            containerColor = VaultColors.PopCoral,
                            contentColor = VaultColors.DarkInk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                pendingPackItems = null
                                urlText = ""
                                inputVisible = false
                                onImportPack(items, VaultCategory.NSFW)
                            }
                        )
                        PackImportTargetButton(
                            label = "Music",
                            containerColor = VaultColors.PopMarigold,
                            contentColor = VaultColors.DarkInk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                pendingPackItems = null
                                urlText = ""
                                inputVisible = false
                                onImportPack(items, VaultCategory.MUSIC)
                            }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .clickable { pendingPackItems = null }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.MutedInk
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BentoActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    subtitleColor: Color,
    iconBadgeColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .bounceClick(pressedScale = 0.96f, haptic = true, onClick = onClick)
            .clip(VaultShapes.BentoHero)
            .background(containerColor)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(iconBadgeColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(26.dp)
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Black,
                    fontSize = 21.sp,
                    lineHeight = 24.sp,
                    letterSpacing = 0.6.sp
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp
                ),
                color = subtitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        BentoArrowBadge(
            size = 38.dp,
            containerColor = VaultColors.PopWhite,
            iconTint = VaultColors.DarkInk
        )
    }
}

@Composable
private fun SaveTargetPill(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    activeColor: Color,
    activeInk: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(52.dp)
            .bounceClick(enabled = enabled, pressedScale = 0.93f, onClick = onClick)
            .clip(RoundedCornerShape(18.dp))
            .background(if (enabled) activeColor else VaultColors.CharcoalDock)
            .border(
                width = 1.dp,
                color = if (enabled) Color.Transparent else VaultColors.CharcoalStrokeSubtle,
                shape = RoundedCornerShape(18.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) activeInk else VaultColors.SubtleInk,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun PackImportTargetButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .bounceClick(pressedScale = 0.95f, onClick = onClick)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DownloadQueueRow(
    task: DownloadTaskEntity,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onViewLog: () -> Unit
) {
    val isFailed = task.status == DownloadStatus.FAILED
    val isNsfw = task.category == VaultCategory.NSFW
    val displayTitle = if (isNsfw) "Private item" else task.title.ifBlank { "${task.platform} item" }
    val pct = (task.progress * 100).toInt().coerceIn(0, 100)
    val stageLabel = if (task.status == DownloadStatus.DOWNLOADING) {
        task.errorMessage?.takeIf { it.isNotBlank() }
    } else {
        null
    }
    val isPostProcessing = task.status == DownloadStatus.DOWNLOADING && (stageLabel != null || pct >= 100)
    val statusText = when (task.status) {
        DownloadStatus.QUEUED -> task.errorMessage?.takeIf { it.isNotBlank() } ?: "Queued"
        DownloadStatus.EXTRACTING -> "Preparing..."
        DownloadStatus.DOWNLOADING -> when {
            stageLabel != null -> stageLabel
            pct >= 100 -> when {
                isNsfw -> "Processing…"
                task.category == VaultCategory.MUSIC -> "Processing audio…"
                else -> "Saving…"
            }
            else -> {
                val eta = FormatUtils.formatEta(task.etaSeconds)
                if (eta.isNotEmpty()) "$pct%  •  $eta" else "$pct%"
            }
        }
        DownloadStatus.FAILED -> task.errorMessage?.take(90) ?: "Failed — tap log"
        DownloadStatus.COMPLETED -> "Saved"
    }

    val cardBg = if (isFailed) VaultColors.PopCoral.copy(alpha = 0.16f) else VaultColors.CharcoalCard
    val borderColor = if (isFailed) VaultColors.PopCoral.copy(alpha = 0.65f) else VaultColors.CharcoalStrokeSubtle

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = VaultMotion.contentSizeSpring)
            .clip(VaultShapes.BentoCard)
            .background(cardBg)
            .border(1.dp, borderColor, VaultShapes.BentoCard)
            .clickable(enabled = isFailed, onClick = onViewLog)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(36.dp),
                contentAlignment = Alignment.Center
            ) {
                when (task.status) {
                    DownloadStatus.QUEUED, DownloadStatus.EXTRACTING -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 2.5.dp,
                            color = VaultColors.PopMarigold,
                            trackColor = Color.White.copy(alpha = 0.10f)
                        )
                    }
                    DownloadStatus.DOWNLOADING -> {
                        if (isPostProcessing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(30.dp),
                                strokeWidth = 2.6.dp,
                                color = VaultColors.PopMarigold,
                                trackColor = Color.White.copy(alpha = 0.12f)
                            )
                        } else {
                            CircularProgressIndicator(
                                progress = { task.progress.coerceIn(0.05f, 1f) },
                                modifier = Modifier.size(30.dp),
                                strokeWidth = 2.6.dp,
                                color = VaultColors.PopSage,
                                trackColor = Color.White.copy(alpha = 0.12f)
                            )
                        }
                    }
                    DownloadStatus.FAILED -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(VaultColors.PopCoral),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Article,
                                contentDescription = "View log",
                                tint = VaultColors.DarkInk,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DownloadStatus.COMPLETED -> Unit
                }
                if (!isFailed) {
                    Icon(
                        imageVector = when (task.category) {
                            VaultCategory.NSFW -> Icons.Rounded.Lock
                            VaultCategory.MUSIC -> Icons.Rounded.MusicNote
                            VaultCategory.SFW -> Icons.Rounded.SmartDisplay
                        },
                        contentDescription = null,
                        tint = VaultColors.LightInk,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = VaultColors.LightInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isFailed) VaultColors.PopCoral else VaultColors.MutedInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isFailed) {
                Spacer(modifier = Modifier.width(6.dp))
                WhiteActionCircleButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Retry",
                    size = 32.dp,
                    iconSize = 17.dp,
                    onClick = onRetry
                )
            }

            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss",
                    tint = VaultColors.MutedInk,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}
