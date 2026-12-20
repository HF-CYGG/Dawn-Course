package com.dawncourse.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.util.CourseColorUtils

/**
 * 课表与设置预览共用的课程卡片
 *
 * 视觉原则：
 * - 自动按深/浅主题派生和谐课程色板，避免深色模式下浅色卡片刺眼
 * - 增加极细同色半透明描边与触达即缩（0.97）按压反馈，提升实体材质感
 * - 调课标记采用与卡片圆角同心的微胶囊，避免大圆角裁切
 */
@Composable
fun TimetableCourseCard(
    course: Course,
    modifier: Modifier = Modifier,
    isCurrentWeek: Boolean = true,
    isWallpaperSet: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val settings = LocalAppSettings.current
    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.background.luminance() < 0.5f
    val displayName = settings.courseShortNames[course.id]?.takeIf(String::isNotBlank) ?: course.name
    val interactionSource = remember { MutableInteractionSource() }

    // 1. 派生双态课程语义配色
    val rawColor = CourseColorUtils.parseColor(CourseColorUtils.getCourseColor(course))
    val palette = remember(rawColor, isDarkTheme, settings.cardAlpha) {
        CourseColorUtils.resolveCardPalette(
            rawColor = rawColor,
            isDarkTheme = isDarkTheme,
            alpha = settings.cardAlpha,
        )
    }

    val baseColor = if (isCurrentWeek) {
        palette.container
    } else {
        if (isWallpaperSet) {
            // 有壁纸时抬升非本周卡片底色不透明度，避免与文字透明叠加导致难以辨认。
            colorScheme.surface.copy(alpha = 0.78f)
        } else {
    val effectiveSurface = if (isWallpaperSet && wallpaperContrast != Color.Unspecified) {
        // 按壁纸采样对比度推导真实底层明暗，防止主题 surface 在合成校验时反向否定壁纸文字色。
        if (wallpaperContrast.luminance() >= 0.5f) Color(0xFF141416) else Color.White
    } else {
        colorScheme.surface
    }
            colorScheme.surfaceContainerHighest.copy(alpha = 0.50f)
        }
    }

    // 2. 动态校验文本对比度（有壁纸且半透明时确保文字仍清晰可读）
    val contentAlpha = when {
        isCurrentWeek -> 1f
        isWallpaperSet -> 0.72f
        else -> 0.58f
    }
    val wallpaperContrast = LocalWallpaperContrastColor.current
    val preferredTextColor = if (isCurrentWeek) {
        if (isWallpaperSet && settings.cardAlpha < 0.45f && wallpaperContrast != Color.Unspecified) {
            wallpaperContrast
        } else {
            palette.content
        }
    } else {
        colorScheme.onSurface
    }
    val resolvedTextColor = resolveCourseTextColor(
        baseColor = baseColor,
        surfaceColor = effectiveSurface,
        fallback = preferredTextColor,
    ).copy(alpha = contentAlpha)
    val resolvedSecondaryColor = resolvedTextColor.copy(alpha = (contentAlpha * 0.78f).coerceAtLeast(0.45f))

    // 3. 统一圆角与半透明极细描边
    val cornerRadiusDp = settings.cardCornerRadius.coerceIn(0, 32).dp
    val cardShape = RoundedCornerShape(cornerRadiusDp)
    val border = if (isCurrentWeek) {
        BorderStroke(width = 0.75.dp, color = palette.border)
    } else if (isWallpaperSet) {
        BorderStroke(width = 0.6.dp, color = colorScheme.outline.copy(alpha = 0.28f))
    } else {
        BorderStroke(width = 0.5.dp, color = colorScheme.outlineVariant.copy(alpha = 0.32f))
    }

    Surface(
        modifier = modifier
            .padding(2.dp)
            .then(
                if (onClick != null) {
                    Modifier.pressScale(interactionSource = interactionSource, pressedScale = 0.965f)
                } else {
                    Modifier
                },
            ),
        shape = cardShape,
        color = baseColor,
        border = border,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = androidx.compose.material3.ripple(bounded = true),
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            val cardMaxHeight = maxHeight
            val cardMaxWidth = maxWidth
            // 窄列宽下自动精简次要信息，保证课程名完整可读
            val showDetails = cardMaxWidth >= 30.dp && isCurrentWeek
            val horizontalPad = if (cardMaxWidth >= 46.dp) 6.dp else 4.dp
            val verticalPad = if (cardMaxHeight >= 60.dp) 7.dp else 5.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPad, vertical = verticalPad),
                verticalArrangement = if (showDetails) Arrangement.SpaceBetween else Arrangement.Center,
            ) {
                val nameMaxHeight = if (showDetails && course.location.isNotBlank()) {
                    cardMaxHeight * 0.62f
                } else {
                    cardMaxHeight
                }
                // 顶部行：课程名 + 调课同心微胶囊（避免绝对定位遮挡首字或被大圆角裁切）
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (course.isModified && cardMaxWidth >= 36.dp) {
                        val badgeRadius = DawnDesignTokens.concentricRadius(
                            outerRadius = cornerRadiusDp,
                            inset = horizontalPad,
                            minRadius = 4.dp,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(badgeRadius))
                                .background(colorScheme.errorContainer.copy(alpha = 0.92f))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.dawn_course_adjusted_badge),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.5.sp,
                                    lineHeight = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colorScheme.onErrorContainer,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = displayName,
                        modifier = Modifier.heightIn(max = nameMaxHeight),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isCurrentWeek) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = if (isCurrentWeek) 12.sp else 11.sp,
                            lineHeight = 14.5.sp,
                            color = resolvedTextColor,
                        ),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 底部信息块（仅本周且宽度充足时显示）
                if (showDetails) {
                    Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                        if (course.location.isNotBlank()) {
                            Row(verticalAlignment = Alignment.Top) {
                                if (settings.showCourseIcons && cardMaxWidth >= 48.dp) {
                                    Icon(
                                        imageVector = Icons.Default.Place,
                                        contentDescription = null,
                                        tint = resolvedSecondaryColor,
                                        modifier = Modifier
                                            .padding(top = 1.dp)
                                            .size(10.5.dp),
                                    )
                                    Spacer(modifier = Modifier.width(1.5.dp))
                                }
                                Text(
                                    text = course.location,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 10.sp,
                                        lineHeight = 11.5.sp,
                                        color = resolvedSecondaryColor,
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        val teacherText = cleanTeacherText(course.teacher)
                        if (teacherText.isNotEmpty() && (cardMaxHeight >= 84.dp || course.location.isBlank())) {
                            Text(
                                text = teacherText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 10.sp,
                                    lineHeight = 11.5.sp,
                                    color = resolvedSecondaryColor,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 兜底校验最终文字颜色在合成底色上的对比度，确保不低于 3.5:1
 */
private fun resolveCourseTextColor(baseColor: Color, surfaceColor: Color, fallback: Color): Color {
    val baseComposite = Color(
        ColorUtils.compositeColors(baseColor.toArgb(), surfaceColor.toArgb()),
    )
    val baseArgb = baseComposite.toArgb()
    val fallbackContrast = ColorUtils.calculateContrast(fallback.toArgb(), baseArgb)
    val lightText = Color.White
    val darkText = Color(0xFF141416)
    val lightContrast = ColorUtils.calculateContrast(lightText.toArgb(), baseArgb)
    val darkContrast = ColorUtils.calculateContrast(darkText.toArgb(), baseArgb)
    val best = if (lightContrast >= darkContrast) lightText else darkText
    return if (fallbackContrast >= 3.5) fallback else best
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
