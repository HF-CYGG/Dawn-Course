package com.dawncourse.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/** 更新画报、诊断、悬浮胶囊及关于页共用的冷灰色阶。 */
@Immutable
data class DawnUpdatePalette(
    /** 页面基底。 */
    val surfaceL0: Color,
    /** 抽屉与分组卡片表面。 */
    val surfaceL1: Color,
    /** 轨道、诊断栏与图标表面。 */
    val surfaceL2: Color,
    /** 常规细分隔线。 */
    val hairline: Color,
    /** 抽屉与胶囊边缘细线。 */
    val hairlineStrong: Color,
    /** 主内容文字。 */
    val textPrimary: Color,
    /** 次级内容文字。 */
    val textSecondary: Color,
    /** 弱化元信息。 */
    val textMuted: Color,
    /** 主操作与进度强调色。 */
    val accent: Color,
    /** 强调色衬底。 */
    val accentSoft: Color,
    /** 画报顶部晨曦微光。 */
    val accentGlow: Color,
    /** 强调填充上的文字。 */
    val accentOn: Color,
    /** 成功与安装就绪色。 */
    val ok: Color,
    /** 成功色衬底。 */
    val okSoft: Color,
    /** 警示色。 */
    val warn: Color,
    /** 警示色衬底。 */
    val warnSoft: Color,
    /** 异常色。 */
    val danger: Color,
    /** 异常色衬底。 */
    val dangerSoft: Color,
    /** 模态窗口遮罩。 */
    val scrim: Color,
    /** 后台下载胶囊半透明表面。 */
    val livePillBg: Color,
)

/** 更新设计指定的视觉圆角，作用域限于更新流程和关于页。 */
object DawnUpdateTokens {
    /** 贴底抽屉顶部圆角。 */
    val SheetTop = 28.dp
    /** 关于页品牌图标圆角。 */
    val AboutLogo = 22.dp
    /** 分组卡片圆角。 */
    val Card = 18.dp
    /** 发布画报品牌图标圆角。 */
    val ReleaseLogo = 16.dp
    /** 主操作与进度轨道圆角。 */
    val PrimaryCta = 15.dp
    /** 关于页检查按钮圆角。 */
    val BarButton = 13.dp
    /** 列表图标底板圆角。 */
    val IconTile = 10.dp
    /** 更新日志分类标签圆角。 */
    val ChangelogTag = 6.dp
}

private val DarkDawnUpdatePalette = DawnUpdatePalette(
    surfaceL0 = Color(0xFF0E1015),
    surfaceL1 = Color(0xFF161920),
    surfaceL2 = Color(0xFF1E222B),
    hairline = Color(0xFFFFFFFF).copy(alpha = 0.065f),
    hairlineStrong = Color(0xFFFFFFFF).copy(alpha = 0.12f),
    textPrimary = Color(0xFFF0F3F8),
    textSecondary = Color(0xFF949CAB),
    textMuted = Color(0xFF5F6778),
    accent = Color(0xFF7FA6FF),
    accentSoft = Color(0xFF7FA6FF).copy(alpha = 0.14f),
    accentGlow = Color(0xFF7FA6FF).copy(alpha = 0.11f),
    accentOn = Color(0xFF0B1221),
    ok = Color(0xFF5BD197),
    okSoft = Color(0xFF5BD197).copy(alpha = 0.13f),
    warn = Color(0xFFF0B45B),
    warnSoft = Color(0xFFF0B45B).copy(alpha = 0.13f),
    danger = Color(0xFFE87078),
    dangerSoft = Color(0xFFE87078).copy(alpha = 0.13f),
    scrim = Color(0xFF04060A).copy(alpha = 0.66f),
    livePillBg = Color(0xFF181C24).copy(alpha = 0.92f),
)

private val LightDawnUpdatePalette = DawnUpdatePalette(
    surfaceL0 = Color(0xFFF4F5F8),
    surfaceL1 = Color(0xFFFFFFFF),
    surfaceL2 = Color(0xFFF1F3F7),
    hairline = Color(0xFF10141C).copy(alpha = 0.07f),
    hairlineStrong = Color(0xFF10141C).copy(alpha = 0.13f),
    textPrimary = Color(0xFF11151E),
    textSecondary = Color(0xFF5A6272),
    textMuted = Color(0xFF8E96A6),
    accent = Color(0xFF2E5BFF),
    accentSoft = Color(0xFF2E5BFF).copy(alpha = 0.10f),
    accentGlow = Color(0xFF2E5BFF).copy(alpha = 0.09f),
    accentOn = Color(0xFFFFFFFF),
    ok = Color(0xFF17945B),
    okSoft = Color(0xFF17945B).copy(alpha = 0.11f),
    warn = Color(0xFFC87F14),
    warnSoft = Color(0xFFC87F14).copy(alpha = 0.11f),
    danger = Color(0xFFD64550),
    dangerSoft = Color(0xFFD64550).copy(alpha = 0.10f),
    scrim = Color(0xFF0F121A).copy(alpha = 0.42f),
    livePillBg = Color(0xFFFFFFFF).copy(alpha = 0.94f),
)

/** 使用当前 Compose 主题判定明暗色阶，以响应应用内主题切换。 */
@Composable
fun rememberDawnUpdatePalette(): DawnUpdatePalette =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) DarkDawnUpdatePalette
    else LightDawnUpdatePalette
