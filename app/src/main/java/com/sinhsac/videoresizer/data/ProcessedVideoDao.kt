package com.sinhsac.videoresizer.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProcessedVideoDao {

    @Query(
        """
        SELECT * FROM processed_videos
        WHERE sourceHash = :sourceHash
          AND targetAspectRatioId = :targetAspectRatioId
          AND resizeMode = :resizeMode
        LIMIT 1
        """
    )
    suspend fun findProcessed(
        sourceHash: String,
        targetAspectRatioId: String,
        resizeMode: String
    ): ProcessedVideoEntity?

    @Query("SELECT * FROM processed_videos ORDER BY processedAt DESC")
    fun observeAll(): Flow<List<ProcessedVideoEntity>>

    @Query("SELECT COUNT(*) FROM processed_videos")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProcessedVideoEntity): Long

    @Query("DELETE FROM processed_videos WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM processed_videos")
    suspend fun deleteAll()
}
