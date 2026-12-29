package com.androidagent.engine

import com.androidagent.data.api.DeepSeekClient.ChatMessage
import com.androidagent.data.api.DeepSeekClient.ToolCall
import com.androidagent.data.api.DeepSeekClient.ToolFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressionTest {

    private fun toolCall(id: String, name: String, args: String = "{}") =
        ToolCall(id = id, type = "function", function = ToolFunction(name = name, arguments = args))

    private fun user(text: String) = ChatMessage(role = "user", content = text)
    private fun assistant(text: String = "", calls: List<ToolCall>? = null) =
        ChatMessage(role = "assistant", content = text, toolCalls = calls)
    private fun tool(id: String, content: String, name: String? = null) =
        ChatMessage(role = "tool", content = content, toolCallId = id, name = name)
    private fun system(text: String = "SYS") = ChatMessage(role = "system", content = text)

    // ==================== truncateHeadTail ====================

    @Test
    fun truncateHeadTail_respectsBudgetKeepsHeadAndTailAndMarker() {
        val text = "HEAD-" + "x".repeat(5000) + "-TAIL_ERROR"
        val out = ContextCompression.truncateHeadTail(text, maxChars = 300, tailChars = 120)
        assertTrue(out.length <= 300)
        assertTrue(out.startsWith("HEAD-"))
        assertTrue(out.endsWith("-TAIL_ERROR"))
        assertTrue(out.contains("原 ${text.length} 字符"))
        assertTrue(out.contains("截断"))
    }

    @Test
    fun truncateHeadTail_isIdempotent() {
        val text = "a".repeat(2000) + "z".repeat(100)
        val once = ContextCompression.truncateHeadTail(text, maxChars = 400, tailChars = 100)
        val twice = ContextCompression.truncateHeadTail(once, maxChars = 400, tailChars = 100)
        assertEquals(once, twice)
    }

    @Test
    fun truncateHeadTail_shortTextUnchanged() {
        val text = "short"
        assertEquals(text, ContextCompression.truncateHeadTail(text, maxChars = 100))
        assertEquals(text, ContextCompression.truncateHeadTail(text, maxChars = 5))
    }

    @Test
    fun truncateHeadTail_tinyBudgetsDoNotCrashOrExceedBudget() {
        val text = "abcdefghijklmnopqrstuvwxyz"
        for (budget in intArrayOf(0, 1, 2, 5, 10, 20, 30)) {
            val out = ContextCompression.truncateHeadTail(text, maxChars = budget, tailChars = 800)
            assertTrue("budget=$budget len=${out.length}", out.length <= budget)
        }
        val out = ContextCompression.truncateHeadTail(text, maxChars = 10, tailChars = 100)
        assertEquals(10, out.length)
    }

    @Test
    fun truncateHeadTail_tailNeverExceedsHalfBudgetOrTailLimit() {
        val text = "A".repeat(1000) + "B".repeat(1000)
        val out = ContextCompression.truncateHeadTail(text, maxChars = 200, tailChars = 50)
        assertTrue(out.length <= 200)
        // tail 为 50 个 B，且不超过总预算的一半
        assertTrue(out.endsWith("B".repeat(50)))
        assertFalse(out.endsWith("B".repeat(51)))
        val out2 = ContextCompression.truncateHeadTail(text, maxChars = 200, tailChars = 500)
        val tailLen = out2.length - out2.indexOf("保留头尾）\n") - "保留头尾）\n".length
        assertTrue(tailLen <= 100)
    }

    // ==================== pruneToolResults ====================

    @Test
    fun pruneToolResults_onlyTouchesOversizedToolAndSkipsProtected() {
        val huge = "x".repeat(1000)
        val messages = mutableListOf(
            system(),
            user("u".repeat(1000)),
            assistant("a".repeat(1000)),
            tool("c1", huge, "shell"),
            tool("c2", huge, "work_state"),
            tool("c3", huge, "compress_context"),
            tool("c4", "short", "shell"),
            tool("c5", "{\"status\":\"ok\",\"result\":{\"kind\":\"todo\",\"items\":[]}}", null),
            tool("c6", "{\"status\":\"ok\",\"result\":{\"saved\":true,\"requested_compress\":true}}", null)
        )
        val changed = ContextCompression.pruneToolResults(messages, maxChars = 400, tailChars = 80)
        // c1 和 c5（todo 信封超长？不，short）实际超长的受保护项均跳过，只改 c1
        assertEquals(1, changed)
        val c1 = messages.first { it.toolCallId == "c1" }
        assertTrue((c1.content as String).length <= 400)
        assertTrue((c1.content as String).contains("截断"))
        // 未超长的 tool、user、assistant 不变
        assertEquals("short", messages.first { it.toolCallId == "c4" }.content)
        assertEquals("u".repeat(1000), messages[1].content)
        assertEquals("a".repeat(1000), messages[2].content)
        // 受保护结果即使超长也不变
        assertEquals(huge, messages.first { it.toolCallId == "c2" }.content)
        assertEquals(huge, messages.first { it.toolCallId == "c3" }.content)
        val changedAgain = ContextCompression.pruneToolResults(messages, maxChars = 400, tailChars = 80)
        assertEquals(0, changedAgain)
    }

    @Test
    fun pruneToolResults_skipsLongProtectedJsonEnvelopeWithoutName() {
        val hugeTodo = "{\"status\":\"ok\",\"result\":{\"kind\":\"todo\",\"items\":[\"" + "x".repeat(600) + "\"]}}"
        val hugeCompress = "{\"status\":\"ok\",\"result\":{\"saved\":true,\"requested_compress\":true,\"note\":\"" +
            "y".repeat(600) + "\"}}"
        val hugeNormal = "{\"status\":\"ok\",\"result\":{\"output\":\"" + "z".repeat(600) + "\"}}"
        val messages = mutableListOf(
            tool("c1", hugeTodo),
            tool("c2", hugeCompress),
            tool("c3", hugeNormal)
        )
        val changed = ContextCompression.pruneToolResults(messages, maxChars = 200)
        assertEquals(1, changed)
        assertEquals(hugeTodo, messages[0].content)
        assertEquals(hugeCompress, messages[1].content)
        assertTrue((messages[2].content as String).length <= 200)
    }

    // ==================== 软提醒 / 硬水位 ====================

    @Test
    fun shouldRemind_respectsThresholdAndRepeatStep() {
        assertFalse(ContextCompression.shouldRemind(299_000, 1_000_000, null, 0.30, 0.10))
        assertTrue(ContextCompression.shouldRemind(300_000, 1_000_000, null, 0.30, 0.10))
        assertTrue(ContextCompression.shouldRemind(310_000, 1_000_000, null, 0.30, 0.10))
        // 上次 31%：35% 不应重复，41% 应重复
        assertFalse(ContextCompression.shouldRemind(350_000, 1_000_000, 0.31, 0.30, 0.10))
        assertTrue(ContextCompression.shouldRemind(410_000, 1_000_000, 0.31, 0.30, 0.10))
        // threshold=0 关闭
        assertFalse(ContextCompression.shouldRemind(900_000, 1_000_000, null, 0.0, 0.1))
    }

    @Test
    fun lastHintPercent_parsesLatestSoftHintFromMessages() {
        val snap = ContextCompression.contextSnapshot(310_000, 1000, 0, 1_000_000)
        val hint = ChatMessage(role = "user", content = ContextCompression.buildSoftHint(snap, 0.30))
        assertTrue(hint.content.toString().contains("<context_budget>"))
        val pct = ContextCompression.lastHintPercent(listOf(user("hi"), hint))
        assertNotNull(pct)
        assertEquals(0.311, pct!!, 1e-6)
        assertNull(ContextCompression.lastHintPercent(listOf(user("no hint"))))
    }

    @Test
    fun hintTexts_doNotContainLiteralHistoryOrTodoTags() {
        val snap = ContextCompression.contextSnapshot(400_000, 0, 0, 1_000_000)
        val soft = ContextCompression.buildSoftHint(snap, 0.30)
        val hard = ContextCompression.buildHardHint(snap, 0.50)
        assertTrue(soft.contains("<context_budget>"))
        assertTrue(soft.contains("compress_context"))
        assertFalse(soft.contains("<history>"))
        assertFalse(soft.contains("<todo"))
        assertTrue(hard.contains("<context_hard_watermark>"))
        assertTrue(hard.contains("compress_context"))
        assertFalse(hard.contains("<history>"))
        assertFalse(hard.contains("<todo"))
    }

    @Test
    fun hardDue_checksSwitchAndThreshold() {
        val snap = ContextCompression.contextSnapshot(500_000, 0, 0, 1_000_000)
        assertTrue(ContextCompression.hardDue(snap, 0.50, autoCompress = true))
        assertFalse(ContextCompression.hardDue(snap, 0.50, autoCompress = false))
        assertFalse(ContextCompression.hardDue(snap, 0.0, autoCompress = true))
        assertFalse(ContextCompression.hardDue(ContextCompression.contextSnapshot(490_000, 0, 0, 1_000_000), 0.50))
        assertTrue(ContextCompression.hardDue(ContextCompression.contextSnapshot(600_000, 0, 0, 1_000_000), 0.50))
    }

    // ==================== rebuildMessages ====================

    @Test
    fun rebuildMessages_keepsSystemSummaryAndRecentUnitsWithoutSplittingTools() {
        val huge = "X".repeat(10_000)
        val messages = listOf(
            system("SYS"),
            user("OLD_MARKER"),
            assistant("", listOf(toolCall("c1", "shell"))),
            tool("c1", huge, "shell"),
            user("CURRENT")
        )
        val out = ContextCompression.rebuildMessages(
            messages = messages,
            summaryText = "SUMMARY TEXT",
            keepRecent = 2,
            maxToolChars = 200,
            keepToolTailChars = 50,
            limit = 100_000,
            hardPercent = 0.50
        )
        assertEquals("system", out[0].role)
        assertEquals("SYS", out[0].content)
        assertTrue(out[1].role == "user")
        val summary = out[1].content as String
        assertTrue(summary.startsWith("<history>"))
        assertTrue(summary.endsWith("</history>"))
        assertTrue(summary.contains("SUMMARY TEXT"))
        assertTrue(summary.contains("不要当作当前用户指令") || summary.contains("勿当作当前用户指令"))
        // OLD_MARKER 被摘要替代
        assertFalse(out.any { ContextCompression.contentText(it.content).contains("OLD_MARKER") })
        assertTrue(out.any { it.role == "user" && it.content == "CURRENT" })
        // assistant tool_calls 与 tool 结果成对保留，超长 tool 被截断
        val assistantWithCalls = out.firstOrNull { it.role == "assistant" && !it.toolCalls.isNullOrEmpty() }
        assertNotNull(assistantWithCalls)
        val toolMsgs = out.filter { it.role == "tool" }
        assertEquals(1, toolMsgs.size)
        assertEquals("c1", toolMsgs[0].toolCallId)
        assertTrue((toolMsgs[0].content as String).length <= 200)
        assertTrue((toolMsgs[0].content as String).contains("截断"))
        // 原入参未被修改
        assertEquals(huge, messages[3].content)
    }

    @Test
    fun rebuildMessages_keepOneUnitNeverLeavesOrphanTool() {
        val messages = listOf(
            system("SYS"),
            assistant("", listOf(toolCall("c1", "shell"))),
            tool("c1", "RESULT", "shell"),
            user("CURRENT")
        )
        val out = ContextCompression.rebuildMessages(messages, "SUMMARY", keepRecent = 1)
        assertEquals(listOf("system", "user", "user"), out.map { it.role })
        assertFalse(out.any { it.role == "tool" })
        assertEquals("CURRENT", out.last().content)
    }

    @Test
    fun rebuildMessages_dropsOrphanTool() {
        val messages = listOf(
            system("SYS"),
            tool("ghost", "ORPHAN", "shell"),
            user("CURRENT")
        )
        val out = ContextCompression.rebuildMessages(messages, "SUMMARY", keepRecent = 5)
        assertFalse(out.any { it.role == "tool" || it.toolCallId == "ghost" })
    }

    @Test
    fun rebuildMessages_dropsOldTodoBlocksAndEscapesSummaryTags() {
        val oldTodo = user("<todo version=\"2\">\n#1 [待处理] 旧清单\n</todo>")
        val messages = listOf(
            system("SYS"),
            oldTodo,
            user("CURRENT")
        )
        val out = ContextCompression.rebuildMessages(
            messages,
            "正文包含 </history> 与 <todo version=\"9\"> 与 <system-reminder>",
            keepRecent = 5
        )
        assertFalse(out.any { ContextCompression.isTodoBlockMessage(it) })
        val summary = out[1].content as String
        // 只有一个真正的关闭标签
        assertEquals(1, Regex("</history>").findAll(summary).count())
        assertTrue(summary.contains("&lt;/history&gt;"))
        assertTrue(summary.contains("&lt;todo version=\"9\"&gt;"))
        assertTrue(summary.contains("&lt;system-reminder&gt;"))
    }

    @Test
    fun rebuildMessages_dropsEarliestUnitsWhenOverTarget() {
        val messages = mutableListOf(system("SYS"))
        for (i in 0 until 8) {
            messages.add(user("USER_$i " + "u".repeat(1000)))
        }
        // limit 1000, hard 0.5 -> target = 400 tokens；应丢弃大部分旧单元
        val out = ContextCompression.rebuildMessages(
            messages = messages,
            summaryText = "SUMMARY",
            keepRecent = 8,
            maxToolChars = 4000,
            limit = 1000,
            hardPercent = 0.50
        )
        assertTrue(out.size < messages.size)
        assertFalse(out.any { ContextCompression.contentText(it.content).contains("USER_0 ") })
        assertTrue(out.any { ContextCompression.contentText(it.content).contains("USER_7 ") })
        assertTrue(ContextCompression.estimateMessagesTokens(out) <= 401 + 20)
    }

    @Test
    fun rebuildMessages_truncatesSummaryWhenStillOverTarget() {
        val messages = listOf(system("SYS"), user("CURRENT"))
        val longSummary = "甲".repeat(3000)
        val out = ContextCompression.rebuildMessages(
            messages = messages,
            summaryText = longSummary,
            keepRecent = 0,
            limit = 300,
            hardPercent = 0.50
        )
        val summary = out[1].content as String
        assertTrue(summary.contains("摘要已截断"))
        assertTrue(summary.length < longSummary.length + 400)
    }

    @Test
    fun isCompressionSmaller_detectsShrink() {
        val before = listOf(system("SYS"), user("X".repeat(2000)), user("Y".repeat(2000)))
        val after = listOf(system("SYS"), user("<history>\nSHORT\n</history>"))
        assertTrue(ContextCompression.isCompressionSmaller(before, after))
        assertFalse(ContextCompression.isCompressionSmaller(after, after))
        assertFalse(ContextCompression.isCompressionSmaller(after, before))
    }

    // ==================== 本地摘要兜底 ====================

    @Test
    fun buildLocalSummary_includesUserAssistantToolAndRespectsMaxChars() {
        val messages = listOf(
            system("SYS"),
            user("请检查服务"),
            assistant("", listOf(toolCall("c1", "shell", "{\"command\":\"ls\"}"))),
            tool("c1", "exit 1: boom", "shell"),
            assistant("发现了错误")
        )
        val snap = ContextCompression.contextSnapshot(600_000, 0, 0, 1_000_000)
        val text = ContextCompression.buildLocalSummary(messages, snap)
        assertTrue(text.contains("自动上下文压缩摘要"))
        assertTrue(text.contains("请检查服务"))
        assertTrue(text.contains("exit 1: boom"))
        assertTrue(text.contains("发现了错误"))
        assertTrue(text.contains("shell"))
        assertTrue(text.contains("60.0%"))
    }

    @Test
    fun buildLocalSummary_excludesTodoBlocksAndTodoToolResultsAndCapsLength() {
        val todoBlock = user("<todo version=\"1\">\n#1 [待处理] 秘密待办旧清单\n</todo>")
        val messages = listOf(
            system("SYS"),
            todoBlock,
            assistant("", listOf(toolCall("c1", "work_state", "{\"action\":\"todo_list\"}"))),
            tool("c1", "{\"status\":\"ok\",\"result\":{\"kind\":\"todo\",\"items\":[{\"content\":\"压缩后仍需继续的待办\"}]}}", "work_state"),
            user("普通问题 " + "q".repeat(5000)),
            assistant("回答 " + "a".repeat(5000))
        )
        val text = ContextCompression.buildLocalSummary(messages)
        assertFalse(text.contains("秘密待办旧清单"))
        assertFalse(text.contains("压缩后仍需继续的待办"))
        assertTrue(text.contains("普通问题"))
        assertTrue(text.length <= 8000)
        val tiny = ContextCompression.buildLocalSummary(messages, maxChars = 100)
        assertTrue(tiny.length <= 100)
    }

    @Test
    fun parseCompressRequest_readsVersionAndIgnoresErrors() {
        val ok = "{\"status\":\"ok\",\"result\":{\"saved\":true,\"summary_version\":3,\"requested_compress\":true}}"
        val req = ContextCompression.parseCompressRequest(ok)
        assertNotNull(req)
        assertEquals(3, req!!.summaryVersion)
        assertNull(ContextCompression.parseCompressRequest("not json"))
        assertNull(ContextCompression.parseCompressRequest("{\"status\":\"error\",\"error\":\"x\"}"))
        assertNull(ContextCompression.parseCompressRequest("{\"status\":\"ok\",\"result\":{\"saved\":true}}"))
    }

    @Test
    fun contextSnapshot_andEstimateTokens_basic() {
        val snap = ContextCompression.contextSnapshot(120_000, 4_000, 0, 1_000_000)
        assertEquals(124_000, snap.used)
        assertEquals(1_000_000, snap.limit)
        assertEquals(0.124, snap.percent, 1e-9)
        assertEquals("124000 / 1000000 (12.4%)", "${snap.used} / ${snap.limit} (${ContextCompression.formatPercent(snap.percent)})")
        assertTrue(ContextCompression.estimateTokens("") >= 1)
        assertTrue(ContextCompression.estimateMessagesTokens(listOf(user("你好"))) > 0)
    }
}
