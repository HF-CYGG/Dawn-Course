package com.dawncourse.core.ui.feedback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalDawnSettingsSheetSurface
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnElasticPressScale
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val LocalSnapSheetInteractive = staticCompositionLocalOf { true }

/**
 * 双档悬浮抽屉。正常视口内标题和 [footer] 固定，空间不足时整区可滚动。
 * [isBusy] 暂停关闭和抽屉手势，正文与业务按钮的可用性由调用方绑定。
 * [securePolicy] 直接应用到原生模态窗口。
 * [onCloseIntentChanged] 在接受关闭或关闭回弹时通知调用方，最终退出仍由 [onDismissRequest] 交付。
 * [onBackRequest] 仅接收原生窗口交付的系统返回，返回 `true` 表示已处理内页回退。
 * [peekFraction] 调整常规档目标高度，扩展档继续使用原生固定锚点。空值使用标准常规档。
 * [bodyKey] 变化时重置正文滚动位置。标题和 [header] 在常规视口中固定。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DawnSnapSheet(
    onDismissRequest: () -> Unit,
    title: String,
    isBusy: Boolean = false,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    footer: (@Composable () -> Unit)? = null,
    onCloseIntentChanged: ((Boolean) -> Unit)? = null,
    onBackRequest: (() -> Boolean)? = null,
    peekFraction: Float? = null,
    bodyKey: Any? = null,
    leading: (@Composable () -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val reduceMotion by rememberUpdatedState(reduced)
    val busy by rememberUpdatedState(isBusy)
    val onDismiss by rememberUpdatedState(onDismissRequest)
    val onCloseIntent by rememberUpdatedState(onCloseIntentChanged)
    val onBack by rememberUpdatedState(onBackRequest)
    val mayChange = remember { { next: SheetValue -> next != SheetValue.Hidden || !busy } }
    val state = rememberStandardBottomSheetState(
        initialValue = SheetValue.Hidden,
        confirmValueChange = mayChange,
        skipHiddenState = false,
    )
    val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = state)
    var exitRequested by remember { mutableStateOf(false) }
    var delivered by remember { mutableStateOf(false) }
    var hasBeenVisible by remember(state) { mutableStateOf(false) }
    var reopenRequest by remember { mutableIntStateOf(0) }
    var releasedForClose by remember(state) { mutableStateOf(false) }
    val closing = exitRequested || delivered || (state.isAnimationRunning && state.targetValue == SheetValue.Hidden)
    val dismiss: () -> Unit = {
        if (!busy && !exitRequested && !delivered) {
            exitRequested = true
            onCloseIntent?.invoke(true)
        }
    }
    val deliverDismiss = {
        if (!busy && !delivered) {
            delivered = true
            onDismiss()
        }
    }
    val opacity = remember { Animatable(if (reduced) 0f else 1f) }
    // 锚点动画可被手势或尺寸变化打断，透明度始终由窗口退场状态决定。
    LaunchedEffect(reduced, exitRequested) {
        if (reduced) {
            opacity.animateTo(if (exitRequested) 0f else 1f, tween(DawnMotionTokens.DURATION_REDUCED_MS))
        } else {
            opacity.snapTo(1f)
        }
    }
    LaunchedEffect(state) {
        var settlingClosed = false
        snapshotFlow {
            Triple(
                state.isVisible,
                onCloseIntent != null && !busy && state.isAnimationRunning && state.targetValue == SheetValue.Hidden,
                releasedForClose,
            )
        }.collect { (visible, runningClose, released) ->
            if (visible) {
                hasBeenVisible = true
                // 原生手势须先实际松手，再由 Material 启动朝 Hidden 的收尾动画。拖动中的预估目标不交付。
                if (released && runningClose && !exitRequested && !delivered && !settlingClosed) {
                    settlingClosed = true
                    onCloseIntent?.invoke(true)
                } else if (settlingClosed && !runningClose) {
                    settlingClosed = false
                    releasedForClose = false
                    if (!exitRequested && !delivered) onCloseIntent?.invoke(false)
                }
            } else if (hasBeenVisible && !exitRequested) {
                if (busy) {
                    if (settlingClosed) onCloseIntent?.invoke(false)
                    settlingClosed = false
                    releasedForClose = false
                    reopenRequest++
                } else {
                    deliverDismiss()
                }
            }
        }
    }

    // 只观察 Edu 主动订阅的松手事件，原生抽屉仍独立处理锚点、速度和手势消费。
    val observeRelease = if (onCloseIntentChanged == null) Modifier else Modifier.pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.changedToDownIgnoreConsumed() }) releasedForClose = false
                if (event.changes.none { it.pressed } && event.changes.any { it.changedToUp() }) {
                    releasedForClose = state.isVisible && !busy
                }
            }
        }
    }

    DawnModalWindow(
        onDismissRequest = {
            // 外部点按由遮罩处理。系统优先让 IME 消费返回，再交给此窗口。
            if (!busy && !closing && onBack?.invoke() != true) dismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = !isBusy && !closing,
            dismissOnClickOutside = false,
            securePolicy = securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val focus = LocalFocusManager.current
        val density = LocalDensity.current
        val imeVisible = WindowInsets.ime.getBottom(density) > 0
        LaunchedEffect(closing) {
            if (closing) focus.clearFocus(force = true)
        }
        val palette = rememberDawnSettingsSurfacePalette()
        val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val scrimAlpha = if (dark) DawnFeedbackTokens.DarkScrimAlpha else DawnFeedbackTokens.LightScrimAlpha
        val onBackdropTap by rememberUpdatedState(dismiss)
        val scrim = if (!isBusy && !closing) {
            Modifier.pointerInput(Unit) { detectTapGestures { onBackdropTap() } }
        } else {
            Modifier
        }
        val scrimMetrics = remember { SnapSheetScrimMetrics() }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = if (reduced) opacity.value else 1f
            },
        ) {
            // 非减弱动效下遮罩透明度随抽屉偏移在绘制层实时插值，避免首帧满浓闪现。
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        if (reduced) {
                            alpha = 1f
                        } else {
                            val offset = runCatching { state.requireOffset() }.getOrNull()
                            val hostPx = scrimMetrics.hostHeightPx
                            val peekPx = scrimMetrics.peekPx
                            alpha = if (offset == null || hostPx <= 0f || peekPx <= 0f) {
                                0f
                            } else {
                                ((hostPx - offset) / peekPx).coerceIn(0f, 1f)
                            }
                        }
                    }
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .then(scrim),
            )
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = DawnFeedbackTokens.SnapMargin)
                    .padding(bottom = DawnFeedbackTokens.SnapMargin)
                    .clipToBounds(),
            ) {
                // 直接使用目标比例，避免 animateFloatAsState 逐帧驱动 BottomSheetScaffold 重算锚点。
                val currentPeekFraction = if (peekFraction == null) {
                    DawnFeedbackTokens.SnapPeekFraction
                } else {
                    peekFraction.coerceIn(
                        DawnFeedbackTokens.SnapPeekFraction, DawnFeedbackTokens.SnapExpandedFraction - 0.08f,
                    )
                }
                val peek = maxHeight * currentPeekFraction
                val expanded = if (imeVisible || maxHeight < 420.dp) maxHeight else {
                    maxHeight * DawnFeedbackTokens.SnapExpandedFraction
                }
                val handle = 20.dp.coerceAtMost(peek)
                val hostHeight = maxHeight
                val hostHeightPx = with(density) { hostHeight.toPx() }
                val peekPx = with(density) { peek.toPx() }
                val expandedPx = with(density) { expanded.toPx() }
                // 通过 SideEffect 更新绘制层度量，避免在组合阶段直接写入 State。
                SideEffect {
                    scrimMetrics.hostHeightPx = hostHeightPx
                    scrimMetrics.peekPx = peekPx
                }
                val maxSheetWidth = 600.dp
                val sheetColor = if (dark) palette.block else palette.card
                val sheetPath = remember { Path() }
                // 常规档预留标题、正文中的操作与固定底栏。窄高比或大字号时让三者共用滚动区。
                val scrollWholeSheet = imeVisible || peek < 240.dp * density.fontScale.coerceAtLeast(1f)
                val expandForControls = !exitRequested && (imeVisible || peek - handle < 48.dp)
                // 仅在停稳于半展开态时为滚动内容底部留出余量，避免拖拽过中点时触发高度跳变。
                val settledPartiallyExpanded by remember(state) {
                    derivedStateOf { state.currentValue == SheetValue.PartiallyExpanded }
                }
                val peekBottomClearance = if (settledPartiallyExpanded && !scrollWholeSheet && footer != null) {
                    (expanded - peek).coerceAtLeast(0.dp)
                } else {
                    0.dp
                }
                // 首开和后续锚点变更共用当前窗口的尺寸与 IME 条件，避免两个协程同时操作 SheetState。
                LaunchedEffect(state, expandForControls, exitRequested, reopenRequest) {
                    if (delivered) return@LaunchedEffect
                    snapshotFlow { state.hasPartiallyExpandedState || state.hasExpandedState }.first { it }
                    when {
                        exitRequested -> {
                            snapshotFlow { !reduceMotion || opacity.value == 0f || busy }.first { it }
                            if (!busy) {
                                // 手势打断关闭动画时，父协程仍会恢复窗口的可操作状态。
                                launch { state.hide() }.join()
                                if (!state.isVisible && !busy) deliverDismiss()
                            }
                            if (!delivered) {
                                exitRequested = false
                                releasedForClose = false
                                onCloseIntent?.invoke(false)
                            }
                        }
                        // 手势退场交给可见性观察，尺寸或 IME 变化不把正在关闭的抽屉拉回。
                        !busy && state.isAnimationRunning && state.targetValue == SheetValue.Hidden -> Unit
                        hasBeenVisible && !state.isVisible && !busy -> Unit
                        expandForControls && state.hasExpandedState -> state.expand()
                        !state.isVisible -> state.show()
                        else -> Unit
                    }
                }
                BottomSheetScaffold(
                    modifier = Modifier.fillMaxSize().then(observeRelease).drawWithContent {
                        val offset = runCatching { state.requireOffset() }.getOrNull() ?: return@drawWithContent
                        val top = offset.roundToInt().coerceAtLeast(0).toFloat()
                        val height = (size.height - top).coerceIn(0f, expanded.roundToPx().toFloat())
                        if (height == 0f) return@drawWithContent
                        val width = minOf(size.width, maxSheetWidth.roundToPx().toFloat())
                        val left = ((size.width - width) / 2f).roundToInt().toFloat()
                        val radius = minOf(DawnFeedbackTokens.SnapRadius.toPx(), width / 2f, height / 2f)
                        // 原生锚点始终量测完整抽屉，材质和裁切只覆盖本帧露出的窗口区域。
                        sheetPath.reset()
                        sheetPath.addRoundRect(
                            RoundRect(
                                Rect(Offset(left, top), Size(width, height)),
                                CornerRadius(radius),
                            ),
                        )
                        drawPath(sheetPath, sheetColor)
                        clipPath(sheetPath) { this@drawWithContent.drawContent() }
                    },
                    scaffoldState = scaffold,
                    sheetPeekHeight = peek,
                    sheetMaxWidth = maxSheetWidth,
                    sheetShape = RoundedCornerShape(DawnFeedbackTokens.SnapRadius),
                    sheetContainerColor = Color.Transparent,
                    sheetContentColor = palette.onSurface,
                    sheetTonalElevation = 0.dp,
                    // 透明的原生抽屉只承载锚点和内容，避免默认阴影叠到自绘底色上。
                    sheetShadowElevation = 0.dp,
                    sheetSwipeEnabled = !isBusy && !exitRequested && !delivered,
                    containerColor = Color.Transparent,
                    sheetDragHandle = {
                        Box(Modifier.fillMaxWidth().height(handle), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.width(36.dp).height(4.dp)
                                    .background(palette.onSurface.copy(alpha = 0.24f), CircleShape),
                            )
                        }
                    },
                    sheetContent = {
                        // 内容容器固定为展开态高度，拖拽全程零重测；底栏通过绘制层位移实时贴底。
                        Box(Modifier.fillMaxWidth().height((expanded - handle).coerceAtLeast(0.dp))) {
                            val exitGuard = if (closing) {
                                Modifier.semantics { hideFromAccessibility() }.onPreviewKeyEvent { true }
                                    .pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                            }
                                        }
                                    }
                            } else {
                                Modifier
                            }
                            CompositionLocalProvider(
                                LocalSnapSheetInteractive provides (!closing && state.isVisible),
                                LocalDawnSettingsSheetSurface provides true,
                            ) {
                                val sheetScroll = key(bodyKey) { rememberScrollState() }
                                val bodyScroll = key(bodyKey) { rememberScrollState() }
                                Column(
                                    Modifier.fillMaxSize().then(exitGuard).semantics { paneTitle = title }
                                        .then(if (scrollWholeSheet) Modifier.verticalScroll(sheetScroll) else Modifier)
                                        .padding(horizontal = 18.dp),
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        leading?.invoke()
                                        Column(Modifier.weight(1f)) {
                                            DawnFeedbackTitle(title, ready = !closing && state.isVisible)
                                            subtitle?.invoke()
                                        }
                                        IconButton(onClick = dismiss, enabled = !isBusy && !closing, modifier = Modifier.size(48.dp)) {
                                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.dawn_close))
                                        }
                                    }
                                    header?.invoke(this)
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .then(if (scrollWholeSheet) Modifier else Modifier.weight(1f).verticalScroll(bodyScroll))
                                            .padding(bottom = 8.dp + peekBottomClearance),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                        content = content,
                                    )
                                    if (footer != null) {
                                        Box(
                                            Modifier.fillMaxWidth()
                                                .graphicsLayer {
                                                    // 仅在半展开至全展开区间由绘制层将底栏贴合视口底边，下滑关闭时随抽屉刚体离场。
                                                    val offset = runCatching { state.requireOffset() }.getOrNull()
                                                    translationY = if (offset == null || scrollWholeSheet) {
                                                        0f
                                                    } else {
                                                        val visibleSheet = hostHeightPx - offset
                                                        (visibleSheet - expandedPx).coerceIn(-(expandedPx - peekPx).coerceAtLeast(0f), 0f)
                                                    }
                                                }
                                                .background(sheetColor)
                                                .padding(top = 6.dp, bottom = 12.dp),
                                        ) { footer() }
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Box(Modifier.fillMaxSize().then(scrim))
                }
            }
        }
    }
}

/** 仅在绘制层读取抽屉高度与半展开行程，避免尺寸更新触发遮罩重组。 */
private class SnapSheetScrimMetrics {
    var hostHeightPx by mutableFloatStateOf(0f)
    var peekPx by mutableFloatStateOf(0f)
}

/** 单操作表单的全宽主按钮。调用方将业务有效性及忙碌状态映射到 [enabled]。 */
@Composable
fun DawnSnapSheetPrimaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val canClick = enabled && LocalSnapSheetInteractive.current
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).dawnElasticPressScale(source, enabled = canClick),
        enabled = canClick,
        interactionSource = source,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) { Text(text, textAlign = TextAlign.Center) }
}
