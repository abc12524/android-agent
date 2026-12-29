package com.androidagent.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 终端风格色板 —— 对标 shell-tool（Rich 终端 TUI）视觉语言：
 *   深色：背景 #0D0D0D、抬升面 #141414、边框 #232326、面板描边 #3A3A3F
 *   主强调 bold cyan ≈ #22D3EE；ok/warn/err/blue 分别对应 Rich 的 green/yellow/red/cyan
 *   浅色：保留浅色终端观感（白底 + cyan-700 强调），整体跟随系统。
 */

/** 终端语义色（按深浅主题切换，通过 [LocalTerminalPalette] 或 [terminalPalette] 读取） */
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

val DarkTerminalColors = TerminalColors(
    background = Color(0xFF0D0D0D),
    sidebar = Color(0xFF101010),
    elevated = Color(0xFF141414),
    hover = Color(0xFF1A1A1C),
    selected = Color(0xFF1F1F22),
    border = Color(0xFF232326),
    borderSoft = Color(0xFF1B1B1E),
    panelBorder = Color(0xFF3A3A3F),
    text = Color(0xFFE4E4E7),
    textSecondary = Color(0xFFC4C4CC),
    muted = Color(0xFF7C7C86),
    faint = Color(0xFF5F5F68),
    accent = Color(0xFF22D3EE),
    accentSoft = Color(0xFF67E8F9),
    onAccent = Color(0xFF0D0D0D),
    ok = Color(0xFF4ADE80),
    warn = Color(0xFFFACC15),
    err = Color(0xFFF87171),
    blue = Color(0xFF60A5FA),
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
    ok = Color(0xFF16A34A),
    warn = Color(0xFFCA8A04),
    err = Color(0xFFDC2626),
    blue = Color(0xFF2563EB),
)

/** 默认深色，AndroidAgentTheme 内会按明暗提供对应色板 */
val LocalTerminalPalette = staticCompositionLocalOf { DarkTerminalColors }

// ---------- 兼容旧引用：全部映射到终端色，避免设置页/旧组件编译死角 ----------
val Brand = DarkTerminalColors.accent
val BrandInk = Color(0xFF0E7490)
val BrandSoft = Color(0xFFE0F7FA)
val BrandDark = DarkTerminalColors.accent

val Ink = LightTerminalColors.text
val Ink2 = LightTerminalColors.textSecondary
val Ink3 = LightTerminalColors.muted
val Ink4 = LightTerminalColors.faint
val HairLine = LightTerminalColors.border
val SettingsBg = LightTerminalColors.background
val FieldBg = LightTerminalColors.hover
val CodeBg = LightTerminalColors.elevated
val UserBubbleBg = LightTerminalColors.hover

val InkDark = DarkTerminalColors.text
val InkDark3 = DarkTerminalColors.muted
val DarkBg = DarkTerminalColors.background
val DarkSurface = DarkTerminalColors.elevated
val DarkField = DarkTerminalColors.hover
val DarkHair = DarkTerminalColors.border
val UserBubbleBgDark = DarkTerminalColors.selected
val SettingsBgDark = DarkTerminalColors.sidebar

// ---------- 设置页图标瓦片 / 标签用的强调色板 ----------
/**
 * 终端褐阶下保持可读的语义色：浅色用 600 级深浅、深色用 400 级。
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
val BubbleTool = Color(0xFF1F1F22)
val BubbleToolText = DarkTerminalColors.accent
