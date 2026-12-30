package com.androidagent.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidagent.data.model.Message
import com.androidagent.ui.theme.AppRadii
import com.androidagent.ui.theme.LocalTerminalPalette
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

// ==================== 思考流：数据分组 ====================

internal enum class StepKind { THINK, TOOL }

/** script skill 的一次写操作（create / add / edit / delete）结果 */
internal data class ScriptEdit(
    val file: String,
    val action: String,
    val diff: String,
    val added: Int,
    val removed: Int,
    val dryRun: Boolean,
)

/** 思考流中的一步：思维链文本，或一次工具调用 */
internal data class TraceStep(
    val kind: StepKind,
    val text: String = "",
    val callId: String? = null,
    val toolName: String? = null,
    val title: String = "",
    val command: String = "",
    val body: String = "",
    val argsJson: String = "",
    val resultJson: String = "",
    val running: Boolean = false,
    val failed: Boolean = false,
    val edit: ScriptEdit? = null,
)

internal sealed class StreamItem {
    data class Bubble(val msg: Message) : StreamItem()
    data class Trace(
        val key: Long,
        val steps: List<TraceStep>,
        val media: List<Message>,
    ) : StreamItem()
}

private data class PendingCall(val id: String?, val name: String, val args: String)

/**
 * 把消息序列折叠成「气泡 + 思考流」：
 * 一次回答里的思维链、工具调用与工具结果都并入同一条思考流，正文单独成气泡。
 */
internal fun groupStreamItems(messages: List<Message>): List<StreamItem> {
    val out = mutableListOf<StreamItem>()
    var steps = mutableListOf<TraceStep>()
    var media = mutableListOf<Message>()
    var traceKey = 0L

    fun flush() {
        if (steps.isNotEmpty()) {
            // 未落到结果的步骤（异常中断）标记为结束，避免一直显示「执行中」
            val sealed = steps.map { s ->
                if (s.running) s.copy(running = false, body = s.body.ifBlank { "(未执行)" }) else s
            }
            out.add(StreamItem.Trace(traceKey, sealed, media.toList()))
        }
        steps = mutableListOf()
        media = mutableListOf()
        traceKey = 0L
    }

    fun begin(id: Long) {
        if (traceKey == 0L) traceKey = id
    }

    for (m in messages) {
        when (m.role) {
            "assistant" -> {
                val calls = parseToolCalls(m.toolCalls)
                val think = m.reasoningContent.orEmpty().trim()
                val content = m.content.trim()

                if (think.isNotBlank()) {
                    begin(m.id)
                    steps += TraceStep(kind = StepKind.THINK, text = think)
                }
                if (calls.isNotEmpty()) {
                    begin(m.id)
                    // 工具调用轮里的旁白也算思考内容
                    if (content.isNotBlank()) {
                        steps += TraceStep(kind = StepKind.THINK, text = content)
                    }
                    calls.forEach { steps += pendingStep(it) }
                } else if (content.isNotBlank()) {
                    flush()
                    out += StreamItem.Bubble(m)
                }
            }

            "tool" -> {
                begin(m.id)
                applyToolResult(steps, m)
                media += m
            }

            else -> {
                flush()
                out += StreamItem.Bubble(m)
            }
        }
    }
    flush()
    return out
}

private fun parseToolCalls(json: String?): List<PendingCall> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val fn = o.optJSONObject("function") ?: return@mapNotNull null
            val name = fn.optString("name")
            if (name.isBlank()) null else PendingCall(
                id = o.optString("id").takeIf { it.isNotBlank() },
                name = name,
                args = fn.optString("arguments", ""),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun parseJson(json: String?): JSONObject? = try {
    if (json.isNullOrBlank()) null else JSONObject(json)
} catch (_: Exception) {
    null
}

private fun argsOf(json: String?): JSONObject? = parseJson(json)

private fun paramsOf(args: JSONObject?): JSONObject? = args?.optJSONObject("params") ?: args

private fun actionOf(args: JSONObject?): String = args?.optString("action").orEmpty()

private val SCRIPT_WRITE_ACTIONS = setOf("create", "add", "edit", "delete")

private fun isScriptCall(args: JSONObject?): Boolean = args?.optString("action") == "script"

private fun scriptAction(args: JSONObject?): String =
    args?.optJSONObject("params")?.optString("action").orEmpty()

private fun isScriptEdit(args: JSONObject?): Boolean =
    isScriptCall(args) && scriptAction(args) in SCRIPT_WRITE_ACTIONS

private fun scriptFile(args: JSONObject?): String {
    val p = args?.optJSONObject("params") ?: return ""
    return p.optString("file_path").ifBlank { p.optString("url") }
}

private fun toolTitle(name: String, args: JSONObject?, isEdit: Boolean = false): String {
    val action = actionOf(args)
    if (isEdit || isScriptCall(args)) {
        val act = scriptAction(args)
        return if (act.isBlank()) "Script" else "Script · $act"
    }
    return when (name) {
        "system_tool" -> when (action) {
            "shell" -> "Shell"
            "python" -> "Python"
            "ssh" -> "SSH"
            else -> if (action.isBlank()) name else "System · $action"
        }
        "phone_tool" -> if (action.isBlank()) "Phone" else "Phone · $action"
        "skill" -> if (action.isBlank()) "Skill" else "Skill · $action"
        "skill_hub" -> if (action.isBlank()) "Skill Hub" else "Skill Hub · $action"
        else -> if (action.isBlank()) name else "$name · $action"
    }
}

private fun commandOf(name: String, args: JSONObject?): String {
    if (name != "system_tool") return ""
    val action = actionOf(args)
    val p = paramsOf(args) ?: return ""
    return when (action) {
        "shell" -> p.optString("command")
        "ssh" -> if (p.optString("action", "exec") == "exec" || p.optString("action").isBlank()) {
            p.optString("command")
        } else ""
        "python" -> when (p.optString("mode")) {
            "script" -> "python ${p.optString("script_path")}"
            "pip" -> "pip install ${p.optString("packages")}"
            "code" -> p.optString("code")
            else -> ""
        }
        else -> ""
    }
}

private fun pendingStep(c: PendingCall): TraceStep {
    val args = argsOf(c.args)
    val script = isScriptCall(args)
    return TraceStep(
        kind = StepKind.TOOL,
        callId = c.id,
        toolName = c.name,
        title = toolTitle(c.name, args, script),
        command = when {
            isScriptEdit(args) -> scriptFile(args)
            script -> ""
            else -> commandOf(c.name, args)
        },
        argsJson = c.args,
        running = true,
    )
}

private fun applyToolResult(steps: MutableList<TraceStep>, m: Message) {
    val argsJson = m.toolArgs
        ?.takeIf { it.isNotBlank() }
        ?: steps.firstOrNull { it.running && it.toolName == m.toolName }?.argsJson
        ?: ""
    val args = argsOf(argsJson)
    val script = isScriptCall(args)
    val edit = if (script) buildScriptEdit(args, m.content) else null
    val failed = resultFailed(m.content)
    val step = TraceStep(
        kind = StepKind.TOOL,
        callId = m.toolCallId,
        toolName = m.toolName,
        title = toolTitle(m.toolName.orEmpty(), args, script),
        command = when {
            isScriptEdit(args) -> scriptFile(args)
            script -> ""
            else -> commandOf(m.toolName.orEmpty(), args)
        },
        body = resultBody(m.content),
        argsJson = argsJson,
        resultJson = m.content,
        running = false,
        failed = failed,
        edit = edit,
    )
    val byCall = m.toolCallId?.let { id -> steps.indexOfFirst { it.callId == id } } ?: -1
    val byName = steps.indexOfFirst { it.running && it.toolName == m.toolName }
    val idx = when {
        byCall >= 0 -> byCall
        byName >= 0 -> byName
        else -> -1
    }
    if (idx >= 0) steps[idx] = step else steps += step
}

private fun resultFailed(content: String): Boolean {
    val o = parseJson(content) ?: return false
    if (o.has("error")) return true
    if (o.optString("status") == "error") return true
    if (o.has("success") && !o.optBoolean("success")) return true
    if (o.has("exit_code") && o.optInt("exit_code") != 0) return true
    return false
}

/** 工具结果 → 展示文本：解包 shell/python 的 output、skill 信封的 result 等 */
private fun resultBody(content: String): String {
    val o = parseJson(content) ?: return content
    if (o.has("error")) {
        return o.optString("error").ifBlank { content }
    }
    if (o.optString("status") == "error") {
        val msg = o.optString("message").ifBlank { o.optString("error") }
        return msg.ifBlank { content }
    }
    if (o.has("output")) {
        val out = o.optString("output")
        val code = if (o.has("exit_code")) o.optInt("exit_code") else 0
        return if (code != 0) "$out\n(exit $code)" else out
    }
    if (o.has("result")) {
        val r = o.opt("result")
        return when {
            r is String -> r
            r is JSONObject -> r.toString(2)
            r is JSONArray -> r.toString(2)
            r != null -> r.toString()
            else -> ""
        }
    }
    return if (o.length() > 0) o.toString(2) else content
}

private fun buildScriptEdit(args: JSONObject?, content: String): ScriptEdit? {
    val p = args?.optJSONObject("params") ?: return null
    val act = p.optString("action")
    if (act !in SCRIPT_WRITE_ACTIONS) return null
    val env = parseJson(content) ?: return null
    val res = env.optJSONObject("result") ?: env
    val file = res.optString("file").ifBlank {
        p.optString("file_path").ifBlank { p.optString("url") }
    }
    val diff = res.optString("diff")
    if (diff.isBlank() && act != "create") return null
    var added = 0
    var removed = 0
    diff.lineSequence().forEach { line ->
        if (line.startsWith("+") && !line.startsWith("+++")) added++
        if (line.startsWith("-") && !line.startsWith("---")) removed++
    }
    return ScriptEdit(
        file = file,
        action = res.optString("action").ifBlank { act },
        diff = diff,
        added = added,
        removed = removed,
        dryRun = res.optBoolean("dry_run"),
    )
}

// ==================== 思考流：渲染 ====================

/** 新版会话列表：思考流 + 正文 + 流式占位 + token 统计 */
@Composable
internal fun StreamChatList(
    state: ChatUiState,
    listState: LazyListState,
    streaming: () -> StreamingDisplay,
    onDeferredChange: (Boolean) -> Unit,
) {
    val display = state.messages.filter { msg ->
        val injected = msg.role == Message.ROLE_INJECT ||
            (msg.role == "user" && msg.content.startsWith("[自动检索的候选记忆"))
        val isWarning = msg.role == Message.ROLE_INJECT && msg.content.contains("<user_warning>")
        msg.role != "system" && (!injected || state.showInjected || isWarning)
    }
    val streamItems = remember(display) { groupStreamItems(display) }
    // 正在执行的工具（已发起 tool_call 但还没拿到结果）：用于流式占位提示 + 耗时计时
    val running = remember(display) { runningTool(display) }
    var waitingSeconds by remember { mutableStateOf(0L) }
    LaunchedEffect(running?.label, running?.sinceMs) {
        val r = running
        if (r == null) {
            waitingSeconds = 0L
            return@LaunchedEffect
        }
        while (true) {
            waitingSeconds = ((System.currentTimeMillis() - r.sinceMs) / 1000L).coerceAtLeast(0L)
            delay(500L)
        }
    }

    LaunchedEffect(streamItems.size, state.isLoading) {
        if (!state.isLoading && streamItems.isNotEmpty()) {
            listState.animateScrollToItem(streamItems.lastIndex)
        }
    }
    // 滚动协调：用户上滑离开底部挂起流式刷新；底部带内才自动跟随流式输出
    StreamingScrollCoordinator(
        listState = listState,
        isLoading = state.isLoading,
        targetIndex = streamItems.size,
        streamLength = { streaming().let { it.content.length + it.reasoning.length } },
        onDeferredChange = onDeferredChange,
    )

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 4.dp),
    ) {
        items(streamItems.size, key = { index ->
            when (val it = streamItems[index]) {
                is StreamItem.Bubble -> it.msg.id
                // 思考流起始消息可能与某条正文同 id（如只有思维链、无工具调用的回复），
                // 加前缀避免 LazyColumn key 重复导致闪退。
                is StreamItem.Trace -> "trace-${it.key}"
            }
        }) { index ->
            when (val it = streamItems[index]) {
                is StreamItem.Bubble -> SelectionContainer {
                    MessageBubble(it.msg, suppressReasoning = true)
                }
                is StreamItem.Trace -> ThinkingTrace(
                    steps = it.steps,
                    media = it.media,
                    showReasoning = state.showReasoning,
                    showToolCalls = state.showToolCalls,
                    showToolEdit = state.showToolEdit,
                )
            }
        }

        if (state.isLoading) {
            item(key = "streaming") {
                // 在 item 作用域读取独立流式状态：每拍只重组流式块，不牵连整页
                val s = streaming()
                StreamingTraceBlock(
                    content = s.content,
                    reasoning = s.reasoning,
                    showReasoning = state.showReasoning,
                    runningTool = running?.label,
                    waitingSeconds = waitingSeconds,
                )
            }
        }

        if (state.lastUsage != null) {
            item(key = "token_footer") {
                TokenFooter(
                    cacheHit = state.cacheHitTokens,
                    cacheMiss = state.cacheMissTokens,
                    sessionOut = state.completionTokens,
                    costHit = state.costHit,
                    costMiss = state.costMiss,
                    costOut = state.costOut,
                    family = state.modelName.ifBlank { state.modelFamily },
                    balance = state.balance,
                    contextUsed = state.contextUsed,
                    contextLimit = state.contextLimit,
                )
            }
        }
    }
}

/**
 * 流式滚动协调（对齐 kelivo 的滚动门控）：
 *  - 用户滚动且离开底部带（>24dp）：挂起流式刷新（回调 true），平滑器在后台照常推进；
 *  - 回到底部带内或停止滚动静置 160ms：恢复刷新（回调 false），直接应用当前进度；
 *  - 流式内容增长时只在底部带内自动跟随滚到底，用户上滑查看历史不会被拽回。
 */
@Composable
internal fun StreamingScrollCoordinator(
    listState: LazyListState,
    isLoading: Boolean,
    targetIndex: Int,
    streamLength: () -> Int,
    onDeferredChange: (Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val tolerance = with(density) { 24.dp.toPx() }
    val nearBottom by remember(listState, tolerance) {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) return@derivedStateOf true
            val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            last.index >= total - 1 &&
                (last.offset + last.size - info.viewportEndOffset) <= tolerance
        }
    }
    val scrolling by remember(listState) {
        derivedStateOf { listState.isScrollInProgress }
    }
    val holdDefer = scrolling && !nearBottom
    LaunchedEffect(isLoading, holdDefer) {
        if (!isLoading) {
            onDeferredChange(false)
            return@LaunchedEffect
        }
        if (holdDefer) {
            onDeferredChange(true)
        } else {
            delay(160)
            onDeferredChange(false)
        }
    }
    // 在独立作用域读取流式长度：仅本协调器随长度重组
    val len = streamLength()
    LaunchedEffect(len, isLoading, nearBottom) {
        if (isLoading && len > 0 && nearBottom) {
            listState.scrollToItem(targetIndex)
        }
    }
}

/**
 * 思考流：思维链为浅灰正文（无框），工具结果为可折叠的终端/代码块，
 * script 写操作在有开关时渲染成 diff 编辑视图。
 */
@Composable
internal fun ThinkingTrace(
    steps: List<TraceStep>,
    media: List<Message> = emptyList(),
    showReasoning: Boolean = true,
    showToolCalls: Boolean = true,
    showToolEdit: Boolean = true,
) {
    val visible = steps.filter { step ->
        when (step.kind) {
            StepKind.THINK -> showReasoning
            StepKind.TOOL -> showToolCalls
        }
    }
    if (visible.isEmpty()) return

    val p = LocalTerminalPalette.current
    var expanded by rememberSaveable { mutableStateOf(true) }
    val toolCount = visible.count { it.kind == StepKind.TOOL }
    val header = if (toolCount > 0) "思考过程 · $toolCount 次工具调用" else "思考过程"

    Column(Modifier.fillMaxWidth()) {
        // 思考折叠头：▸ 收起 / ▾ 展开，等宽灰字（对齐 ev_reasoning_header 的移动端形态）
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AppRadii.terminalSmall)
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (expanded) "▾ " else "▸ ") + header,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = p.muted,
            )
        }

        if (!expanded) return@Column

        // 循环内必须给每个工具块独立的 composition key，否则 rememberSaveable
        // 会生成重复 key，多步工具调用时直接抛异常闪退。
        visible.forEachIndexed { index, step ->
            when (step.kind) {
                StepKind.THINK -> ThinkText(step.text)
                StepKind.TOOL -> key(step.callId ?: "tool-$index") {
                    ToolBlock(step, showToolEdit)
                }
            }
        }

        if (showToolCalls && media.isNotEmpty()) {
            val parsed = media.map { MediaParser.parse(it.content) }
            val images = parsed.flatMap { it.images }
            val audios = parsed.flatMap { it.audios }
            if (images.isNotEmpty() || audios.isNotEmpty()) {
                Column(
                    Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    images.forEach { item ->
                        MediaImage(
                            source = item.source,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    }
                    audios.forEach { item ->
                        AudioAttachmentPlayer(source = item.source, label = item.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkText(text: String) {
    if (text.isBlank()) return
    val p = LocalTerminalPalette.current
    SelectionContainer {
        Text(
            text = text,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            fontFamily = FontFamily.Monospace,
            fontStyle = FontStyle.Italic,
            color = p.muted,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
    }
}

@Composable
private fun ToolBlock(step: TraceStep, showToolEdit: Boolean) {
    val p = LocalTerminalPalette.current
    var expanded by rememberSaveable(step.callId ?: step.title) { mutableStateOf(true) }
    var detail by remember { mutableStateOf(false) }
    val borderColor = if (step.failed) p.err else p.panelBorder

    // 工具调用 = shell-tool/events.py 的 _tool_panel：圆角边框面板、标题左对齐 ▸ 工具名、
    // 右下状态徽标（✓ 完成 绿 / ✗ 失败 红并让描边变红）。
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
            .animateContentSize(tween(160)),
        shape = AppRadii.panel,
        color = p.elevated,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(AppRadii.terminalSmall)
                        .clickable { expanded = !expanded }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (expanded) "▾ " else "▸ ") + step.title,
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = p.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "详情",
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = p.muted,
                    modifier = Modifier
                        .clip(AppRadii.terminalSmall)
                        .clickable { detail = true }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(4.dp))
                ToolStatusBadge(step)
            }

            if (expanded) {
                Spacer(Modifier.height(6.dp))
                val edit = step.edit
                if (edit != null && showToolEdit) {
                    ScriptDiffView(edit, step.body)
                } else {
                    TerminalView(step)
                }
            }
        }
    }

    if (detail) {
        val title = step.toolName
            ?.takeIf { it.isNotBlank() }
            ?.let { "工具调用: $it" }
            ?: step.title
        val body = buildString {
            val args = formatToolArgs(step.argsJson)
            if (args.isNotBlank()) {
                append("参数:\n").append(args).append("\n\n")
            }
            append("结果:\n").append(step.resultJson.ifBlank { step.body })
        }
        DetailSheet(title = title, body = body, onDismiss = { detail = false })
    }
}

/** 工具面板右下/标题右侧状态徽标：… 运行中 / ✓ 完成 / ✗ 失败 */
@Composable
private fun ToolStatusBadge(step: TraceStep) {
    val p = LocalTerminalPalette.current
    when {
        step.running -> {
            val transition = rememberInfiniteTransition(label = "toolRunning")
            val alpha by transition.animateFloat(
                initialValue = 0.35f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
                label = "dotAlpha",
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(p.warn.copy(alpha = alpha)))
                Spacer(Modifier.width(4.dp))
                Text(
                    "… 运行中",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = p.warn.copy(alpha = alpha),
                )
            }
        }
        step.failed -> Text(
            "✗ 失败",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = p.err,
        )
        else -> Text(
            "✓ 完成",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = p.ok,
        )
    }
}

/** 分区小标签：等宽小号灰字（对齐终端 _section 风格） */
@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    val p = LocalTerminalPalette.current
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.5.sp,
        lineHeight = 15.sp,
        color = p.muted,
        modifier = modifier,
    )
}

/**
 * 可截断文本块：默认只显示前 20 行，下方提示「… 还有 N 行（点击展开）」，
 * 点击原地展开完整内容；再点收起。展开状态由 [stateKey] 独立保存。
 */
@Composable
private fun ClippedBlock(
    text: String,
    stateKey: String,
    color: Color,
    fontSize: androidx.compose.ui.unit.TextUnit = 12.sp,
    lineHeight: androidx.compose.ui.unit.TextUnit = 18.sp,
) {
    val p = LocalTerminalPalette.current
    // 以 stateKey 作为 inputs 走位置作用域（自定义 key 已废弃）；同一面板内参数/结果各自独立
    var expanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    val clipped = remember(text) { clipLines(text, 20) }
    val shown = if (expanded || !clipped.clipped) {
        text.replace("\r\n", "\n").replace('\r', '\n')
    } else {
        clipped.text
    }
    Text(
        shown,
        fontFamily = FontFamily.Monospace,
        fontSize = fontSize,
        lineHeight = lineHeight,
        color = color,
        modifier = Modifier.fillMaxWidth(),
    )
    if (clipped.clipped) {
        val hint = if (expanded) {
            "… 收起"
        } else {
            "… 还有 ${clipped.hiddenLines} 行（点击展开）"
        }
        Text(
            hint,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = p.accent,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                .clip(AppRadii.terminalSmall)
                .clickable { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun TerminalView(step: TraceStep) {
    val p = LocalTerminalPalette.current
    val stateKeyBase = step.callId ?: step.title
    val argsText = remember(step.argsJson) { formatToolArgs(step.argsJson) }
    val hasArgs = argsText.isNotBlank()
    val hasCommand = step.command.isNotBlank()

    SelectionContainer {
        Column(Modifier.fillMaxWidth()) {
            // ---- 参数区（无参数且无命令时不显示） ----
            if (hasArgs || hasCommand) {
                SectionLabel("参数")
                Spacer(Modifier.height(3.dp))
                if (hasCommand) {
                    Row(Modifier.padding(bottom = if (hasArgs) 4.dp else 0.dp)) {
                        Text(
                            "$",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.accent,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            step.command,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = p.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (hasArgs) {
                    ClippedBlock(
                        text = argsText,
                        stateKey = "$stateKeyBase-args",
                        color = p.textSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            // ---- 结果区 ----
            SectionLabel("结果")
            Spacer(Modifier.height(3.dp))
            when {
                step.running && step.body.isBlank() -> Text(
                    "… 运行中",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = p.warn,
                )
                step.body.isBlank() -> Text(
                    "（空）",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = p.muted,
                )
                else -> ClippedBlock(
                    text = step.body,
                    stateKey = "$stateKeyBase-result",
                    color = p.text,
                )
            }
        }
    }
}

@Composable
private fun ScriptDiffView(edit: ScriptEdit, fallbackBody: String) {
    val p = LocalTerminalPalette.current
    var full by rememberSaveable(edit.file + edit.action) { mutableStateOf(false) }
    val lines = remember(edit.diff) { edit.diff.lines().filter { it.isNotBlank() } }
    // script 编辑 diff 放宽到 30 行（对齐 _RESULT_DIFF_MAX_LINES）
    val limit = 30

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                edit.file.ifBlank { "(未命名文件)" },
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = p.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (edit.added > 0) {
                Text("+${edit.added}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = p.ok)
            }
            if (edit.removed > 0) {
                Spacer(Modifier.width(4.dp))
                Text("−${edit.removed}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = p.err)
            }
            if (edit.dryRun) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "预览",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = p.warn,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .border(1.dp, p.border, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }

        if (lines.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (edit.action == "create") {
                    (if (edit.dryRun) "将创建 " else "已创建 ") + edit.file
                } else {
                    fallbackBody.ifBlank { "已${edit.action}" }
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = p.textSecondary,
            )
        } else {
            Spacer(Modifier.height(4.dp))
            SelectionContainer {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(AppRadii.terminalSmall)
                        .border(1.dp, p.borderSoft, AppRadii.terminalSmall),
                ) {
                    lines.take(if (full) lines.size else limit).forEach { line ->
                        DiffLine(line)
                    }
                }
            }
            if (!full && lines.size > limit) {
                Text(
                    "… 等 ${lines.size - limit} 行",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = p.muted,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(AppRadii.terminalSmall)
                        .clickable { full = true }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** unified diff 着色（对齐 events.py 的 _diff_text）：文件头加粗 / @@ 青 / + 绿 / - 红 / 上下文灰 */
@Composable
private fun DiffLine(line: String) {
    val p = LocalTerminalPalette.current
    val added = line.startsWith("+") && !line.startsWith("+++")
    val removed = line.startsWith("-") && !line.startsWith("---")
    val hunk = line.startsWith("@@")
    val meta = line.startsWith("+++") || line.startsWith("---") ||
        line.startsWith("diff ") || line.startsWith("index ")

    val fg = when {
        added -> p.ok
        removed -> p.err
        meta -> p.textSecondary
        hunk -> p.accent
        else -> p.muted
    }
    val bg = when {
        added -> p.ok.copy(alpha = 0.08f)
        removed -> p.err.copy(alpha = 0.08f)
        hunk -> p.accent.copy(alpha = 0.06f)
        else -> Color.Transparent
    }

    Text(
        line.ifEmpty { " " },
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 17.sp,
        fontWeight = if (meta) FontWeight.Bold else FontWeight.Normal,
        color = fg,
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 4.dp),
    )
}

/**
 * 流式思考预览（对齐 kelivo 的 preview 态）：最大高度 [maxHeight]、内容增长自动贴底、
 * 溢出时上下渐隐。不用每拍对全文 split/截断，长思考也始终看到最新出现的文字。
 */
@Composable
internal fun StreamingReasoningPreview(
    text: String,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 100.dp,
) {
    val p = LocalTerminalPalette.current
    val scroll = rememberScrollState()
    // 内容增长后贴到底部（新文字出现即滚动到最新）
    LaunchedEffect(scroll.maxValue) {
        if (scroll.maxValue > 0) scroll.scrollTo(scroll.maxValue)
    }
    val hasOverflow = scroll.maxValue > 0
    val density = LocalDensity.current
    val topFadePx = with(density) { 12.dp.toPx() }
    val bottomFadePx = with(density) { 28.dp.toPx() }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .then(
                if (hasOverflow) {
                    Modifier.drawWithContent {
                        drawContent()
                        val h = size.height
                        if (h > 0f) {
                            val top = (topFadePx / h).coerceIn(0f, 0.45f)
                            val bottom = (1f - bottomFadePx / h).coerceIn(0.55f, 1f)
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    top to Color.Black,
                                    bottom to Color.Black,
                                    1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                    }
                } else {
                    Modifier
                }
            )
            .verticalScroll(scroll)
    ) {
        SelectionContainer {
            Text(
                text,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                fontFamily = FontFamily.Monospace,
                fontStyle = FontStyle.Italic,
                color = p.muted,
            )
        }
    }
}

/**
 * 正在执行的工具：最后一条 assistant 已发起 tool_calls，但仍有调用没有对应的 tool 结果。
 * 工具执行（shell / python / ssh）可能要跑很久，界面据此显示「正在执行 xxx… 12s」而不是干等。
 */
internal data class RunningTool(val label: String, val sinceMs: Long)

internal fun runningTool(messages: List<Message>): RunningTool? {
    val idx = messages.indexOfLast { it.role == "assistant" }
    if (idx < 0) return null
    val msg = messages[idx]
    val calls = parseToolCalls(msg.toolCalls)
    if (calls.isEmpty()) return null
    val doneIds = messages.subList(idx + 1, messages.size)
        .filter { it.role == "tool" }
        .mapNotNull { it.toolCallId }
        .toSet()
    val pending = calls.firstOrNull { it.id == null || it.id !in doneIds } ?: return null
    val args = argsOf(pending.args)
    return RunningTool(toolTitle(pending.name, args, isScriptCall(args)), msg.timestamp)
}

/** 流式中的思考流：灰色斜体等宽推理文本 + 正文，无卡片 */
@Composable
internal fun StreamingTraceBlock(
    content: String,
    reasoning: String,
    showReasoning: Boolean,
    runningTool: String? = null,
    waitingSeconds: Long = 0L,
) {
    val p = LocalTerminalPalette.current
    Column(Modifier.fillMaxWidth()) {
        if (reasoning.isNotBlank() && showReasoning) {
            StreamingReasoningPreview(reasoning)
            Spacer(Modifier.height(4.dp))
        }
        if (content.isBlank()) {
            Row(
                Modifier.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StreamingDots()
                Spacer(Modifier.width(8.dp))
                Text(
                    buildString {
                        if (!runningTool.isNullOrBlank()) append("正在执行 $runningTool…")
                        else append("正在思考…")
                        if (waitingSeconds >= 1L) append(" ${waitingSeconds}s")
                    },
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = p.muted,
                )
            }
        } else {
            MarkdownBody(content, streaming = true)
            BlinkingCursor(color = p.muted)
        }
    }
}
