package com.onlyillegal.reelvault.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object VaultShapes {
    val BentoHero = RoundedCornerShape(28.dp)
    val BentoCard = RoundedCornerShape(24.dp)
    val BentoTile = RoundedCornerShape(20.dp)
    val BentoInner = RoundedCornerShape(16.dp)
    val Pill = CircleShape
    val SheetTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

private val VaultColorScheme = darkColorScheme(
    primary = VaultColors.PopWhite,
    onPrimary = VaultColors.DarkInk,
    secondary = VaultColors.PopIndigo,
    onSecondary = VaultColors.LightInk,
    tertiary = VaultColors.PopMarigold,
    onTertiary = VaultColors.DarkInk,
    background = VaultColors.CharcoalCanvas,
    onBackground = VaultColors.LightInk,
    surface = VaultColors.CharcoalElevated,
    onSurface = VaultColors.LightInk,
    surfaceVariant = VaultColors.CharcoalCard,
    onSurfaceVariant = VaultColors.MutedInk,
    error = VaultColors.PopCoral,
    onError = VaultColors.DarkInk,
    outline = VaultColors.CharcoalStroke
)

private val VaultTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.6.sp,
        color = VaultColors.LightInk
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 28.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.5.sp,
        color = VaultColors.LightInk
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
        color = VaultColors.LightInk
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.15).sp,
        color = VaultColors.LightInk
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        color = VaultColors.LightInk
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = VaultColors.MutedInk
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
        color = VaultColors.MutedInk
    )
)

private val MaterialShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun ReelVaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VaultColorScheme,
        typography = VaultTypography,
        shapes = MaterialShapes,
        content = content
    )
}
