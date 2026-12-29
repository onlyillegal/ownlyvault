package com.onlyillegal.reelvault.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.onlyillegal.reelvault.data.db.BulkPlatform
import com.onlyillegal.reelvault.data.db.BulkPresetEntity
import com.onlyillegal.reelvault.data.db.BulkSourceEntity
import com.onlyillegal.reelvault.data.db.RedditSort
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.BulkImportHelpers
import com.onlyillegal.reelvault.ui.components.GlassConfirmDialog
import com.onlyillegal.reelvault.ui.components.LocalGlassConfig
import com.onlyillegal.reelvault.ui.components.PopTagPill
import com.onlyillegal.reelvault.ui.components.WhiteActionCircleButton
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultMotion
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick
import com.onlyillegal.reelvault.worker.BulkImportWorker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class VaultBadgeStyle(
    val label: String,
    val bgColor: Color,
    val inkColor: Color,
    val icon: ImageVector
)

private fun vaultBadgeStyle(category: VaultCategory): VaultBadgeStyle = when (category) {
    VaultCategory.SFW -> VaultBadgeStyle(
        label = "Vault",
        bgColor = VaultColors.PopIndigo,
        inkColor = VaultColors.LightInk,
        icon = Icons.Rounded.SmartDisplay
    )
    VaultCategory.NSFW -> VaultBadgeStyle(
        label = "Private",
        bgColor = VaultColors.PopCoral,
        inkColor = VaultColors.DarkInk,
        icon = Icons.Rounded.Lock
    )
    VaultCategory.MUSIC -> VaultBadgeStyle(
        label = "Music",
        bgColor = VaultColors.PopMarigold,
        inkColor = VaultColors.DarkInk,
        icon = Icons.Rounded.MusicNote
    )
}

private fun formatLastLoaded(timestamp: Long?): String {
    if (timestamp == null || timestamp <= 0L) return "Never loaded"
    val diffMs = (System.currentTimeMillis() - timestamp).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 1L -> "Loaded just now"
        mins < 60L -> "Loaded ${mins}m ago"
        hours < 24L -> "Loaded ${hours}h ago"
        days < 7L -> "Loaded ${days}d ago"
        else -> {
            val fmt = SimpleDateFormat("MMM d", Locale.US)
            "Loaded ${fmt.format(Date(timestamp))}"
        }
    }
}

/**
 * Manual Bulk Import Presets screen (strictly Reddit + YouTube only, no auto-sync,
 * no Wi-Fi-only toggle). Supports a Presets list view and a per-preset Detail view.
 */
@Composable
fun BulkImportScreen(
    presets: List<BulkPresetEntity>,
    allSources: List<BulkSourceEntity>,
    onBackToAdd: () -> Unit,
    onCreatePreset: (name: String, targetCategory: VaultCategory) -> Unit,
    onUpdatePreset: (id: Long, name: String, targetCategory: VaultCategory) -> Unit,
    onUpdatePresetCategory: (id: Long, targetCategory: VaultCategory) -> Unit,
    onDeletePreset: (id: Long) -> Unit,
    onCreateSource: (
        presetId: Long,
        platform: BulkPlatform,
        handleOrUrl: String,
        displayName: String,
        itemCount: Int,
        redditSort: RedditSort,
        redditVideosOnly: Boolean
    ) -> Unit,
    onUpdateSource: (BulkSourceEntity) -> Unit,
    onDeleteSource: (id: Long) -> Unit,
    onShowMessage: (String) -> Unit,
    onCancelImport: () -> Unit = {}
) {
    val config = LocalGlassConfig.current
    val context = LocalContext.current

    var selectedPresetId by remember { mutableStateOf<Long?>(null) }
    var activePlatformTab by remember { mutableStateOf(BulkPlatform.REDDIT) }

    var showNewPresetDialog by remember { mutableStateOf(false) }
    var editingPreset by remember { mutableStateOf<BulkPresetEntity?>(null) }
    var deletingPreset by remember { mutableStateOf<BulkPresetEntity?>(null) }

    var showAddSourceDialog by remember { mutableStateOf(false) }
    var editingSource by remember { mutableStateOf<BulkSourceEntity?>(null) }
    var deletingSource by remember { mutableStateOf<BulkSourceEntity?>(null) }

    // Observe on-demand BulkImportWorker runs (purely for live status & summary card)
    val workManager = remember(context) { WorkManager.getInstance(context) }
    val workInfos by remember(workManager) {
        workManager.getWorkInfosByTagFlow(BulkImportWorker.TAG_BULK_IMPORT)
    }.collectAsState(initial = emptyList())

    var activeSessionWorkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var reportedWorkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var summaryBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val runningInfos = remember(workInfos) {
        workInfos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    }
    val runningProgressText = remember(runningInfos) {
        runningInfos.firstOrNull()?.progress?.getString(BulkImportWorker.KEY_PROGRESS_TEXT)
    }
    val runningPresetIds = remember(runningInfos, activeSessionWorkIds) {
        val ids = HashSet<Long>()
        runningInfos.forEach { info ->
            val pid = info.progress.getLong(BulkImportWorker.KEY_PRESET_ID, -1L)
            if (pid > 0L) ids.add(pid)
        }
        ids
    }
    var lastTriggeredPresetId by remember { mutableStateOf<Long?>(null) }
    var lastTriggeredSourceId by remember { mutableStateOf<Long?>(null) }

    fun cancelActiveImport() {
        workManager.cancelAllWorkByTag(BulkImportWorker.TAG_BULK_IMPORT)
        lastTriggeredPresetId = null
        lastTriggeredSourceId = null
        onCancelImport()
    }

    LaunchedEffect(workInfos, activeSessionWorkIds) {
        workInfos.forEach { info ->
            val idStr = info.id.toString()
            if (idStr in activeSessionWorkIds && idStr !in reportedWorkIds && info.state.isFinished) {
                reportedWorkIds = reportedWorkIds + idStr
                if (info.state == WorkInfo.State.CANCELLED) {
                    val msg = "Bulk import cancelled"
                    summaryBanner = msg to false
                    return@forEach
                }
                val summary = info.outputData.getString(BulkImportWorker.KEY_RESULT_SUMMARY)
                val added = info.outputData.getInt(BulkImportWorker.KEY_ADDED_COUNT, 0)
                val requested = info.outputData.getInt(BulkImportWorker.KEY_REQUESTED_COUNT, 0)
                val breakdown = info.outputData.getString(BulkImportWorker.KEY_SOURCE_BREAKDOWN)?.takeIf { it.isNotBlank() }
                val failedSources = info.outputData.getInt(BulkImportWorker.KEY_FAILED_SOURCES, 0)
                val isTotalFailureSummary = added == 0 && failedSources > 0
                val displaySummary = when {
                    !summary.isNullOrBlank() &&
                        !isTotalFailureSummary &&
                        requested > 0 &&
                        added < requested &&
                        breakdown != null &&
                        !summary.contains(breakdown) ->
                        "$summary ($breakdown)"
                    !summary.isNullOrBlank() -> summary
                    requested > 0 && added < requested && breakdown != null ->
                        "Queued $added/$requested ($breakdown)"
                    else -> null
                }
                if (!displaySummary.isNullOrBlank()) {
                    val isError = info.state == WorkInfo.State.FAILED || (added == 0 && failedSources > 0)
                    summaryBanner = displaySummary to isError
                    onShowMessage(displaySummary)
                } else if (info.state == WorkInfo.State.FAILED) {
                    val msg = "Bulk import failed — try again"
                    summaryBanner = msg to true
                    onShowMessage(msg)
                }
            }
        }
        if (runningInfos.isEmpty()) {
            lastTriggeredPresetId = null
            lastTriggeredSourceId = null
        }
    }

    val selectedPreset = remember(presets, selectedPresetId) {
        selectedPresetId?.let { id -> presets.firstOrNull { it.id == id } }
    }

    LaunchedEffect(selectedPresetId, presets) {
        if (selectedPresetId != null && presets.none { it.id == selectedPresetId }) {
            selectedPresetId = null
        }
    }

    fun triggerLoadPreset(preset: BulkPresetEntity) {
        val presetSources = allSources.filter { it.presetId == preset.id }
        if (presetSources.isEmpty()) {
            onShowMessage("Add at least one source first")
            selectedPresetId = preset.id
            return
        }
        val workId = BulkImportWorker.enqueuePreset(context, preset.id)
        activeSessionWorkIds = activeSessionWorkIds + workId.toString()
        lastTriggeredPresetId = preset.id
        lastTriggeredSourceId = null
        val vault = BulkImportHelpers.targetVaultLabel(preset.targetCategory)
        onShowMessage("Loading ${preset.name} → $vault")
    }

    fun triggerLoadSource(preset: BulkPresetEntity, source: BulkSourceEntity) {
        val workId = BulkImportWorker.enqueueSource(context, preset.id, source.id)
        activeSessionWorkIds = activeSessionWorkIds + workId.toString()
        lastTriggeredPresetId = preset.id
        lastTriggeredSourceId = source.id
        onShowMessage("Adding items from ${source.displayName}")
    }

    BackHandler(enabled = selectedPreset != null) {
        selectedPresetId = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(config.canvasColor)
            .statusBarsPadding()
            .imePadding()
    ) {
        AnimatedContent(
            targetState = selectedPreset,
            transitionSpec = {
                VaultMotion.tabTransition(forward = targetState != null)
            },
            label = "bulkImportNav",
            modifier = Modifier.fillMaxSize()
        ) { preset ->
            if (preset == null) {
                PresetsListView(
                    presets = presets,
                    allSources = allSources,
                    isRunning = runningInfos.isNotEmpty(),
                    runningProgressText = runningProgressText,
                    runningPresetIds = runningPresetIds,
                    lastTriggeredPresetId = lastTriggeredPresetId,
                    summaryBanner = summaryBanner,
                    onDismissBanner = { summaryBanner = null },
                    onCancelImport = ::cancelActiveImport,
                    onBack = onBackToAdd,
                    onNewPreset = { showNewPresetDialog = true },
                    onOpenPreset = {
                        selectedPresetId = it.id
                        activePlatformTab = BulkPlatform.REDDIT
                    },
                    onLoadPreset = ::triggerLoadPreset,
                    onEditPreset = { editingPreset = it },
                    onDeletePreset = { deletingPreset = it }
                )
            } else {
                val presetSources = remember(allSources, preset.id) {
                    allSources.filter { it.presetId == preset.id }
                }
                PresetDetailView(
                    preset = preset,
                    sources = presetSources,
                    activePlatform = activePlatformTab,
                    onSelectPlatform = { activePlatformTab = it },
                    isRunning = runningInfos.isNotEmpty(),
                    runningProgressText = runningProgressText,
                    isLoadingThisPreset = preset.id in runningPresetIds ||
                        (runningInfos.isNotEmpty() && lastTriggeredPresetId == preset.id && lastTriggeredSourceId == null),
                    loadingSourceId = if (runningInfos.isNotEmpty()) lastTriggeredSourceId else null,
                    summaryBanner = summaryBanner,
                    onDismissBanner = { summaryBanner = null },
                    onCancelImport = ::cancelActiveImport,
                    onBack = { selectedPresetId = null },
                    onSwitchTargetVault = { newCategory ->
                        onUpdatePresetCategory(preset.id, newCategory)
                        onShowMessage("Target vault set to ${BulkImportHelpers.targetVaultLabel(newCategory)}")
                    },
                    onAddSource = { showAddSourceDialog = true },
                    onEditSource = { editingSource = it },
                    onDeleteSource = { deletingSource = it },
                    onLoadSource = { triggerLoadSource(preset, it) },
                    onLoadPreset = { triggerLoadPreset(preset) }
                )
            }
        }
    }

    // Create Preset Dialog
    if (showNewPresetDialog) {
        PresetEditorDialog(
            title = "NEW PRESET",
            initialName = "",
            initialCategory = VaultCategory.SFW,
            confirmLabel = "Create",
            onDismiss = { showNewPresetDialog = false },
            onConfirm = { name, category ->
                showNewPresetDialog = false
                onCreatePreset(name, category)
            }
        )
    }

    // Edit Preset Dialog
    editingPreset?.let { preset ->
        PresetEditorDialog(
            title = "EDIT PRESET",
            initialName = preset.name,
            initialCategory = preset.targetCategory,
            confirmLabel = "Save",
            onDismiss = { editingPreset = null },
            onConfirm = { name, category ->
                editingPreset = null
                onUpdatePreset(preset.id, name, category)
            }
        )
    }

    // Delete Preset Confirm Dialog
    deletingPreset?.let { preset ->
        GlassConfirmDialog(
            title = "Delete \"${preset.name}\"?",
            message = "This removes the preset and its saved sources. Already downloaded items remain in your vault.",
            confirmLabel = "Delete",
            isDestructive = true,
            onCancel = { deletingPreset = null },
            onConfirm = {
                val id = preset.id
                deletingPreset = null
                if (selectedPresetId == id) selectedPresetId = null
                onDeletePreset(id)
            }
        )
    }

    // Add Source Dialog
    if (showAddSourceDialog && selectedPreset != null) {
        SourceEditorDialog(
            platform = activePlatformTab,
            existingSource = null,
            onDismiss = { showAddSourceDialog = false },
            onSave = { handleOrUrl, displayName, count, sort, videosOnly ->
                showAddSourceDialog = false
                onCreateSource(
                    selectedPreset.id,
                    activePlatformTab,
                    handleOrUrl,
                    displayName,
                    count,
                    sort,
                    videosOnly
                )
            }
        )
    }

    // Edit Source Dialog
    editingSource?.let { source ->
        SourceEditorDialog(
            platform = source.platform,
            existingSource = source,
            onDismiss = { editingSource = null },
            onSave = { handleOrUrl, displayName, count, sort, videosOnly ->
                editingSource = null
                onUpdateSource(
                    source.copy(
                        handleOrUrl = handleOrUrl,
                        displayName = displayName,
                        itemCount = count,
                        redditSort = sort.name,
                        redditVideosOnly = videosOnly
                    )
                )
            }
        )
    }

    // Delete Source Confirm Dialog
    deletingSource?.let { source ->
        GlassConfirmDialog(
            title = "Remove ${source.displayName}?",
            message = "Already downloaded items stay safe in your vault.",
            confirmLabel = "Remove",
            isDestructive = true,
            onCancel = { deletingSource = null },
            onConfirm = {
                val id = source.id
                deletingSource = null
                onDeleteSource(id)
            }
        )
    }
}

@Composable
private fun PresetsListView(
    presets: List<BulkPresetEntity>,
    allSources: List<BulkSourceEntity>,
    isRunning: Boolean,
    runningProgressText: String?,
    runningPresetIds: Set<Long>,
    lastTriggeredPresetId: Long?,
    summaryBanner: Pair<String, Boolean>?,
    onDismissBanner: () -> Unit,
    onCancelImport: () -> Unit,
    onBack: () -> Unit,
    onNewPreset: () -> Unit,
    onOpenPreset: (BulkPresetEntity) -> Unit,
    onLoadPreset: (BulkPresetEntity) -> Unit,
    onEditPreset: (BulkPresetEntity) -> Unit,
    onDeletePreset: (BulkPresetEntity) -> Unit
) {
    val config = LocalGlassConfig.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 36.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    WhiteActionCircleButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        onClick = onBack
                    )
                    Column {
                        Text(
                            text = "BULK IMPORT",
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.8.sp,
                                fontSize = 23.sp
                            ),
                            color = VaultColors.LightInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Manual presets · Reddit & YouTube",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = VaultColors.MutedInk,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    modifier = Modifier
                        .bounceClick(pressedScale = 0.94f, haptic = true, onClick = onNewPreset)
                        .clip(CircleShape)
                        .background(VaultColors.PopSage)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = VaultColors.DarkInk,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "New Preset",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp
                        ),
                        color = VaultColors.DarkInk,
                        maxLines = 1
                    )
                }
            }
        }

        // Active Running Banner
        item(key = "running_banner") {
            AnimatedVisibility(visible = isRunning, enter = fadeIn(), exit = fadeOut()) {
                BulkImportRunningBanner(
                    text = runningProgressText?.ifBlank { null } ?: "Loading preset items...",
                    onCancel = onCancelImport
                )
            }
        }

        // Summary Banner Card
        summaryBanner?.let { (message, isError) ->
            item(key = "summary_banner") {
                SummaryBannerCard(
                    message = message,
                    isError = isError,
                    onDismiss = onDismissBanner
                )
            }
        }

        if (presets.isEmpty()) {
            item(key = "empty_presets") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoHero)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoHero)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(VaultColors.PopSage),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LibraryAdd,
                            contentDescription = null,
                            tint = VaultColors.DarkInk,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Text(
                        text = "NO PRESETS YET",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.6.sp
                        ),
                        color = VaultColors.LightInk
                    )
                    Text(
                        text = "Group your favorite Reddit subreddits and YouTube channels or playlists into a preset. Nothing downloads until you tap Load Preset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.MutedInk,
                        lineHeight = 18.sp
                    )
                    Box(
                        modifier = Modifier
                            .bounceClick(pressedScale = 0.95f, haptic = true, onClick = onNewPreset)
                            .clip(CircleShape)
                            .background(VaultColors.PopWhite)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "+ Create First Preset",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            ),
                            color = VaultColors.DarkInk
                        )
                    }
                }
            }
        } else {
            items(presets, key = { it.id }) { preset ->
                val sources = allSources.filter { it.presetId == preset.id }
                val redditCount = sources.count { it.platform == BulkPlatform.REDDIT }
                val ytCount = sources.count { it.platform == BulkPlatform.YOUTUBE }
                val isLoadingThis = preset.id in runningPresetIds ||
                    (isRunning && lastTriggeredPresetId == preset.id)

                PresetBentoCard(
                    preset = preset,
                    redditCount = redditCount,
                    youtubeCount = ytCount,
                    isLoading = isLoadingThis,
                    onClick = { onOpenPreset(preset) },
                    onLoadPreset = { onLoadPreset(preset) },
                    onEdit = { onEditPreset(preset) },
                    onDelete = { onDeletePreset(preset) }
                )
            }
        }
    }
}

@Composable
private fun PresetBentoCard(
    preset: BulkPresetEntity,
    redditCount: Int,
    youtubeCount: Int,
    isLoading: Boolean,
    onClick: () -> Unit,
    onLoadPreset: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val config = LocalGlassConfig.current
    val badge = vaultBadgeStyle(preset.targetCategory)
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bounceClick(pressedScale = 0.97f, haptic = true, onClick = onClick)
            .clip(VaultShapes.BentoCard)
            .background(VaultColors.CharcoalCard)
            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Black,
                            fontSize = 18.sp
                        ),
                        color = VaultColors.LightInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    PopTagPill(
                        text = badge.label,
                        backgroundColor = badge.bgColor,
                        contentColor = badge.inkColor,
                        leadingIcon = badge.icon
                    )
                }
                Text(
                    text = BulkImportHelpers.formatSourceSummary(redditCount, youtubeCount),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = VaultColors.PopIceBlue
                )
            }

            Box {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable { menuExpanded = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Preset options",
                        tint = VaultColors.MutedInk,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(VaultColors.CharcoalElevated)
                ) {
                    DropdownMenuItem(
                        text = { Text("Edit Preset", color = VaultColors.LightInk) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Edit, contentDescription = null, tint = VaultColors.LightInk)
                        },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = VaultColors.PopCoral) },
                        leadingIcon = {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = VaultColors.PopCoral)
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatLastLoaded(preset.lastLoadedAt),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = VaultColors.SubtleInk
            )

            Row(
                modifier = Modifier
                    .bounceClick(enabled = !isLoading, pressedScale = 0.94f, haptic = true, onClick = onLoadPreset)
                    .clip(CircleShape)
                    .background(if (isLoading) VaultColors.CharcoalDock else VaultColors.PopWhite)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = VaultColors.PopIceBlue
                    )
                    Text(
                        text = "Loading...",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp
                        ),
                        color = VaultColors.LightInk
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = VaultColors.DarkInk,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Load Preset",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp
                        ),
                        color = VaultColors.DarkInk
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetDetailView(
    preset: BulkPresetEntity,
    sources: List<BulkSourceEntity>,
    activePlatform: BulkPlatform,
    onSelectPlatform: (BulkPlatform) -> Unit,
    isRunning: Boolean,
    runningProgressText: String?,
    isLoadingThisPreset: Boolean,
    loadingSourceId: Long?,
    summaryBanner: Pair<String, Boolean>?,
    onDismissBanner: () -> Unit,
    onCancelImport: () -> Unit,
    onBack: () -> Unit,
    onSwitchTargetVault: (VaultCategory) -> Unit,
    onAddSource: () -> Unit,
    onEditSource: (BulkSourceEntity) -> Unit,
    onDeleteSource: (BulkSourceEntity) -> Unit,
    onLoadSource: (BulkSourceEntity) -> Unit,
    onLoadPreset: () -> Unit
) {
    val config = LocalGlassConfig.current
    val badge = vaultBadgeStyle(preset.targetCategory)
    var vaultMenuOpen by remember { mutableStateOf(false) }

    val redditSources = remember(sources) { sources.filter { it.platform == BulkPlatform.REDDIT } }
    val youtubeSources = remember(sources) { sources.filter { it.platform == BulkPlatform.YOUTUBE } }
    val activeList = if (activePlatform == BulkPlatform.REDDIT) redditSources else youtubeSources

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 112.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Detail Header with back button, name, vault switcher pill, and + Add Source
            item(key = "detail_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            WhiteActionCircleButton(
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back to presets",
                                onClick = onBack
                            )
                            Text(
                                text = preset.name.uppercase(),
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.6.sp,
                                    fontSize = 21.sp
                                ),
                                color = VaultColors.LightInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f, haptic = true, onClick = onAddSource)
                                .clip(CircleShape)
                                .background(VaultColors.PopSage)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = VaultColors.DarkInk,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Add Source",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp
                                ),
                                color = VaultColors.DarkInk,
                                maxLines = 1
                            )
                        }
                    }

                    // Target vault switcher pill + last loaded label
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box {
                            Row(
                                modifier = Modifier
                                    .bounceClick(pressedScale = 0.94f, onClick = { vaultMenuOpen = true })
                                    .clip(CircleShape)
                                    .background(badge.bgColor)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = badge.icon,
                                    contentDescription = null,
                                    tint = badge.inkColor,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Target: ${badge.label} ▾",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.sp
                                    ),
                                    color = badge.inkColor
                                )
                            }
                            DropdownMenu(
                                expanded = vaultMenuOpen,
                                onDismissRequest = { vaultMenuOpen = false },
                                modifier = Modifier.background(VaultColors.CharcoalElevated)
                            ) {
                                VaultCategory.entries.forEach { cat ->
                                    val style = vaultBadgeStyle(cat)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = style.label,
                                                color = VaultColors.LightInk,
                                                fontWeight = if (cat == preset.targetCategory) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(style.icon, contentDescription = null, tint = style.bgColor)
                                        },
                                        onClick = {
                                            vaultMenuOpen = false
                                            if (cat != preset.targetCategory) {
                                                onSwitchTargetVault(cat)
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        Text(
                            text = formatLastLoaded(preset.lastLoadedAt),
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = VaultColors.SubtleInk
                        )
                    }
                }
            }

            // Strictly 2 Pill Tabs: Reddit and YouTube
            item(key = "platform_tabs") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlatformTabPill(
                        label = "Reddit",
                        count = redditSources.size,
                        icon = Icons.Rounded.Forum,
                        selected = activePlatform == BulkPlatform.REDDIT,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectPlatform(BulkPlatform.REDDIT) }
                    )
                    PlatformTabPill(
                        label = "YouTube",
                        count = youtubeSources.size,
                        icon = Icons.Rounded.SmartDisplay,
                        selected = activePlatform == BulkPlatform.YOUTUBE,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectPlatform(BulkPlatform.YOUTUBE) }
                    )
                }
            }

            // Running Banner
            if (isRunning) {
                item(key = "detail_running") {
                    BulkImportRunningBanner(
                        text = runningProgressText?.ifBlank { null } ?: "Loading items...",
                        onCancel = onCancelImport
                    )
                }
            }

            // Summary Banner
            summaryBanner?.let { (message, isError) ->
                item(key = "detail_summary") {
                    SummaryBannerCard(
                        message = message,
                        isError = isError,
                        onDismiss = onDismissBanner
                    )
                }
            }

            if (activeList.isEmpty()) {
                item(key = "empty_sources") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaultShapes.BentoCard)
                            .background(VaultColors.CharcoalCard)
                            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = if (activePlatform == BulkPlatform.REDDIT) "No Reddit sources yet" else "No YouTube sources yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = VaultColors.LightInk
                        )
                        Text(
                            text = if (activePlatform == BulkPlatform.REDDIT) {
                                "Add a subreddit like r/aww with sort order and video-only filtering."
                            } else {
                                "Add a @handle, channel URL, or playlist URL (RD* Mix/Radio excluded)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = VaultColors.MutedInk
                        )
                        Box(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.95f, haptic = true, onClick = onAddSource)
                                .clip(CircleShape)
                                .background(VaultColors.PopWhite)
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = if (activePlatform == BulkPlatform.REDDIT) "+ Add Subreddit" else "+ Add YouTube Source",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp
                                ),
                                color = VaultColors.DarkInk
                            )
                        }
                    }
                }
            } else {
                items(activeList, key = { it.id }) { source ->
                    SourceTileCard(
                        source = source,
                        isLoading = loadingSourceId == source.id,
                        onAddItems = { onLoadSource(source) },
                        onEdit = { onEditSource(source) },
                        onDelete = { onDeleteSource(source) }
                    )
                }
            }
        }

        // Sticky "Load Preset" bottom bar (NO Wi-Fi-only toggle!)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            config.canvasColor.copy(alpha = 0.92f),
                            config.canvasColor
                        )
                    )
                )
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .bounceClick(
                        enabled = !isLoadingThisPreset,
                        pressedScale = 0.96f,
                        haptic = true,
                        onClick = onLoadPreset
                    )
                    .clip(CircleShape)
                    .background(if (isLoadingThisPreset) VaultColors.CharcoalCard else badge.bgColor),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (isLoadingThisPreset) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.4.dp,
                        color = VaultColors.LightInk
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "LOADING PRESET...",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.6.sp,
                            fontSize = 14.sp
                        ),
                        color = VaultColors.LightInk
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = badge.inkColor,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "LOAD PRESET → ${badge.label.uppercase()}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.6.sp,
                            fontSize = 14.sp
                        ),
                        color = badge.inkColor
                    )
                }
            }
        }
    }
}

@Composable
private fun PlatformTabPill(
    label: String,
    count: Int,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(44.dp)
            .bounceClick(pressedScale = 0.95f, haptic = true, onClick = onClick)
            .clip(CircleShape)
            .background(if (selected) VaultColors.PopWhite else VaultColors.CharcoalCard)
            .border(
                width = 1.dp,
                color = if (selected) Color.Transparent else VaultColors.CharcoalStrokeSubtle,
                shape = CircleShape
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) VaultColors.DarkInk else VaultColors.MutedInk,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp
            ),
            color = if (selected) VaultColors.DarkInk else VaultColors.MutedInk
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (selected) VaultColors.DarkInk.copy(alpha = 0.12f) else VaultColors.CharcoalDock)
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = if (selected) VaultColors.DarkInk else VaultColors.MutedInk
            )
        }
    }
}

@Composable
private fun SourceTileCard(
    source: BulkSourceEntity,
    isLoading: Boolean,
    onAddItems: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val config = LocalGlassConfig.current
    var menuExpanded by remember { mutableStateOf(false) }
    val sort = RedditSort.fromString(source.redditSort)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaultShapes.BentoCard)
            .background(VaultColors.CharcoalCard)
            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = source.displayName.ifBlank { source.handleOrUrl },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = VaultColors.LightInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = source.handleOrUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.SubtleInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PopTagPill(
                        text = "${source.itemCount} items",
                        backgroundColor = VaultColors.PopIceBlue,
                        contentColor = VaultColors.DarkInk
                    )
                    if (source.platform == BulkPlatform.REDDIT) {
                        PopTagPill(
                            text = sort.label,
                            backgroundColor = VaultColors.PopMarigold,
                            contentColor = VaultColors.DarkInk
                        )
                        PopTagPill(
                            text = if (source.redditVideosOnly) "Videos & GIFs" else "All media",
                            backgroundColor = VaultColors.PopSage,
                            contentColor = VaultColors.DarkInk
                        )
                    } else {
                        val chipLabel = BulkImportHelpers.youTubeSourceChipLabel(source.handleOrUrl)
                        val chipBg = when (chipLabel) {
                            "Shorts" -> VaultColors.PopCoral
                            "Playlist" -> VaultColors.PopMarigold
                            else -> VaultColors.PopSage
                        }
                        PopTagPill(
                            text = chipLabel,
                            backgroundColor = chipBg,
                            contentColor = VaultColors.DarkInk
                        )
                    }
                }
            }

            Box {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable { menuExpanded = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Source options",
                        tint = VaultColors.MutedInk,
                        modifier = Modifier.size(19.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(VaultColors.CharcoalElevated)
                ) {
                    DropdownMenuItem(
                        text = { Text("Edit Source", color = VaultColors.LightInk) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Edit, contentDescription = null, tint = VaultColors.LightInk)
                        },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove", color = VaultColors.PopCoral) },
                        leadingIcon = {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = VaultColors.PopCoral)
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatLastLoaded(source.lastLoadedAt),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = VaultColors.SubtleInk
            )

            Row(
                modifier = Modifier
                    .bounceClick(enabled = !isLoading, pressedScale = 0.94f, haptic = true, onClick = onAddItems)
                    .clip(CircleShape)
                    .background(if (isLoading) VaultColors.CharcoalDock else VaultColors.PopWhite)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = VaultColors.PopIceBlue
                    )
                    Text(
                        text = "Loading...",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 11.5.sp
                        ),
                        color = VaultColors.LightInk
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = VaultColors.DarkInk,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Add Items",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 11.5.sp
                        ),
                        color = VaultColors.DarkInk
                    )
                }
            }
        }
    }
}

@Composable
private fun BulkImportRunningBanner(
    text: String,
    onCancel: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaultShapes.BentoTile)
            .background(VaultColors.CharcoalCard)
            .border(1.dp, VaultColors.PopIceBlue.copy(alpha = 0.45f), VaultShapes.BentoTile)
            .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            strokeWidth = 2.4.dp,
            color = VaultColors.PopIceBlue,
            trackColor = Color.White.copy(alpha = 0.12f)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = VaultColors.LightInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        WhiteActionCircleButton(
            icon = Icons.Rounded.Close,
            contentDescription = "Cancel import",
            size = 30.dp,
            iconSize = 16.dp,
            containerColor = VaultColors.PopWhite,
            iconTint = VaultColors.DarkInk,
            onClick = onCancel
        )
    }
}

@Composable
private fun SummaryBannerCard(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit
) {
    val bg = if (isError) VaultColors.PopCoral else VaultColors.PopSage
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaultShapes.BentoTile)
            .background(bg)
            .padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.ExtraBold,
                fontSize = 12.sp
            ),
            color = VaultColors.DarkInk,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Dismiss summary",
                tint = VaultColors.DarkInk,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun PresetEditorDialog(
    title: String,
    initialName: String,
    initialCategory: VaultCategory,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, targetCategory: VaultCategory) -> Unit
) {
    val config = LocalGlassConfig.current
    var name by remember { mutableStateOf(initialName) }
    var targetCategory by remember { mutableStateOf(initialCategory) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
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
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.6.sp
                    ),
                    color = VaultColors.LightInk
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Preset Name",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.MutedInk
                    )
                    BentoTextFieldBox(
                        value = name,
                        onValueChange = {
                            name = it
                            errorText = null
                        },
                        placeholder = "e.g., Travel, Personal"
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Target Vault",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.MutedInk
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VaultCategory.entries.forEach { cat ->
                            val style = vaultBadgeStyle(cat)
                            val selected = cat == targetCategory
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .bounceClick(pressedScale = 0.94f) { targetCategory = cat }
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (selected) style.bgColor else VaultColors.CharcoalDock)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) Color.Transparent else config.defaultBorderColor,
                                        shape = RoundedCornerShape(16.dp)
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = style.icon,
                                    contentDescription = null,
                                    tint = if (selected) style.inkColor else VaultColors.MutedInk,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = style.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.sp
                                    ),
                                    color = if (selected) style.inkColor else VaultColors.MutedInk,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                errorText?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.PopCoral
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
                            .bounceClick(pressedScale = 0.95f, onClick = onDismiss)
                            .clip(CircleShape)
                            .background(VaultColors.CharcoalCard),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = VaultColors.MutedInk
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .bounceClick(pressedScale = 0.95f, haptic = true) {
                                val cleaned = name.trim()
                                if (cleaned.isEmpty()) {
                                    errorText = "Enter a preset name"
                                } else {
                                    onConfirm(cleaned.take(40), targetCategory)
                                }
                            }
                            .clip(CircleShape)
                            .background(VaultColors.PopWhite),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = confirmLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            ),
                            color = VaultColors.DarkInk
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceEditorDialog(
    platform: BulkPlatform,
    existingSource: BulkSourceEntity?,
    onDismiss: () -> Unit,
    onSave: (
        handleOrUrl: String,
        displayName: String,
        itemCount: Int,
        redditSort: RedditSort,
        redditVideosOnly: Boolean
    ) -> Unit
) {
    val config = LocalGlassConfig.current
    var input by remember { mutableStateOf(existingSource?.handleOrUrl.orEmpty()) }
    var countText by remember { mutableStateOf((existingSource?.itemCount ?: 10).toString()) }
    var redditSort by remember {
        mutableStateOf(RedditSort.fromString(existingSource?.redditSort))
    }
    var redditVideosOnly by remember { mutableStateOf(existingSource?.redditVideosOnly ?: true) }
    var ytShortsSelected by remember(existingSource?.id) {
        mutableStateOf(
            if (existingSource != null && platform == BulkPlatform.YOUTUBE) {
                BulkImportHelpers.youTubeSourceTabFromUrl(existingSource.handleOrUrl) ?: true
            } else {
                true
            }
        )
    }
    var errorText by remember { mutableStateOf<String?>(null) }

    val selectedChipCount = countText.trim().toIntOrNull()
    val showYouTubeTabPicker = platform == BulkPlatform.YOUTUBE &&
        BulkImportHelpers.isYouTubeChannelInput(input)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .fillMaxWidth()
                    .clip(VaultShapes.BentoHero)
                    .background(VaultColors.CharcoalElevated)
                    .border(1.dp, config.specularBorderColor, VaultShapes.BentoHero)
                    .clickable(enabled = false) {}
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = when {
                        existingSource != null && platform == BulkPlatform.REDDIT -> "EDIT REDDIT SOURCE"
                        existingSource != null -> "EDIT YOUTUBE SOURCE"
                        platform == BulkPlatform.REDDIT -> "ADD REDDIT SOURCE"
                        else -> "ADD YOUTUBE SOURCE"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.5.sp
                    ),
                    color = VaultColors.LightInk
                )

                // Source handle / URL field
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (platform == BulkPlatform.REDDIT) "Subreddit (r/name, name, or URL)" else "@handle, channel URL, or playlist URL",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.MutedInk
                    )
                    BentoTextFieldBox(
                        value = input,
                        onValueChange = { newText ->
                            input = newText
                            errorText = null
                            if (platform == BulkPlatform.YOUTUBE) {
                                BulkImportHelpers.youTubeSourceTabFromUrl(newText)?.let { detectedShorts ->
                                    ytShortsSelected = detectedShorts
                                }
                            }
                        },
                        placeholder = if (platform == BulkPlatform.REDDIT) "r/aww" else "@veritasium or playlist URL",
                        keyboardType = KeyboardType.Uri
                    )
                }

                // YouTube channel Shorts vs Long Videos picker (hidden for playlist URLs)
                if (showYouTubeTabPicker) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Channel Content",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.MutedInk
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .bounceClick(pressedScale = 0.95f) { ytShortsSelected = true }
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (ytShortsSelected) VaultColors.PopCoral else VaultColors.CharcoalDock)
                                    .border(
                                        1.dp,
                                        if (ytShortsSelected) Color.Transparent else config.defaultBorderColor,
                                        RoundedCornerShape(14.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Shorts",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.5.sp
                                    ),
                                    color = if (ytShortsSelected) VaultColors.DarkInk else VaultColors.MutedInk,
                                    maxLines = 1
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .bounceClick(pressedScale = 0.95f) { ytShortsSelected = false }
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (!ytShortsSelected) VaultColors.PopSage else VaultColors.CharcoalDock)
                                    .border(
                                        1.dp,
                                        if (!ytShortsSelected) Color.Transparent else config.defaultBorderColor,
                                        RoundedCornerShape(14.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Long Videos",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.5.sp
                                    ),
                                    color = if (!ytShortsSelected) VaultColors.DarkInk else VaultColors.MutedInk,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Item count chips + custom numeric input
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Items per load (1–100)",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.MutedInk
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BulkImportHelpers.PRESET_COUNT_CHIPS.forEach { presetCount ->
                            val selected = selectedChipCount == presetCount
                            Box(
                                modifier = Modifier
                                    .bounceClick(pressedScale = 0.92f) {
                                        countText = presetCount.toString()
                                    }
                                    .clip(CircleShape)
                                    .background(if (selected) VaultColors.PopWhite else VaultColors.CharcoalDock)
                                    .border(
                                        1.dp,
                                        if (selected) Color.Transparent else config.defaultBorderColor,
                                        CircleShape
                                    )
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = "$presetCount",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold
                                    ),
                                    color = if (selected) VaultColors.DarkInk else VaultColors.MutedInk
                                )
                            }
                        }
                    }
                    BentoTextFieldBox(
                        value = countText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(3)
                            countText = digits
                        },
                        placeholder = "Custom count (e.g. 15)",
                        keyboardType = KeyboardType.Number
                    )
                }

                // Reddit-only Sort picker + Media filter toggle
                if (platform == BulkPlatform.REDDIT) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Sort",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.MutedInk
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RedditSort.entries.forEach { sort ->
                                val selected = sort == redditSort
                                Box(
                                    modifier = Modifier
                                        .bounceClick(pressedScale = 0.93f) { redditSort = sort }
                                        .clip(CircleShape)
                                        .background(if (selected) VaultColors.PopMarigold else VaultColors.CharcoalDock)
                                        .border(
                                            1.dp,
                                            if (selected) Color.Transparent else config.defaultBorderColor,
                                            CircleShape
                                        )
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = sort.label,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 11.5.sp
                                        ),
                                        color = if (selected) VaultColors.DarkInk else VaultColors.MutedInk
                                    )
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Media Filter",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.MutedInk
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .bounceClick(pressedScale = 0.95f) { redditVideosOnly = true }
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (redditVideosOnly) VaultColors.PopSage else VaultColors.CharcoalDock)
                                    .border(
                                        1.dp,
                                        if (redditVideosOnly) Color.Transparent else config.defaultBorderColor,
                                        RoundedCornerShape(14.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Videos & GIFs only",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.5.sp
                                    ),
                                    color = if (redditVideosOnly) VaultColors.DarkInk else VaultColors.MutedInk,
                                    maxLines = 1
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .bounceClick(pressedScale = 0.95f) { redditVideosOnly = false }
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (!redditVideosOnly) VaultColors.PopSage else VaultColors.CharcoalDock)
                                    .border(
                                        1.dp,
                                        if (!redditVideosOnly) Color.Transparent else config.defaultBorderColor,
                                        RoundedCornerShape(14.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "All incl. photos",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.5.sp
                                    ),
                                    color = if (!redditVideosOnly) VaultColors.DarkInk else VaultColors.MutedInk,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                errorText?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.PopCoral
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
                            .bounceClick(pressedScale = 0.95f, onClick = onDismiss)
                            .clip(CircleShape)
                            .background(VaultColors.CharcoalCard),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = VaultColors.MutedInk
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .bounceClick(pressedScale = 0.95f, haptic = true) {
                                val finalCount = BulkImportHelpers.clampItemCount(countText, fallback = 10)
                                if (platform == BulkPlatform.REDDIT) {
                                    val normalizedSub = BulkImportHelpers.normalizeRedditSubreddit(input)
                                    if (normalizedSub == null) {
                                        errorText = "Enter a valid Reddit subreddit (e.g. r/aww)"
                                    } else {
                                        onSave(
                                            "r/$normalizedSub",
                                            "r/$normalizedSub",
                                            finalCount,
                                            redditSort,
                                            redditVideosOnly
                                        )
                                    }
                                } else {
                                    val isChannel = BulkImportHelpers.isYouTubeChannelInput(input)
                                    BulkImportHelpers.normalizeYouTubeSourceUrl(
                                        raw = input,
                                        preferShorts = if (isChannel) ytShortsSelected else null
                                    ).fold(
                                        onSuccess = { normalizedUrl ->
                                            val display = BulkImportHelpers.formatYouTubeDisplayName(normalizedUrl)
                                            onSave(
                                                normalizedUrl,
                                                display,
                                                finalCount,
                                                RedditSort.HOT,
                                                true
                                            )
                                        },
                                        onFailure = { err ->
                                            errorText = err.message ?: "Enter a valid YouTube source"
                                        }
                                    )
                                }
                            }
                            .clip(CircleShape)
                            .background(VaultColors.PopWhite),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (existingSource != null) "Save" else "Add Source",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            ),
                            color = VaultColors.DarkInk
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BentoTextFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val config = LocalGlassConfig.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(VaultShapes.BentoInner)
            .background(VaultColors.CharcoalDock)
            .border(1.dp, config.defaultBorderColor, VaultShapes.BentoInner)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = VaultColors.SubtleInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = VaultColors.LightInk),
            cursorBrush = SolidColor(VaultColors.PopMarigold),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
