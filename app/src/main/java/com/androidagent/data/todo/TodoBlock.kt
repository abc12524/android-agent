package com.androidagent.data.todo

/**
 * todo 注入块纯逻辑（JVM 可单测，不依赖 Android / Room）。
 * 参考 shell-tool core/tools/work_state.py 的 build_todo_block_from_items。
 */
object TodoBlock {

    const val TODO_INJECT_MAX_ITEMS = 20
    const val TODO_INJECT_MAX_CHARS = 2000
    const val TODO_MAX_CONTENT_CHARS = 4000
    const val TODO_MAX_ITEMS = 500

    val STATUSES = listOf("pending", "in_progress", "done", "cancelled")
    val STATUS_LABELS = mapOf(
        "pending" to "待处理",
        "in_progress" to "进行中",
        "done" to "已完成",
        "cancelled" to "已取消"
    )

    data class TodoItemData(
        val number: Int,
        val content: String,
        val status: String
    )

    /** 压成单行并转义标签字符，避免 todo 正文伪造/提前闭合注入块。 */
    fun escapeTodoText(text: String?): String {
        val raw = text ?: ""
        var s = raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
        if (raw.contains('\n') || raw.contains('\r')) {
            s = raw.replace(Regex("\\s+"), " ").trim()
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }

    private fun clipPendingText(text: String, limit: Int): Pair<String, Boolean> {
        if (limit <= 0) return "" to true
        if (text.length <= limit) return text to false
        val marker = "…（已截断）"
        if (limit <= marker.length + 1) {
            return text.take(maxOf(1, limit - 1)) + "…" to true
        }
        return text.take(limit - marker.length).trimEnd() + marker to true
    }

    fun countsOf(items: List<TodoItemData>): Map<String, Int> {
        val counts = linkedMapOf(
            "pending" to 0,
            "in_progress" to 0,
            "done" to 0,
            "cancelled" to 0
        )
        var total = 0
        for (it in items) {
            if (it.status in counts) counts[it.status] = (counts[it.status] ?: 0) + 1
            total++
        }
        val out = LinkedHashMap<String, Int>(counts)
        out["total"] = total
        out["active"] = (counts["pending"] ?: 0) + (counts["in_progress"] ?: 0)
        return out
    }

    /**
     * 按注入预算渲染 <todo version="N"> 块；无 pending/in_progress 时返回 null。
     *  - in_progress 全量不截断；
     *  - pending 最多 maxItems 项、整块最多 maxChars 字符，超出带省略标注（保留条目编号）；
     *  - 只列 pending / in_progress，status 用中文标签；格式 `#3 [进行中] 内容`。
     */
    fun buildTodoBlockFromItems(
        items: List<TodoItemData>,
        version: Int,
        counts: Map<String, Int>? = null,
        maxItems: Int = TODO_INJECT_MAX_ITEMS,
        maxChars: Int = TODO_INJECT_MAX_CHARS
    ): String? {
        val inProgress = items.filter { it.status == "in_progress" }
        val pending = items.filter { it.status == "pending" }
        if (inProgress.isEmpty() && pending.isEmpty()) return null

        val realCounts = counts ?: countsOf(items)
        val completed = (realCounts["done"] ?: 0) + (realCounts["cancelled"] ?: 0)
        val cancelled = realCounts["cancelled"] ?: 0

        val header = "<todo version=\"$version\">"
        val closing = "</todo>"

        val lines = ArrayList<String>()
        var used = header.length + closing.length + 2
        // 1) 所有进行中项（不截断、不丢弃）
        for (it in inProgress) {
            val text = escapeTodoText(it.content)
            val label = STATUS_LABELS["in_progress"] ?: "进行中"
            val line = "#${it.number} [$label] $text"
            lines.add(line)
            used += line.length + 1
        }

        val pendingLines = ArrayList<String>()
        val pendingLimit = maxOf(0, maxItems - inProgress.size)
        var shownPending = 0
        for (it in pending) {
            if (shownPending >= pendingLimit) break
            val text = escapeTodoText(it.content)
            val label = STATUS_LABELS["pending"] ?: "待处理"
            val prefix = "#${it.number} [$label] "
            val remaining = maxChars - used - 1
            if (remaining <= prefix.length + 4) break
            val avail = remaining - prefix.length
            val (clipped, truncated) = clipPendingText(text, avail)
            val line = prefix + clipped
            pendingLines.add(line)
            used += line.length + 1
            shownPending++
            if (truncated) break
        }

        var unshownPending = pending.size - shownPending
        var hiddenTotal = completed + unshownPending
        var footer = ""
        if (hiddenTotal > 0) {
            val doneWord = if (cancelled > 0) "已完成/已取消" else "已完成"
            footer = when {
                unshownPending > 0 && completed > 0 ->
                    "（另有 $unshownPending 项未展示（含 $completed 项$doneWord）；完整清单可用 work_state 查看）"
                unshownPending > 0 ->
                    "（另有 $unshownPending 项待处理未展示；完整清单可用 work_state 查看）"
                else ->
                    "（另有 $completed 项$doneWord；完整清单可用 work_state 查看）"
            }
        }

        // 预算兜底：尝试收紧尾部说明 / 丢弃靠后的待处理项；不动进行中项
        if (footer.isNotEmpty() && used + footer.length > maxChars) {
            val shortFooter = "（另有 $hiddenTotal 项未展示；可用 work_state 查看）"
            if (used + shortFooter.length <= maxChars) {
                footer = shortFooter
            } else {
                while (pendingLines.isNotEmpty() && used + footer.length > maxChars) {
                    val dropped = pendingLines.removeAt(pendingLines.size - 1)
                    used -= dropped.length + 1
                    shownPending--
                    unshownPending = pending.size - shownPending
                    hiddenTotal = completed + unshownPending
                }
                footer = if (hiddenTotal > 0) {
                    "（另有 $hiddenTotal 项未展示；可用 work_state 查看）"
                } else {
                    ""
                }
            }
        }

        val bodyLines = ArrayList<String>(lines.size + pendingLines.size)
        bodyLines.addAll(lines)
        bodyLines.addAll(pendingLines)
        val parts = ArrayList<String>()
        parts.add(header)
        parts.addAll(bodyLines)
        if (footer.isNotEmpty()) parts.add(footer)
        parts.add(closing)
        return parts.joinToString("\n")
    }
}
