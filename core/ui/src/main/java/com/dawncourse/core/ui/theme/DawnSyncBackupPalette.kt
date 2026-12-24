package com.dawncourse.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** 同步与备份页面、组卡、次级控件和抽屉共用的局部材质。 */
@Immutable
class DawnSyncBackupPalette internal constructor(
    val surfaceL0: Color,
    val surfaceL1: Color,
    val surfaceL2: Color,
    val surfaceL3: Color,
    val hairline: Color,
    val scrim: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentSoft: Color,
    val success: Color,
    val danger: Color,
    val dangerSoft: Color,
)

private val DarkSyncBackupPalette = DawnSyncBackupPalette(
    surfaceL0 = Color(0xFF0E1015),
    surfaceL1 = Color(0xFF161920),
    surfaceL2 = Color(0xFF1E222B),
    surfaceL3 = Color(0xFF282D38),
    hairline = Color.White.copy(alpha = 0.06f),
    scrim = Color(0xFF04060A).copy(alpha = 0.56f),
    textPrimary = Color(0xFFEEF1F6),
    textSecondary = Color(0xFF8E96A4),
    textTertiary = Color(0xFF5B6270),
    accent = Color(0xFF7FA6FF),
    accentSoft = Color(0xFF7FA6FF).copy(alpha = 0.14f),
    success = Color(0xFF5BD197),
    danger = Color(0xFFE87078),
    dangerSoft = Color(0xFFE87078).copy(alpha = 0.12f),
)

private val LightSyncBackupPalette = DawnSyncBackupPalette(
    surfaceL0 = Color(0xFFF4F5F8),
    surfaceL1 = Color.White,
    surfaceL2 = Color(0xFFF0F2F6),
    surfaceL3 = Color(0xFFE3E7F0),
    hairline = Color(0xFF11151E).copy(alpha = 0.065f),
    scrim = Color(0xFF0F141E).copy(alpha = 0.36f),
    textPrimary = Color(0xFF131720),
    textSecondary = Color(0xFF626A7A),
    textTertiary = Color(0xFF939BAA),
    accent = Color(0xFF2E5BFF),
    accentSoft = Color(0xFF2E5BFF).copy(alpha = 0.10f),
    success = Color(0xFF17945B),
    danger = Color(0xFFD64550),
    dangerSoft = Color(0xFFD64550).copy(alpha = 0.10f),
)

/** 跟随应用当前主题，局部使用设计附件的固定冷灰阶。 */
@Composable
fun rememberDawnSyncBackupPalette(): DawnSyncBackupPalette =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) DarkSyncBackupPalette
    else LightSyncBackupPalette
