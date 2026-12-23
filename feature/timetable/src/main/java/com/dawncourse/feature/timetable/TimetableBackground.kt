package com.dawncourse.feature.timetable

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.ui.components.DrawTimetableWallpaper
import com.dawncourse.core.ui.components.TimetableWallpaper
import com.dawncourse.core.ui.components.TimetableWallpaperFrame

/** 让实时课表与冷启动占位通过同一入口渲染背景。 */
@Composable
internal fun TimetableBackground(
    settings: AppSettings,
    modifier: Modifier = Modifier,
    onContentColorChanged: (Color) -> Unit = {},
    startupWallpaper: TimetableWallpaperFrame? = null,
) {
    if (startupWallpaper != null) {
        DrawTimetableWallpaper(startupWallpaper, modifier)
        return
    }
    TimetableWallpaper(
        settings = settings,
        modifier = modifier,
        onContentColorChanged = onContentColorChanged,
    )
}

/** 共享渲染器用主题前景表示无壁纸或解码尚未完成。 */
@Composable
internal fun timetableWallpaperForeground(contentColor: Color): Color =
    contentColor.takeUnless { it == MaterialTheme.colorScheme.onSurface } ?: Color.Unspecified
