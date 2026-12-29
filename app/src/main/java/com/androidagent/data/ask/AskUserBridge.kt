package com.androidagent.data.ask

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 提问题弹窗使用的单个选项（只保留 UI 需要的字段）。 */
data class AskPromptOption(
    val label: String,
    val value: String? = null,
    val description: String = ""
)

/**
 * 当前待回答的问题（会话 ID、可选 header、问题正文、选项、1-based 默认项序号、是否支持自定义输入）。
 * allowCustom 默认为 true（对应 shell-tool 末尾的「自定义输入…」项）。
 */
data class AskPrompt(
    val sessionId: String,
    val header: String,
    val question: String,
    val options: List<AskPromptOption>,
    val defaultIndex: Int? = null,
    val allowCustom: Boolean = true
) {
    /** 正文展示标题：question 优先，其次 header，最后兜底「请选择」。 */
    val title: String get() = question.ifEmpty { header }.ifEmpty { "请选择" }
}

/** UI 侧返回的回答：选项序号（1-based）/ 自定义文本 / 取消。 */
sealed class AskAnswer {
    data class Option(val index: Int) : AskAnswer()
    data class Custom(val text: String) : AskAnswer()
    object Cancelled : AskAnswer()
}

/**
 * 工具层与 UI 层之间的交互桥：ask_user 工具在后台线程挂起等待，UI 观察 [prompt] 弹出提问框，
 * 用户点选 / 自定义输入 / 取消后调用 [answer] / [answerCustom] / [cancel] 恢复等待方并清空状态。
 */
object AskUserBridge {

    private val lock = Any()
    private val _prompt = MutableStateFlow<AskPrompt?>(null)
    val prompt: StateFlow<AskPrompt?> = _prompt.asStateFlow()
    private var pending: CompletableDeferred<AskAnswer>? = null

    /**
     * 挂起等待用户回答。同一时刻只允许一个待回答问题：
     * 若已有挂起请求，先按取消恢复旧的，避免等待方永久挂起。
     */
    suspend fun ask(prompt: AskPrompt): AskAnswer {
        cancel()
        val deferred = CompletableDeferred<AskAnswer>()
        synchronized(lock) {
            pending = deferred
            _prompt.value = prompt
        }
        return try {
            deferred.await()
        } finally {
            synchronized(lock) {
                if (pending === deferred) {
                    pending = null
                    _prompt.value = null
                }
            }
        }
    }

    /** UI：用户选中第 index 项（1-based，对应选项数组下标 +1）。 */
    fun answer(index: Int) {
        resolve(AskAnswer.Option(index))
    }

    /** UI：用户提交自定义输入（空白视为取消）。 */
    fun answerCustom(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            resolve(AskAnswer.Cancelled)
        } else {
            resolve(AskAnswer.Custom(trimmed))
        }
    }

    /** UI / 会话切换：取消当前挂起请求。 */
    fun cancel() {
        resolve(AskAnswer.Cancelled)
    }

    /** 是否有待回答问题。 */
    fun hasPending(): Boolean = synchronized(lock) { pending != null }

    /** 切换会话时调用：若挂起请求不属于新会话则按取消处理。 */
    fun cancelIfOtherSession(sessionId: String) {
        val current = _prompt.value ?: return
        if (current.sessionId != sessionId) cancel()
    }

    private fun resolve(answer: AskAnswer) {
        val deferred = synchronized(lock) {
            val d = pending ?: return
            pending = null
            _prompt.value = null
            d
        }
        deferred.complete(answer)
    }
}
