package com.androidagent.data.tools

import android.content.Context
import com.androidagent.data.db.AppDatabase
import com.androidagent.data.model.Message
import com.androidagent.data.model.SummaryVersion
import com.androidagent.data.todo.SummaryOps
import com.androidagent.engine.ContextCompression
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 原生工具 compress_context：保存交接摘要并请求压缩当前上下文。
 *  - 参数 content（摘要正文）与 path（filesDir 内相对路径或绝对路径文本文件）至少提供一个；
 *  - 超 SUMMARY_MAX_CHARS 拒绝保存（too_long）；
 *  - 写不可变 summary_versions 新版本（source="compress"）+ 把 <history> 摘要落库为 inject_user
 *    并固定到会话（pinnedSummaryVersion / pinnedSummaryMessageId）；
 *  - 返回 requested_compress=true，引擎在当前工具循环内立即重建 messages。
 */
class CompressContextTool(
    private val context: Context,
    private val registry: ToolRegistry
) : Tool {

    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val db = AppDatabase.getInstance(context)

    override val name: String = "compress_context"

    override val description: String =
        "上下文压缩（交接文档）：上下文过长或需要把当前工作交给后续时调用。摘要需包含已完成工作与关键决策、" +
            "关键结论 / 文件路径 / 约束与用户偏好、未完成或下一步（只指向最新 todo 快照块，不要复制待办正文）、" +
            "关键数据 / 示例 / 引用；若已有旧交接摘要（history 块），应合并仍为真的事实。保存摘要新版本并请求压缩当前上下文。" +
            "待办留在 todo，不要复制进摘要；content 与 path 至少提供一个。"

    override val parameters: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "content" to mapOf(
                "type" to "string",
                "description" to "摘要正文（Markdown）：背景、已完成工作与关键决策、关键结论/文件路径/约束与用户偏好、" +
                    "未完成或下一步、关键数据/示例/引用"
            ),
            "path" to mapOf(
                "type" to "string",
                "description" to "可选：应用 filesDir 内相对路径或绝对路径的可读文本文件，内容一并写入摘要"
            )
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(args: Map<String, Any>): String {
        val p = familyParams(args)
        val content = (p["content"] as? String)?.trim().orEmpty()
        val rawPath = (p["path"] as? String)?.trim()?.trim('"')?.trim('\'').orEmpty()

        val fileText: String
        var sourceFile = ""
        if (rawPath.isNotBlank()) {
            val file = resolvePath(rawPath)
                ?: return err("文件路径非法或不存在：$rawPath", "not_found")
            if (!file.isFile) return err("文件不存在或不是普通文件：${file.absolutePath}", "not_found")
            fileText = try {
                file.readText(Charsets.UTF_8).trim()
            } catch (e: Exception) {
                return err("读取文件失败：${e.message ?: e.javaClass.simpleName}", "read_failed")
            }
            sourceFile = file.name
        } else {
            fileText = ""
        }

        var text = content
        if (fileText.isNotEmpty()) {
            text = if (text.isNotEmpty()) "$text\n\n$fileText" else fileText
        } else if (rawPath.isNotBlank() && text.isEmpty()) {
            return err("文件内容为空，且未提供 content", "empty")
        }
        if (text.isEmpty()) {
            return err("content 与 path 至少提供一个（交接摘要正文或文本文件路径）", "empty")
        }

        val validation = SummaryOps.validateSummaryContent(text, ContextCompression.SUMMARY_MAX_CHARS)
        if (validation is SummaryOps.Validation.Err) {
            return errWith(validation.message, validation.code, validation.extra)
        }
        val clean = (validation as SummaryOps.Validation.Ok).content

        val sessionId = registry.currentSessionId
        if (sessionId.isBlank()) {
            return err("无法确定当前会话，交接文档未保存", "no_session")
        }

        return withContext(Dispatchers.IO) {
            try {
                val session = db.sessionDao().getSession(sessionId)
                    ?: return@withContext err("会话不存在：$sessionId", "no_session")
                val prevVersion = db.summaryDao().maxVersion(sessionId)
                val version = prevVersion + 1
                val now = System.currentTimeMillis()
                db.summaryDao().insert(
                    SummaryVersion(
                        sessionId = sessionId,
                        version = version,
                        content = clean,
                        baseVersion = prevVersion,
                        source = SummaryOps.SOURCE_COMPRESS,
                        createdAt = now
                    )
                )
                // 摘要块作为 inject_user 落库（UI 可见、重开 App 可恢复），会话固定该版本
                val historyBlock = ContextCompression.buildHistoryMessage(clean)
                val msgId = db.messageDao().insert(
                    Message(
                        sessionId = sessionId,
                        role = Message.ROLE_INJECT,
                        content = historyBlock,
                        timestamp = now
                    )
                )
                db.sessionDao().updateSummaryVersion(sessionId, version)
                db.sessionDao().updatePinnedSummary(sessionId, version, msgId)

                val result = linkedMapOf<String, Any?>(
                    "saved" to true,
                    "summary_version" to version,
                    "requested_compress" to true,
                    "chars" to clean.length,
                    "session" to sessionId,
                    "source_file" to sourceFile,
                    "note" to "摘要新版本 v$version 已保存，已请求压缩当前上下文；" +
                        "后续对话会以该摘要作为固定 checkpoint 继续。"
                )
                gson.toJson(mapOf("status" to "ok", "result" to result))
            } catch (e: Exception) {
                err("保存交接文档失败：${e.message ?: e.javaClass.simpleName}", "save_failed")
            }
        }
    }

    /** 相对路径按 filesDir 解析并限制在 filesDir 内；绝对路径直接使用。 */
    private fun resolvePath(raw: String): File? {
        return try {
            val f = if (raw.startsWith("/")) File(raw) else File(context.filesDir, raw)
            val canonical = f.canonicalFile
            val base = context.filesDir.canonicalFile
            if (!raw.startsWith("/")) {
                val basePath = base.path
                val p = canonical.path
                if (p != basePath && !p.startsWith(basePath + File.separator)) return null
            }
            canonical
        } catch (_: Exception) {
            null
        }
    }

    private fun err(msg: String, code: String): String =
        gson.toJson(mapOf("status" to "error", "error" to msg, "code" to code))

    private fun errWith(msg: String, code: String, extra: Map<String, Any?>): String {
        val m = linkedMapOf<String, Any?>("status" to "error", "error" to msg, "code" to code)
        m.putAll(extra)
        return gson.toJson(m)
    }
}
