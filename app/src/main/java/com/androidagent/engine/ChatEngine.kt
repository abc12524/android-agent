package com.androidagent.engine

import android.content.Context
import android.util.Log
import com.androidagent.data.AppPreferences
import com.androidagent.data.agent.AgentMd
import com.androidagent.data.api.DeepSeekClient
import com.androidagent.data.api.DeepSeekClient.StreamEvent
import com.androidagent.data.db.AppDatabase
import com.androidagent.data.model.ChatSession
import com.androidagent.data.model.Message
import com.androidagent.data.model.SummaryVersion
import com.androidagent.data.memory.Recall
import com.androidagent.data.memory.RecallEngine
import com.androidagent.data.todo.SummaryOps
import com.androidagent.data.todo.TodoBlock
import com.androidagent.data.tools.ToolRegistry
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*

/**
 * 对话引擎 — 管理多轮对话 + Function Calling 工具调用
 */
class ChatEngine(private val context: Context) {

    companion object {
        /** 固定的系统提示词（不再提供设置项，每次请求统一置顶） */
        const val SYSTEM_PROMPT =
            "你是运行在android-agent应用上的AI助手，可读写应用空间为:/data/user/0/com.androidagent/files/，使用中文回答用户问题。" +
                "需要用户做选择或补充信息时调用 ask_user（不要只在正文里提问）；todo 与摘要用 work_state 维护；上下文过长时调用 compress_context。"
        /** 思考熔断提示：落库为 inject_user 重放，保证跨轮历史一致（不破坏前缀缓存）。 */
        const val THINKING_BREAKER_HINT = "请不要过度思考"
        private const val TAG = "ChatEngine"
    }

    private val gson = Gson()
    private val deepSeek = DeepSeekClient()
    private val toolRegistry = ToolRegistry(context)
    private val recallEngine = RecallEngine()
    private val db = AppDatabase.getInstance(context)

    /** 记忆抓取/提交不阻塞界面：消息已落库，收尾网络请求放后台串行执行（保持调用顺序） */
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bgMutex = Mutex()

    private fun runBg(block: suspend () -> Unit) {
        // 后台协程未捕获异常会走默认 handler 直接杀进程，这里吞掉（失败静默）
        bgScope.launch { runCatching { bgMutex.withLock { block() } } }
    }

    data class ChatResult(
        val assistantContent: String,
        val toolCalls: List<DeepSeekClient.ToolCall>?,
        val reasoningContent: String?,
        val usage: DeepSeekClient.Usage?,
        val allMessages: List<Message>,
        /** 最近一次 API 响应的 prompt+completion token 用量 */
        val contextUsed: Int = 0,
        /** 上下文窗口上限（contextWindowTokens） */
        val contextLimit: Int = 0
    )

    /** 单轮对话内的上下文压缩状态（软提醒水位 / 硬水位是否已提醒 / 本地兜底次数）。 */
    private class CompressionState {
        var lastRemindedPct: Double? = null
        var hardReminded: Boolean = false
        var localCompressCount: Int = 0
    }

    /**
     * 发送用户消息并获取 AI 回复
     * 自动处理多轮工具调用，失败时回滚本轮写入的消息
     * @param imageFilePath 可选。vision 模型下的本地图片路径，自动上传 Files API 后随消息发送
     */
    suspend fun sendMessage(
        sessionId: String,
        userMessage: String,
        imageFilePath: String? = null
    ): Result<ChatResult> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 DeepSeek API Key"))
        }

        // 记录本轮新增的消息 ID，用于失败回滚
        val insertedIds = mutableListOf<Long>()

        try {
            val allNewMessages = mutableListOf<Message>()

            // 设置当前会话 ID（供会话相关工具使用）
            toolRegistry.currentSessionId = sessionId

            // 1. 加载历史消息
            val history = db.messageDao().getMessagesBySessionSync(sessionId)
            seedRecallHistory(sessionId, history)
            val turnNo = history.count { it.role == "user" && !Recall.isInjectedContent(it.content) } + 1
            // 系统提示词固定：忽略历史中旧的 system 消息，每次请求前统一置顶；
            // 若会话已固定摘要，只加载 pinnedSummaryMessageId 之后的消息并在前面放固定摘要。
            val session = db.sessionDao().getSession(sessionId)
            val messages = buildApiHistory(sessionId, session, history)

            // 2. 追加用户消息，含图片时自动上传 Files API（vision 模型）
            val (userApiMsg, imageFileId) = buildUserMessage(userMessage, imageFilePath)
            messages.add(userApiMsg)
            if (imageFileId != null && !imageFilePath.isNullOrBlank()) renameLocalImage(imageFilePath, imageFileId)
            val userMsgEntity = Message(sessionId = sessionId, role = "user", content = userMessage, imageFileId = imageFileId)
            insertedIds.add(db.messageDao().insert(userMsgEntity))
            allNewMessages.add(userMsgEntity)

            // 3. 注入轮次 / skill 名单 / AGENT.md / 自动召回 / user_tips（合并为一条 inject_user 消息）
            prepareTurn(
                sessionId, turnNo, userMessage, messages, insertedIds, allNewMessages,
                skipRecall = imageFilePath != null
            )

            // 上下文压缩状态：软提醒水位 / 硬水位是否已提醒 / 本地兜底次数
            val compression = CompressionState()
            compression.lastRemindedPct = ContextCompression.lastHintPercent(messages)
            val usageHistory = if (session != null && session.pinnedSummaryVersion > 0 &&
                session.pinnedSummaryMessageId > 0
            ) {
                history.filter { it.id > session.pinnedSummaryMessageId }
            } else {
                history
            }
            var currentUsage = initialUsageFromHistory(usageHistory)
            // 轮开始：附加最新 todo 快照，并按最近一次 API usage 检查软/硬水位
            handleToolBoundary(
                sessionId, messages, emptyList(), currentUsage,
                insertedIds, allNewMessages, compression
            )

            // 5. 多轮工具调用循环（maxToolRounds=0 表示不限制）
            var finalContent = ""
            var finalReasoning: String? = null
            var finalUsage: DeepSeekClient.Usage? = null
            val maxRounds = AppPreferences.maxToolRounds
            // 思考熔断：单轮思考耗时超过阈值后注入提示（不入库、不掐断连接），让模型直接作答
            val thinkingTimeoutMs = AppPreferences.thinkingTimeoutMinutes * 60_000L
            var thinkingBreakerFired = false
            var round = 0

            while (ToolRoundPolicy.canRunRound(maxRounds, round)) {
                maybeStepRecall(sessionId, messages, insertedIds, allNewMessages)
                val roundStartMs = System.currentTimeMillis()
                val result = deepSeek.chat(
                    messages = messages,
                    tools = toolRegistry.toToolDefinitions()
                )
                val roundElapsedMs = System.currentTimeMillis() - roundStartMs

                if (result.isFailure) {
                    val err = result.exceptionOrNull()
                    rollbackMessages(db, insertedIds)
                    return@withContext Result.failure(err ?: Exception("未知 API 错误"))
                }

                val response = result.getOrThrow()
                val choice = response.choices.firstOrNull() ?: run {
                    rollbackMessages(db, insertedIds)
                    return@withContext Result.failure(Exception("API 返回空响应"))
                }

                val assistantMsg = choice.message
                val finishReason = choice.finishReason ?: ""
                val usage = response.usage

                // 记录 Token 消耗
                if (usage != null) {
                    finalUsage = usage
                    currentUsage = usage
                    db.sessionDao().addTokens(sessionId, usage.promptTokens, usage.completionTokens)
                    db.sessionDao().addCacheTokens(sessionId, usage.promptCacheHitTokens, usage.promptCacheMissTokens)
                }

                // 保存 assistant 消息
                val reasoning = assistantMsg.reasoningContent
                val toolCallsJson = if (assistantMsg.toolCalls != null) {
                    gson.toJson(assistantMsg.toolCalls)
                } else null
                val assistantEntity = Message(
                    sessionId = sessionId,
                    role = "assistant",
                    content = assistantMsg.content as? String ?: "",
                    reasoningContent = reasoning,
                    toolCalls = toolCallsJson,
                    promptTokens = usage?.promptTokens ?: 0,
                    completionTokens = usage?.completionTokens ?: 0,
                    promptCacheHitTokens = usage?.promptCacheHitTokens ?: 0,
                    promptCacheMissTokens = usage?.promptCacheMissTokens ?: 0
                )
                val msgId = db.messageDao().insert(assistantEntity)
                insertedIds.add(msgId)
                allNewMessages.add(assistantEntity.copy(id = msgId))

                // 回写上下文的消息必须与下一轮从 DB 重建的 toApiMessage() 完全一致（不带 reasoning/name），
                // 否则每轮首个 assistant 消息处前缀断裂，缓存命中被压到上轮开场之前。
                val apiAssistantMsg = assistantMsg.copy(name = null, reasoningContent = null)
                messages.add(apiAssistantMsg)

                // 本轮是否触发思考熔断（仅触发一次，不因无限轮次重复触发）
                val overthinking = thinkingTimeoutMs > 0 && !thinkingBreakerFired &&
                    roundElapsedMs >= thinkingTimeoutMs

                val toolCalls = assistantMsg.toolCalls
                if (toolCalls.isNullOrEmpty() || finishReason == "stop") {
                    runBg { captureRound(sessionId, listOf(apiAssistantMsg)) }
                    if (overthinking && ToolRoundPolicy.canRetryAfterThinking(maxRounds, round)) {
                        // 思考超时：注入提示（落库重放，保持历史跨轮一致）后再来一轮，让模型直接作答
                        thinkingBreakerFired = true
                        persistInjected(
                            sessionId, THINKING_BREAKER_HINT,
                            messages, insertedIds, allNewMessages
                        )
                        round++
                        continue
                    }
                    finalContent = assistantMsg.content as? String ?: ""
                    finalReasoning = reasoning
                    break
                }

                // 执行工具调用
                val roundMessages = mutableListOf<DeepSeekClient.ChatMessage>(apiAssistantMsg)
                for (tc in toolCalls) {
                    val toolName = tc.function.name
                    val toolArgs = tc.function.arguments

                    val toolResult = toolRegistry.executeToolCall(toolName, toolArgs)

                    // DB 保存完整结果
                    val toolEntity = Message(
                        sessionId = sessionId,
                        role = "tool",
                        content = toolResult,
                        toolCallId = tc.id,
                        toolName = toolName,
                        toolArgs = toolArgs
                    )
                    insertedIds.add(db.messageDao().insert(toolEntity))
                    allNewMessages.add(toolEntity)

                    val toolApiMsg = DeepSeekClient.ChatMessage(
                        role = "tool",
                        content = toolResult,
                        toolCallId = tc.id,
                        name = toolName
                    )
                    messages.add(toolApiMsg)
                    roundMessages.add(toolApiMsg)
                }
                runBg { captureRound(sessionId, roundMessages) }

                // 工具结果之后：处理 compress_context / todo 快照 / 硬水位 / 软提醒
                val compressed = handleToolBoundary(
                    sessionId, messages, roundMessages.filter { it.role == "tool" },
                    currentUsage, insertedIds, allNewMessages, compression
                )
                if (compressed) currentUsage = null

                // 工具轮耗尽：注入 user_warning（入库并重放，下一轮必须收尾；0=不限制永不告警）
                if (ToolRoundPolicy.shouldWarnRoundLimit(maxRounds, round)) {
                    persistInjected(
                        sessionId,
                        Recall.buildUserWarning(ToolRoundPolicy.TOOL_LIMIT_WARNING),
                        messages, insertedIds, allNewMessages
                    )
                }

                // 思考熔断：本轮思考超时 → 在工具结果之后注入提示（落库重放），下一轮直接作答
                if (overthinking) {
                    thinkingBreakerFired = true
                    persistInjected(
                        sessionId, THINKING_BREAKER_HINT,
                        messages, insertedIds, allNewMessages
                    )
                }
                round++
            }

            // 本轮结束：提交 OV session（触发记忆提取）
            runBg { commitTurn(sessionId) }
            val msgCount = db.messageDao().getMessagesBySessionSync(sessionId).size
            db.sessionDao().updateStats(sessionId, System.currentTimeMillis(), msgCount)

            Result.success(ChatResult(
                assistantContent = finalContent,
                toolCalls = null,
                reasoningContent = finalReasoning,
                usage = finalUsage,
                allMessages = allNewMessages,
                contextUsed = finalUsage?.let { it.promptTokens + it.completionTokens } ?: 0,
                contextLimit = AppPreferences.contextWindowTokens
            ))

        } catch (e: Exception) {
            rollbackMessages(db, insertedIds)
            Result.failure(Exception("对话失败: ${e.message}"))
        }
    }

    /**
     * 发送用户消息并获取 AI 回复（流式版）
     * 自动处理多轮工具调用，通过 onDelta 回调逐 chunk 输出内容
     */
    suspend fun sendMessageStream(
        sessionId: String,
        userMessage: String,
        imageFilePath: String? = null,
        onDelta: (content: String) -> Unit,
        onReasoningDelta: (content: String) -> Unit = {},
        /** 新一轮 SSE 开始前回调：上层据此清空流式缓冲（上一轮正文已落库显示） */
        onRoundStart: () -> Unit = {},
        /** 本轮助手消息（含 tool_calls）落库后回调：上层清空流式缓冲，工具执行期间不重复展示 */
        onRoundCommitted: () -> Unit = {}
    ): Result<ChatResult> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 DeepSeek API Key"))
        }

        val insertedIds = mutableListOf<Long>()

        try {
            val allNewMessages = mutableListOf<Message>()
            toolRegistry.currentSessionId = sessionId

            // 1. 加载历史消息
            val history = db.messageDao().getMessagesBySessionSync(sessionId)
            seedRecallHistory(sessionId, history)
            val turnNo = history.count { it.role == "user" && !Recall.isInjectedContent(it.content) } + 1
            // 系统提示词固定：忽略历史中旧的 system 消息，每次请求前统一置顶；
            // 若会话已固定摘要，只加载 pinnedSummaryMessageId 之后的消息并在前面放固定摘要。
            val session = db.sessionDao().getSession(sessionId)
            val messages = buildApiHistory(sessionId, session, history)

            // 2. 追加用户消息，含图片时自动上传 Files API（vision 模型）
            val (userApiMsg, imageFileId) = buildUserMessage(userMessage, imageFilePath)
            messages.add(userApiMsg)
            if (imageFileId != null && !imageFilePath.isNullOrBlank()) renameLocalImage(imageFilePath, imageFileId)
            val userMsgEntity = Message(sessionId = sessionId, role = "user", content = userMessage, imageFileId = imageFileId)
            insertedIds.add(db.messageDao().insert(userMsgEntity))
            allNewMessages.add(userMsgEntity)

            // 3. 注入轮次 / skill 名单 / AGENT.md / 自动召回 / user_tips（合并为一条 inject_user 消息）
            prepareTurn(
                sessionId, turnNo, userMessage, messages, insertedIds, allNewMessages,
                skipRecall = imageFilePath != null
            )

            // 上下文压缩状态：软提醒水位 / 硬水位是否已提醒 / 本地兜底次数
            val compression = CompressionState()
            compression.lastRemindedPct = ContextCompression.lastHintPercent(messages)
            val usageHistory = if (session != null && session.pinnedSummaryVersion > 0 &&
                session.pinnedSummaryMessageId > 0
            ) {
                history.filter { it.id > session.pinnedSummaryMessageId }
            } else {
                history
            }
            var currentUsage = initialUsageFromHistory(usageHistory)
            handleToolBoundary(
                sessionId, messages, emptyList(), currentUsage,
                insertedIds, allNewMessages, compression
            )

            // 4. 多轮工具调用循环（流式版；maxToolRounds=0 表示不限制）
            var finalContent = ""
            var finalReasoning: String? = null
            var finalUsage: DeepSeekClient.Usage? = null
            val maxRounds = AppPreferences.maxToolRounds
            // 思考熔断：单轮思考耗时超过阈值后注入提示（不入库、不掐断连接），让模型直接作答
            val thinkingTimeoutMs = AppPreferences.thinkingTimeoutMinutes * 60_000L
            var thinkingBreakerFired = false
            var round = 0

            while (ToolRoundPolicy.canRunRound(maxRounds, round)) {
                maybeStepRecall(sessionId, messages, insertedIds, allNewMessages)
                // 新一轮开始：通知上层清空流式缓冲，避免多轮正文串在一起
                onRoundStart()
                val roundStartMs = System.currentTimeMillis()
                val contentBuilder = StringBuilder()
                val reasoningBuilder = StringBuilder()
                var streamError: Exception? = null
                var doneEvent: StreamEvent.Done? = null

                // 收集流式事件
                deepSeek.chatStream(messages, toolRegistry.toToolDefinitions()).collect { event ->
                    when (event) {
                        is StreamEvent.ContentDelta -> {
                            contentBuilder.append(event.delta)
                            onDelta(event.delta)
                        }
                        is StreamEvent.ReasoningDelta -> {
                            reasoningBuilder.append(event.delta)
                            onReasoningDelta(event.delta)
                        }
                        is StreamEvent.Done -> {
                            doneEvent = event
                        }
                        is StreamEvent.Error -> {
                            streamError = event.error
                        }
                    }
                }

                if (streamError != null) {
                    rollbackMessages(db, insertedIds)
                    return@withContext Result.failure(streamError!!)
                }

                val roundElapsedMs = System.currentTimeMillis() - roundStartMs

                val de = doneEvent
                if (de == null) {
                    rollbackMessages(db, insertedIds)
                    return@withContext Result.failure(Exception("流式响应不完整"))
                }

                val fullContent = contentBuilder.toString().ifEmpty { de.content }
                val reasoning = de.reasoningContent ?: reasoningBuilder.toString().ifEmpty { null }
                val usage = de.usage
                val toolCalls = de.toolCalls

                // 记录 Token 消耗
                if (usage != null) {
                    finalUsage = usage
                    currentUsage = usage
                    db.sessionDao().addTokens(sessionId, usage.promptTokens, usage.completionTokens)
                    db.sessionDao().addCacheTokens(sessionId, usage.promptCacheHitTokens, usage.promptCacheMissTokens)
                }

                // 保存 assistant 消息
                val toolCallsJson = if (toolCalls != null) {
                    gson.toJson(toolCalls)
                } else null
                val assistantEntity = Message(
                    sessionId = sessionId,
                    role = "assistant",
                    content = fullContent,
                    reasoningContent = reasoning,
                    toolCalls = toolCallsJson,
                    promptTokens = usage?.promptTokens ?: 0,
                    completionTokens = usage?.completionTokens ?: 0,
                    promptCacheHitTokens = usage?.promptCacheHitTokens ?: 0,
                    promptCacheMissTokens = usage?.promptCacheMissTokens ?: 0
                )
                val msgId = db.messageDao().insert(assistantEntity)
                insertedIds.add(msgId)
                allNewMessages.add(assistantEntity.copy(id = msgId))
                // 本轮正文已落库（UI 由 Room Flow 渲染）：通知上层清空流式缓冲
                onRoundCommitted()

                // 添加到 API 消息列表
                val assistantApiMsg = DeepSeekClient.ChatMessage(
                    role = "assistant",
                    content = fullContent,
                    toolCalls = toolCalls
                )
                messages.add(assistantApiMsg)

                // 本轮是否触发思考熔断（仅触发一次，不因无限轮次重复触发）
                val overthinking = thinkingTimeoutMs > 0 && !thinkingBreakerFired &&
                    roundElapsedMs >= thinkingTimeoutMs

                // 检查是否结束
                if (toolCalls.isNullOrEmpty() || de.finishReason == "stop") {
                    runBg { captureRound(sessionId, listOf(assistantApiMsg)) }
                    if (overthinking && ToolRoundPolicy.canRetryAfterThinking(maxRounds, round)) {
                        // 思考超时：注入提示（落库重放，保持历史跨轮一致）后再来一轮，让模型直接作答
                        thinkingBreakerFired = true
                        persistInjected(
                            sessionId, THINKING_BREAKER_HINT,
                            messages, insertedIds, allNewMessages
                        )
                        round++
                        continue
                    }
                    finalContent = fullContent
                    finalReasoning = reasoning
                    break
                }

                // 执行工具调用（非流式）
                val roundMessages = mutableListOf<DeepSeekClient.ChatMessage>(assistantApiMsg)
                for (tc in toolCalls) {
                    val toolName = tc.function.name
                    val toolArgs = tc.function.arguments
                    val toolResult = toolRegistry.executeToolCall(toolName, toolArgs)

                    val toolEntity = Message(
                        sessionId = sessionId,
                        role = "tool",
                        content = toolResult,
                        toolCallId = tc.id,
                        toolName = toolName,
                        toolArgs = toolArgs
                    )
                    insertedIds.add(db.messageDao().insert(toolEntity))
                    allNewMessages.add(toolEntity)

                    val toolApiMsg = DeepSeekClient.ChatMessage(
                        role = "tool",
                        content = toolResult,
                        toolCallId = tc.id,
                        name = toolName
                    )
                    messages.add(toolApiMsg)
                    roundMessages.add(toolApiMsg)
                }
                runBg { captureRound(sessionId, roundMessages) }

                // 工具结果之后：处理 compress_context / todo 快照 / 硬水位 / 软提醒
                val compressed = handleToolBoundary(
                    sessionId, messages, roundMessages.filter { it.role == "tool" },
                    currentUsage, insertedIds, allNewMessages, compression
                )
                if (compressed) currentUsage = null

                // 工具轮耗尽：注入 user_warning（入库并重放，下一轮必须收尾；0=不限制永不告警）
                if (ToolRoundPolicy.shouldWarnRoundLimit(maxRounds, round)) {
                    persistInjected(
                        sessionId,
                        Recall.buildUserWarning(ToolRoundPolicy.TOOL_LIMIT_WARNING),
                        messages, insertedIds, allNewMessages
                    )
                }

                // 思考熔断：本轮思考超时 → 在工具结果之后注入提示（落库重放），下一轮直接作答
                if (overthinking) {
                    thinkingBreakerFired = true
                    persistInjected(
                        sessionId, THINKING_BREAKER_HINT,
                        messages, insertedIds, allNewMessages
                    )
                }
                round++
            }

            // 本轮结束：提交 OV session（触发记忆提取）
            runBg { commitTurn(sessionId) }
            val msgCount = db.messageDao().getMessagesBySessionSync(sessionId).size
            db.sessionDao().updateStats(sessionId, System.currentTimeMillis(), msgCount)

            Result.success(ChatResult(
                assistantContent = finalContent,
                toolCalls = null,
                reasoningContent = finalReasoning,
                usage = finalUsage,
                allMessages = allNewMessages,
                contextUsed = finalUsage?.let { it.promptTokens + it.completionTokens } ?: 0,
                contextLimit = AppPreferences.contextWindowTokens
            ))

        } catch (e: Exception) {
            rollbackMessages(db, insertedIds)
            Result.failure(Exception("对话失败: ${e.message}"))
        }
    }

    // ==================== 历史加载 / 上下文压缩 / todo 快照 ====================

    /** 从历史中取最近一次 assistant 响应的 usage 作为当前上下文水位基线。 */
    private fun initialUsageFromHistory(history: List<Message>): DeepSeekClient.Usage? {
        val last = history.lastOrNull {
            it.role == "assistant" && (it.promptTokens > 0 || it.completionTokens > 0)
        } ?: return null
        return DeepSeekClient.Usage(
            promptTokens = last.promptTokens,
            completionTokens = last.completionTokens,
            totalTokens = last.promptTokens + last.completionTokens,
            promptCacheHitTokens = last.promptCacheHitTokens,
            promptCacheMissTokens = last.promptCacheMissTokens
        )
    }

    /**
     * 构建发送给 API 的历史消息（system 置顶）。
     * 若会话有固定摘要：只加载 pinnedSummaryMessageId 之后的消息，并在最前放 <history> 摘要块。
     */
    private suspend fun buildApiHistory(
        sessionId: String,
        session: ChatSession?,
        history: List<Message>
    ): MutableList<DeepSeekClient.ChatMessage> {
        val out = ArrayList<DeepSeekClient.ChatMessage>()
        out.add(DeepSeekClient.ChatMessage(role = "system", content = SYSTEM_PROMPT))
        val pinnedVersion = session?.pinnedSummaryVersion ?: 0
        val pinnedMsgId = session?.pinnedSummaryMessageId ?: 0L
        if (pinnedVersion > 0) {
            val row = db.summaryDao().getByVersion(sessionId, pinnedVersion)
            val block = row?.content?.takeIf { it.isNotBlank() }
                ?.let { ContextCompression.buildHistoryMessage(it) }
                ?: (if (pinnedMsgId > 0) db.messageDao().getById(pinnedMsgId)?.content else null)
                ?: ContextCompression.buildHistoryMessage("")
            out.add(DeepSeekClient.ChatMessage(role = "user", content = block))
            val after = if (pinnedMsgId > 0) {
                db.messageDao().getMessagesAfterId(sessionId, pinnedMsgId)
            } else {
                history
            }
            val mapped = after.filter { it.role != "system" }.map { it.toApiMessage() }
            out.addAll(sanitizeOrphanToolMessages(mapped))
        } else {
            for (m in history) {
                if (m.role == "system") continue
                out.add(m.toApiMessage())
            }
        }
        return out
    }

    /** 丢弃没有对应 assistant tool_calls 的孤儿 tool 消息（固定摘要切分历史时可能出现）。 */
    private fun sanitizeOrphanToolMessages(
        messages: List<DeepSeekClient.ChatMessage>
    ): List<DeepSeekClient.ChatMessage> {
        val out = ArrayList<DeepSeekClient.ChatMessage>()
        var pending: Set<String> = emptySet()
        for (m in messages) {
            when (m.role) {
                "assistant" -> {
                    pending = m.toolCalls?.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } }
                        ?.toSet() ?: emptySet()
                    out.add(m)
                }
                "tool" -> {
                    val id = m.toolCallId
                    if (id != null && id in pending) out.add(m)
                }
                else -> {
                    pending = emptySet()
                    out.add(m)
                }
            }
        }
        return out
    }

    /**
     * 工具边界统一处理（两条对话路径共用）：
     *  1) 模型调用 compress_context 成功 → 立即用摘要重建内存 messages，重置提醒/兜底状态；
     *  2) 否则附加最新 todo 快照块（落库+追加）；
     *  3) 硬水位：先裁剪超长工具结果（同时回写 DB，保持跨轮前缀一致）；仍超水位则注入 <context_hard_watermark> 指令；
     *     已提醒仍未配合时由本地确定性摘要兜底（最多 1 次）并告警；
     *  4) 软水位：达到阈值且比上次提醒再涨 repeatStep 时注入 <context_budget> 提醒。
     * 返回是否发生了压缩（调用方需重置当前 usage 基线）。
     */
    private suspend fun handleToolBoundary(
        sessionId: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        toolResults: List<DeepSeekClient.ChatMessage>,
        usage: DeepSeekClient.Usage?,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>,
        state: CompressionState
    ): Boolean {
        var compressVersion: Int? = null
        for (tr in toolResults) {
            val req = ContextCompression.parseCompressRequest(ContextCompression.contentText(tr.content))
            if (req != null) compressVersion = req.summaryVersion
        }
        if (compressVersion != null) {
            val row = if (compressVersion > 0) {
                db.summaryDao().getByVersion(sessionId, compressVersion)
            } else {
                db.summaryDao().getLatest(sessionId)
            }
            val summaryText = row?.content?.trim().orEmpty()
            if (summaryText.isNotEmpty()) {
                applyCompressionInMemory(sessionId, messages, summaryText, insertedIds, allNewMessages)
                state.hardReminded = false
                state.localCompressCount = 0
                state.lastRemindedPct = null
                return true
            }
        }

        attachTodoBlockIfNeeded(sessionId, messages, insertedIds, allNewMessages)

        val limit = AppPreferences.contextWindowTokens
        val auto = AppPreferences.contextAutoCompress
        val hardPercent = AppPreferences.contextHardPercent
        if (usage != null && auto) {
            val snap = ContextCompression.contextSnapshot(
                usage.promptTokens, usage.completionTokens, 0, limit
            )
            if (ContextCompression.hardDue(snap, hardPercent, auto)) {
                val keepChars = AppPreferences.contextKeepToolChars
                val keepTailChars = AppPreferences.contextKeepToolTailChars
                // 裁剪前记录可裁剪的超长工具结果（按 toolCallId），裁剪后把变化的正文回写 DB：
                // 否则下一轮从 DB 重建的历史又是未裁剪版，前缀在首个被裁剪工具结果处反复失效（抖动）。
                val before = mutableMapOf<String, String>()
                for (m in messages) {
                    if (m.role != "tool") continue
                    val tcid = m.toolCallId?.takeIf { it.isNotBlank() } ?: continue
                    val text = ContextCompression.contentText(m.content)
                    if (text.length > keepChars && !ContextCompression.isProtectedToolResult(m)) {
                        before[tcid] = text
                    }
                }
                val changed = ContextCompression.pruneToolResults(
                    messages,
                    keepChars,
                    keepTailChars
                )
                if (changed > 0) {
                    for (m in messages) {
                        if (m.role != "tool") continue
                        val tcid = m.toolCallId?.takeIf { it.isNotBlank() } ?: continue
                        val old = before[tcid] ?: continue
                        val now = ContextCompression.contentText(m.content)
                        if (now.length < old.length) {
                            db.messageDao().updateToolResultContent(sessionId, tcid, now)
                        }
                    }
                    val est = ContextCompression.contextSnapshot(
                        extraTokens = ContextCompression.estimateMessagesTokens(messages),
                        limit = limit
                    )
                    if (!ContextCompression.hardDue(est, hardPercent, auto)) {
                        // 裁剪后降到硬水位以下：不注入硬水位提醒、不压缩，继续正常对话
                        return false
                    }
                }
                if (!state.hardReminded) {
                    persistInjected(
                        sessionId,
                        ContextCompression.buildHardHint(snap, hardPercent),
                        messages, insertedIds, allNewMessages
                    )
                    state.hardReminded = true
                    return false
                }
                if (state.localCompressCount < ContextCompression.CONTEXT_LOCAL_COMPRESS_MAX_RETRIES) {
                    val localSummary = ContextCompression.buildLocalSummary(messages, snap)
                    if (localSummary.isNotBlank()) {
                        val beforeCount = messages.size
                        // 本地兜底同样落库固定：写摘要新版本（source=local）+ <history> 注入消息 +
                        // 更新会话 summaryVersion / pinnedSummaryVersion / pinnedSummaryMessageId，
                        // 否则下一轮从 DB 重建历史时会丢失压缩效果。
                        persistLocalSummary(sessionId, localSummary, insertedIds, allNewMessages)
                        applyCompressionInMemory(sessionId, messages, localSummary, insertedIds, allNewMessages)
                        state.localCompressCount++
                        state.hardReminded = false
                        val reason = "上下文达到硬水位（${ContextCompression.formatPercent(snap.percent)}），" +
                            "模型未调用 compress_context，已由本地确定性摘要兜底压缩" +
                            "（第 ${state.localCompressCount} 次）"
                        // 告警注入（UI 可见、重放给模型），避免静默兜底
                        persistInjected(
                            sessionId,
                            ContextCompression.buildLocalCompressedNotice(reason, beforeCount, messages.size),
                            messages, insertedIds, allNewMessages
                        )
                        Log.w(TAG, "<context_budget> $reason")
                        return true
                    }
                } else {
                    Log.w(
                        TAG,
                        "<context_budget> 本地兜底压缩已达上限" +
                            "（${ContextCompression.CONTEXT_LOCAL_COMPRESS_MAX_RETRIES} 次），跳过"
                    )
                }
                return false
            }
        }

        if (usage != null && auto) {
            val threshold = AppPreferences.contextCompactThreshold
            val step = AppPreferences.contextCompactRepeatStep
            val used = usage.promptTokens + usage.completionTokens
            if (ContextCompression.shouldRemind(used, limit, state.lastRemindedPct, threshold, step)) {
                val snap = ContextCompression.contextSnapshot(
                    usage.promptTokens, usage.completionTokens, 0, limit
                )
                persistInjected(
                    sessionId,
                    ContextCompression.buildSoftHint(snap, threshold),
                    messages, insertedIds, allNewMessages
                )
                state.lastRemindedPct = snap.percent
            }
        }
        return false
    }

    /** 用摘要重建内存 messages（不写摘要版本），并重新附加最新 todo 快照块。 */
    private suspend fun applyCompressionInMemory(
        sessionId: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        summaryText: String,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ) {
        val limit = AppPreferences.contextWindowTokens
        val hardPercent = AppPreferences.contextHardPercent
        val before = messages.toList()
        val rebuilt = ContextCompression.rebuildMessages(
            messages = messages,
            summaryText = summaryText,
            keepRecent = AppPreferences.contextKeepMessages,
            maxToolChars = AppPreferences.contextKeepToolChars,
            keepToolTailChars = AppPreferences.contextKeepToolTailChars,
            limit = limit,
            hardPercent = hardPercent
        )
        if (!ContextCompression.isCompressionSmaller(before, rebuilt)) {
            Log.w(
                TAG,
                "压缩后上下文未变小（估算 ${ContextCompression.estimateMessagesTokens(before)} → " +
                    "${ContextCompression.estimateMessagesTokens(rebuilt)} tokens），仍按当前摘要生效"
            )
        }
        messages.clear()
        messages.addAll(rebuilt)
        attachTodoBlockIfNeeded(sessionId, messages, insertedIds, allNewMessages)
    }

    /**
     * 本地确定性摘要兜底落库固定（与 CompressContextTool 一致）：
     * 写不可变摘要新版本（source=local）→ 把 <history> 摘要落库为 inject_user →
     * 更新会话 summaryVersion 与 pinnedSummaryVersion/pinnedSummaryMessageId。
     * 返回新摘要版本号。
     */
    private suspend fun persistLocalSummary(
        sessionId: String,
        summaryText: String,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ): Int {
        val prevVersion = db.summaryDao().maxVersion(sessionId)
        val version = prevVersion + 1
        val now = System.currentTimeMillis()
        db.summaryDao().insert(
            SummaryVersion(
                sessionId = sessionId,
                version = version,
                content = summaryText,
                baseVersion = prevVersion,
                source = SummaryOps.SOURCE_LOCAL,
                createdAt = now
            )
        )
        val historyBlock = ContextCompression.buildHistoryMessage(summaryText)
        val entity = Message(
            sessionId = sessionId,
            role = Message.ROLE_INJECT,
            content = historyBlock,
            timestamp = now
        )
        val msgId = db.messageDao().insert(entity)
        insertedIds.add(msgId)
        allNewMessages.add(entity.copy(id = msgId))
        db.sessionDao().updateSummaryVersion(sessionId, version)
        db.sessionDao().updatePinnedSummary(sessionId, version, msgId)
        return version
    }

    /** 每次 todo 变更后（以及轮开始/压缩重建后）把当前 <todo version=N> 快照落库为 inject_user 并追加到本轮消息。 */
    private suspend fun attachTodoBlockIfNeeded(
        sessionId: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ) {
        val session = db.sessionDao().getSession(sessionId) ?: return
        val items = db.todoDao().getItemsBySession(sessionId)
        if (items.isEmpty()) return
        val data = items.map { TodoBlock.TodoItemData(it.number, it.content, it.status) }
        val block = TodoBlock.buildTodoBlockFromItems(
            data, session.todoVersion, TodoBlock.countsOf(data)
        ) ?: return
        val latest = messages.asReversed().firstOrNull { ContextCompression.isTodoBlockMessage(it) }
            ?.let { ContextCompression.contentText(it.content).trim() }
        if (latest == block.trim()) return
        persistInjected(sessionId, block, messages, insertedIds, allNewMessages)
    }

    // ==================== 注入（skill 名单 / OV 召回）与自动记忆 ====================

    /** 用会话历史中已注入的召回 URI 初始化去重记录（每个会话独立，切回旧会话也不重复注入）。 */
    private fun seedRecallHistory(sessionId: String, history: List<Message>) {
        val uris = history.asSequence()
            .filter { it.role == Message.ROLE_INJECT }
            .flatMap { Recall.parseRecallUris(it.content).asSequence() }
            .toList()
        recallEngine.seedSession(sessionId, uris)
    }

    /**
     * 一轮对话开始时的注入（合并为一条 inject_user 消息）：
     *  1) user_turn 轮次提示
     *  2) skill 名单（首轮全量，之后只补新增）
     *  3) ovCommit 开启时抓取用户问题
     *  4) ovRecallQuestion 开启时以用户问题为 query 召回
     *  5) user_tips（每会话一次）
     */
    private suspend fun prepareTurn(
        sessionId: String,
        turnNo: Int,
        userMessage: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>,
        skipRecall: Boolean
    ) {
        val injected = injectedContents(sessionId)
        val blocks = mutableListOf<String>()
        takeSkillBlock(injected)?.let { blocks.add(it) }
        takeAgentMdBlock(injected)?.let { blocks.add(it) }

        if (AppPreferences.ovCommit) {
            val ovSessionId = ensureOvSession(sessionId)
            if (ovSessionId.isNotBlank()) {
                recallEngine.capture(
                    ovSessionId,
                    listOf(DeepSeekClient.ChatMessage(role = "user", content = userMessage))
                )
            }
        }

        if (!skipRecall && AppPreferences.ovRecallQuestion) {
            val block = recallEngine.recall(
                listOf(DeepSeekClient.ChatMessage(role = "user", content = userMessage)),
                sessionId
            )
            if (block.isNotBlank()) blocks.add(Recall.openvikingBlock(block))
        }

        takeUserTipsBlock(injected)?.let { blocks.add(it) }

        persistInjected(
            sessionId,
            Recall.buildTurnContext(turnNo, blocks),
            messages, insertedIds, allNewMessages
        )
    }

    /** 会话内已落库的注入消息内容（用于 skill 增量与 user_tips 去重）。 */
    private suspend fun injectedContents(sessionId: String): List<String> =
        db.messageDao().getMessagesBySessionSync(sessionId)
            .filter { it.role == Message.ROLE_INJECT }
            .map { it.content }

    /** 首轮返回全量名单块；之后仅在有新增 skill 时返回增量块，否则 null。 */
    private fun takeSkillBlock(injected: List<String>): String? {
        val summaries = toolRegistry.skillSummaries()
        if (summaries.isEmpty()) return null
        val known = injected.filter { Recall.SKILL_MARK in it }
            .flatMap { Recall.parseSkillNames(it) }
            .toSet()
        val fresh = summaries.filter { it.name !in known }
        if (fresh.isEmpty()) return null
        return Recall.buildSkillBlock(fresh.map { it.name to it.description }, delta = known.isNotEmpty())
    }

    /** user_tips 每会话只注入一次。 */
    private fun takeUserTipsBlock(injected: List<String>): String? {
        val tips = AppPreferences.userTips.trim()
        if (tips.isBlank() || injected.any { Recall.USER_TIPS_OPEN in it }) return null
        return Recall.buildUserTipsBlock(tips)
    }

    /** AGENT.md（filesDir/AGENT.md）每会话只注入一次；文件缺失/为空/已注入过返回 null。 */
    private fun takeAgentMdBlock(injected: List<String>): String? =
        AgentMd.takeAgentMdBlock(
            AgentMd.fileIn(context.filesDir),
            injected,
            AgentMd.AGENT_MD_MAX_CHARS
        )

    /** 每步召回：以整批消息（问题 / 助手信息 / 工具结果）为 query。 */
    private suspend fun maybeStepRecall(
        sessionId: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ) {
        if (!AppPreferences.ovRecallStep || AppPreferences.ovFindLimit <= 0) return
        injectRecall(sessionId, messages.toList(), messages, insertedIds, allNewMessages)
    }

    private suspend fun injectRecall(
        sessionId: String,
        query: List<DeepSeekClient.ChatMessage>,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ) {
        val block = recallEngine.recall(query, sessionId)
        if (block.isBlank()) return
        persistInjected(sessionId, Recall.wrapRecallBlock(block), messages, insertedIds, allNewMessages)
    }

    /** 把注入消息落库（role=inject_user）并追加到本轮 API 消息。 */
    private suspend fun persistInjected(
        sessionId: String,
        content: String,
        messages: MutableList<DeepSeekClient.ChatMessage>,
        insertedIds: MutableList<Long>,
        allNewMessages: MutableList<Message>
    ) {
        val entity = Message(sessionId = sessionId, role = Message.ROLE_INJECT, content = content)
        val id = db.messageDao().insert(entity)
        insertedIds.add(id)
        allNewMessages.add(entity.copy(id = id))
        messages.add(DeepSeekClient.ChatMessage(role = "user", content = content))
    }

    /** 取本地会话对应的 OV session；没有则新建并持久化（失败返回空串）。 */
    private suspend fun ensureOvSession(sessionId: String): String {
        val session = db.sessionDao().getSession(sessionId) ?: return ""
        if (session.ovSessionId.isNotBlank()) return session.ovSessionId
        val ovSessionId = recallEngine.ensureSession()
        if (ovSessionId.isNotBlank()) {
            db.sessionDao().updateOvSessionId(sessionId, ovSessionId)
        }
        return ovSessionId
    }

    /** 抓取本轮消息到 OV session（ovCommit 关闭时跳过）。 */
    private suspend fun captureRound(sessionId: String, round: List<DeepSeekClient.ChatMessage>) {
        if (!AppPreferences.ovCommit || round.isEmpty()) return
        val ovSessionId = db.sessionDao().getSession(sessionId)?.ovSessionId.orEmpty()
        if (ovSessionId.isNotBlank()) recallEngine.capture(ovSessionId, round)
    }

    /** 本轮结束提交 OV session，触发记忆提取。 */
    private suspend fun commitTurn(sessionId: String) {
        if (!AppPreferences.ovCommit) return
        val ovSessionId = db.sessionDao().getSession(sessionId)?.ovSessionId.orEmpty()
        if (ovSessionId.isNotBlank()) recallEngine.commit(ovSessionId)
    }

    /**
     * 创建新会话
     */
    suspend fun createSession(): String = withContext(Dispatchers.IO) {
        val sessionId = UUID.randomUUID().toString().take(8)

        val session = ChatSession(
            id = sessionId,
            title = "新对话",
            createdAt = System.currentTimeMillis()
        )
        db.sessionDao().insert(session)

        sessionId
    }

    /**
     * 删除会话
     */
    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        db.messageDao().deleteBySession(sessionId)
        db.todoDao().deleteBySession(sessionId)
        db.summaryDao().deleteBySession(sessionId)
        db.sessionDao().deleteById(sessionId)
    }

    /**
     * 回滚本轮写入的消息
     */
    private suspend fun rollbackMessages(db: AppDatabase, ids: List<Long>) {
        if (ids.isEmpty()) return
        for (id in ids) {
            try {
                db.messageDao().delete(Message(id = id, sessionId = "", role = ""))
            } catch (_: Exception) { }
        }
    }

    /**
     * 构建用户消息。
     * 无图片时返回 (纯文本 content, null)；带图片时上传 Files API 获取 file_id，
     * 返回 (OpenAI 风格 content 数组（text + file 块）, file_id)。
     * 当前在线模型均支持识图，不再校验模型名；API 报错原样上报给用户。
     */
    private suspend fun buildUserMessage(
        userMessage: String,
        imageFilePath: String?
    ): Pair<DeepSeekClient.ChatMessage, String?> {
        if (imageFilePath.isNullOrBlank()) {
            return DeepSeekClient.ChatMessage(role = "user", content = userMessage) to null
        }

        val upload = deepSeek.uploadFile(File(imageFilePath)).getOrElse { throw it }
        val parts = mutableListOf<Map<String, String>>()
        if (userMessage.isNotBlank()) {
            parts.add(mapOf("type" to "text", "text" to userMessage))
        }
        parts.add(mapOf("type" to "file", "file_id" to upload.id))

        return DeepSeekClient.ChatMessage(role = "user", content = parts) to upload.id
    }

    /**
     * 把本地图片副本重命名为 DeepSeek file_id（filesDir/agent_files/<file_id>），
     * 便于回显时由 file_id 反推本地路径。
     */
    private fun renameLocalImage(srcPath: String, fileId: String) {
        try {
            val src = File(srcPath)
            if (!src.exists()) return
            val dst = File(File(context.filesDir, "agent_files").apply { mkdirs() }, fileId)
            if (src.absolutePath == dst.absolutePath) return
            if (dst.exists()) dst.delete()
            if (!src.renameTo(dst)) {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        } catch (_: Exception) { }
    }

    /**
     * Message 转 API ChatMessage
     */
    private fun Message.toApiMessage(): DeepSeekClient.ChatMessage {
        return when (role) {
            "tool" -> DeepSeekClient.ChatMessage(
                role = "tool",
                content = content,
                toolCallId = toolCallId,
                name = toolName
            )
            "assistant" -> {
                val tc = if (toolCalls != null) {
                    try {
                        val type = object : com.google.gson.reflect.TypeToken<List<DeepSeekClient.ToolCall>>() {}.type
                        gson.fromJson<List<DeepSeekClient.ToolCall>>(toolCalls, type)
                    } catch (_: Exception) { null }
                } else null
                DeepSeekClient.ChatMessage(
                    role = role,
                    content = content,
                    toolCalls = tc
                )
            }
            Message.ROLE_INJECT -> DeepSeekClient.ChatMessage(
                role = "user",
                content = content
            )
            else -> {
                val fileId = imageFileId
                if (role == "user" && !fileId.isNullOrBlank()) {
                    // 带图用户消息按首轮发送的 parts 结构还原（text + file），
                    // 否则下一轮退化成纯文本：图片丢失且前缀从这条消息起断裂
                    val parts = mutableListOf<Map<String, String>>()
                    if (content.isNotBlank()) parts.add(mapOf("type" to "text", "text" to content))
                    parts.add(mapOf("type" to "file", "file_id" to fileId))
                    DeepSeekClient.ChatMessage(role = role, content = parts)
                } else {
                    DeepSeekClient.ChatMessage(role = role, content = content)
                }
            }
        }
    }

    /** 查询 DeepSeek 余额 */
    suspend fun checkBalance(): Result<String> = deepSeek.checkBalance()
}
