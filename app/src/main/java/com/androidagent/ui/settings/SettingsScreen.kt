package com.androidagent.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidagent.BuildConfig
import com.androidagent.data.AppPreferences
import com.androidagent.data.agent.AgentMd
import com.androidagent.data.api.DeepSeekClient
import com.androidagent.data.skills.SkillRepoConfig
import com.androidagent.data.skills.SkillRepository
import com.androidagent.data.skills.RemoteSkill
import com.androidagent.data.skills.SkillStore
import com.androidagent.data.updater.AppUpdater
import com.androidagent.ui.theme.AppRadii
import com.androidagent.ui.theme.LocalTerminalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * 设置页内部转场：进入二级页从右侧滑入，返回一级页时方向相反（跟着「返回」的语义走）。
 * 右上角退出设置同样会回到 root，因此这里覆盖了所有返回路径（含系统返回键）。
 */
private fun settingsPageTransition(): AnimatedContentTransitionScope<String>.() -> ContentTransform = {
    val dur = 240
    if (targetState == "root") {
        slideInHorizontally(animationSpec = tween(dur), initialOffsetX = { -it / 4 }) +
            fadeIn(tween(dur)) togetherWith
            slideOutHorizontally(animationSpec = tween(dur), targetOffsetX = { it / 4 }) +
            fadeOut(tween(dur))
    } else {
        slideInHorizontally(animationSpec = tween(dur), initialOffsetX = { it / 4 }) +
            fadeIn(tween(dur)) togetherWith
            slideOutHorizontally(animationSpec = tween(dur), targetOffsetX = { -it / 4 }) +
            fadeOut(tween(dur))
    }
}

/** 设置项自动保存：FormField 失焦时触发（由 SettingsScreen 注入，实际执行 savePrefs） */
private val LocalSettingsAutoSave = staticCompositionLocalOf<() -> Unit> { {} }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit
) {
    var deepSeekKey by remember { mutableStateOf(AppPreferences.deepSeekApiKey) }
    var deepSeekBaseUrl by remember { mutableStateOf(AppPreferences.deepSeekBaseUrl) }
    var deepSeekModel by remember { mutableStateOf(AppPreferences.deepSeekModel) }
    var modelOptions by remember { mutableStateOf(listOf<String>()) }
    var modelLoading by remember { mutableStateOf(false) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var modelError by remember { mutableStateOf<String?>(null) }
    var ovUrl by remember { mutableStateOf(AppPreferences.openVikingUrl) }
    var ovKey by remember { mutableStateOf(AppPreferences.openVikingKey) }
    var ovUser by remember { mutableStateOf(AppPreferences.openVikingUser) }
    var maxRounds by remember { mutableStateOf(AppPreferences.maxToolRounds.toString()) }
    var thinkingTimeout by remember { mutableStateOf(AppPreferences.thinkingTimeoutMinutes.toString()) }
    // 上下文压缩设置
    var ctxWindow by remember { mutableStateOf(AppPreferences.contextWindowTokens.toString()) }
    var ctxThreshold by remember { mutableStateOf(AppPreferences.contextCompactThreshold.toString()) }
    var ctxRepeatStep by remember { mutableStateOf(AppPreferences.contextCompactRepeatStep.toString()) }
    var ctxHardPercent by remember { mutableStateOf(AppPreferences.contextHardPercent.toString()) }
    var ctxKeepMessages by remember { mutableStateOf(AppPreferences.contextKeepMessages.toString()) }
    var ctxKeepToolChars by remember { mutableStateOf(AppPreferences.contextKeepToolChars.toString()) }
    var ctxKeepToolTail by remember { mutableStateOf(AppPreferences.contextKeepToolTailChars.toString()) }
    var ctxAutoCompress by remember { mutableStateOf(AppPreferences.contextAutoCompress) }
    // 大工具输出落盘设置
    var toolOutputOverflow by remember { mutableStateOf(AppPreferences.toolOutputOverflow) }
    var toolOutputKeepDays by remember { mutableStateOf(AppPreferences.toolOutputKeepDays.toString()) }
    var toolOutputMaxChars by remember { mutableStateOf(AppPreferences.toolOutputMaxChars.toString()) }
    var ovFindThreshold by remember { mutableStateOf(AppPreferences.ovFindThreshold.toString()) }
    var ovFindLimit by remember { mutableStateOf(AppPreferences.ovFindLimit.toString()) }
    var ovPeerId by remember { mutableStateOf(AppPreferences.ovPeerId) }
    var ovWorkspacePeer by remember { mutableStateOf(AppPreferences.ovWorkspacePeer) }
    var ovRecallQuestion by remember { mutableStateOf(AppPreferences.ovRecallQuestion) }
    var ovRecallStep by remember { mutableStateOf(AppPreferences.ovRecallStep) }
    var ovCommit by remember { mutableStateOf(AppPreferences.ovCommit) }
    var showInjected by remember { mutableStateOf(AppPreferences.showInjectedMessages) }
    var chatUiStream by remember { mutableStateOf(AppPreferences.chatUiStream) }
    var chatShowReasoning by remember { mutableStateOf(AppPreferences.chatShowReasoning) }
    var chatShowToolCalls by remember { mutableStateOf(AppPreferences.chatShowToolCalls) }
    var chatShowToolEdit by remember { mutableStateOf(AppPreferences.chatShowToolEdit) }
    var backgroundEnabled by remember { mutableStateOf(AppPreferences.backgroundServiceEnabled) }
    var s3Endpoint by remember { mutableStateOf(AppPreferences.s3EndpointUrl) }
    var s3AccessKey by remember { mutableStateOf(AppPreferences.s3AccessKey) }
    var s3SecretKey by remember { mutableStateOf(AppPreferences.s3SecretKey) }
    var skipSsl by remember { mutableStateOf(AppPreferences.skipSslVerification) }
    var userTips by remember { mutableStateOf(AppPreferences.userTips) }
    var showKeys by remember { mutableStateOf(false) }
    var updateState by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    var configUrl by remember { mutableStateOf(AppPreferences.configUrl) }
    var skillRepo by remember { mutableStateOf(AppPreferences.skillHubRepo) }
    var skillBranch by remember { mutableStateOf(AppPreferences.skillHubBranch) }
    var skillType by remember { mutableStateOf(AppPreferences.skillHubType) }
    var skillBase by remember { mutableStateOf(AppPreferences.skillHubBase) }
    var skillToken by remember { mutableStateOf(AppPreferences.skillHubToken) }
    var importing by remember { mutableStateOf(false) }
    var importMsg by remember { mutableStateOf<String?>(null) }
    var remoteJson by remember { mutableStateOf<String?>(null) }
    var accountOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var accountMenuExpanded by remember { mutableStateOf(false) }
    var selectedAccount by remember { mutableStateOf<String?>(null) }
    var loadingAccounts by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var agentMd by remember(context) {
        mutableStateOf(AgentMd.readForEdit(AgentMd.fileIn(context.filesDir)))
    }

    var page by rememberSaveable { mutableStateOf("root") }

    // 二级菜单按系统返回键时回到一级菜单，而非退出设置
    BackHandler(enabled = page != "root") { page = "root" }

    fun refreshFromPrefs() {
        deepSeekKey = AppPreferences.deepSeekApiKey
        deepSeekBaseUrl = AppPreferences.deepSeekBaseUrl
        deepSeekModel = AppPreferences.deepSeekModel
        ovUrl = AppPreferences.openVikingUrl
        ovKey = AppPreferences.openVikingKey
        ovUser = AppPreferences.openVikingUser
        maxRounds = AppPreferences.maxToolRounds.toString()
        thinkingTimeout = AppPreferences.thinkingTimeoutMinutes.toString()
        ctxWindow = AppPreferences.contextWindowTokens.toString()
        ctxThreshold = AppPreferences.contextCompactThreshold.toString()
        ctxRepeatStep = AppPreferences.contextCompactRepeatStep.toString()
        ctxHardPercent = AppPreferences.contextHardPercent.toString()
        ctxKeepMessages = AppPreferences.contextKeepMessages.toString()
        ctxKeepToolChars = AppPreferences.contextKeepToolChars.toString()
        ctxKeepToolTail = AppPreferences.contextKeepToolTailChars.toString()
        ctxAutoCompress = AppPreferences.contextAutoCompress
        toolOutputOverflow = AppPreferences.toolOutputOverflow
        toolOutputKeepDays = AppPreferences.toolOutputKeepDays.toString()
        toolOutputMaxChars = AppPreferences.toolOutputMaxChars.toString()
        agentMd = AgentMd.readForEdit(AgentMd.fileIn(context.filesDir))
        ovFindThreshold = AppPreferences.ovFindThreshold.toString()
        ovFindLimit = AppPreferences.ovFindLimit.toString()
        ovPeerId = AppPreferences.ovPeerId
        ovWorkspacePeer = AppPreferences.ovWorkspacePeer
        ovRecallQuestion = AppPreferences.ovRecallQuestion
        ovRecallStep = AppPreferences.ovRecallStep
        ovCommit = AppPreferences.ovCommit
        showInjected = AppPreferences.showInjectedMessages
        chatUiStream = AppPreferences.chatUiStream
        chatShowReasoning = AppPreferences.chatShowReasoning
        chatShowToolCalls = AppPreferences.chatShowToolCalls
        chatShowToolEdit = AppPreferences.chatShowToolEdit
        backgroundEnabled = AppPreferences.backgroundServiceEnabled
        s3Endpoint = AppPreferences.s3EndpointUrl
        s3AccessKey = AppPreferences.s3AccessKey
        s3SecretKey = AppPreferences.s3SecretKey
        skipSsl = AppPreferences.skipSslVerification
        userTips = AppPreferences.userTips
        configUrl = AppPreferences.configUrl
        skillRepo = AppPreferences.skillHubRepo
        skillBranch = AppPreferences.skillHubBranch
        skillType = AppPreferences.skillHubType
        skillBase = AppPreferences.skillHubBase
        skillToken = AppPreferences.skillHubToken
    }

    fun savePrefs() {
        AppPreferences.deepSeekApiKey = deepSeekKey
        AppPreferences.deepSeekBaseUrl = deepSeekBaseUrl
        AppPreferences.deepSeekModel = deepSeekModel
        AppPreferences.openVikingUrl = ovUrl
        AppPreferences.openVikingKey = ovKey
        AppPreferences.openVikingUser = ovUser
        AppPreferences.ovFindThreshold = (ovFindThreshold.toFloatOrNull() ?: 0.5f).coerceIn(0f, 1f)
        AppPreferences.ovFindLimit = ovFindLimit.toIntOrNull() ?: 2
        AppPreferences.ovPeerId = ovPeerId
        AppPreferences.ovWorkspacePeer = ovWorkspacePeer
        AppPreferences.ovRecallQuestion = ovRecallQuestion
        AppPreferences.ovRecallStep = ovRecallStep
        AppPreferences.ovCommit = ovCommit
        AppPreferences.showInjectedMessages = showInjected
        AppPreferences.chatUiStream = chatUiStream
        AppPreferences.chatShowReasoning = chatShowReasoning
        AppPreferences.chatShowToolCalls = chatShowToolCalls
        AppPreferences.chatShowToolEdit = chatShowToolEdit
        AppPreferences.maxToolRounds = maxRounds.toIntOrNull() ?: 8
        AppPreferences.thinkingTimeoutMinutes = thinkingTimeout.toIntOrNull() ?: 0
        AppPreferences.contextWindowTokens = ctxWindow.toIntOrNull()?.takeIf { it > 0 } ?: 1_000_000
        AppPreferences.contextCompactThreshold = (ctxThreshold.toDoubleOrNull() ?: 0.30).coerceIn(0.0, 0.99)
        AppPreferences.contextCompactRepeatStep = (ctxRepeatStep.toDoubleOrNull() ?: 0.10).coerceIn(0.01, 0.99)
        AppPreferences.contextHardPercent = (ctxHardPercent.toDoubleOrNull() ?: 0.50).coerceIn(0.0, 1.0)
        AppPreferences.contextKeepMessages = ctxKeepMessages.toIntOrNull()?.coerceAtLeast(0) ?: 8
        AppPreferences.contextKeepToolChars = ctxKeepToolChars.toIntOrNull()?.takeIf { it > 0 } ?: 4000
        AppPreferences.contextKeepToolTailChars = ctxKeepToolTail.toIntOrNull()?.coerceAtLeast(0) ?: 800
        AppPreferences.contextAutoCompress = ctxAutoCompress
        AppPreferences.toolOutputOverflow = toolOutputOverflow
        AppPreferences.toolOutputKeepDays = toolOutputKeepDays.toIntOrNull()?.coerceAtLeast(0) ?: 7
        AppPreferences.toolOutputMaxChars = toolOutputMaxChars.toIntOrNull()?.takeIf { it > 0 } ?: 20_000
        AgentMd.writeFromEdit(AgentMd.fileIn(context.filesDir), agentMd)
        AppPreferences.userTips = userTips
        AppPreferences.s3EndpointUrl = s3Endpoint
        AppPreferences.s3AccessKey = s3AccessKey
        AppPreferences.s3SecretKey = s3SecretKey
        AppPreferences.skipSslVerification = skipSsl
        AppPreferences.skillHubRepo = skillRepo
        AppPreferences.skillHubBranch = skillBranch
        AppPreferences.skillHubType = skillType
        AppPreferences.skillHubBase = skillBase
        AppPreferences.skillHubToken = skillToken

        val wasEnabled = AppPreferences.backgroundServiceEnabled
        AppPreferences.backgroundServiceEnabled = backgroundEnabled
        if (backgroundEnabled && !wasEnabled) {
            com.androidagent.ForegroundService.start(context)
        } else if (!backgroundEnabled && wasEnabled) {
            com.androidagent.ForegroundService.stop(context)
        }
    }

    // 自动保存：输入框失焦、离开当前二级页、退出设置页时写入，不再需要右上角「保存」
    val autoSave = remember { { savePrefs() } }
    DisposableEffect(page) {
        onDispose { savePrefs() }
    }

    val titles = mapOf(
        "root" to "设置",
        "api" to "API 配置",
        "ov" to "OpenViking 记忆",
        "storage" to "对象存储",
        "skillhub" to "Skill 仓库",
        "features" to "功能与提示词",
        "import" to "配置导入",
        "about" to "关于",
    )

    val p = LocalTerminalPalette.current
    Scaffold(
        containerColor = p.background,
        topBar = {
            // 终端顶栏：透明 40dp 返回点击区 · 左对齐等宽标题 · 右侧 40dp 占位
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { if (page == "root") onBack() else page = "root" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "返回",
                        modifier = Modifier.size(22.dp),
                        tint = p.text,
                    )
                }

                // 标题跟着页面一起动：返回时旧标题上滑淡出、新标题从下方淡入
                AnimatedContent(
                    targetState = titles[page] ?: "设置",
                    modifier = Modifier.weight(1f),
                    transitionSpec = {
                        slideInVertically(animationSpec = tween(220), initialOffsetY = { it / 2 }) +
                            fadeIn(tween(220)) togetherWith
                            slideOutVertically(animationSpec = tween(220), targetOffsetY = { -it / 2 }) +
                            fadeOut(tween(220))
                    },
                    label = "title",
                ) { title ->
                    Text(
                        title,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp),
                    )
                }

                // 右侧占位（不再放「保存」：改为失焦 / 离开页面自动保存）
                Box(Modifier.size(40.dp))
            }
        }
    ) { padding ->
        CompositionLocalProvider(LocalSettingsAutoSave provides autoSave) {
            // 页面转场：进二级页从右侧滑入，返回一级页时当前页向右滑出 + 一级页从左侧进入
            AnimatedContent(
                targetState = page,
                modifier = Modifier.padding(padding),
                transitionSpec = settingsPageTransition(),
                label = "settingsPage",
            ) { target ->
                if (target == "root") {
                    SettingsRootMenu(
                        showKeys = showKeys,
                        onToggleShowKeys = { showKeys = it },
                        onNavigate = { page = it },
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // 键盘弹出时把内容顶起，保证多行「自定义提示」始终可见可编辑
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp),
                    ) {
                        when (target) {
                        "api" -> ApiPage(
                            deepSeekKey, deepSeekBaseUrl, deepSeekModel,
                            modelOptions, modelLoading, modelMenuExpanded, modelError,
                            showKeys,
                            onKey = { deepSeekKey = it },
                            onBaseUrl = { deepSeekBaseUrl = it },
                            onModel = { deepSeekModel = it },
                            onModelMenuExpanded = { modelMenuExpanded = it },
                            onRefreshModels = {
                                modelLoading = true
                                modelError = null
                                scope.launch {
                                    try {
                                        DeepSeekClient().listModels().fold(
                                            onSuccess = { models ->
                                                modelOptions = models
                                                modelMenuExpanded = true
                                            },
                                            onFailure = { e ->
                                                modelError = e.message ?: "获取模型列表失败"
                                            }
                                        )
                                    } finally {
                                        modelLoading = false
                                    }
                                }
                            },
                        )
                        "ov" -> OvPage(
                            ovUrl, ovKey, ovUser,
                            ovFindThreshold, ovFindLimit,
                            ovPeerId, ovWorkspacePeer,
                            ovRecallQuestion, ovRecallStep, ovCommit,
                            showKeys,
                            onUrl = { ovUrl = it },
                            onKey = { ovKey = it },
                            onUser = { ovUser = it },
                            onFindThreshold = { ovFindThreshold = it },
                            onFindLimit = { ovFindLimit = it },
                            onPeerId = { ovPeerId = it },
                            onWorkspacePeer = { ovWorkspacePeer = it },
                            onRecallQuestion = { ovRecallQuestion = it },
                            onRecallStep = { ovRecallStep = it },
                            onCommit = { ovCommit = it },
                        )
                        "storage" -> StoragePage(
                            s3Endpoint, s3AccessKey, s3SecretKey, showKeys,
                            onEndpoint = { s3Endpoint = it },
                            onAccessKey = { s3AccessKey = it },
                            onSecretKey = { s3SecretKey = it },
                        )
                        "skillhub" -> SkillHubPage(
                            skillRepo, skillBranch, skillType, skillBase, skillToken, showKeys,
                            onRepo = { skillRepo = it },
                            onBranch = { skillBranch = it },
                            onType = { skillType = it },
                            onBase = { skillBase = it },
                            onToken = { skillToken = it },
                        )
                        "features" -> FeaturesPage(
                            skipSsl, maxRounds, thinkingTimeout, backgroundEnabled, userTips, showInjected,
                            chatUiStream, chatShowReasoning, chatShowToolCalls, chatShowToolEdit,
                            ctxWindow, ctxThreshold, ctxRepeatStep, ctxHardPercent,
                            ctxKeepMessages, ctxKeepToolChars, ctxKeepToolTail, ctxAutoCompress,
                            toolOutputOverflow, toolOutputKeepDays, toolOutputMaxChars,
                            agentMd,
                            onSkipSsl = { skipSsl = it },
                            onMaxRounds = { maxRounds = it },
                            onThinkingTimeout = { thinkingTimeout = it },
                            onBackgroundEnabled = { backgroundEnabled = it },
                            onUserTips = { userTips = it },
                            onShowInjected = { showInjected = it },
                            onChatUiStream = { chatUiStream = it },
                            onShowReasoning = { chatShowReasoning = it },
                            onShowToolCalls = { chatShowToolCalls = it },
                            onShowToolEdit = { chatShowToolEdit = it },
                            onCtxWindow = { ctxWindow = it },
                            onCtxThreshold = { ctxThreshold = it },
                            onCtxRepeatStep = { ctxRepeatStep = it },
                            onCtxHardPercent = { ctxHardPercent = it },
                            onCtxKeepMessages = { ctxKeepMessages = it },
                            onCtxKeepToolChars = { ctxKeepToolChars = it },
                            onCtxKeepToolTail = { ctxKeepToolTail = it },
                            onCtxAutoCompress = { ctxAutoCompress = it },
                            onToolOutputOverflow = { toolOutputOverflow = it },
                            onToolOutputKeepDays = { toolOutputKeepDays = it },
                            onToolOutputMaxChars = { toolOutputMaxChars = it },
                            onAgentMd = { agentMd = it },
                        )
                        "import" -> ImportPage(
                            configUrl, importing, importMsg, remoteJson,
                            accountOptions, accountMenuExpanded, selectedAccount, loadingAccounts,
                            onConfigUrl = { configUrl = it },
                            onImporting = { importing = it },
                            onImportMsg = { importMsg = it },
                            onRemoteJson = { remoteJson = it },
                            onAccountOptions = { accountOptions = it },
                            onAccountMenuExpanded = { accountMenuExpanded = it },
                            onSelectedAccount = { selectedAccount = it },
                            onLoadingAccounts = { loadingAccounts = it },
                            onRefreshFromPrefs = { refreshFromPrefs() },
                        )
                        "about" -> AboutPage(
                            updateState, onUpdateState = { updateState = it },
                        )
                    }
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

// ==================== 一级菜单：终端分组面板 ====================

@Composable
private fun SettingsRootMenu(
    modifier: Modifier = Modifier,
    showKeys: Boolean,
    onToggleShowKeys: (Boolean) -> Unit,
    onNavigate: (String) -> Unit,
) {
    val p = LocalTerminalPalette.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
    ) {
        Spacer(Modifier.height(4.dp))

        SettingsGroup(title = "模型与服务") {
            SettingsNavRow(Icons.Outlined.Cloud, "API 配置") { onNavigate("api") }
            SettingsNavRow(Icons.Outlined.Psychology, "OpenViking 记忆") { onNavigate("ov") }
            SettingsNavRow(Icons.Outlined.Storage, "对象存储 / S3") { onNavigate("storage") }
            SettingsNavRow(Icons.Outlined.Extension, "Skill 仓库") { onNavigate("skillhub") }
            SettingsNavRow(Icons.Outlined.Download, "配置导入") { onNavigate("import") }
        }

        SettingsGroup(title = "通用") {
            SettingsNavRow(Icons.Outlined.Tune, "功能与提示词") { onNavigate("features") }
            FormSwitchRow("显示 API Key", showKeys, onToggleShowKeys)
            SettingsNavRow(Icons.Outlined.Info, "关于") { onNavigate("about") }
        }

        Spacer(Modifier.height(28.dp))

        // 底部说明：终端式小字页脚
        Text(
            "内容由 AI 生成，请仔细甄别，并合法使用",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = p.faint,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 分组：终端式小标签（▸ 标题）+ 白底 1dp 描边 10dp 圆角面板，无阴影。
 */
@Composable
private fun SettingsGroup(
    title: String? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalTerminalPalette.current
    if (title != null) {
        Column(Modifier.padding(start = 2.dp, top = 18.dp, bottom = 8.dp)) {
            Text(
                "▸ $title",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                color = p.muted,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = p.faint,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
    Surface(
        color = p.sidebar,
        shape = AppRadii.terminal,
        border = BorderStroke(1.dp, p.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 2.dp), content = content)
    }
}

/** 面板内分隔线：右侧留 14dp */
@Composable
private fun SettingsDivider(inset: Dp = 14.dp) {
    val p = LocalTerminalPalette.current
    HorizontalDivider(
        Modifier.padding(start = inset, end = 14.dp),
        thickness = 1.dp,
        color = p.borderSoft,
    )
}

/** 一级菜单行：线性图标 + 等宽标题 + 右侧值 + › */
@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    label: String,
    value: String? = null,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    val iconTint = if (tint == Color.Unspecified) p.muted else tint
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = p.accent.copy(alpha = 0.12f)),
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.5.sp,
            color = p.text,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (value != null) {
            Text(
                value,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = p.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            "›",
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            color = p.faint,
        )
    }
}

/**
 * 行内图标：终端线性图标，无底色无瓦片。
 * dialog 的大号场景（size>=40）稍放大，其余统一 18dp。
 */
@Composable
private fun IconTile(icon: ImageVector, tint: Color, size: Dp = 32.dp) {
    Icon(
        icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(if (size >= 40.dp) 26.dp else 18.dp),
    )
}

// ==================== 各分页 ====================

@Composable
private fun ApiPage(
    deepSeekKey: String, deepSeekBaseUrl: String, deepSeekModel: String,
    modelOptions: List<String>, modelLoading: Boolean, modelMenuExpanded: Boolean, modelError: String?,
    showKeys: Boolean,
    onKey: (String) -> Unit, onBaseUrl: (String) -> Unit, onModel: (String) -> Unit,
    onModelMenuExpanded: (Boolean) -> Unit, onRefreshModels: (() -> Unit),
) {
    val p = LocalTerminalPalette.current
    Spacer(Modifier.height(6.dp))
    SettingsGroup("DeepSeek API", subtitle = "Key 与接口地址改动后立即生效") {
        FormField("API Key", deepSeekKey, onKey, masked = !showKeys)
        SettingsDivider()
        FormField("Base URL", deepSeekBaseUrl, onBaseUrl)
        SettingsDivider()
        SelectField(
            label = "模型",
            value = deepSeekModel,
            placeholder = "点右侧刷新拉取可用模型",
            options = modelOptions,
            expanded = modelMenuExpanded,
            onExpandedChange = onModelMenuExpanded,
            onSelect = onModel,
            trailing = {
                IconButton(onClick = onRefreshModels, enabled = !modelLoading) {
                    if (modelLoading) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = p.accent,
                        )
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "刷新模型列表",
                            tint = p.muted,
                        )
                    }
                }
            },
        )
    }
    if (modelError != null) FormNote(modelError, isError = true)
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun OvPage(
    ovUrl: String, ovKey: String, ovUser: String,
    ovFindThreshold: String, ovFindLimit: String,
    ovPeerId: String, ovWorkspacePeer: Boolean,
    ovRecallQuestion: Boolean, ovRecallStep: Boolean, ovCommit: Boolean,
    showKeys: Boolean,
    onUrl: (String) -> Unit, onKey: (String) -> Unit, onUser: (String) -> Unit,
    onFindThreshold: (String) -> Unit, onFindLimit: (String) -> Unit, onPeerId: (String) -> Unit,
    onWorkspacePeer: (Boolean) -> Unit,
    onRecallQuestion: (Boolean) -> Unit, onRecallStep: (Boolean) -> Unit, onCommit: (Boolean) -> Unit,
) {
    Spacer(Modifier.height(6.dp))
    SettingsGroup("连接") {
        FormField("服务器地址", ovUrl, onUrl)
        SettingsDivider()
        FormField("API Key", ovKey, onKey, masked = !showKeys)
        SettingsDivider()
        FormField("用户名", ovUser, onUser)
    }

    SettingsGroup("自动记忆", subtitle = "控制每轮对话去记忆库捞多少、捞多准") {
        FormSwitchRow("对问题检索（每轮）", ovRecallQuestion, onRecallQuestion,
            icon = Icons.Outlined.Textsms)
        SettingsDivider()
        FormSwitchRow("对问题/助手/工具检索（每步）", ovRecallStep, onRecallStep,
            icon = Icons.Outlined.Psychology)
        SettingsDivider()
        FormSwitchRow("会话自动抓取并提交（commit）", ovCommit, onCommit,
            icon = Icons.Outlined.Cloud)
        SettingsDivider()
        FormField("匹配阈值 (0-1)", ovFindThreshold, onValueChange = { v ->
            onFindThreshold(v.filter { c -> c.isDigit() || c == '.' })
        }, supporting = "相似度低于该值的记忆不会注入")
        SettingsDivider()
        FormField("注入条数 (0=关闭)", ovFindLimit, onValueChange = { v ->
            val filtered = v.filter { c -> c.isDigit() }
            if ((filtered.toIntOrNull() ?: 0) in 0..10) onFindLimit(filtered)
        }, supporting = "最多 10 条，0 表示完全关闭记忆注入")
    }

    SettingsGroup("记忆高级") {
        FormField("Peer ID（留空则按应用自动派生）", ovPeerId, onPeerId)
        SettingsDivider()
        FormSwitchRow("按应用派生 Peer", ovWorkspacePeer, onWorkspacePeer,
            icon = Icons.Outlined.Extension)
    }

    Spacer(Modifier.height(24.dp))
}

@Composable
private fun StoragePage(
    s3Endpoint: String, s3AccessKey: String, s3SecretKey: String, showKeys: Boolean,
    onEndpoint: (String) -> Unit, onAccessKey: (String) -> Unit, onSecretKey: (String) -> Unit,
) {
    Spacer(Modifier.height(6.dp))
    SettingsGroup("连接设置", subtitle = "用于 objstore 技能的 S3 兼容对象存储") {
        FormField("端点", s3Endpoint, onEndpoint)
        SettingsDivider()
        FormField("访问密钥 ID", s3AccessKey, onAccessKey, masked = !showKeys)
        SettingsDivider()
        FormField("秘密访问密钥", s3SecretKey, onSecretKey, masked = !showKeys)
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun SkillHubPage(
    repo: String, branch: String, type: String, base: String, token: String, showKeys: Boolean,
    onRepo: (String) -> Unit, onBranch: (String) -> Unit,
    onType: (String) -> Unit, onBase: (String) -> Unit, onToken: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = LocalTerminalPalette.current
    val config = remember(repo, branch, type, base, token) {
        SkillRepoConfig(repo = repo, branch = branch, base = base, type = type, token = token)
    }

    var installed by remember { mutableStateOf(emptyList<SkillStore.InstalledSkill>()) }
    var localLoading by remember { mutableStateOf(true) }
    var localMessage by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    var remote by remember { mutableStateOf(emptyList<RemoteSkill>()) }
    var remoteLoaded by remember { mutableStateOf(false) }
    var remoteLoading by remember { mutableStateOf(false) }
    var busySkill by remember { mutableStateOf<String?>(null) }
    var remoteMessage by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    var pendingDelete by remember { mutableStateOf<SkillStore.InstalledSkill?>(null) }

    fun reloadLocal() {
        scope.launch {
            installed = withContext(Dispatchers.IO) { SkillStore.list(context) }
            localLoading = false
        }
    }

    LaunchedEffect(Unit) { reloadLocal() }

    // ---------------- 仓库设置 ----------------

    Spacer(Modifier.height(6.dp))
    SettingsGroup("远程技能仓库") {
        FormField("仓库 (owner/repo)", repo, onRepo)
        SettingsDivider()
        FormField("分支", branch, onBranch)
        SettingsDivider()
        FormField("类型 (github/gitea，留空自动)", type, onType)
        SettingsDivider()
        FormField("Gitea 基址 (如 http://192.168.30.181:3000)", base, onBase)
        SettingsDivider()
        FormField("访问令牌（私有仓库，可选）", token, onToken, masked = !showKeys)
        FormHint(
            "配置 Gitea 基址后默认按 gitea 处理；同名技能为覆盖安装（会保留本地 config.json）。"
                + "下载即在进程内执行其代码，仅从可信来源安装。"
        )
    }

    // ---------------- 已安装技能 ----------------

    SettingsHeaderRow(
        title = "已安装 Skills（${installed.size}）",
        subtitle = "关闭开关即对 LLM 隐藏（改写 # status: disable，文件保留）",
        trailing = {
            IconButton(onClick = { localLoading = true; reloadLocal() }) {
                if (localLoading) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = p.accent,
                    )
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "刷新已安装列表",
                        tint = p.muted,
                    )
                }
            }
        },
    )
    SettingsGroup {
        when {
            localLoading -> Box(Modifier.fillMaxWidth().padding(20.dp)) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth(),
                    color = p.accent,
                    trackColor = p.hover,
                )
            }
            installed.isEmpty() -> FormHint("暂无已安装 skill，可从下方远程仓库下载。")
            else -> installed.forEachIndexed { index, skill ->
                InstalledSkillRow(
                    skill = skill,
                    onToggle = { enabled ->
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                SkillStore.setEnabled(context, skill.name, enabled)
                            }
                            if (ok) {
                                localMessage = (
                                    if (enabled) "已启用「${skill.name}」，LLM 可再次调用"
                                    else "已隐藏「${skill.name}」，LLM 不再可见"
                                    ) to false
                                installed = installed.map {
                                    if (it.name == skill.name) it.copy(enabled = enabled) else it
                                }
                                remote = remote.map {
                                    if (it.name == skill.name) it.copy(enabled = enabled) else it
                                }
                            } else {
                                localMessage = ("操作失败：无法写入 ${skill.path}") to true
                            }
                        }
                    },
                    onDelete = { pendingDelete = skill },
                )
                if (index < installed.lastIndex) SettingsDivider(inset = 16.dp)
            }
        }
    }
    localMessage?.let { (text, isError) -> FormNote(text, isError) }

    // ---------------- 远程技能 ----------------

    SettingsHeaderRow(
        title = "远程仓库",
        subtitle = config.label(),
    )
    PillButton(
        text = if (remoteLoaded) "刷新远程列表" else "获取远程技能列表",
        icon = Icons.Outlined.CloudDownload,
        loading = remoteLoading,
        modifier = Modifier.padding(bottom = 10.dp),
    ) {
        scope.launch {
            remoteLoading = true
            remoteMessage = null
            try {
                remote = withContext(Dispatchers.IO) {
                    SkillRepository(context, config).listRemote()
                }
                remoteLoaded = true
                remoteMessage = "已获取 ${remote.size} 个远程 skill" to false
            } catch (e: Exception) {
                remoteMessage = ("获取失败：" + (e.message ?: e.javaClass.simpleName)) to true
            } finally {
                remoteLoading = false
            }
        }
    }
    remoteMessage?.let { (text, isError) -> FormNote(text, isError) }

    if (remoteLoaded && !remoteLoading) {
        if (remote.isEmpty()) {
            FormNote("仓库索引为空")
        } else {
            SettingsGroup {
                remote.forEachIndexed { index, item ->
                    RemoteSkillRow(
                        skill = item,
                        busy = busySkill == item.name,
                        onInstall = {
                            scope.launch {
                                busySkill = item.name
                                remoteMessage = null
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        SkillRepository(context, config).install(item.name)
                                    }
                                    installed = withContext(Dispatchers.IO) { SkillStore.list(context) }
                                    remote = remote.map {
                                        if (it.name == item.name) it.copy(installed = true, enabled = true) else it
                                    }
                                    val extra = when {
                                        result.configKept && result.inherited > 0 ->
                                            "；已按 App 设置更新 ${result.inherited} 项配置"
                                        result.configKept -> "；保留本地 config.json"
                                        result.inherited > 0 ->
                                            "；已从 App 设置填入 ${result.inherited} 项配置"
                                        result.configCreated -> "；已生成 config.json，请按需填写"
                                        else -> ""
                                    }
                                    remoteMessage = (
                                        "已下载「${result.name}」（${result.files.size} 个文件）" + extra
                                        ) to false
                                } catch (e: Exception) {
                                    remoteMessage = ("下载失败：" + (e.message ?: e.javaClass.simpleName)) to true
                                } finally {
                                    busySkill = null
                                }
                            }
                        },
                    )
                    if (index < remote.lastIndex) SettingsDivider(inset = 16.dp)
                }
            }
        }
    }

    Spacer(Modifier.height(24.dp))

    // ---------------- 删除确认 ----------------

    pendingDelete?.let { skill ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = AppRadii.terminal,
            containerColor = p.elevated,
            titleContentColor = p.text,
            textContentColor = p.textSecondary,
            iconContentColor = p.err,
            tonalElevation = 0.dp,
            icon = {
                IconTile(
                    icon = Icons.Outlined.DeleteOutline,
                    tint = p.err,
                    size = 44.dp,
                )
            },
            title = {
                Text(
                    "删除 skill",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.text,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            text = {
                Text(
                    "确定删除「${skill.name}」？文件会立即移除，LLM 将无法再调用。",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = p.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { SkillStore.delete(context, skill.name) }
                            if (ok) {
                                installed = installed.filterNot { it.name == skill.name }
                                remote = remote.map {
                                    if (it.name == skill.name) it.copy(installed = false, enabled = false) else it
                                }
                                localMessage = "已删除「${skill.name}」" to false
                            } else {
                                localMessage = ("删除失败：" + skill.path) to true
                            }
                        }
                    },
                    shape = AppRadii.terminal,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    elevation = null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = p.err,
                        contentColor = p.onAccent,
                    ),
                ) {
                    Text(
                        "删除",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.onAccent,
                    )
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { pendingDelete = null },
                    shape = AppRadii.terminal,
                    border = BorderStroke(1.dp, p.border),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = p.muted),
                ) {
                    Text(
                        "取消",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = p.muted,
                    )
                }
            },
        )
    }
}

@Composable
private fun InstalledSkillRow(
    skill: SkillStore.InstalledSkill,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Extension,
            contentDescription = null,
            tint = if (skill.enabled) p.muted else p.faint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    skill.name,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                SkillTag(
                    if (skill.enabled) "启用" else "已隐藏",
                    if (skill.enabled) p.ok else p.muted,
                )
            }
            if (skill.description.isNotBlank()) {
                Text(
                    skill.description,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = p.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Text(
                "文件夹 · ${skill.name}/",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = p.faint,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        Switch(checked = skill.enabled, onCheckedChange = onToggle, colors = switchColors())
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Outlined.DeleteOutline,
                contentDescription = "删除 ${skill.name}",
                modifier = Modifier.size(18.dp),
                tint = p.err,
            )
        }
    }
}

/** 全站统一的开关配色：开启=accent + 白滑块，关闭=hover 轨道 + 描边 */
@Composable
private fun switchColors(): SwitchColors {
    val p = LocalTerminalPalette.current
    return SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = p.accent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = p.hover,
        uncheckedBorderColor = p.border,
    )
}

/** 远程 skill 行：名称 / 说明 / 平台依赖 / 下载按钮。 */
@Composable
private fun RemoteSkillRow(
    skill: RemoteSkill,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.CloudDownload,
            contentDescription = null,
            tint = if (skill.installed) p.text else p.muted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    skill.name,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                when {
                    skill.installed && skill.enabled -> SkillTag("已安装", p.ok)
                    skill.installed -> SkillTag("已安装 · 已隐藏", p.muted)
                    else -> SkillTag("未安装", p.muted)
                }
            }
            if (skill.description.isNotBlank()) {
                Text(
                    skill.description,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = p.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            val meta = buildList {
                if (skill.platform.isNotEmpty()) add("平台：" + skill.platform.joinToString("/"))
                if (skill.requires.isNotEmpty()) add("依赖：" + skill.requires.joinToString("/"))
            }.joinToString("   ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = p.faint,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = p.accent)
        } else if (skill.installed) {
            OutlinedButton(
                onClick = onInstall,
                shape = AppRadii.terminal,
                border = BorderStroke(1.dp, p.border),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = p.text),
            ) {
                Text(
                    "重新下载",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = p.text,
                )
            }
        } else {
            Button(
                onClick = onInstall,
                shape = AppRadii.terminal,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                elevation = null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = p.accent,
                    contentColor = p.onAccent,
                ),
            ) {
                Text(
                    "下载",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.5.sp,
                    color = p.onAccent,
                )
            }
        }
    }
}

/** 状态徽章：12% 语义色底 + 1dp 同色描边，等宽小字 */
@Composable
private fun SkillTag(text: String, color: Color) {
    Box(
        Modifier
            .clip(AppRadii.terminalSmall)
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.28f), AppRadii.terminalSmall)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = color,
        )
    }
}

@Composable
private fun FeaturesPage(
    skipSsl: Boolean, maxRounds: String, thinkingTimeout: String, backgroundEnabled: Boolean,
    userTips: String, showInjected: Boolean,
    chatUiStream: Boolean, showReasoning: Boolean, showToolCalls: Boolean, showToolEdit: Boolean,
    ctxWindow: String, ctxThreshold: String, ctxRepeatStep: String, ctxHardPercent: String,
    ctxKeepMessages: String, ctxKeepToolChars: String, ctxKeepToolTail: String, ctxAutoCompress: Boolean,
    toolOutputOverflow: Boolean, toolOutputKeepDays: String, toolOutputMaxChars: String,
    agentMd: String,
    onSkipSsl: (Boolean) -> Unit, onMaxRounds: (String) -> Unit, onThinkingTimeout: (String) -> Unit,
    onBackgroundEnabled: (Boolean) -> Unit, onUserTips: (String) -> Unit,
    onShowInjected: (Boolean) -> Unit,
    onChatUiStream: (Boolean) -> Unit, onShowReasoning: (Boolean) -> Unit,
    onShowToolCalls: (Boolean) -> Unit, onShowToolEdit: (Boolean) -> Unit,
    onCtxWindow: (String) -> Unit, onCtxThreshold: (String) -> Unit,
    onCtxRepeatStep: (String) -> Unit, onCtxHardPercent: (String) -> Unit,
    onCtxKeepMessages: (String) -> Unit, onCtxKeepToolChars: (String) -> Unit,
    onCtxKeepToolTail: (String) -> Unit, onCtxAutoCompress: (Boolean) -> Unit,
    onToolOutputOverflow: (Boolean) -> Unit, onToolOutputKeepDays: (String) -> Unit,
    onToolOutputMaxChars: (String) -> Unit,
    onAgentMd: (String) -> Unit,
) {
    Spacer(Modifier.height(6.dp))
    SettingsGroup("聊天界面", subtitle = "控制会话里展示哪些过程信息") {
        FormSwitchRow("新版聊天界面（思考流）", chatUiStream, onChatUiStream,
            icon = Icons.Outlined.Stars)
        SettingsDivider()
        FormSwitchRow("展示思维链内容", showReasoning, onShowReasoning,
            icon = Icons.Outlined.Psychology)
        SettingsDivider()
        FormSwitchRow("展示工具调用", showToolCalls, onShowToolCalls,
            icon = Icons.Outlined.Build)
        SettingsDivider()
        FormSwitchRow("展示编辑工具（script 代码 diff）", showToolEdit, onShowToolEdit,
            icon = Icons.Outlined.Edit)
    }

    SettingsGroup("功能") {
        FormField("最大工具调用轮次", maxRounds,
            onValueChange = { onMaxRounds(it.filter { c -> c.isDigit() }) },
            supporting = "单次回复最多循环调用工具的次数，0 表示不限制")
        SettingsDivider()
        FormField("思考熔断（分钟，0=关闭）", thinkingTimeout,
            onValueChange = { onThinkingTimeout(it.filter { c -> c.isDigit() }) },
            supporting = "超过时长自动中断，避免长任务卡死")
        SettingsDivider()
        FormSwitchRow("后台保活", backgroundEnabled, onBackgroundEnabled,
            icon = Icons.Outlined.Bolt)
        SettingsDivider()
        FormSwitchRow("显示注入信息（skill 名单 / 记忆召回）", showInjected, onShowInjected,
            icon = Icons.Outlined.Visibility)
        SettingsDivider()
        FormSwitchRow("跳过证书验证（自签名 HTTPS）", skipSsl, onSkipSsl,
            icon = Icons.Outlined.Lock,
            supporting = "仅内网自签名服务需要，公网友情提示关闭")
    }

    SettingsGroup("上下文压缩", subtitle = "按模型上下文窗口水位提醒/压缩（0 水位比例表示关闭对应提醒）") {
        FormSwitchRow("自动上下文压缩（硬水位）", ctxAutoCompress, onCtxAutoCompress,
            icon = Icons.Outlined.Tune)
        SettingsDivider()
        FormField("上下文窗口（tokens）", ctxWindow,
            onValueChange = { onCtxWindow(it.filter { c -> c.isDigit() }) },
            supporting = "默认 1000000；用于计算上下文占用比例")
        SettingsDivider()
        FormField("软提醒水位（0-1）", ctxThreshold,
            onValueChange = { onCtxThreshold(it.filter { c -> c.isDigit() || c == '.' }) },
            supporting = "达到该比例提示模型调用 compress_context，默认 0.30")
        SettingsDivider()
        FormField("重复提醒步长（0-1）", ctxRepeatStep,
            onValueChange = { onCtxRepeatStep(it.filter { c -> c.isDigit() || c == '.' }) },
            supporting = "水位再上涨该比例才重复提醒，默认 0.10")
        SettingsDivider()
        FormField("硬水位比例（0-1）", ctxHardPercent,
            onValueChange = { onCtxHardPercent(it.filter { c -> c.isDigit() || c == '.' }) },
            supporting = "先裁剪超长工具结果，再注入压缩指令，默认 0.50")
        SettingsDivider()
        FormField("压缩保留消息数", ctxKeepMessages,
            onValueChange = { onCtxKeepMessages(it.filter { c -> c.isDigit() }) },
            supporting = "压缩后保留最近完整消息单元数，默认 8")
        SettingsDivider()
        FormField("工具结果保留字符", ctxKeepToolChars,
            onValueChange = { onCtxKeepToolChars(it.filter { c -> c.isDigit() }) },
            supporting = "硬水位裁剪/压缩时单条工具结果上限，默认 4000")
        SettingsDivider()
        FormField("工具结果尾部保留字符", ctxKeepToolTail,
            onValueChange = { onCtxKeepToolTail(it.filter { c -> c.isDigit() }) },
            supporting = "保留报错/结论尾部，默认 800")
    }

    SettingsGroup("工具输出落盘") {
        FormSwitchRow("大工具输出自动落盘", toolOutputOverflow, onToolOutputOverflow,
            icon = Icons.Outlined.Save,
            supporting = "超过字符上限时完整原文写入 filesDir/tool_outputs，返回截断结果 + 文件路径")
        SettingsDivider()
        FormField("输出字符上限", toolOutputMaxChars,
            onValueChange = { onToolOutputMaxChars(it.filter { c -> c.isDigit() }) },
            supporting = "默认 20000；超过即落盘并截断")
        SettingsDivider()
        FormField("落盘保留天数", toolOutputKeepDays,
            onValueChange = { onToolOutputKeepDays(it.filter { c -> c.isDigit() }) },
            supporting = "自动清理超过天数的日期目录，默认 7 天")
    }

    SettingsGroup("用户提示") {
        FormField("自定义提示", userTips, onUserTips, singleLine = false)
        FormHint("每个会话注入一次，新会话生效")
    }

    SettingsGroup("AGENT.md", subtitle = "会话知识文件（filesDir/AGENT.md）") {
        FormField("AGENT.md 内容", agentMd, onAgentMd, singleLine = false)
        FormHint("每会话注入一次，新会话生效；超过 16000 字符会截断")
    }

    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ImportPage(
    configUrl: String, importing: Boolean, importMsg: String?, remoteJson: String?,
    accountOptions: List<String>, accountMenuExpanded: Boolean, selectedAccount: String?, loadingAccounts: Boolean,
    onConfigUrl: (String) -> Unit, onImporting: (Boolean) -> Unit, onImportMsg: (String?) -> Unit, onRemoteJson: (String?) -> Unit,
    onAccountOptions: (List<String>) -> Unit, onAccountMenuExpanded: (Boolean) -> Unit, onSelectedAccount: (String?) -> Unit, onLoadingAccounts: (Boolean) -> Unit,
    onRefreshFromPrefs: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Spacer(Modifier.height(6.dp))
    SettingsGroup("配置导入", subtitle = "从远端 JSON 一次性拉齐 Key / 端点 / 记忆配置") {
        FormField("配置地址 (JSON)", configUrl, onConfigUrl)
        if (accountOptions.isNotEmpty()) {
            SettingsDivider()
            SelectField(
                label = "账号",
                value = selectedAccount ?: "",
                placeholder = "选择账号",
                options = accountOptions,
                expanded = accountMenuExpanded,
                onExpandedChange = onAccountMenuExpanded,
                onSelect = onSelectedAccount,
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    PillButton(text = "加载", loading = loadingAccounts, enabled = configUrl.isNotBlank()) {
        onLoadingAccounts(true); onImportMsg(null)
        scope.launch {
            try {
                val json = withContext(Dispatchers.IO) { fetchConfigText(configUrl) }
                AppPreferences.configUrl = configUrl
                onRemoteJson(json)
                val accounts = AppPreferences.listConfigAccounts(json)
                onAccountOptions(accounts)
                onSelectedAccount(if (accounts.size == 1) accounts[0] else null)
                onImportMsg(if (accounts.isEmpty()) "已加载（扁平配置），可直接应用" else "找到 ${accounts.size} 个账号，请选择后应用")
            } catch (e: Exception) {
                onImportMsg("加载失败: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                onLoadingAccounts(false)
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    PillButton(text = "应用配置", loading = importing, enabled = remoteJson != null) {
        onImporting(true); onImportMsg(null)
        scope.launch {
            try {
                val json = remoteJson ?: withContext(Dispatchers.IO) { fetchConfigText(configUrl) }
                val applied = AppPreferences.applyRemoteConfig(json, selectedAccount)
                onRefreshFromPrefs()
                onImportMsg("已应用 $applied 项配置" + if (selectedAccount != null) "（账号: $selectedAccount）" else "")
            } catch (e: Exception) {
                onImportMsg("应用失败: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                onImporting(false)
            }
        }
    }
    if (importMsg != null) FormNote(importMsg, isError = importMsg.startsWith("加载失败") || importMsg.startsWith("应用失败"))
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun AboutPage(updateState: UpdateState, onUpdateState: (UpdateState) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val p = LocalTerminalPalette.current
    Spacer(Modifier.height(6.dp))
    SettingsGroup("说明") {
        InfoRow(Icons.Outlined.Lock, "DeepSeek API Key 是必填项")
        InfoRow(Icons.Outlined.Psychology, "OpenViking 用于长期记忆（可选）")
        InfoRow(Icons.Outlined.Build, "Python 首次使用自动解压")
        InfoRow(Icons.Outlined.Bolt, "设置保存后立即生效")
    }

    SettingsGroup("版本") {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(icon = Icons.Outlined.Info, tint = p.muted)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "版本 ${BuildConfig.VERSION_NAME}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = p.text,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Build ${BuildConfig.VERSION_CODE}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = p.faint,
                )
            }
            when (val state = updateState) {
                is UpdateState.Checking ->
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = p.accent,
                    )

                is UpdateState.Latest -> SkillTag("已是最新", p.ok)

                is UpdateState.Available -> Button(
                    onClick = { openInBrowser(context, state.url) },
                    shape = AppRadii.terminal,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                    elevation = null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = p.accent,
                        contentColor = p.onAccent,
                    ),
                ) {
                    Text(
                        "下载 ${state.version}",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.5.sp,
                        color = p.onAccent,
                    )
                }

                is UpdateState.Error -> Text(
                    state.message,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = p.err,
                    modifier = Modifier.widthIn(max = 120.dp),
                )

                is UpdateState.Idle -> OutlinedButton(
                    onClick = {
                        onUpdateState(UpdateState.Checking)
                        scope.launch {
                            val info = AppUpdater.checkUpdate()
                            onUpdateState(when {
                                info.error.isNotBlank() -> UpdateState.Error(info.error)
                                info.hasUpdate -> UpdateState.Available(
                                    info.latestVersion,
                                    info.downloadUrl,
                                    info.releaseNotes,
                                )
                                else -> UpdateState.Latest
                            })
                        }
                    },
                    shape = AppRadii.terminal,
                    border = BorderStroke(1.dp, p.border),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = p.text),
                ) {
                    Text(
                        "检查更新",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = p.text,
                    )
                }
            }
        }
    }

    // 有新版本时展示发布说明（来自 Release 正文）
    val available = updateState as? UpdateState.Available
    if (available != null && available.notes.isNotBlank()) {
        SettingsGroup("更新内容") { CardText(available.notes) }
    }
    Spacer(Modifier.height(24.dp))
}

// ==================== 卡片内的行与控件 ====================

/** 带副标题与右侧动作的分组头（终端式小标签基线） */
@Composable
private fun SettingsHeaderRow(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalTerminalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "▸ $title",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = p.muted,
                letterSpacing = 0.4.sp,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = p.faint,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        trailing?.invoke()
    }
}

/** 面板内的纯文本块 */
@Composable
private fun CardText(text: String) {
    val p = LocalTerminalPalette.current
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 20.sp,
        color = p.textSecondary,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

/** 说明行：线性图标 + 一句话（关于页的「说明」用） */
@Composable
private fun InfoRow(icon: ImageVector, text: String) {
    val p = LocalTerminalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = p.muted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = p.text,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 结果反馈条：错误用 err、成功用 ok，12% 底色 + 1dp 描边 */
@Composable
private fun FormNote(text: String, isError: Boolean = false) {
    val p = LocalTerminalPalette.current
    val tint = if (isError) p.err else p.ok
    Surface(
        color = tint.copy(alpha = 0.12f),
        shape = AppRadii.terminalSmall,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 0.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isError) Icons.Outlined.Info else Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = p.text,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 面板内提示（紧贴字段下方，左对齐、留白小） */
@Composable
private fun FormHint(text: String) {
    val p = LocalTerminalPalette.current
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 17.sp,
        color = p.faint,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 12.dp),
    )
}

/**
 * 终端式可编辑字段：等宽小标签在上，输入容器 elevated 底 + 1dp 描边，
 * 聚焦时描边转为 accent。masked=密码遮罩，右侧附「显/隐」按钮。
 */
@Composable
private fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    masked: Boolean = false,
    singleLine: Boolean = true,
    readOnly: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: String? = null,
) {
    val p = LocalTerminalPalette.current
    // 失焦即保存：记录是否真正获得过焦点，避免首次组合时 isFocused=false 触发一次多余写入
    val autoSave = LocalSettingsAutoSave.current
    var everFocused by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) p.accent else p.border,
        label = "fieldBorder",
    )

    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 11.dp)
    ) {
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            color = p.muted,
        )
        Spacer(Modifier.height(5.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AppRadii.terminal)
                .background(p.elevated)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = borderColor,
                    shape = AppRadii.terminal,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    readOnly = readOnly,
                    singleLine = singleLine,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = p.text,
                    ),
                    cursorBrush = SolidColor(p.accent),
                    visualTransformation = if (masked && !revealed) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .onFocusChanged { state ->
                            focused = state.isFocused
                            if (state.isFocused) {
                                everFocused = true
                            } else if (everFocused) {
                                everFocused = false
                                autoSave()
                            }
                        },
                )
                if (onClick != null) {
                    Box(Modifier.matchParentSize().clickable { onClick() })
                }
            }
            // 密文字段：就地切换显/隐，不必回一级页改全局开关
            if (masked) {
                IconButton(onClick = { revealed = !revealed }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (revealed) "隐藏" else "显示",
                        modifier = Modifier.size(18.dp),
                        tint = p.muted,
                    )
                }
            }
            if (trailing != null) trailing()
        }
        if (supporting != null) {
            Text(
                supporting,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = p.faint,
                modifier = Modifier.padding(start = 2.dp, top = 5.dp),
            )
        }
    }
}

/**
 * 只读下拉字段：外观与 FormField 的容器一致，右侧加向下箭头；
 * 选项为空时不可点（模型列表需要先刷新）。
 */
@Composable
private fun SelectField(
    label: String,
    value: String,
    options: List<String>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "请选择",
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalTerminalPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 11.dp)
    ) {
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            color = p.muted,
        )
        Spacer(Modifier.height(5.dp))
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(AppRadii.terminal)
                    .background(p.elevated)
                    .border(1.dp, p.border, AppRadii.terminal)
                    .clickable(
                        enabled = options.isNotEmpty(),
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = p.accent.copy(alpha = 0.12f)),
                    ) { onExpandedChange(true) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    value.ifBlank { placeholder },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    color = if (value.isBlank()) p.faint else p.text,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (trailing != null) trailing()
                Icon(
                    Icons.Outlined.ArrowDropDown,
                    contentDescription = "展开",
                    tint = p.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
                containerColor = p.elevated,
                shape = AppRadii.terminal,
                border = BorderStroke(1.dp, p.border),
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                option,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = p.text,
                            )
                        },
                        onClick = { onSelect(option); onExpandedChange(false) },
                    )
                }
            }
        }
    }
}

/** 面板内开关行：可选线性图标 + 标题（+ 说明）+ 右侧 Switch */
@Composable
private fun FormSwitchRow(
    label: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    icon: ImageVector? = null,
    supporting: String? = null,
) {
    val p = LocalTerminalPalette.current
    val autoSave = LocalSettingsAutoSave.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (icon != null) 14.dp else 14.dp,
                end = 12.dp,
                top = 11.dp,
                bottom = 11.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = p.muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                label,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.5.sp,
                color = p.text,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = p.faint,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = {
                onChecked(it)
                // 开关没有失焦事件，切换即写盘
                autoSave()
            },
            colors = switchColors(),
        )
    }
}

/** 主按钮：accent 实底、10dp 圆角、等宽 Bold、通栏、无阴影 */
@Composable
private fun PillButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    val p = LocalTerminalPalette.current
    val alpha = if (enabled && !loading) 1f else 0.45f
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = AppRadii.terminal,
        contentPadding = PaddingValues(vertical = 12.dp),
        elevation = null,
        colors = ButtonDefaults.buttonColors(
            containerColor = p.accent,
            contentColor = p.onAccent,
            disabledContainerColor = p.accent.copy(alpha = 0.35f),
            disabledContentColor = p.onAccent.copy(alpha = 0.7f),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (loading) {
            CircularProgressIndicator(
                Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = p.onAccent.copy(alpha = alpha),
            )
        } else {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = p.onAccent.copy(alpha = alpha),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = p.onAccent.copy(alpha = alpha),
            )
        }
    }
}

/** 新版本跳浏览器下载：应用内不再下载/安装 APK */
private fun openInBrowser(context: Context, url: String) {
    if (url.isBlank()) {
        Toast.makeText(context, "没有可用的下载地址", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        Toast.makeText(
            context,
            "无法打开浏览器: " + (e.message ?: e.javaClass.simpleName),
            Toast.LENGTH_LONG,
        ).show()
    }
}

private fun fetchConfigText(url: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    if (conn is HttpsURLConnection) {
        val trustAll = arrayOf<X509TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, trustAll, SecureRandom())
        conn.sslSocketFactory = ctx.socketFactory
        conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
    }
    conn.connectTimeout = 15000
    conn.readTimeout = 15000
    return conn.inputStream.bufferedReader().readText()
}

private sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data object Latest : UpdateState()
    data class Available(val version: String, val url: String, val notes: String = "") : UpdateState()
    data class Error(val message: String) : UpdateState()
}
