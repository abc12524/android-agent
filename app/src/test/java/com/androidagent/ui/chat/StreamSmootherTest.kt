package com.androidagent.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSmootherTest {

    private fun revealAll(s: StreamSmoother, maxTicks: Int = 2000): Int {
        var ticks = 0
        while (s.advance()) {
            ticks++
            assertTrue("runaway ticks", ticks < maxTicks)
        }
        return ticks
    }

    @Test
    fun neverOverflows_andAlwaysPrefix() {
        val s = StreamSmoother()
        val text = buildString { repeat(1500) { append(('a' + it % 26)) } }
        for (i in text.indices) {
            s.append(text[i].toString())
            s.advance()
            val visible = s.visible()
            assertTrue("shown=${s.shownLength} len=${s.length}", s.shownLength <= s.length)
            assertEquals(text.substring(0, s.shownLength), visible)
        }
        revealAll(s)
        assertEquals(text.length, s.shownLength)
        assertEquals(text, s.visible())
    }

    @Test
    fun smallBacklog_revealsOneByOne() {
        val s = StreamSmoother()
        s.append("思")          // backlog=1 → 直接露 1 个，不越界
        assertTrue(s.advance())
        assertEquals(1, s.shownLength)
        assertEquals("思", s.visible())
        assertFalse(s.advance())

        s.append("考")          // backlog=1
        assertTrue(s.advance())
        assertEquals(2, s.shownLength)
        assertEquals("思考", s.visible())
    }

    @Test
    fun smallBacklogAtBase_isCappedByBacklog() {
        val s = StreamSmoother()
        s.append("x".repeat(3)) // backlog=3，单拍取片不能超过 backlog
        s.advance()
        assertTrue(s.shownLength <= 3)
        revealAll(s)
        assertEquals(3, s.shownLength)
    }

    @Test
    fun backlogCurve_slowWhenSmall_fastWhenLarge() {
        // 小 backlog（<baseCount）每拍推进很慢
        val small = StreamSmoother()
        small.append("x".repeat(20))
        small.advance()
        assertTrue("small backlog pick should be small", small.shownLength < 20)

        // 大 backlog 首拍明显更快（> baseCount 区间之后提速）
        val large = StreamSmoother()
        large.append("x".repeat(2000))
        large.advance()
        assertTrue("large backlog should advance faster", large.shownLength > 100)
        assertTrue(large.shownLength <= 2000)
    }

    @Test
    fun slidingAverage_doesNotOvershootAndConverges() {
        val s = StreamSmoother()
        val text = "y".repeat(500)
        s.append(text)
        val ticks = revealAll(s)
        assertEquals(500, s.shownLength)
        assertEquals(text, s.visible())
        assertTrue("should converge within bounded ticks, got $ticks", ticks < 200)
        // 单调不减
        var last = 0
        val s2 = StreamSmoother()
        s2.append("y".repeat(300))
        while (s2.advance()) {
            assertTrue(s2.shownLength >= last)
            last = s2.shownLength
        }
    }

    @Test
    fun flush_jumpsToTargetOnce() {
        val s = StreamSmoother()
        s.append("hello world")
        assertTrue(s.advance())
        assertTrue(s.shownLength < s.length)
        assertTrue(s.flush())
        assertEquals(s.length, s.shownLength)
        assertEquals("hello world", s.visible())
        assertFalse(s.flush())
    }

    @Test
    fun clear_resetsEverything() {
        val s = StreamSmoother()
        s.append("hello")
        s.advance()
        s.clear()
        assertEquals(0, s.length)
        assertEquals(0, s.shownLength)
        assertEquals("", s.visible())
        s.append("hi")
        assertTrue(s.advance())
        assertEquals("hi", s.visible())
    }
}
