package com.androidagent.ui.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidagent.data.AppPreferences
import com.androidagent.data.Billing
import com.androidagent.data.ask.AskUserBridge
import com.androidagent.data.db.AppDatabase
import com.androidagent.data.api.DeepSeekClient
import com.androidagent.data.model.ChatSession
import com.androidagent.data.model.Message
import com.androidagent.data.model.TodoItem
import com.androidagent.engine.ChatEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 流式发布节拍间隔（毫秒）：累积 delta 后按此节奏刷新界面快照 */
private const val STREAM_PUBLISH_MS = 40L

/**
 * 打字机平滑：每个节拍从缓冲里多露出的字符数（自适应追赶）。
 * 落后很少时逐字推出（40ms 韩 3 字 ≈ 75 字/秒），落后很多时按比例加速，不会越拖越远。
 */
private fun nextShown(shown: Int, target: Int): Int {
    val lag = target - shown
    if (lag <= 0) return target
    val step = when {
        lag > 400 -> lag / 4
        lag > 60 -> 16
        else -> 3
    }
    return shown + step.coerceAtLeast(1)
}

data class ChatUiState(
    val messages: List<Message> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val streamingContent: String = "",
    val streamingReasoning: String = "",
    val sessionTitle: String = "新对话",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cacheHitTokens: Int = 0,
    val cacheMissTokens: Int = 0,
    val todayPromptTokens: Int = 0,
    val todayCompletionTokens: Int = 0,
    val todayCacheHit: Int = 0,
    val todayCacheMiss: Int = 0,
    // 会话累计费用（元）：输入缓存命中 / 未命中 / 输出
    val costHit: Double = 0.0,
    val costMiss: Double = 0.0,
    val costOut: Double = 0.0,
    val modelFamily: String = "flash",
    /** 完整模型名（如 deepseek-v4-flash），用于状态栏与用量卡展示 */
    val modelName: String = "",
    val lastUsage: DeepSeekClient.Usage? = null,
    /** 上下文用量：最近一次 API 响应的 prompt+completion tokens */
    val contextUsed: Int = 0,
    /** 上下文窗口上限（contextWindowTokens） */
    val contextLimit: Int = 0,
    val allSessions: List<ChatSession> = emptyList(),
    val balance: String = "",
    val showInjected: Boolean = false,
    // 新版聊天界面（思考流）及展示开关
    val newUi: Boolean = true,
    val showReasoning: Boolean = true,
    val showToolCalls: Boolean = true,
    val showToolEdit: Boolean = true,
    /** 当前会话中未完成的待办（pending / in_progress），用于底部待办面板 */
    val todoItems: List<TodoItem> = emptyList(),
    /** 当前会话 ID，用于状态行会话号显示 */
    val sessionId: String = ""
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = ChatEngine(application)
    private val db = AppDatabase.getInstance(application)

    var uiState by mutableStateOf(ChatUiState())
        private set

    private var currentSessionId: String = ""
    private var loadJob: Job? = null
    private var isSessionReady = false
    private var balanceFetchInFlight = false

    init {
        // 收集所有会话列表，同时更新当前会话标题
        viewModelScope.launch {
            db.sessionDao().getAllSessions().collect { sessions ->
                uiState = uiState.copy(allSessions = sessions)
                val current = sessions.find { it.id == currentSessionId }
                if (current != null) {
                    uiState = uiState.copy(sessionTitle = current.title)
                }
            }
        }

        // 设置页开关：在历史会话中展示注入消息
        viewModelScope.launch {
            AppPreferences.showInjectedFlow.collect { show ->
                uiState = uiState.copy(showInjected = show)
            }
        }

        // 设置页开关：新旧聊天界面与思考流展示项
        viewModelScope.launch {
            AppPreferences.chatUiStreamFlow.collect { on ->
                uiState = uiState.copy(newUi = on)
            }
        }
        viewModelScope.launch {
            AppPreferences.showReasoningFlow.collect { on ->
                uiState = uiState.copy(showReasoning = on)
            }
        }
        viewModelScope.launch {
            AppPreferences.showToolCallsFlow.collect { on ->
                uiState = uiState.copy(showToolCalls = on)
            }
        }
        viewModelScope.launch {
            AppPreferences.showToolEditFlow.collect { on ->
                uiState = uiState.copy(showToolEdit = on)
            }
        }
    }

    fun initSession(sessionId: String) {
        currentSessionId = sessionId
        isSessionReady = false
        if (sessionId == "new") {
            viewModelScope.launch {
                currentSessionId = engine.createSession()
                isSessionReady = true
                loadMessages()
            }
        } else {
            isSessionReady = true
            loadMessages()
        }
    }

    /** 切换到指定会话 */
    fun switchToSession(sessionId: String) {
        if (sessionId == currentSessionId || uiState.isLoading) return
        // 切换会话时如有挂起的 ask_user 提问请求，按取消处理，避免工具栏永久挂起
        AskUserBridge.cancelIfOtherSession(sessionId)
        currentSessionId = sessionId
        isSessionReady = true
        uiState = uiState.copy(messages = emptyList(), todoItems = emptyList(), error = null, sessionId = sessionId)
        loadMessages()
    }

    /** 创建新对话 */
    fun startNewSession() {
        if (uiState.isLoading) return
        AskUserBridge.cancel()
        viewModelScope.launch {
            val newId = engine.createSession()
            currentSessionId = newId
            isSessionReady = true
            uiState = uiState.copy(messages = emptyList(), todoItems = emptyList(), sessionId = newId)
            loadMessages()
        }
    }

    /** 刷新当前会话未完成待办（pending / in_progress）：加载消息与工具执行后调用 */
    private suspend fun refreshTodos(sid: String) {
        if (sid.isBlank()) return
        val items = try {
            db.todoDao().getItemsBySession(sid)
                .filter { it.status == "pending" || it.status == "in_progress" }
        } catch (_: Exception) {
            emptyList()
        }
        if (currentSessionId == sid) {
            uiState = uiState.copy(todoItems = items)
        }
    }

    private fun loadMessages() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            db.messageDao().getMessagesBySession(currentSessionId).collect { messages ->
                val session = db.sessionDao().getSession(currentSessionId)

                // 计算 UTC+8 今日凌晨时间戳
                val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                cal.set(java.util.Calendar.MINUTE, 0)
                cal.set(java.util.Calendar.SECOND, 0)
                cal.set(java.util.Calendar.MILLISECOND, 0)
                val todayStart = cal.timeInMillis

                val todayPrompt = db.messageDao().getAllPromptTokensSince(todayStart)
                val todayCompletion = db.messageDao().getAllCompletionTokensSince(todayStart)
                val todayHit = db.messageDao().getAllCacheHitSince(todayStart)
                val todayMiss = db.messageDao().getAllCacheMissSince(todayStart)

                // 会话累计费用：按每条 assistant 消息的时间分别判定峰谷价后累加
                val family = AppPreferences.deepSeekModel
                var costHit = 0.0
                var costMiss = 0.0
                var costOut = 0.0
                messages.forEach { m ->
                    if (m.role == "assistant" && (m.promptTokens > 0 || m.completionTokens > 0)) {
                        val c = Billing.computeCost(
                            cacheHit = m.promptCacheHitTokens,
                            cacheMiss = m.promptCacheMissTokens,
                            output = m.completionTokens,
                            model = family,
                            whenMs = m.timestamp,
                        )
                        costHit += c.hit
                        costMiss += c.miss
                        costOut += c.out
                    }
                }

                uiState = uiState.copy(
                    messages = messages,
                    sessionTitle = session?.title ?: "新对话",
                    promptTokens = session?.totalPromptTokens ?: 0,
                    completionTokens = session?.totalCompletionTokens ?: 0,
                    // 会话累计与消息累加取大值：避免旧会话累计字段缺失时整块显示 0
                    cacheHitTokens = maxOf(
                        session?.totalCacheHitTokens ?: 0,
                        messages.sumOf { it.promptCacheHitTokens },
                    ),
                    cacheMissTokens = maxOf(
                        session?.totalCacheMissTokens ?: 0,
                        messages.sumOf { it.promptCacheMissTokens },
                    ),
                    todayPromptTokens = todayPrompt,
                    todayCompletionTokens = todayCompletion,
                    todayCacheHit = todayHit,
                    todayCacheMiss = todayMiss,
                    costHit = costHit,
                    costMiss = costMiss,
                    costOut = costOut,
                    modelFamily = Billing.modelFamily(family),
                    modelName = family,
                    balance = session?.balance ?: "",
                    lastUsage = messages.lastOrNull { it.role == "assistant" && it.promptTokens > 0 }?.let {
                        DeepSeekClient.Usage(
                            promptTokens = it.promptTokens,
                            completionTokens = it.completionTokens,
                            totalTokens = it.promptTokens + it.completionTokens,
                            promptCacheHitTokens = it.promptCacheHitTokens,
                            promptCacheMissTokens = it.promptCacheMissTokens
                        )
                    },
                    contextUsed = messages.lastOrNull {
                        it.role == "assistant" && (it.promptTokens > 0 || it.completionTokens > 0)
                    }?.let { it.promptTokens + it.completionTokens } ?: 0,
                    contextLimit = AppPreferences.contextWindowTokens,
                    sessionId = currentSessionId
                )
                // 待办面板数据：随消息刷新一并查询（切换会话进入 loadMessages 后会更新）
                refreshTodos(currentSessionId)
                // 会话尚未记录余额时，异步获取一次并写入该会话
                if ((session?.balance).isNullOrBlank() && !uiState.isLoading) {
                    refreshBalance()
                }
            }
        }
    }

    fun sendMessage(text: String, imageFilePath: String? = null) {
        if ((text.isBlank() && imageFilePath.isNullOrBlank()) || uiState.isLoading) return
        uiState = uiState.copy(
            isLoading = true, error = null,
            streamingContent = "", streamingReasoning = ""
        )
        viewModelScope.launch {
            // 流式缓冲：onDelta 在 IO 线程追加，主线程协程按 STREAM_PUBLISH_MS 轮询发布快照。
            // 逐个 delta 直接写 uiState 会每个 token 触发一次整页重组（掉帧，观感是一大段一大段跳）。
            val lock = Any()
            val contentBuf = StringBuilder()
            val reasoningBuf = StringBuilder()
            // 已露出的字符数：每个节拍只向前推一点，形成打字机观感（而不是整块蹦出）
            var shownContent = 0
            var shownReasoning = 0
            fun publishStream() {
                val (content, reasoning) = synchronized(lock) {
                    shownContent = nextShown(
                        shownContent.coerceAtMost(contentBuf.length), contentBuf.length
                    )
                    shownReasoning = nextShown(
                        shownReasoning.coerceAtMost(reasoningBuf.length), reasoningBuf.length
                    )
                    contentBuf.substring(0, shownContent) to reasoningBuf.substring(0, shownReasoning)
                }
                if (content != uiState.streamingContent || reasoning != uiState.streamingReasoning) {
                    uiState = uiState.copy(streamingContent = content, streamingReasoning = reasoning)
                }
            }
            val publishJob = launch {
                while (isActive) {
                    delay(STREAM_PUBLISH_MS)
                    publishStream()
                }
            }
            try {
                val result = engine.sendMessageStream(
                    currentSessionId, text, imageFilePath,
                    onDelta = { delta -> synchronized(lock) { contentBuf.append(delta) } },
                    onReasoningDelta = { delta -> synchronized(lock) { reasoningBuf.append(delta) } },
                    onRoundStart = {
                        // 新一轮开始：上一轮正文已落库并由 Room Flow 渲成消息，清空流式缓冲避免多轮文字串接
                        // （清空后的快照由 40ms 轮询在主线线程发布）
                        synchronized(lock) {
                            contentBuf.setLength(0)
                            reasoningBuf.setLength(0)
                        }
                    },
                    onRoundCommitted = {
                        // 本轮回复（含工具调用）已落库：清空流式缓冲，避免工具执行期间
                        // 同段文字既在思考流卡片里又在流式块里重复出现
                        synchronized(lock) {
                            contentBuf.setLength(0)
                            reasoningBuf.setLength(0)
                        }
                    },
                )
                publishJob.cancel()
                result.fold(
                    onSuccess = { chatResult ->
                        uiState = uiState.copy(
                            isLoading = false,
                            error = null,
                            streamingContent = "",
                            streamingReasoning = "",
                            lastUsage = chatResult.usage,
                            contextUsed = if (chatResult.contextUsed > 0) {
                                chatResult.contextUsed
                            } else {
                                chatResult.usage?.let { it.promptTokens + it.completionTokens }
                                    ?: uiState.contextUsed
                            },
                            contextLimit = if (chatResult.contextLimit > 0) {
                                chatResult.contextLimit
                            } else {
                                AppPreferences.contextWindowTokens
                            }
                        )
                        // 工具执行可能改动 work_state todo，完成后同步刷新待办面板
                        refreshTodos(currentSessionId)
                        refreshBalance()
                    },
                    onFailure = { e ->
                        uiState = uiState.copy(
                            isLoading = false,
                            error = e.message ?: "未知错误",
                            streamingContent = "",
                            streamingReasoning = ""
                        )
                    }
                )
            } catch (e: Throwable) {
                publishJob.cancel()
                uiState = uiState.copy(
                    isLoading = false,
                    error = "发送失败: ${e.message}",
                    streamingContent = "",
                    streamingReasoning = ""
                )
            }
        }
    }

    fun clearError() {
        uiState = uiState.copy(error = null)
    }

    fun getSessionId(): String = currentSessionId

    /** 刷新 DeepSeek 余额，并写入当前会话固定保存 */
    fun refreshBalance() {
        val sid = currentSessionId
        if (sid.isBlank() || balanceFetchInFlight) return
        balanceFetchInFlight = true
        viewModelScope.launch {
            try {
                val balance = engine.checkBalance().getOrNull() ?: return@launch
                if (currentSessionId != sid) return@launch
                db.sessionDao().updateBalance(sid, balance)
                uiState = uiState.copy(balance = balance)
            } finally {
                balanceFetchInFlight = false
            }
        }
    }
}
