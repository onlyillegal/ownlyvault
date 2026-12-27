package com.onlyillegal.reelvault.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Centralized pop-color bento design tokens for OwnlyVault.
 *
 * Canvas uses matte warm charcoal tones so pop accent cards and pills stand out
 * without overwhelming video/photo viewing screens (which stay pure #000000).
 */
object VaultColors {
    // Matte warm charcoal canvas hierarchy
    val CharcoalCanvas = Color(0xFF1A1A1A)
    val CharcoalDock = Color(0xFF141414)
    val CharcoalCard = Color(0xFF262626)
    val CharcoalElevated = Color(0xFF202020)
    val CharcoalStroke = Color(0x24FFFFFF)
    val CharcoalStrokeSubtle = Color(0x14FFFFFF)

    // Pop bento accent palette
    val PopIndigo = Color(0xFF6B73FF)     // Main Vault accents, featured cards, selected playlist pills
    val PopCoral = Color(0xFFFF6550)      // Private/NSFW accent cards, alert/retry cards, destructive actions
    val PopMarigold = Color(0xFFF9C952)   // Music accents, Favorites pills, quick-pick cards
    val PopIceBlue = Color(0xFFBFE3F7)    // Secondary tag/platform chips, info pills
    val PopSage = Color(0xFFC8D9CE)       // Storage/status pills, positive confirmation badges
    val PopWhite = Color(0xFFFFFFFF)      // Active pill fills, circular icon buttons, active dock indicator

    // Accessible high-contrast inks
    val DarkInk = Color(0xFF141414)       // Used on Yellow, Ice Blue, Mint, White, and Coral
    val LightInk = Color(0xFFFFFFFF)      // Used on Charcoal and Indigo
    val MutedInk = Color(0xFFA6A6AC)      // Secondary labels on dark charcoal
    val SubtleInk = Color(0xFF7D7D85)     // Tertiary metadata on dark charcoal
    val DarkInkMuted = Color(0xB3141414)  // ~70% dark ink for subtitles on bright pop cards

    // Playback / viewing surface black (kept pure #000000 for videos, photos, and chromeless YT)
    val PitchBlack = Color(0xFF000000)

    // Compatibility & semantic tokens used across screens and ShareReceiverActivity
    val ElevatedSheet = CharcoalElevated
    val GlassFill = Color(0xEB1A1A1A)
    val GlassFillStrong = Color(0xF5202020)
    val GlassFillSubtle = CharcoalCard
    val GlassBorder = CharcoalStrokeSubtle
    val GlassBorderSpecular = CharcoalStroke
    val TextPrimary = LightInk
    val TextSecondary = MutedInk
    val TextTertiary = SubtleInk
    val SavedCheck = PopSage
    val SubtleDanger = PopCoral
    val FavoriteHeart = PopCoral
}
