package com.androidagent.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 终端风格主题（对标 shell-tool Rich TUI）—— 固定浅色：
 *   白底 #FFFFFF / 页面底 #FAFAFA，主强调 cyan-700 #0E7490。
 * 不再跟随系统深色模式切换。
 * Material ColorScheme 字段齐全，设置页的 surfaceContainer* / outlineVariant 均有对比度。
 */
private val LightScheme = lightColorScheme(
    primary = LightTerminalColors.accent,
    onPrimary = LightTerminalColors.onAccent,
    primaryContainer = Color(0xFFE0F7FA),
    onPrimaryContainer = Color(0xFF0B4F5C),
    secondary = LightTerminalColors.muted,
    onSecondary = Color.White,
    tertiary = LightTerminalColors.accentSoft,
    onTertiary = Color.White,
    background = LightTerminalColors.background,
    onBackground = LightTerminalColors.text,
    surface = LightTerminalColors.elevated,
    onSurface = LightTerminalColors.text,
    surfaceVariant = LightTerminalColors.hover,
    onSurfaceVariant = LightTerminalColors.muted,
    surfaceContainerLowest = Color(0xFFF5F5F6),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFFBFBFC),
    surfaceContainerHigh = Color(0xFFF1F1F3),
    surfaceContainerHighest = LightTerminalColors.hover,
    outline = Color(0xFFD4D4D8),
    outlineVariant = LightTerminalColors.border,
    error = LightTerminalColors.err,
    onError = Color.White,
)

/** 终端紧凑排布：正文 15sp / 行高 23sp，元信息 12sp；等宽用于工具/状态/提示符 */
private val AppTypography = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
    ),
)

@Composable
fun AndroidAgentTheme(
    // 固定浅色：保留参数兼容旧调用，但忽略取值
    darkTheme: Boolean = false,
    // 关闭 Material You 取色：终端配色必须固定，否则壁纸会把它染掉
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalTerminalPalette provides LightTerminalColors) {
        MaterialTheme(
            colorScheme = LightScheme,
            typography = AppTypography,
            content = content
        )
    }
}
