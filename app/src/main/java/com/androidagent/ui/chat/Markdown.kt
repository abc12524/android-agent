package com.androidagent.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.DefaultMarkdownColors
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownPadding
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.markdownAlertColors
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import com.androidagent.ui.theme.AppRadii
import com.androidagent.ui.theme.LocalTerminalPalette
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

// ==================== Markdown 渲染 ====================
//
// 终端 TUI 风格（对标 shell-tool 的 Rich 输出）：
//   正文 15sp / 行高 23sp、段间距 8dp（紧凑但不挤）
//   标题左对齐加粗（对齐 console.flatten_headings 的语义），不走居中大字
//   代码块 等宽 12.5sp / 行高 19sp，白底 + 灰描边 + 语法高亮（浅色主题）
//   行内代码用 accent cyan；分隔线用边框色；表格等宽紧凑尺寸

/** 流式长正文渲染节流阈值：达到该字数后按 120ms 节奏重解析 Markdown（对齐 kelivo-agent） */
private const val STREAM_RENDER_DEBOUNCE_CHARS = 8000
private const val STREAM_RENDER_DEBOUNCE_MS = 120L

@Composable
internal fun MarkdownBody(content: String, fillWidth: Boolean = true, streaming: Boolean = false) {
    val renderText = rememberStreamingRenderText(content, streaming)
    val media = remember(renderText) { MediaParser.parse(renderText) }
    val components = remember {
        markdownComponents(
            codeFence = { model -> ChatCodeBlock(model, fence = true) },
            codeBlock = { model -> ChatCodeBlock(model, fence = false) },
            horizontalRule = { RuleDivider() },
            table = { model -> AutoSizedTable(model) },
        )
    }
    val state = rememberMarkdownState(content = media.text, retainState = true)
    val typography = chatMarkdownTypography()
    val colors = chatMarkdownColors()
    val padding = chatMarkdownPadding()
    val dimens = markdownDimens(
        dividerThickness = 1.dp,
        codeBackgroundCornerSize = 12.dp,
        blockQuoteThickness = 2.dp,
    )
    Column(
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (media.text.isNotBlank()) {
            SelectionContainer {
                Markdown(
                    markdownState = state,
                    components = components,
                    typography = typography,
                    colors = colors,
                    padding = padding,
                    dimens = dimens,
                    modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
                )
            }
        }
        media.images.forEach { item ->
            MediaImage(
                source = item.source,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
        }
        media.audios.forEach { item ->
            AudioAttachmentPlayer(source = item.source, label = item.label)
        }
    }
}

/**
 * 流式正文渲染节流（对齐 kelivo `MarkdownWithCodeHighlight`）：
 * 短文本/非流式立即跟随；streaming 且 ≥ 8000 字时每 120ms 才把最新文本交给 Markdown 重解析，
 * 避免长回复每拍全量重排导致掉帧。定时循环只在节流态启动，不随每个 delta 重置。
 */
@Composable
private fun rememberStreamingRenderText(text: String, streaming: Boolean): String {
    val latest by rememberUpdatedState(text)
    val throttled = streaming && text.length >= STREAM_RENDER_DEBOUNCE_CHARS
    var rendered by remember { mutableStateOf(text) }
    // 非节流态：同步记录最新文本（进入节流时的起点），并直接返回最新
    SideEffect { if (!throttled) rendered = latest }
    LaunchedEffect(throttled) {
        if (!throttled) return@LaunchedEffect
        rendered = latest
        while (isActive) {
            delay(STREAM_RENDER_DEBOUNCE_MS)
            val cur = latest
            if (rendered != cur) rendered = cur
        }
    }
    return if (throttled) rendered else latest
}

/** 正文/列表 15sp·行高 23sp；代码等宽 12.5/19；标题左对齐加粗、层级收窄 */
@Composable
private fun chatMarkdownTypography(): MarkdownTypography {
    val p = LocalTerminalPalette.current
    val body = TextStyle(
        fontSize = 15.sp,
        lineHeight = 23.sp,
        color = p.text,
    )
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
        color = p.text,
    )
    return markdownTypography(
        text = body,
        paragraph = body,
        list = body,
        bullet = body.copy(color = p.muted),
        ordered = body.copy(color = p.muted),
        quote = body.copy(color = p.textSecondary),
        code = mono,
        // 行内代码：accent cyan（对齐 THEME["markdown.code"]）
        inlineCode = mono.copy(fontSize = 13.sp, lineHeight = 20.sp, color = p.accent),
        // 标题降级为左对齐加粗独立行（对齐 flatten_headings）
        h1 = body.copy(fontSize = 19.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold),
        h2 = body.copy(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold),
        h3 = body.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
        h4 = body.copy(fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold),
        h5 = body.copy(fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
        h6 = body.copy(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        table = mono.copy(fontSize = 12.sp, lineHeight = 18.sp),
    )
}

/** 代码块底色 / 行内 chip 底色 / 分隔线颜色（固定浅色：白底面板 + 灰描边） */
@Composable
private fun chatMarkdownColors(): MarkdownColors {
    val p = LocalTerminalPalette.current
    return DefaultMarkdownColors(
        text = p.text,
        codeBackground = p.elevated,
        inlineCodeBackground = p.hover,
        dividerColor = p.border,
        tableBackground = Color.Transparent,
        alert = markdownAlertColors(),
    )
}

/** 块间距 8dp（终端紧凑排布），列表缩进 16dp */
@Composable
private fun chatMarkdownPadding(): MarkdownPadding = markdownPadding(
    block = 8.dp,
    list = 4.dp,
    listItemTop = 3.dp,
    listItemBottom = 3.dp,
    listIndent = 16.dp,
    codeBlock = PaddingValues(0.dp),
    blockQuote = PaddingValues(horizontal = 10.dp),
    blockQuoteText = PaddingValues(vertical = 2.dp),
)

// ==================== 代码块 ====================

@Composable
private fun ChatCodeBlock(model: MarkdownComponentModel, fence: Boolean) {
    val style = model.typography.code
    if (fence) {
        MarkdownCodeFence(model.content, model.node, style) { code, language, st ->
            CodeSurface(code, language, st)
        }
    } else {
        MarkdownCodeBlock(model.content, model.node, style) { code, language, st ->
            CodeSurface(code, language, st)
        }
    }
}

/** 代码块外壳：头部（语言 + 复制）+ 分隔线 + 高亮正文（终端面板样式） */
@Composable
private fun CodeSurface(code: String, language: String?, style: TextStyle) {
    val p = LocalTerminalPalette.current
    val bg = p.elevated
    val labelColor = p.muted
    val hairline = p.border

    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    val highlighted = remember(code, language) { highlightCode(code, language, dark = false) }
    val label = language?.trim()?.takeIf { it.isNotBlank() } ?: "代码"

    Column(
        Modifier
            .fillMaxWidth()
            .clip(AppRadii.terminal)
            .background(bg)
            .border(1.dp, p.border, AppRadii.terminal),
    ) {
        // 头部：语言标签（等宽小写、灰）+ 右侧复制
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                        scope.launch {
                            delay(1500)
                            copied = false
                        }
                    }
                    .height(32.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CopyGlyph(tint = labelColor, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (copied) "已复制" else "复制",
                    fontSize = 11.sp,
                    color = labelColor,
                )
            }
        }

        // 头身分隔线
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(hairline),
        )

        Text(
            text = highlighted,
            style = style,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** 复制图标（两个圆角矩形叠角），不引 material-icons-extended */
@Composable
private fun CopyGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val r = w * 0.18f
        // 后面那张纸（右上）
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.10f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        // 前面那张纸（左下）
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.10f, h * 0.34f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/** snipme/highlights：按语言着色，未知语言按纯文本处理 */
private fun highlightCode(code: String, language: String?, dark: Boolean): AnnotatedString {
    val syntax = language
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { SyntaxLanguage.getByName(it) }.getOrNull() }
    return runCatching {
        val builder = Highlights.Builder().theme(SyntaxThemes.default(darkMode = dark))
        val spans = builder.code(code)
            .let { if (syntax != null) it.language(syntax) else it }
            .build()
            .getHighlights()
        buildAnnotatedString {
            append(code)
            spans.forEach { span ->
                val style = when (span) {
                    is ColorHighlight -> SpanStyle(color = Color(span.rgb))
                    is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
                }
                val start = span.location.start.coerceIn(0, code.length)
                val end = span.location.end.coerceIn(start, code.length)
                if (start < end) addStyle(style, start, end)
            }
        }
    }.getOrElse { AnnotatedString(code) }
}

/** 分隔线：终端细边框色，90% 宽居中 */
@Composable
private fun RuleDivider() {
    val color = LocalTerminalPalette.current.border
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth(0.9f)
                .height(1.dp)
                .background(color),
        )
    }
}

// ==================== 表格 ====================

/** 内容自适应的 markdown 表格：外边框 + 行分隔线，列宽按单元格文本估算。 */
@Composable
private fun AutoSizedTable(model: MarkdownComponentModel) {
    val p = LocalTerminalPalette.current
    val line = p.border
    val headerBg = p.hover
    val bodyBg = p.elevated
    val shape = AppRadii.terminal
    val src = model.content
    val style = model.typography.table
    val density = LocalDensity.current

    val rows = remember(model.node) {
        model.node.children
            .filter { it.type == GFMElementTypes.HEADER || it.type == GFMElementTypes.ROW }
            .map { row -> row.children.filter { it.type == GFMTokenTypes.CELL } }
    }
    val colCount = rows.maxOfOrNull { it.size } ?: 0

    val colWidths = remember(model.node, src, density) {
        val em = with(density) { 14.sp.toPx() }
        val pad = with(density) { 26.dp.toPx() }
        val minW = with(density) { 44.dp.toPx() }
        val maxW = with(density) { 260.dp.toPx() }
        Array(colCount) { c ->
            var w = em * 2f
            rows.forEach { r ->
                r.getOrNull(c)?.let { cell ->
                    var cw = 0f
                    for (ch in src.substring(cell.startOffset, cell.endOffset)) {
                        cw += if (ch.code > 0x2E80) em else em * 0.55f
                    }
                    if (cw > w) w = cw
                }
            }
            (w + pad).coerceIn(minW, maxW)
        }
    }

    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(
            Modifier
                .border(1.dp, line, shape)
                .clip(shape)
                .background(bodyBg),
        ) {
            rows.forEachIndexed { ri, cells ->
                Row(
                    Modifier
                        .background(if (ri == 0) headerBg else Color.Transparent)
                        .drawBehind {
                            val stroke = 0.8f.dp.toPx()
                            var x = 0f
                            for (i in 0 until cells.size - 1) {
                                x += colWidths.getOrElse(i) { 0f }
                                drawLine(line, Offset(x, 0f), Offset(x, size.height), stroke)
                            }
                            if (ri != rows.lastIndex) {
                                val y = size.height - stroke / 2f
                                drawLine(line, Offset(0f, y), Offset(size.width, y), stroke)
                            }
                        },
                ) {
                    cells.forEachIndexed { ci, cell ->
                        Box(
                            Modifier
                                .width(with(density) { colWidths.getOrElse(ci) { 0f }.toDp() })
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            MarkdownTableBasicText(
                                content = src,
                                cell = cell,
                                style = if (ri == 0) style.copy(fontWeight = FontWeight.Bold) else style,
                                maxLines = Int.MAX_VALUE,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
    }
}
