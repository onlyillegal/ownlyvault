package com.onlyillegal.reelvault.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Supported platforms for manual Bulk Import Presets.
 * Strictly Reddit and YouTube only (no Instagram).
 */
enum class BulkPlatform {
    REDDIT,
    YOUTUBE
}

enum class RedditSort(val label: String) {
    HOT("Hot"),
    TOP_WEEK("Top Week"),
    TOP_MONTH("Top Month"),
    NEW("New");

    companion object {
        fun fromString(raw: String?): RedditSort =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: HOT
    }
}

@Entity(
    tableName = "bulk_presets",
    indices = [Index(value = ["createdAt"])]
)
data class BulkPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val targetCategory: VaultCategory,
    val lastLoadedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "bulk_sources",
    foreignKeys = [
        ForeignKey(
            entity = BulkPresetEntity::class,
            parentColumns = ["id"],
            childColumns = ["presetId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["presetId"])]
)
data class BulkSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val presetId: Long,
    val platform: BulkPlatform,
    val handleOrUrl: String,
    val displayName: String,
    val itemCount: Int = 10,
    val redditSort: String = RedditSort.HOT.name,
    val redditVideosOnly: Boolean = true,
    val lastLoadedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)
