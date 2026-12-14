package com.dawncourse.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.util.CourseColorUtils

/** 课表与设置预览共用的课程卡片，外观取当前主题与 LocalAppSettings。 */
@Composable
fun TimetableCourseCard(
    course: Course,
    modifier: Modifier = Modifier,
    isCurrentWeek: Boolean = true,
    isWallpaperSet: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val settings = LocalAppSettings.current
    val displayName = settings.courseShortNames[course.id]?.takeIf(String::isNotBlank) ?: course.name
    // 1. 动态计算背景颜色
    val rawColor = CourseColorUtils.parseColor(CourseColorUtils.getCourseColor(course))
    val baseColor = if (isCurrentWeek) {
        rawColor.copy(alpha = settings.cardAlpha.coerceIn(0f, 1f))
    } else {
        if (isWallpaperSet) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        }
    }

    // 2. 动态计算内容透明度
    // 非本周课程文字保持更高透明度，避免因卡片降饱和/降亮度导致难以识别
    val contentAlpha = if (isCurrentWeek) 1f else 0.6f
    val timetableTextColor = LocalWallpaperContrastColor.current
    val fallbackTextColor = if (isCurrentWeek) {
        if (timetableTextColor != Color.Unspecified) {
            timetableTextColor
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val resolvedTextColor = resolveCourseTextColor(
        baseColor = baseColor,
        surfaceColor = MaterialTheme.colorScheme.surface,
        fallback = fallbackTextColor
    ).copy(alpha = contentAlpha)

    // 3. 边框样式（有壁纸时增强识别度）
    val cardShape = RoundedCornerShape(settings.cardCornerRadius.coerceIn(0, 32).dp)
    val border = if (!isCurrentWeek && isWallpaperSet) {
        BorderStroke(
            width = 0.6.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f),
        )
    } else {
        null
    }

    // 性能优化：使用 BoxWithConstraints 替代 Box 以支持响应式布局
    Surface(
        modifier = modifier.padding(2.dp), // 卡片之间的空隙
        shape = cardShape,
        color = baseColor,
        border = border,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            )
        ) {
            val cardMaxHeight = maxHeight
            val cardMaxWidth = maxWidth
            // 宽度检测：如果宽度小于 30dp，则隐藏详细信息以避免拥挤
            val showDetails = cardMaxWidth >= 30.dp && isCurrentWeek

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 8.dp), // 内部间距
                verticalArrangement = if (showDetails) Arrangement.SpaceBetween else Arrangement.Center // 根据内容量决定对齐方式
            ) {
                val nameMaxHeight = if (showDetails && course.location.isNotBlank()) cardMaxHeight * 0.62f else cardMaxHeight
                // 1. 课程名
                Text(
                    text = displayName,
                    modifier = Modifier.heightIn(max = nameMaxHeight),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (isCurrentWeek) FontWeight.Bold else FontWeight.Normal,
                        fontSize = if (isCurrentWeek) 12.sp else 11.sp,
                        lineHeight = 14.sp, // 稍微紧凑一点
                        color = resolvedTextColor
                    ),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )

                // 2. 底部信息块 (仅本周且宽度足够时显示)
                if (showDetails) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(1.dp) // 极小的间距
                    ) {
                        // 教室
                        if (course.location.isNotBlank()) {
                            Row(verticalAlignment = Alignment.Top) {
                                if (settings.showCourseIcons && cardMaxWidth >= 48.dp) {
                                    Icon(
                                        Icons.Default.Place, contentDescription = null,
                                        tint = resolvedTextColor, modifier = Modifier.size(11.dp),
                                    )
                                }
                                Text(
                                    text = course.location,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 10.sp,
                                        lineHeight = 11.sp,
                                        color = resolvedTextColor
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // 老师
                        val teacherText = cleanTeacherText(course.teacher)
                        if (teacherText.isNotEmpty() && (cardMaxHeight >= 84.dp || course.location.isBlank())) {
                            Text(
                                text = teacherText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 10.sp,
                                    lineHeight = 11.sp,
                                    color = resolvedTextColor
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // 调课标记 (左上角)
            if (course.isModified) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clip(RoundedCornerShape(bottomEnd = 8.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = "调",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    )
                }
            }
        }
    }
}

private fun resolveCourseTextColor(baseColor: Color, surfaceColor: Color, fallback: Color): Color {
    val baseComposite = Color(
        ColorUtils.compositeColors(baseColor.toArgb(), surfaceColor.toArgb())
    )
    val baseArgb = baseComposite.toArgb()
    val fallbackContrast = ColorUtils.calculateContrast(fallback.toArgb(), baseArgb)
    val lightText = Color.White
    val darkText = Color(0xFF121212)
    val lightContrast = ColorUtils.calculateContrast(lightText.toArgb(), baseArgb)
    val darkContrast = ColorUtils.calculateContrast(darkText.toArgb(), baseArgb)
    val best = if (lightContrast >= darkContrast) lightText else darkText
    return if (fallbackContrast >= 3.0) fallback else best
}
private fun cleanTeacherText(raw: String): String {
    if (raw.isBlank()) return ""
    var cleaned = raw.replace(Regex("\\s+"), " ").trim()
    cleaned = cleaned.replace(Regex("^(教师|任课教师)\\s*[:：]?\\s*"), "")
    val stopRegex = Regex("(教学班组成|教学班|考核方式|课程学时组成|课程学时|课程性质|课程属性|课程类别|课程类型|选课备注|备注|人数|班级组成|班级|课序号|课程号|课程代码|开课单位|上课对象|授课对象|授课形式)")
    val match = stopRegex.find(cleaned)
    if (match != null && match.range.first > 0) {
        cleaned = cleaned.substring(0, match.range.first).trim()
    }
    cleaned = cleaned.trimEnd { it == '，' || it == ',' || it == ';' || it == '；' || it == '/' }
    return cleaned
}
