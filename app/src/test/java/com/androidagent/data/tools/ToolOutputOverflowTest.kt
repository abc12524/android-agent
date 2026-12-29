package com.androidagent.data.tools

import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

class ToolOutputOverflowTest {

    private val tempDir: File = Files.createTempDirectory("overflow-test").toFile()

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    private fun outputDir() = File(tempDir, "tool_outputs")

    @Test
    fun overLimit_writesFullContentAndTruncatesResultWithSedHint() {
        val content = "LINE0-" + "x".repeat(5000) + "-END_MARKER"
        val today = LocalDate.of(2026, 12, 29)
        val maxChars = 300
        val res = ToolOutputOverflow.handle(
            output = content,
            outputDir = outputDir(),
            maxChars = maxChars,
            enabled = true,
            keepDays = 7,
            today = today
        )
        assertTrue(res.written)
        assertNotNull(res.path)
        val saved = File(res.path!!)
        assertTrue(saved.isFile)
        // 目录结构 <outputDir>/<UTC yyyy-MM-dd>/cmd_<hash>.txt，文件名不含原文
        assertEquals("2026-12-29", saved.parentFile!!.name)
        assertEquals(outputDir().canonicalPath, saved.parentFile!!.parentFile!!.canonicalPath)
        assertTrue(Regex("^cmd_[0-9a-f]{16}\\.txt$").matches(saved.name))
        assertFalse(saved.name.contains("LINE0"))
        // 完整原文
        assertEquals(content, saved.readText(Charsets.UTF_8))
        // 结果截断并含路径与 sed 提示，总长不超预算
        assertTrue(res.output.length <= maxChars)
        assertTrue(res.output.contains(saved.absolutePath))
        assertTrue(res.output.contains("sed -n '1,200p' ${saved.absolutePath}"))
        assertTrue(res.output.contains("完整输出已存"))
        assertTrue(res.output.endsWith("查看]"))
    }

    @Test
    fun underLimit_doesNotWriteFile() {
        val content = "small output"
        val res = ToolOutputOverflow.handle(content, outputDir(), maxChars = 100)
        assertEquals(content, res.output)
        assertFalse(res.written)
        assertNull(res.path)
        assertFalse(outputDir().exists())
    }

    @Test
    fun disabledSwitch_doesNotWriteFile() {
        val content = "x".repeat(5000)
        val res = ToolOutputOverflow.handle(content, outputDir(), maxChars = 100, enabled = false)
        assertEquals(content, res.output)
        assertFalse(res.written)
        assertNull(res.path)
        assertFalse(outputDir().exists())
    }

    @Test
    fun jsonResult_addsOverflowPathAndStaysWithinBudget() {
        val json = "{\"status\":\"ok\",\"result\":{\"output\":\"" + "x".repeat(2000) + "\"}}"
        val maxChars = 300
        val res = ToolOutputOverflow.handle(json, outputDir(), maxChars = maxChars)
        assertTrue(res.written)
        assertNotNull(res.path)
        assertTrue(res.output.length <= maxChars)
        assertTrue(res.output.contains("overflow_path"))
        assertTrue(res.output.contains(res.path!!))
        // 仍为合法 JSON 且顶层带 overflow_path
        val parsed = JsonParser.parseString(res.output)
        assertTrue(parsed.isJsonObject)
        assertEquals(res.path, parsed.asJsonObject.get("overflow_path").asString)
        // 原文完整落盘
        assertEquals(json, File(res.path!!).readText(Charsets.UTF_8))
    }

    @Test
    fun tinyBudget_stillKeepsPathWithoutExceedingBudget() {
        val content = "x".repeat(1000)
        val pathDir = outputDir()
        val res = ToolOutputOverflow.handle(content, pathDir, maxChars = 20)
        assertTrue(res.output.length <= 20)
        assertTrue(res.written)
        assertNotNull(res.path)
    }

    @Test
    fun cleanupExpiredDateDirs_removesOnlyOldDateDirectories() {
        val root = outputDir()
        val today = LocalDate.of(2026, 12, 29)
        val oldDir = File(root, "2026-12-10").apply { mkdirs(); File(this, "a.txt").writeText("old") }
        val recentDir = File(root, "2026-12-27").apply { mkdirs(); File(this, "b.txt").writeText("recent") }
        val nonDateDir = File(root, "notes").apply { mkdirs(); File(this, "c.txt").writeText("keep") }
        val removed = ToolOutputOverflow.cleanupExpiredDateDirs(root, keepDays = 7, today = today)
        assertEquals(1, removed)
        assertFalse(oldDir.exists())
        assertTrue(recentDir.isDirectory)
        assertTrue(nonDateDir.isDirectory)
    }

    @Test
    fun writeFailure_silentlyDegradesToOriginalOutput() {
        // 输出目录位置被同名普通文件占据，mkdirs 失败
        val blocker = File(tempDir, "not_a_dir").apply { writeText("block") }
        val content = "y".repeat(1000)
        val res = ToolOutputOverflow.handle(content, blocker, maxChars = 100)
        assertEquals(content, res.output)
        assertFalse(res.written)
        assertNull(res.path)
    }

    @Test
    fun handle_cleansExpiredDirsAutomatically() {
        val root = outputDir()
        val today = LocalDate.of(2026, 12, 29)
        val oldDir = File(root, "2026-01-01").apply { mkdirs() }
        val res = ToolOutputOverflow.handle(
            output = "z".repeat(500),
            outputDir = root,
            maxChars = 100,
            keepDays = 7,
            today = today
        )
        assertTrue(res.written)
        assertFalse(oldDir.exists())
    }
}
