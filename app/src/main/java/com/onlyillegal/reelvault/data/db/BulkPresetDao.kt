package com.onlyillegal.reelvault.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BulkPresetDao {

    @Query("SELECT * FROM bulk_presets ORDER BY createdAt DESC")
    fun observeAllPresets(): Flow<List<BulkPresetEntity>>

    @Query("SELECT * FROM bulk_sources ORDER BY createdAt ASC")
    fun observeAllSources(): Flow<List<BulkSourceEntity>>

    @Query("SELECT * FROM bulk_sources WHERE presetId = :presetId ORDER BY createdAt ASC")
    fun observeSourcesForPreset(presetId: Long): Flow<List<BulkSourceEntity>>

    @Query("SELECT * FROM bulk_presets WHERE id = :id LIMIT 1")
    suspend fun getPresetById(id: Long): BulkPresetEntity?

    @Query("SELECT * FROM bulk_sources WHERE presetId = :presetId ORDER BY createdAt ASC")
    suspend fun getSourcesForPreset(presetId: Long): List<BulkSourceEntity>

    @Query("SELECT * FROM bulk_sources WHERE id = :id LIMIT 1")
    suspend fun getSourceById(id: Long): BulkSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPreset(preset: BulkPresetEntity): Long

    @Update
    suspend fun updatePreset(preset: BulkPresetEntity)

    @Query("UPDATE bulk_presets SET name = :name, targetCategory = :targetCategory WHERE id = :id")
    suspend fun updatePresetNameAndCategory(id: Long, name: String, targetCategory: VaultCategory)

    @Query("UPDATE bulk_presets SET targetCategory = :targetCategory WHERE id = :id")
    suspend fun updatePresetTargetCategory(id: Long, targetCategory: VaultCategory)

    @Query("UPDATE bulk_presets SET lastLoadedAt = :timestamp WHERE id = :id")
    suspend fun updatePresetLastLoaded(id: Long, timestamp: Long)

    @Query("DELETE FROM bulk_presets WHERE id = :id")
    suspend fun deletePresetById(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSource(source: BulkSourceEntity): Long

    @Update
    suspend fun updateSource(source: BulkSourceEntity)

    @Query("UPDATE bulk_sources SET lastLoadedAt = :timestamp WHERE id = :id")
    suspend fun updateSourceLastLoaded(id: Long, timestamp: Long)

    @Query("DELETE FROM bulk_sources WHERE id = :id")
    suspend fun deleteSourceById(id: Long)
}
