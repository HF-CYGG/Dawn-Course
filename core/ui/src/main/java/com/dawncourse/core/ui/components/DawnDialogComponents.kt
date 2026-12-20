package com.dawncourse.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.feedback.DawnModalWindow
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers

/** 左对齐的共享弹层标题。调用方负责标题外侧边距，前导图标为装饰。 */
@Composable
fun DawnSheetHeader(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = true,
) {
    DawnSheetHeader(
        title, subtitle, icon, onClose, modifier, closeEnabled,
        iconTint = MaterialTheme.colorScheme.primary,
    )
}

/** 用调用方指定的颜色绘制标题前导图标。 */
@Composable
fun DawnSheetHeader(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = true,
    iconTint: Color,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.padding(top = 4.dp).size(24.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.tabularNumbers(),
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onClose != null) {
            IconButton(onClick = onClose, enabled = closeEnabled) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.dawn_close))
            }
        }
    }
}

/** 使用主题主色绘制图标，保留原参数顺序及正文插槽。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnActionDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isSaving: Boolean = false,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    maxWidth: Dp = 560.dp,
    scrollContent: Boolean = true,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.(actionsEnabled: Boolean) -> Unit)? = null,
    actions: (@Composable FlowRowScope.(actionsEnabled: Boolean) -> Unit)? = null,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DawnActionDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        subtitle = subtitle,
        icon = icon,
        onClose = onClose,
        modifier = modifier,
        isSaving = isSaving,
        dismissOnBackPress = dismissOnBackPress,
        dismissOnClickOutside = dismissOnClickOutside,
        maxWidth = maxWidth,
        scrollContent = scrollContent,
        header = header,
        footer = footer,
        actions = actions,
        iconTint = MaterialTheme.colorScheme.primary,
        securePolicy = securePolicy,
        content = content,
    )
}

/** 保留旧调用方将正文作为最后一个位置参数的写法。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnActionDialog(
    onDismissRequest: () -> Unit,
    title: String?,
    subtitle: String?,
    icon: ImageVector?,
    onClose: (() -> Unit)?,
    modifier: Modifier,
    isSaving: Boolean,
    dismissOnBackPress: Boolean,
    dismissOnClickOutside: Boolean,
    maxWidth: Dp,
    scrollContent: Boolean,
    header: (@Composable () -> Unit)?,
    footer: (@Composable ColumnScope.(actionsEnabled: Boolean) -> Unit)?,
    actions: (@Composable FlowRowScope.(actionsEnabled: Boolean) -> Unit)?,
    body: @Composable ColumnScope.() -> Unit,
) = DawnActionDialog(
    onDismissRequest, title, subtitle, icon, onClose, modifier, isSaving, dismissOnBackPress,
    dismissOnClickOutside, maxWidth, scrollContent, header, footer, actions, content = body,
)

/**
 * 承载长表单的统一对话框。标题与底部插槽固定，正文在剩余可见高度内滚动。
 *
 * [header] 替换默认标题。保存中会拦截返回、外部点击和默认关闭按钮，底部插槽收到禁用状态。
 * 自定义标题、正文控件和底部按钮的 enabled 由调用方绑定 [isSaving] 或插槽状态。
 * [scrollContent] 关闭时由正文中的 LazyColumn 等组件管理滚动，仍由本壳限制高度。
 * [iconTint] 用于默认标题的前导图标。
 * [securePolicy] 应用于实际承载内容的窗口，默认继承宿主窗口的保护状态。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnActionDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isSaving: Boolean = false,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    maxWidth: Dp = 560.dp,
    scrollContent: Boolean = true,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.(actionsEnabled: Boolean) -> Unit)? = null,
    actions: (@Composable FlowRowScope.(actionsEnabled: Boolean) -> Unit)? = null,
    iconTint: Color,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 全窗口承载安全区和软键盘边距。先留住窗口完成退场，期间拦截输入和重复关闭。
    val reduceMotion = LocalReducedMotion.current
    val saving by rememberUpdatedState(isSaving)
    val currentDismissRequest by rememberUpdatedState(onDismissRequest)
    var exitAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val closing = exitAction != null && !isSaving
    val actionsEnabled = !isSaving && !closing
    val scale = remember { Animatable(if (reduceMotion) 1f else 1.2f) }
    val opacity = remember { Animatable(0f) }
    val requestExit: (() -> Unit) -> Unit = { action ->
        if (!saving && exitAction == null) {
            exitAction = action
        }
    }
    LaunchedEffect(closing, reduceMotion) {
        if (reduceMotion) {
            scale.snapTo(1f)
        } else if (!closing) {
            scale.animateTo(1f, DawnMotionTokens.dialogEnterSpring())
        }
    }
    LaunchedEffect(closing, reduceMotion, isSaving) {
        val exit = exitAction
        if (closing && exit != null) {
            val exitDuration = if (reduceMotion) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_MENU_EXIT_MS
            opacity.animateTo(0f, tween(exitDuration))
            if (!saving) exit()
            exitAction = null
        } else {
            // 保存态可能在异步事件中接管关闭权限，此时恢复面板。
            if (isSaving) exitAction = null
            opacity.animateTo(
                1f,
                if (reduceMotion) tween(DawnMotionTokens.DURATION_REDUCED_MS) else DawnMotionTokens.dialogEnterSpring(),
            )
        }
    }
    DawnModalWindow(
        onDismissRequest = { if (dismissOnBackPress) requestExit { currentDismissRequest() } },
        properties = DialogProperties(
            dismissOnBackPress = dismissOnBackPress && actionsEnabled,
            dismissOnClickOutside = false,
            securePolicy = securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val focus = LocalFocusManager.current
        LaunchedEffect(closing) {
            if (closing) focus.clearFocus(force = true)
        }
        val dismissal by rememberUpdatedState(requestExit)
        val surfaces = rememberDawnSettingsSurfacePalette()
        Box(Modifier.fillMaxSize()) {
            if (dismissOnClickOutside && actionsEnabled) {
                Box(
                    Modifier.matchParentSize().pointerInput(Unit) {
                        detectTapGestures { dismissal { currentDismissRequest() } }
                    },
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                val inputGuard = if (closing) {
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
                Surface(
                    modifier = Modifier.widthIn(max = maxWidth.coerceAtMost(560.dp))
                        .fillMaxWidth().then(modifier).then(inputGuard)
                        .graphicsLayer {
                            alpha = opacity.value
                            val factor = if (reduceMotion) 1f else scale.value
                            scaleX = factor
                            scaleY = factor
                        },
                    shape = RoundedCornerShape(DawnFeedbackTokens.AlertRadius),
                    // 浅色浮层取卡片，暗色浮层取页面和卡片之上的块。
                    color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) surfaces.block else surfaces.card,
                    contentColor = surfaces.onSurface,
                ) {
                    CompositionLocalProvider(LocalDawnDialogExit provides requestExit) {
                        DawnDialogLayout(
                            header = header ?: title?.let {
                                @Composable {
                                    DawnSheetHeader(
                                        it, subtitle, icon, onClose?.let { close -> { requestExit(close) } },
                                        closeEnabled = actionsEnabled,
                                        iconTint = iconTint,
                                    )
                                }
                            },
                            footer = footer,
                            actions = actions,
                            actionsEnabled = actionsEnabled,
                            scrollContent = scrollContent,
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

/** 弹窗和内嵌作息页共用的内容编排，先为标题与操作区预留空间。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DawnDialogLayout(
    header: (@Composable () -> Unit)?,
    footer: (@Composable ColumnScope.(Boolean) -> Unit)? = null,
    actions: (@Composable FlowRowScope.(Boolean) -> Unit)?,
    actionsEnabled: Boolean = true,
    scrollContent: Boolean = true,
    modifier: Modifier = Modifier,
    horizontalInset: Dp = 24.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 键盘打开或横屏时收紧垂直留白，把可用高度留给正文。
        val verticalInset = if (maxHeight < 360.dp) 12.dp else 24.dp
        val gap = if (maxHeight < 360.dp) 8.dp else 12.dp
        val availableHeight = (maxHeight - verticalInset * 2).coerceAtLeast(0.dp)
        val maxActionsHeight = availableHeight * 0.52f
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalInset, vertical = verticalInset),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            // 固定底栏优先获得高度，然后由标题与正文分配剩余空间。
            Column(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (header != null) {
                    // 键盘出现时只缩标题视口，保留自定义头部控件的焦点和当前状态。
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = availableHeight * 0.33f)
                            .verticalScroll(rememberScrollState()),
                    ) { header() }
                }
                val viewport = Modifier.weight(1f, fill = false).fillMaxWidth()
                Column(
                    modifier = if (scrollContent) viewport.verticalScroll(rememberScrollState()) else viewport,
                    content = content,
                )
            }
            if (footer != null || actions != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = maxActionsHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (footer != null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { footer(actionsEnabled) }
                    }
                    if (actions != null) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { actions(actionsEnabled) }
                    }
                }
            }
        }
    }
}

/** 标准分组卡片。标题及尾部控件可省略，正文保持单层分组结构。 */
@Composable
fun DawnSectionCard(
    title: String? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = rememberDawnSurfacePalette().cardBackground,
        border = dawnCardBorder(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null || icon != null || trailing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (icon != null) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.weight(1f)) {
                        if (title != null) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                    }
                    trailing?.invoke()
                }
            }
            content()
        }
    }
}

/** 底部悬浮操作条。渐变仅覆盖顶部 24dp，操作与导航栏下方使用实色。 */
@Composable
fun DawnEasedBottomBar(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val background = if (LocalDawnToolsAppearance.current) {
        rememberDawnSettingsSurfacePalette().page
    } else {
        rememberDawnSurfacePalette().pageBackground
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().height(24.dp).background(
                Brush.verticalGradient(
                    colors = listOf(
                        background.copy(alpha = 0f),
                        background.copy(alpha = 0.08f),
                        background.copy(alpha = 0.35f),
                        background.copy(alpha = 0.78f),
                        background,
                    ),
                ),
            ),
        )
        Box(
            Modifier.fillMaxWidth().background(background).navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                    .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}
