package com.androidagent.data.db

import androidx.room.*
import com.androidagent.data.model.SummaryVersion

@Dao
interface SummaryDao {

    @Query("SELECT COALESCE(MAX(version), 0) FROM summary_versions WHERE sessionId = :sessionId")
    suspend fun maxVersion(sessionId: String): Int

    @Query("SELECT * FROM summary_versions WHERE sessionId = :sessionId ORDER BY version DESC LIMIT 1")
    suspend fun getLatest(sessionId: String): SummaryVersion?

    @Query("SELECT * FROM summary_versions WHERE sessionId = :sessionId AND version = :version LIMIT 1")
    suspend fun getByVersion(sessionId: String, version: Int): SummaryVersion?

    @Query("SELECT * FROM summary_versions WHERE sessionId = :sessionId ORDER BY version DESC")
    suspend fun listBySession(sessionId: String): List<SummaryVersion>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(version: SummaryVersion): Long

    @Query("DELETE FROM summary_versions WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)
}
