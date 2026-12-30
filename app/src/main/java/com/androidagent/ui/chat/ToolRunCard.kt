package com.androidagent.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidagent.data.model.Message
import com.androidagent.ui.theme.AppRadii
import com.androidagent.ui.theme.LocalTerminalPalette

/** 一条「工具调用」：名称 + 弹出详情正文；args/result 用于卡片内分区预览 */
data class ToolCallEntry(
    val name: String,
    val detail: String,
    val args: String = "",
    val result: String = "",
)

/**
 * 「工具执行 / ov-search」卡片（旧界面兼容）— 终端圆角面板：
 * `▸ 名称` 等宽加粗青色标题行；工具条目在卡内分区预览「参数」「结果」（各 20 行截断），
 * 点击整卡弹出 [DetailSheet] 查看全部参数与完整结果。
 */
@Composable
internal fun ToolCallCard(
    entries: List<ToolCallEntry>,
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
) {
    val p = LocalTerminalPalette.current
    if (entries.isEmpty()) return
    var detail by remember { mutableStateOf<List<ToolCallEntry>?>(null) }

    Surface(
        onClick = { detail = entries },
        modifier = modifier.fillMaxWidth().animateContentSize(tween(200)),
        shape = AppRadii.panel,
        color = containerColor ?: p.elevated,
        border = BorderStroke(1.dp, p.panelBorder),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            entries.forEachIndexed { i, e ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = if (i == 0) 6.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "▸ ${e.name}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "详情",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = p.muted,
                    )
                }
                // 工具条目：参数 / 结果分区预览（20 行截断，点整卡看详情）
                if (e.args.isNotBlank()) {
                    ToolCardSection(label = "参数", text = e.args, color = p.textSecondary)
                }
                if (e.result.isNotBlank()) {
                    ToolCardSection(label = "结果", text = e.result, color = p.text)
                }
            }
        }
    }

    detail?.let { list ->
        val title = if (list.size == 1) "工具调用: ${list[0].name}" else "工具调用 (${list.size})"
        val body = list.joinToString("\n\n") { "工具调用: ${it.name}\n${it.detail}" }
        DetailSheet(title = title, body = body, onDismiss = { detail = null })
    }
}

@Composable
private fun ToolCardSection(label: String, text: String, color: Color) {
    val p = LocalTerminalPalette.current
    val clipped = remember(text) { clipLines(text, 20) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = p.muted,
        )
        Text(
            clipped.text,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            color = color,
            modifier = Modifier.fillMaxWidth(),
        )
        if (clipped.clipped) {
            Text(
                "… 还有 ${clipped.hiddenLines} 行（点击查看详情）",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = p.muted,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** 从工具结果消息提取「工具调用」条目（名称 + 参数/结果详情） */
@Composable
fun ToolRunCard(steps: List<Message>, modifier: Modifier = Modifier) {
    val entries = steps
        .filter { it.role == "tool" && it.toolName != null }
        .map {
            ToolCallEntry(
                name = it.toolName!!,
                detail = buildToolDetail(it),
                args = formatToolArgs(it.toolArgs ?: ""),
                result = it.content.ifBlank { "(空)" },
            )
        }
    if (entries.isEmpty()) return
    val media = steps
        .filter { it.role == "tool" && it.toolName != null }
        .map { MediaParser.parse(it.content) }
    val images = media.flatMap { it.images }
    val audios = media.flatMap { it.audios }
    Column(modifier) {
        ToolCallCard(entries)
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

private fun buildToolDetail(step: Message): String {
    val args = formatToolArgs(step.toolArgs ?: "")
    val result = step.content.ifBlank { "(空)" }
    return if (args.isNotBlank()) {
        "参数:\n$args\n\n结果:\n$result"
    } else {
        "结果:\n$result"
    }
}
