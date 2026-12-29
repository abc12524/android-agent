package com.androidagent.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 会话级不可变摘要版本：每次压缩/编辑追加新版本，不修改旧行。
 * source: "compress"（compress_context） / "edit"（summary_edit） / "local"（本地兜底压缩）
 */
@Entity(
    tableName = "summary_versions",
    indices = [Index(value = ["sessionId", "version"], unique = true)]
)
data class SummaryVersion(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sessionId: String,
    val version: Int,
    val content: String,
    val baseVersion: Int = 0,
    val source: String = "edit",
    val createdAt: Long = System.currentTimeMillis()
)
