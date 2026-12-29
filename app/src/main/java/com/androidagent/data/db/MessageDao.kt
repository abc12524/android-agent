package com.androidagent.data.db

import androidx.room.*
import com.androidagent.data.model.Message
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getMessagesBySession(sessionId: String): Flow<List<Message>>

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getMessagesBySessionSync(sessionId: String): List<Message>

    /** 只取 id 大于指定消息后的历史（会话固定摘要后用于跳过旧消息）。 */
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId AND id > :afterId ORDER BY id ASC")
    suspend fun getMessagesAfterId(sessionId: String, afterId: Long): List<Message>

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): Message?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: Message): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(messages: List<Message>)

    @Delete
    suspend fun delete(message: Message)

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("SELECT COALESCE(SUM(promptTokens), 0) FROM messages WHERE sessionId = :sessionId AND timestamp >= :since AND promptTokens > 0")
    suspend fun getPromptTokensSince(sessionId: String, since: Long): Int

    @Query("SELECT COALESCE(SUM(completionTokens), 0) FROM messages WHERE sessionId = :sessionId AND timestamp >= :since AND completionTokens > 0")
    suspend fun getCompletionTokensSince(sessionId: String, since: Long): Int

    @Query("SELECT COALESCE(SUM(promptCacheHitTokens), 0) FROM messages WHERE sessionId = :sessionId AND timestamp >= :since AND promptCacheHitTokens > 0")
    suspend fun getCacheHitSince(sessionId: String, since: Long): Int

    @Query("SELECT COALESCE(SUM(promptCacheMissTokens), 0) FROM messages WHERE sessionId = :sessionId AND timestamp >= :since AND promptCacheMissTokens > 0")
    suspend fun getCacheMissSince(sessionId: String, since: Long): Int

    @Query("SELECT COALESCE(SUM(promptTokens), 0) FROM messages WHERE timestamp >= :since AND promptTokens > 0")
    suspend fun getAllPromptTokensSince(since: Long): Int

    @Query("SELECT COALESCE(SUM(completionTokens), 0) FROM messages WHERE timestamp >= :since AND completionTokens > 0")
    suspend fun getAllCompletionTokensSince(since: Long): Int

    @Query("SELECT COALESCE(SUM(promptCacheHitTokens), 0) FROM messages WHERE timestamp >= :since AND promptCacheHitTokens > 0")
    suspend fun getAllCacheHitSince(since: Long): Int

    @Query("SELECT COALESCE(SUM(promptCacheMissTokens), 0) FROM messages WHERE timestamp >= :since AND promptCacheMissTokens > 0")
    suspend fun getAllCacheMissSince(since: Long): Int
}
