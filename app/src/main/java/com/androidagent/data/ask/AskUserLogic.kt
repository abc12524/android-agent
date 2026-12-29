package com.androidagent.data.ask

/**
 * ask_user 纯逻辑（JVM 可单测，不依赖 Android / Room / org.json），语义对齐 shell-tool 的 core/tools/ask_user.py：
 *  - 问题树归一化/校验：单问题 question+options，或多问题 questions=[...]；
 *  - 选项支持字符串与 {label, value?, description?, next?} 对象，next 挂分支追问（最多 4 层）；
 *  - 回填答案解析：序号（1..n）、label、value；n+1 命中「自定义输入」需直接传自定义内容；
 *  - 分类/解析/entry 构建/结果信封（单问题且无分支为扁平结构，否则 count + answers）。
 */

/** ask_user 约束（与 shell-tool 一致） */
object AskUserLimits {
    const val MAX_OPTIONS = 20
    const val MAX_QUESTIONS = 12          // 同层最多问题数
    const val MAX_TOTAL_QUESTIONS = 40    // 整棵问题树（含分支）最多问题数
    const val MAX_DEPTH = 4               // 分支追问最多层数
    const val CUSTOM_LABEL = "自定义输入…"
}

/** ask_user 参数/执行错误，code 对应错误信封的 code 字段。 */
class AskUserError(
    message: String,
    val code: String = "invalid_argument"
) : Exception(message)

/** 归一化后的选项；next 为选中后追问的分支问题树。 */
data class AskOption(
    val label: String,
    val value: String? = null,
    val description: String = "",
    val next: List<AskQuestion> = emptyList()
)

/** 归一化后的问题；default 为 1-based 默认项序号。 */
data class AskQuestion(
    val question: String,
    val header: String,
    val options: List<AskOption>,
    val default: Int? = null
)

/** 分类结果：选项 / 选了「自定义输入」项（回填非法） / 自定义文本。 */
sealed class AskChoice {
    data class Option(val index: Int) : AskChoice() // 0-based
    object Custom : AskChoice()
    data class CustomText(val text: String) : AskChoice()
}

/** 解析后的回答：选项（0-based）或自定义文本。 */
sealed class AskResolved {
    data class Option(val index: Int) : AskResolved()
    data class Custom(val text: String) : AskResolved()
}

/** 结果条目（递归包含分支追问 followups）。 */
data class AskEntry(
    val index: Int,
    val answer: String,
    val custom: Boolean,
    val question: String? = null,
    val header: String? = null,
    val value: String? = null,
    val followups: List<AskEntry> = emptyList()
) {
    fun toMap(): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "index" to index,
            "answer" to answer,
            "custom" to custom
        )
        if (!question.isNullOrEmpty()) m["question"] = question
        if (!header.isNullOrEmpty()) m["header"] = header
        if (!value.isNullOrEmpty()) m["value"] = value
        if (followups.isNotEmpty()) m["followups"] = followups.map { it.toMap() }
        return m
    }
}

object AskUserLogic {

    const val CANCELLED_MESSAGE = "用户取消"
    const val CUSTOM_LABEL = AskUserLimits.CUSTOM_LABEL
    const val MAX_OPTIONS = AskUserLimits.MAX_OPTIONS
    const val MAX_QUESTIONS = AskUserLimits.MAX_QUESTIONS
    const val MAX_TOTAL_QUESTIONS = AskUserLimits.MAX_TOTAL_QUESTIONS
    const val MAX_DEPTH = AskUserLimits.MAX_DEPTH

    // ==================== 参数解析 ====================

    /** 解析参数为问题树：questions 优先，其次兼容单个 question + options。 */
    fun parseQuestions(args: Map<String, Any?>): List<AskQuestion> {
        val raw = args["questions"]
        val total = intArrayOf(0)
        if (raw != null) {
            return normQuestions(raw, "questions", 1, total, requireText = true)
        }
        if (args["options"] == null) {
            throw AskUserError("缺少 options：单个问题用 question + options，多个问题用 questions")
        }
        val single = mapOf<String, Any?>(
            "question" to args["question"],
            "options" to args["options"],
            "default" to args["default"]
        )
        // 旧用法里 question 可选，只有 options 也能弹选择
        return normQuestions(listOf(single), "question", 1, total, requireText = false)
    }

    /** 解析回填答案：answers 数组优先，其次兼容单个 answer。 */
    fun parseAnswers(args: Map<String, Any?>): List<String> {
        val answers = ArrayList<String>()
        val raw = args["answers"]
        if (raw != null) {
            if (raw !is List<*>) {
                throw AskUserError("answers 必须是数组（按实际提问顺序排列）")
            }
            for (value in raw) {
                // 空字符串表示「用 default（等价回车）」，保留位置不影响后续答案对齐
                answers.add(if (value == null) "" else stringOf(value).trim())
            }
        }
        if (answers.isEmpty()) {
            val single = args["answer"]
            if (single != null) {
                val text = stringOf(single).trim()
                if (text.isEmpty()) throw AskUserError("answer 不能为空")
                answers.add(text)
            }
        }
        return answers
    }

    /** 归一化问题数组；total 累计整棵树的提问数。 */
    fun normQuestions(
        raw: Any?,
        where: String,
        depth: Int,
        total: IntArray,
        requireText: Boolean = true
    ): List<AskQuestion> {
        if (raw !is List<*> || raw.isEmpty()) {
            throw AskUserError("$where 必须是非空问题数组")
        }
        if (raw.size > MAX_QUESTIONS) {
            throw AskUserError("$where 最多 $MAX_QUESTIONS 个问题（收到 ${raw.size} 个）")
        }
        val questions = ArrayList<AskQuestion>()
        for ((i, item) in raw.withIndex()) {
            val qWhere = "$where[${i + 1}]"
            if (item !is Map<*, *>) {
                throw AskUserError("$qWhere 必须是对象，形如 {question, options}")
            }
            val text = firstNonBlank(mapGet(item, "question"), mapGet(item, "prompt")).trim()
            val header = firstNonBlank(mapGet(item, "header"), mapGet(item, "title")).trim()
            if (requireText && text.isEmpty() && header.isEmpty()) {
                throw AskUserError("$qWhere 缺少 question")
            }
            val options = normOptions(mapGet(item, "options"), qWhere, depth, total)
            total[0] += 1
            if (total[0] > MAX_TOTAL_QUESTIONS) {
                throw AskUserError("问题总数超过上限 $MAX_TOTAL_QUESTIONS 个（含分支）")
            }
            questions.add(
                AskQuestion(
                    question = text,
                    header = header,
                    options = options,
                    default = normDefault(mapGet(item, "default"), options.size, qWhere)
                )
            )
        }
        return questions
    }

    /** 归一化选项数组为 [{label, value, description, next}]。 */
    private fun normOptions(
        raw: Any?,
        where: String,
        depth: Int,
        total: IntArray
    ): List<AskOption> {
        if (raw !is List<*> || raw.isEmpty()) {
            throw AskUserError("$where.options 必须是非空数组")
        }
        if (raw.size > MAX_OPTIONS) {
            throw AskUserError("$where.options 最多 $MAX_OPTIONS 项（收到 ${raw.size} 项）")
        }
        val items = ArrayList<AskOption>()
        for ((i, item) in raw.withIndex()) {
            val idx = i + 1
            val itemWhere = "$where.options[$idx]"
            val label: String
            val value: String?
            val desc: String
            var branchRaw: Any? = null
            when (item) {
                is String -> {
                    label = item.trim()
                    value = null
                    desc = ""
                }
                is Map<*, *> -> {
                    val labelRaw = firstNonBlank(
                        mapGet(item, "label"),
                        mapGet(item, "name"),
                        mapGet(item, "value")
                    )
                    label = stringOf(labelRaw).trim()
                    value = mapGet(item, "value")?.let { stringOf(it) }
                    val descRaw = firstNonBlank(mapGet(item, "description"), mapGet(item, "desc"))
                    desc = stringOf(descRaw).trim()
                    branchRaw = mapGet(item, "next") ?: mapGet(item, "followups")
                }
                else -> throw AskUserError("第 $idx 项既不是字符串也不是对象")
            }
            if (label.isEmpty()) throw AskUserError("第 $idx 项缺少 label")

            var branch: List<AskQuestion> = emptyList()
            if (branchRaw != null) {
                val branchList: List<*> = when (branchRaw) {
                    is Map<*, *> -> listOf(branchRaw)
                    is List<*> -> branchRaw
                    else -> throw AskUserError("$itemWhere.next 必须是非空问题数组")
                }
                if (branchList.isEmpty()) {
                    throw AskUserError("$itemWhere.next 必须是非空问题数组")
                }
                if (depth >= MAX_DEPTH) {
                    throw AskUserError("分支追问最多 $MAX_DEPTH 层（$itemWhere.next 超限）")
                }
                branch = normQuestions(branchList, "$itemWhere.next", depth + 1, total, requireText = false)
            }
            items.add(AskOption(label = label, value = value, description = desc, next = branch))
        }
        return items
    }

    /** default 归一化为 1-based 序号；非法输入抛 invalid_argument。 */
    fun normDefault(raw: Any?, count: Int, where: String): Int? {
        if (raw == null) return null
        if (raw is String && raw.trim().isEmpty()) return null
        val index: Int = when (raw) {
            is Int -> raw
            is Long -> raw.toInt()
            is Number -> {
                val d = raw.toDouble()
                if (!d.isFinite() || d != Math.floor(d)) {
                    throw AskUserError("$where.default 必须是序号（1-$count），收到: $raw")
                }
                d.toInt()
            }
            is String -> raw.trim().toIntOrNull()
                ?: throw AskUserError("$where.default 必须是序号（1-$count），收到: '$raw'")
            else -> throw AskUserError("$where.default 必须是序号（1-$count），收到: $raw")
        }
        if (index < 1 || index > count) {
            throw AskUserError("$where.default 超出范围（1-$count）: $index")
        }
        return index
    }

    // ==================== 回填解析 ====================

    /** 解析输入：选项（0-based）/ 自定义项（n+1）/ 自定义文本 / null（空输入且无默认）。 */
    fun classify(text: String, options: List<AskOption>, defaultIndex: Int?): AskChoice? {
        val n = options.size
        if (text.isEmpty()) {
            return if (defaultIndex != null) AskChoice.Option(defaultIndex - 1) else null
        }
        if (text.all { it in '0'..'9' }) {
            val k = text.toIntOrNull()
            if (k != null) {
                if (k in 1..n) return AskChoice.Option(k - 1)
                if (k == n + 1) return AskChoice.Custom
            }
        }
        for ((i, item) in options.withIndex()) {
            if (text == item.label) return AskChoice.Option(i)
        }
        for ((i, item) in options.withIndex()) {
            if (item.value != null && text == item.value) return AskChoice.Option(i)
        }
        return AskChoice.CustomText(text)
    }

    /** 把回填文本解析成选项（0-based）或自定义文本；不匹配/命中自定义项抛 invalid_argument。 */
    fun resolve(text: String, question: AskQuestion): AskResolved {
        val target = classify(text, question.options, question.default)
        val where = question.question.ifEmpty { question.header }.ifEmpty { "该问题" }
        val n = question.options.size
        if (target == null) {
            throw AskUserError("答案 '$text' 不匹配问题「$where」的序号（1-${n + 1}）或选项原文")
        }
        return when (target) {
            is AskChoice.Custom -> throw AskUserError(
                "答案 '$text' 命中了「$where」的「$CUSTOM_LABEL」项，请直接传自定义内容"
            )
            is AskChoice.CustomText -> AskResolved.Custom(target.text)
            is AskChoice.Option -> AskResolved.Option(target.index)
        }
    }

    // ==================== 结果组装 ====================

    /** 构建单条结果 entry（分支追问递归放 followups）。 */
    fun buildEntry(
        question: AskQuestion,
        resolved: AskResolved,
        followups: List<AskEntry> = emptyList()
    ): AskEntry {
        val q = question.question.ifEmpty { null }
        val h = question.header.ifEmpty { null }
        return when (resolved) {
            is AskResolved.Option -> {
                val item = question.options[resolved.index]
                AskEntry(
                    index = resolved.index + 1,
                    answer = item.label,
                    custom = false,
                    question = q,
                    header = h,
                    value = item.value?.takeIf { it != item.label },
                    followups = followups
                )
            }
            is AskResolved.Custom -> AskEntry(
                index = question.options.size + 1,
                answer = resolved.text,
                custom = true,
                question = q,
                header = h,
                value = null,
                followups = followups
            )
        }
    }

    /** 统计总提问数（含分支追问）。 */
    fun countEntries(entries: List<AskEntry>): Int =
        entries.sumOf { 1 + countEntries(it.followups) }

    /** 组装 result 体：单问题且无触发分支 → 扁平结构；否则 count + answers。 */
    fun resultOf(entries: List<AskEntry>): Map<String, Any?> {
        if (entries.size == 1 && entries[0].followups.isEmpty()) {
            val e = entries[0]
            val m = linkedMapOf<String, Any?>(
                "index" to e.index,
                "answer" to e.answer,
                "custom" to e.custom
            )
            if (!e.question.isNullOrEmpty()) m["question"] = e.question
            if (!e.value.isNullOrEmpty()) m["value"] = e.value
            return m
        }
        return linkedMapOf<String, Any?>(
            "count" to countEntries(entries),
            "answers" to entries.map { it.toMap() }
        )
    }

    fun okResult(entries: List<AskEntry>): Map<String, Any?> =
        linkedMapOf("status" to "ok", "result" to resultOf(entries))

    fun errorResult(message: String, code: String): Map<String, Any?> =
        linkedMapOf("status" to "error", "error" to message, "code" to code)

    // ==================== 回填整树解析 ====================

    /**
     * 按问题树顺序解析回填答案（answers 按实际提问顺序；分支未触发时跳过对应答案）。
     * 答案不足抛 not_interactive；空字符串表示用 default；其他非法抛 invalid_argument。
     */
    fun resolveBackfill(questions: List<AskQuestion>, answers: List<String>): List<AskEntry> {
        val queue = ArrayDeque<String>()
        queue.addAll(answers)
        return runBackfill(questions, queue)
    }

    private fun runBackfill(questions: List<AskQuestion>, queue: ArrayDeque<String>): List<AskEntry> {
        val entries = ArrayList<AskEntry>()
        for ((pos, question) in questions.withIndex()) {
            if (queue.isEmpty()) {
                throw AskUserError(
                    "answers 不够用（回填模式下不会再去读终端）：请把剩余问题发给用户，" +
                        "拿到回复后带 answers 再调用\n\n还需要回答：\n" +
                        renderTree(questions.subList(pos, questions.size)),
                    "not_interactive"
                )
            }
            val text = queue.removeFirst()
            val resolved = resolve(text, question)
            val followups = if (resolved is AskResolved.Option) {
                val branch = question.options[resolved.index].next
                if (branch.isNotEmpty()) runBackfill(branch, queue) else emptyList()
            } else {
                emptyList()
            }
            entries.add(buildEntry(question, resolved, followups))
        }
        return entries
    }

    /** 把问题树摊成可读文本（答案不足时的提示 / 调试）。 */
    fun renderTree(questions: List<AskQuestion>, indent: Int = 0): String {
        val pad = "  ".repeat(indent)
        val lines = ArrayList<String>()
        for (q in questions) {
            var title = q.question.ifEmpty { q.header }.ifEmpty { "请选择" }
            if (q.header.isNotEmpty() && q.question.isNotEmpty()) {
                title = "${q.header}：$title"
            }
            lines.add("$pad❓ $title")
            val count = q.options.size
            q.options.forEachIndexed { i, opt ->
                val desc = if (opt.description.isNotEmpty()) " — ${opt.description}" else ""
                val mark = if (q.default == i + 1) "（默认）" else ""
                lines.add("$pad  ${i + 1}) ${opt.label}$desc$mark")
                if (opt.next.isNotEmpty()) {
                    lines.add("$pad     ↳ 选「${opt.label}」后追问：")
                    lines.add(renderTree(opt.next, indent + 2))
                }
            }
            lines.add("$pad  ${count + 1}) $CUSTOM_LABEL")
        }
        return lines.joinToString("\n")
    }

    // ==================== 内部工具 ====================

    private fun mapGet(m: Map<*, *>, key: String): Any? {
        for ((k, v) in m) {
            if (k == key) return v
        }
        return null
    }

    /** Python 风格 str()：null 为空串；Gson 反序列化出的整数值 Double（如 1.0）输出为 "1"。 */
    fun stringOf(raw: Any?): String = when (raw) {
        null -> ""
        is String -> raw
        is Number -> {
            val d = raw.toDouble()
            if (d.isFinite() && d == Math.floor(d) && Math.abs(d) < 9.0e15) {
                d.toLong().toString()
            } else {
                raw.toString()
            }
        }
        else -> raw.toString()
    }

    private fun isBlank(raw: Any?): Boolean = stringOf(raw).trim().isEmpty()

    /** 依次取第一个非空（truthy）值；兼容 question/prompt、label/name/value 等别名。 */
    private fun firstNonBlank(vararg values: Any?): String {
        for (v in values) {
            if (!isBlank(v)) return stringOf(v)
        }
        return ""
    }
}
