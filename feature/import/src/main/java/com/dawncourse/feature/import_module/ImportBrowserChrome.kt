package com.dawncourse.feature.import_module

import android.net.Uri
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import java.util.function.Consumer

/** 浏览器顶栏只处理显示和输入，网址提交仍由当前 WebView 会话校验。 */
@Composable
internal fun ImportBrowserToolbar(
    address: String,
    draft: TextFieldValue?,
    secure: Boolean,
    active: Boolean,
    canExit: Boolean,
    canReload: Boolean,
    canStop: Boolean,
    progress: Float,
    mode: ImportBrowserMode,
    modeEnabled: Boolean,
    menuExpanded: Boolean,
    onExit: () -> Unit,
    onEdit: () -> Unit,
    onDraftChange: (TextFieldValue) -> Unit,
    onEditEnd: () -> Unit,
    onGo: () -> Unit,
    onReloadOrStop: () -> Unit,
    onMenuChange: (Boolean) -> Unit,
    onMode: (ImportBrowserMode) -> Unit,
    menuContent: @Composable ColumnScope.() -> Unit,
) {
    val palette = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val addressLabel = stringResource(R.string.import_v2_address)
    val secureLabel = stringResource(R.string.import_v2_secure_connection)
    val host = remember(address) { Uri.parse(address).host.orEmpty() }
    Column(Modifier.fillMaxWidth().background(palette.page).statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrowserIcon(Icons.Filled.Close, stringResource(R.string.import_browser_exit), canExit, onExit, palette.card)
            Row(
                Modifier.weight(1f).clip(CircleShape).drawBehind {
                    val inset = 7.dp.toPx()
                    val height = size.height - 2 * inset
                    if (height > 0) drawRoundRect(
                        color = palette.card, topLeft = Offset(0f, inset),
                        size = Size(size.width, height), cornerRadius = CornerRadius(height / 2f),
                    )
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (draft == null) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .dawnSettingsClickable(onEdit, enabled = active, inScrollableContainer = false, role = Role.Button)
                            .semantics {
                                contentDescription = if (host.isEmpty()) addressLabel else host
                                if (secure) stateDescription = secureLabel
                            }
                            .padding(start = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            if (secure) Icons.Filled.Lock else Icons.Filled.Language,
                            null, Modifier.size(16.dp), tint = scheme.onSurfaceVariant,
                        )
                        Text(
                            host.ifEmpty { addressLabel }, Modifier.clearAndSetSemantics {},
                            color = if (host.isEmpty()) scheme.onSurfaceVariant else palette.onSurface,
                            style = MaterialTheme.typography.bodyMedium,
                            overflow = TextOverflow.Ellipsis, maxLines = 1,
                        )
                    }
                    if (canReload || canStop) BrowserIcon(
                        if (canStop) Icons.Filled.Stop else Icons.Filled.Refresh,
                        stringResource(if (canStop) R.string.import_browser_stop else R.string.import_v2_refresh),
                        active, onReloadOrStop,
                    )
                } else {
                    val requester = remember { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    var hadFocus by remember { mutableStateOf(false) }
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        enabled = active,
                        singleLine = true,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .focusRequester(requester)
                            .onFocusChanged {
                                if (it.isFocused) hadFocus = true
                                else if (hadFocus) onEditEnd()
                            }
                            .semantics { contentDescription = addressLabel }
                            .padding(horizontal = 12.dp),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onGo() }),
                        decorationBox = { field ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (draft.text.isEmpty()) Text(
                                    addressLabel, color = scheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                field()
                            }
                        },
                    )
                    if (draft.text.isNotEmpty()) BrowserIcon(
                        Icons.Filled.Close, stringResource(R.string.import_v2_clear_address), active,
                        { onDraftChange(TextFieldValue()) },
                    )
                    LaunchedEffect(Unit) {
                        requester.requestFocus()
                        keyboard?.show()
                    }
                }
            }
            Box {
                BrowserIcon(
                    Icons.Filled.MoreVert, stringResource(R.string.import_browser_menu),
                    active, { onMenuChange(true) }, palette.card,
                )
                DropdownMenu(
                    expanded = active && menuExpanded,
                    onDismissRequest = { onMenuChange(false) },
                    modifier = Modifier.widthIn(min = 216.dp, max = 288.dp),
                    shape = RoundedCornerShape(24.dp),
                    containerColor = palette.block,
                    tonalElevation = 0.dp,
                ) {
                    val modes = listOf(ImportBrowserMode.MOBILE, ImportBrowserMode.DESKTOP)
                    Text(
                        stringResource(R.string.import_browser_mode),
                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                        modes.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = mode == option,
                                onClick = { onMode(option) },
                                enabled = modeEnabled,
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                            ) { Text(stringResource(option.label), maxLines = 1, softWrap = false) }
                        }
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.import_browser_mode_reset)) },
                        enabled = modeEnabled && mode != ImportBrowserMode.AUTO,
                        onClick = { onMode(ImportBrowserMode.AUTO) },
                    )
                    menuContent()
                }
            }
        }
        // 保留同一行的占位，进度消失时网页正文不会跳动。
        Box(Modifier.fillMaxWidth().height(1.5.dp)) {
            if (progress in 0f..<1f) LinearProgressIndicator(
                progress = { progress }, modifier = Modifier.fillMaxSize(),
                color = scheme.primary, trackColor = Color.Transparent,
            )
        }
    }
}

@Composable
private fun BrowserIcon(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    fill: Color = Color.Transparent,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Box(
            Modifier.size(34.dp).background(fill, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, label, Modifier.size(19.dp)) }
    }
}

/** 提取岛的可读状态，只投影已有会话证据。 */
internal enum class ImportBrowserDockStatus(val label: Int, val action: Int) {
    /** 当前还没有能识别为课表的本机信号。 */
    Waiting(R.string.import_browser_waiting, R.string.import_browser_extract),
    /** 已匹配可见课表，尚未执行正式提取。 */
    Detected(R.string.import_browser_detected, R.string.import_browser_extract),
    /** 当前文档的实际捕获或解析任务仍在运行。 */
    Extracting(R.string.import_browser_extracting, R.string.import_browser_extracting),
    /** 已有正式提取结果，等待原有核对流程。 */
    Extracted(R.string.import_browser_extracted, R.string.import_browser_extracted),
}

/** 悬浮岛显示当前浏览器状态，由调用方处理提取和排查。 */
@Composable
internal fun ImportBrowserDock(
    status: ImportBrowserDockStatus,
    compact: Boolean,
    enabled: Boolean,
    notice: String?,
    onDiagnostic: () -> Unit,
    onExtract: () -> Unit,
    modifier: Modifier = Modifier,
    extractFocusRequester: FocusRequester? = null,
) {
    val palette = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val dark = palette.page.luminance() < 0.5f
    val solid = importBrowserSolidDock()
    val fill = when {
        solid -> palette.block
        dark -> palette.block.copy(alpha = 0.84f)
        else -> palette.card.copy(alpha = 0.86f)
    }
    Box(modifier.widthIn(max = 520.dp)) {
        val compactVisual = compact && notice == null
        val sizeMotion = if (reducedMotion) Modifier else Modifier.animateContentSize(DawnMotionTokens.smoothSpring())
        Row(
            Modifier.then(if (compactVisual) Modifier else Modifier.fillMaxWidth())
                .drawBehind {
                    // 收起只缩短底板视觉尺寸，状态区与主按钮仍沿用完整触控热区。
                    val inset = if (compactVisual) 5.dp.toPx() else 0f
                    val line = 0.5.dp.toPx()
                    val height = size.height - 2 * inset - line
                    val position = Offset(line / 2f, inset + line / 2f)
                    val capsule = Size(size.width - line, height)
                    val radius = CornerRadius(height / 2f)
                    drawRoundRect(fill, position, capsule, radius)
                    drawRoundRect(palette.divider, position, capsule, radius, style = Stroke(line))
                }
                .then(sizeMotion)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val label = notice ?: stringResource(status.label)
            val diagnosticState = stringResource(R.string.import_browser_help_closed)
            Row(
                Modifier.then(if (compactVisual) Modifier.widthIn(min = 48.dp) else Modifier.weight(1f))
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .dawnSettingsClickable(onDiagnostic, inScrollableContainer = false, role = Role.Button)
                    .semantics {
                        contentDescription = label
                        stateDescription = diagnosticState
                        liveRegion = LiveRegionMode.Polite
                    }
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, if (compactVisual) Alignment.CenterHorizontally else Alignment.Start),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status == ImportBrowserDockStatus.Extracting && !reducedMotion) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    val dot = when (status) {
                        ImportBrowserDockStatus.Waiting -> if (dark) Color(0xFFFFCC80) else Color(0xFF8E5100)
                        ImportBrowserDockStatus.Detected, ImportBrowserDockStatus.Extracted ->
                            if (dark) Color(0xFFA5DBA8) else Color(0xFF2F743B)
                        ImportBrowserDockStatus.Extracting -> scheme.primary
                    }
                    Box(Modifier.size(6.dp).background(dot, CircleShape))
                }
                AnimatedVisibility(
                    visible = !compactVisual,
                    enter = fadeIn(
                        tween(if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_QUICK_MS),
                    ),
                    exit = fadeOut(
                        tween(if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_CARD_EXIT_MS),
                    ),
                ) {
                    Text(
                        label,
                        Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AnimatedContent(
                targetState = status.action,
                transitionSpec = {
                    val duration = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 180
                    (fadeIn(tween(duration / 2, delayMillis = duration / 2)) togetherWith
                        fadeOut(tween(duration / 3))).using(null)
                },
                label = "importBrowserDockAction",
            ) { action ->
                val isExtractAction = action == R.string.import_browser_extract
                ImportPillButton(
                    stringResource(action), onExtract,
                    modifier = if (isExtractAction && extractFocusRequester != null) {
                        Modifier.focusRequester(extractFocusRequester)
                    } else Modifier,
                    enabled = enabled && isExtractAction,
                )
            }
        }
    }
}

@Composable
private fun importBrowserSolidDock(): Boolean {
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) return true
    val context = LocalContext.current
    val windows = context.getSystemService(WindowManager::class.java) ?: return true
    val accessibility = context.getSystemService(AccessibilityManager::class.java)
    var blurAllowed by remember(windows) { mutableStateOf(windows.isCrossWindowBlurEnabled) }
    var highContrast by remember(accessibility) {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && accessibility?.isHighContrastTextEnabled == true,
        )
    }
    // 使用平台已公开的实时材质与对比度信号，保持表面降级与当前配置一致。
    DisposableEffect(windows, accessibility) {
        val blurListener = Consumer<Boolean> { blurAllowed = it }
        windows.addCrossWindowBlurEnabledListener(blurListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && accessibility != null) {
            val contrastListener = AccessibilityManager.HighContrastTextStateChangeListener { highContrast = it }
            accessibility.addHighContrastTextStateChangeListener(context.mainExecutor, contrastListener)
            onDispose {
                accessibility.removeHighContrastTextStateChangeListener(contrastListener)
                windows.removeCrossWindowBlurEnabledListener(blurListener)
            }
        } else {
            onDispose { windows.removeCrossWindowBlurEnabledListener(blurListener) }
        }
    }
    return !blurAllowed || highContrast
}
