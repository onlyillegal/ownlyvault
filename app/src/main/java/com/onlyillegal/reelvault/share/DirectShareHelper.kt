package com.onlyillegal.reelvault.share

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat

object DirectShareHelper {
    const val SHORTCUT_SFW = "direct_share_sfw"
    const val SHORTCUT_NSFW = "direct_share_nsfw"
    const val SHORTCUT_MUSIC = "direct_share_music"
    const val SHORTCUT_GALLERY = "direct_share_gallery"

    const val ALIAS_SFW = "com.onlyillegal.reelvault.share.ShareToVaultAlias"
    const val ALIAS_NSFW = "com.onlyillegal.reelvault.share.ShareToPrivateAlias"
    const val ALIAS_MUSIC = "com.onlyillegal.reelvault.share.ShareToMusicAlias"
    const val ALIAS_GALLERY = "com.onlyillegal.reelvault.share.ShareToGalleryAlias"

    const val EXTRA_TARGET_CATEGORY = "extra_target_category"
    const val EXTRA_EXPORT_GALLERY_ONLY = "extra_export_gallery_only"

    /**
     * Clears any legacy dynamic Direct Share shortcuts so Android's Sharesheet doesn't show
     * duplicate entries alongside the 4 distinct <activity-alias> targets in AndroidManifest.xml.
     */
    fun publishShortcuts(context: Context) {
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        }
    }
}
