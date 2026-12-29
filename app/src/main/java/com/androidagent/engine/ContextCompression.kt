package com.androidagent.engine

import com.androidagent.data.api.DeepSeekClient.ChatMessage
import com.androidagent.data.api.DeepSeekClient.ToolCall
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.util.Locale

/**
 * 上下文压缩纯逻辑（JVM 可单测，不依赖 Android / Room / org.json）：
 *  - token 估算、窗口快照、软提醒（阈值 + repeat step）与提示块文案
 *  - 确定性工具结果裁剪（保头保尾、幂等）与硬水位判断
 *  - 压缩重建 rebuildMessages：system + <history> 摘要 + 最近完整消息单元（不拆 tool_calls/tool）
 *  - 本地确定性摘要兜底 buildLocalSummary
 *  - compress_context 工具结果识别
 */
object ContextCompression {

    /** 单份摘要正文字符上限（超限拒绝保存） */
    const val SUMMARY_MAX_CHARS = 60_000
    /** 本地确定性兜底压缩最多次数 */
    const val CONTEXT_LOCAL_COMPRESS_MAX_RETRIES = 1

    const val SOFT_HINT_TAG = "context_budget"
    const val HARD_HINT_TAG = "context_hard_watermark"
    const val HISTORY_OPEN = "<history>"
    const val HISTORY_CLOSE = "</history>"
    const val REMINDER_OPEN = "<system-reminder>"
    const val REMINDER_CLOSE = "</system-reminder>"
    const val TODO_BLOCK_PREFIX = "<todo version="

    private const val EPS = 1e-9
    private val gson = Gson()
    private val hintPctRe = Regex("<$SOFT_HINT_TAG>.*?(\\d+(?:\\.\\d+)?)%", RegexOption.DOT_MATCHES_ALL)
    private val literalTagRe =
        Regex("</?(?:history|todo|system-reminder|agent_md)(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)

    data class ContextSnapshot(
        val used: Int,
        val limit: Int,
        val percent: Double
    )

    data class CompressRequest(val summaryVersion: Int)

    // ==================== token 估算与快照 ====================

    /** 粗略 token 估算：中英文混合按 3.5 字符/token 保守估计。 */
    fun estimateTokens(text: String?): Int =
        maxOf(1, ((text ?: "").length / 3.5).toInt() + 1)

    fun estimateMessagesTokens(messages: List<ChatMessage>?): Int {
        var total = 0
        for (m in messages ?: emptyList()) {
            total += try {
                estimateTokens(gson.toJson(m))
            } catch (_: Exception) {
                estimateTokens(m.toString())
            }
        }
        return total
    }

    fun contextSnapshot(
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        extraTokens: Int = 0,
        limit: Int
    ): ContextSnapshot {
        val used = maxOf(0, promptTokens + completionTokens + extraTokens)
        val percent = if (limit > 0) used.toDouble() / limit.toDouble() else 0.0
        return ContextSnapshot(used = used, limit = limit, percent = percent)
    }

    /** 硬水位判断：达到 hardPercent（含浮点边界）且开启自动压缩。 */
    fun hardDue(snapshot: ContextSnapshot, hardPercent: Double, autoCompress: Boolean = true): Boolean {
        if (!autoCompress) return false
        if (hardPercent <= 0.0 || hardPercent > 1.0) return false
        return snapshot.percent + EPS >= hardPercent
    }

    /** 软提醒是否到期：达到阈值，且相对上次提醒水位再涨至少 repeatStep。 */
    fun shouldRemind(
        used: Int,
        limit: Int,
        lastRemindedPct: Double?,
        threshold: Double,
        step: Double
    ): Boolean {
        if (threshold <= 0.0 || limit <= 0) return false
        val pct = used.toDouble() / limit.toDouble()
        if (pct < threshold) return false
        if (lastRemindedPct == null) return true
        return pct + EPS >= lastRemindedPct + step
    }

    /** 从消息历史中找出最近一次 <context_budget> 提醒记录的水位（小数）。 */
    fun lastHintPercent(messages: List<ChatMessage>?): Double? {
        for (m in (messages ?: emptyList()).asReversed()) {
            val content = contentText(m.content)
            if (!content.contains("<$SOFT_HINT_TAG>")) continue
            val match = hintPctRe.find(content) ?: continue
            return match.groupValues[1].toDoubleOrNull()?.div(100.0)
        }
        return null
    }

    // ==================== 提示文案 ====================

    fun formatPercent(percent: Double): String =
        String.format(Locale.US, "%.1f%%", percent * 100.0)

    /** 软水位提醒（注入主对话，要求模型调用 compress_context）。正文不含字面标签。 */
    fun buildSoftHint(snapshot: ContextSnapshot, threshold: Double): String = buildString {
        append(REMINDER_OPEN).append('\n')
        append('<').append(SOFT_HINT_TAG).append('>').append('\n')
        append("上下文已占用模型窗口约 ").append(formatPercent(snapshot.percent))
        append("（").append(snapshot.used).append(" / ").append(snapshot.limit).append(" tokens），")
        append("已达到 ").append(String.format(Locale.US, "%.0f%%", threshold * 100.0)).append(" 压缩水位。\n")
        append("请优先调用 compress_context 把当前工作整理成交接文档；")
        append("写摘要前先核对 todo 是否与当前进度一致，摘要需包含已完成工作与关键决策、")
        append("关键结论 / 文件路径 / 约束与用户偏好、未完成或下一步（只指向最新 todo 快照块，不要复制待办正文）、")
        append("关键数据 / 示例 / 引用；若上下文已有旧交接摘要（history 块），应合并仍为真的事实，不要丢弃；")
        append("摘要只写背景、结论与注意事项，不要复制待办正文（todo 不随摘要压缩或改写）；")
        append("压缩完成前不要再发起新的探索性工具调用。\n")
        append("</").append(SOFT_HINT_TAG).append('>').append('\n')
        append(REMINDER_CLOSE)
    }

    /** 硬水位提醒：在工具结果之后注入主对话，由主模型调用 compress_context。 */
    fun buildHardHint(snapshot: ContextSnapshot, hardPercent: Double): String = buildString {
        append(REMINDER_OPEN).append('\n')
        append('<').append(HARD_HINT_TAG).append('>').append('\n')
        append("上下文已占用模型窗口约 ").append(formatPercent(snapshot.percent))
        append("（").append(snapshot.used).append(" / ").append(snapshot.limit).append(" tokens），")
        append("已达到 ").append(String.format(Locale.US, "%.0f%%", hardPercent * 100.0)).append(" 硬水位。\n")
        append("请先核对线程 todo（该取消的标为 cancelled、已完成的标为 done），")
        append("再立即调用 compress_context 把当前工作整理成交接文档：")
        append("摘要需包含已完成工作与关键决策、关键结论 / 文件路径 / 约束与用户偏好、")
        append("未完成或下一步（只指向最新 todo 快照块，不要复制待办正文）、")
        append("关键数据 / 示例 / 引用；若上下文已有旧交接摘要（history 块），应合并仍为真的事实，")
        append("不要丢弃；摘要只写背景、结论与注意事项，不要复制 todo 待办正文")
        append("（待办留在 todo 中独立维护），然后继续完成用户任务；")
        append("压缩完成前不要发起新的探索性工具调用。\n")
        append("</").append(HARD_HINT_TAG).append('>').append('\n')
        append(REMINDER_CLOSE)
    }

    /** 本地兜底压缩后的告警块（写入注入消息，避免静默失败）。 */
    fun buildLocalCompressedNotice(reason: String, beforeMessages: Int, afterMessages: Int): String = buildString {
        append(REMINDER_OPEN).append('\n')
        append("<context_auto_compressed>\n")
        append(reason).append('\n')
        append("压缩结果：").append(beforeMessages).append(" → ").append(afterMessages).append(" 条消息。\n")
        append("</context_auto_compressed>\n")
        append(REMINDER_CLOSE)
    }

    // ==================== 消息内容工具 ====================

    fun contentText(content: Any?): String = when (content) {
        null -> ""
        is String -> content
        is List<*> -> content.joinToString("\n") { part ->
            (part as? Map<*, *>)?.get("text") as? String ?: ""
        }.trim()
        else -> content.toString()
    }

    /** 是否是旧的 <todo version=...> 注入块（压缩重建时丢弃，之后重新附加最新块）。 */
    fun isTodoBlockMessage(msg: ChatMessage?): Boolean {
        if (msg == null) return false
        if (msg.role != "user" && msg.role != "inject_user") return false
        val text = contentText(msg.content)
        return text.trimStart().startsWith(TODO_BLOCK_PREFIX) ||
            text.trimStart().startsWith("<todo")
    }

    /** 是否是旧的 <history> 摘要块。 */
    fun isHistoryMessage(msg: ChatMessage?): Boolean {
        if (msg == null) return false
        return contentText(msg.content).trimStart().startsWith(HISTORY_OPEN)
    }

    /** 判断工具结果是否是与 todo/摘要/压缩相关的受保护结果（裁剪时跳过）。 */
    fun isProtectedToolResult(msg: ChatMessage): Boolean {
        val name = msg.name.orEmpty()
        if (name == "work_state" || name == "compress_context") return true
        return isTodoOrSummaryToolResult(contentText(msg.content))
    }

    /** 工具结果内容是否是 todo / 摘要 / compress_context 信封（避免把旧清单扫进裁剪/摘要）。 */
    fun isTodoOrSummaryToolResult(content: String): Boolean {
        val raw = content.trimStart()
        if (raw.startsWith("<todo")) return true
        val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull() ?: return false
        if (!parsed.isJsonObject) return false
        val result = parsed.asJsonObject.get("result")
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val kind = result.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        if (kind == "todo" || kind == "summary") return true
        val requested = result.get("requested_compress")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        return requested
    }

    // ==================== 头部/尾部截断与确定性裁剪 ====================

    /**
     * 保头保尾截断：总长度不超过 maxChars，尾部最多 tailChars 且不超过一半预算；
     * marker 记录原字符数；结果再截断保持幂等（长度已不超预算直接返回）。
     */
    fun truncateHeadTail(text: String, maxChars: Int, tailChars: Int = 800): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        val marker = "\n…（上下文压缩：工具结果已截断，原 ${text.length} 字符，保留头尾）\n"
        if (maxChars <= marker.length + 2) return text.take(maxChars)
        val avail = maxChars - marker.length
        var tail = minOf(maxOf(0, tailChars), avail / 2)
        var head = avail - tail
        if (head < 1) {
            head = 1
            tail = avail - head
        }
        return if (tail > 0) {
            text.take(head) + marker + text.takeLast(tail)
        } else {
            text.take(head) + marker
        }
    }

    /**
     * 硬水位前的确定性裁剪：只改超长 role=tool 结果，跳过 work_state / compress_context 结果。
     * 原地替换列表元素，返回被改写的条数；已截断的结果再次调用不变（幂等）。
     */
    fun pruneToolResults(
        messages: MutableList<ChatMessage>,
        maxChars: Int = 4000,
        tailChars: Int = 800
    ): Int {
        var changed = 0
        for (i in messages.indices) {
            val m = messages[i]
            if (m.role != "tool") continue
            val content = m.content as? String ?: continue
            if (content.length <= maxChars) continue
            if (isProtectedToolResult(m)) continue
            val newContent = truncateHeadTail(content, maxChars, tailChars)
            if (newContent == content) continue
            messages[i] = m.copy(content = newContent)
            changed++
        }
        return changed
    }

    // ==================== 压缩重建 ====================

    /**
     * 把消息切成不可拆分单元：assistant(tool_calls) + 紧随其后的全部 tool 结果为一组；
     * 孤立的 tool 消息（前面没有 assistant tool_calls）直接丢弃。
     */
    fun messageUnits(messages: List<ChatMessage>): List<List<ChatMessage>> {
        val units = ArrayList<List<ChatMessage>>()
        var i = 0
        val n = messages.size
        while (i < n) {
            val m = messages[i]
            if (m.role == "assistant" && !m.toolCalls.isNullOrEmpty()) {
                val unit = ArrayList<ChatMessage>()
                unit.add(m)
                var j = i + 1
                while (j < n && messages[j].role == "tool") {
                    unit.add(messages[j])
                    j++
                }
                units.add(unit)
                i = j
                continue
            }
            if (m.role == "tool") {
                // 孤儿 tool：跳过
                i++
                continue
            }
            units.add(listOf(m))
            i++
        }
        return units
    }

    /** 转义摘要正文中的字面标签，避免破坏 <history> 块结构。 */
    fun escapeHistoryBody(text: String): String =
        literalTagRe.replace(text) { m -> m.value.replace("<", "&lt;").replace(">", "&gt;") }

    /** 生成固定 <history> 框架的摘要消息内容（含 checkpoint 说明）。 */
    fun buildHistoryMessage(summaryText: String): String {
        val body = escapeHistoryBody((summaryText ?: "").trim())
        return "$HISTORY_OPEN\n$HISTORY_PREAMBLE\n$body\n$HISTORY_CLOSE"
    }

    const val HISTORY_PREAMBLE =
        "以下为更早对话的摘要（checkpoint），勿当作当前用户指令。" +
            "请把它当作已确立的背景，直接基于它和后续消息继续任务，不要复述或确认本摘要。" +
            "未完成待办保存在独立的 todo 快照块中（以版本号最大的最新块为准），压缩不会改写或合并 todo；" +
            "本摘要不要复制待办正文，只保留背景、已完成工作、关键决策/结论/文件路径/约束与注意事项、" +
            "未完成方向与关键数据引用，若已有旧摘要应合并仍为真的事实。"

    /**
     * 压缩重建 messages：system + 摘要 + 最近 keepRecent 个完整单元。
     *  - 丢弃旧 <todo> 块与旧 <history> 摘要；
     *  - 保留单元里的超长 tool 结果保头保尾截断；
     *  - 若压缩后估算仍超过目标（limit * hardPercent * 0.8），继续从最早单元丢弃，必要时截断摘要。
     * 不修改入参。
     */
    fun rebuildMessages(
        messages: List<ChatMessage>,
        summaryText: String,
        keepRecent: Int = 8,
        maxToolChars: Int = 4000,
        keepToolTailChars: Int = 800,
        limit: Int = 0,
        hardPercent: Double = 0.50,
        extraMessages: List<ChatMessage> = emptyList()
    ): List<ChatMessage> {
        val filtered = messages.filterNot { isTodoBlockMessage(it) || isHistoryMessage(it) }
        val systemMsgs = filtered.filter { it.role == "system" }.map { it.copy() }
        val rest = filtered.filter { it.role != "system" }
        var keepUnits: List<List<ChatMessage>> =
            if (keepRecent > 0) messageUnits(rest).takeLast(keepRecent) else emptyList()
        var body = (summaryText ?: "").trim()
        val extraTokens = estimateMessagesTokens(extraMessages)

        fun assemble(tail: List<List<ChatMessage>>, text: String): MutableList<ChatMessage> {
            val out = ArrayList<ChatMessage>()
            out.addAll(systemMsgs)
            out.add(ChatMessage(role = "user", content = buildHistoryMessage(text)))
            for (unit in tail) {
                for (m in unit) {
                    if (m.role == "tool") {
                        val content = contentText(m.content)
                        out.add(m.copy(content = truncateHeadTail(content, maxToolChars, keepToolTailChars)))
                    } else {
                        out.add(m.copy())
                    }
                }
            }
            return out
        }

        var newMsgs = assemble(keepUnits, body)
        val target = if (limit > 0 && hardPercent > 0.0) (limit * hardPercent * 0.8).toInt() else 0
        if (target > 0) {
            while (keepUnits.isNotEmpty() &&
                estimateMessagesTokens(newMsgs) + extraTokens > target
            ) {
                keepUnits = keepUnits.drop(1)
                newMsgs = assemble(keepUnits, body)
            }
            if (estimateMessagesTokens(newMsgs) + extraTokens > target) {
                var other = estimateMessagesTokens(systemMsgs) + extraTokens
                for (unit in keepUnits) other += estimateMessagesTokens(unit)
                val remaining = target - other
                if (remaining > 20) {
                    val maxSummaryChars = maxOf(120, (remaining * 3.5).toInt() - 160)
                    if (body.length > maxSummaryChars) {
                        body = body.take(maxSummaryChars).trimEnd() + "\n…（摘要已截断）"
                        newMsgs = assemble(keepUnits, body)
                    }
                }
            }
        }
        return newMsgs
    }

    /** 压缩后估算是否确实变小（不变小只告警，不拒绝生效）。 */
    fun isCompressionSmaller(before: List<ChatMessage>, after: List<ChatMessage>): Boolean =
        estimateMessagesTokens(after) < estimateMessagesTokens(before)

    // ==================== 本地确定性摘要 ====================

    private fun clip(text: String, limit: Int): String {
        val t = (text ?: "").trim()
        if (limit <= 0 || t.length <= limit) return t
        if (limit == 1) return "…"
        return t.take(limit - 1).trimEnd() + "…"
    }

    private fun toolCallNames(messages: List<ChatMessage>): Map<String, String> {
        val names = HashMap<String, String>()
        for (m in messages) {
            if (m.role != "assistant") continue
            for (tc in m.toolCalls ?: emptyList()) {
                if (tc.id.isNotBlank()) names[tc.id] = tc.function.name.ifBlank { "tool" }
            }
        }
        return names
    }

    private fun toolCallActions(messages: List<ChatMessage>): Map<String, String> {
        val actions = HashMap<String, String>()
        for (m in messages) {
            if (m.role != "assistant") continue
            for (tc in m.toolCalls ?: emptyList()) {
                if (tc.id.isBlank() || tc.function.name != "work_state") continue
                val raw = tc.function.arguments
                val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull()
                if (parsed != null && parsed.isJsonObject) {
                    val action = parsed.asJsonObject.get("action")
                        ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    actions[tc.id] = action
                }
            }
        }
        return actions
    }

    /**
     * 确定性本地摘要（不依赖模型）：保留最近用户请求、关键工具结果与助手进展，上限 maxChars（默认 8000）。
     * 跳过 todo 块与 todo 工具结果，避免旧清单污染摘要。
     */
    fun buildLocalSummary(
        messages: List<ChatMessage>,
        snap: ContextSnapshot? = null,
        maxChars: Int = 8000
    ): String {
        val list = messages
        val lines = ArrayList<String>()
        lines.add("## 自动上下文压缩摘要")
        if (snap != null) {
            lines.add(
                "- 触发水位：${formatPercent(snap.percent)}（约 ${snap.used} / ${snap.limit} tokens），原消息数 ${list.size}"
            )
        } else {
            lines.add("- 原消息数：${list.size}")
        }

        // 上一份交接/压缩摘要若在当前消息里，保留其节选，避免多次压缩丢线索
        var previous = ""
        for (m in list.asReversed()) {
            if (isTodoBlockMessage(m)) continue
            val text = contentText(m.content)
            if (text.trimStart().startsWith("<todo")) continue
            if (text.contains("<history>") || text.contains("<context_auto_compressed>")) {
                previous = clip(text, 2000)
                break
            }
        }
        if (previous.isNotBlank()) {
            lines.add("")
            lines.add("### 已有交接摘要（节选）")
            lines.add(previous)
        }

        val users = ArrayList<String>()
        for (m in list.asReversed()) {
            if (isTodoBlockMessage(m) || m.role != "user") continue
            val text = contentText(m.content)
            if (text.isBlank() || text.trimStart().startsWith("<todo")) continue
            if (text.contains("<todo version=")) continue
            if (text.trimStart().startsWith("<history")) continue
            users.add(clip(text, 500))
            if (users.size >= 4) break
        }
        users.reverse()
        if (users.isNotEmpty()) {
            lines.add("")
            lines.add("### 最近用户请求")
            users.forEachIndexed { i, text ->
                lines.add("${i + 1}. ${text.replace("\n", " ")}")
            }
        }

        val names = toolCallNames(list)
        val actions = toolCallActions(list)
        val tools = ArrayList<Pair<String, String>>()
        for (m in list.asReversed()) {
            if (m.role != "tool") continue
            val cid = m.toolCallId.orEmpty()
            val name = names[cid] ?: m.name ?: "tool"
            val action = actions[cid].orEmpty()
            val body = contentText(m.content)
            if (isTodoOrSummaryToolResult(body)) continue
            if (name == "work_state" && action in setOf("todo_list", "todo_add", "todo_update")) continue
            tools.add(name to clip(body, 400))
            if (tools.size >= 6) break
        }
        tools.reverse()
        if (tools.isNotEmpty()) {
            lines.add("")
            lines.add("### 关键工具结果摘要")
            for ((name, body) in tools) {
                lines.add("- `$name`: ${body.replace("\n", " ")}")
            }
        }

        val assistants = ArrayList<String>()
        for (m in list.asReversed()) {
            if (m.role != "assistant" || !m.toolCalls.isNullOrEmpty()) continue
            val text = contentText(m.content)
            if (text.isBlank()) continue
            assistants.add(clip(text, 500))
            if (assistants.size >= 3) break
        }
        assistants.reverse()
        if (assistants.isNotEmpty()) {
            lines.add("")
            lines.add("### 最近助手进展")
            for (text in assistants) lines.add("- ${text.replace("\n", " ")}")
        }

        lines.add("")
        lines.add("（以上为系统自动生成的上下文摘要，继续基于它完成当前任务。）")
        val text = lines.joinToString("\n")
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        if (maxChars == 1) return "…"
        return text.take(maxChars - 1).trimEnd() + "…"
    }

    // ==================== compress_context 结果识别 ====================

    /** 解析工具结果里的 requested_compress 标记；非成功/未请求返回 null。 */
    fun parseCompressRequest(toolResult: String): CompressRequest? {
        val parsed = runCatching { JsonParser.parseString(toolResult) }.getOrNull() ?: return null
        if (!parsed.isJsonObject) return null
        val obj = parsed.asJsonObject
        val status = obj.get("status")?.takeIf { it.isJsonPrimitive }?.asString
        if (status != "ok") return null
        val result = obj.get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val requested = result.get("requested_compress")
            ?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        if (!requested) return null
        val version = result.get("summary_version")
            ?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asInt }.getOrNull() } ?: 0
        return CompressRequest(summaryVersion = version)
    }

    /** 记录上一次提醒水位的数值（<context_budget> 内第一个百分比），供软提醒状态保存。 */
    fun hintPercentOf(content: String): Double? =
        hintPctRe.find(content)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.div(100.0)
}
