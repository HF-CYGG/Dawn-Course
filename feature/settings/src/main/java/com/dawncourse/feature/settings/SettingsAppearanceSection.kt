package com.dawncourse.feature.settings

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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.DividerType
import com.dawncourse.core.domain.model.WallpaperMode
import com.dawncourse.core.ui.components.TimetableCourseCard
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.ui.util.CourseColorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val hasWallpaper = settings.wallpaperUri != null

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
                        showDivider = true,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_show_course_icons),
                        description = stringResource(R.string.settings_show_course_icons_desc),
                        icon = { Icon(Icons.Default.Image, null) },
                        checked = settings.showCourseIcons,
                        onCheckedChange = viewModel::setShowCourseIcons,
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
                    SmoothSliderSetting(
                        title = stringResource(R.string.settings_wallpaper_brightness),
                        value = settings.backgroundBrightness,
                        draft = brightness,
                        onSave = { value, done -> viewModel.saveAppearanceSlider(AppearanceSlider.BRIGHTNESS, value, done) },
                        valueRange = 0f..1f,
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
    var wallpaperColor by remember(wallpaper) { mutableStateOf<Color?>(null) }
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
            if (!wallpaper.isNullOrBlank()) {
                key(wallpaper) { SettingsPreviewWallpaper(settings) { wallpaperColor = it } }
            }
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
            val timeColor = if (wallpaper.isNullOrBlank()) scheme.onSurface
                else previewTimeColor(wallpaperColor, scheme.background, settings.backgroundBrightness, settings.transparency)
            Text(
                text = "08:00",
                style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                color = timeColor,
                modifier = Modifier.padding(start = 12.dp, top = 10.dp),
            )
            val hasWallpaper = !wallpaper.isNullOrBlank()
            CompositionLocalProvider(
                LocalAppSettings provides settings,
                LocalWallpaperContrastColor provides if (hasWallpaper) timeColor else Color.Unspecified,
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

/** 按预览实际绘制顺序算背景，再检查时间轴小字的对比度。 */
private fun previewTimeColor(wallpaper: Color?, background: Color, brightness: Float, overlay: Float): Color {
    val image = wallpaper?.let { color ->
        color.copy(red = color.red * brightness, green = color.green * brightness, blue = color.blue * brightness)
            .compositeOver(background)
    } ?: background
    val rendered = Color.Black.copy(alpha = overlay).compositeOver(image)
    val preferred = CourseColorUtils.getBestContentColor(rendered)
    return if (ColorUtils.calculateContrast(preferred.toArgb(), rendered.toArgb()) >= 4.5) preferred
        else if (preferred == Color.Black) Color.White else Color.Black
}

/** 壁纸解码键只跟随 URI，拖动通过颜色矩阵、模糊和遮罩更新。 */
@Composable
private fun BoxScope.SettingsPreviewWallpaper(settings: AppSettings, onColorSampled: (Color?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallpaper = settings.wallpaperUri
    var analyzed by remember(wallpaper) { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val request = remember(context, wallpaper, reducedMotion) {
        ImageRequest.Builder(context).data(wallpaper).allowHardware(false).crossfade(!reducedMotion).build()
    }
    val brightnessMatrix = remember(settings.backgroundBrightness) {
        val brightness = settings.backgroundBrightness
        ColorMatrix().apply { setToScale(brightness, brightness, brightness, 1f) }
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = if (settings.wallpaperMode == WallpaperMode.CROP) ContentScale.Crop else ContentScale.FillBounds,
        colorFilter = ColorFilter.colorMatrix(brightnessMatrix),
        modifier = Modifier.matchParentSize().blur(settings.backgroundBlur.dp),
        onSuccess = { result ->
            if (!analyzed) {
                analyzed = true
                scope.launch {
                    val color = withContext(Dispatchers.Default) {
                        runCatching {
                            val bitmap = result.result.drawable.toBitmap(32, 32)
                            val pixels = IntArray(bitmap.width * bitmap.height)
                            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                            // 保留有透明区域的壁纸颜色，后续与实际主题底色合成。
                            var opacity = 0
                            var red = 0
                            var green = 0
                            var blue = 0
                            for (pixel in pixels) {
                                val alpha = android.graphics.Color.alpha(pixel)
                                opacity += alpha
                                red += android.graphics.Color.red(pixel) * alpha
                                green += android.graphics.Color.green(pixel) * alpha
                                blue += android.graphics.Color.blue(pixel) * alpha
                            }
                            if (opacity == 0) Color.Transparent else Color(
                                red = red / (255f * opacity),
                                green = green / (255f * opacity),
                                blue = blue / (255f * opacity),
                                alpha = opacity / (255f * pixels.size),
                            )
                        }.getOrNull()
                    }
                    onColorSampled(color)
                }
            }
        },
    )
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = settings.transparency)))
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
