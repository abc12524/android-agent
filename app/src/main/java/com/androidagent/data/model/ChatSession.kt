package com.androidagent.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 对话会话
 */
@Entity(tableName = "sessions")
data class ChatSession(
    @PrimaryKey
    val id: String,                 // 格式: "yyyyMMdd_HHmmss"
    val title: String = "新对话",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val messageCount: Int = 0,
    val totalPromptTokens: Int = 0,
    val totalCompletionTokens: Int = 0,
    val totalCacheHitTokens: Int = 0,
    val totalCacheMissTokens: Int = 0,
    val balance: String = "",
    val ovSessionId: String = "",
    /** todo 当前版本（每次 todo 增改 +1） */
    val todoVersion: Int = 0,
    /** 会话固定的摘要版本（压缩后固定） */
    val pinnedSummaryVersion: Int = 0,
    /** 固定摘要落库为 inject_user 消息的消息 ID（加载历史时只取 id 之后的消息） */
    val pinnedSummaryMessageId: Long = 0,
    /** 当前最新摘要版本号 */
    val summaryVersion: Int = 0
)
