package com.dawncourse.core.ui.components

import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat
import com.dawncourse.core.ui.feedback.DawnModalWindow
import com.dawncourse.core.ui.feedback.RequestDawnFeedbackInitialFocus
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalDawnSettingsSheetSurface
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.core.ui.theme.tabularNumbers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 多字段设置表单。普通内容由表单滚动，LazyColumn 或内嵌批量表单需自行滚动。 */
@Composable
fun DawnFormSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    error: String? = null,
    isSaving: Boolean = false,
    scrollContent: Boolean = true,
    actions: (@Composable ColumnScope.(actionsEnabled: Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    DawnSettingsSheet(
        title, onDismissRequest, modifier, subtitle,
        isSaving = isSaving,
        scrollContent = scrollContent,
        error = error,
        actions = actions,
        content = content,
    )
}

/** 单选列表壳。调用方持有搜索、选中状态与点击语义。 */
@Composable
fun DawnSelectionSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    search: (@Composable () -> Unit)? = null,
    scrollContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    DawnSettingsSheet(
        title, onDismissRequest, modifier, subtitle,
        search = search,
        scrollContent = scrollContent,
        content = content,
    )
}

/** 表单行给当前值留出半行，输入插槽可用无边框输入框或其他独立控件。 */
@Composable
fun DawnFormRow(
    label: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supportingText != null) {
                Text(
                    supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            ProvideTextStyle(MaterialTheme.typography.bodyLarge.tabularNumbers().copy(textAlign = TextAlign.End)) {
                content()
            }
        }
    }
}

/** 当前 Sheet 内的单步编辑可先响应系统返回，再由宿主处理整个 Sheet 的退出。 */
internal class DawnSheetBackAction {
    var onBack: (() -> Unit)? = null
    val formSteps = mutableListOf<() -> Boolean>()

    /** 批量编辑器仍先处理自己的时间节点，其他表单则由最内层开始返回。 */
    fun handleBack(): Boolean {
        val batchStep = onBack
        if (batchStep != null) {
            batchStep()
            return true
        }
        return formSteps.asReversed().any { it() }
    }
}

internal val LocalDawnSheetBackAction = staticCompositionLocalOf<DawnSheetBackAction?> { null }

/** 在 Sheet 正文中注册子步骤。回调返回 true 表示已完成本次返回。 */
@Composable
fun DawnSheetBackHandler(onBack: () -> Boolean) {
    val owner = LocalDawnSheetBackAction.current ?: return
    val currentBack by rememberUpdatedState(onBack)
    DisposableEffect(owner) {
        val handler = { currentBack() }
        owner.formSteps.add(handler)
        onDispose { owner.formSteps.remove(handler) }
    }
}

/** 单一原生模态窗口加 Material 3 Sheet 锚点，保留原生拖动、触摸隔离及键盘焦点。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DawnSettingsSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    subtitle: String?,
    isSaving: Boolean = false,
    scrollContent: Boolean = true,
    error: String? = null,
    search: (@Composable () -> Unit)? = null,
    actions: (@Composable ColumnScope.(Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val saving by rememberUpdatedState(isSaving)
    val backAction = remember { DawnSheetBackAction() }
    val canChange = remember { { next: SheetValue -> next != SheetValue.Hidden || !saving } }
    val sheetState = rememberStandardBottomSheetState(
        initialValue = SheetValue.Hidden,
        confirmValueChange = canChange,
        skipHiddenState = false,
    )
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)
    val scope = rememberCoroutineScope()
    var dismissRequested by remember { mutableStateOf(false) }
    var dismissDelivered by remember { mutableStateOf(false) }
    var clearDialogFocus by remember { mutableStateOf<(() -> Unit)?>(null) }
    val isClosing = remember(sheetState) {
        {
            dismissRequested || dismissDelivered ||
                (sheetState.isAnimationRunning && sheetState.targetValue == SheetValue.Hidden)
        }
    }
    val notifyDismiss: () -> Unit = {
        if (!dismissDelivered && !saving) {
            dismissDelivered = true
            currentDismiss()
        }
    }
    val dismiss: () -> Unit = {
        if (!saving && !isClosing()) {
            // 先同步关闭输入入口，再让同一个 Effect 接管进场或退场。
            dismissRequested = true
            clearDialogFocus?.invoke()
        }
    }
    LaunchedEffect(sheetState, dismissRequested) {
        // 原生拖动锚点在首次布局时生成，等待可用锚点再开始开场。
        snapshotFlow { sheetState.hasPartiallyExpandedState || sheetState.hasExpandedState }.first { it }
        if (dismissRequested) {
            // 锚点动画可以被手势的收尾打断，等待结果后释放输入闸门或交付关闭。
            val hide = launch { sheetState.hide() }
            hide.join()
            if (!hide.isCancelled && !sheetState.isVisible && !saving) notifyDismiss()
            else dismissRequested = false
        } else if (!dismissDelivered) {
            sheetState.show()
        }
    }
    LaunchedEffect(sheetState) {
        // 原生拖拽抵达隐藏锚点时走同一个退出回调。
        var wasVisible = false
        snapshotFlow { sheetState.isVisible }.collect { visible ->
            if (wasVisible && !visible && !dismissRequested) {
                if (saving) scope.launch { sheetState.show() } else notifyDismiss()
            }
            wasVisible = visible
        }
    }

    CompositionLocalProvider(
        LocalDawnSettingsSheetSurface provides true,
        LocalDawnSheetBackAction provides backAction,
        LocalDawnDialogExit provides null,
    ) {
        val palette = rememberDawnSettingsSurfacePalette()
        DawnModalWindow(
            onDismissRequest = {
                if (!saving && !isClosing() && !backAction.handleBack()) dismiss()
            },
            properties = DialogProperties(
                dismissOnBackPress = !isSaving,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val focus = LocalFocusManager.current
            val view = LocalView.current
            val window = (view.parent as? DialogWindowProvider)?.window
            // 关闭系统默认暗窗，改按抽屉偏移自绘规范 20%/48% 遮罩。
            SideEffect { window?.setDimAmount(0f) }
            val reduced = LocalReducedMotion.current
            val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
            val scrimAlpha = if (dark) DawnFeedbackTokens.DarkScrimAlpha else DawnFeedbackTokens.LightScrimAlpha
            val scrimMetrics = remember { FormSheetScrimMetrics() }
            val reducedScrimOpacity = remember { Animatable(0f) }
            DisposableEffect(view, focus, isClosing) {
                val delegate = ViewCompat.getAccessibilityDelegate(view)
                if (delegate != null) {
                    // TalkBack 可能仍持有旧节点。退场时直接停止提供其虚拟操作入口。
                    ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                        override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? =
                            if (isClosing()) null else delegate.getAccessibilityNodeProvider(host)
                    })
                }
                clearDialogFocus = { focus.clearFocus(force = true) }
                onDispose {
                    clearDialogFocus = null
                    if (delegate != null) ViewCompat.setAccessibilityDelegate(view, delegate)
                }
            }
            val closing = isClosing()
            LaunchedEffect(closing) {
                if (closing) focus.clearFocus(force = true)
            }
            LaunchedEffect(reduced, dismissRequested) {
                if (reduced) {
                    reducedScrimOpacity.animateTo(
                        if (dismissRequested) 0f else 1f,
                        tween(DawnMotionTokens.DURATION_REDUCED_MS),
                    )
                } else {
                    reducedScrimOpacity.snapTo(1f)
                }
            }
            val latestBackdropDismiss by rememberUpdatedState(dismiss)
            val density = LocalDensity.current
            val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
            LaunchedEffect(keyboardVisible, dismissRequested) {
                if (keyboardVisible && !isClosing() && sheetState.hasExpandedState) sheetState.expand()
            }
            val scrimTap = if (!isSaving && !closing) {
                Modifier.pointerInput(Unit) {
                    detectTapGestures { latestBackdropDismiss() }
                }
            } else {
                Modifier
            }
            val semantics = if (closing) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier
            Box(Modifier.fillMaxSize().then(semantics)) {
                Box(
                    Modifier.matchParentSize()
                        .graphicsLayer {
                            alpha = if (reduced) {
                                reducedScrimOpacity.value
                            } else {
                                val offset = runCatching { sheetState.requireOffset() }.getOrNull()
                                val hostPx = scrimMetrics.hostHeightPx
                                val peekPx = scrimMetrics.peekPx
                                if (offset == null || hostPx <= 0f || peekPx <= 0f) {
                                    0f
                                } else {
                                    ((hostPx - offset) / peekPx).coerceIn(0f, 1f)
                                }
                            }
                        }
                        .background(Color.Black.copy(alpha = scrimAlpha))
                        .then(scrimTap),
                )
                BoxWithConstraints(
                    Modifier.fillMaxSize()
                        // 仅保留顶部和水平安全区，底部导航栏与 IME 内边距下移到抽屉内容内以消除底边悬空。
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                        )
                        .clipToBounds()
                        .onPreviewKeyEvent { isClosing() }
                        .focusProperties { onEnter = { if (isClosing()) cancelFocusChange() } }
                        .focusGroup(),
                ) {
                    val peek = maxHeight * 0.5625f
                    val expandedHeight = if (keyboardVisible || maxHeight < 420.dp) maxHeight else maxHeight * 0.90f
                    val handleHeight = 28.dp.coerceAtMost(peek)
                    val hostHeightPx = with(density) { maxHeight.toPx() }
                    val peekPx = with(density) { peek.toPx() }
                    val expandedPx = with(density) { expandedHeight.toPx() }
                    // 通过 SideEffect 更新绘制层度量，避免在组合阶段直接写入 State。
                    SideEffect {
                        scrimMetrics.hostHeightPx = hostHeightPx
                        scrimMetrics.peekPx = peekPx
                    }
                    val settledPartiallyExpanded by remember(sheetState) {
                        derivedStateOf { sheetState.currentValue == SheetValue.PartiallyExpanded }
                    }
                    val peekBottomClearance = if (settledPartiallyExpanded && actions != null) {
                        (expandedHeight - peek).coerceAtLeast(0.dp)
                    } else {
                        0.dp
                    }
                    val actionsTranslationY: () -> Float = {
                        val offset = runCatching { sheetState.requireOffset() }.getOrNull()
                        if (offset == null) {
                            0f
                        } else {
                            val visibleSheet = hostHeightPx - offset
                            (visibleSheet - expandedPx).coerceIn(-(expandedPx - peekPx).coerceAtLeast(0f), 0f)
                        }
                    }
                    BottomSheetScaffold(
                        modifier = Modifier.fillMaxSize(),
                        scaffoldState = scaffoldState,
                        sheetPeekHeight = peek,
                        sheetMaxWidth = 600.dp,
                        sheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                        sheetContainerColor = palette.page,
                        sheetContentColor = palette.onSurface,
                        sheetTonalElevation = 0.dp,
                        sheetShadowElevation = 0.dp,
                        sheetSwipeEnabled = !isSaving && !dismissRequested,
                        sheetDragHandle = {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(handleHeight),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.width(36.dp).height(4.dp).background(
                                        palette.onSurface.copy(alpha = 0.24f),
                                        RoundedCornerShape(4.dp),
                                    ),
                                )
                            }
                        },
                        sheetContent = {
                            // 内容容器固定为展开态高度，拖拽全程零重测；底栏通过绘制层位移实时贴底。
                            Box(Modifier.fillMaxWidth().height((expandedHeight - handleHeight).coerceAtLeast(0.dp))) {
                                DawnSheetBody(
                                    title, subtitle, error, search, actions, !isSaving && !closing, scrollContent,
                                    dismiss,
                                    modifier.pointerInput(isClosing) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (isClosing()) event.changes.forEach { it.consume() }
                                            }
                                        }
                                    },
                                    peekBottomClearance = peekBottomClearance,
                                    actionsTranslationY = actionsTranslationY,
                                    sheetBackground = palette.page,
                                    content = content,
                                )
                            }
                        },
                        containerColor = Color.Transparent,
                    ) {
                        Box(Modifier.fillMaxSize().then(scrimTap))
                    }
                }
            }
        }
    }
}

/** 标题、搜索和操作条各有可达空间，正文在其间独立滚动。 */
@Composable
private fun DawnSheetBody(
    title: String,
    subtitle: String?,
    error: String?,
    search: (@Composable () -> Unit)?,
    actions: (@Composable ColumnScope.(Boolean) -> Unit)?,
    actionsEnabled: Boolean,
    scrollContent: Boolean,
    onClose: () -> Unit,
    modifier: Modifier,
    peekBottomClearance: Dp = 0.dp,
    actionsTranslationY: () -> Float = { 0f },
    sheetBackground: Color = rememberDawnSettingsSurfacePalette().page,
    content: @Composable ColumnScope.() -> Unit,
) {
    val insets = rememberListInsets()
    val titleFocus = remember { FocusRequester() }
    RequestDawnFeedbackInitialFocus(titleFocus, ready = actionsEnabled)
    BoxWithConstraints(modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
        val regionLimit = maxHeight * 0.48f
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).fillMaxWidth(),
            ) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = regionLimit)
                        .verticalScroll(rememberScrollState()).padding(horizontal = insets),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DawnSheetHeader(
                        title,
                        subtitle,
                        onClose = onClose,
                        modifier = Modifier.focusRequester(titleFocus).focusable(enabled = actionsEnabled),
                        closeEnabled = actionsEnabled,
                    )
                    search?.invoke()
                }
                if (!scrollContent) {
                    Column(Modifier.fillMaxWidth().heightIn(max = regionLimit)
                        .verticalScroll(rememberScrollState()).padding(horizontal = insets)) {
                        DawnSheetError(error)
                    }
                }
                val body = Modifier.weight(1f).fillMaxWidth()
                Column(
                    (if (scrollContent) body.verticalScroll(rememberScrollState()) else body)
                        .padding(start = insets, end = insets, top = 12.dp, bottom = 12.dp + peekBottomClearance),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (scrollContent) DawnSheetError(error)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                }
            }
            if (actions != null) {
                Column(
                    Modifier.fillMaxWidth()
                        .graphicsLayer { translationY = actionsTranslationY() }
                        .background(sheetBackground),
                ) {
                    HorizontalDivider(
                        thickness = DawnDesignTokens.ListHairline,
                        color = rememberDawnSettingsSurfacePalette().divider,
                    )
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = regionLimit)
                            .verticalScroll(rememberScrollState()).padding(horizontal = insets, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { actions(actionsEnabled) }
                }
            }
        }
    }
}

/** 供全屏遮罩绘制层读取抽屉高度与半展开行程，避免尺寸更新引发重组。 */
private class FormSheetScrimMetrics {
    var hostHeightPx by mutableFloatStateOf(0f)
    var peekPx by mutableFloatStateOf(0f)
}

/** 错误在表单顶部公布；收起后清除旧文案，避免重复播报。 */
@Composable
private fun DawnSheetError(message: String?) {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion && message == null) return
    AnimatedContent(
        targetState = message,
        transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
        label = "DawnSheetError",
    ) { currentMessage ->
        if (currentMessage != null) DawnSheetErrorMessage(currentMessage, announce = currentMessage == message)
    }
}

/** 高亮错误内容并把公告限定在错误文本。 */
@Composable
private fun DawnSheetErrorMessage(message: String, announce: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(12.dp).semantics {
                if (announce) liveRegion = LiveRegionMode.Polite else hideFromAccessibility()
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
