package com.dawncourse.feature.widget

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.dawncourse.core.domain.model.CourseOccurrence
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Widget 刷新时可显示的课次状态。 */
enum class CourseLiveStatus {
    /** 当前时刻属于真实课次的左闭右开区间。 */
    LIVE,
    /** 未来一小时内开课，剩余分钟向上取整。 */
    SOON,
    /** 今日列表中的常规行，也用于历史课次与待配置时间的课次。 */
    UPCOMING,
    /** 明日预告，不携带进度或倒计时。 */
    TOMORROW,
}

/** 从一个真实课次生成的不可变展示项，徽章文案由宿主按语言资源生成。 */
data class WidgetCourseItem(
    /** 用于课程详情跳转的原始日期、实际日期和课次变体。 */
    val row: WidgetCourseRow,
    val courseId: Long,
    val name: String,
    val location: String,
    val teacher: String,
    /** 时间未配置时为空，宿主可使用 [row] 的节次范围生成本地化兜底。 */
    val startTimeText: String,
    /** 时间未配置时为空。 */
    val endTimeText: String,
    val accentColorLight: Color,
    val accentColorDark: Color,
    val status: CourseLiveStatus,
    /** 仅在 [CourseLiveStatus.SOON] 时有值。 */
    val minutesUntilStart: Int?,
    /** 仅在 [CourseLiveStatus.LIVE] 时为 1..99，其余为 0。 */
    val progressPercent: Int,
)

/** 既有用途与两日预告从同一真实课次集合选取。 */
internal class WidgetCourseProjection(
    val displayItems: List<WidgetCourseItem>,
    val todayItems: List<WidgetCourseItem>,
    val tomorrowItems: List<WidgetCourseItem>,
)

internal fun projectWidgetCourses(
    purpose: WidgetPurpose,
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    now: Instant,
    midnight: Instant,
    courseZone: ZoneId,
    courseShortNames: Map<Long, String>,
): WidgetCourseProjection {
    val tomorrow = today.plusDays(1)
    val items = mutableMapOf<CourseOccurrence, WidgetCourseItem>()
    fun item(occurrence: CourseOccurrence) = items.getOrPut(occurrence) {
        occurrence.toWidgetCourseItem(now, courseZone, courseShortNames)
    }
    return WidgetCourseProjection(
        displayItems = selectWidgetOccurrences(purpose, occurrences, today, now, midnight).map(::item),
        todayItems = selectWidgetOccurrences(WidgetPurpose.REMAINING, occurrences, today, now, midnight).map(::item),
        // 同一课次可能在设备今天开课、学期日历上却属于明天。预告状态只标在预告列表。
        tomorrowItems = occurrences.filter { it.actualDate == tomorrow }.map {
            item(it).copy(status = CourseLiveStatus.TOMORROW, minutesUntilStart = null, progressPercent = 0)
        },
    )
}

private fun CourseOccurrence.toWidgetCourseItem(
    now: Instant,
    zone: ZoneId,
    courseShortNames: Map<Long, String>,
): WidgetCourseItem {
    val title = courseShortNames[id.courseId]?.takeIf(String::isNotBlank) ?: course.name
    val start = startAt
    val end = endAt
    val row = WidgetCourseRow(
        course = course.copy(location = location),
        date = actualDate,
        originalDate = id.originalDate,
        variant = id.variant,
        startAt = start,
        endAt = end,
        displayName = title,
    )
    val status = when {
        start != null && end != null && start <= now && now < end -> CourseLiveStatus.LIVE
        start != null && start > now && now >= start.minusSeconds(WIDGET_SOON_SECONDS) -> CourseLiveStatus.SOON
        else -> CourseLiveStatus.UPCOMING
    }
    val minutes = if (status == CourseLiveStatus.SOON && start != null) {
        val remaining = Duration.between(now, start)
        val wholeMinutes = remaining.toMinutes()
        (wholeMinutes + if (remaining == Duration.ofMinutes(wholeMinutes)) 0 else 1).toInt()
    } else {
        null
    }
    val progress = if (status == CourseLiveStatus.LIVE && start != null && end != null) {
        val elapsed = Duration.between(start, now).toMillis()
        val total = Duration.between(start, end).toMillis().coerceAtLeast(1)
        (elapsed * 100L / total).toInt().coerceIn(1, 99)
    } else {
        0
    }
    val accent = course.color.toWidgetAccent()
        ?: WIDGET_ACCENTS[Math.floorMod(course.name.hashCode(), WIDGET_ACCENTS.size)]
    return WidgetCourseItem(
        row = row,
        courseId = id.courseId,
        name = title,
        location = location,
        teacher = course.teacher,
        startTimeText = start?.atZone(zone)?.format(WIDGET_CLOCK_FORMAT).orEmpty(),
        endTimeText = end?.atZone(zone)?.format(WIDGET_CLOCK_FORMAT).orEmpty(),
        accentColorLight = accent,
        accentColorDark = lerp(accent, Color.White, 0.22f),
        status = status,
        minutesUntilStart = minutes,
        progressPercent = progress,
    )
}

/** 解析课程存储的 RGB 或 ARGB 十六进制色，供本地 JVM 投影与宿主共用。 */
private fun String.toWidgetAccent(): Color? {
    val digits = trim().takeIf { it.startsWith('#') }?.drop(1) ?: return null
    val raw = digits.toULongOrNull(16) ?: return null
    return when (digits.length) {
        6 -> Color((0xFF000000uL or raw).toInt())
        8 -> Color(raw.toInt())
        else -> null
    }
}

internal const val WIDGET_SOON_SECONDS = 60L * 60L
private val WIDGET_CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val WIDGET_ACCENTS = listOf(
    Color(0xFF7351BA),
    Color(0xFF2563B4),
    Color(0xFF15805D),
    Color(0xFFB83266),
    Color(0xFF9B6214),
    Color(0xFF4C57BA),
)
