package com.androidagent.data.tools

import android.content.Context
import com.androidagent.data.db.AppDatabase
import com.androidagent.data.model.SummaryVersion
import com.androidagent.data.model.TodoItem
import com.androidagent.data.todo.SummaryOps
import com.androidagent.data.todo.TodoBlock
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 工具族：work_state —— todo 与可编辑摘要的统一入口（两段式 {action, params}）。
 *  - todo_list / todo_add / todo_update：会话待办（短编号 #N，不硬删除，修改需 base_version）；
 *  - summary_get / summary_edit：会话级不可变摘要版本（summary_edit 需 base_version，
 *    局部替换 old_text 或追加 new_text，生成新版本，不压缩上下文）。
 */
class WorkStateTool(
    private val context: Context,
    private val registry: ToolRegistry
) : Tool {

    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val db = AppDatabase.getInstance(context)

    private val subs = listOf(
        SubTool(
            "todo_list", "查看 todo 清单与版本",
            "todo_list: 无参数；返回 version / items / counts",
            requiresParams = false
        ),
        SubTool(
            "todo_add", "新增待办",
            "todo_add: 参数 items = [{content}]（也兼容单个 content）；可选 base_version",
            requiresParams = true
        ),
        SubTool(
            "todo_update", "更新待办内容或状态",
            "todo_update: 参数 base_version 必填；items = [{id, content?, status?}] 或单个 id/status/content；" +
                "id 支持 3 或 #3；status = pending|in_progress|done|cancelled",
            requiresParams = true
        ),
        SubTool(
            "summary_get", "查看摘要/版本（可分页）",
            "summary_get: 可选 version（或 base_version 作别名，默认最新）、offset（默认 0）、max_chars（默认 8000）",
            requiresParams = false
        ),
        SubTool(
            "summary_edit", "编辑摘要生成新版本",
            "summary_edit: 参数 base_version 必填（须等于当前最新版本）；" +
                "传 old_text（须唯一匹配）+ 可选 new_text 局部替换/删除，不传 old_text 则追加 new_text",
            requiresParams = true
        ),
    )

    override val name: String = "work_state"

    override val description: String =
        "工作状态：todo 是会话待办，摘要记录背景/结论/注意事项。子工具：" +
            subs.joinToString(" / ") { it.name } +
            "。todo_add 增待办；todo_update 改内容或状态（需 base_version）；summary_get 查看摘要版本（可分页）；" +
            "summary_edit 局部替换或追加生成新版本（需 base_version，不压缩上下文）；" +
            "需要交接压缩请调用 compress_context。todo 快照块以版本号最大的最新块为准。"

    override val parameters: Map<String, Any> = familyParameters(subs)

    override suspend fun execute(args: Map<String, Any>): String {
        val action = (args["action"] as? String)?.trim().orEmpty()
        if (action.isBlank()) return manifestOf(name, subs)
        val sub = subs.firstOrNull { it.name == action }
            ?: return err("未知子工具：$action", "bad_request")
        val p = familyParams(args)
        if (sub.requiresParams && p.isEmpty()) return usageOf(name, sub)

        val sessionId = registry.currentSessionId
        if (sessionId.isBlank()) return err("无法确定当前会话，work_state 未执行", "no_session")

        return withContext(Dispatchers.IO) {
            try {
                val result = when (action) {
                    "todo_list" -> doTodoList(sessionId)
                    "todo_add" -> doTodoAdd(sessionId, p)
                    "todo_update" -> doTodoUpdate(sessionId, p)
                    "summary_get" -> doSummaryGet(sessionId, p)
                    "summary_edit" -> doSummaryEdit(sessionId, p)
                    else -> return@withContext err("未知子工具：$action", "bad_request")
                }
                result
            } catch (e: WsError) {
                errWith(e.message ?: e.code, e.code, e.extra)
            } catch (e: Exception) {
                err("work_state 执行失败：${e.message ?: e.javaClass.simpleName}", "internal")
            }
        }
    }

    // ==================== todo ====================

    private suspend fun doTodoList(sessionId: String): String {
        val session = db.sessionDao().getSession(sessionId)
            ?: throw WsError("会话不存在：$sessionId", "no_session")
        val items = db.todoDao().getItemsBySession(sessionId)
        val data = items.map { it.toData() }
        val counts = TodoBlock.countsOf(data)
        val body = linkedMapOf<String, Any?>(
            "kind" to "todo",
            "version" to session.todoVersion,
            "items" to items.map { todoPublic(it) },
            "counts" to counts,
        )
        return ok(body)
    }

    private suspend fun doTodoAdd(sessionId: String, p: Map<String, Any>): String {
        val session = db.sessionDao().getSession(sessionId)
            ?: throw WsError("会话不存在：$sessionId", "no_session")
        var rawItems = p["items"] as? List<*>
        if (rawItems == null && p["content"] != null) {
            rawItems = listOf(mapOf("content" to p["content"]))
        }
        if (rawItems.isNullOrEmpty()) {
            throw WsError("todo_add 需要 items 数组（元素为 {content}）", "bad_request")
        }
        val contents = ArrayList<String>()
        for (raw in rawItems) {
            val text = when (raw) {
                is Map<*, *> -> (raw["content"] as? String)?.trim().orEmpty()
                is String -> raw.trim()
                else -> ""
            }
            if (text.isEmpty()) throw WsError("待办内容不能为空", "empty")
            if (text.length > TodoBlock.TODO_MAX_CONTENT_CHARS) {
                throw WsError(
                    "单条待办内容超过上限 ${TodoBlock.TODO_MAX_CONTENT_CHARS} 字符",
                    "too_long",
                    mapOf("limit" to TodoBlock.TODO_MAX_CONTENT_CHARS)
                )
            }
            contents.add(text)
        }
        val current = session.todoVersion
        val baseVersion = intArg(p, "base_version")
        if (p.containsKey("base_version") && p["base_version"] != null &&
            p["base_version"].toString().isNotEmpty() && baseVersion == null
        ) {
            throw WsError("base_version 必须是整数", "bad_request")
        }
        if (baseVersion != null && baseVersion != current) {
            throw WsError(
                "版本冲突：当前版本为 $current，提交基于版本 $baseVersion",
                "version_conflict",
                mapOf("current_version" to current)
            )
        }
        val existingCount = db.todoDao().countBySession(sessionId)
        if (existingCount + contents.size > TodoBlock.TODO_MAX_ITEMS) {
            throw WsError(
                "会话 todo 条目数超过上限 ${TodoBlock.TODO_MAX_ITEMS}",
                "too_many",
                mapOf("limit" to TodoBlock.TODO_MAX_ITEMS)
            )
        }
        val newVersion = current + 1
        var maxNum = db.todoDao().maxNumber(sessionId)
        val now = System.currentTimeMillis()
        val changes = ArrayList<Map<String, Any?>>()
        val inserted = ArrayList<TodoItem>()
        for (text in contents) {
            val number = ++maxNum
            val item = TodoItem(
                sessionId = sessionId,
                number = number,
                content = text,
                status = "pending",
                createdAt = now,
                updatedAt = now
            )
            val id = db.todoDao().insert(item)
            val saved = item.copy(id = id)
            inserted.add(saved)
            changes.add(
                linkedMapOf(
                    "id" to "#$number",
                    "number" to number,
                    "content" to text,
                    "status" to "pending"
                )
            )
        }
        db.sessionDao().updateTodoVersion(sessionId, newVersion)
        val all = db.todoDao().getItemsBySession(sessionId)
        val data = all.map { it.toData() }
        val counts = TodoBlock.countsOf(data)
        val block = TodoBlock.buildTodoBlockFromItems(data, newVersion, counts)
        val body = linkedMapOf<String, Any?>(
            "kind" to "todo",
            "version" to newVersion,
            "changes" to changes,
            "counts" to counts,
        )
        if (block != null) body["todo"] = block
        return ok(body)
    }

    private suspend fun doTodoUpdate(sessionId: String, p: Map<String, Any>): String {
        val session = db.sessionDao().getSession(sessionId)
            ?: throw WsError("会话不存在：$sessionId", "no_session")
        if (!p.containsKey("base_version") || p["base_version"] == null ||
            p["base_version"].toString().trim().isEmpty()
        ) {
            throw WsError("缺少 base_version，无法校验并发修改", "missing_base_version")
        }
        val baseVersion = intArg(p, "base_version")
            ?: throw WsError("base_version 必须是整数", "bad_request")
        val current = session.todoVersion
        if (baseVersion != current) {
            throw WsError(
                "版本冲突：当前版本为 $current，提交基于版本 $baseVersion",
                "version_conflict",
                mapOf("current_version" to current)
            )
        }

        var rawUpdates = p["items"] as? List<*>
        if (rawUpdates == null && p["id"] != null) {
            val single = LinkedHashMap<String, Any?>()
            single["id"] = p["id"]
            if (p.containsKey("content") && p["content"] != null) single["content"] = p["content"]
            if (p.containsKey("status") && p["status"] != null) single["status"] = p["status"]
            rawUpdates = listOf(single)
        }
        if (rawUpdates.isNullOrEmpty()) {
            throw WsError("todo_update 需要 items 数组（{id, content?, status?}）或 id", "bad_request")
        }

        data class Resolved(val item: TodoItem, val content: String, val status: String)

        val resolved = ArrayList<Resolved>()
        for (raw in rawUpdates) {
            val u = raw as? Map<*, *> ?: throw WsError("items 每一项必须是对象", "bad_request")
            val idVal = u["id"] ?: u["number"]
            val ident = idVal?.toString()?.trim().orEmpty()
            val number = when (idVal) {
                is Number -> idVal.toDouble().toInt()
                else -> parseTodoNumber(ident)
            } ?: throw WsError("todo 不存在：$ident", "not_found", mapOf("id" to ident))
            val item = db.todoDao().getByNumber(sessionId, number)
                ?: throw WsError("todo 不存在：$ident", "not_found", mapOf("id" to ident))
            val hasContent = u.containsKey("content") && u["content"] != null
            val hasStatus = u.containsKey("status") && u["status"] != null
            if (!hasContent && !hasStatus) {
                throw WsError("需要提供 content 或 status 才能更新", "bad_request")
            }
            var content = item.content
            var status = item.status
            if (hasContent) {
                content = (u["content"] as? String)?.trim().orEmpty()
                if (content.isEmpty()) throw WsError("待办内容不能为空", "empty")
                if (content.length > TodoBlock.TODO_MAX_CONTENT_CHARS) {
                    throw WsError(
                        "单条待办内容超过上限 ${TodoBlock.TODO_MAX_CONTENT_CHARS} 字符",
                        "too_long",
                        mapOf("limit" to TodoBlock.TODO_MAX_CONTENT_CHARS)
                    )
                }
            }
            if (hasStatus) {
                status = (u["status"] as? String)?.trim().orEmpty()
                if (status !in TodoBlock.STATUSES) {
                    throw WsError(
                        "非法状态：$status（可选 ${TodoBlock.STATUSES.joinToString("/")}）",
                        "invalid_status",
                        mapOf("status" to status)
                    )
                }
            }
            resolved.add(Resolved(item, content, status))
        }

        val changed = resolved.filter { it.content != it.item.content || it.status != it.item.status }
        var newVersion = current
        val changes = ArrayList<Map<String, Any?>>()
        if (changed.isNotEmpty()) {
            newVersion = current + 1
            val now = System.currentTimeMillis()
            for (r in changed) {
                val updated = r.item.copy(
                    content = r.content,
                    status = r.status,
                    updatedAt = now
                )
                db.todoDao().update(updated)
                changes.add(
                    linkedMapOf(
                        "id" to "#${r.item.number}",
                        "number" to r.item.number,
                        "content" to r.content,
                        "status" to r.status
                    )
                )
            }
            db.sessionDao().updateTodoVersion(sessionId, newVersion)
        }
        val all = db.todoDao().getItemsBySession(sessionId)
        val data = all.map { it.toData() }
        val counts = TodoBlock.countsOf(data)
        val block = TodoBlock.buildTodoBlockFromItems(data, newVersion, counts)
        val body = linkedMapOf<String, Any?>(
            "kind" to "todo",
            "version" to newVersion,
            "changes" to changes,
            "counts" to counts,
        )
        if (block != null) body["todo"] = block
        return ok(body)
    }

    private fun parseTodoNumber(ident: String): Int? {
        val s = ident.trim().removePrefix("#").trim()
        return s.toIntOrNull()
    }

    private fun TodoItem.toData(): TodoBlock.TodoItemData =
        TodoBlock.TodoItemData(number = number, content = content, status = status)

    private fun todoPublic(item: TodoItem): Map<String, Any?> = linkedMapOf(
        "id" to "#${item.number}",
        "number" to item.number,
        "content" to item.content,
        "status" to item.status,
        "created_at" to item.createdAt,
        "updated_at" to item.updatedAt
    )

    // ==================== summary ====================

    private suspend fun doSummaryGet(sessionId: String, p: Map<String, Any>): String {
        val latest = db.summaryDao().maxVersion(sessionId)
        val reqRaw = if (p.containsKey("version") && p["version"] != null) p["version"] else p["base_version"]
        val hasReq = reqRaw != null && reqRaw.toString().trim().isNotEmpty()
        val version = if (hasReq) {
            intArgValue(reqRaw) ?: throw WsError("version 必须是整数", "bad_request")
        } else latest

        val offsetRaw = p["offset"]
        val offset = if (offsetRaw == null || offsetRaw.toString().trim().isEmpty()) 0 else {
            intArgValue(offsetRaw) ?: throw WsError("offset 必须是整数", "bad_request")
        }
        if (offset < 0) throw WsError("offset 不能为负数", "bad_request")

        val maxRaw = p["max_chars"]
        val maxChars = if (maxRaw == null || maxRaw.toString().trim().isEmpty()) {
            SummaryOps.SUMMARY_PAGE_CHARS
        } else {
            intArgValue(maxRaw) ?: throw WsError("max_chars 必须是整数", "bad_request")
        }
        if (maxChars <= 0) throw WsError("max_chars 必须大于 0", "bad_request")

        if (version <= 0) {
            return ok(
                linkedMapOf(
                    "kind" to "summary",
                    "version" to 0,
                    "latest_version" to latest,
                    "total_chars" to 0,
                    "offset" to 0,
                    "content" to "",
                    "next_offset" to null,
                    "source" to "",
                    "created_at" to null
                )
            )
        }
        val row = db.summaryDao().getByVersion(sessionId, version)
            ?: throw WsError(
                "摘要版本 v$version 不存在",
                "not_found",
                mapOf("version" to version, "latest_version" to latest)
            )
        val content = row.content
        val page = SummaryOps.slicePage(content, offset, maxChars)
        return ok(
            linkedMapOf(
                "kind" to "summary",
                "version" to version,
                "latest_version" to latest,
                "total_chars" to content.length,
                "offset" to offset,
                "content" to page.content,
                "next_offset" to page.nextOffset,
                "source" to row.source,
                "created_at" to row.createdAt
            )
        )
    }

    private suspend fun doSummaryEdit(sessionId: String, p: Map<String, Any>): String {
        if (!p.containsKey("base_version") || p["base_version"] == null ||
            p["base_version"].toString().trim().isEmpty()
        ) {
            throw WsError("summary_edit 需要 base_version（当前摘要版本）", "missing_base_version")
        }
        val baseVersion = intArg(p, "base_version")
            ?: throw WsError("base_version 必须是整数", "bad_request")
        val current = db.summaryDao().getLatest(sessionId)
        val currentVersion = current?.version ?: 0
        SummaryOps.checkBaseVersion(baseVersion, currentVersion)?.let { e ->
            throw WsError(e.message, e.code, e.extra)
        }
        val oldContent = current?.content ?: ""
        val oldText = p["old_text"] as? String
        val hasNewProvided = p.containsKey("new_text") && p["new_text"] != null
        val newText = p["new_text"] as? String
        val edit = SummaryOps.applySummaryEdit(oldContent, oldText, newText, hasNewProvided)
        if (edit is SummaryOps.EditResult.Err) {
            throw WsError(edit.message, edit.code, edit.extra)
        }
        val okEdit = edit as SummaryOps.EditResult.Ok
        val validation = SummaryOps.validateSummaryContent(okEdit.content, SummaryOps.SUMMARY_MAX_CHARS)
        if (validation is SummaryOps.Validation.Err) {
            throw WsError(validation.message, validation.code, validation.extra)
        }
        val newContent = (validation as SummaryOps.Validation.Ok).content
        val newVersion = currentVersion + 1
        val now = System.currentTimeMillis()
        db.summaryDao().insert(
            SummaryVersion(
                sessionId = sessionId,
                version = newVersion,
                content = newContent,
                baseVersion = baseVersion,
                source = SummaryOps.SOURCE_EDIT,
                createdAt = now
            )
        )
        db.sessionDao().updateSummaryVersion(sessionId, newVersion)
        return ok(
            linkedMapOf(
                "kind" to "summary",
                "version" to newVersion,
                "base_version" to baseVersion,
                "source" to SummaryOps.SOURCE_EDIT,
                "length" to newContent.length,
                "chars" to newContent.length,
                "changed_at" to okEdit.changedAt,
                "position" to okEdit.changedAt,
                "note" to "新摘要版本 v$newVersion 已保存（未压缩上下文）；当前会话固定的摘要未变，" +
                    "新版本供后续压缩或摘要编辑使用。"
            )
        )
    }

    // ==================== 工具方法 ====================

    private class WsError(
        message: String,
        val code: String,
        val extra: Map<String, Any?> = emptyMap()
    ) : Exception(message)

    private fun intArg(p: Map<String, Any>, key: String): Int? {
        if (!p.containsKey(key)) return null
        val v = p[key] ?: return null
        return intArgValue(v)
    }

    private fun intArgValue(v: Any?): Int? = when (v) {
        is Number -> v.toDouble().toInt()
        is String -> v.trim().toIntOrNull()
        else -> null
    }

    private fun ok(result: Any): String =
        gson.toJson(mapOf("status" to "ok", "result" to result))

    private fun err(msg: String, code: String): String =
        gson.toJson(mapOf("status" to "error", "error" to msg, "code" to code))

    private fun errWith(msg: String, code: String, extra: Map<String, Any?>): String {
        val m = linkedMapOf<String, Any?>("status" to "error", "error" to msg, "code" to code)
        m.putAll(extra)
        return gson.toJson(m)
    }
}
