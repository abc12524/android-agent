package com.androidagent.data.db

import androidx.room.*
import com.androidagent.data.model.TodoItem

@Dao
interface TodoDao {

    @Query("SELECT * FROM todo_items WHERE sessionId = :sessionId ORDER BY number ASC")
    suspend fun getItemsBySession(sessionId: String): List<TodoItem>

    @Query("SELECT * FROM todo_items WHERE sessionId = :sessionId AND number = :number LIMIT 1")
    suspend fun getByNumber(sessionId: String, number: Int): TodoItem?

    @Query("SELECT COALESCE(MAX(number), 0) FROM todo_items WHERE sessionId = :sessionId")
    suspend fun maxNumber(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM todo_items WHERE sessionId = :sessionId")
    suspend fun countBySession(sessionId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: TodoItem): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<TodoItem>)

    @Update
    suspend fun update(item: TodoItem)

    @Query("DELETE FROM todo_items WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)
}
