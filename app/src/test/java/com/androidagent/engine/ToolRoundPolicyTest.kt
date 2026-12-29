package com.androidagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRoundPolicyTest {

    @Test
    fun zeroMaxRounds_meansUnlimited_neverWarns() {
        assertTrue(ToolRoundPolicy.isUnlimited(0))
        assertTrue(ToolRoundPolicy.isUnlimited(-1))
        assertTrue(ToolRoundPolicy.canRunRound(0, 0))
        assertTrue(ToolRoundPolicy.canRunRound(0, 999))
        assertFalse(ToolRoundPolicy.shouldWarnRoundLimit(0, 0))
        assertFalse(ToolRoundPolicy.shouldWarnRoundLimit(0, 8))
        assertTrue(ToolRoundPolicy.canRetryAfterThinking(0, 100))
        assertTrue(ToolRoundPolicy.TOOL_LIMIT_WARNING.contains("工具调用次数上限"))
    }

    @Test
    fun positiveMaxRounds_keepsExistingLimitAndWarnsOnceAtMaxRound() {
        assertFalse(ToolRoundPolicy.isUnlimited(8))
        assertTrue(ToolRoundPolicy.canRunRound(8, 0))
        assertTrue(ToolRoundPolicy.canRunRound(8, 8))
        assertTrue(ToolRoundPolicy.canRunRound(8, 9))
        assertFalse(ToolRoundPolicy.canRunRound(8, 10))
        assertFalse(ToolRoundPolicy.shouldWarnRoundLimit(8, 7))
        assertTrue(ToolRoundPolicy.shouldWarnRoundLimit(8, 8))
        assertFalse(ToolRoundPolicy.shouldWarnRoundLimit(8, 9))
        assertTrue(ToolRoundPolicy.canRetryAfterThinking(8, 8))
        assertFalse(ToolRoundPolicy.canRetryAfterThinking(8, 9))
    }

    @Test
    fun oneMaxRound_boundarySemantics() {
        assertTrue(ToolRoundPolicy.canRunRound(1, 0))
        assertTrue(ToolRoundPolicy.canRunRound(1, 1))
        assertTrue(ToolRoundPolicy.canRunRound(1, 2))
        assertFalse(ToolRoundPolicy.canRunRound(1, 3))
        assertTrue(ToolRoundPolicy.shouldWarnRoundLimit(1, 1))
        assertFalse(ToolRoundPolicy.shouldWarnRoundLimit(1, 0))
        assertEquals(false, ToolRoundPolicy.isUnlimited(1))
    }
}
