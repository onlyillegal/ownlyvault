package com.onlyillegal.reelvault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.onlyillegal.reelvault.data.db.PlaylistEntity
import com.onlyillegal.reelvault.data.db.ReelEntity
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick

enum class MediaSortOption(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    LONGEST("Longest"),
    SHORTEST("Shortest"),
    LARGEST("Largest File")
}

fun sortMediaItems(items: List<ReelEntity>, sort: MediaSortOption): List<ReelEntity> = when (sort) {
    MediaSortOption.NEWEST -> items.sortedByDescending { it.createdAt }
    MediaSortOption.OLDEST -> items.sortedBy { it.createdAt }
    MediaSortOption.LONGEST -> items.sortedByDescending { it.durationMs }
    MediaSortOption.SHORTEST -> items.sortedWith(
        compareBy<ReelEntity> { if (it.durationMs <= 0L) Long.MAX_VALUE else it.durationMs }
            .thenByDescending { it.createdAt }
    )
    MediaSortOption.LARGEST -> items.sortedByDescending { it.fileSizeBytes }
}

@Composable
fun SortDropdownChip(
    selected: MediaSortOption,
    onSelect: (MediaSortOption) -> Unit,
    modifier: Modifier = Modifier
) {
    val config = LocalGlassConfig.current
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .bounceClick(pressedScale = 0.94f) { expanded = true }
                .clip(CircleShape)
                .background(VaultColors.CharcoalCard)
                .border(1.dp, config.defaultBorderColor, CircleShape)
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Sort,
                contentDescription = "Sort",
                tint = VaultColors.PopIceBlue,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = selected.label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = VaultColors.LightInk
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = VaultColors.MutedInk,
                modifier = Modifier.size(14.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = VaultColors.CharcoalElevated,
            shape = VaultShapes.BentoTile
        ) {
            MediaSortOption.entries.forEach { option ->
                val isSelected = option == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) VaultColors.PopMarigold else VaultColors.LightInk
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    }
                )
            }
        }
    }
}

@Composable
fun TagChipsRow(tags: String, modifier: Modifier = Modifier) {
    val list = remember(tags) {
        tags.split(',').map { it.trim() }.filter { it.isNotBlank() }
    }
    if (list.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "TAGS",
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            ),
            color = VaultColors.MutedInk
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            list.forEach { tag ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(VaultColors.PopIceBlue)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "#$tag",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = VaultColors.DarkInk
                    )
                }
            }
        }
    }
}

@Composable
fun RenameAndTagsDialog(
    initialTitle: String,
    initialTags: String,
    onDismiss: () -> Unit,
    onSave: (title: String, tags: String) -> Unit
) {
    var titleText by remember(initialTitle) { mutableStateOf(initialTitle) }
    var tagsText by remember(initialTags) { mutableStateOf(initialTags) }
    val config = LocalGlassConfig.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.70f))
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
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "RENAME & TAGS",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.5.sp
                    ),
                    color = VaultColors.LightInk
                )

                GlassTextInput(
                    label = "Title",
                    value = titleText,
                    placeholder = "Display title",
                    onValueChange = { titleText = it }
                )

                GlassTextInput(
                    label = "Tags (comma-separated)",
                    value = tagsText,
                    placeholder = "chill, workout, fav",
                    onValueChange = { tagsText = it }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DialogActionButton(
                        label = "Cancel",
                        primary = false,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss
                    )
                    DialogActionButton(
                        label = "Save",
                        primary = true,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val normalizedTags = tagsText.split(',')
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                                .distinctBy { it.lowercase() }
                                .joinToString(", ")
                            onSave(titleText.trim().ifBlank { initialTitle }, normalizedTags)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun CreateOrRenamePlaylistDialog(
    title: String,
    initialName: String = "",
    confirmLabel: String = "Create",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val config = LocalGlassConfig.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.70f))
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
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = title.uppercase(),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.5.sp
                    ),
                    color = VaultColors.LightInk
                )
                GlassTextInput(
                    label = "Playlist name",
                    value = name,
                    placeholder = "e.g. Favorites, Late Night",
                    onValueChange = { name = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DialogActionButton(
                        label = "Cancel",
                        primary = false,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss
                    )
                    DialogActionButton(
                        label = confirmLabel,
                        primary = true,
                        enabled = name.trim().isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        onClick = { onConfirm(name.trim()) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    playlists: List<PlaylistEntity>,
    itemCount: Int,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistEntity) -> Unit,
    onRequestCreateNew: () -> Unit
) {
    val config = LocalGlassConfig.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = VaultShapes.SheetTop,
        containerColor = VaultColors.CharcoalElevated,
        contentColor = VaultColors.LightInk,
        scrimColor = Color.Black.copy(alpha = 0.68f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp)
        ) {
            Text(
                text = if (itemCount == 1) "ADD TO PLAYLIST" else "ADD $itemCount TO PLAYLIST",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.5.sp
                ),
                color = VaultColors.LightInk,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            )
            HorizontalDivider(color = config.defaultBorderColor)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .bounceClick(pressedScale = 0.97f, onClick = onRequestCreateNew)
                    .clip(VaultShapes.BentoInner)
                    .background(VaultColors.PopIndigo)
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(VaultColors.PopWhite),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = VaultColors.DarkInk,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "New playlist",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = VaultColors.LightInk
                )
            }

            if (playlists.isEmpty()) {
                Text(
                    text = "No playlists yet in this tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.MutedInk,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((playlists.size * 56).coerceAtMost(280).dp)
                ) {
                    items(playlists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectPlaylist(pl) }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VaultColors.CharcoalCard),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlaylistPlay,
                                    contentDescription = null,
                                    tint = VaultColors.PopIceBlue,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = pl.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = VaultColors.LightInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassTextInput(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val config = LocalGlassConfig.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = VaultColors.MutedInk
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaultShapes.BentoInner)
                .background(VaultColors.CharcoalCard)
                .border(1.dp, config.defaultBorderColor, VaultShapes.BentoInner)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.SubtleInk
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = VaultColors.LightInk),
                cursorBrush = SolidColor(VaultColors.PopMarigold),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DialogActionButton(
    label: String,
    primary: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(46.dp)
            .bounceClick(enabled = enabled, pressedScale = 0.95f, onClick = onClick)
            .clip(CircleShape)
            .background(
                when {
                    primary && enabled -> VaultColors.PopWhite
                    primary -> Color.White.copy(alpha = 0.25f)
                    else -> VaultColors.CharcoalCard
                }
            )
            .border(
                width = 1.dp,
                color = if (primary) Color.Transparent else VaultColors.CharcoalStrokeSubtle,
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = if (primary) VaultColors.DarkInk else VaultColors.LightInk
        )
    }
}
