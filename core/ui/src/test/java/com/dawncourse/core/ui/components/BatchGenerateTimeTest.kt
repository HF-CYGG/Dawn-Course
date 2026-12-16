package com.dawncourse.core.ui.components

import com.dawncourse.core.domain.model.SectionTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定快捷节次表单新增校验以及既有作息生成契约。 */
class BatchGenerateTimeTest {
    /** 数字草稿支持空值、越界、溢出和可合法提交的边界。 */
    @Test
    fun integerDraftReturnsOnlyValidValues() {
        assertFalse(DawnIntegerInputState("", 1..24).isValid)
        assertFalse(DawnIntegerInputState("0", 1..24).isValid)
        assertNull(DawnIntegerInputState("25", 1..24).value)
        assertNull(DawnIntegerInputState("2147483648", 0..Int.MAX_VALUE).value)
        assertEquals(24, DawnIntegerInputState("24", 1..24).value)
        assertTrue(DawnIntegerInputState("0", 0..Int.MAX_VALUE).isValid)
    }

    /** 小课表可跳过旧初值节点，手工输入越界值则应阻止生成。 */
    @Test
    fun shortScheduleKeepsInactiveInitialAnchors() {
        assertEquals(5, resolveBatchStartSection("5", initial = 5, maxSections = 3))
        assertEquals(2, resolveBatchStartSection("2", initial = 5, maxSections = 3))
        assertNull(resolveBatchStartSection("4", initial = 5, maxSections = 3))
        assertNull(resolveBatchStartSection("", initial = 5, maxSections = 3))

        val result = generateBatchSectionTimes(
            3, 45, 10, LocalTime.of(8, 0), 5, LocalTime.of(14, 0), 9, LocalTime.of(19, 0),
        )
        assertEquals(
            listOf(SectionTime("08:00", "08:45"), SectionTime("08:55", "09:40"), SectionTime("09:50", "10:35")),
            result,
        )
    }

    /** 下午与晚上节点重叠时沿用下午优先，节点之后仍可跨午夜。 */
    @Test
    fun overlappingAnchorsAndMidnightRetainExistingOutput() {
        val result = generateBatchSectionTimes(
            3, 20, 5, LocalTime.of(8, 0), 2, LocalTime.of(23, 50), 2, LocalTime.of(21, 0),
        )
        assertEquals(
            listOf(SectionTime("08:00", "08:20"), SectionTime("23:50", "00:10"), SectionTime("00:15", "00:35")),
            result,
        )
    }
}
