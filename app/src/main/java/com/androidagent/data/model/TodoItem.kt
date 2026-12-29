package com.androidagent.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 会话待办（todo）：会话内短编号从 1 开始递增、不复用，不硬删除。
 * status: pending / in_progress / done / cancelled
 */
@Entity(tableName = "todo_items")
data class TodoItem(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sessionId: String,
    val number: Int,
    val content: String,
    val status: String = "pending",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
