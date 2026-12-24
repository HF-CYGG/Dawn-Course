package com.dawncourse.feature.timetable

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.TimetableFrostedBackdrop
import com.dawncourse.core.ui.components.drawWallpaperFrostedGlassRoundRect

/** 仅在顶栏下方露出的内容区绘制提示，手势和无障碍动作仍由原控件提供。 */
@Composable
internal fun TimetableWeekPullHint(
    motion: TimetablePageMotion,
    hasWallpaper: Boolean,
    modifier: Modifier,
    frostedBackdrop: TimetableFrostedBackdrop? = null,
) {
    val visible by remember(motion) { derivedStateOf { motion.weekPullReveal > 0f } }
    if (!visible) return

    val pullLabel = stringResource(R.string.timetable_pull_for_today)
    val releaseLabel = stringResource(R.string.timetable_release_for_today)
    val style = MaterialTheme.typography.labelSmall
    val colorScheme = MaterialTheme.colorScheme
    val fallbackBackground = colorScheme.surface.takeIf { hasWallpaper && frostedBackdrop == null }
    val showPlate = frostedBackdrop != null || fallbackBackground != null
    val foregroundColor = frostedBackdrop?.foreground ?: colorScheme.onSurface
    val textMeasurer = rememberTextMeasurer()
    val selfCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val reusablePath = remember { Path() }
    val reusableRect = remember { RectF() }
    val reusablePaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }

    Spacer(
        modifier
            .onGloballyPositioned { selfCoordinates[0] = it }
            .drawWithCache {
                val pullText = textMeasurer.measure(pullLabel, style, softWrap = false, maxLines = 1)
                val releaseText = textMeasurer.measure(releaseLabel, style, softWrap = false, maxLines = 1)
                val labelWidth = maxOf(pullText.size.width, releaseText.size.width, 1)
                val labelHeight = maxOf(pullText.size.height, releaseText.size.height).toFloat()
                val fullRingSize = 22.dp.toPx()
                val minRingSize = 12.dp.toPx()
                val plateWidth = if (showPlate) maxOf(labelWidth.toFloat(), fullRingSize) + 22.dp.toPx() else 0f
                val platePadding = if (showPlate) 5.dp.toPx() else 0f
                val plateCornerPx = 14.dp.toPx()
                val contentWidth = maxOf(labelWidth.toFloat(), plateWidth)
                val widthScale = ((size.width - 12.dp.toPx()).coerceAtLeast(1f) / contentWidth).coerceAtMost(1f)
                val inset = 2.dp.toPx()
                val spacing = 3.dp.toPx()
                val labelSpace = labelHeight + spacing + (inset + platePadding) * 2f
                val stroke = Stroke(width = 2.dp.toPx())
                val checkStroke = Stroke(width = stroke.width, cap = StrokeCap.Round)

                onDrawBehind {
                    // 先为小字保留标准字号，再随露出高度放大圆环。更浅时整组等比缩小。
                    val reveal = motion.weekPullReveal.coerceAtMost(size.height)
                    if (reveal <= 0f) return@onDrawBehind
                    val groupScale = (reveal / (labelSpace + minRingSize)).coerceAtMost(widthScale)
                    val availableHeight = reveal / groupScale
                    val ringSize = (availableHeight - labelSpace).coerceIn(minRingSize, fullRingSize)
                    val top = ((availableHeight - labelSpace - ringSize) / 2f).coerceAtLeast(0f) + inset + platePadding
                    val ready = motion.weekPullReady
                    val text = if (ready) releaseText else pullText
                    val ringCenter = Offset(center.x, top + labelHeight + spacing + ringSize / 2f)
                    val arcDiameter = ringSize - stroke.width
                    val radius = arcDiameter / 2f
                    // 有底板时前景与磨砂/兜底表面始终成对显示，无壁纸时按露出比例渐显。
                    val foreground = if (showPlate) foregroundColor else {
                        foregroundColor.copy(alpha = (reveal / fullRingSize).coerceAtMost(1f))
                    }

                    clipRect(bottom = reveal) {
                        if (showPlate) {
                            // 将底板还原到未缩放画布坐标系，确保磨砂玻璃里的模糊壁纸与背后 1:1 像素对齐。
                            val scaledWidth = plateWidth * groupScale
                            val scaledHeight = (labelHeight + spacing + ringSize + platePadding * 2f) * groupScale
                            val plateTopLeft = Offset(center.x - scaledWidth / 2f, (top - platePadding) * groupScale)
                            val plateSize = Size(scaledWidth, scaledHeight)
                            val plateCorner = CornerRadius(plateCornerPx * groupScale)
                            if (frostedBackdrop != null) {
                                val plateOffsetInRoot = frostedBackdrop.offsetInWallpaperRoot(
                                    source = selfCoordinates[0],
                                    localPoint = plateTopLeft,
                                )
                                drawWallpaperFrostedGlassRoundRect(
                                    backdrop = frostedBackdrop,
                                    topLeft = plateTopLeft,
                                    size = plateSize,
                                    cornerRadius = plateCorner,
                                    offsetInWallpaperRoot = plateOffsetInRoot,
                                    reusablePath = reusablePath,
                                    reusableRect = reusableRect,
                                    reusablePaint = reusablePaint,
                                )
                            } else if (fallbackBackground != null) {
                                drawRoundRect(
                                    color = fallbackBackground,
                                    topLeft = plateTopLeft,
                                    size = plateSize,
                                    cornerRadius = plateCorner,
                                )
                            }
                        }
                        scale(groupScale, groupScale, pivot = Offset(center.x, 0f)) {
                            drawText(
                                text,
                                color = foreground,
                                topLeft = Offset(center.x - text.size.width / 2f, top + (labelHeight - text.size.height) / 2f),
                            )
                            if (ready) {
                                drawCircle(foreground, radius, ringCenter, style = stroke)
                                val check = Path().apply {
                                    moveTo(ringCenter.x - radius * 0.43f, ringCenter.y)
                                    lineTo(ringCenter.x - radius * 0.12f, ringCenter.y + radius * 0.30f)
                                    lineTo(ringCenter.x + radius * 0.44f, ringCenter.y - radius * 0.30f)
                                }
                                drawPath(check, foreground, style = checkStroke)
                            } else {
                                drawCircle(
                                    foreground.copy(alpha = foreground.alpha * 0.24f), radius, ringCenter, style = stroke,
                                )
                                drawArc(
                                    foreground,
                                    startAngle = -90f,
                                    sweepAngle = 360f * motion.weekPullProgress,
                                    useCenter = false,
                                    topLeft = Offset(ringCenter.x - radius, ringCenter.y - radius),
                                    size = Size(arcDiameter, arcDiameter),
                                    style = stroke,
                                )
                            }
                        }
                    }
                }
            },
    )
}
