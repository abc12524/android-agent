package com.androidagent.data.todo

/**
 * 摘要编辑纯逻辑（JVM 可单测，不依赖 Android / Room）：
 *  - 局部替换（old_text 必须唯一匹配）/ 不传 old_text 时追加 new_text
 *  - 版本校验错误码（missing_base_version / bad_request / version_conflict）
 *  - 正文字符上限校验（≤ SUMMARY_MAX_CHARS）
 */
object SummaryOps {

    const val SUMMARY_MAX_CHARS = 60_000
    const val SUMMARY_PAGE_CHARS = 8000
    const val SOURCE_COMPRESS = "compress"
    const val SOURCE_EDIT = "edit"
    /** 本地确定性摘要兜底压缩（未调用 compress_context 时由引擎自动生成） */
    const val SOURCE_LOCAL = "local"

    sealed class EditResult {
        data class Ok(val content: String, val changedAt: Int) : EditResult()
        data class Err(
            val code: String,
            val message: String,
            val extra: Map<String, Any?> = emptyMap()
        ) : EditResult()
    }

    sealed class Validation {
        data class Ok(val content: String) : Validation()
        data class Err(
            val code: String,
            val message: String,
            val extra: Map<String, Any?> = emptyMap()
        ) : Validation()
    }

    /** 校验摘要正文（trim 后非空且不超过上限）。 */
    fun validateSummaryContent(content: String?, maxChars: Int = SUMMARY_MAX_CHARS): Validation {
        val raw = content ?: ""
        val text = raw.trim()
        if (text.isEmpty()) {
            return Validation.Err("empty", "摘要内容不能为空")
        }
        if (maxChars > 0 && text.length > maxChars) {
            return Validation.Err(
                "too_long",
                "摘要超过单份上限 $maxChars 字符（当前 ${text.length}），已拒绝保存；请精简内容或分次提交",
                mapOf("limit" to maxChars, "length" to text.length)
            )
        }
        return Validation.Ok(text)
    }

    /** 校验 base_version 是否等于当前版本。base 为 null/空串 → missing_base_version。 */
    fun checkBaseVersion(baseVersion: Int?, currentVersion: Int): EditResult.Err? {
        if (baseVersion == null) {
            return EditResult.Err("missing_base_version", "需要 base_version（当前版本为 $currentVersion）")
        }
        if (baseVersion != currentVersion) {
            return EditResult.Err(
                "version_conflict",
                "版本冲突：当前版本为 $currentVersion，提交基于版本 $baseVersion",
                mapOf("current_version" to currentVersion)
            )
        }
        return null
    }

    /**
     * 按 shell-tool summary_edit 语义编辑摘要正文：
     *  - oldText 非空：必须在 oldContent 中唯一匹配（0 次 old_text_not_found，多次 old_text_not_unique + matches）；
     *    匹配后替换为 newText（newText=null 表示删除）。
     *  - oldText 为空：需要 newText 非空，追加到末尾（前面补换行，除非已有内容以换行结尾）。
     * 返回新正文与变更位置；不修改旧内容。
     */
    fun applySummaryEdit(
        oldContent: String,
        oldText: String?,
        newText: String?,
        newTextProvided: Boolean = true
    ): EditResult {
        val content = oldContent
        val hasOld = !oldText.isNullOrEmpty()
        val hasNew = newTextProvided && newText != null
        if (!hasOld && (!hasNew || newText.isEmpty())) {
            return EditResult.Err(
                "bad_request",
                "summary_edit 需要 old_text（局部替换）或 new_text（追加）"
            )
        }
        if (hasOld) {
            val oldS = oldText!!
            val count = countOccurrences(content, oldS)
            if (count == 0) {
                return EditResult.Err("old_text_not_found", "old_text 在摘要中未找到")
            }
            if (count > 1) {
                return EditResult.Err(
                    "old_text_not_unique",
                    "old_text 在摘要中匹配到 $count 处，不唯一；请提供更长的唯一片段",
                    mapOf("matches" to count)
                )
            }
            val pos = content.indexOf(oldS)
            val newS = if (newTextProvided) (newText ?: "") else ""
            val newContent = content.replaceFirst(oldS, newS)
            return EditResult.Ok(newContent, pos)
        }
        val newS = newText ?: ""
        val pos = content.length
        val newContent = if (content.trim().isNotEmpty()) {
            val sep = if (content.endsWith("\n")) "" else "\n"
            content + sep + newS
        } else {
            newS
        }
        return EditResult.Ok(newContent, pos)
    }

    /** 按 Python str.count 语义统计不重叠出现次数。 */
    fun countOccurrences(text: String, sub: String): Int {
        if (sub.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val at = text.indexOf(sub, idx)
            if (at < 0) break
            count++
            idx = at + sub.length
        }
        return count
    }

    /** 分页切片：返回 content、next_offset（到尾部为 null）。 */
    data class Page(val content: String, val nextOffset: Int?)

    fun slicePage(fullContent: String, offset: Int, maxChars: Int): Page {
        if (offset < 0 || offset >= fullContent.length) return Page("", null)
        val end = minOf(fullContent.length, offset + maxChars)
        val page = fullContent.substring(offset, end)
        val next = if (end < fullContent.length) end else null
        return Page(page, next)
    }
}
