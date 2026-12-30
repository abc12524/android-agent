package com.androidagent.data.api

import com.androidagent.data.AppPreferences
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * DeepSeek API 客户端
 * 支持 Chat Completion + Function Calling
 */
private fun com.google.gson.JsonObject.optStr(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString

private fun com.google.gson.JsonObject.optInt(key: String): Int? =
    get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }

private fun com.google.gson.JsonObject.optObj(key: String): com.google.gson.JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun com.google.gson.JsonObject.optArr(key: String): com.google.gson.JsonArray? =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray

class DeepSeekClient {

    companion object {
        /** 流式 SSE 读超时：长思考/工具链路口可能长时间无字节，给 5 分钟 */
        private const val STREAM_READ_TIMEOUT_SECONDS = 300L
    }

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json".toMediaType()

    data class ChatMessage(
        val role: String,       // "system" / "user" / "assistant" / "tool"
        // 纯文本时为 String；含图片时为 List<Map>（[{type: text}, {type: file, file_id} ...]）
        val content: Any? = "",
        @SerializedName("tool_call_id")
        val toolCallId: String? = null,
        @SerializedName("tool_calls")
        val toolCalls: List<ToolCall>? = null,
        val name: String? = null,
        // 仅本地使用：非流式响应解析出的思维链。@Transient 保证不进入请求 JSON，
        // 否则回传后会与从 DB 重建的历史（无该字段）不一致，破坏前缀缓存。
        @Transient val reasoningContent: String? = null
    )

    /**
     * Files API 文件对象
     */
    data class UploadFileResult(
        val id: String,
        val filename: String,
        val bytes: Long,
        val purpose: String,
        val expiresAt: Long? = null
    )

    data class ToolCall(
        val id: String,
        val type: String = "function",
        val function: ToolFunction
    )

    data class ToolFunction(
        val name: String,
        val arguments: String    // JSON string
    )

    data class ToolDefinition(
        val type: String = "function",
        val function: ToolFunctionDef
    )

    data class ToolFunctionDef(
        val name: String,
        val description: String,
        val parameters: Map<String, Any>
    )

    data class ChatRequest(
        val model: String = "deepseek-v4-flash",
        val messages: List<ChatMessage>,
        val tools: List<ToolDefinition>? = null,
        val temperature: Double = 0.7,
        @SerializedName("max_tokens")
        val maxTokens: Int = 4096,
        val stream: Boolean = false
    )

    data class ChatResponse(
        val choices: List<Choice>,
        val usage: Usage? = null
    )

    data class Choice(
        val index: Int = 0,
        val message: ChatMessage,
        val finishReason: String? = null
    )

    data class Usage(
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val totalTokens: Int = 0,
        val promptCacheHitTokens: Int = 0,
        val promptCacheMissTokens: Int = 0
    )

    /**
     * 获取可用模型列表（GET /models）
     * @return 模型 ID 列表
     */
    suspend fun listModels(): Result<List<String>> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 DeepSeek API Key"))
        }

        val baseUrl = AppPreferences.deepSeekBaseUrl
        try {
            val request = Request.Builder()
                .url("$baseUrl/models")
                .addHeader("Accept", "application/json")
                .addHeader("Authorization", "Bearer $apiKey")
                .get()
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                return@withContext Result.failure(
                    Exception("获取模型列表失败 (${response.code}): $responseBody")
                )
            }

            val json = JsonParser.parseString(responseBody).asJsonObject
            val models = json.optArr("data")?.mapNotNull { el ->
                el.takeIf { it.isJsonObject }?.asJsonObject?.optStr("id")
            } ?: emptyList()
            Result.success(models)
        } catch (e: Exception) {
            Result.failure(Exception("获取模型列表失败: ${e.message}"))
        }
    }

    /**
     * 上传文件到 DeepSeek Files API（用于 vision 模型图片识别）
     * @param file 本地图片文件（JPEG/PNG/GIF/WebP，最大 64 MiB）
     * @param expiresSeconds 有效期秒数，3600~2592000（1 小时~30 天）；默认 7 天；传 null 表示永久有效
     * @return UploadFileResult（含 file_id，格式 file-api-...）
     */
    suspend fun uploadFile(
        file: java.io.File,
        expiresSeconds: Int? = 604800
    ): Result<UploadFileResult> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 DeepSeek API Key"))
        }

        val baseUrl = AppPreferences.deepSeekBaseUrl
        try {
            val builder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("purpose", "user_data")
            if (expiresSeconds != null) {
                val secs = expiresSeconds.coerceIn(3600, 2592000)
                builder.addFormDataPart("expires_after[anchor]", "created_at")
                builder.addFormDataPart("expires_after[seconds]", secs.toString())
            }
            val body = builder
                .addFormDataPart("file", file.name, file.asRequestBody("application/octet-stream".toMediaType()))
                .build()

            val request = Request.Builder()
                .url("$baseUrl/files")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(body)
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                return@withContext Result.failure(
                    Exception("上传失败 (${response.code}): $responseBody")
                )
            }

            Result.success(parseFileObject(JsonParser.parseString(responseBody).asJsonObject, file.name))
        } catch (e: IOException) {
            Result.failure(Exception("网络错误: ${e.message}"))
        } catch (e: Exception) {
            Result.failure(Exception("上传失败: ${e.message}"))
        }
    }

    private fun parseFileObject(json: com.google.gson.JsonObject, fallbackName: String): UploadFileResult {
        return UploadFileResult(
            id = json.optStr("id") ?: "",
            filename = json.optStr("filename") ?: fallbackName,
            bytes = json.get("bytes")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: 0L,
            purpose = json.optStr("purpose") ?: "",
            expiresAt = json.get("expires_at")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }
        )
    }

    /**
     * 调用 DeepSeek Chat Completion API（非流式）
     * @param model 指定模型，缺省使用设置中的模型
     */
    suspend fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>? = null,
        model: String? = null
    ): Result<ChatResponse> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 DeepSeek API Key"))
        }

        val baseUrl = AppPreferences.deepSeekBaseUrl
        val requestBody = ChatRequest(
            model = model?.takeIf { it.isNotBlank() } ?: AppPreferences.deepSeekModel,
            messages = messages,
            tools = tools?.takeIf { it.isNotEmpty() }
        )
        val jsonBody = gson.toJson(requestBody)

        try {
            val request = Request.Builder()
                .url("$baseUrl/v1/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .post(jsonBody.toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                return@withContext Result.failure(
                    Exception("API 错误 (${response.code}): $responseBody")
                )
            }

            val json = JsonParser.parseString(responseBody).asJsonObject

            // 注意：所有字段都用空值安全取值——工具调用轮的 assistant 消息常见
            // "content": null / "reasoning_content": null，直接 asString 会抛 JsonNull。
            val choices = json.optArr("choices")?.mapNotNull { choiceEl ->
                val obj = choiceEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val msg = obj.optObj("message") ?: return@mapNotNull null
                val finishReason = obj.optStr("finish_reason")
                val choiceIndex = obj.optInt("index") ?: 0

                // 解析 tool_calls
                val toolCalls = msg.optArr("tool_calls")?.mapNotNull { tc ->
                    val tcObj = tc.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val fn = tcObj.optObj("function") ?: return@mapNotNull null
                    val fnName = fn.optStr("name") ?: return@mapNotNull null
                    ToolCall(
                        id = tcObj.optStr("id") ?: "",
                        type = tcObj.optStr("type") ?: "function",
                        function = ToolFunction(
                            name = fnName,
                            arguments = fn.optStr("arguments") ?: ""
                        )
                    )
                }

                // 提取 reasoning_content
                val reasoning = msg.optStr("reasoning_content")

                Choice(
                    index = choiceIndex,
                    message = ChatMessage(
                        role = msg.optStr("role") ?: "assistant",
                        content = if (msg.get("content")?.isJsonArray == true)
                            "" else msg.optStr("content") ?: "",
                        toolCalls = toolCalls,
                        reasoningContent = reasoning
                    ),
                    finishReason = finishReason
                )
            }?.toList() ?: emptyList()

            val usage = json.optObj("usage")?.let { parseUsage(it) }

            Result.success(ChatResponse(choices = choices, usage = usage))

        } catch (e: IOException) {
            Result.failure(Exception("网络错误: ${e.message}"))
        } catch (e: Exception) {
            Result.failure(Exception("请求失败: ${e.message}"))
        }
    }

    /**
     * 流式调用 DeepSeek Chat Completion API（SSE 流）
     * 通过 Flow 逐 chunk 推送增量内容
     */
    fun chatStream(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>? = null
    ): Flow<StreamEvent> = callbackFlow {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            trySend(StreamEvent.Error(Exception("请先在设置中配置 DeepSeek API Key")))
            close()
            return@callbackFlow
        }

        val baseUrl = AppPreferences.deepSeekBaseUrl
        val requestBody = ChatRequest(
            model = AppPreferences.deepSeekModel,
            messages = messages,
            tools = tools?.takeIf { it.isNotEmpty() },
            stream = true
        )
        val jsonBody = gson.toJson(requestBody)

        try {
            val request = Request.Builder()
                .url("$baseUrl/v1/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "text/event-stream")
                .post(jsonBody.toRequestBody(jsonMediaType))
                .build()

            // 流式专用客户端：思考模型可能几十秒不出字节，默认 120s 读超时会误判超时（流式“无响应”的元凶）
            val streamClient = client.newBuilder()
                .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
            val call = streamClient.newCall(request)
            val response = call.execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: ""
                trySend(StreamEvent.Error(Exception("API 错误 (${response.code}): $errorBody")))
                close()
                return@callbackFlow
            }

            val body = response.body ?: run {
                trySend(StreamEvent.Error(Exception("响应体为空")))
                close()
                return@callbackFlow
            }

            val reader = BufferedReader(InputStreamReader(body.byteStream()))
            var line: String?
            val currentToolCalls = mutableMapOf<Int, MutableMap<String, Any?>>()
            var contentBuffer = StringBuilder()
            var reasoningBuffer = StringBuilder()
            var finalUsage: Usage? = null
            var doneSent = false

            while (reader.readLine().also { line = it } != null) {
                val ln = line ?: continue
                if (!ln.startsWith("data: ")) continue
                val data = ln.removePrefix("data: ")

                // [DONE] 标记
                if (data == "[DONE]") continue

                try {
                    val json = JsonParser.parseString(data).asJsonObject
                    val choices = json.optArr("choices")
                    if (choices == null || choices.size() == 0) {
                        // usage 可能在最后一个非 choices 块中
                        val usageObj = json.optObj("usage")
                        if (usageObj != null) {
                            finalUsage = parseUsage(usageObj)
                        }
                        continue
                    }

                    for (choiceEl in choices) {
                        val choice = choiceEl.asJsonObject
                        val delta = choice.optObj("delta") ?: continue
                        val finishReason = choice.optStr("finish_reason")
                        val index = choice.optInt("index") ?: 0

                        // reasoning_content
                        if (delta.has("reasoning_content") && !delta.get("reasoning_content").isJsonNull) {
                            val r = delta.get("reasoning_content").asString
                            reasoningBuffer.append(r)
                            trySend(StreamEvent.ReasoningDelta(r))
                        }

                        // content delta
                        if (delta.has("content") && !delta.get("content").isJsonNull) {
                            val c = delta.get("content").asString
                            contentBuffer.append(c)
                            trySend(StreamEvent.ContentDelta(c))
                        }

                        // tool_calls delta
                        if (delta.has("tool_calls") && !delta.get("tool_calls").isJsonNull) {
                            val tcArr = delta.optArr("tool_calls") ?: continue
                            for (tcEl in tcArr) {
                                val tcObj = tcEl.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                                val tcIndex = tcObj.optInt("index") ?: 0
                                val tcData = currentToolCalls.getOrPut(tcIndex) { mutableMapOf() }

                                if (tcObj.has("id") && !tcObj.get("id").isJsonNull) {
                                    tcData["id"] = tcObj.get("id").asString
                                }
                                if (tcObj.has("type") && !tcObj.get("type").isJsonNull) {
                                    tcData["type"] = tcObj.get("type").asString
                                }
                                val func = tcObj.optObj("function")
                                if (func != null) {
                                    if (func.has("name") && !func.get("name").isJsonNull) {
                                        val existing = tcData.getOrPut("name") { "" } as String
                                        tcData["name"] = existing + func.get("name").asString
                                    }
                                    if (func.has("arguments") && !func.get("arguments").isJsonNull) {
                                        val existing = tcData.getOrPut("arguments") { "" } as String
                                        tcData["arguments"] = existing + func.get("arguments").asString
                                    }
                                }
                            }
                        }

                        // finish_reason — 该 choice 结束
                        if (finishReason != null) {
                            val fullContent = contentBuffer.toString()
                            val fullReasoning = reasoningBuffer.toString()

                            val toolCalls = if (currentToolCalls.isNotEmpty()) {
                                currentToolCalls.entries.sortedBy { it.key }.map { (_, tcData) ->
                                    ToolCall(
                                        id = tcData["id"] as? String ?: "",
                                        type = tcData["type"] as? String ?: "function",
                                        function = ToolFunction(
                                            name = tcData["name"] as? String ?: "",
                                            arguments = tcData["arguments"] as? String ?: ""
                                        )
                                    )
                                }
                            } else null

                            doneSent = true
                            trySend(StreamEvent.Done(
                                content = fullContent,
                                reasoningContent = fullReasoning,
                                toolCalls = toolCalls,
                                finishReason = finishReason,
                                usage = finalUsage
                            ))
                        }
                    }

                    // 尝试解析 usage（可能在 choices 之后的行）
                    val usageObj = json.optObj("usage")
                    if (usageObj != null) {
                        finalUsage = parseUsage(usageObj)
                    }

                } catch (_: Exception) {
                    // 跳过解析失败的 chunk
                }
            }

            // 流正常结束 — 如果 finish_reason 未触发（某些 API 变体），兜底发送 Done
            if (!doneSent) {
                trySend(StreamEvent.Done(
                    content = contentBuffer.toString(),
                    reasoningContent = reasoningBuffer.toString().ifEmpty { null },
                    toolCalls = if (currentToolCalls.isNotEmpty()) {
                        currentToolCalls.entries.sortedBy { it.key }.map { (_, tcData) ->
                            DeepSeekClient.ToolCall(
                                id = tcData["id"] as? String ?: "",
                                type = tcData["type"] as? String ?: "function",
                                function = DeepSeekClient.ToolFunction(
                                    name = tcData["name"] as? String ?: "",
                                    arguments = tcData["arguments"] as? String ?: ""
                                )
                            )
                        }
                    } else null,
                    finishReason = "stop",
                    usage = finalUsage
                ))
            }
            reader.close()
        } catch (e: IOException) {
            trySend(StreamEvent.Error(Exception("网络错误: ${e.message}")))
        } catch (e: Exception) {
            trySend(StreamEvent.Error(Exception("请求失败: ${e.message}")))
        }
        close()
        awaitClose { }
    }

    /**
     * 解析 usage，兼容两种缓存字段表达：
     * - DeepSeek 原生 prompt_cache_hit_tokens / prompt_cache_miss_tokens
     * - OpenAI 标准 prompt_tokens_details.cached_tokens（miss = prompt - cached）
     * 网关若返回后一种，旧实现会把命中/未命中都读成 0。
     */
    private fun parseUsage(usageObj: com.google.gson.JsonObject): Usage {
        fun intOrNull(key: String): Int? = usageObj.get(key)
            ?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asInt }.getOrNull() }

        val prompt = intOrNull("prompt_tokens") ?: 0
        val completion = intOrNull("completion_tokens") ?: 0
        val total = intOrNull("total_tokens") ?: (prompt + completion)

        val nativeHit = intOrNull("prompt_cache_hit_tokens")
        val nativeMiss = intOrNull("prompt_cache_miss_tokens")
        val cached = usageObj.get("prompt_tokens_details")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("cached_tokens")
            ?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asInt }.getOrNull() }

        // 原生字段存在且有值时优先；缺失或全 0 而 details 有缓存数时回退 OpenAI 口径
        val useNative = (nativeHit != null || nativeMiss != null) &&
            ((nativeHit ?: 0) > 0 || (nativeMiss ?: 0) > 0 || cached == null)
        val hit = if (useNative) nativeHit ?: 0 else cached ?: 0
        val miss = if (useNative) {
            nativeMiss ?: (prompt - hit).coerceAtLeast(0)
        } else {
            (prompt - hit).coerceAtLeast(0)
        }
        return Usage(
            promptTokens = prompt,
            completionTokens = completion,
            totalTokens = total,
            promptCacheHitTokens = hit,
            promptCacheMissTokens = miss,
        )
    }

    /**
     * 流式事件
     */
    sealed class StreamEvent {
        data class ContentDelta(val delta: String) : StreamEvent()
        data class ReasoningDelta(val delta: String) : StreamEvent()
        data class Done(
            val content: String,
            val reasoningContent: String?,
            val toolCalls: List<ToolCall>?,
            val finishReason: String,
            val usage: Usage?
        ) : StreamEvent()
        data class Error(val error: Exception) : StreamEvent()
    }

    /**
     * 查询账户余额
     */
    suspend fun checkBalance(): Result<String> = withContext(Dispatchers.IO) {
        val apiKey = AppPreferences.deepSeekApiKey
        if (apiKey.isBlank()) {
            return@withContext Result.failure(Exception("请先配置 DeepSeek API Key"))
        }
        try {
            val request = Request.Builder()
                .url("https://api.deepseek.com/user/balance")
                .addHeader("Accept", "application/json")
                .addHeader("Authorization", "Bearer $apiKey")
                .get()
                .build()

            val response = client.newCall(request).execute()
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("余额查询失败 (${response.code}): $body"))
            }

            val json = JsonParser.parseString(body).asJsonObject
            val isAvailable = json.get("is_available")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() } ?: false
            val balanceInfos = json.optArr("balance_infos")
            val totalBalance = balanceInfos?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject?.optStr("total_balance") ?: "?"

            Result.success("¥${totalBalance}")
        } catch (e: Exception) {
            Result.failure(Exception("余额查询失败: ${e.message}"))
        }
    }
}
