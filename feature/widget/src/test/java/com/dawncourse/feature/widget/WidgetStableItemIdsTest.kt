package com.dawncourse.feature.widget

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 大卡列表的 ID 不得进入 Glance 保留区或在碰撞时重复。 */
class WidgetStableItemIdsTest {
    @Test
    fun `负数哈希和上界碰撞均留在有效区间`() {
        val ids = widgetStableItemIds(listOf("a", "b", "c")) { -1L }
        assertEquals(listOf(Long.MAX_VALUE, 0L, 1L), ids)
        assertTrue(ids.all { it >= 0L })
    }

    @Test
    fun `不同原日期实际日期和变体保留独立且可重复的身份`() {
        val first = LocalDate.of(2026, 1, 1)
        val second = first.plusDays(1)
        val identities = listOf(
            widgetOccurrenceIdentity(1, first, second, "a"),
            widgetOccurrenceIdentity(1, second, second, "a"),
            widgetOccurrenceIdentity(1, first, second.plusDays(1), "a"),
            widgetOccurrenceIdentity(1, first, second, "b"),
        )
        val ids = widgetStableItemIds(identities)
        assertEquals(identities.size, ids.toSet().size)
        assertEquals(ids, widgetStableItemIds(identities))
        assertEquals(ids.reversed(), widgetStableItemIds(identities.reversed()))
    }
}
