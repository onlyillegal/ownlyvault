package com.onlyillegal.reelvault.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultMotion

enum class VaultTab {
    SFW,
    MUSIC,
    ADD,
    NSFW,
    SETTINGS
}

/**
 * Floating matte charcoal pill dock (#141414, subtle hairline border) with a crisp
 * sliding white active indicator capsule and dark #141414 active icon ink.
 * Exact 5-tab order:
 * 1. Main Vault (SFW)
 * 2. Music
 * 3. Add (+)
 * 4. Private (NSFW Lock)
 * 5. Settings (Gear)
 */
@Composable
fun LiquidGlassDock(
    activeTab: VaultTab,
    onSelectTab: (VaultTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val config = LocalGlassConfig.current
    val widthFraction = (config.dockWidthPercent / 100f).coerceIn(0.76f, 0.94f)
    val dockFill = VaultColors.CharcoalDock.copy(alpha = config.dockOpacity.coerceIn(0.78f, 0.99f))
    val borderColor = if (config.highContrastBorders) {
        Color.White.copy(alpha = 0.28f)
    } else {
        VaultColors.CharcoalStrokeSubtle
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 14.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .height(60.dp)
                .shadow(
                    elevation = 16.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.55f),
                    spotColor = Color.Black.copy(alpha = 0.55f)
                )
                .clip(CircleShape)
                .background(dockFill)
                .border(width = 1.dp, color = borderColor, shape = CircleShape)
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
            ) {
                val tabCount = VaultTab.entries.size
                val slotWidth = maxWidth / tabCount
                val targetOffset = slotWidth * activeTab.ordinal
                val indicatorOffset by animateDpAsState(
                    targetValue = targetOffset,
                    animationSpec = VaultMotion.dpSpring,
                    label = "dockActiveIndicatorOffset"
                )

                // Crisp sliding white capsule behind the active tab icon
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(slotWidth)
                        .fillMaxHeight()
                        .padding(horizontal = 2.dp)
                        .clip(CircleShape)
                        .background(VaultColors.PopWhite)
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DockIconSlot(
                        icon = Icons.Rounded.SmartDisplay,
                        contentDescription = "Main Vault",
                        selected = activeTab == VaultTab.SFW,
                        onClick = { onSelectTab(VaultTab.SFW) },
                        modifier = Modifier.weight(1f)
                    )
                    DockIconSlot(
                        icon = Icons.Rounded.MusicNote,
                        contentDescription = "Music",
                        selected = activeTab == VaultTab.MUSIC,
                        onClick = { onSelectTab(VaultTab.MUSIC) },
                        modifier = Modifier.weight(1f)
                    )
                    DockIconSlot(
                        icon = Icons.Rounded.Add,
                        contentDescription = "Add",
                        selected = activeTab == VaultTab.ADD,
                        onClick = { onSelectTab(VaultTab.ADD) },
                        modifier = Modifier.weight(1f)
                    )
                    DockIconSlot(
                        icon = Icons.Rounded.Lock,
                        contentDescription = "Private",
                        selected = activeTab == VaultTab.NSFW,
                        onClick = { onSelectTab(VaultTab.NSFW) },
                        modifier = Modifier.weight(1f)
                    )
                    DockIconSlot(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        selected = activeTab == VaultTab.SETTINGS,
                        onClick = { onSelectTab(VaultTab.SETTINGS) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DockIconSlot(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val iconTint by animateColorAsState(
        targetValue = if (selected) VaultColors.DarkInk else VaultColors.MutedInk,
        animationSpec = VaultMotion.colorSpring,
        label = "dockIconTint"
    )
    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> 0.86f
            selected -> 1.06f
            else -> 0.96f
        },
        animationSpec = VaultMotion.pressSpring,
        label = "dockIconScale"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier
                .size(23.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
        )
    }
}
