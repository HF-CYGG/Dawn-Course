package com.dawncourse.feature.availability

import com.dawncourse.core.domain.availability.AvailabilityInterval
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

/** 按界面语言和课表时区格式化网格及推荐时间。 */
internal class AvailabilityFormat(
    private val zone: ZoneId,
    locale: Locale,
    datePattern: String,
) {
    val zoneId: ZoneId get() = zone
    private val weekday = DateTimeFormatter.ofPattern("EEE", locale)
    private val day = DateTimeFormatter.ofPattern("d", locale)
    private val date = DateTimeFormatter.ofPattern(datePattern, locale)
    private val minuteTime = DateTimeFormatter.ofPattern("HH:mm", locale)
    private val preciseTime = DateTimeFormatterBuilder()
        .appendPattern("HH:mm:ss")
        .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
        .toFormatter(locale)
    private val axis = DateTimeFormatter.ofPattern("HH", locale)

    fun weekdayShort(value: LocalDate): String = weekday.format(value)

    fun dayNumber(value: LocalDate): String = day.format(value)

    fun hour(value: Int): String = axis.format(LocalTime.of(value, 0))

    /** 任一端含秒或小数秒时，两端均显示秒；回拨的重复时间由偏移区分。 */
    fun span(interval: AvailabilityInterval, includeDate: Boolean = false, showOffsets: Boolean = false): String {
        val start = interval.start.atZone(zone)
        val end = interval.end.atZone(zone)
        val time = if (start.second != 0 || start.nano != 0 || end.second != 0 || end.nano != 0) {
            preciseTime
        } else {
            minuteTime
        }
        val offsets = showOffsets || start.offset != end.offset ||
            zone.rules.getValidOffsets(start.toLocalDateTime()).size > 1 ||
            zone.rules.getValidOffsets(end.toLocalDateTime()).size > 1
        val differentDates = start.toLocalDate() != end.toLocalDate()
        return buildString {
            if (includeDate || differentDates) append(date.format(start)).append(" · ")
            append(time.format(start))
            if (offsets) append(' ').append(start.offset)
            append("–")
            if (differentDates) append(date.format(end)).append(" · ")
            append(time.format(end))
            if (offsets) append(' ').append(end.offset)
        }
    }
}
