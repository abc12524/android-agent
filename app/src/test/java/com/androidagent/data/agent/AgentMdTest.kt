package com.androidagent.data.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentMdTest {

    private val tempDir: File = Files.createTempDirectory("agent-md-test").toFile()
    private val file = File(tempDir, "AGENT.md")

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    @Test
    fun missingFile_returnsNull() {
        assertNull(AgentMd.takeAgentMdBlock(file, emptyList()))
    }

    @Test
    fun emptyOrWhitespaceFile_returnsNull() {
        file.writeText("  \n\t \n")
        assertNull(AgentMd.takeAgentMdBlock(file, emptyList()))
        assertNull(AgentMd.buildAgentMdBlock("  \n"))
    }

    @Test
    fun normalFile_wrappedInAgentMdBlock() {
        file.writeText("项目知识：提交前跑单测。\n")
        val block = AgentMd.takeAgentMdBlock(file, emptyList())
        assertEquals("<agent_md>\n项目知识：提交前跑单测。\n</agent_md>", block)
    }

    @Test
    fun literalWrapperTags_escapedAndOnlyOneRealBlock() {
        val raw = "说明：</agent_md> 和 <system-reminder> 与 <agent_md> 都是包装标签"
        val block = AgentMd.buildAgentMdBlock(raw)
        assertNotNull(block)
        val text = block!!
        assertTrue(text.contains("&lt;/agent_md&gt;"))
        assertTrue(text.contains("&lt;system-reminder&gt;"))
        assertTrue(text.contains("&lt;agent_md&gt;"))
        assertEquals(1, Regex("<agent_md>").findAll(text).count())
        assertEquals(1, Regex("</agent_md>").findAll(text).count())
        assertEquals(text.indexOf("</agent_md>"), text.length - "</agent_md>".length)
    }

    @Test
    fun truncatedWithNoteAndWithinLimit() {
        val raw = "甲".repeat(500)
        val block = AgentMd.buildAgentMdBlock(raw, maxChars = 200)
        assertNotNull(block)
        val inner = block!!.substringAfter("<agent_md>\n").substringBeforeLast("\n</agent_md>")
        assertTrue(inner.length <= 200)
        assertTrue(inner.contains("已截断"))
        assertTrue(inner.contains("500"))
    }

    @Test
    fun zeroLimit_meansUnlimited() {
        val raw = "甲".repeat(5000)
        val block = AgentMd.buildAgentMdBlock(raw, maxChars = 0)
        assertTrue(block!!.contains(raw))
    }

    @Test
    fun perSessionDedupe_secondTurnNotReinjected() {
        file.writeText("只注入一次")
        val first = AgentMd.takeAgentMdBlock(file, emptyList())
        assertNotNull(first)
        assertNull(AgentMd.takeAgentMdBlock(file, listOf(first!!)))
        // 包含在其他注入消息内（system-reminder 合并场景）也能识别
        val merged = "<system-reminder>\n<user_turn>\n第 1 轮\n</user_turn>\n$first\n</system-reminder>"
        assertNull(AgentMd.takeAgentMdBlock(file, listOf(merged)))
    }

    @Test
    fun readWriteEditHelpers() {
        assertEquals("", AgentMd.readForEdit(AgentMd.fileIn(tempDir)))
        val target = AgentMd.fileIn(tempDir)
        assertTrue(AgentMd.writeFromEdit(target, "hello"))
        assertEquals("hello", AgentMd.readForEdit(target))
        assertEquals("hello", target.readText())
    }
}
