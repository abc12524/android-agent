package com.androidagent.ui.chat

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** [clipLines] 的结果：截断后的文本 + 总行数 / 是否截断 / 隐藏行数 */
data class ClipResult(
    val text: String,
    val totalLines: Int,
    val clipped: Boolean,
    val hiddenLines: Int,
)

private val PrettyGson = GsonBuilder()
    .setPrettyPrinting()
    .disableHtmlEscaping()
    .create()

/**
 * 合法 JSON 对象/数组 → 2 空格缩进的 pretty JSON；非 JSON（或空白）原样返回。
 */
fun prettyJson(text: String): String {
    if (text.isBlank()) return text
    return try {
        val element = JsonParser.parseString(text)
        if (element is JsonObject || element is JsonArray) {
            PrettyGson.toJson(element)
        } else {
            text
        }
    } catch (_: Exception) {
        text
    }
}

/**
 * 工具调用参数 → 展示文本：
 * 空 / 空对象 → ""；合法 JSON 对象/数组 → pretty JSON；非法 JSON 原样返回。
 */
fun formatToolArgs(argsJson: String): String {
    val trimmed = argsJson.trim()
    if (trimmed.isEmpty()) return ""
    return try {
        val element = JsonParser.parseString(trimmed)
        when {
            element is JsonObject && element.entrySet().isEmpty() -> ""
            element is JsonObject || element is JsonArray -> PrettyGson.toJson(element)
            else -> argsJson
        }
    } catch (_: Exception) {
        argsJson
    }
}

/**
 * 按行截断文本（默认最多 20 行）：
 * - `\r\n` / `\r` 统一为 `\n`；
 * - 末尾换行不额外算一行；
 * - 空串 → 0 行；超过 [maxLines] 时只保留前 [maxLines] 行并返回 clipped/hiddenLines。
 */
fun clipLines(text: String, maxLines: Int = 20): ClipResult {
    val limit = maxLines.coerceAtLeast(0)
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    if (normalized.isEmpty()) return ClipResult("", 0, false, 0)
    val lines = normalized.split("\n").let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    val total = lines.size
    if (total <= limit) {
        return ClipResult(normalized, total, false, 0)
    }
    return ClipResult(
        text = lines.take(limit).joinToString("\n"),
        totalLines = total,
        clipped = true,
        hiddenLines = total - limit,
    )
}
