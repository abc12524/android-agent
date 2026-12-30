package com.androidagent.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 终端风格色板（仅浅色）—— 对标 shell-tool（Rich 终端 TUI）视觉语言：
 *   白底 #FFFFFF / 页面底 #FAFAFA、描边 #E4E4E7、面板描边 #D4D4D8
 *   主强调 cyan-700 #0E7490；ok/warn/err/blue 对应语义色。
 * 应用固定浅色主题，不再提供深色色板。
 */

/** 终端语义色（通过 [LocalTerminalPalette] 或 [terminalPalette] 读取） */
data class TerminalColors(
    val background: Color,
    val sidebar: Color,
    val elevated: Color,
    val hover: Color,
    val selected: Color,
    val border: Color,
    val borderSoft: Color,
    val panelBorder: Color,
    val text: Color,
    val textSecondary: Color,
    val muted: Color,
    val faint: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val warn: Color,
    val err: Color,
    val blue: Color,
)

val LightTerminalColors = TerminalColors(
    background = Color(0xFFFAFAFA),
    sidebar = Color(0xFFFFFFFF),
    elevated = Color(0xFFFFFFFF),
    hover = Color(0xFFF4F4F5),
    selected = Color(0xFFEFEFF1),
    border = Color(0xFFE4E4E7),
    borderSoft = Color(0xFFEFEFF1),
    panelBorder = Color(0xFFD4D4D8),
    text = Color(0xFF18181B),
    textSecondary = Color(0xFF3F3F46),
    muted = Color(0xFF71717A),
    faint = Color(0xFFA1A1AA),
    accent = Color(0xFF0E7490),
    accentSoft = Color(0xFF0891B2),
    onAccent = Color(0xFFFFFFFF),
    // 语义色按白底 WCAG AA（≥4.5:1）取值：ok/warn 取 700 档，避免 11sp 小字发虚
    ok = Color(0xFF15803D),
    warn = Color(0xFFA16207),
    err = Color(0xFFDC2626),
    blue = Color(0xFF1D4ED8),
)

/** 默认浅色色板 */
val LocalTerminalPalette = staticCompositionLocalOf { LightTerminalColors }

// ---------- 兼容旧引用：全部映射到浅色终端色，避免设置页/旧组件编译死角 ----------
val Brand = LightTerminalColors.accent
val BrandInk = Color(0xFF0E7490)
val BrandSoft = Color(0xFFE0F7FA)
val BrandDark = LightTerminalColors.accent

val Ink = LightTerminalColors.text
val Ink2 = LightTerminalColors.textSecondary
val Ink3 = LightTerminalColors.muted
val Ink4 = LightTerminalColors.faint
val HairLine = LightTerminalColors.border
val SettingsBg = LightTerminalColors.background
val FieldBg = LightTerminalColors.hover
val CodeBg = LightTerminalColors.elevated
/** 用户气泡：accent 稀释到白底（≈8%）的浅青底 + 同色系描边，与终端强调色保持一致 */
val UserBubbleBg = Color(0xFFE8F3F5)
val UserBubbleBorder = Color(0xFFD2E5E9)

// ---------- 设置页图标瓦片 / 标签用的强调色板 ----------
/**
 * 浅色终端下保持可读的语义色。
 * 设置页沿用 `Accent.xxx`，由主题色板统一提供对比度。
 */
object Accent {
    val blue = Color(0xFF426EFE)
    val violet = Color(0xFF8B5CF6)
    val teal = Color(0xFF14B8A6)
    val amber = Color(0xFFF59E0B)
    val rose = Color(0xFFF43F5E)
    val indigo = Color(0xFF6366F1)
    val slate = Color(0xFF64748B)
    val green = Color(0xFF22C55E)
}

// ---------- 兼容旧聊天页引用 ----------
val BubbleUser = LightTerminalColors.hover
val BubbleUserText = LightTerminalColors.text
val BubbleAssistant = LightTerminalColors.elevated
val BubbleAssistantText = LightTerminalColors.text
val BubbleTool = LightTerminalColors.hover
val BubbleToolText = LightTerminalColors.accent
