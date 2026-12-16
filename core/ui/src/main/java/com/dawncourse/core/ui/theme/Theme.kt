package com.dawncourse.core.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.AppSettings
import androidx.palette.graphics.Palette
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 非动态默认配色使用低色度蓝灰。每组角色同时提供前景和容器，避免继承紫色残留。
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFABC8E1),
    onPrimary = Color(0xFF12334A),
    primaryContainer = Color(0xFF2A4961),
    onPrimaryContainer = Color(0xFFCEE5FC),
    inversePrimary = Color(0xFF405E76),
    secondary = Color(0xFFB9C8D4),
    onSecondary = Color(0xFF24333D),
    secondaryContainer = Color(0xFF3B4A54),
    onSecondaryContainer = Color(0xFFD5E4F0),
    tertiary = Color(0xFFB0CDCA),
    onTertiary = Color(0xFF193534),
    tertiaryContainer = Color(0xFF304C4A),
    onTertiaryContainer = Color(0xFFCCE9E6),
    background = DawnDarkPage,
    onBackground = DawnDarkTitle,
    surface = DawnDarkPage,
    onSurface = DawnDarkTitle,
    surfaceVariant = Color(0xFF43474C),
    onSurfaceVariant = Color(0xFFC2C7CE),
    surfaceTint = Color(0xFFABC8E1),
    inverseSurface = Color(0xFFE3E6EA),
    inverseOnSurface = Color(0xFF2C3035),
    outline = Color(0xFF8D939A),
    outlineVariant = Color(0xFF43474C),
    surfaceDim = DawnDarkPage,
    surfaceBright = DawnDarkInset,
    surfaceContainerLowest = Color(0xFF0E0F11),
    surfaceContainerLow = Color(0xFF1B1D20),
    surfaceContainer = DawnDarkCard,
    surfaceContainerHigh = DawnDarkBlock,
    surfaceContainerHighest = DawnDarkInset,
).withDawnFixedColors()

// 浅色方案用明度分出页面与卡片，标题与次级文本各有对应前景。
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF405E76),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD2E6F8),
    onPrimaryContainer = Color(0xFF173346),
    inversePrimary = Color(0xFFABC8E1),
    secondary = Color(0xFF52616D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E4F0),
    onSecondaryContainer = Color(0xFF20313D),
    tertiary = Color(0xFF466461),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCE9E6),
    onTertiaryContainer = Color(0xFF183735),
    background = Color(0xFFF8F9FC),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF8F9FC),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFDFE4EB),
    onSurfaceVariant = Color(0xFF43484F),
    surfaceTint = Color(0xFF405E76),
    inverseSurface = Color(0xFF2D3035),
    inverseOnSurface = Color(0xFFF0F2F6),
    outline = Color(0xFF737981),
    outlineVariant = Color(0xFFC3C8D0),
    surfaceDim = Color(0xFFD9DDE3),
    surfaceBright = Color(0xFFF8F9FC),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF2F4F8),
    surfaceContainer = Color(0xFFECEEF2),
    surfaceContainerHigh = Color(0xFFE6E9EE),
    surfaceContainerHighest = Color(0xFFE0E3E9),
).withDawnFixedColors()

/** 固定色角色跨深浅模式共享，也使用同一低色度来源。 */
private fun ColorScheme.withDawnFixedColors(): ColorScheme = copy(
    primaryFixed = Color(0xFFD2E6F8),
    primaryFixedDim = Color(0xFFABC8E1),
    onPrimaryFixed = Color(0xFF173346),
    onPrimaryFixedVariant = Color(0xFF2A4961),
    secondaryFixed = Color(0xFFD5E4F0),
    secondaryFixedDim = Color(0xFFB9C8D4),
    onSecondaryFixed = Color(0xFF20313D),
    onSecondaryFixedVariant = Color(0xFF3B4A54),
    tertiaryFixed = Color(0xFFCCE9E6),
    tertiaryFixedDim = Color(0xFFB0CDCA),
    onTertiaryFixed = Color(0xFF183735),
    onTertiaryFixedVariant = Color(0xFF304C4A),
)

val LocalAppSettings = staticCompositionLocalOf { AppSettings() }
// 壁纸动态取色的对比色（用于主页面顶栏等需要与背景形成对比的图标/文字）
// 壁纸动态取色的对比色（仅用于需要与背景形成对比的图标/文字）
val LocalWallpaperContrastColor = staticCompositionLocalOf { Color.Unspecified }

/**
 * 应用全局主题 Composable
 *
 * 负责提供 Material Design 3 的上下文环境，包括颜色、排版等。
 * 支持 Android 12+ 的动态取色 (Dynamic Color) 功能。
 *
 * @param appSettings 应用设置（动态取色、字体等）
 * @param darkTheme 是否使用深色主题，默认为系统设置
 * @param content 需要被主题包裹的 UI 内容
 */
@Composable
fun DawnTheme(
    appSettings: AppSettings = AppSettings(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    // 由壁纸生成的主题配色（动态取色开关打开且设置了壁纸时才生效）
    var wallpaperColorScheme by remember(appSettings.dynamicColor, appSettings.wallpaperUri, darkTheme) {
        mutableStateOf<ColorScheme?>(null)
    }
    // 由壁纸主色推导的对比色，限制在固定 6 色范围内，避免“太花”
    var wallpaperContrastColor by remember(appSettings.dynamicColor, appSettings.wallpaperUri, darkTheme) {
        mutableStateOf<Color?>(null)
    }

    // 壁纸变化或主题模式变化时重新计算动态配色
    LaunchedEffect(appSettings.dynamicColor, appSettings.wallpaperUri, darkTheme) {
        if (!appSettings.dynamicColor || appSettings.wallpaperUri.isNullOrBlank()) {
            wallpaperColorScheme = null
            wallpaperContrastColor = null
            return@LaunchedEffect
        }
        val result = visualEnhancementOrNull {
            generateColorSchemeFromWallpaper(context, appSettings.wallpaperUri, darkTheme)
        }
        wallpaperColorScheme = result?.first
        wallpaperContrastColor = result?.second
    }

    // 内置回退配色
    val fallbackScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    // 系统动态取色（Material You）
    //
    // dynamic*ColorScheme() 会读取约 65 个 android.R.color.system_* 系统资源，
    // 这些资源由 ROM 通过 RRO 提供。部分第三方 ROM 上可能缺失或解析失败，
    // 抛出的 Resources.NotFoundException 会直接让首帧组合崩溃（表现为启动即闪退）。
    // 动态取色属于视觉增强，失败时回退到内置配色即可。
    val systemDynamicScheme = remember(darkTheme, context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }.getOrNull()
        } else {
            null
        }
    }

    // 颜色策略：优先壁纸取色，其次系统动态取色，最后回退到默认主题
    val colorScheme = when {
        appSettings.dynamicColor && wallpaperColorScheme != null -> wallpaperColorScheme ?: fallbackScheme
        appSettings.dynamicColor && systemDynamicScheme != null -> systemDynamicScheme
        else -> fallbackScheme
    }
    // 顶栏对比色：优先壁纸对比色，否则使用主题 onSurface
    val resolvedTopBarIconColor = wallpaperContrastColor ?: colorScheme.onSurface
    
    // 设置状态栏颜色
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            view.context.findActivityOrNull()?.let { activity ->
                val window = activity.window
                // 在 Edge-to-Edge 模式下，状态栏背景应为透明
                window.statusBarColor = androidx.compose.ui.graphics.Color.Transparent.toArgb()
                // 状态栏图标颜色控制：非深色模式下图标为深色
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            }
        }
    }

    val typography = getTypography(appSettings.fontStyle)
    // 读取系统减弱动画偏好；Preview/EditMode 下默认为 false 避免预览工具异常
    val reducedMotion = if (view.isInEditMode) {
        false
    } else {
        rememberSystemReducedMotion()
    }

    CompositionLocalProvider(
        LocalAppSettings provides appSettings,
        LocalWallpaperContrastColor provides resolvedTopBarIconColor,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content
        )
    }
}

/**
 * 从壁纸提取主色并生成简化主题色，同时计算顶栏对比色
 *
 * 设计原则：
 * 1. 主色取自壁纸主色，但降低饱和度，避免视觉过于花哨
 * 2. 亮度范围根据深浅主题限制，确保整体可读性
 * 3. 对比色从固定 6 色中选择与背景对比最强的颜色
 */
private suspend fun generateColorSchemeFromWallpaper(
    context: Context,
    wallpaperUri: String?,
    darkTheme: Boolean
): Pair<ColorScheme, Color>? {
    if (wallpaperUri.isNullOrBlank()) return null
    // 使用低分辨率位图取色，减少内存与计算开销
    val bitmap = loadPaletteBitmap(context, wallpaperUri) ?: return null
    val palette = Palette.from(bitmap).maximumColorCount(8).generate()
    val dominant = palette.getDominantColor(0)
    if (dominant == 0) return null
    // HSL 调整：降低饱和度并限定亮度区间，避免过亮或过暗
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(dominant, hsl)
    val saturation = hsl[1].coerceAtMost(0.35f)
    val lightness = if (darkTheme) {
        hsl[2].coerceIn(0.30f, 0.60f)
    } else {
        hsl[2].coerceIn(0.45f, 0.80f)
    }
    val primary = Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], saturation, lightness)))
    val secondary = Color(ColorUtils.HSLToColor(floatArrayOf((hsl[0] + 20f) % 360f, saturation * 0.7f, lightness)))
    val tertiary = Color(ColorUtils.HSLToColor(floatArrayOf((hsl[0] + 40f) % 360f, saturation * 0.5f, lightness)))
    val scheme = if (darkTheme) {
        darkColorScheme(primary = primary, secondary = secondary, tertiary = tertiary)
    } else {
        lightColorScheme(primary = primary, secondary = secondary, tertiary = tertiary)
    }
    // 对比色：从固定 6 色中挑选与壁纸主色对比最强的颜色
    val contrastColor = pickBestContrastColor(dominant)
    return scheme to contrastColor
}

/**
 * 在固定 6 色中选择与背景对比度最高的颜色
 *
 * 颜色集合：白、浅灰、灰、棕、深棕、黑
 */
private fun pickBestContrastColor(backgroundColor: Int): Color {
    val candidates = listOf(
        Color(0xFFFFFFFF), // 白
        Color(0xFFE0E0E0), // 浅灰
        Color(0xFF9E9E9E), // 灰
        Color(0xFF8D6E63), // 棕
        Color(0xFF4E342E), // 深棕
        Color(0xFF000000)  // 黑
    )
    var bestColor = candidates.first()
    var bestContrast = -1.0
    candidates.forEach { candidate ->
        val contrast = ColorUtils.calculateContrast(candidate.toArgb(), backgroundColor)
        if (contrast > bestContrast) {
            bestContrast = contrast
            bestColor = candidate
        }
    }
    return bestColor
}

/**
 * 加载用于调色板分析的低分辨率壁纸位图
 *
 * 仅用于取色，不用于显示，优先控制尺寸以降低内存占用。
 */
private suspend fun loadPaletteBitmap(context: Context, wallpaperUri: String): Bitmap? {
    return withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val uri = Uri.parse(wallpaperUri)
        val decoded = visualEnhancementOrNull {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    // 限制目标尺寸，避免高分辨率壁纸造成内存压力
                    val targetWidth = minOf(info.size.width, 256)
                    val targetHeight = minOf(info.size.height, 256)
                    decoder.setTargetSize(targetWidth, targetHeight)
                }
            } else {
                val options = BitmapFactory.Options().apply {
                    // 旧版本通过采样率降低解码成本
                    inSampleSize = 4
                }
                resolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, options)
                }
            }
        }
        decoded?.let { bitmap ->
            if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                bitmap
            }
        }
    }
}

/** 视觉增强失败只回退默认值；协程取消必须继续向上游传播。 */
internal suspend fun <T> visualEnhancementOrNull(block: suspend () -> T): T? = try {
    block()
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (_: Exception) {
    null
}

/** 通过引用身份检测循环的通用包装链遍历，避免异常 ContextWrapper 链无限循环。 */
internal fun <T : Any> findInWrapperChainOrNull(
    start: T,
    next: (T) -> T?,
    matches: (T) -> Boolean,
): T? {
    val visited = Collections.newSetFromMap(IdentityHashMap<T, Boolean>())
    var current: T? = start
    while (current != null && visited.add(current)) {
        if (matches(current)) return current
        current = next(current)
    }
    return null
}

/** 安全遍历 ContextWrapper 链；Preview、RemoteViews 等非 Activity 上下文不触发状态栏副作用。 */
internal fun Context.findActivityOrNull(): Activity? = findInWrapperChainOrNull(
    start = this,
    next = { context -> (context as? ContextWrapper)?.baseContext },
    matches = { context -> context is Activity },
) as? Activity
