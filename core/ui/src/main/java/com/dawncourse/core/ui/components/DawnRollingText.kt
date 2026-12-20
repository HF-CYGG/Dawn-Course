package com.dawncourse.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.TextStyle
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import kotlin.math.roundToInt

/** 数值增减决定滚动方向，格式始终由调用方按本地语言提供。 */
@Composable
fun DawnRollingNumberText(
    value: Int,
    format: (Int) -> String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
) {
    DawnRollingValue(value, format, modifier, style, color) { from, to ->
        if (to > from) 0.4f else -0.4f
    }
}

/** 时间等已格式化的文本切换时轻微上移。 */
@Composable
fun DawnRollingText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
) {
    DawnRollingValue(text, { it }, modifier, style, color) { _, _ -> 0.18f }
}

/** 视觉上可同时出现两层文字，读屏只保留当前值。 */
@Composable
private fun <T> DawnRollingValue(
    value: T,
    format: (T) -> String,
    modifier: Modifier,
    style: TextStyle,
    color: Color,
    offsetFraction: (T, T) -> Float,
) {
    val numericStyle = style.tabularNumbers()
    if (!LocalDawnToolsAppearance.current || LocalReducedMotion.current) {
        Text(format(value), modifier, color = color, style = numericStyle)
        return
    }
    val rapidTracker = remember { RapidChangeTracker() }
    AnimatedContent(
        targetState = value,
        modifier = modifier.clipToBounds(),
        contentAlignment = Alignment.Center,
        transitionSpec = {
            val duration = DawnMotionTokens.DURATION_QUICK_MS
            val shouldSnap = rapidTracker.shouldSnap(
                target = targetState,
                nowMs = System.nanoTime() / 1_000_000L,
                windowMs = duration.toLong(),
            )
            if (shouldSnap) {
                // 动画窗口内连续高频变更时切换为直接跟手跳变，避免多层重影。
                ContentTransform(
                    targetContentEnter = EnterTransition.None,
                    initialContentExit = ExitTransition.None,
                    sizeTransform = SizeTransform(clip = true) { _, _ -> snap() },
                )
            } else {
                val fraction = offsetFraction(initialState, targetState)
                val easing = DawnMotionTokens.EaseOutStrong
                val enter = slideInVertically(tween(duration, easing = easing)) {
                    (it * fraction).roundToInt()
                } + fadeIn(tween(duration, easing = easing))
                val exit = slideOutVertically(tween(duration, easing = easing)) {
                    (-it * fraction).roundToInt()
                } + fadeOut(tween(duration, easing = easing))
                (enter togetherWith exit).using(SizeTransform(clip = false))
            }
        },
        label = "DawnRollingValue",
    ) { displayed ->
        val semantics = if (displayed == value) Modifier else
            Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Text(format(displayed), modifier = semantics, color = color, style = numericStyle)
    }
}

/** 记录单个动画周期内的变更频次，用于在连点场景下跳过过渡动画。 */
private class RapidChangeTracker {
    private var lastValue: Any? = NO_VALUE
    private var lastChangeAtMs = 0L
    private var burstCount = 0

    fun shouldSnap(target: Any?, nowMs: Long, windowMs: Long): Boolean {
        if (lastValue === NO_VALUE) {
            lastValue = target
            lastChangeAtMs = nowMs
            burstCount = 1
            return false
        }
        if (lastValue == target) return burstCount >= 2
        lastValue = target
        burstCount = if (nowMs - lastChangeAtMs <= windowMs) burstCount + 1 else 1
        lastChangeAtMs = nowMs
        return burstCount >= 2
    }

    private companion object {
        val NO_VALUE = Any()
    }
}
