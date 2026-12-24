package com.dawncourse.feature.availability

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** 日期列的星期与数字分别格式化，避免被布局拆断。 */
class AvailabilityFormatUiTest {
    @Test fun weekdayAndDayAreSeparateInChineseAndEnglish() {
        val day = LocalDate.of(2026, 12, 17)
        val chinese = AvailabilityFormat(ZoneOffset.UTC, Locale.SIMPLIFIED_CHINESE, "yyyy-MM-dd")
        val english = AvailabilityFormat(ZoneOffset.UTC, Locale.US, "yyyy-MM-dd")
        assertEquals("周四", chinese.weekdayShort(day))
        assertEquals("Thu", english.weekdayShort(day))
        assertEquals("17", chinese.dayNumber(day))
        assertEquals("17", english.dayNumber(day))
    }
}
