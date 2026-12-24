package com.dawncourse.core.ui.theme

import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.dp

/** 通知、确认窗与悬浮抽屉共用的反馈设计令牌。 */
internal object DawnFeedbackTokens {
    val InlineRadius = 16.dp
    val AlertRadius = 34.dp
    val SnapRadius = 38.dp
    val SnapMargin = 8.dp
    val ToastTopGap = 12.dp
    const val SnapPeekFraction = 9f / 16f
    const val SnapExpandedFraction = 0.90f
    const val LightScrimAlpha = 0.20f
    const val DarkScrimAlpha = 0.48f

    fun <T> snapSpring() = spring<T>(dampingRatio = 0.80f, stiffness = 333.33f)
}
