package com.androidagent.data.tools

import com.androidagent.data.ask.AskAnswer
import com.androidagent.data.ask.AskEntry
import com.androidagent.data.ask.AskPrompt
import com.androidagent.data.ask.AskPromptOption
import com.androidagent.data.ask.AskQuestion
import com.androidagent.data.ask.AskResolved
import com.androidagent.data.ask.AskUserBridge
import com.androidagent.data.ask.AskUserError
import com.androidagent.data.ask.AskUserLogic
import com.google.gson.Gson

/**
 * 原生工具 ask_user：向用户提问并返回选择（静态 schema，原生参数而非 {action, params}）。
 *  - 单问题：question + options（可选 default）；
 *  - 多问题：questions=[{question, header?, options, default?}]，按顺序提问；
 *  - 分支追问：选项对象可带 next，该选项被选中后先问完分支再继续；
 *  - 回填模式：传 answers / answer 时不弹 UI，直接按问题树顺序解析；
 *  - 交互模式：无回填答案时通过 [AskUserBridge] 依次向 UI 提问，取消返回 cancelled 错误信封。
 */
class AskUserTool(private val registry: ToolRegistry) : Tool {

    private val gson: Gson = Gson()

    override val name: String = "ask_user"

    override val description: String =
        "向用户提问并返回选择。单问题用 question+options，多问题用 questions；选项 next 可挂分支追问；answers/answer 直接回填不弹 UI。"

    private val optionArraySchema: Map<String, Any> = mapOf(
        "type" to "array",
        "description" to "选项数组（1~20 项）；字符串或 {label, value?, description?, next?}",
        "items" to mapOf(
            "anyOf" to listOf(
                mapOf("type" to "string"),
                mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "label" to mapOf(
                            "type" to "string",
                            "description" to "显示文本"
                        ),
                        "value" to mapOf(
                            "type" to "string",
                            "description" to "返回值"
                        ),
                        "description" to mapOf(
                            "type" to "string",
                            "description" to "说明"
                        ),
                        "next" to mapOf(
                            "type" to "array",
                            "description" to "选中后追问（最多 4 层）",
                            "items" to mapOf("type" to "object")
                        )
                    ),
                    "required" to listOf("label")
                )
            )
        )
    )

    override val parameters: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "questions" to mapOf(
                "type" to "array",
                "description" to "问题数组（1~12 项，按顺序提问），与 question/options 二选一",
                "items" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "question" to mapOf(
                            "type" to "string",
                            "description" to "问题文本"
                        ),
                        "header" to mapOf(
                            "type" to "string",
                            "description" to "可选短标签"
                        ),
                        "options" to optionArraySchema,
                        "default" to mapOf(
                            "type" to "integer",
                            "description" to "默认项序号"
                        )
                    ),
                    "required" to listOf("options")
                )
            ),
            "question" to mapOf(
                "type" to "string",
                "description" to "问题文本"
            ),
            "options" to optionArraySchema,
            "default" to mapOf(
                "type" to "integer",
                "description" to "默认项序号"
            ),
            "answers" to mapOf(
                "type" to "array",
                "description" to "按提问顺序的直接答案（序号/选项原文/自定义文本）",
                "items" to mapOf("type" to "string")
            ),
            "answer" to mapOf(
                "type" to "string",
                "description" to "单问题直接答案（序号/选项原文/自定义文本）"
            )
        ),
        "required" to emptyList<String>()
    )

    override suspend fun execute(args: Map<String, Any>): String {
        val questions: List<AskQuestion>
        val answers: List<String>
        try {
            questions = AskUserLogic.parseQuestions(args)
            answers = AskUserLogic.parseAnswers(args)
        } catch (e: AskUserError) {
            return err(e.message ?: "参数错误", e.code)
        }

        // 回填模式：不弹 UI，按问题树顺序解析（答案不足 → not_interactive）
        if (answers.isNotEmpty()) {
            return try {
                ok(AskUserLogic.resolveBackfill(questions, answers))
            } catch (e: AskUserError) {
                err(e.message ?: e.code, e.code)
            }
        }

        // 交互模式：经由桥牌依次向 UI 提问；取消 / 异常都返回 cancelled 错误信封
        val sessionId = registry.currentSessionId
        return try {
            ok(runInteractive(questions, sessionId))
        } catch (e: AskUserError) {
            err(e.message ?: e.code, e.code)
        } catch (_: Exception) {
            err(AskUserLogic.CANCELLED_MESSAGE, "cancelled")
        }
    }

    /** 依次向 UI 提问；选中带 next 的选项后先递归问完分支，再继续后面的问题。 */
    private suspend fun runInteractive(
        questions: List<AskQuestion>,
        sessionId: String
    ): List<AskEntry> {
        val entries = ArrayList<AskEntry>()
        for (question in questions) {
            val prompt = AskPrompt(
                sessionId = sessionId,
                header = question.header,
                question = question.question,
                options = question.options.map {
                    AskPromptOption(label = it.label, value = it.value, description = it.description)
                },
                defaultIndex = question.default,
                allowCustom = true
            )
            val resolved: AskResolved = when (val reply = AskUserBridge.ask(prompt)) {
                is AskAnswer.Cancelled -> throw AskUserError(AskUserLogic.CANCELLED_MESSAGE, "cancelled")
                is AskAnswer.Custom -> {
                    val text = reply.text.trim()
                    if (text.isEmpty()) throw AskUserError(AskUserLogic.CANCELLED_MESSAGE, "cancelled")
                    AskResolved.Custom(text)
                }
                is AskAnswer.Option -> {
                    val idx = reply.index - 1
                    if (idx !in question.options.indices) {
                        throw AskUserError(AskUserLogic.CANCELLED_MESSAGE, "cancelled")
                    }
                    AskResolved.Option(idx)
                }
            }
            val followups = if (resolved is AskResolved.Option) {
                val branch = question.options[resolved.index].next
                if (branch.isNotEmpty()) runInteractive(branch, sessionId) else emptyList()
            } else {
                emptyList()
            }
            entries.add(AskUserLogic.buildEntry(question, resolved, followups))
        }
        return entries
    }

    private fun ok(entries: List<AskEntry>): String =
        gson.toJson(AskUserLogic.okResult(entries))

    private fun err(msg: String, code: String): String =
        gson.toJson(AskUserLogic.errorResult(msg, code))
}
