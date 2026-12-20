package com.dawncourse.feature.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证响应式保底、标准卡配额和会随时间失效的展示状态。 */
class WidgetSchemeCLayoutTest {
    @Test
    fun `最小面积候选是合法最小尺寸且四种布局均可被选中`() {
        val fallback = SchemeCWidgetSizes.minByOrNull { it.width.value * it.height.value }
        assertEquals(DpSize(110.dp, 50.dp), fallback)
        val candidatesByLayout = SchemeCWidgetSizes.groupBy(::schemeCLayoutFor)
        assertEquals(SchemeCLayout.entries.toSet(), candidatesByLayout.keys)
        assertTrue(DpSize(190.dp, 50.dp) in candidatesByLayout.getValue(SchemeCLayout.BAR))
        assertEquals(SchemeCLayout.STANDARD, schemeCLayoutFor(DpSize(200.dp, 110.dp)))
        assertEquals(SchemeCLayout.BAR, schemeCLayoutFor(DpSize(110.dp, 50.dp)))
    }

    @Test
    fun `短卡只放首课并随高度增加最多两条后续课`() {
        val short = schemeCStandardRows(110.dp, remainingCount = 6, fontScale = 1.5f)
        val regular = schemeCStandardRows(168.dp, remainingCount = 6, fontScale = 1f)
        val tall = schemeCStandardRows(218.dp, remainingCount = 6, fontScale = 1f)
        assertEquals(0, short.followUpCount)
        assertFalse(short.footerFits)
        assertEquals(1, regular.followUpCount)
        assertEquals(2, tall.followUpCount)
        assertTrue(tall.footerFits)
        assertFalse(schemeCStandardRows(218.dp, remainingCount = 6, fontScale = 1.5f).footerFits)
        assertEquals(1, schemeCStandardRows(218.dp, remainingCount = 1, fontScale = 1f).followUpCount)
    }

    @Test
    fun `固定开课时间仅在真实开课前一小时内带即将开始样式`() {
        val start = Instant.parse("2026-12-18T09:30:00Z")
        assertFalse(isWidgetStartSoon(start, start.minusSeconds(3_601)))
        assertTrue(isWidgetStartSoon(start, start.minusSeconds(3_600)))
        assertTrue(isWidgetStartSoon(start, start.minusMillis(1)))
        assertFalse(isWidgetStartSoon(start, start))
        assertFalse(isWidgetStartSoon(start, start.plusSeconds(1)))
        assertFalse(isWidgetStartSoon(null, start))
    }

    @Test
    fun `今日明确选择当天保留而旧日期的选择不会重放`() {
        val date = LocalDate.of(2026, 12, 18)
        val key = stringPreferencesKey("widget_selected_day")
        val today = preferencesOf(key to "2026-12-18:today")
        val tomorrow = preferencesOf(key to "2026-12-18:tomorrow")
        assertEquals(WidgetSelectedDay.TODAY, widgetSelectedDay(today, date))
        assertEquals(WidgetSelectedDay.TOMORROW, widgetSelectedDay(tomorrow, date))
        assertNull(widgetSelectedDay(tomorrow, date.plusDays(1)))
    }
}
