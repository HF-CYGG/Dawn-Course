package com.dawncourse.core.ui.components

import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.feedback.DawnFeedbackWindowSlot
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * 通用日期选择对话框
 *
 * 日期文案服从应用配置，月份和所选日期沿用调用方传入的语种与 UTC 日历契约。
 *
 * @param state DatePickerState，用于控制选中的日期
 * @param onDismissRequest 取消/关闭对话框的回调
 * @param onConfirm 确认选择的回调
 * @param title 对话框标题，默认取应用资源
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DawnDatePickerDialog(
    state: DatePickerState,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    title: String = stringResource(R.string.dawn_date_select)
) {
    val colors = DatePickerDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    DatePickerDialog(
        onDismissRequest = onDismissRequest,
        shape = RoundedCornerShape(28.dp),
        colors = colors,
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.dawn_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(R.string.dawn_cancel)) }
        },
    ) {
        DawnFeedbackWindowSlot()
        DawnDatePickerBody(state, Modifier, title, colors)
    }
}

/** 在调用者持有的 Sheet 或页面里展示同一日历，选中结果沿用状态中的 UTC 毫秒。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DawnDatePickerContent(
    state: DatePickerState,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    DawnDatePickerBody(
        state, modifier, title,
        DatePickerDefaults.colors(containerColor = Color.Transparent),
    )
}

/** 内嵌和对话框共用本地化日期标题。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DawnDatePickerBody(state: DatePickerState, modifier: Modifier, title: String?, colors: DatePickerColors) {
    val formatter = remember(state.locale) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(state.locale)
    }
    DatePicker(
        state = state,
        modifier = modifier,
        colors = colors,
        title = title?.let { text ->
            @Composable {
                Text(text, modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp))
            }
        },
        headline = {
            val dateText = state.selectedDateMillis?.let { millis ->
                Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate().format(formatter)
            } ?: stringResource(R.string.dawn_date_empty)
            Text(
                text = dateText,
                modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                style = MaterialTheme.typography.headlineLarge.tabularNumbers(),
            )
        },
    )
}

/** 使用左上缩放锚点的通用下拉菜单。 */
@Composable
fun AnimatedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedDropdownMenuContent(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        content = content,
    )
}

/**
 * 带可中断角点展开动画的通用下拉菜单
 *
 * 使用原生 Popup 生命周期和单一进度控制缩放、透明度及卸载，支持快速反转。
 *
 * @param expanded 是否展开
 * @param onDismissRequest 关闭请求回调
 * @param modifier 外部修饰符
 * @param transformOrigin 根据触发按钮所在位置指定的缩放锚点
 * @param content 菜单内容
 */
@Composable
fun AnimatedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    transformOrigin: TransformOrigin,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedDropdownMenuContent(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        transformOrigin = transformOrigin,
        content = content,
    )
}

/** 调用方在有效的可见绘制中显式负责调用 [ContentDrawScope.drawContent]。 */
@Composable
fun AnimatedDropdownMenuWithVisibleDraw(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    drawVisibleContent: ContentDrawScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedDropdownMenuContent(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        drawVisibleContent = drawVisibleContent,
        content = content,
    )
}

/** 普通菜单与可见绘制入口共用动画、位置和窗口。 */
@Composable
private fun AnimatedDropdownMenuContent(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    transformOrigin: TransformOrigin = TransformOrigin(0.12f, 0f),
    drawVisibleContent: (ContentDrawScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val progress = remember { Animatable(0f) }
    val hasVisibleProgress by remember { derivedStateOf { progress.value > 0f } }
    val durationMillis = when {
        reducedMotion -> DawnMotionTokens.DURATION_REDUCED_MS
        expanded -> DawnMotionTokens.DURATION_MENU_MS
        else -> DawnMotionTokens.DURATION_MENU_EXIT_MS
    }
    LaunchedEffect(expanded, durationMillis) {
        // 反转时从当前进度续播，同一条曲线负责透明度和缩放。
        val target = if (expanded) 1f else 0f
        if (progress.value != target) {
            progress.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis, easing = DawnMotionTokens.EaseOutStrong),
            )
        }
    }

    // 关闭落在开场中途时也保留窗口，直至这一次退场完成。
    if (expanded || hasVisibleProgress) {
        val currentExpanded by rememberUpdatedState(expanded)
        val dismiss by rememberUpdatedState(onDismissRequest)
        val verticalMargin = with(LocalDensity.current) { 48.dp.roundToPx() }
        var popupOrigin by remember { mutableStateOf(transformOrigin) }
        val positionProvider = remember(verticalMargin, transformOrigin) {
            DawnMenuPositionProvider(verticalMargin, transformOrigin) { popupOrigin = it }
        }

        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = { if (currentExpanded) dismiss() },
            properties = if (expanded) OpenMenuProperties else ClosingMenuProperties,
        ) {
            if (expanded) DawnFeedbackWindowSlot(suppressToasts = true)
            val semantics = if (expanded) Modifier else Modifier.clearAndSetSemantics {
                hideFromAccessibility()
            }
            val visibleDraw = if (drawVisibleContent == null) Modifier else Modifier.drawWithContent {
                // 在绘制阶段观察与透明度同源的进度。由零转为可见时会使透明帧的绘制缓存失效。
                if (currentExpanded && hasVisibleProgress && size.width > 0f && size.height > 0f) {
                    drawVisibleContent()
                } else {
                    drawContent()
                }
            }
            Surface(
                modifier = semantics.graphicsLayer {
                    val fraction = progress.value.coerceIn(0f, 1f)
                    val scale = if (reducedMotion) 1f else 0.94f + 0.06f * fraction
                    alpha = fraction
                    scaleX = scale
                    scaleY = scale
                    this.transformOrigin = popupOrigin
                },
                shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
                color = MenuDefaults.containerColor,
                tonalElevation = MenuDefaults.TonalElevation,
                shadowElevation = MenuDefaults.ShadowElevation,
            ) {
                Column(
                    modifier = modifier.then(visibleDraw).padding(vertical = 8.dp)
                        .width(IntrinsicSize.Max)
                        .verticalScroll(rememberScrollState()),
                    content = content,
                )
            }
        }
    }
}

/** 展开期间由系统窗口处理返回、外部点击和焦点。 */
private val OpenMenuProperties = PopupProperties(focusable = true)

/** 退场窗口只绘制，让触发控件可以立即再次打开菜单。 */
private val ClosingMenuProperties = PopupProperties(
    flags = FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE,
    inheritSecurePolicy = true,
    dismissOnBackPress = false,
    dismissOnClickOutside = false,
    excludeFromSystemGesture = false,
)

/** 按锚点对齐，在可见窗口内换边或靠边，翻到上方时同步翻转动画支点。 */
private class DawnMenuPositionProvider(
    private val verticalMargin: Int,
    private val origin: TransformOrigin,
    private val onOriginChanged: (TransformOrigin) -> Unit,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val width = popupContentSize.width
        val height = popupContentSize.height
        val leftAligned = anchorBounds.left
        val rightAligned = anchorBounds.right - width
        val startAligned = if (layoutDirection == LayoutDirection.Ltr) leftAligned else rightAligned
        val endAligned = if (layoutDirection == LayoutDirection.Ltr) rightAligned else leftAligned
        val maxLeft = (windowSize.width - width).coerceAtLeast(0)
        val left = when {
            startAligned in 0..maxLeft -> startAligned
            endAligned in 0..maxLeft -> endAligned
            anchorBounds.center.x < windowSize.width / 2 -> 0
            else -> maxLeft
        }

        // 低窗口或长菜单的留白随可用高度收缩，滚动视口保持在屏幕内。
        val maxTop = (windowSize.height - height).coerceAtLeast(0)
        val margin = verticalMargin.coerceAtMost(maxTop / 2)
        val safeTop = margin
        val safeBottom = maxTop - margin
        val belowAnchor = anchorBounds.bottom
        val aboveAnchor = anchorBounds.top - height
        val centeredAtAnchor = anchorBounds.top - height / 2
        val top = when {
            belowAnchor in safeTop..safeBottom -> belowAnchor
            aboveAnchor in safeTop..safeBottom -> aboveAnchor
            centeredAtAnchor in safeTop..safeBottom -> centeredAtAnchor
            anchorBounds.center.y < windowSize.height / 2 -> safeTop
            else -> safeBottom
        }

        val pivotY = when {
            top >= anchorBounds.bottom -> origin.pivotFractionY
            top + height <= anchorBounds.top -> 1f - origin.pivotFractionY
            height == 0 -> origin.pivotFractionY
            else -> {
                val start = maxOf(top, anchorBounds.top)
                val end = minOf(top + height, anchorBounds.bottom)
                (start - top + (end - start) / 2f) / height
            }
        }
        onOriginChanged(TransformOrigin(origin.pivotFractionX, pivotY))
        return IntOffset(left, top)
    }
}
