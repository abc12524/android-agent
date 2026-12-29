package com.androidagent.data.agent

import java.io.File

/**
 * AGENT.md 每会话知识注入纯逻辑（JVM 可单测，不依赖 Android）。
 * 文件位于 <filesDir>/AGENT.md；内容 trim 非空且会话注入历史里还没有 <agent_md> 块时注入一次。
 */
object AgentMd {

    const val AGENT_MD_MAX_CHARS = 16_000
    const val AGENT_MD_OPEN = "<agent_md>"
    const val AGENT_MD_CLOSE = "</agent_md>"
    const val FILE_NAME = "AGENT.md"

    private val tagRe = Regex("</?(?:agent_md|system-reminder)(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)

    fun fileIn(filesDir: File): File = File(filesDir, FILE_NAME)

    /** 正文里夹带的 agent_md / system-reminder 字面标签转义为实体，避免破坏块结构与去重。 */
    fun escapeTags(text: String): String =
        tagRe.replace(text) { m -> m.value.replace("<", "&lt;").replace(">", "&gt;") }

    /**
     * 由 AGENT.md 原始正文构造 <agent_md> 块：
     *  - 文件为空/纯空白返回 null；
     *  - 超 maxChars（>0 时）截断并在块内附注；
     *  - 字面标签转义。
     */
    fun buildAgentMdBlock(rawText: String?, maxChars: Int = AGENT_MD_MAX_CHARS): String? {
        var text = escapeTags(rawText ?: "").trim()
        if (text.isEmpty()) return null
        if (maxChars > 0 && text.length > maxChars) {
            val total = text.length
            val note = "\n…（AGENT.md 内容过长，已截断：仅保留前 $maxChars / $total 字符）"
            val shortNote = "…（已截断）"
            text = when {
                maxChars > note.length + 5 -> text.take(maxChars - note.length) + note
                maxChars > shortNote.length -> text.take(maxChars - shortNote.length) + shortNote
                else -> text.take(maxChars)
            }
        }
        return "$AGENT_MD_OPEN\n$text\n$AGENT_MD_CLOSE"
    }

    /**
     * 每会话只取一次 AGENT.md 块：已注入（任意注入内容含 <agent_md>）或文件不存在/为空返回 null。
     * 读取失败静默返回 null。
     */
    fun takeAgentMdBlock(
        file: File,
        injectedContents: List<String>,
        maxChars: Int = AGENT_MD_MAX_CHARS
    ): String? {
        if (injectedContents.any { it.contains(AGENT_MD_OPEN) }) return null
        val raw = try {
            if (!file.isFile) return null
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        return buildAgentMdBlock(raw, maxChars)
    }

    /** 读取编辑器内容（文件不存在返回空串）。 */
    fun readForEdit(file: File): String = try {
        if (file.isFile) file.readText(Charsets.UTF_8) else ""
    } catch (_: Exception) {
        ""
    }

    /** 保存编辑器内容（空内容也写入；自动建目录）。 */
    fun writeFromEdit(file: File, content: String): Boolean = try {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        file.writeText(content, Charsets.UTF_8)
        true
    } catch (_: Exception) {
        false
    }
}
