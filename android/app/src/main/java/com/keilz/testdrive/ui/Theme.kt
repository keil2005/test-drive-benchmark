package com.keilz.testdrive.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * 应用主题（M5 视觉优化）。
 * 引入统一的明/暗 colorScheme + 数据语义色 tokens，替换原先散落各处的硬编码 0xFF 色值。
 *
 * 数据语义色（基准/试驾/胜负/中性）独立于 colorScheme，专供图表、地图、选中态使用：
 * - baseBlue / trialRed：基准/试驾的「身份色」，与 error 红严格区分（trial 用偏橙朱红）。
 * - good / bad：胜负语义，用 ✓/✗ 符号 + 绿/灰表达，不用红表示「差」以避免与试驾红冲突。
 * - axis：轴线/分隔线中性灰（替代原 0xFFBDBDBD）。
 */

// ── 数据语义色 tokens（不进 colorScheme） ────────────────────────────────
object AppColors {
    // 基准 / 试驾 身份色
    val BaseBlue = Color(0xFF1976D2)
    val BaseBlueDark = Color(0xFF64B5F6)
    val TrialRed = Color(0xFFE64A19)
    val TrialRedDark = Color(0xFFFF8A65)

    // 胜负
    val Good = Color(0xFF2E7D32)
    val GoodDark = Color(0xFF81C784)

    // 中性（轴线/分隔线）
    val AxisLight = Color(0xFF9AA0A6)
    val AxisDark = Color(0xFF5F6368)
}

/** 根据当前是否深色模式取数据语义色 */
@Composable
fun baseColor(): Color = if (isSystemInDarkTheme()) AppColors.BaseBlueDark else AppColors.BaseBlue

@Composable
fun trialColor(): Color = if (isSystemInDarkTheme()) AppColors.TrialRedDark else AppColors.TrialRed

@Composable
fun goodColor(): Color = if (isSystemInDarkTheme()) AppColors.GoodDark else AppColors.Good

@Composable
fun axisColor(): Color = if (isSystemInDarkTheme()) AppColors.AxisDark else AppColors.AxisLight

// ── 明/暗 colorScheme ──────────────────────────────────────────────────
private val LightColors = lightColorScheme(
    primary = Color(0xFF0A58CA),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E2FF),
    onPrimaryContainer = Color(0xFF001A42),
    secondary = Color(0xFF00639B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE5FF),
    onSecondaryContainer = Color(0xFF001D32),
    tertiary = Color(0xFFB26A00),
    onTertiary = Color(0xFFFFFFFF),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFBFBFF),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFFBFBFF),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFE1E2E8),
    onSurfaceVariant = Color(0xFF44474E),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6CF)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF00315F),
    primaryContainer = Color(0xFF004785),
    onPrimaryContainer = Color(0xFFD7E2FF),
    secondary = Color(0xFF7FC8FF),
    onSecondary = Color(0xFF00344F),
    secondaryContainer = Color(0xFF004B72),
    onSecondaryContainer = Color(0xFFCEE5FF),
    tertiary = Color(0xFFFFB95C),
    onTertiary = Color(0xFF4A2700),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF141619),
    onBackground = Color(0xFFE3E2E6),
    surface = Color(0xFF141619),
    onSurface = Color(0xFFE3E2E6),
    surfaceVariant = Color(0xFF2E3035),
    onSurfaceVariant = Color(0xFFC4C6CF),
    outline = Color(0xFF8F9198),
    outlineVariant = Color(0xFF44474E)
)

private val AppTypography = Typography().let { base ->
    // 保留默认，仅微调：标题稍重、正文行高略增（后续可扩展）
    base
}

@Composable
fun TestDriveTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AppTypography,
        content = content
    )
}
