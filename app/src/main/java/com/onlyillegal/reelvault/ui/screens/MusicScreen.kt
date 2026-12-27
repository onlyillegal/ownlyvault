package com.onlyillegal.reelvault.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.onlyillegal.reelvault.data.db.PlaylistEntity
import com.onlyillegal.reelvault.data.db.PlaylistItemCrossRef
import com.onlyillegal.reelvault.data.db.ReelEntity
import com.onlyillegal.reelvault.data.share.SharePackCodec
import com.onlyillegal.reelvault.ui.components.AddToPlaylistSheet
import com.onlyillegal.reelvault.ui.components.BentoScreenTitle
import com.onlyillegal.reelvault.ui.components.CreateOrRenamePlaylistDialog
import com.onlyillegal.reelvault.ui.components.FormatUtils
import com.onlyillegal.reelvault.ui.components.GlassConfirmDialog
import com.onlyillegal.reelvault.ui.components.LocalGlassConfig
import com.onlyillegal.reelvault.ui.components.MediaSortOption
import com.onlyillegal.reelvault.ui.components.RenameAndTagsDialog
import com.onlyillegal.reelvault.ui.components.SortDropdownChip
import com.onlyillegal.reelvault.ui.components.TagChipsRow
import com.onlyillegal.reelvault.ui.components.WhiteActionCircleButton
import com.onlyillegal.reelvault.ui.components.sortMediaItems
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultMotion
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick
import com.onlyillegal.reelvault.ui.theme.bounceCombinedClick
import java.io.File
import java.text.DateFormat
import java.util.Date

private val MusicAccent = VaultColors.PopMarigold
private val MusicSurfaceCard = VaultColors.CharcoalCard

private enum class MusicFilterPill(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    RECENT("Recent"),
    YOUTUBE("YouTube"),
    INSTAGRAM("Instagram"),
    REDDIT("Reddit")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MusicScreen(
    tracks: List<ReelEntity>,
    currentTrack: ReelEntity?,
    isPlaying: Boolean,
    hasMiniPlayer: Boolean,
    onPlayTrack: (queue: List<ReelEntity>, index: Int) -> Unit,
    onShufflePlay: (queue: List<ReelEntity>) -> Unit,
    onDeleteTrack: (ReelEntity) -> Unit,
    onCopyLink: (String) -> Unit,
    onToggleFavorite: (ReelEntity) -> Unit = {},
    playlists: List<PlaylistEntity> = emptyList(),
    playlistCrossRefs: List<PlaylistItemCrossRef> = emptyList(),
    onCreatePlaylist: (name: String) -> Unit = {},
    onRenamePlaylist: (playlistId: String, newName: String) -> Unit = { _, _ -> },
    onDeletePlaylist: (playlistId: String) -> Unit = {},
    onAddToPlaylist: (playlistId: String, reelIds: List<String>) -> Unit = { _, _ -> },
    onRenameAndTags: (id: String, title: String, tags: String) -> Unit = { _, _, _ -> },
    onBatchDelete: (List<ReelEntity>) -> Unit = {}
) {
    val context = LocalContext.current
    val config = LocalGlassConfig.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current

    var activePill by remember { mutableStateOf(MusicFilterPill.ALL) }
    var sortOption by remember { mutableStateOf(MediaSortOption.NEWEST) }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var menuTrack by remember { mutableStateOf<ReelEntity?>(null) }
    var infoTrack by remember { mutableStateOf<ReelEntity?>(null) }
    var deleteConfirmTrack by remember { mutableStateOf<ReelEntity?>(null) }
    var renameTagsTrack by remember { mutableStateOf<ReelEntity?>(null) }

    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var playlistMenuTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var playlistToRename by remember { mutableStateOf<PlaylistEntity?>(null) }
    var playlistToDelete by remember { mutableStateOf<PlaylistEntity?>(null) }
    var addToPlaylistIds by remember { mutableStateOf<List<String>?>(null) }

    val selectedPlaylistReelIds = remember(selectedPlaylistId, playlistCrossRefs) {
        val pid = selectedPlaylistId ?: return@remember null
        playlistCrossRefs.filter { it.playlistId == pid }.map { it.reelId }.toSet()
    }

    val filteredTracks = remember(tracks, activePill, searchQuery, selectedPlaylistReelIds, sortOption) {
        val byPlaylist = if (selectedPlaylistReelIds != null) {
            tracks.filter { it.id in selectedPlaylistReelIds }
        } else {
            tracks
        }
        val byPill = when (activePill) {
            MusicFilterPill.ALL -> byPlaylist
            MusicFilterPill.FAVORITES -> byPlaylist.filter { it.isFavorite }
            MusicFilterPill.RECENT -> byPlaylist.sortedByDescending { it.createdAt }.take(25)
            MusicFilterPill.YOUTUBE -> byPlaylist.filter {
                it.platform.equals("YouTube", true) ||
                    it.sourceUrl.contains("youtube.com", true) ||
                    it.sourceUrl.contains("youtu.be", true)
            }
            MusicFilterPill.INSTAGRAM -> byPlaylist.filter {
                it.platform.equals("Instagram", true) ||
                    it.sourceUrl.contains("instagram.com", true) ||
                    it.sourceUrl.contains("instagr.am", true)
            }
            MusicFilterPill.REDDIT -> byPlaylist.filter {
                it.platform.equals("Reddit", true) ||
                    it.sourceUrl.contains("reddit.com", true) ||
                    it.sourceUrl.contains("redd.it", true)
            }
        }
        val q = searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) {
            byPill
        } else {
            byPill.filter {
                it.title.lowercase().contains(q) ||
                    it.platform.lowercase().contains(q) ||
                    it.sourceUrl.lowercase().contains(q) ||
                    it.tags.lowercase().contains(q)
            }
        }
        sortMediaItems(matched, sortOption)
    }

    val selectionMode = selectedIds.isNotEmpty()
    val gridPages = remember(filteredTracks) { filteredTracks.chunked(9) }
    val bottomContentPadding = when {
        selectionMode && hasMiniPlayer -> 226.dp
        selectionMode -> 168.dp
        hasMiniPlayer -> 168.dp
        else -> 104.dp
    }

    BackHandler(enabled = selectionMode) {
        selectedIds = emptySet()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(config.canvasColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Header: Bold uppercase MUSIC + white circular action buttons (or Multi-select header)
            if (selectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        WhiteActionCircleButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Cancel selection",
                            size = 36.dp,
                            iconSize = 18.dp,
                            onClick = { selectedIds = emptySet() }
                        )
                        Text(
                            text = "${selectedIds.size} SELECTED",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.5.sp
                            ),
                            color = VaultColors.LightInk
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f) {
                                    selectedIds = filteredTracks.map { it.id }.toSet()
                                }
                                .clip(CircleShape)
                                .background(MusicAccent)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "All",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = VaultColors.DarkInk
                            )
                        }
                        Box(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f) { selectedIds = emptySet() }
                                .clip(CircleShape)
                                .background(VaultColors.CharcoalCard)
                                .border(1.dp, config.defaultBorderColor, CircleShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "None",
                                style = MaterialTheme.typography.labelMedium,
                                color = VaultColors.LightInk
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    BentoScreenTitle(
                        title = "MUSIC",
                        subtitle = if (filteredTracks.size == 1) "1 track" else "${filteredTracks.size} tracks",
                        accentColor = MusicAccent,
                        leadingIcon = Icons.Rounded.MusicNote,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (filteredTracks.isNotEmpty()) {
                            WhiteActionCircleButton(
                                icon = Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle Play",
                                size = 38.dp,
                                iconSize = 19.dp,
                                containerColor = MusicAccent,
                                iconTint = VaultColors.DarkInk,
                                onClick = { onShufflePlay(filteredTracks) }
                            )
                        }
                        WhiteActionCircleButton(
                            icon = if (searchExpanded) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = if (searchExpanded) "Close search" else "Search",
                            size = 38.dp,
                            iconSize = 19.dp,
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) searchQuery = ""
                            }
                        )
                    }
                }
            }

        // Collapsible capsule Search Bar
        AnimatedVisibility(
            visible = searchExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp)
                    .height(44.dp)
                    .clip(CircleShape)
                    .background(VaultColors.CharcoalCard)
                    .border(1.dp, config.defaultBorderColor, CircleShape)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = VaultColors.MutedInk,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Search tracks, platforms, tags…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = VaultColors.SubtleInk
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = VaultColors.LightInk,
                                fontSize = 14.sp
                            ),
                            cursorBrush = SolidColor(MusicAccent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = VaultColors.MutedInk,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { searchQuery = "" }
                        )
                    }
                }
            }
        }

        // Scrollable top filter pills: All · Favorites · Recent · YouTube · Instagram · Reddit
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MusicFilterPill.entries.forEach { pill ->
                val selected = activePill == pill
                val targetBg = when {
                    selected && pill == MusicFilterPill.FAVORITES -> MusicAccent
                    selected -> VaultColors.PopWhite
                    else -> VaultColors.CharcoalCard
                }
                val bg by animateColorAsState(
                    targetValue = targetBg,
                    animationSpec = VaultMotion.colorSpring,
                    label = "musicPillBg"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) VaultColors.DarkInk else VaultColors.LightInk,
                    animationSpec = VaultMotion.colorSpring,
                    label = "musicPillFg"
                )
                Box(
                    modifier = Modifier
                        .bounceClick(pressedScale = 0.94f, haptic = true) { activePill = pill }
                        .clip(CircleShape)
                        .background(bg)
                        .border(
                            width = 1.dp,
                            color = if (selected) Color.Transparent else config.defaultBorderColor,
                            shape = CircleShape
                        )
                        .padding(horizontal = 15.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = pill.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = fg
                    )
                }
            }
            SortDropdownChip(
                selected = sortOption,
                onSelect = { sortOption = it }
            )
        }

        // Custom playlists row: "+ Playlist" + category-scoped playlist filter pills (long-press to rename/delete)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = VaultMotion.contentSizeSpring)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .bounceClick(pressedScale = 0.94f) { showCreatePlaylistDialog = true }
                    .clip(CircleShape)
                    .background(VaultColors.PopSage)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "New playlist",
                    tint = VaultColors.DarkInk,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Playlist",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = VaultColors.DarkInk
                )
            }
            playlists.forEach { playlist ->
                val isSelected = selectedPlaylistId == playlist.id
                val plBg by animateColorAsState(
                    targetValue = if (isSelected) VaultColors.PopIndigo else VaultColors.CharcoalCard,
                    animationSpec = VaultMotion.colorSpring,
                    label = "musicPlaylistBg"
                )
                val plFg by animateColorAsState(
                    targetValue = if (isSelected) VaultColors.LightInk else VaultColors.LightInk,
                    animationSpec = VaultMotion.colorSpring,
                    label = "musicPlaylistFg"
                )
                Box(
                    modifier = Modifier
                        .bounceCombinedClick(
                            pressedScale = 0.94f,
                            onClick = {
                                selectedPlaylistId = if (isSelected) null else playlist.id
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                playlistMenuTarget = playlist
                            }
                        )
                        .clip(CircleShape)
                        .background(plBg)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) Color.Transparent else config.defaultBorderColor,
                            shape = CircleShape
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = plFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (filteredTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = bottomContentPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = VaultColors.TextTertiary,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = when {
                            tracks.isEmpty() -> "No music saved yet"
                            selectedPlaylistId != null -> "Playlist is empty"
                            activePill == MusicFilterPill.FAVORITES -> "No favorite tracks yet"
                            else -> "No matching tracks"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = VaultColors.TextPrimary
                    )
                    Text(
                        text = when {
                            tracks.isEmpty() -> "Paste or share a link to Music to extract audio"
                            selectedPlaylistId != null -> "Use ⋮ → Add to playlist or long-press tracks"
                            activePill == MusicFilterPill.FAVORITES -> "Mark songs as Favorite from the ⋮ menu"
                            else -> "Try another filter or search query"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.TextSecondary
                    )
                }
            }
        } else {
            val gridPagerState = rememberPagerState(
                pageCount = { gridPages.size.coerceAtLeast(1) }
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = bottomContentPadding)
            ) {
                // Swipeable 3x3 rounded cover-art grid with bottom scrim title overlay + animated dot indicators
                item(key = "ytm_cover_grid") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        HorizontalPager(
                            state = gridPagerState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            pageSpacing = 12.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) { pageIdx ->
                            val pageTracks = gridPages.getOrNull(pageIdx).orEmpty()
                            val baseIndex = pageIdx * 9
                            val rows = pageTracks.chunked(3)
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                rows.forEachIndexed { rowIdx, rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        rowItems.forEachIndexed { colIdx, track ->
                                            val globalIdx = baseIndex + rowIdx * 3 + colIdx
                                            val isCurrent = currentTrack?.id == track.id
                                            val isSelected = track.id in selectedIds
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .aspectRatio(1f)
                                                    .bounceCombinedClick(
                                                        pressedScale = 0.94f,
                                                        onClick = {
                                                            if (selectionMode) {
                                                                selectedIds = if (isSelected) {
                                                                    selectedIds - track.id
                                                                } else {
                                                                    selectedIds + track.id
                                                                }
                                                            } else {
                                                                onPlayTrack(filteredTracks, globalIdx)
                                                            }
                                                        },
                                                        onLongClick = {
                                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            selectedIds = if (isSelected) {
                                                                selectedIds - track.id
                                                            } else {
                                                                selectedIds + track.id
                                                            }
                                                        }
                                                    )
                                                    .clip(VaultShapes.BentoTile)
                                                    .background(MusicSurfaceCard)
                                                    .border(
                                                        width = if (isSelected || isCurrent) 2.dp else 1.dp,
                                                        color = when {
                                                            isSelected -> VaultColors.PopWhite
                                                            isCurrent -> MusicAccent
                                                            else -> VaultColors.CharcoalStrokeSubtle
                                                        },
                                                        shape = VaultShapes.BentoTile
                                                    )
                                            ) {
                                                MusicCoverArt(
                                                    thumbPath = track.thumbPath,
                                                    size = null,
                                                    cornerRadius = 20.dp,
                                                    fallbackIconSize = 30.dp,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .fillMaxWidth()
                                                        .height(52.dp)
                                                        .background(
                                                            Brush.verticalGradient(
                                                                colors = listOf(
                                                                    Color.Transparent,
                                                                    Color.Black.copy(alpha = 0.86f)
                                                                )
                                                            )
                                                        )
                                                )
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.CheckCircle,
                                                        contentDescription = "Selected",
                                                        tint = VaultColors.PopWhite,
                                                        modifier = Modifier
                                                            .align(Alignment.TopEnd)
                                                            .padding(6.dp)
                                                            .size(20.dp)
                                                            .background(VaultColors.DarkInk.copy(alpha = 0.72f), CircleShape)
                                                    )
                                                } else if (isCurrent) {
                                                    Box(
                                                        modifier = Modifier
                                                            .align(Alignment.TopEnd)
                                                            .padding(6.dp)
                                                            .size(22.dp)
                                                            .background(MusicAccent, CircleShape),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                                                            contentDescription = null,
                                                            tint = VaultColors.DarkInk,
                                                            modifier = Modifier.size(13.dp)
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = track.title,
                                                    style = MaterialTheme.typography.labelMedium.copy(
                                                        fontSize = 11.sp,
                                                        lineHeight = 13.sp,
                                                        fontWeight = FontWeight.Bold
                                                    ),
                                                    color = if (isCurrent) MusicAccent else VaultColors.LightInk,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .padding(horizontal = 8.dp, vertical = 7.dp)
                                                )
                                            }
                                        }
                                        repeat(3 - rowItems.size) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }

                        if (gridPages.size > 1) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val dotCount = gridPages.size.coerceAtMost(8)
                                val activeDot = gridPagerState.currentPage.coerceIn(0, dotCount - 1)
                                repeat(dotCount) { idx ->
                                    val dotWidth by animateDpAsState(
                                        targetValue = if (idx == activeDot) 18.dp else 6.dp,
                                        animationSpec = VaultMotion.dpSpring,
                                        label = "musicDotWidth"
                                    )
                                    Box(
                                        modifier = Modifier
                                            .height(6.dp)
                                            .width(dotWidth)
                                            .background(
                                                if (idx == activeDot) MusicAccent else Color.White.copy(alpha = 0.28f),
                                                CircleShape
                                            )
                                    )
                                }
                            }
                        }
                    }
                }

                // Section header with sunny Marigold "Play all" pill
                item(key = "ytm_songs_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val activePlaylistName = playlists.firstOrNull { it.id == selectedPlaylistId }?.name
                            Text(
                                text = when {
                                    activePlaylistName != null -> activePlaylistName.uppercase()
                                    activePill == MusicFilterPill.ALL -> "QUICK PICKS"
                                    else -> activePill.label.uppercase()
                                },
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.6.sp
                                ),
                                color = VaultColors.LightInk
                            )
                            Text(
                                text = if (filteredTracks.size == 1) "1 song" else "${filteredTracks.size} songs",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.MutedInk
                            )
                        }
                        Row(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f, haptic = true) { onPlayTrack(filteredTracks, 0) }
                                .clip(CircleShape)
                                .background(MusicAccent)
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play all",
                                tint = VaultColors.DarkInk,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "PLAY ALL",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.4.sp
                                ),
                                color = VaultColors.DarkInk
                            )
                        }
                    }
                }

                // Compact song rows with overflow menu & long-press multi-select
                itemsIndexed(filteredTracks, key = { _, item -> item.id }) { index, track ->
                    val isCurrent = currentTrack?.id == track.id
                    val isSelected = track.id in selectedIds
                    MusicTrackRow(
                        track = track,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        isSelected = isSelected,
                        onClick = {
                            if (selectionMode) {
                                selectedIds = if (isSelected) selectedIds - track.id else selectedIds + track.id
                            } else {
                                onPlayTrack(filteredTracks, index)
                            }
                        },
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            selectedIds = if (isSelected) selectedIds - track.id else selectedIds + track.id
                        },
                        onMenuClick = { menuTrack = track }
                    )
                }
            }
        }
        }

        // Floating batch action bar above mini-player / bottom dock when multi-selecting
        if (selectionMode) {
            val selectedTracks = tracks.filter { it.id in selectedIds }
            val batchBottomPadding = if (hasMiniPlayer) 156.dp else 94.dp
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = batchBottomPadding, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(VaultColors.CharcoalDock)
                    .border(1.dp, config.specularBorderColor, CircleShape)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BatchMusicAction(
                        icon = Icons.Rounded.PlaylistAdd,
                        label = "Playlist",
                        tint = VaultColors.TextPrimary,
                        onClick = { addToPlaylistIds = selectedTracks.map { it.id } }
                    )
                    BatchMusicAction(
                        icon = Icons.Rounded.Share,
                        label = "Share Code",
                        tint = VaultColors.TextPrimary,
                        onClick = {
                            if (selectedTracks.isNotEmpty()) {
                                val code = SharePackCodec.encode(selectedTracks)
                                SharePackCodec.copyAndShare(context, code, selectedTracks.size)
                                onCopyLink("Pack code copied (${selectedTracks.size})")
                                selectedIds = emptySet()
                            }
                        }
                    )
                    BatchMusicAction(
                        icon = Icons.Rounded.DeleteOutline,
                        label = "Delete",
                        tint = VaultColors.SubtleDanger,
                        onClick = { showBatchDeleteConfirm = true }
                    )
                }
            }
        }
    }

    // Track Action Sheet (Info, Favorite, Rename & Tags, Add to playlist, Copy Link, Delete)
    menuTrack?.let { track ->
        ModalBottomSheet(
            onDismissRequest = { menuTrack = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MusicCoverArt(
                        thumbPath = track.thumbPath,
                        size = 48.dp,
                        cornerRadius = 8.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = VaultColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildTrackSubtitle(track),
                            style = MaterialTheme.typography.bodySmall,
                            color = VaultColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(color = VaultColors.GlassBorder)
                SheetActionRow(
                    icon = Icons.Rounded.Info,
                    label = "Info",
                    tint = VaultColors.TextPrimary,
                    onClick = {
                        menuTrack = null
                        infoTrack = track
                    }
                )
                SheetActionRow(
                    icon = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    label = if (track.isFavorite) "Remove Favorite" else "Favorite",
                    tint = if (track.isFavorite) VaultColors.FavoriteHeart else VaultColors.TextPrimary,
                    onClick = {
                        menuTrack = null
                        onToggleFavorite(track)
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.Edit,
                    label = "Rename & Tags",
                    tint = VaultColors.TextPrimary,
                    onClick = {
                        menuTrack = null
                        renameTagsTrack = track
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.PlaylistAdd,
                    label = "Add to playlist",
                    tint = VaultColors.TextPrimary,
                    onClick = {
                        menuTrack = null
                        addToPlaylistIds = listOf(track.id)
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.ContentCopy,
                    label = "Copy Link",
                    tint = VaultColors.TextPrimary,
                    onClick = {
                        clipboard.setText(AnnotatedString(track.sourceUrl))
                        menuTrack = null
                        onCopyLink("Link copied")
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "Delete",
                    tint = VaultColors.SubtleDanger,
                    onClick = {
                        menuTrack = null
                        deleteConfirmTrack = track
                    }
                )
            }
        }
    }

    // Track Info Sheet
    infoTrack?.let { track ->
        ModalBottomSheet(
            onDismissRequest = { infoTrack = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            val savedDate = remember(track.createdAt) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(track.createdAt))
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Track Info",
                    style = MaterialTheme.typography.headlineSmall,
                    color = VaultColors.TextPrimary
                )
                TrackInfoLine("Title", track.title)
                TagChipsRow(track.tags)
                TrackInfoLine("Platform", track.platform)
                TrackInfoLine("Duration", FormatUtils.formatDuration(track.durationMs))
                TrackInfoLine("Size", FormatUtils.formatBytes(track.fileSizeBytes))
                TrackInfoLine("Saved", savedDate)
                TrackInfoLine("Source", track.sourceUrl)
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    renameTagsTrack?.let { track ->
        RenameAndTagsDialog(
            initialTitle = track.title,
            initialTags = track.tags,
            onDismiss = { renameTagsTrack = null },
            onSave = { newTitle, newTags ->
                renameTagsTrack = null
                onRenameAndTags(track.id, newTitle, newTags)
            }
        )
    }

    if (showCreatePlaylistDialog) {
        CreateOrRenamePlaylistDialog(
            title = "New Playlist",
            confirmLabel = "Create",
            onDismiss = { showCreatePlaylistDialog = false },
            onConfirm = { name ->
                showCreatePlaylistDialog = false
                onCreatePlaylist(name)
            }
        )
    }

    playlistMenuTarget?.let { playlist ->
        ModalBottomSheet(
            onDismissRequest = { playlistMenuTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = VaultColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
                HorizontalDivider(color = VaultColors.GlassBorder)
                SheetActionRow(
                    icon = Icons.Rounded.Edit,
                    label = "Rename playlist",
                    tint = VaultColors.TextPrimary,
                    onClick = {
                        playlistMenuTarget = null
                        playlistToRename = playlist
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "Delete playlist (keep tracks)",
                    tint = VaultColors.SubtleDanger,
                    onClick = {
                        playlistMenuTarget = null
                        playlistToDelete = playlist
                    }
                )
            }
        }
    }

    playlistToRename?.let { playlist ->
        CreateOrRenamePlaylistDialog(
            title = "Rename Playlist",
            initialName = playlist.name,
            confirmLabel = "Save",
            onDismiss = { playlistToRename = null },
            onConfirm = { newName ->
                playlistToRename = null
                onRenamePlaylist(playlist.id, newName)
            }
        )
    }

    playlistToDelete?.let { playlist ->
        GlassConfirmDialog(
            title = "Delete playlist?",
            message = "Removes \"${playlist.name}\" without deleting any saved tracks.",
            confirmLabel = "Delete",
            isDestructive = true,
            onCancel = { playlistToDelete = null },
            onConfirm = {
                if (selectedPlaylistId == playlist.id) selectedPlaylistId = null
                playlistToDelete = null
                onDeletePlaylist(playlist.id)
            }
        )
    }

    addToPlaylistIds?.let { ids ->
        AddToPlaylistSheet(
            playlists = playlists,
            itemCount = ids.size,
            onDismiss = { addToPlaylistIds = null },
            onSelectPlaylist = { playlist ->
                addToPlaylistIds = null
                selectedIds = emptySet()
                onAddToPlaylist(playlist.id, ids)
            },
            onRequestCreateNew = {
                addToPlaylistIds = null
                showCreatePlaylistDialog = true
            }
        )
    }

    if (showBatchDeleteConfirm) {
        val selectedTracks = tracks.filter { it.id in selectedIds }
        GlassConfirmDialog(
            title = "Delete ${selectedTracks.size} tracks?",
            message = "Selected tracks will be permanently removed from Music.",
            confirmLabel = "Delete",
            isDestructive = true,
            onCancel = { showBatchDeleteConfirm = false },
            onConfirm = {
                showBatchDeleteConfirm = false
                selectedIds = emptySet()
                onBatchDelete(selectedTracks)
            }
        )
    }

    deleteConfirmTrack?.let { track ->
        GlassConfirmDialog(
            title = "Delete track?",
            message = "\"${track.title}\" will be permanently removed from Music.",
            confirmLabel = "Delete",
            isDestructive = true,
            onCancel = { deleteConfirmTrack = null },
            onConfirm = {
                deleteConfirmTrack = null
                onDeleteTrack(track)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MusicTrackRow(
    track: ReelEntity,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onMenuClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .bounceCombinedClick(
                pressedScale = 0.98f,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .clip(RoundedCornerShape(18.dp))
            .background(
                when {
                    isSelected -> VaultColors.CharcoalCard
                    isCurrent -> VaultColors.CharcoalCard.copy(alpha = 0.72f)
                    else -> Color.Transparent
                }
            )
            .then(
                if (isCurrent && !isSelected) {
                    Modifier.border(1.dp, MusicAccent.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                } else Modifier
            )
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            MusicCoverArt(
                thumbPath = track.thumbPath,
                size = 52.dp,
                cornerRadius = 14.dp,
                modifier = if (isSelected) {
                    Modifier.border(2.dp, VaultColors.PopWhite, RoundedCornerShape(14.dp))
                } else {
                    Modifier
                }
            )
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Selected",
                    tint = VaultColors.PopWhite,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .background(VaultColors.DarkInk.copy(alpha = 0.75f), CircleShape)
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) MusicAccent else VaultColors.LightInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurrent) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = MusicAccent,
                        modifier = Modifier
                            .size(14.dp)
                            .padding(end = 4.dp)
                    )
                }
                Text(
                    text = buildTrackSubtitle(track),
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.MutedInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onMenuClick) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = "Track options",
                tint = VaultColors.MutedInk,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun BatchMusicAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .bounceClick(pressedScale = 0.92f, onClick = onClick)
            .clip(RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
            color = tint
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MusicMiniPlayerBar(
    track: ReelEntity,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val config = LocalGlassConfig.current
    val effectiveDuration = if (durationMs > 0L) durationMs else track.durationMs
    val progress = if (effectiveDuration > 0L) {
        (positionMs.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .bounceClick(pressedScale = 0.98f, onClick = onOpenNowPlaying)
            .clip(VaultShapes.BentoCard)
            .background(VaultColors.CharcoalDock)
            .border(1.dp, config.specularBorderColor, VaultShapes.BentoCard)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Crisp Marigold progress bar along top edge
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.10f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(3.dp)
                        .background(MusicAccent)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MusicCoverArt(
                    thumbPath = track.thumbPath,
                    size = 44.dp,
                    cornerRadius = 12.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = VaultColors.LightInk,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee()
                    )
                    Text(
                        text = track.platform,
                        style = MaterialTheme.typography.bodySmall,
                        color = MusicAccent,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                WhiteActionCircleButton(
                    icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    size = 38.dp,
                    iconSize = 22.dp,
                    containerColor = MusicAccent,
                    iconTint = VaultColors.DarkInk,
                    onClick = onTogglePlayPause
                )
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next track",
                        tint = VaultColors.LightInk,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    track: ReelEntity,
    queue: List<ReelEntity>,
    currentIndex: Int,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onJumpToIndex: (Int) -> Unit
) {
    val density = LocalDensity.current
    val swipeQueueThresholdPx = remember(density) { with(density) { 48.dp.toPx() } }
    var showQueueSheet by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    BackHandler(onBack = {
        if (showQueueSheet) showQueueSheet = false else onDismiss()
    })

    val effectiveDuration = if (durationMs > 0L) durationMs else track.durationMs.coerceAtLeast(1L)
    val liveFraction = (positionMs.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
    val sliderValue = if (isDragging) dragFraction else liveFraction
    val displayedPositionMs = if (isDragging) (dragFraction * effectiveDuration).toLong() else positionMs

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF2B2414),
                        VaultColors.CharcoalCanvas,
                        VaultColors.CharcoalDock
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Upper swipe-up region (clear of seekbar slider) opens Up Next queue
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .pointerInput(swipeQueueThresholdPx) {
                        var totalDrag = 0f
                        var triggered = false
                        detectVerticalDragGestures(
                            onDragStart = {
                                totalDrag = 0f
                                triggered = false
                            },
                            onDragEnd = { totalDrag = 0f },
                            onDragCancel = { totalDrag = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                if (triggered) return@detectVerticalDragGestures
                                totalDrag += dragAmount
                                if (totalDrag < -swipeQueueThresholdPx) {
                                    triggered = true
                                    showQueueSheet = true
                                } else if (totalDrag > swipeQueueThresholdPx * 2f) {
                                    triggered = true
                                    onDismiss()
                                }
                            }
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top bar with signature circular white back & queue buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    WhiteActionCircleButton(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Collapse",
                        size = 40.dp,
                        iconSize = 24.dp,
                        onClick = onDismiss
                    )
                    Text(
                        text = "NOW PLAYING",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.6.sp
                        ),
                        color = MusicAccent
                    )
                    WhiteActionCircleButton(
                        icon = Icons.Rounded.QueueMusic,
                        contentDescription = "Up Next",
                        size = 40.dp,
                        iconSize = 21.dp,
                        onClick = { showQueueSheet = true }
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                // Large centered rounded bento cover art
                MusicCoverArt(
                    thumbPath = track.thumbPath,
                    size = null,
                    cornerRadius = 28.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .aspectRatio(1f)
                        .border(1.dp, VaultColors.CharcoalStroke, VaultShapes.BentoHero)
                )

                Spacer(modifier = Modifier.weight(1f))

                // Track title & subtitle
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Black
                        ),
                        color = VaultColors.LightInk,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee()
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(VaultColors.PopIceBlue)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = track.platform.uppercase(),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.6.sp
                            ),
                            color = VaultColors.DarkInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Interactive seekbar with elapsed / total timestamps
            Slider(
                value = sliderValue,
                onValueChange = { value ->
                    isDragging = true
                    dragFraction = value
                },
                onValueChangeFinished = {
                    val targetMs = (dragFraction * effectiveDuration).toLong()
                    isDragging = false
                    onSeekTo(targetMs)
                },
                colors = SliderDefaults.colors(
                    thumbColor = VaultColors.PopWhite,
                    activeTrackColor = MusicAccent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = FormatUtils.formatDuration(displayedPositionMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = VaultColors.MutedInk
                )
                Text(
                    text = FormatUtils.formatDuration(if (durationMs > 0L) durationMs else track.durationMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = VaultColors.MutedInk
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Transport row: Shuffle · Previous · Play/Pause · Next · Repeat
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (shuffleEnabled) MusicAccent else VaultColors.MutedInk,
                        modifier = Modifier.size(24.dp)
                    )
                }

                IconButton(
                    onClick = onSkipPrevious,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous",
                        tint = VaultColors.LightInk,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .bounceClick(pressedScale = 0.92f, haptic = true, onClick = onTogglePlayPause)
                        .clip(CircleShape)
                        .background(MusicAccent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = VaultColors.DarkInk,
                        modifier = Modifier.size(40.dp)
                    )
                }

                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = VaultColors.LightInk,
                        modifier = Modifier.size(36.dp)
                    )
                }

                IconButton(onClick = onCycleRepeat) {
                    val isRepeatActive = repeatMode != Player.REPEAT_MODE_OFF
                    Icon(
                        imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) {
                            Icons.Rounded.RepeatOne
                        } else {
                            Icons.Rounded.Repeat
                        },
                        contentDescription = when (repeatMode) {
                            Player.REPEAT_MODE_ALL -> "Repeat All"
                            Player.REPEAT_MODE_ONE -> "Repeat One"
                            else -> "Repeat Off"
                        },
                        tint = if (isRepeatActive) MusicAccent else VaultColors.MutedInk,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
        }
    }

    // Toggleable Up Next queue sheet
    if (showQueueSheet) {
        ModalBottomSheet(
            onDismissRequest = { showQueueSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Up Next",
                        style = MaterialTheme.typography.headlineSmall,
                        color = VaultColors.TextPrimary
                    )
                    Text(
                        text = if (queue.size == 1) "1 track" else "${queue.size} tracks",
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.TextSecondary
                    )
                }
                HorizontalDivider(color = VaultColors.GlassBorder)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                ) {
                    itemsIndexed(queue, key = { idx, item -> "${idx}_${item.id}" }) { idx, item ->
                        val active = idx == currentIndex || item.id == track.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onJumpToIndex(idx)
                                    showQueueSheet = false
                                }
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MusicCoverArt(
                                thumbPath = item.thumbPath,
                                size = 44.dp,
                                cornerRadius = 6.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) MusicAccent else VaultColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildTrackSubtitle(item),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VaultColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (active) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                                    contentDescription = null,
                                    tint = MusicAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicCoverArt(
    thumbPath: String,
    size: Dp?,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    fallbackIconSize: Dp = 72.dp
) {
    val file = remember(thumbPath) {
        thumbPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
    }
    val sizedModifier = if (size != null) modifier.size(size) else modifier
    Box(
        modifier = sizedModifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MusicSurfaceCard),
        contentAlignment = Alignment.Center
    ) {
        if (file != null) {
            AsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = VaultColors.TextTertiary,
                modifier = Modifier.size(if (size != null) size * 0.45f else fallbackIconSize)
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = tint
        )
    }
}

@Composable
private fun TrackInfoLine(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = VaultColors.TextTertiary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = VaultColors.TextPrimary
        )
    }
}

private fun buildTrackSubtitle(track: ReelEntity): String {
    return if (track.durationMs > 0L) {
        "${track.platform} · ${FormatUtils.formatDuration(track.durationMs)}"
    } else {
        track.platform
    }
}
