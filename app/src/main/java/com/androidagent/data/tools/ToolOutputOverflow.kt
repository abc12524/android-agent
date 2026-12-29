package com.androidagent.data.tools

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 大工具输出落盘纯逻辑（JVM 可单测，不依赖 Android / Room / org.json）。
 * 目录固定为 <outputDir>/<UTC yyyy-MM-dd>/cmd_<hash>.txt；hash 由内容派生，
 * 不含任何用户命令原文。结果文本总长度不超过 maxChars。
 */
object ToolOutputOverflow {

    const val DEFAULT_KEEP_DAYS = 7
    const val DEFAULT_MAX_CHARS = 20_000
    private val DATE_DIR_RE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val HASH_LEN = 16

    data class OverflowResult(
        val output: String,
        val path: String? = null,
        val written: Boolean = false
    )

    fun todayUtc(): LocalDate = LocalDate.now(ZoneOffset.UTC)

    /** 清理超过 keepDays 的日期目录（best-effort，忽略不可解析/非日期目录）。 */
    fun cleanupExpiredDateDirs(
        outputDir: File,
        keepDays: Int = DEFAULT_KEEP_DAYS,
        today: LocalDate = todayUtc()
    ): Int {
        val dirs = outputDir.listFiles() ?: return 0
        var removed = 0
        for (f in dirs) {
            if (!f.isDirectory) continue
            if (!DATE_DIR_RE.matches(f.name)) continue
            val date = try {
                LocalDate.parse(f.name, DATE_FMT)
            } catch (_: Exception) {
                continue
            }
            val ageDays = ChronoUnit.DAYS.between(date, today)
            if (ageDays > keepDays) {
                try {
                    if (f.deleteRecursively()) removed++
                } catch (_: Exception) {
                    // best-effort
                }
            }
        }
        return removed
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    /** 原子写入完整原文（先写 .tmp 再 rename）；失败返回 null。 */
    private fun writeOverflowFile(dir: File, name: String, content: String): File? {
        return try {
            if (!dir.exists() && !dir.mkdirs()) return null
            val target = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (tmp.renameTo(target)) {
                return target
            }
            // rename 失败时尝试覆盖写入；仍失败则清理临时文件
            tmp.delete()
            target.writeText(content, Charsets.UTF_8)
            target
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 统一处理工具输出溢出：
     *  1) 超 maxChars 且开启时全文原子落盘，并清理过期日期目录；
     *  2) 返回文本截断到 ≤ maxChars，末尾附 sed 提示；若为合法 JSON 对象则顶层加 overflow_path；
     *  3) 落盘失败静默降级返回原文（不抛异常）。
     */
    fun handle(
        output: String,
        outputDir: File,
        maxChars: Int = DEFAULT_MAX_CHARS,
        enabled: Boolean = true,
        keepDays: Int = DEFAULT_KEEP_DAYS,
        today: LocalDate = todayUtc()
    ): OverflowResult {
        if (!enabled || maxChars <= 0 || output.length <= maxChars) {
            return OverflowResult(output)
        }
        cleanupExpiredDateDirs(outputDir, keepDays, today)

        val dayDir = File(outputDir, today.format(DATE_FMT))
        val hash = sha256Hex(output).take(HASH_LEN)
        val saved = writeOverflowFile(dayDir, "cmd_$hash.txt", output)
            ?: return OverflowResult(output)
        val path = saved.absolutePath
        val hint = "[完整输出已存: $path；用 sed -n '1,200p' $path 查看]"

        // 合法 JSON 对象：顶层加 overflow_path
        val json = tryParseJsonObject(output)
        if (json != null) {
            val augmented = buildJsonWithOverflowPath(json, path, maxChars)
            if (augmented != null) {
                return OverflowResult(augmented, path, true)
            }
            // JSON 太大连压缩后的 overflow_path 外壳都放不下：退回极短路径提示
            return OverflowResult(shortPathHint(path, maxChars), path, true)
        }

        return OverflowResult(truncateWithHint(output, hint, path, maxChars), path, true)
    }

    private fun tryParseJsonObject(text: String): JsonObject? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val el = JsonParser.parseString(trimmed)
            if (el.isJsonObject) el.asJsonObject else null
        } catch (_: Exception) {
            null
        }
    }

    private fun truncateWithHint(output: String, hint: String, path: String, maxChars: Int): String {
        // 预算包含提示本身：body + "\n" + hint ≤ maxChars
        val bodyLimit = maxChars - hint.length - 1
        if (bodyLimit >= 20) {
            val body = truncateHeadTail(output, bodyLimit)
            val text = body + "\n" + hint
            if (text.length <= maxChars) return text
        }
        // 提示太长：尝试极短提示
        val shortHint = "…[溢出: $path]"
        val shortBodyLimit = maxChars - shortHint.length - 1
        if (shortBodyLimit >= 1) {
            val body = truncateHeadTail(output, shortBodyLimit)
            val text = body + "\n" + shortHint
            if (text.length <= maxChars) return text
        }
        return shortPathHint(path, maxChars)
    }

    private fun shortPathHint(path: String, maxChars: Int): String {
        val shortHint = "[溢出: $path]"
        if (shortHint.length <= maxChars) return shortHint
        return path.take(maxChars)
    }

    /**
     * 在 JSON 对象顶层加 overflow_path。加完未超预算则直接返回；
     * 超预算则构造仍含 overflow_path 的紧凑 JSON（truncated + preview），保证 ≤ maxChars。
     */
    private fun buildJsonWithOverflowPath(obj: JsonObject, path: String, maxChars: Int): String? {
        val copy = obj.deepCopy()
        copy.addProperty("overflow_path", path)
        val gson = Gson()
        val full = gson.toJson(copy)
        if (full.length <= maxChars) return full

        // 构造精简外壳：保留 overflow_path + 截断预览，尽量保留原内容前缀
        val base = linkedMapOf<String, Any>(
            "overflow_path" to path,
            "truncated" to true,
            "preview" to ""
        )
        val emptySerialized = gson.toJson(base)
        if (emptySerialized.length > maxChars) return null
        // preview 的 JSON 转义会膨胀；迭代收缩直到序列化长度不超预算
        var budget = maxChars - emptySerialized.length
        var preview = if (budget > 0) truncateHeadTail(obj.toString(), budget) else ""
        var serialized = gson.toJson(base + mapOf("preview" to preview))
        var guard = 0
        while (serialized.length > maxChars && preview.isNotEmpty() && guard < 20) {
            val over = serialized.length - maxChars
            val nextBudget = maxOf(0, preview.length - over - 1)
            preview = if (nextBudget <= 0) "" else preview.take(nextBudget)
            serialized = gson.toJson(base + mapOf("preview" to preview))
            guard++
        }
        if (serialized.length <= maxChars) return serialized
        // 最后退化到只有 overflow_path 的 JSON
        val minimal = gson.toJson(mapOf("overflow_path" to path))
        return if (minimal.length <= maxChars) minimal else null
    }

    /** 与 ContextCompression.truncateHeadTail 相同策略的保头保尾截断（避免纯逻辑层跨包耦合）。 */
    internal fun truncateHeadTail(text: String, maxChars: Int, tailChars: Int = 800): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        val marker = "\n…（输出过长，已截断，原 ${text.length} 字符，保留头尾）\n"
        if (maxChars <= marker.length + 2) return text.take(maxChars)
        val avail = maxChars - marker.length
        var tail = minOf(maxOf(0, tailChars), avail / 2)
        var head = avail - tail
        if (head < 1) {
            head = 1
            tail = avail - head
        }
        return if (tail > 0) text.take(head) + marker + text.takeLast(tail) else text.take(head) + marker
    }
}
