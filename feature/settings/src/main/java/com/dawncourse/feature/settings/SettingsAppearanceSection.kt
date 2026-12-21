package com.dawncourse.feature.settings

import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.RadioButton
import com.dawncourse.core.ui.components.DawnSelectionSheet
import com.dawncourse.core.domain.model.AppFontStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.DividerType
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperMode
import com.dawncourse.core.domain.model.WallpaperTextMode
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDialogAction
import com.dawncourse.core.ui.components.DawnDialogActionKind
import com.dawncourse.core.ui.components.DawnDialogActions
import com.dawncourse.core.ui.components.TimetableCourseCard
import com.dawncourse.core.ui.components.TimetableWallpaper
import com.dawncourse.core.ui.components.WallpaperPreviewState
import com.dawncourse.core.ui.components.withWallpaperTextEdge
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.tabularNumbers
import java.util.Locale
import kotlin.math.roundToInt

/** 设置项滚动时保留预览，拖动只更新页内的临时值。 */
@Composable
internal fun SettingsAppearanceSection(
    settingsState: State<AppSettings>,
    viewModel: SettingsViewModel,
    pageScroll: NestedScrollConnection,
    onPickWallpaper: () -> Unit,
    onOpenCardAppearance: () -> Unit,
) {
    val canInteract = LocalSettingsPageInteraction.current
    val settings by settingsState
    val dividerWidth = rememberSliderDraft(settingsState, AppearanceSlider.DIVIDER_WIDTH)
    val dividerAlpha = rememberSliderDraft(settingsState, AppearanceSlider.DIVIDER_ALPHA)
    var showFonts by remember(canInteract) { mutableStateOf(false) }
    var wallpaperExpanded by rememberSaveable { mutableStateOf(true) }
    val wallpaperRotation by animateFloatAsState(
        targetValue = if (wallpaperExpanded) 180f else 0f,
        animationSpec = if (LocalReducedMotion.current) snap() else DawnMotionTokens.unfoldSpring(),
        label = "wallpaperOptions",
    )
    var showColorPicker by remember(canInteract) { mutableStateOf(false) }
    val wallpaperUri = settings.wallpaperUri?.takeIf { it.isNotBlank() }
    var showWallpaperFraming by remember(canInteract, wallpaperUri) { mutableStateOf(false) }

    val previewSettings = settings.copy(
        dividerWidthDp = dividerWidth.displayedValue(settings.dividerWidthDp),
        dividerAlpha = dividerAlpha.displayedValue(settings.dividerAlpha),
    )
    val themeLabels = mapOf(
        AppThemeMode.SYSTEM to settingsThemeLabel(AppThemeMode.SYSTEM),
        AppThemeMode.LIGHT to settingsThemeLabel(AppThemeMode.LIGHT),
        AppThemeMode.DARK to settingsThemeLabel(AppThemeMode.DARK),
    )
    val wallpaperLabels = mapOf(
        WallpaperMode.CROP to stringResource(R.string.settings_wallpaper_crop),
        WallpaperMode.FILL to stringResource(R.string.settings_wallpaper_fill),
    )
    val wallpaperTextLabels = mapOf(
        WallpaperTextMode.AUTO to stringResource(R.string.settings_wallpaper_text_auto),
        WallpaperTextMode.WHITE to stringResource(R.string.settings_wallpaper_text_white),
        WallpaperTextMode.BLACK to stringResource(R.string.settings_wallpaper_text_black),
    )
    val dividerLabels = mapOf(
        DividerType.SOLID to stringResource(R.string.settings_grid_solid),
        DividerType.DASHED to stringResource(R.string.settings_grid_dashed),
        DividerType.DOTTED to stringResource(R.string.settings_grid_dotted),
    )
    val percentFormat = stringResource(R.string.settings_percent_value)
    val widthFormat = stringResource(R.string.settings_decimal_dp_value)
    val locale = LocalConfiguration.current.locales[0]
    val percentLabel: (Float) -> String = { String.format(locale, percentFormat, (it * 100).roundToInt()) }
    val currentColor = remember(settings.dividerColor) { settingsGridColor(settings.dividerColor) }
    val hasWallpaper = wallpaperUri != null

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val previewHeight = (maxHeight * 0.28f).coerceAtMost(174.dp)
        val hasPinnedPreview = maxHeight >= 320.dp
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (hasPinnedPreview) AppearancePreview(previewSettings, previewHeight)
            SettingsScrollableColumn(
                pageScroll = pageScroll,
                modifier = Modifier.weight(1f),
                padding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (!hasPinnedPreview) AppearancePreview(previewSettings, 110.dp)
                PreferenceCategory(title = stringResource(R.string.settings_appearance_theme_group)) {
                    SettingRow(
                        title = stringResource(R.string.settings_theme_mode),
                        icon = { Icon(Icons.Default.BrightnessMedium, null) },
                        showDivider = true,
                    ) {
                        AppearanceSegments(
                            options = AppThemeMode.entries,
                            selectedIndex = settings.themeMode.ordinal,
                            labelOf = { themeLabels.getValue(it) },
                            onSelect = { _, mode -> viewModel.setThemeMode(mode) },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_dynamic_color),
                        description = stringResource(R.string.settings_dynamic_color_desc),
                        icon = { Icon(Icons.Default.Palette, null) },
                        checked = settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor,
                        showDivider = true,
                    )
                    SettingRow(
                        title = stringResource(R.string.settings_appearance_font),
                        description = fontStyleLabel(settings.fontStyle),
                        icon = { Icon(Icons.Default.TextFields, null) },
                        onClick = { showFonts = true },
                        showArrow = true,
                        showDivider = true,
                    )
                    SettingRow(
                        title = stringResource(R.string.settings_custom_wallpaper),
                        description = stringResource(
                            if (hasWallpaper) R.string.settings_wallpaper_custom else R.string.settings_wallpaper_default,
                        ),
                        icon = { Icon(Icons.Default.Wallpaper, null) },
                        onClick = onPickWallpaper,
                        showArrow = true,
                        showDivider = hasWallpaper,
                    )
                    SettingsExpandable(visible = hasWallpaper) {
                        Column {
                            SettingRow(
                                title = stringResource(R.string.settings_wallpaper_framing),
                                onClick = { if (canInteract() && wallpaperUri != null) showWallpaperFraming = true },
                                showArrow = true,
                                showDivider = true,
                            )
                            SettingRow(
                                title = stringResource(R.string.settings_wallpaper_text_mode),
                                showDivider = true,
                            ) {
                                AppearanceSegments(
                                    options = WallpaperTextMode.entries,
                                    selectedIndex = settings.wallpaperTextMode.ordinal,
                                    labelOf = { wallpaperTextLabels.getValue(it) },
                                    onSelect = { _, mode -> viewModel.setWallpaperTextMode(mode) },
                                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                                )
                            }
                            SettingRow(
                                title = stringResource(R.string.settings_wallpaper_mode),
                                onClick = { wallpaperExpanded = !wallpaperExpanded },
                                action = {
                                    Icon(Icons.Default.ExpandMore, contentDescription = stringResource(
                                        if (wallpaperExpanded) R.string.settings_action_collapse else R.string.settings_action_expand,
                                    ), modifier = Modifier.graphicsLayer { rotationZ = wallpaperRotation })
                                },
                            )
                            SettingsExpandable(visible = wallpaperExpanded) {
                                Column {
                                    AppearanceSegments(
                                        options = WallpaperMode.entries,
                                        selectedIndex = settings.wallpaperMode.ordinal,
                                        labelOf = { wallpaperLabels.getValue(it) },
                                        onSelect = { _, mode -> viewModel.setWallpaperMode(mode) },
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                    TextButton(
                                        onClick = { if (canInteract()) viewModel.setWallpaperUri(null) },
                                        modifier = Modifier.padding(start = 16.dp),
                                    ) { Text(stringResource(R.string.settings_wallpaper_clear)) }
                                }
                            }
                        }
                    }
                }
                PreferenceCategory(title = stringResource(R.string.settings_appearance_card_group)) {
                    SettingRow(
                        title = stringResource(R.string.settings_appearance_details),
                        icon = { Icon(Icons.Default.Tune, null) },
                        onClick = onOpenCardAppearance,
                        showArrow = true,
                        showDivider = false,
                    )
                }
                PreferenceCategory(title = stringResource(R.string.settings_grid_group)) {
                    SettingRow(title = stringResource(R.string.settings_grid_style), showDivider = true) {
                        AppearanceSegments(
                            options = DividerType.entries,
                            selectedIndex = settings.dividerType.ordinal,
                            labelOf = { dividerLabels.getValue(it) },
                            onSelect = { _, type -> viewModel.setDividerType(type) },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_grid_width),
                        value = settings.dividerWidthDp,
                        draft = dividerWidth,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.DIVIDER_WIDTH, value, done) },
                        valueRange = 0.5f..5f,
                        valueText = { String.format(locale, widthFormat, it) },
                        showDivider = true,
                        steps = 8,
                    )
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_grid_alpha),
                        value = settings.dividerAlpha,
                        draft = dividerAlpha,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.DIVIDER_ALPHA, value, done) },
                        valueRange = 0f..1f,
                        valueText = percentLabel,
                        showDivider = true,
                        steps = 9,
                    )
                    SettingRow(
                        title = stringResource(R.string.settings_grid_color),
                        action = {
                            val shape = RoundedCornerShape(4.dp)
                            Box(
                                Modifier.size(24.dp)
                                    .background(currentColor, shape)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
                            )
                        },
                        onClick = { showColorPicker = true },
                        showArrow = true,
                    )
                }
            }
        }
    }
    if (showWallpaperFraming && wallpaperUri != null && canInteract()) {
        // 设置和课表共用 Activity 的 Compose 根视图。取景使用它的实测像素，跟随宿主窗口重新布局。
        val hostView = LocalView.current
        var hostViewport by remember(hostView) { mutableStateOf(IntSize(hostView.width, hostView.height)) }
        DisposableEffect(hostView) {
            val onLayoutChanged = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                hostViewport = IntSize(view.width, view.height)
            }
            hostView.addOnLayoutChangeListener(onLayoutChanged)
            hostViewport = IntSize(hostView.width, hostView.height)
            onDispose { hostView.removeOnLayoutChangeListener(onLayoutChanged) }
        }
        WallpaperFramingDialog(
            settings = settings,
            hostViewport = hostViewport,
            onDismiss = { showWallpaperFraming = false },
            onSave = { framing, onFinished ->
                if (canInteract() && settingsState.value.wallpaperUri == wallpaperUri) {
                    viewModel.saveWallpaperFraming(wallpaperUri, framing, onFinished)
                } else {
                    onFinished(false)
                }
            },
        )
    }
    if (showFonts && canInteract()) {
        DawnSelectionSheet(
            title = stringResource(R.string.settings_appearance_font),
            onDismissRequest = { showFonts = false },
        ) {
            AppFontStyle.entries.forEach { style ->
                Row(
                    modifier = Modifier.fillMaxWidth().selectable(
                        selected = settings.fontStyle == style,
                        onClick = { if (canInteract()) viewModel.setFontStyle(style); showFonts = false },
                    ).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(fontStyleLabel(style), Modifier.weight(1f), fontFamily = fontFamily(style))
                    RadioButton(selected = settings.fontStyle == style, onClick = null)
                }
            }
        }
    }
    if (showColorPicker && canInteract()) {
        ColorPickerDialog(
            initialColor = currentColor,
            onDismiss = { showColorPicker = false },
            onConfirm = { color ->
                if (canInteract()) viewModel.setDividerColor(String.format(Locale.ROOT, "#%08X", color.toArgb()))
                showColorPicker = false
            },
        )
    }
}

/** 按宿主课表画幅预览壁纸。只有当前 URI 的图片就绪并明确应用后才提交构图。 */
@Composable
private fun WallpaperFramingDialog(
    settings: AppSettings,
    hostViewport: IntSize,
    onDismiss: () -> Unit,
    onSave: (WallpaperFraming, (Boolean) -> Unit) -> Unit,
) {
    val initialFraming = settings.wallpaperFraming
    var draft by remember(settings.wallpaperUri) { mutableStateOf(initialFraming) }
    var isSaving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val hasHostViewport = hostViewport.width > 0 && hostViewport.height > 0
    var previewState by remember(settings.wallpaperUri, hasHostViewport) {
        mutableStateOf(WallpaperPreviewState.LOADING)
    }
    val canEdit = !isSaving && previewState == WallpaperPreviewState.READY
    val scaleFormat = stringResource(R.string.settings_wallpaper_framing_scale_value)
    val scaleLabel = String.format(LocalConfiguration.current.locales[0], scaleFormat, (draft.scale * 100).roundToInt())
    val updateDraft: (WallpaperFraming) -> Unit = {
        if (!isSaving && previewState == WallpaperPreviewState.READY) {
            draft = it
            saveFailed = false
        }
    }

    DawnActionDialog(
        title = stringResource(R.string.settings_wallpaper_framing),
        onDismissRequest = onDismiss,
        isSaving = isSaving,
        footer = { actionsEnabled ->
            if (saveFailed) {
                Text(
                    text = stringResource(R.string.settings_wallpaper_framing_save_failed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            DawnDialogActions(
                actionsEnabled = actionsEnabled,
                actions = listOf(
                    DawnDialogAction(
                        label = stringResource(CoreUiR.string.dawn_cancel),
                        kind = DawnDialogActionKind.Cancel,
                        onClick = onDismiss,
                    ),
                    DawnDialogAction(
                        label = stringResource(
                            if (isSaving) R.string.settings_wallpaper_framing_saving else R.string.settings_wallpaper_framing_apply,
                        ),
                        enabled = canEdit && draft != initialFraming,
                        onClick = {
                            // 回调和重组之间可能还有已排队的点击，提交前再读一次当前图片状态。
                            if (!isSaving && previewState == WallpaperPreviewState.READY && draft != initialFraming) {
                                isSaving = true
                                saveFailed = false
                                onSave(draft) { saved ->
                                    if (saved) onDismiss()
                                    else {
                                        isSaving = false
                                        saveFailed = true
                                    }
                                }
                            }
                        },
                    ),
                ),
            )
        },
    ) {
        val instructions = when (previewState) {
            WallpaperPreviewState.LOADING -> R.string.settings_wallpaper_framing_loading
            WallpaperPreviewState.READY -> R.string.settings_wallpaper_framing_instructions
            WallpaperPreviewState.UNAVAILABLE -> R.string.settings_wallpaper_framing_unavailable
        }
        Text(
            text = stringResource(instructions),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (previewState == WallpaperPreviewState.UNAVAILABLE) {
                MaterialTheme.colorScheme.error
            } else {
                Color.Unspecified
            },
        )
        if (hasHostViewport) {
            val viewportAspect = hostViewport.width.toFloat() / hostViewport.height
            val previewWidth = with(LocalDensity.current) { (hostViewport.width * 0.42f).toDp() }
            TimetableWallpaper(
                settings = settings.copy(
                    wallpaperScale = draft.scale,
                    wallpaperPositionX = draft.positionX,
                    wallpaperPositionY = draft.positionY,
                ),
                modifier = Modifier.align(Alignment.CenterHorizontally)
                    .widthIn(max = previewWidth)
                    .fillMaxWidth()
                    .aspectRatio(viewportAspect)
                    .clip(RoundedCornerShape(DawnDesignTokens.RadiusMedium)),
                onFramingChange = updateDraft,
                onPreviewStateChanged = { previewState = it },
            )
        }
        Text(scaleLabel, style = MaterialTheme.typography.labelLarge.tabularNumbers())
        Slider(
            value = draft.scale,
            onValueChange = { updateDraft(draft.copy(scale = it)) },
            enabled = canEdit,
            valueRange = AppSettings.MIN_WALLPAPER_SCALE..AppSettings.MAX_WALLPAPER_SCALE,
            modifier = Modifier.semantics { contentDescription = scaleLabel },
        )
        TextButton(
            onClick = { updateDraft(WallpaperFraming()) },
            enabled = canEdit && draft != WallpaperFraming(),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.settings_wallpaper_framing_reset))
        }
    }
}

/** 细节页持有独立草稿，并让预览即时反映当前拖动值。 */
@Composable
internal fun SettingsCardAppearancePage(settingsState: State<AppSettings>, viewModel: SettingsViewModel) {
    val settings by settingsState
    val transparency = rememberSliderDraft(settingsState, AppearanceSlider.OVERLAY)
    val blur = rememberSliderDraft(settingsState, AppearanceSlider.BLUR)
    val brightness = rememberSliderDraft(settingsState, AppearanceSlider.BRIGHTNESS)
    val cardAlpha = rememberSliderDraft(settingsState, AppearanceSlider.CARD_ALPHA)
    val cardHeight = rememberSliderDraft(settingsState, AppearanceSlider.CARD_HEIGHT, wholeNumbers = true)
    val cardRadius = rememberSliderDraft(settingsState, AppearanceSlider.CARD_RADIUS, wholeNumbers = true)
    val previewSettings = settings.copy(
        transparency = transparency.displayedValue(settings.transparency),
        backgroundBlur = blur.displayedValue(settings.backgroundBlur),
        backgroundBrightness = brightness.displayedValue(settings.backgroundBrightness),
        cardAlpha = cardAlpha.displayedValue(settings.cardAlpha),
        courseItemHeightDp = cardHeight.displayedValue(settings.courseItemHeightDp.toFloat()).toInt(),
        cardCornerRadius = cardRadius.displayedValue(settings.cardCornerRadius.toFloat()).toInt(),
    )
    val percentFormat = stringResource(R.string.settings_percent_value)
    val dpFormat = stringResource(R.string.settings_dp_value)
    val locale = LocalConfiguration.current.locales[0]
    val percentLabel: (Float) -> String = { String.format(locale, percentFormat, (it * 100).roundToInt()) }
    val dpLabel: (Float) -> String = { String.format(locale, dpFormat, it.toInt()) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pinned = maxHeight >= 320.dp
        val previewHeight = (maxHeight * 0.28f).coerceAtMost(174.dp)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pinned) AppearancePreview(previewSettings, previewHeight)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (!pinned) AppearancePreview(previewSettings, 110.dp)
                PreferenceCategory(title = stringResource(R.string.settings_appearance_details)) {
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_wallpaper_overlay),
                        value = settings.transparency,
                        draft = transparency,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.OVERLAY, value, done) },
                        valueRange = 0f..1f,
                        valueText = percentLabel,
                        description = stringResource(R.string.settings_wallpaper_overlay_desc),
                        showDivider = true,
                    )
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_wallpaper_blur),
                        value = settings.backgroundBlur,
                        draft = blur,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.BLUR, value, done) },
                        valueRange = 0f..100f,
                        valueText = dpLabel,
                        description = stringResource(R.string.settings_wallpaper_blur_desc),
                        showDivider = true,
                    )
                    SettingRow(title = stringResource(R.string.settings_wallpaper_blur_effect), showDivider = true) {
                        val labels = mapOf(
                            WallpaperBlurEffect.GAUSSIAN to stringResource(R.string.settings_wallpaper_blur_gaussian),
                            WallpaperBlurEffect.HORIZONTAL to stringResource(R.string.settings_wallpaper_blur_horizontal),
                            WallpaperBlurEffect.VERTICAL to stringResource(R.string.settings_wallpaper_blur_vertical),
                        )
                        AppearanceSegments(
                            options = WallpaperBlurEffect.entries,
                            selectedIndex = settings.wallpaperBlurEffect.ordinal,
                            labelOf = { labels.getValue(it) },
                            onSelect = { _, effect -> viewModel.setWallpaperBlurEffect(effect) },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_wallpaper_brightness),
                        value = settings.backgroundBrightness,
                        draft = brightness,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.BRIGHTNESS, value, done) },
                        valueRange = 0f..AppSettings.MAX_BACKGROUND_BRIGHTNESS,
                        valueText = percentLabel,
                        description = stringResource(R.string.settings_wallpaper_brightness_desc),
                        showDivider = true,
                    )
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_course_card_height),
                        value = settings.courseItemHeightDp.toFloat(),
                        draft = cardHeight,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.CARD_HEIGHT, value, done) },
                        valueRange = 40f..100f,
                        valueText = dpLabel,
                        showDivider = true,
                        steps = 11,
                    )
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_course_card_radius),
                        value = settings.cardCornerRadius.toFloat(),
                        draft = cardRadius,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.CARD_RADIUS, value, done) },
                        valueRange = 0f..24f,
                        valueText = dpLabel,
                        showDivider = true,
                        steps = 23,
                    )
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_course_card_alpha),
                        value = settings.cardAlpha,
                        draft = cardAlpha,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.CARD_ALPHA, value, done) },
                        valueRange = 0.1f..1f,
                        valueText = percentLabel,
                        description = stringResource(R.string.settings_course_card_alpha_desc),
                        showDivider = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun fontStyleLabel(style: AppFontStyle): String = stringResource(when (style) {
    AppFontStyle.SYSTEM -> R.string.settings_appearance_font_system
    AppFontStyle.SERIF -> R.string.settings_appearance_font_serif
    AppFontStyle.MONOSPACE -> R.string.settings_appearance_font_monospace
})

private fun fontFamily(style: AppFontStyle): FontFamily = when (style) {
    AppFontStyle.SYSTEM -> FontFamily.Default
    AppFontStyle.SERIF -> FontFamily.Serif
    AppFontStyle.MONOSPACE -> FontFamily.Monospace
}

/** 页内草稿在详情区折叠期间仍观察保存结果，离开该页时随访问状态释放。 */
@Composable
private fun rememberSliderDraft(
    settings: State<AppSettings>,
    setting: AppearanceSlider,
    wholeNumbers: Boolean = false,
): SettingsSliderDraft {
    val canInteract = LocalSettingsPageInteraction.current
    val draft = remember(canInteract, setting, wholeNumbers) { SettingsSliderDraft(wholeNumbers) }
    draft.ObservePersistedValue { setting.persistedValue(settings.value) }
    return draft
}

/** 保留页访问保护，动画和焦点由共享分段控件管理。 */
@Composable
private fun <T> AppearanceSegments(
    options: List<T>,
    selectedIndex: Int,
    labelOf: (T) -> String,
    onSelect: (Int, T) -> Unit,
    modifier: Modifier,
) {
    val canInteract = LocalSettingsPageInteraction.current
    DawnSegmentedControl(
        options, selectedIndex, labelOf,
        onSelect = { index, option -> if (canInteract()) onSelect(index, option) },
        modifier = modifier,
    )
}

/** 预览使用真实课程卡，并遵循课表的壁纸处理及水平节次分隔线规则。 */
@Composable
private fun AppearancePreview(settings: AppSettings, previewHeight: Dp) {
    val scheme = MaterialTheme.colorScheme
    val radius = RoundedCornerShape(DawnDesignTokens.RadiusListGroup)
    val previewBackground by animateColorAsState(
        scheme.background,
        animationSpec = DawnMotionTokens.quickColorTween(LocalReducedMotion.current),
        label = "appearancePreviewBackground",
    )
    val wallpaper = settings.wallpaperUri
    var wallpaperColor by remember(wallpaper, scheme.onSurface) { mutableStateOf(scheme.onSurface) }
    val lineColor = remember(settings.dividerColor, settings.dividerAlpha) {
        settingsGridColor(settings.dividerColor).copy(alpha = settings.dividerAlpha)
    }
    val pattern = remember(settings.dividerType) {
        when (settings.dividerType) {
            DividerType.SOLID -> null
            DividerType.DASHED -> PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
            DividerType.DOTTED -> PathEffect.dashPathEffect(floatArrayOf(2f, 4f), 0f)
        }
    }
    val name = stringResource(R.string.settings_preview_course)
    val location = stringResource(R.string.settings_preview_location)
    val course = remember(name, location) {
        Course(id = -1L, name = name, location = location, dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 16)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.settings_appearance_preview),
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        Box(
            modifier = Modifier.fillMaxWidth().height(previewHeight).shadow(2.dp, radius)
                .clip(radius).background(previewBackground).border(dawnCardBorder(), radius),
        ) {
            TimetableWallpaper(
                settings = settings,
                modifier = Modifier.matchParentSize(),
                onContentColorChanged = { wallpaperColor = it },
            )
            // 等比例压缩节次间距，保留线宽、透明度和虚实样式。
            val rowHeight = (settings.courseItemHeightDp.coerceIn(40, 100) * 0.60f).dp
            Canvas(Modifier.matchParentSize()) {
                val rowPx = rowHeight.toPx()
                var y = 0f
                while (y < size.height) {
                    drawLine(lineColor, Offset(0f, y), Offset(size.width, y), settings.dividerWidthDp.dp.toPx(), pathEffect = pattern)
                    y += rowPx
                }
            }
            val hasWallpaper = !wallpaper.isNullOrBlank()
            val wallpaperForeground = wallpaperColor.takeIf { hasWallpaper && it != scheme.onSurface }
                ?: Color.Unspecified
            Text(
                text = "08:00",
                style = MaterialTheme.typography.labelMedium.tabularNumbers().withWallpaperTextEdge(wallpaperForeground),
                color = if (hasWallpaper) wallpaperColor else scheme.onSurface,
                modifier = Modifier.padding(start = 12.dp, top = 10.dp),
            )
            CompositionLocalProvider(
                LocalAppSettings provides settings,
                LocalWallpaperContrastColor provides wallpaperForeground,
            ) {
                TimetableCourseCard(
                    course = course,
                    modifier = Modifier.align(Alignment.TopCenter).width(116.dp)
                        .height((rowHeight * course.duration).coerceAtMost(previewHeight)),
                    isWallpaperSet = hasWallpaper,
                )
            }
        }
    }
}

/** 与实际课表网格使用同一非法色值回退。 */
private fun settingsGridColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrElse { Color(0xFFE5E7EB) }

@Composable
internal fun settingsThemeLabel(mode: AppThemeMode): String = stringResource(
    when (mode) {
        AppThemeMode.SYSTEM -> R.string.settings_theme_system
        AppThemeMode.LIGHT -> R.string.settings_theme_light
        AppThemeMode.DARK -> R.string.settings_theme_dark
    },
)
