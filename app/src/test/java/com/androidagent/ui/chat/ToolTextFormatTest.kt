package com.androidagent.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolTextFormatTest {

    // ---------- prettyJson ----------

    @Test
    fun prettyJson_object_formattedWithTwoSpaces() {
        val out = prettyJson("{\"a\":1,\"b\":{\"c\":\"x\"}}")
        assertEquals(
            "{\n  \"a\": 1,\n  \"b\": {\n    \"c\": \"x\"\n  }\n}",
            out,
        )
    }

    @Test
    fun prettyJson_array_formatted() {
        val out = prettyJson("[1,2,3]")
        assertEquals("[\n  1,\n  2,\n  3\n]", out)
    }

    @Test
    fun prettyJson_invalid_returnsOriginal() {
        assertEquals("not json", prettyJson("not json"))
        assertEquals("{broken", prettyJson("{broken"))
    }

    @Test
    fun prettyJson_empty_returnsOriginal() {
        assertEquals("", prettyJson(""))
        assertEquals("   ", prettyJson("   "))
    }

    @Test
    fun prettyJson_primitive_returnsOriginal() {
        assertEquals("\"hello\"", prettyJson("\"hello\""))
        assertEquals("42", prettyJson("42"))
    }

    // ---------- formatToolArgs ----------

    @Test
    fun formatToolArgs_emptyAndEmptyObject_blank() {
        assertEquals("", formatToolArgs(""))
        assertEquals("", formatToolArgs("   "))
        assertEquals("", formatToolArgs("{}"))
        assertEquals("", formatToolArgs(" { } "))
    }

    @Test
    fun formatToolArgs_validJson_pretty() {
        assertEquals(
            "{\n  \"action\": \"shell\"\n}",
            formatToolArgs("{\"action\":\"shell\"}"),
        )
    }

    @Test
    fun formatToolArgs_invalid_returnsOriginal() {
        assertEquals("{oops", formatToolArgs("{oops"))
    }

    // ---------- clipLines ----------

    @Test
    fun clipLines_exactly20Lines_notClipped() {
        val text = (1..20).joinToString("\n") { "line $it" }
        val r = clipLines(text)
        assertEquals(20, r.totalLines)
        assertFalse(r.clipped)
        assertEquals(0, r.hiddenLines)
        assertEquals(text, r.text)
    }

    @Test
    fun clipLines_21Lines_clippedWithOneHidden() {
        val text = (1..21).joinToString("\n") { "line $it" }
        val r = clipLines(text, 20)
        assertEquals(21, r.totalLines)
        assertTrue(r.clipped)
        assertEquals(1, r.hiddenLines)
        assertEquals((1..20).joinToString("\n") { "line $it" }, r.text)
    }

    @Test
    fun clipLines_emptyString_zeroLines() {
        val r = clipLines("")
        assertEquals("", r.text)
        assertEquals(0, r.totalLines)
        assertFalse(r.clipped)
        assertEquals(0, r.hiddenLines)
    }

    @Test
    fun clipLines_trailingNewline_notExtraLine() {
        val r = clipLines("a\nb\n")
        assertEquals(2, r.totalLines)
        assertFalse(r.clipped)
        assertEquals(2, clipLines((1..20).joinToString("\n") { "$it" } + "\n").totalLines)
    }

    @Test
    fun clipLines_crlf_normalized() {
        val text = (1..21).joinToString("\r\n") { "line $it" }
        val r = clipLines(text, 20)
        assertEquals(21, r.totalLines)
        assertTrue(r.clipped)
        assertEquals(1, r.hiddenLines)
        assertEquals((1..20).joinToString("\n") { "line $it" }, r.text)
        // 未截断的 CRLF 也统一为 LF
        assertEquals("a\nb", clipLines("a\r\nb").text)
    }

    @Test
    fun clipLines_multilineArgs_clipped() {
        val args = prettyJson(
            "{\"action\":\"shell\",\"params\":{\"command\":\"" +
                (1..25).joinToString(";") { "echo $it" } + "\"}}",
        )
        val r = clipLines(args, 20)
        assertTrue(r.clipped)
        assertEquals(r.totalLines - 20, r.hiddenLines)
        assertEquals(20, r.text.split("\n").size)
    }

    @Test
    fun clipLines_customMaxLines() {
        val r = clipLines("a\nb\nc", 2)
        assertEquals("a\nb", r.text)
        assertEquals(3, r.totalLines)
        assertEquals(1, r.hiddenLines)
        assertTrue(r.clipped)
    }
}
