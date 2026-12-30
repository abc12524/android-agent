package com.androidagent.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import com.androidagent.R
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.androidagent.data.Billing
import com.androidagent.data.ask.AskUserBridge
import com.androidagent.data.model.ChatSession
import com.androidagent.data.model.Message
import com.androidagent.data.model.TodoItem
import com.androidagent.ui.theme.*
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    sessionId: String,
    onNavigateToSettings: () -> Unit,
    viewModel: ChatViewModel = viewModel()
) {
    var drawerOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(sessionId) { viewModel.initSession(sessionId) }

    // 打开侧边栏时收起输入法，避免键盘压住抽屉底部（如「设置」）
    LaunchedEffect(drawerOpen) {
        if (drawerOpen) keyboard?.hide()
    }

    // 抽屉打开时拦截返回键，先收起抽屉
    BackHandler(enabled = drawerOpen) { drawerOpen = false }

    val state = viewModel.uiState
    // ask_user 提问题弹窗状态（工具调用挂起期间非空，盖在聊天界面之上）
    val askPrompt by AskUserBridge.prompt.collectAsState()
    var inputText by remember { mutableStateOf("") }
    var pendingImagePath by remember { mutableStateOf<String?>(null) }
    var pendingImageName by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val haptics = rememberHaptics()

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            scope.launch(Dispatchers.IO) {
                val info = saveFileToAppDir(context, it)
                val mime = context.contentResolver.getType(it)
                withContext(Dispatchers.Main) {
                    if (info != null) {
                        val (name, fullPath) = info
                        // 图片 → 作为 vision 附件；其它文件 → 沿用「读取文件」文本指令
                        if (mime?.startsWith("image/") == true) {
                            pendingImagePath = fullPath
                            pendingImageName = name
                        } else {
                            inputText = "读取文件：$fullPath"
                        }
                    }
                }
            }
        }
    }

    SwipeAwayDrawer(
        open = drawerOpen,
        onOpenChange = { drawerOpen = it },
        drawerContent = {
            SessionDrawer(
                sessions = state.allSessions,
                currentId = viewModel.getSessionId(),
                onSelect = { drawerOpen = false; viewModel.switchToSession(it) },
                onNewSession = { drawerOpen = false; viewModel.startNewSession() },
                onSettings = { drawerOpen = false; onNavigateToSettings() },
            )
        }
    ) {
        val palette = LocalTerminalPalette.current
        Scaffold(
            containerColor = palette.background,
            topBar = {
                // 终端顶栏：☰ 抽屉 · 会话标题（等宽）· 状态 pill · ＋ 新对话；底部 1dp 细线与消息区隔开
                Column(Modifier.fillMaxWidth().background(palette.background)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(56.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                    keyboard?.hide()
                                    drawerOpen = true
                                    haptics(HapticsType.Light)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            TwoLineMenuIcon(tint = palette.text)
                        }

                        Text(
                            if (state.messages.isNotEmpty()) state.sessionTitle else "android-agent",
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (state.messages.isNotEmpty()) palette.text else palette.muted,
                            modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp),
                        )

                        StatusPill(generating = state.isLoading)
                        Spacer(Modifier.width(2.dp))

                        Box(
                            Modifier
                                .size(44.dp)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                    viewModel.startNewSession()
                                    haptics(HapticsType.Light)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Add,
                                contentDescription = "新对话",
                                modifier = Modifier.size(24.dp),
                                tint = palette.text,
                            )
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(palette.borderSoft),
                    )
                }
            },
            bottomBar = {
                // 终端底部栏：待办面板 → 状态行 → 附件条 → 终端输入框
                Column(
                    Modifier
                        .fillMaxWidth()
                        // 键盘弹出时把输入栏顶上去；用 union 取较大值，避免与导航栏内边距叠加
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    // 待办面板（work_state todo）：仅存在 pending / in_progress 时出现
                    if (state.todoItems.isNotEmpty()) {
                        TodoPanel(
                            items = state.todoItems,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }

                    // 底部状态行：会话号 · 上下文水位 · ↑ 输入 ↓ 输出 · 缓存
                    if (state.contextUsed > 0 || state.lastUsage != null || state.promptTokens > 0) {
                        StatusLine(state, Modifier.padding(bottom = 6.dp))
                    }

                    // 待发送图片附件提示（终端边框行）
                    if (pendingImagePath != null) {
                        Surface(
                            shape = AppRadii.terminal,
                            color = palette.elevated,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        ) {
                            Row(
                                Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Image, contentDescription = "图片",
                                    modifier = Modifier.size(16.dp),
                                    tint = palette.accent)
                                Spacer(Modifier.width(8.dp))
                                Text("图片 ", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = palette.muted)
                                Text(pendingImageName ?: "",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = palette.textSecondary)
                                IconButton(
                                    onClick = {
                                        pendingImagePath = null
                                        pendingImageName = null
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "移除",
                                        modifier = Modifier.size(15.dp),
                                        tint = palette.muted)
                                }
                            }
                        }
                    }

                    val canSend = (inputText.isNotBlank() || pendingImagePath != null) && !state.isLoading
                    // 终端输入框：#141414 底 + 1dp #232326 边框，左侧青色 ❯ 提示符
                    Surface(
                        shape = AppRadii.terminal,
                        color = palette.elevated,
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 8.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                Text(
                                    "❯",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    lineHeight = 23.sp,
                                    color = palette.accent,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    BasicTextField(
                                        value = inputText,
                                        onValueChange = { inputText = it },
                                        enabled = !state.isLoading,
                                        textStyle = TextStyle(
                                            fontSize = 15.sp,
                                            lineHeight = 23.sp,
                                            color = palette.text,
                                        ),
                                        cursorBrush = SolidColor(palette.accent),
                                        maxLines = 6,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 0.dp),
                                    )
                                    if (inputText.isEmpty()) {
                                        Text(
                                            "输入消息…",
                                            fontSize = 15.sp,
                                            lineHeight = 23.sp,
                                            color = palette.muted,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(4.dp))

                            // 下行：左「+」选文件 · 右发送（常驻，无内容/sending 时置灰，避免布局跳动）
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            enabled = !state.isLoading,
                                        ) { filePickerLauncher.launch(arrayOf("*/*")) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Outlined.Add,
                                        contentDescription = "选择文件",
                                        modifier = Modifier.size(22.dp),
                                        tint = palette.muted,
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (canSend) palette.accent else palette.hover
                                        )
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            enabled = canSend,
                                        ) {
                                            viewModel.sendMessage(inputText.trim(), pendingImagePath)
                                            inputText = ""
                                            pendingImagePath = null
                                            pendingImageName = null
                                            haptics(HapticsType.Light)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.ArrowUpward,
                                        contentDescription = "发送",
                                        modifier = Modifier.size(19.dp),
                                        tint = if (canSend) palette.onAccent else palette.faint,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (state.messages.isEmpty() && !state.isLoading) {
                    // 终端欢迎态：accent 品牌块 + 一行灰字，不堆占位卡片
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.accent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "st",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                    color = palette.onAccent,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "❯ android-agent · shell-tool",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = palette.muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "输入问题开始对话",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = palette.muted,
                            )
                        }
                    }
                } else if (state.newUi) {
                    StreamChatList(state, listState)
                } else {
                    // 过滤 system；注入消息（skill 名单 / OV 召回）默认隐藏，设置中可开启
                    // user_warning（工具轮耗尽告警）始终以 ⚠ 黄色提示展示
                    val displayMessages = state.messages.filter { msg ->
                        val injected = msg.role == Message.ROLE_INJECT ||
                            (msg.role == "user" && msg.content.startsWith("[自动检索的候选记忆"))
                        val isWarning = msg.role == Message.ROLE_INJECT && msg.content.contains("<user_warning>")
                        msg.role != "system" && (!injected || state.showInjected || isWarning)
                    }
                    // 分组：把每次 assistant 的推理+工具调用聚合成「工具执行」时间线卡
                    val chatItems = remember(displayMessages) {
                        groupChatItems(displayMessages)
                    }
                    val lastRealIndex = (chatItems.size - 1).coerceAtLeast(0)

                    // 会话加载 / 回复完成：滚动到最近一条真实消息
                    LaunchedEffect(chatItems.size, state.isLoading) {
                        if (!state.isLoading && chatItems.isNotEmpty()) {
                            listState.animateScrollToItem(lastRealIndex)
                        }
                    }
                    // 流式输出：持续贴合最新内容（瞬间滚动，降低跳动感）
                    LaunchedEffect(state.streamingContent.length) {
                        if (state.isLoading) {
                            listState.scrollToItem(chatItems.size)
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(top = 10.dp, bottom = 4.dp)
                    ) {
                        items(chatItems.size, key = { index ->
                            when (val it = chatItems[index]) {
                                is ChatItem.Bubble -> it.msg.id
                                is ChatItem.Reason -> it.key
                                is ChatItem.ToolRun -> it.key
                            }
                        }) { index ->
                            when (val it = chatItems[index]) {
                                is ChatItem.Bubble -> SelectionContainer { MessageBubble(it.msg) }
                                is ChatItem.Reason -> ReasoningCard(
                                    reasoning = it.msg.reasoningContent.orEmpty(),
                                    title = "深度思考",
                                )
                                is ChatItem.ToolRun -> SelectionContainer { ToolRunCard(it.steps) }
                            }
                        }
                        // 流式输出（进行中的回复）
                        if (state.isLoading) {
                            item(key = "streaming") {
                                StreamingReply(
                                    content = state.streamingContent,
                                    reasoning = state.streamingReasoning,
                                )
                            }
                        }
                        // 底部 token 统计
                        if (state.lastUsage != null) {
                            item(key = "token_footer") {
                            TokenFooter(
                                cacheHit = state.cacheHitTokens,
                                cacheMiss = state.cacheMissTokens,
                                sessionOut = state.completionTokens,
                                costHit = state.costHit,
                                costMiss = state.costMiss,
                                costOut = state.costOut,
                                family = state.modelFamily,
                                balance = state.balance,
                                contextUsed = state.contextUsed,
                                contextLimit = state.contextLimit,
                            )
                            }
                        }
                    }
                }

                // 终端风格错误条：红描边 + 浅红底 + ⚠ 前缀，替代 Material 默认深色 Snackbar
                if (state.error != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        shape = AppRadii.terminal,
                        color = palette.err.copy(alpha = 0.06f),
                        border = BorderStroke(1.dp, palette.err.copy(alpha = 0.4f)),
                    ) {
                        Row(
                            Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "⚠",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = palette.err,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                state.error.orEmpty(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = palette.err,
                                modifier = Modifier.weight(1f),
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "关闭",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = palette.err,
                                modifier = Modifier
                                    .clip(AppRadii.terminalSmall)
                                    .clickable { viewModel.clearError() }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // 终端风格提问弹窗：非空时显示（工具在后台挂起等待回答，流式 loading 状态保留）
    askPrompt?.let { prompt ->
        AskUserDialog(prompt)
    }
}

// ==================== 顶部状态 pill ====================

/** 终端状态 pill：绿点「就绪」/ amber 脉冲点「生成中…」 */
@Composable
private fun StatusPill(generating: Boolean) {
    val p = LocalTerminalPalette.current
    val dot = if (generating) p.warn else p.ok
    // 生成中时状态点呼吸，静止态保持常亮
    val pulse = if (generating) {
        val transition = rememberInfiniteTransition(label = "statusPulse")
        val alpha by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
            label = "statusDotAlpha",
        )
        alpha
    } else 1f
    Row(
        Modifier
            .clip(CircleShape)
            .background(p.elevated)
            .border(1.dp, p.border, CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot.copy(alpha = pulse)))
        Spacer(Modifier.width(5.dp))
        Text(
            if (generating) "生成中…" else "就绪",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            color = p.muted,
            maxLines = 1,
        )
    }
}

// ==================== 底部状态行（shell-tool-ui 状态栏的移动端映射） ====================

/**
 * 单行等宽状态栏：会话号 · 上下文水位条+百分比 · ↑ 输入 ↓ 输出 · 缓存。
 * 数值压缩为 k/M（精确值在文末用量卡里），窄屏不再整行被省略号截断；
 * 左侧固定段（会话号 + 水位）与右侧可收缩段分开，右段不够宽时优先省略末尾缓存。
 */
@Composable
private fun StatusLine(state: ChatUiState, modifier: Modifier = Modifier) {
    val p = LocalTerminalPalette.current
    val usage = state.lastUsage
    val inputTokens = usage?.promptTokens ?: state.promptTokens
    val outputTokens = usage?.completionTokens ?: state.completionTokens
    val cacheTokens = usage?.promptCacheHitTokens ?: state.cacheHitTokens
    val used = state.contextUsed
    val limit = state.contextLimit
    val pct = if (limit > 0 && used > 0) (used.toFloat() / limit).coerceIn(0f, 1f) else null
    val pctColor = when {
        pct == null -> p.muted
        pct >= 0.9f -> p.err
        pct >= 0.7f -> p.warn
        else -> p.accent
    }

    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.sessionId.isNotBlank()) {
            Text(
                "#${state.sessionId.takeLast(6)}",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = p.muted,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            "上下文",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            color = p.muted,
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        if (pct != null) {
            // 上下文水位条：底槽 + 随水位变色（青 → 黄 → 红）的填充
            Box(
                Modifier
                    .width(40.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(p.hover),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(pct.coerceAtLeast(0.04f))
                        .clip(RoundedCornerShape(3.dp))
                        .background(pctColor),
                )
            }
            Spacer(Modifier.width(5.dp))
            Text(
                "${"%.0f".format(pct * 100)}%",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = pctColor,
                maxLines = 1,
            )
        } else {
            Text(
                "—",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = p.muted,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            buildString {
                append("↑${compactNum(inputTokens)} ↓${compactNum(outputTokens)}")
                if (cacheTokens > 0) append(" · 缓存${compactNum(cacheTokens)}")
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            color = p.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** token 数紧凑显示：1234 → 1.2k、128000 → 128k、1500000 → 1.5M */
private fun compactNum(n: Int): String = when {
    n >= 1_000_000 -> {
        val v = n / 1_000_000.0
        if (v % 1.0 == 0.0) "${v.toInt()}M" else "${"%.1f".format(v)}M"
    }
    n >= 1_000 -> {
        val v = n / 1_000.0
        if (v % 1.0 == 0.0) "${v.toInt()}k" else "${"%.1f".format(v)}k"
    }
    else -> n.toString()
}

// ==================== 待办面板（work_state todo） ====================

/** 可折叠待办面板：标题 `▸ 待办 · 进行中 1 · 待处理 2`，展开显示前 5 项 */
@Composable
private fun TodoPanel(items: List<TodoItem>, modifier: Modifier = Modifier) {
    val p = LocalTerminalPalette.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val inProgress = items.count { it.status == "in_progress" }
    val pending = items.count { it.status == "pending" }
    val sorted = remember(items) { items.sortedBy { it.number } }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AppRadii.terminal,
        color = p.elevated,
        border = BorderStroke(1.dp, p.border),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(AppRadii.terminalSmall)
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (if (expanded) "▾ " else "▸ ") +
                        "待办 · 进行中 $inProgress · 待处理 $pending",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = p.muted,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(2.dp))
                sorted.take(5).forEach { item ->
                    val doing = item.status == "in_progress"
                    Text(
                        "#${item.number} [${if (doing) "进行中" else "待处理"}] ${item.content}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = if (doing) p.accent else p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
                if (sorted.size > 5) {
                    Text(
                        "… 共 ${sorted.size} 项",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = p.muted,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

// ==================== 用量块（对齐 console.render_usage） ====================

@Composable
internal fun TokenFooter(
    cacheHit: Int, cacheMiss: Int, sessionOut: Int,
    costHit: Double, costMiss: Double, costOut: Double,
    family: String, balance: String,
    contextUsed: Int = 0, contextLimit: Int = 0,
    peak: Boolean = Billing.isPeak(),
) {
    val p = LocalTerminalPalette.current
    val totalTokens = cacheHit + cacheMiss + sessionOut
    val totalCost = costHit + costMiss + costOut
    val hitRate = if (cacheHit + cacheMiss > 0) {
        cacheHit * 100f / (cacheHit + cacheMiss)
    } else null

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppRadii.terminal,
        color = p.elevated,
        border = BorderStroke(1.dp, p.border),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            // 标题：用量 模型 · 时段 · 命中率（对齐 _usage_title）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "用量",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = p.text,
                )
                if (family.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        family,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = p.textSecondary,
                    )
                }
                Text(
                    " · ",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = p.faint,
                )
                Text(
                    if (peak) "高峰" else "空闲",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = if (peak) p.warn else p.ok,
                )
                if (hitRate != null) {
                    Text(
                        " · 命中 ",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = p.muted,
                    )
                    Text(
                        "${"%.0f".format(hitRate)}%",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = p.textSecondary,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // 表头（对齐 render_usage 的灰阶小字表头）
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "项目",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = p.muted,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "tokens",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = p.muted,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(88.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "费用",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = p.muted,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(76.dp),
                )
            }
            Spacer(Modifier.height(2.dp))

            TokenUsageRow("输入 · 命中", cacheHit, costHit)
            TokenUsageRow("输入 · 未命中", cacheMiss, costMiss)
            TokenUsageRow("输出", sessionOut, costOut)
            TokenUsageRow("合计", totalTokens, totalCost, bold = true)

            if (balance.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                val bal = if (balance.startsWith("¥") || balance.startsWith("$")) balance else "¥$balance"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "DeepSeek",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = p.textSecondary,
                    )
                    Text(
                        " · 余额 ",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = p.muted,
                    )
                    Text(
                        bal,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = p.ok,
                    )
                }
            }
            if (contextUsed > 0 && contextLimit > 0) {
                if (balance.isBlank()) Spacer(Modifier.height(6.dp))
                val pct = contextUsed.toFloat() / contextLimit
                val pctColor = when {
                    pct >= 0.9f -> p.err
                    pct >= 0.7f -> p.warn
                    else -> p.accent
                }
                val line = buildAnnotatedString {
                    withStyle(SpanStyle(color = p.muted)) { append("上下文 ") }
                    withStyle(SpanStyle(color = p.textSecondary)) {
                        append("${"%,d".format(contextUsed)} / ${"%,d".format(contextLimit)}")
                    }
                    withStyle(SpanStyle(color = pctColor)) {
                        append(" (${"%.1f".format(pct * 100)}%)")
                    }
                }
                Text(
                    line,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** 明细行：标签左对齐、tokens 右对齐、费用右对齐；0 token 时费用显示 —（对齐 _usage_rows） */
@Composable
private fun TokenUsageRow(label: String, tokens: Int, cost: Double, bold: Boolean = false) {
    val p = LocalTerminalPalette.current
    val color = if (bold) p.text else p.textSecondary
    val weight = if (bold) FontWeight.Bold else FontWeight.Normal
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            fontWeight = weight,
            color = color,
            modifier = Modifier.weight(1f),
        )
        Text(
            "${"%,d".format(tokens)}",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            fontWeight = weight,
            color = color,
            textAlign = TextAlign.End,
            modifier = Modifier.width(88.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            if (tokens == 0) "—" else "¥${"%.4f".format(cost)}",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            fontWeight = weight,
            color = color,
            textAlign = TextAlign.End,
            modifier = Modifier.width(76.dp),
        )
    }
}

// ==================== 侧边栏会话列表 ====================

@Composable
private fun SessionDrawer(
    sessions: List<ChatSession>, currentId: String,
    onSelect: (String) -> Unit,
    onNewSession: () -> Unit,
    onSettings: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    var query by remember { mutableStateOf("") }
    val validSessions = sessions.filter { it.messageCount > 0 }
    val filtered = if (query.isBlank()) validSessions else validSessions.filter {
        it.title.contains(query.trim(), ignoreCase = true)
    }
    val groups = groupSessions(filtered)

    // 终端侧栏：#101010 底 · 品牌区 · 新会话主按钮 · 搜索 · 会话列表 · 底部设置
    Column(
        Modifier
            .fillMaxSize()
            .background(p.sidebar)
            .statusBarsPadding(),
    ) {
        // ---- 品牌区：accent 圆角方块 st 徽标 + android-agent ----
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.accent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "st",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = p.onAccent,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    "android-agent",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = p.text,
                )
                Text(
                    "shell-tool · 终端",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = p.muted,
                )
            }
        }

        // ---- 新会话主按钮 ----
        Surface(
            onClick = onNewSession,
            shape = AppRadii.terminal,
            color = p.accent,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp),
        ) {
            Row(
                Modifier.padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "+ 新会话",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = p.onAccent,
                )
            }
        }

        // ---- 搜索框（终端细边框行） ----
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(AppRadii.terminal)
                .background(p.elevated)
                .border(1.dp, p.border, AppRadii.terminal)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = p.muted,
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = p.text,
                    ),
                    cursorBrush = SolidColor(p.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (query.isEmpty()) {
                    Text(
                        "搜索会话…",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = p.muted,
                    )
                }
            }
            if (query.isNotEmpty()) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { query = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "清空搜索",
                        modifier = Modifier.size(16.dp),
                        tint = p.muted,
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "❯",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = p.faint,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (query.isBlank()) "还没有历史会话" else "没有匹配的会话",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = p.muted,
                    )
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
                groups.forEach { (label, list) ->
                    item(key = "hdr_" + label) {
                        Text(
                            label,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = p.muted,
                        )
                    }
                    items(list, key = { it.id }) { session ->
                        SessionTile(
                            session = session,
                            active = session.id == currentId,
                            onClick = { onSelect(session.id) },
                        )
                    }
                }
            }
        }

        // ---- 底部设置入口 ----
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(1.dp)
                .background(p.borderSoft),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .clip(AppRadii.terminal)
                .clickable(onClick = onSettings)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Settings,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = p.muted,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "设置",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = p.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                "›",
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                color = p.muted,
            )
        }
    }
}

/**
 * 推拉式抽屉：面板铺在下层（左 80%），主界面整体右移、变圆角卡片压在抽屉之上。
 * 关闭时右拉打开、打开时左推关闭（不限定起手位置，只认方向），松手按过半与否吸附。
 */
@Composable
private fun SwipeAwayDrawer(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val progress = remember { Animatable(if (open) 1f else 0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var widthPx by remember { mutableStateOf(0f) }
    val panelFraction = 0.80f
    val panelWidthPx = widthPx * panelFraction
    val cornerPx = with(density) { 24.dp.toPx() }
    val shadowPx = with(density) { 12.dp.toPx() }
    val ease = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)

    fun settleTo(target: Float) {
        onOpenChange(target == 1f)
        scope.launch { progress.animateTo(target, tween(240, easing = ease)) }
    }

    // 外部（☰ / 选中会话 / 设置）改变开关状态时做动画
    LaunchedEffect(open) {
        progress.animateTo(if (open) 1f else 0f, tween(280, easing = ease))
    }

    // 关闭状态不组合抽屉内容：列表、搜索框不参与每帧布局。
    // 用阈值派生状态避免随拖动进度每帧重组，只在真正露出/完全收起时切换。
    val drawerVisible by remember { derivedStateOf { progress.value > 0.001f } }

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(widthPx) {
                if (widthPx <= 0f) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val wasOpen = progress.value > 0.5f
                    // 累计进度用局部变量，避免每帧读 Animatable 拿到上一帧旧值而抖动
                    var latest = progress.value
                    val applyDelta: (Float) -> Unit = { deltaPx ->
                        if (deltaPx != 0f) {
                            latest = (latest + deltaPx / panelWidthPx).coerceIn(0f, 1f)
                            scope.launch { progress.snapTo(latest) }
                        }
                    }
                    // 灵敏度：不用系统 touchSlop（默认偏钝，且会被内部列表的滚动吃掉），
                    // 自己按 4dp 判定，且只要横向位移占优就接管，松手阈值也压低（约 1/3 即切）。
                    val thresholdPx = with(density) { 4.dp.toPx() }
                    val start = down.position
                    var prevX = down.position.x
                    var accepted = false
                    val tracker = VelocityTracker()

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dxFromStart = change.position.x - start.x
                        val dyFromStart = change.position.y - start.y
                        if (!accepted) {
                            if (abs(dxFromStart) > thresholdPx && abs(dxFromStart) > abs(dyFromStart) * 0.8f) {
                                // 关闭时右拉才算打开、打开时左推才算关闭（不限定起手位置）
                                val towardOpen = dxFromStart > 0f
                                if (towardOpen == !wasOpen) {
                                    accepted = true
                                    change.consume()
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    // 立刻把已滑过的位移补上，跟手不丢帧
                                    applyDelta(dxFromStart)
                                    prevX = change.position.x
                                } else {
                                    break
                                }
                            } else if (abs(dyFromStart) > thresholdPx) {
                                // 明确是竖向意图，直接放过给列表自己滚
                                break
                            }
                        } else {
                            val dx = change.position.x - prevX
                            prevX = change.position.x
                            tracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            applyDelta(dx)
                        }
                    }

                    if (!accepted) return@awaitEachGesture
                    // 甩一下也能切：快速横甩优先按方向决定；否则按位置阈值（打开过 + 松开时还推出超过 1/3 就切）
                    val velocityX = tracker.calculateVelocity().x
                    val target = when {
                        velocityX > 350f -> 1f
                        velocityX < -350f -> 0f
                        else -> if (latest > (if (wasOpen) 0.68f else 0.32f)) 1f else 0f
                    }
                    settleTo(target)
                }
            },
    ) {
        // 下层：抽屉面板（80% 宽，关闭时整体移到屏幕左侧之外）
        if (drawerVisible) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(panelFraction)
                    .graphicsLayer { translationX = progress.value * panelWidthPx - panelWidthPx },
            ) {
                drawerContent()
            }
        }

        // 上层：主界面。右移 + 24dp 圆角 + 左侧投影，形成「压在抽屉上的卡片」
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = progress.value * panelWidthPx
                    shape = RoundedCornerShape(cornerPx * progress.value)
                    clip = true
                    shadowElevation = shadowPx * progress.value
                    ambientShadowColor = Color.Black.copy(alpha = 0.30f)
                    spotShadowColor = Color.Black.copy(alpha = 0.34f)
                },
        ) {
            content()

            // 打开后轻点右侧露出的一截主界面即可关闭
            val fullyOpen by remember { derivedStateOf { progress.value > 0.99f } }
            if (fullyOpen) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onOpenChange(false) },
                )
            }
        }
    }
}

// ---- 会话条目：终端列表行，选中 #1F1F22 圆角底，标题 + muted 元信息 ----
@Composable
private fun SessionTile(session: ChatSession, active: Boolean, onClick: () -> Unit) {
    val p = LocalTerminalPalette.current
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        when {
            active -> p.selected
            pressed -> p.hover
            else -> Color.Transparent
        },
        label = "sessionTile",
    )
    val title = if (session.title != "新对话") session.title else fmtSessionTime(session.createdAt)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(AppRadii.terminalSmall)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null) {
                haptics(HapticsType.Light)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            title,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) p.accent else p.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "${fmtSessionTime(session.createdAt)} · ${session.messageCount} 条消息",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = p.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 顶栏 ☰：真机是两横（上长下短），不是系统三横图标 */
@Composable
private fun TwoLineMenuIcon(tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        val stroke = 2.dp.toPx()
        drawLine(tint, Offset(size.width * 0.14f, size.height * 0.34f),
            Offset(size.width * 0.86f, size.height * 0.34f), stroke, StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.14f, size.height * 0.64f),
            Offset(size.width * 0.62f, size.height * 0.64f), stroke, StrokeCap.Round)
    }
}

// ==================== 流式回复（进行中的 AI 输出） ====================

@Composable
private fun StreamingReply(content: String, reasoning: String) {
    val p = LocalTerminalPalette.current
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        // 流式推理（进行中的思考，实时滚动）
        if (reasoning.isNotBlank()) {
            StreamingReasoning(reasoning, modifier = Modifier.padding(bottom = 4.dp))
        }
        // 助手正文：与已完成的消息一致，整宽无气泡
        Column(Modifier.fillMaxWidth().animateContentSize(tween(220))) {
            if (content.isBlank()) {
                Row(
                    Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StreamingDots()
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "正在思考…",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = p.muted,
                    )
                }
            } else {
                MarkdownBody(content)
                // 光标脉冲
                BlinkingCursor(color = p.muted)
            }
        }
    }
}

// 微型「正在思考」三点动画
@Composable
internal fun StreamingDots() {
    val p = LocalTerminalPalette.current
    val transition = rememberInfiniteTransition(label = "streamDots")
    val alpha = transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    Row {
        repeat(3) { i ->
            if (i > 0) Spacer(Modifier.width(3.dp))
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(p.muted.copy(alpha = alpha.value)),
            )
        }
    }
}

// 光标闪烁指示
@Composable
internal fun BlinkingCursor(color: Color) {
    val transition = rememberInfiniteTransition(label = "cursorBlink")
    val alpha = transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
        label = "cursorAlpha",
    )
    Text(
        "▍",
        fontSize = 14.sp,
        fontFamily = FontFamily.Monospace,
        color = color.copy(alpha = alpha.value),
        modifier = Modifier.padding(top = 1.dp),
    )
}

// ==================== 消息气泡 ====================

@Composable
fun MessageBubble(msg: Message, suppressReasoning: Boolean = false) {
    val p = LocalTerminalPalette.current
    // 注入消息：skill 名单 / OV 召回（新版本 role=inject_user，旧数据以 user + 前缀标记兼容）
    val isInjected = msg.role == Message.ROLE_INJECT ||
        (msg.role == "user" && msg.content.startsWith("[自动检索的候选记忆"))
    val isUser = msg.role == "user" && !isInjected
    val imageId = msg.imageFileId
    val userImage = if (isUser && !imageId.isNullOrBlank()) {
        File(File(LocalContext.current.filesDir, "agent_files"), imageId)
            .takeIf { it.exists() }?.absolutePath
    } else null

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 用户气泡：自适应内容（不超过可用宽度的 86%）；助手正文：占满可用宽度
        val maxBubbleWidth = maxWidth * 0.86f

        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start,
        ) {
            // 推理内容（旧界面用「深度思考」折叠行）；新版思考流已内联，不再重复展示
            if (!suppressReasoning && msg.reasoningContent != null && msg.reasoningContent.isNotBlank()) {
                ReasoningCard(msg.reasoningContent, Modifier.padding(bottom = 4.dp))
            }

            when {
                // ---- 注入消息（skill 名单 / OV 召回）：复用终端工具面板样式，点击弹详情 ----
                isInjected -> {
                    val isWarning = msg.role == Message.ROLE_INJECT &&
                        msg.content.contains("<user_warning>")
                    if (isWarning) {
                        // 工具轮耗尽等告警：终端 ⚠ 黄色提示（对齐 say("warn")）
                        val text = msg.content
                            .replace("<user_warning>", "")
                            .replace("</user_warning>", "")
                            .trim()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.warn.copy(alpha = 0.06f))
                                .border(1.dp, p.warn.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                "⚠",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = p.warn,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text(
                                text,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                color = p.warn,
                            )
                        }
                    } else {
                        val hasSkills = msg.content.contains("<available_skills>")
                        val hasOv = msg.content.contains("<available_openviking>")
                        val hasTips = msg.content.contains("<user_tips>")
                        val label = when {
                            hasSkills && (hasOv || hasTips) -> "context"
                            hasSkills -> "skill-list"
                            hasOv -> "ov-recall"
                            hasTips -> "user-tips"
                            else -> "context"
                        }
                        ToolCallCard(
                            listOf(ToolCallEntry(label, msg.content)),
                            containerColor = null,
                        )
                    }
                }

                // ---- 普通消息 (user / assistant) ----
                else -> {
                    if (isUser) {
                        // 用户消息气泡：右对齐、自适应宽度、浅蓝底圆角气泡
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.End,
                        ) {
                            Surface(
                                modifier = Modifier.widthIn(max = maxBubbleWidth),
                                shape = RoundedCornerShape(
                                    topStart = 18.dp,
                                    topEnd = 18.dp,
                                    bottomStart = 18.dp,
                                    bottomEnd = 6.dp,
                                ),
                                color = UserBubbleBg,
                                border = BorderStroke(1.dp, UserBubbleBorder),
                                shadowElevation = 0.dp,
                            ) {
                                Column(Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                                    if (userImage != null) {
                                        MessageImage(
                                            path = userImage,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 320.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                        )
                                        if (msg.content.isNotBlank()) Spacer(Modifier.height(8.dp))
                                    }
                                    MarkdownBody(msg.content, fillWidth = false)
                                }
                            }
                        }
                    } else {
                        // 助手消息：无气泡（透明无框），直接铺满屏宽
                        MarkdownBody(msg.content)
                    }
                }
            }

            // 真机消息区不显示发送时间，保持整屏干净
        }
    }
}

// ==================== 消息图片 ====================

/** 渲染用户消息附带的本地图片（按需下采样，避免大图 OOM） */
@Composable
private fun MessageImage(path: String, modifier: Modifier = Modifier) {
    val bitmap = remember(path) { decodeSampledBitmap(path, 1080) }
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "图片",
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    }
}

private fun decodeSampledBitmap(path: String, maxDim: Int): android.graphics.Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > maxDim * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    } catch (_: Exception) {
        null
    }
}

// ==================== 深度思考折叠卡片 ====================

/**
 * 「深度思考」折叠行（旧界面与流式推理共用）：终端 ▸/▾ 折叠头，
 * 展开后灰色斜体等宽正文（对齐 console._THINK_STYLE = grey58 italic）。
 */
@Composable
private fun ReasoningCard(
    reasoning: String,
    modifier: Modifier = Modifier,
    title: String = "思考过程",
    icon: ImageVector = Icons.Outlined.Psychology,
) {
    val p = LocalTerminalPalette.current
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxWidth()
            .animateContentSize(tween(180))
            .clip(AppRadii.terminalSmall)
            .padding(vertical = 2.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AppRadii.terminalSmall)
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (expanded) "▾ " else "▸ ") + title,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = p.muted,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            Text(
                reasoning,
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                fontStyle = FontStyle.Italic,
                lineHeight = 19.sp,
                color = p.muted,
            )
        }
    }
}

// 流式推理：终端风格内联实时显示（边生成边看，无卡片底）
@Composable
private fun StreamingReasoning(reasoning: String, modifier: Modifier = Modifier) {
    val p = LocalTerminalPalette.current
    Column(modifier.fillMaxWidth().animateContentSize(tween(180))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "▾ 思考过程",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = p.muted,
            )
            Spacer(Modifier.weight(1f))
            BlinkingCursor(color = p.muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            reasoning,
            fontSize = 12.5.sp,
            fontFamily = FontFamily.Monospace,
            fontStyle = FontStyle.Italic,
            lineHeight = 19.sp,
            color = p.muted,
            maxLines = 8,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ==================== 工具函数 ====================

private fun fmtTime(ms: Long) =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

private fun fmtSessionTime(ms: Long): String {
    val now = Calendar.getInstance()
    val d = Calendar.getInstance().also { it.timeInMillis = ms }
    return when {
        sameDay(now, d) -> "今天 ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))}"
        isYest(now, d)  -> "昨天 ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))}"
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ms))
    }
}

private fun sameDay(a: Calendar, b: Calendar) =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

private fun isYest(now: Calendar, d: Calendar): Boolean {
    val y = Calendar.getInstance().also { it.timeInMillis = now.timeInMillis - 86400000L }
    return sameDay(y, d)
}

// ==================== 消息分组：气泡 / 工具执行时间线卡 ====================

/** 聊天项目：消息气泡 / 思考卡 / 工具执行卡，三者分开、并列呈现 */
private sealed class ChatItem {
    data class Bubble(val msg: Message) : ChatItem()
    data class Reason(val msg: Message) : ChatItem() {
        val key: Long get() = msg.id
    }
    data class ToolRun(val steps: List<Message>) : ChatItem() {
        val key: Long get() = steps.first().id
    }
}

/** 将按时间排序的消息聚合成渲染项：推理与工具结果拆为独立卡片，便于并列分隔 */
private fun groupChatItems(messages: List<Message>): List<ChatItem> {
    val out = mutableListOf<ChatItem>()
    var i = 0
    while (i < messages.size) {
        val m = messages[i]
        val isToolTurn = m.role == "assistant" && m.toolCalls != null && m.content.isBlank()
        if (isToolTurn) {
            // 推理独立成卡
            if (!m.reasoningContent.isNullOrBlank()) {
                out.add(ChatItem.Reason(m))
            }
            // 紧随其后的工具结果独立成卡
            val tools = mutableListOf<Message>()
            var j = i + 1
            while (j < messages.size && messages[j].role == "tool") {
                tools.add(messages[j]); j++
            }
            if (tools.any { it.toolName != null }) {
                out.add(ChatItem.ToolRun(tools))
            }
            i = j
            continue
        } else if (m.role == "tool") {
            out.add(ChatItem.ToolRun(listOf(m)))
            i++
            continue
        }
        out.add(ChatItem.Bubble(m))
        i++
    }
    return out
}

private data class SG(val label: String, val sessions: List<ChatSession>)

private fun groupSessions(all: List<ChatSession>): List<SG> {
    val now = Calendar.getInstance()
    val weekStart = Calendar.getInstance().also {
        it.add(Calendar.DAY_OF_WEEK, it.firstDayOfWeek - it.get(Calendar.DAY_OF_WEEK))
        it.set(Calendar.HOUR_OF_DAY, 0); it.set(Calendar.MINUTE, 0)
        it.set(Calendar.SECOND, 0); it.set(Calendar.MILLISECOND, 0)
    }
    val t = mutableListOf<ChatSession>(); val y = mutableListOf<ChatSession>()
    val w = mutableListOf<ChatSession>(); val e = mutableListOf<ChatSession>()
    for (s in all.sortedByDescending { it.createdAt }) {
        val c = Calendar.getInstance().also { it.timeInMillis = s.createdAt }
        when {
            sameDay(now, c) -> t.add(s)
            isYest(now, c) -> y.add(s)
            c.timeInMillis >= weekStart.timeInMillis -> w.add(s)
            else -> e.add(s)
        }
    }
    val r = mutableListOf<SG>()
    if (t.isNotEmpty()) r.add(SG("今天", t))
    if (y.isNotEmpty()) r.add(SG("昨天", y))
    if (w.isNotEmpty()) r.add(SG("本周", w))
    if (e.isNotEmpty()) r.add(SG("更早", e))
    return r
}

/**
 * 将用户选择的文件保存到应用内部存储的 agent_files/ 目录
 * 文件按 年-月-日-时-分-秒.{后缀} 格式重命名
 * @return Pair(时间戳文件名, 完整根路径) 或 null（失败时）
 */
private suspend fun saveFileToAppDir(context: android.content.Context, uri: Uri): Pair<String, String>? {
    return withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver

            // 获取原始文件名，仅用于提取后缀
            val originalName = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                cursor.moveToFirst()
                cursor.getString(nameIndex)
            } ?: "unknown"

            // 提取后缀
            val dotIdx = originalName.lastIndexOf('.')
            val ext = if (dotIdx > 0) originalName.substring(dotIdx) else ""

            // 生成时间戳文件名：年-月-日-时-分-秒.{后缀}
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", java.util.Locale.getDefault())
            val timestampName = sdf.format(java.util.Date()) + ext

            // 创建 agent_files 目录
            val targetDir = File(context.filesDir, "agent_files")
            targetDir.mkdirs()

            // 写文件
            val targetFile = File(targetDir, timestampName)
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            }

            Pair(timestampName, targetFile.absolutePath)
        } catch (e: Exception) {
            null
        }
    }
}
