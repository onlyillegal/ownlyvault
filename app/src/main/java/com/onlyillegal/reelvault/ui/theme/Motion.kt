package com.onlyillegal.reelvault.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp

/**
 * Shared physics and transition specs for Apple-smooth micro-interactions across OwnlyVault.
 * GPU-only (graphicsLayer scale/alpha/translation) so list scrolling and paging stay silky.
 */
object VaultMotion {
    const val DampingFluid = 0.78f
    const val StiffnessFluid = Spring.StiffnessMediumLow

    fun <T> fluidSpring(): SpringSpec<T> = spring(
        dampingRatio = DampingFluid,
        stiffness = StiffnessFluid
    )

    val floatSpring: SpringSpec<Float> = spring(
        dampingRatio = DampingFluid,
        stiffness = StiffnessFluid
    )

    val dpSpring: SpringSpec<Dp> = spring(
        dampingRatio = DampingFluid,
        stiffness = StiffnessFluid
    )

    val colorSpring: SpringSpec<Color> = spring(
        dampingRatio = 0.85f,
        stiffness = StiffnessFluid
    )

    val pressSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.72f,
        stiffness = Spring.StiffnessMedium
    )

    val contentSizeSpring = spring<androidx.compose.ui.unit.IntSize>(
        dampingRatio = DampingFluid,
        stiffness = StiffnessFluid
    )

    fun tabTransition(forward: Boolean): ContentTransform {
        val dir = if (forward) 1 else -1
        return (fadeIn(animationSpec = tween(220)) +
            slideInHorizontally(animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow)) {
                (it * 0.045f * dir).toInt()
            }) togetherWith (fadeOut(animationSpec = tween(140)) +
            slideOutHorizontally(animationSpec = tween(160)) {
                (-it * 0.035f * dir).toInt()
            })
    }
}

/**
 * Tactile spring press-scale modifier for bento cards, pills, and action buttons.
 */
fun Modifier.bounceClick(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    haptic: Boolean = false,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = VaultMotion.pressSpring,
        label = "bounceClickScale"
    )
    val haptics = LocalHapticFeedback.current

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
        )
}

/**
 * Tactile spring press-scale modifier supporting both tap and long-press actions.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.bounceCombinedClick(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = VaultMotion.pressSpring,
        label = "bounceCombinedScale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onLongClick = onLongClick,
            onClick = onClick
        )
}
