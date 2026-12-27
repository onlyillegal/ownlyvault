package com.onlyillegal.reelvault.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.prefs.VaultSettings
import com.onlyillegal.reelvault.data.storage.StorageUsage
import com.onlyillegal.reelvault.ui.components.BentoArrowBadge
import com.onlyillegal.reelvault.ui.components.BentoScreenTitle
import com.onlyillegal.reelvault.ui.components.FormatUtils
import com.onlyillegal.reelvault.ui.components.GlassConfirmDialog
import com.onlyillegal.reelvault.ui.components.LocalGlassConfig
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultMotion
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: VaultSettings,
    storageUsage: StorageUsage?,
    hasCookies: Boolean,
    savedCookieDomains: List<String>,
    isUpdatingExtractor: Boolean,
    extractorStatus: String?,
    onUpdateExtractor: () -> Unit,
    onResetBinariesAndUpdate: () -> Unit,
    onOpenCookieLogin: () -> Unit,
    onImportRawCookies: (String) -> Unit,
    onClearCookies: () -> Unit,
    onSetPureBlackAmoled: (Boolean) -> Unit,
    onSetHighContrastBorders: (Boolean) -> Unit,
    onSetGlassBlurRadius: (Float) -> Unit,
    onSetDockOpacity: (Float) -> Unit,
    onSetDockWidthPercent: (Int) -> Unit,
    onSetDefaultLaunchTab: (String) -> Unit,
    onSetGridColumns: (Int) -> Unit,
    onSetShowGridBadges: (Boolean) -> Unit,
    onSetAutoNext: (Boolean) -> Unit,
    onSetStartMuted: (Boolean) -> Unit,
    onSetPinchToZoom: (Boolean) -> Unit,
    onSetHoldRight2x: (Boolean) -> Unit,
    onSetDoubleTapFavorite: (Boolean) -> Unit,
    onSetTapToMute: (Boolean) -> Unit,
    onSetBiometricEnabled: (Boolean) -> Unit,
    onSetAutoLockOnStop: (Boolean) -> Unit,
    onSetAlwaysSecureWindow: (Boolean) -> Unit,
    onClearTemp: () -> Unit,
    onCleanOrphans: () -> Unit = {},
    onExportBackup: () -> Unit = {},
    onImportBackup: () -> Unit = {},
    onCopyFullBackupCode: () -> Unit = {},
    onRestoreFullBackupCode: (String) -> Unit = {},
    onVerifyNukePrivate: (onVerified: () -> Unit) -> Unit,
    onNukeCategory: (VaultCategory) -> Unit
) {
    val config = LocalGlassConfig.current
    var showPasteCookiesDialog by remember { mutableStateOf(false) }
    var showRestoreCodeDialog by remember { mutableStateOf(false) }
    var confirmNukeCategory by remember { mutableStateOf<VaultCategory?>(null) }
    var confirmCleanOrphans by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(config.canvasColor)
            .statusBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 114.dp
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                BentoScreenTitle(
                    title = "SETTINGS",
                    subtitle = "Storage, backup, sessions & controls",
                    accentColor = VaultColors.PopSage,
                    leadingIcon = Icons.Rounded.Settings,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                )
            }

            // 1. STORAGE BREAKDOWN HERO BENTO CARD (Periwinkle #6B73FF + Sage #C8D9CE pills)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoHero)
                        .background(VaultColors.PopIndigo)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Storage,
                                    contentDescription = null,
                                    tint = VaultColors.LightInk,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "STORAGE BREAKDOWN",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Black,
                                        letterSpacing = 0.8.sp
                                    ),
                                    color = Color.White.copy(alpha = 0.84f)
                                )
                                Text(
                                    text = storageUsage?.let { FormatUtils.formatBytes(it.totalBytes) } ?: "—",
                                    style = MaterialTheme.typography.headlineLarge.copy(
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.Black
                                    ),
                                    color = VaultColors.LightInk
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f, haptic = true) { confirmCleanOrphans = true }
                                .clip(CircleShape)
                                .background(VaultColors.PopWhite)
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = null,
                                    tint = VaultColors.DarkInk,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Clean up",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = VaultColors.DarkInk
                                )
                            }
                        }
                    }

                    // Pill metrics for Vault, Private, Music, and Total
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StorageMetricPill(
                            label = "VAULT",
                            value = storageUsage?.let { FormatUtils.formatBytes(it.sfwBytes) } ?: "—",
                            meta = storageUsage?.let { "${it.sfwVideoCount}v · ${it.sfwPhotoCount}p" } ?: "",
                            containerColor = VaultColors.PopSage,
                            modifier = Modifier.weight(1f)
                        )
                        StorageMetricPill(
                            label = "PRIVATE",
                            value = storageUsage?.let { FormatUtils.formatBytes(it.nsfwBytes) } ?: "—",
                            meta = storageUsage?.let { "${it.nsfwVideoCount}v · ${it.nsfwPhotoCount}p" } ?: "",
                            containerColor = VaultColors.PopSage,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StorageMetricPill(
                            label = "MUSIC",
                            value = storageUsage?.let { FormatUtils.formatBytes(it.musicBytes) } ?: "—",
                            meta = storageUsage?.let { "${it.musicTrackCount} tracks" } ?: "",
                            containerColor = VaultColors.PopSage,
                            modifier = Modifier.weight(1f)
                        )
                        StorageMetricPill(
                            label = "TOTAL",
                            value = storageUsage?.let { FormatUtils.formatBytes(it.totalBytes) } ?: "—",
                            meta = "Temp: ${storageUsage?.let { FormatUtils.formatBytes(it.tempBytes) } ?: "—"}",
                            containerColor = VaultColors.PopWhite,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Exports save untouched to Movies/ReelVault & Pictures/ReelVault.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = Color.White.copy(alpha = 0.80f),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(
                            modifier = Modifier
                                .bounceClick(pressedScale = 0.94f, onClick = onClearTemp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.18f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = null,
                                tint = VaultColors.LightInk,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Temp",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = VaultColors.LightInk
                            )
                        }
                    }
                }
            }

            // 2. BACKUP & RESTORE BENTO CARD (Marigold #F9C952)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.PopMarigold)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "BACKUP & RESTORE",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.6.sp
                                ),
                                color = VaultColors.DarkInk
                            )
                            Text(
                                text = "RVB1 code (incl. cookies) + JSON export",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.DarkInkMuted
                            )
                        }
                        BentoArrowBadge(
                            size = 34.dp,
                            containerColor = VaultColors.PopWhite,
                            iconTint = VaultColors.DarkInk
                        )
                    }
                    ActionRow(
                        icon = Icons.Rounded.Upload,
                        title = "Export Backup (JSON)",
                        subtitle = "Links, titles, tags, favorites & playlists (no cookies)",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = onExportBackup
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.14f))
                    ActionRow(
                        icon = Icons.Rounded.Download,
                        title = "Import Backup (JSON)",
                        subtitle = "Merge playlists, tags & queue missing links",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = onImportBackup
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.14f))
                    ActionRow(
                        icon = Icons.Rounded.ContentCopy,
                        title = "Copy Full Backup Code",
                        subtitle = "RVB1 code incl. saved cookies — store privately",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = onCopyFullBackupCode
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.14f))
                    ActionRow(
                        icon = Icons.Rounded.ContentPaste,
                        title = "Restore from Backup Code",
                        subtitle = "Paste RVB1:... to restore cookies, playlists & links",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = { showRestoreCodeDialog = true }
                    )
                }
            }

            // 3. COOKIES & ACCOUNT BENTO CARD (Ice Blue #BFE3F7)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.PopIceBlue)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "COOKIES & ACCOUNT",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.6.sp
                                ),
                                color = VaultColors.DarkInk
                            )
                            Text(
                                text = if (hasCookies) "Active session cookies stored privately"
                                else "Optional sign-in for private/age-gated links",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.DarkInkMuted
                            )
                        }
                        if (hasCookies) {
                            Box(
                                modifier = Modifier
                                    .bounceClick(pressedScale = 0.94f, onClick = onClearCookies)
                                    .clip(CircleShape)
                                    .background(VaultColors.PopCoral)
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = VaultColors.DarkInk
                                )
                            }
                        }
                    }
                    ActionRow(
                        icon = Icons.Rounded.Cookie,
                        title = "WebView Login & Cookie Exporter",
                        subtitle = "Sign in to Instagram / Reddit / YouTube",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = onOpenCookieLogin
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.14f))
                    ActionRow(
                        icon = Icons.Rounded.SaveAlt,
                        title = "Paste Netscape cookies.txt",
                        subtitle = "Import cookies exported from desktop browser",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = { showPasteCookiesDialog = true }
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.14f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Saved Domains",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = VaultColors.DarkInk
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        if (savedCookieDomains.isEmpty()) {
                            Text(
                                text = "None",
                                style = MaterialTheme.typography.labelMedium,
                                color = VaultColors.DarkInkMuted
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                savedCookieDomains.forEach { domain ->
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(VaultColors.PopWhite)
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = "$domain ✓",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = VaultColors.DarkInk
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. EXTRACTOR ENGINE (Charcoal Card)
            item { SectionLabel("EXTRACTOR ENGINE") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                ) {
                    ActionRow(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        title = "Update Extractor (yt-dlp Nightly)",
                        subtitle = extractorStatus ?: "Version: ${settings.ytDlpVersion}",
                        loading = isUpdatingExtractor,
                        enabled = !isUpdatingExtractor,
                        onClick = onUpdateExtractor
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ActionRow(
                        icon = Icons.Rounded.RestartAlt,
                        title = "Reset Binaries & Re-fetch Nightly",
                        subtitle = "Clears stale extracted yt-dlp binary & forces update",
                        enabled = !isUpdatingExtractor,
                        onClick = onResetBinariesAndUpdate
                    )
                }
            }

            // 5. SECURITY
            item { SectionLabel("SECURITY & PRIVACY") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                ) {
                    ToggleRow(
                        icon = Icons.Rounded.Fingerprint,
                        title = "Fingerprint / Device Lock",
                        subtitle = "Required after confirmation prompt on locked tab",
                        checked = settings.biometricEnabled,
                        onCheckedChange = onSetBiometricEnabled
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        icon = Icons.Rounded.Security,
                        title = "Auto-Lock on Background",
                        subtitle = "Lock private section immediately on ON_STOP",
                        checked = settings.autoLockOnStop,
                        onCheckedChange = onSetAutoLockOnStop
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        title = "Always Mask Screenshots",
                        subtitle = "Apply FLAG_SECURE on SFW and Add tabs too",
                        checked = settings.alwaysSecureWindow,
                        onCheckedChange = onSetAlwaysSecureWindow
                    )
                }
            }

            // 6. DISPLAY & DOCK
            item { SectionLabel("DISPLAY & DOCK") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                ) {
                    ToggleRow(
                        title = "Pure Pitch-Black AMOLED",
                        subtitle = if (settings.pureBlackAmoled) "#000000 true black canvas" else "#1A1A1A matte warm charcoal",
                        checked = settings.pureBlackAmoled,
                        onCheckedChange = onSetPureBlackAmoled
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        title = "High-Contrast Borders",
                        subtitle = "Crisper hairline rims around cards & dock",
                        checked = settings.highContrastBorders,
                        onCheckedChange = onSetHighContrastBorders
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    SliderRow(
                        title = "Glass Blur Radius",
                        valueLabel = "${settings.glassBlurRadius.roundToInt()} px",
                        value = settings.glassBlurRadius,
                        valueRange = 0f..40f,
                        onValueChange = onSetGlassBlurRadius
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    SliderRow(
                        title = "Dock Opacity",
                        valueLabel = "${(settings.dockOpacity * 100).roundToInt()}%",
                        value = settings.dockOpacity,
                        valueRange = 0.45f..0.96f,
                        onValueChange = onSetDockOpacity
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    PresetRow(
                        title = "Dock Width",
                        options = listOf(72 to "72%", 80 to "80%", 90 to "90%"),
                        selected = settings.dockWidthPercent,
                        onSelect = onSetDockWidthPercent
                    )
                }
            }

            // 7. NAVIGATION & GRID
            item { SectionLabel("NAVIGATION & GRID") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                ) {
                    PresetRow(
                        title = "Default Launch Tab",
                        options = listOf("SFW" to "Main Vault", "ADD" to "Add (+)"),
                        selected = settings.defaultLaunchTab,
                        onSelect = onSetDefaultLaunchTab
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    PresetRow(
                        title = "Grid Columns",
                        options = listOf(2 to "2", 3 to "3", 4 to "4"),
                        selected = settings.gridColumns,
                        onSelect = onSetGridColumns
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        title = "Show Media Badges",
                        subtitle = "Display ▶ duration, IMG, and carousel slide count",
                        checked = settings.showGridBadges,
                        onCheckedChange = onSetShowGridBadges
                    )
                }
            }

            // 8. PLAYBACK & GESTURES
            item { SectionLabel("PLAYBACK & GESTURES") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.CharcoalCard)
                        .border(1.dp, config.defaultBorderColor, VaultShapes.BentoCard)
                ) {
                    ToggleRow(
                        icon = Icons.Rounded.Tune,
                        title = "Auto-Scroll",
                        subtitle = if (settings.autoNext) "Advances to next video when finished" else "Loops current video",
                        checked = settings.autoNext,
                        onCheckedChange = onSetAutoNext
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        title = "Start Muted",
                        subtitle = "Mute audio when opening the video viewer",
                        checked = settings.startMuted,
                        onCheckedChange = onSetStartMuted
                    )
                    HorizontalDivider(color = config.defaultBorderColor)
                    ToggleRow(
                        title = "Pinch-to-Zoom",
                        subtitle = "Zoom videos & photos manually beyond Fit",
                        checked = settings.pinchToZoomEnabled,
                        onCheckedChange = onSetPinchToZoom
                    )
                }
            }

            // 9. DANGER ZONE (Coral #FF6550 — Nuke Public, Nuke Private, Nuke Music; NO "Nuke All")
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaultShapes.BentoCard)
                        .background(VaultColors.PopCoral)
                ) {
                    Text(
                        text = "DANGER ZONE",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.7.sp
                        ),
                        color = VaultColors.DarkInk,
                        modifier = Modifier.padding(start = 18.dp, top = 16.dp, bottom = 4.dp)
                    )
                    ActionRow(
                        icon = Icons.Rounded.DeleteForever,
                        title = "Nuke Public",
                        subtitle = "Delete all public videos, photos & carousels",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = { confirmNukeCategory = VaultCategory.SFW }
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.16f))
                    ActionRow(
                        icon = Icons.Rounded.Fingerprint,
                        title = "Nuke Private",
                        subtitle = "Requires unlock • Delete all private items",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = {
                            onVerifyNukePrivate {
                                confirmNukeCategory = VaultCategory.NSFW
                            }
                        }
                    )
                    HorizontalDivider(color = VaultColors.DarkInk.copy(alpha = 0.16f))
                    ActionRow(
                        icon = Icons.Rounded.DeleteForever,
                        title = "Nuke Music",
                        subtitle = "Delete all saved music tracks",
                        tint = VaultColors.DarkInk,
                        subtitleColor = VaultColors.DarkInkMuted,
                        onClick = { confirmNukeCategory = VaultCategory.MUSIC }
                    )
                }
            }
        }
    }

    if (showPasteCookiesDialog) {
        PasteCookiesDialog(
            onDismiss = { showPasteCookiesDialog = false },
            onSave = { content ->
                onImportRawCookies(content)
                showPasteCookiesDialog = false
            }
        )
    }

    if (showRestoreCodeDialog) {
        RestoreBackupCodeDialog(
            onDismiss = { showRestoreCodeDialog = false },
            onRestore = { code ->
                showRestoreCodeDialog = false
                onRestoreFullBackupCode(code)
            }
        )
    }

    confirmNukeCategory?.let { target ->
        val (title, message) = when (target) {
            VaultCategory.SFW -> "Nuke Public vault?" to
                "Permanently deletes all public items and files. Private, Music, and saved cookies stay intact."
            VaultCategory.NSFW -> "Nuke Private vault?" to
                "Permanently deletes all private items and files. Public, Music, and saved cookies stay intact."
            VaultCategory.MUSIC -> "Nuke Music vault?" to
                "Permanently deletes all music items and files. Public, Private, and saved cookies stay intact."
        }
        GlassConfirmDialog(
            title = title,
            message = message,
            confirmLabel = "Delete All",
            isDestructive = true,
            onCancel = { confirmNukeCategory = null },
            onConfirm = {
                confirmNukeCategory = null
                onNukeCategory(target)
            }
        )
    }

    if (confirmCleanOrphans) {
        GlassConfirmDialog(
            title = "Clean up orphaned files?",
            message = "Deletes unreferenced media/thumbnail files in app-private storage and removes database rows whose local files are missing.",
            confirmLabel = "Clean Up",
            onCancel = { confirmCleanOrphans = false },
            onConfirm = {
                confirmCleanOrphans = false
                onCleanOrphans()
            }
        )
    }
}

@Composable
private fun StorageMetricPill(
    label: String,
    value: String,
    meta: String,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(VaultShapes.BentoInner)
            .background(containerColor)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.7.sp
            ),
            color = VaultColors.DarkInkMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 17.sp,
                fontWeight = FontWeight.Black
            ),
            color = VaultColors.DarkInk
        )
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                color = VaultColors.DarkInkMuted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 11.sp,
            letterSpacing = 0.9.sp,
            fontWeight = FontWeight.Black
        ),
        color = VaultColors.MutedInk,
        modifier = Modifier.padding(start = 6.dp, top = 2.dp)
    )
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    loading: Boolean = false,
    enabled: Boolean = true,
    tint: Color = VaultColors.LightInk,
    subtitleColor: Color = VaultColors.MutedInk,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = tint
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = tint
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = VaultColors.PopIceBlue,
                modifier = Modifier.size(21.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = VaultColors.LightInk
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = VaultColors.MutedInk
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VaultColors.DarkInk,
                checkedTrackColor = VaultColors.PopSage,
                uncheckedThumbColor = VaultColors.MutedInk,
                uncheckedTrackColor = VaultColors.CharcoalDock,
                uncheckedBorderColor = VaultColors.CharcoalStrokeSubtle
            )
        )
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = VaultColors.LightInk
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(VaultColors.CharcoalDock)
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                    color = VaultColors.PopMarigold
                )
            }
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = VaultColors.PopWhite,
                activeTrackColor = VaultColors.PopIndigo,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }
}

@Composable
private fun <T> PresetRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit
) {
    val config = LocalGlassConfig.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = VaultColors.LightInk,
            modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, label) ->
                val isSelected = value == selected
                val bg by animateColorAsState(
                    targetValue = if (isSelected) VaultColors.PopWhite else VaultColors.CharcoalDock,
                    animationSpec = VaultMotion.colorSpring,
                    label = "presetBg"
                )
                val fg by animateColorAsState(
                    targetValue = if (isSelected) VaultColors.DarkInk else VaultColors.MutedInk,
                    animationSpec = VaultMotion.colorSpring,
                    label = "presetFg"
                )
                Box(
                    modifier = Modifier
                        .bounceClick(pressedScale = 0.94f) { onSelect(value) }
                        .clip(CircleShape)
                        .background(bg)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) Color.Transparent else config.defaultBorderColor,
                            shape = CircleShape
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = fg
                    )
                }
            }
        }
    }
}

@Composable
private fun PasteCookiesDialog(
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf("") }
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
                    .border(1.dp, VaultColors.CharcoalStroke, VaultShapes.BentoHero)
                    .clickable(enabled = false) {}
                    .navigationBarsPadding()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "PASTE NETSCAPE COOKIES.TXT",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.5.sp
                    ),
                    color = VaultColors.PopIceBlue
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(VaultShapes.BentoInner)
                        .background(VaultColors.CharcoalDock)
                        .border(1.dp, VaultColors.CharcoalStrokeSubtle, VaultShapes.BentoInner)
                        .padding(12.dp)
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = "# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t...",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = VaultColors.SubtleInk
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = VaultColors.LightInk
                        ),
                        cursorBrush = SolidColor(VaultColors.PopIceBlue),
                        modifier = Modifier.fillMaxSize()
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
                            "Cancel",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = VaultColors.LightInk
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .bounceClick(enabled = text.isNotBlank(), pressedScale = 0.95f) { onSave(text) }
                            .clip(CircleShape)
                            .background(
                                if (text.isNotBlank()) VaultColors.PopIceBlue else Color.White.copy(alpha = 0.2f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Save Cookies",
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

@Composable
private fun RestoreBackupCodeDialog(
    onDismiss: () -> Unit,
    onRestore: (String) -> Unit
) {
    var text by remember { mutableStateOf("") }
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
                    .border(1.dp, VaultColors.CharcoalStroke, VaultShapes.BentoHero)
                    .clickable(enabled = false) {}
                    .navigationBarsPadding()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "RESTORE FROM BACKUP CODE",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.5.sp
                    ),
                    color = VaultColors.PopMarigold
                )
                Text(
                    text = "Paste your RVB1:... code. Cookies, playlists, tags, favorites, and missing item queues will be restored.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.MutedInk
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(VaultShapes.BentoInner)
                        .background(VaultColors.CharcoalDock)
                        .border(1.dp, VaultColors.CharcoalStrokeSubtle, VaultShapes.BentoInner)
                        .padding(12.dp)
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = "RVB1:...",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = VaultColors.SubtleInk
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = VaultColors.LightInk
                        ),
                        cursorBrush = SolidColor(VaultColors.PopMarigold),
                        modifier = Modifier.fillMaxSize()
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
                            "Cancel",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = VaultColors.LightInk
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .bounceClick(enabled = text.isNotBlank(), pressedScale = 0.95f) { onRestore(text.trim()) }
                            .clip(CircleShape)
                            .background(
                                if (text.isNotBlank()) VaultColors.PopMarigold else Color.White.copy(alpha = 0.2f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Restore",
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
