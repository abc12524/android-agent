package com.androidagent.data.ask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AskUserLogicTest {

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("期望抛出 AskUserError(invalid_argument)")
        } catch (e: AskUserError) {
            assertEquals("invalid_argument", e.code)
        }
    }

    private fun assertCode(expected: String, block: () -> Unit) {
        try {
            block()
            fail("期望抛出 AskUserError($expected)")
        } catch (e: AskUserError) {
            assertEquals(expected, e.code)
        }
    }

    // ==================== schema 归一化 ====================

    @Test
    fun parseQuestions_supportsStringAndObjectOptionsAndAliases() {
        val args = mapOf<String, Any?>(
            "question" to "  选一个  ",
            "options" to listOf(
                "  A  ",
                mapOf(
                    "name" to "B",
                    "value" to "b",
                    "desc" to "补充说明",
                    "followups" to listOf(
                        mapOf(
                            "prompt" to " 继续吗？",
                            "title" to "追问",
                            "options" to listOf("是", "否"),
                            "default" to "2"
                        )
                    )
                )
            ),
            "default" to 1
        )
        val qs = AskUserLogic.parseQuestions(args)
        assertEquals(1, qs.size)
        val q = qs[0]
        assertEquals("选一个", q.question)
        assertEquals("", q.header)
        assertEquals(1, q.default)
        assertEquals(2, q.options.size)

        val a = q.options[0]
        assertEquals("A", a.label)
        assertNull(a.value)
        assertEquals("", a.description)
        assertTrue(a.next.isEmpty())

        val b = q.options[1]
        assertEquals("B", b.label)
        assertEquals("b", b.value)
        assertEquals("补充说明", b.description)
        assertEquals(1, b.next.size)
        val sub = b.next[0]
        assertEquals("继续吗？", sub.question)
        assertEquals("追问", sub.header)
        assertEquals(2, sub.default)
        assertEquals(listOf("是", "否"), sub.options.map { it.label })
    }

    @Test
    fun parseQuestions_singleQuestionMayOmitTextAndObjectLabelFallsBackToValue() {
        val qs = AskUserLogic.parseQuestions(
            mapOf<String, Any?>(
                "options" to listOf(mapOf("value" to "仅值"))
            )
        )
        assertEquals(1, qs.size)
        assertEquals("", qs[0].question)
        assertEquals("仅值", qs[0].options[0].label)
        assertEquals("仅值", qs[0].options[0].value)
    }

    @Test
    fun parseQuestions_defaultValidationRejectsOutOfRangeAndNonInteger() {
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("question" to "q", "options" to listOf("a", "b"), "default" to 0)
            )
        }
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("question" to "q", "options" to listOf("a", "b"), "default" to 3)
            )
        }
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("question" to "q", "options" to listOf("a", "b"), "default" to "x")
            )
        }
        // Gson 反序列化出的整数值 Double 也能识别
        val ok = AskUserLogic.parseQuestions(
            mapOf("question" to "q", "options" to listOf("a", "b"), "default" to 2.0)
        )
        assertEquals(2, ok[0].default)
    }

    @Test
    fun parseQuestions_rejectsEmptyOptionsAndBadEntries() {
        assertInvalid { AskUserLogic.parseQuestions(mapOf("question" to "q")) }
        assertInvalid { AskUserLogic.parseQuestions(mapOf("question" to "q", "options" to emptyList<String>())) }
        assertInvalid {
            AskUserLogic.parseQuestions(mapOf("question" to "q", "options" to listOf(mapOf("description" to "无标签"))))
        }
        assertInvalid {
            AskUserLogic.parseQuestions(mapOf("question" to "q", "options" to listOf(123)))
        }
        assertInvalid { AskUserLogic.parseQuestions(mapOf("questions" to emptyList<Any>())) }
        assertInvalid { AskUserLogic.parseQuestions(mapOf("questions" to listOf("不是对象"))) }
        // questions 模式下必须有 question 或 header
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("questions" to listOf(mapOf("options" to listOf("a"))))
            )
        }
    }

    @Test
    fun parseQuestions_enforcesLimits() {
        // 单问题选项最多 20
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("question" to "q", "options" to (1..21).map { "opt$it" })
            )
        }
        val twenty = AskUserLogic.parseQuestions(
            mapOf("question" to "q", "options" to (1..20).map { "opt$it" })
        )
        assertEquals(20, twenty[0].options.size)

        // 同层最多 12 个问题
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("questions" to (1..13).map { mapOf("question" to "q$it", "options" to listOf("a")) })
            )
        }

        // 整棵问题树最多 40 个问题（含分支）：4 + 4*12 = 52 超限
        val branch = (1..12).map { mapOf("question" to "b$it", "options" to listOf("a")) }
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf(
                    "questions" to (1..4).map {
                        mapOf(
                            "question" to "q$it",
                            "options" to listOf(mapOf("label" to "深", "next" to branch))
                        )
                    }
                )
            )
        }

        // 分支追问最多 4 层：root(1) → l1(2) → l0(3) → leaf(4) 合法
        fun chain(levels: Int): Map<String, Any?> {
            var node: Map<String, Any?> = mapOf("question" to "leaf", "options" to listOf("a"))
            repeat(levels) { node = mapOf("question" to "l$it", "options" to listOf(mapOf("label" to "深", "next" to listOf(node)))) }
            return node
        }
        val fourLevels = AskUserLogic.parseQuestions(mapOf("question" to "root", "options" to listOf(mapOf("label" to "深", "next" to listOf(chain(2))))))
        assertEquals(1, fourLevels.size)
        // root(1) → l2(2) → l1(3) → l0(4) → leaf(5)：第 5 层超限
        assertInvalid {
            AskUserLogic.parseQuestions(
                mapOf("question" to "root", "options" to listOf(mapOf("label" to "深", "next" to listOf(chain(3)))))
            )
        }
    }

    // ==================== 回填答案解析 ====================

    @Test
    fun parseAnswers_handlesArrayAnswerAndNulls() {
        val list = AskUserLogic.parseAnswers(
            mapOf("answers" to listOf(1, " 选项 ", null, 2.0))
        )
        assertEquals(listOf("1", "选项", "", "2"), list)

        assertEquals(listOf("自定义"), AskUserLogic.parseAnswers(mapOf("answer" to " 自定义 ")))
        assertEquals(emptyList<String>(), AskUserLogic.parseAnswers(emptyMap()))
        assertInvalid { AskUserLogic.parseAnswers(mapOf("answers" to "不是数组")) }
        assertInvalid { AskUserLogic.parseAnswers(mapOf("answer" to "  ")) }
    }

    @Test
    fun classify_matchesIndexLabelValueCustom() {
        val options = listOf(
            AskOption("甲", "a"),
            AskOption("乙", null)
        )
        assertEquals(AskChoice.Option(0), AskUserLogic.classify("1", options, null))
        assertEquals(AskChoice.Option(1), AskUserLogic.classify("2", options, null))
        assertEquals(AskChoice.Option(0), AskUserLogic.classify("甲", options, null))
        assertEquals(AskChoice.Option(0), AskUserLogic.classify("a", options, null))
        assertEquals(AskChoice.Custom, AskUserLogic.classify("3", options, null))
        assertEquals(AskChoice.CustomText("其它"), AskUserLogic.classify("其它", options, null))
        assertEquals(AskChoice.CustomText("99"), AskUserLogic.classify("99", options, null))
        // 空输入：有默认走默认，无默认返回 null
        assertEquals(AskChoice.Option(1), AskUserLogic.classify("", options, 2))
        assertNull(AskUserLogic.classify("", options, null))
    }

    // ==================== 结果信封 ====================

    @Test
    fun singleQuestion_producesFlatResult() {
        val qs = AskUserLogic.parseQuestions(
            mapOf("question" to "选一个", "options" to listOf("A", "B"))
        )
        val entries = AskUserLogic.resolveBackfill(qs, listOf("2"))
        val env = AskUserLogic.okResult(entries)
        assertEquals("ok", env["status"])
        @Suppress("UNCHECKED_CAST")
        val result = env["result"] as Map<String, Any?>
        assertEquals(2, result["index"])
        assertEquals("B", result["answer"])
        assertEquals(false, result["custom"])
        assertEquals("选一个", result["question"])
        assertFalse(result.containsKey("value"))
        assertFalse(result.containsKey("answers"))
    }

    @Test
    fun singleQuestion_customAnswerUsesNPlusOneIndex() {
        val qs = AskUserLogic.parseQuestions(
            mapOf("question" to "选一个", "options" to listOf("A", "B"))
        )
        val entries = AskUserLogic.resolveBackfill(qs, listOf("自己写的"))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(entries)["result"] as Map<String, Any?>
        assertEquals(3, result["index"])
        assertEquals("自己写的", result["answer"])
        assertEquals(true, result["custom"])
    }

    @Test
    fun optionWithValueDifferentFromLabel_includesValue() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "question" to "选",
                "options" to listOf(
                    mapOf("label" to "显示", "value" to "raw"),
                    mapOf("label" to "同名", "value" to "同名")
                )
            )
        )
        val byValue = AskUserLogic.resolveBackfill(qs, listOf("raw"))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(byValue)["result"] as Map<String, Any?>
        assertEquals(1, result["index"])
        assertEquals("显示", result["answer"])
        assertEquals("raw", result["value"])
        assertEquals(false, result["custom"])

        val same = AskUserLogic.resolveBackfill(qs, listOf("2"))
        @Suppress("UNCHECKED_CAST")
        val result2 = AskUserLogic.okResult(same)["result"] as Map<String, Any?>
        assertEquals("同名", result2["answer"])
        assertFalse(result2.containsKey("value"))
    }

    @Test
    fun multiQuestions_produceCountAndAnswersList() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "questions" to listOf(
                    mapOf("question" to "Q1", "header" to "H1", "options" to listOf("A", "B")),
                    mapOf("question" to "Q2", "options" to listOf("X", "Y"))
                )
            )
        )
        val entries = AskUserLogic.resolveBackfill(qs, listOf("2", "1"))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(entries)["result"] as Map<String, Any?>
        assertEquals(2, result["count"])
        @Suppress("UNCHECKED_CAST")
        val answers = result["answers"] as List<Map<String, Any?>>
        assertEquals(2, answers.size)
        assertEquals(2, answers[0]["index"])
        assertEquals("B", answers[0]["answer"])
        assertEquals("Q1", answers[0]["question"])
        assertEquals("H1", answers[0]["header"])
        assertEquals(1, answers[1]["index"])
        assertEquals("X", answers[1]["answer"])
        assertEquals("Q2", answers[1]["question"])
        assertFalse(answers[1].containsKey("header"))
    }

    @Test
    fun nextBranch_recursesAndCountsFollowups() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "questions" to listOf(
                    mapOf(
                        "question" to "主问题",
                        "options" to listOf(
                            mapOf(
                                "label" to "深入",
                                "next" to listOf(
                                    mapOf("question" to "子问题", "options" to listOf("x", "y"))
                                )
                            ),
                            "跳过"
                        )
                    ),
                    mapOf("question" to "后续问题", "options" to listOf("P", "Q"))
                )
            )
        )
        // 选 1 触发分支（子问题选 2），再接后续问题选 1
        val entries = AskUserLogic.resolveBackfill(qs, listOf("1", "2", "1"))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(entries)["result"] as Map<String, Any?>
        assertEquals(3, result["count"])
        @Suppress("UNCHECKED_CAST")
        val answers = result["answers"] as List<Map<String, Any?>>
        assertEquals(2, answers.size)
        assertEquals("深入", answers[0]["answer"])
        assertEquals(1, answers[0]["index"])
        @Suppress("UNCHECKED_CAST")
        val followups = answers[0]["followups"] as List<Map<String, Any?>>
        assertEquals(1, followups.size)
        assertEquals(2, followups[0]["index"])
        assertEquals("y", followups[0]["answer"])
        assertEquals("子问题", followups[0]["question"])
        assertEquals("P", answers[1]["answer"])
    }

    @Test
    fun nextBranch_notTriggeredSkipsBranchAnswers() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "question" to "主问题",
                "options" to listOf(
                    mapOf(
                        "label" to "深入",
                        "next" to listOf(mapOf("question" to "子问题", "options" to listOf("x", "y")))
                    ),
                    "跳过"
                )
            )
        )
        // 未触发分支：只剩一个问题结果，保持扁平结构
        val entries = AskUserLogic.resolveBackfill(qs, listOf("2"))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(entries)["result"] as Map<String, Any?>
        assertEquals(2, result["index"])
        assertEquals("跳过", result["answer"])
        assertFalse(result.containsKey("followups"))
        assertFalse(result.containsKey("answers"))
    }

    // ==================== 回填错误与默认项 ====================

    @Test
    fun backfill_emptyTextUsesDefault() {
        val qs = AskUserLogic.parseQuestions(
            mapOf("question" to "选", "options" to listOf("A", "B"), "default" to 2)
        )
        val entries = AskUserLogic.resolveBackfill(qs, listOf(""))
        @Suppress("UNCHECKED_CAST")
        val result = AskUserLogic.okResult(entries)["result"] as Map<String, Any?>
        assertEquals(2, result["index"])
        assertEquals("B", result["answer"])
    }

    @Test
    fun backfill_emptyWithoutDefaultIsInvalid() {
        val qs = AskUserLogic.parseQuestions(
            mapOf("question" to "选", "options" to listOf("A", "B"))
        )
        assertInvalid { AskUserLogic.resolveBackfill(qs, listOf("")) }
    }

    @Test
    fun backfill_nPlusOneCustomMarkerIsRejected() {
        val qs = AskUserLogic.parseQuestions(
            mapOf("question" to "选", "options" to listOf("A", "B"))
        )
        try {
            AskUserLogic.resolveBackfill(qs, listOf("3"))
            fail("选中 n+1 自定义项应报 invalid_argument")
        } catch (e: AskUserError) {
            assertEquals("invalid_argument", e.code)
            assertTrue(e.message.orEmpty().contains("自定义"))
        }
    }

    @Test
    fun backfill_insufficientAnswersReturnsNotInteractive() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "questions" to listOf(
                    mapOf("question" to "Q1", "options" to listOf("A")),
                    mapOf("question" to "Q2", "options" to listOf("B"))
                )
            )
        )
        assertCode("not_interactive") {
            AskUserLogic.resolveBackfill(qs, listOf("1"))
        }
        assertCode("not_interactive") {
            AskUserLogic.resolveBackfill(qs, emptyList())
        }
    }

    @Test
    fun cancelledErrorEnvelope() {
        val env = AskUserLogic.errorResult(AskUserLogic.CANCELLED_MESSAGE, "cancelled")
        assertEquals("error", env["status"])
        assertEquals("用户取消", env["error"])
        assertEquals("cancelled", env["code"])
        assertEquals(3, env.size)
    }

    @Test
    fun renderTree_includesQuestionsOptionsDefaultAndCustom() {
        val qs = AskUserLogic.parseQuestions(
            mapOf(
                "question" to "选",
                "options" to listOf(
                    mapOf("label" to "A", "description" to "说明"),
                    "B"
                ),
                "default" to 1
            )
        )
        val text = AskUserLogic.renderTree(qs)
        assertTrue(text.contains("❓ 选"))
        assertTrue(text.contains("1) A — 说明（默认）"))
        assertTrue(text.contains("2) B"))
        assertTrue(text.contains("3) 自定义输入…"))
    }
}
