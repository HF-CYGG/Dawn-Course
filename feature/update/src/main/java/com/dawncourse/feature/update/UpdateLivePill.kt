package com.dawncourse.feature.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.LocalDawnFeedbackSolidSurface
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette

private data class UpdateLivePillContent(
    val version: String,
    val percent: Int?,
    val verifying: Boolean,
    val ready: Boolean,
)

/**
 * 根内容顶层的后台更新入口。[info] 为空时退场，退场期间保留最后一次文案并立即取消点击。
 * [focusRequester] 可用于关闭前台抽屉后将焦点还给胶囊。
 */
@Composable
fun UpdateLivePill(
    info: UpdateInfo?,
    progressPercent: Int? = null,
    isVerifying: Boolean = false,
    isReadyToInstall: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val current = info?.let {
        UpdateLivePillContent(
            formatUpdateShortVersion(it.versionName),
            progressPercent?.coerceIn(0, 100),
            isVerifying,
            isReadyToInstall,
        )
    }
    var previous by remember { mutableStateOf(current) }
    SideEffect { if (current != null) previous = current }
    val visible = remember { MutableTransitionState(false) }.apply { targetState = current != null }
    val slide = with(LocalDensity.current) { 18.dp.roundToPx() }
    Box(
        modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp).padding(horizontal = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visibleState = visible,
            enter = if (reducedMotion) fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                slideInVertically(DawnMotionTokens.updateLivePillSpring()) { -slide } +
                    scaleIn(DawnMotionTokens.updateLivePillSpring(), initialScale = 0.86f) +
                    fadeIn(tween(DawnMotionTokens.DURATION_QUICK_MS)),
            exit = if (reducedMotion) fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                slideOutVertically(DawnMotionTokens.updateLivePillSpring()) { -slide } +
                    scaleOut(DawnMotionTokens.updateLivePillSpring(), targetScale = 0.86f) +
                    fadeOut(tween(DawnMotionTokens.DURATION_QUICK_MS)),
        ) {
            (current ?: previous)?.let { content ->
                LivePillSurface(content, onClick.takeIf { current != null }, focusRequester)
            }
        }
    }
}

/** 进度环在绘制阶段补间，胶囊以外的布局区域可以继续操作底页。 */
@Composable
private fun LivePillSurface(
    content: UpdateLivePillContent,
    onClick: (() -> Unit)?,
    focusRequester: FocusRequester?,
) {
    val palette = rememberDawnUpdatePalette()
    val reducedMotion = LocalReducedMotion.current
    val accent = if (content.ready) palette.ok else palette.accent
    val percent = if (content.verifying || content.ready) 100 else content.percent
    val progress by animateFloatAsState(
        targetValue = (percent ?: 0) / 100f,
        animationSpec = if (reducedMotion) snap() else
            tween(DawnMotionTokens.DURATION_MENU_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "updatePillRing",
    )
    val label = when {
        content.ready -> stringResource(R.string.update_sheet_pill_ready, content.version)
        content.verifying -> stringResource(R.string.update_sheet_pill_verifying)
        else -> stringResource(R.string.update_sheet_pill_downloading, content.version)
    }
    val value = when {
        content.ready -> stringResource(R.string.update_sheet_pill_install)
        percent != null -> stringResource(R.string.update_sheet_percent, percent)
        else -> null
    }
    val background = if (LocalDawnFeedbackSolidSurface.current) palette.surfaceL1 else palette.livePillBg
    val interaction = remember { MutableInteractionSource() }
    val outerInput = if (onClick == null) Modifier else Modifier
        .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
        .clickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    val capsuleIndication = if (onClick == null) Modifier else Modifier.indication(
        interaction,
        rememberDawnTintPressIndication(inScrollableContainer = false),
    )
    val ringSemantics = when {
        content.ready -> Modifier
        percent != null -> Modifier.progressSemantics(percent / 100f)
        else -> Modifier.progressSemantics()
    }
    Box(Modifier.heightIn(min = 48.dp).then(outerInput), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier.shadow(7.dp, CircleShape).heightIn(min = 36.dp)
                .clip(CircleShape)
                .background(background, CircleShape)
                .then(capsuleIndication)
                .border(1.dp, if (content.ready) palette.ok.copy(alpha = 0.45f) else palette.hairlineStrong, CircleShape)
                .padding(start = 9.dp, end = 13.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(18.dp).then(ringSemantics)) {
                val stroke = 2.6.dp.toPx()
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val corner = Offset(stroke / 2f, stroke / 2f)
                drawArc(palette.hairlineStrong, -90f, 360f, false, corner, arcSize, style = Stroke(stroke))
                if (progress > 0f) {
                    drawArc(accent, -90f, 360f * progress, false, corner, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
            Text(
                label, Modifier.weight(1f, fill = false), color = palette.textPrimary, fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (value != null) {
                Text(
                    value,
                    color = accent,
                    fontSize = 12.sp,
                    fontFamily = if (content.ready) null else FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    style = if (content.ready) TextStyle.Default else TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}
