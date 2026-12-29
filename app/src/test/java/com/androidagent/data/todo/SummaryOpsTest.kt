package com.androidagent.data.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryOpsTest {

    @Test
    fun applySummaryEdit_replaceUniqueOldText() {
        val r = SummaryOps.applySummaryEdit("第一段背景\n第二段结论", "第二段结论", "第二段新结论")
        assertTrue(r is SummaryOps.EditResult.Ok)
        r as SummaryOps.EditResult.Ok
        assertEquals("第一段背景\n第二段新结论", r.content)
        assertEquals("第一段背景\n".length, r.changedAt)
    }

    @Test
    fun applySummaryEdit_oldTextNotFound() {
        val r = SummaryOps.applySummaryEdit("第一段", "不存在", "x")
        assertTrue(r is SummaryOps.EditResult.Err)
        r as SummaryOps.EditResult.Err
        assertEquals("old_text_not_found", r.code)
    }

    @Test
    fun applySummaryEdit_oldTextNotUniqueReportsMatches() {
        val r = SummaryOps.applySummaryEdit("段一段二段", "段", "x")
        assertTrue(r is SummaryOps.EditResult.Err)
        r as SummaryOps.EditResult.Err
        assertEquals("old_text_not_unique", r.code)
        assertEquals(3, r.extra["matches"])
    }

    @Test
    fun applySummaryEdit_oldTextWithMissingNewTextDeletesContent() {
        val r = SummaryOps.applySummaryEdit("A\nDELETE_ME\nB", "DELETE_ME", null, newTextProvided = false)
        assertTrue(r is SummaryOps.EditResult.Ok)
        r as SummaryOps.EditResult.Ok
        assertEquals("A\n\nB", r.content)
    }

    @Test
    fun applySummaryEdit_withoutOldTextAppendsNewline() {
        val r = SummaryOps.applySummaryEdit("第一段背景", null, "第二段结论", newTextProvided = true)
        assertTrue(r is SummaryOps.EditResult.Ok)
        r as SummaryOps.EditResult.Ok
        assertEquals("第一段背景\n第二段结论", r.content)
        assertEquals("第一段背景".length, r.changedAt)
    }

    @Test
    fun applySummaryEdit_appendWhenExistingEndsWithNewline() {
        val r = SummaryOps.applySummaryEdit("第一段\n", null, "第二段")
        assertTrue(r is SummaryOps.EditResult.Ok)
        assertEquals("第一段\n第二段", (r as SummaryOps.EditResult.Ok).content)
    }

    @Test
    fun applySummaryEdit_appendToEmptyContent() {
        val r = SummaryOps.applySummaryEdit("", null, "第一段")
        assertTrue(r is SummaryOps.EditResult.Ok)
        assertEquals("第一段", (r as SummaryOps.EditResult.Ok).content)
    }

    @Test
    fun applySummaryEdit_requiresEitherOldOrNewText() {
        val r = SummaryOps.applySummaryEdit("旧内容", null, "", newTextProvided = true)
        assertTrue(r is SummaryOps.EditResult.Err)
        assertEquals("bad_request", (r as SummaryOps.EditResult.Err).code)
        val r2 = SummaryOps.applySummaryEdit("旧内容", null, null, newTextProvided = false)
        assertTrue(r2 is SummaryOps.EditResult.Err)
        assertEquals("bad_request", (r2 as SummaryOps.EditResult.Err).code)
    }

    @Test
    fun checkBaseVersion_handlesMissingAndConflict() {
        val missing = SummaryOps.checkBaseVersion(null, 2)
        assertEquals("missing_base_version", missing!!.code)
        val conflict = SummaryOps.checkBaseVersion(1, 2)
        assertEquals("version_conflict", conflict!!.code)
        assertEquals(2, conflict.extra["current_version"])
        assertNull(SummaryOps.checkBaseVersion(2, 2))
    }

    @Test
    fun validateSummaryContent_rejectsEmptyAndTooLong() {
        val empty = SummaryOps.validateSummaryContent("   ")
        assertEquals("empty", (empty as SummaryOps.Validation.Err).code)
        val ok = SummaryOps.validateSummaryContent("  正文  ")
        assertEquals("正文", (ok as SummaryOps.Validation.Ok).content)
        val tooLong = SummaryOps.validateSummaryContent("x".repeat(11), maxChars = 10)
        assertTrue(tooLong is SummaryOps.Validation.Err)
        tooLong as SummaryOps.Validation.Err
        assertEquals("too_long", tooLong.code)
        assertEquals(10, tooLong.extra["limit"])
        assertEquals(11, tooLong.extra["length"])
        // 默认上限 60000
        assertEquals(60_000, SummaryOps.SUMMARY_MAX_CHARS)
        assertTrue(SummaryOps.validateSummaryContent("x".repeat(60_000)) is SummaryOps.Validation.Ok)
        assertTrue(SummaryOps.validateSummaryContent("x".repeat(60_001)) is SummaryOps.Validation.Err)
    }

    @Test
    fun slicePage_paginatesUntilEnd() {
        val full = "第一段背景\n第二段结论"
        val p1 = SummaryOps.slicePage(full, 0, 5)
        assertEquals("第一段背景", p1.content)
        assertEquals(5, p1.nextOffset)
        val p2 = SummaryOps.slicePage(full, 5, 50)
        assertTrue(p2.content.startsWith("\n"))
        assertNull(p2.nextOffset)
        val empty = SummaryOps.slicePage(full, 100, 10)
        assertEquals("", empty.content)
        assertNull(empty.nextOffset)
    }
}
