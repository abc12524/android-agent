package com.androidagent.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.androidagent.data.ask.AskPrompt
import com.androidagent.data.ask.AskPromptOption
import com.androidagent.data.ask.AskUserBridge
import com.androidagent.ui.theme.AppRadii
import com.androidagent.ui.theme.LocalTerminalPalette

/**
 * ask_user 终端风格提问弹窗：
 *  - 不可点击外部消失（避免误触取消）；返回键按取消处理；
 *  - 顶部可选 header（小字 muted）+ 问题正文（等宽，可滚动）；
 *  - 选项列表（label 加粗 + description 灰字，default 项标记「默认」）；
 *  - 末尾「自定义输入…」行，点击展开单行输入框 + 发送按钮；
 *  - 底部取消按钮返回 cancelled。
 */
@Composable
fun AskUserDialog(prompt: AskPrompt) {
    val p = LocalTerminalPalette.current
    // prompt 变化（下一问题/下一次提问）时重置输入状态
    key(prompt) {
        var customExpanded by remember { mutableStateOf(false) }
        var customText by remember { mutableStateOf("") }
        val scroll = rememberScrollState()

        // 返回键按取消处理（弹窗本身不允许点外部/返回键直接消失）
        BackHandler { AskUserBridge.cancel() }

        Dialog(
            onDismissRequest = { /* 禁用误触关闭，必须通过选项 / 取消按钮回答 */ },
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = AppRadii.panel,
                    color = p.elevated,
                    border = BorderStroke(1.dp, p.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        // 顶部可选 header（小字 muted）
                        if (prompt.header.isNotBlank()) {
                            Text(
                                prompt.header,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = p.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(6.dp))
                        }

                        // 可滚动区域：问题正文 + 选项列表 + 自定义输入
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 400.dp)
                                .verticalScroll(scroll)
                        ) {
                            Row(verticalAlignment = Alignment.Top) {
                                Text(
                                    "❯",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    lineHeight = 22.sp,
                                    color = p.accent,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(
                                    prompt.question.ifBlank { prompt.header.ifBlank { "请选择" } },
                                    fontSize = 15.sp,
                                    lineHeight = 22.sp,
                                    color = p.text,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Spacer(Modifier.height(12.dp))

                            prompt.options.forEachIndexed { idx, opt ->
                                AskOptionRow(
                                    index = idx + 1,
                                    option = opt,
                                    isDefault = prompt.defaultIndex == idx + 1,
                                    onClick = { AskUserBridge.answer(idx + 1) }
                                )
                                Spacer(Modifier.height(6.dp))
                            }

                            if (prompt.allowCustom) {
                                if (!customExpanded) {
                                    // 自定义输入入口行
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(AppRadii.terminalSmall)
                                            .border(1.dp, p.border, AppRadii.terminalSmall)
                                            .clickable { customExpanded = true }
                                            .padding(horizontal = 10.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${prompt.options.size + 1})",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = p.muted,
                                            modifier = Modifier.width(26.dp)
                                        )
                                        Text(
                                            "自定义输入…",
                                            fontSize = 13.5.sp,
                                            color = p.textSecondary
                                        )
                                    }
                                } else {
                                    // 展开后的单行输入框 + 发送按钮
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(AppRadii.terminalSmall)
                                            .background(p.hover)
                                            .border(1.dp, p.accent, AppRadii.terminalSmall)
                                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "❯",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = p.accent,
                                            modifier = Modifier.padding(end = 6.dp)
                                        )
                                        Box(
                                            Modifier.weight(1f),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            BasicTextField(
                                                value = customText,
                                                onValueChange = { customText = it },
                                                singleLine = true,
                                                textStyle = TextStyle(
                                                    fontSize = 14.sp,
                                                    color = p.text
                                                ),
                                                cursorBrush = SolidColor(p.accent),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            if (customText.isEmpty()) {
                                                Text(
                                                    "输入自定义内容…",
                                                    fontSize = 14.sp,
                                                    color = p.muted
                                                )
                                            }
                                        }
                                        val canSend = customText.isNotBlank()
                                        Box(
                                            Modifier
                                                .size(30.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (canSend) p.accent
                                                    else p.accent.copy(alpha = 0.35f)
                                                )
                                                .clickable(enabled = canSend) {
                                                    AskUserBridge.answerCustom(customText)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "↑",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                color = p.onAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        // 底部：取消按钮
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Text(
                                "取消",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = p.muted,
                                modifier = Modifier
                                    .clip(AppRadii.terminalSmall)
                                    .border(1.dp, p.border, AppRadii.terminalSmall)
                                    .clickable { AskUserBridge.cancel() }
                                    .padding(horizontal = 18.dp, vertical = 11.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 单个选项行：序号（等宽）+ label 加粗 + 可选「默认」标记 + description 灰字。 */
@Composable
private fun AskOptionRow(
    index: Int,
    option: AskPromptOption,
    isDefault: Boolean,
    onClick: () -> Unit
) {
    val p = LocalTerminalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(AppRadii.terminalSmall)
            .background(
                when {
                    pressed -> p.hover
                    isDefault -> p.accent.copy(alpha = 0.05f)
                    else -> p.elevated
                }
            )
            .border(
                1.dp,
                if (isDefault) p.accent.copy(alpha = 0.55f) else p.border,
                AppRadii.terminalSmall
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            "$index)",
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = if (isDefault) p.accent else p.muted,
            modifier = Modifier.width(26.dp)
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    option.label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.text,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isDefault) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "默认",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = p.accent,
                        modifier = Modifier
                            .clip(AppRadii.terminalSmall)
                            .border(1.dp, p.accent.copy(alpha = 0.5f), AppRadii.terminalSmall)
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            if (option.description.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    option.description,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = p.muted
                )
            }
        }
    }
}
