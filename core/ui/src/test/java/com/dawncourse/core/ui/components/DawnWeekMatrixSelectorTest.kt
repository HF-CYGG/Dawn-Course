package com.dawncourse.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证共享周次矩阵的快捷项选择和完整提交值。 */
class DawnWeekMatrixSelectorTest {
    @Test
    fun `全选时点单周只提交单周 点双周只提交双周`() {
        val editable = setOf(1, 2, 3, 4)
        val odd = setOf(1, 3)
        val even = setOf(2, 4)

        for (target in listOf(odd, even)) {
            val filter = resolveWeekFilter(editable, editable, target)
            assertTrue(filter.isEnabled)
            assertFalse(filter.isSelected)
            assertEquals(target, filter.selectionOnClick)
        }
    }

    @Test
    fun `切换奇偶周和清空时保留所有不可编辑的选择`() {
        val editable = setOf(1, 2, 3, 4)
        val locked = setOf(5, 25)
        val odd = setOf(1, 3)
        val even = setOf(2, 4)
        val switchToEven = resolveWeekFilter(editable, locked + odd, even)

        assertTrue(switchToEven.isEnabled)
        assertEquals(locked + even, switchToEven.selectionOnClick)
        val clearEven = resolveWeekFilter(editable, switchToEven.selectionOnClick, even)
        assertTrue(clearEven.isEnabled)
        assertTrue(clearEven.isSelected)
        assertEquals(locked, clearEven.selectionOnClick)

        val selectAll = resolveWeekFilter(editable, locked + odd, editable, isAllFilter = true)
        assertEquals(locked + editable, selectAll.selectionOnClick)
        val clearAll = resolveWeekFilter(editable, selectAll.selectionOnClick, editable, isAllFilter = true)
        assertTrue(clearAll.isSelected)
        assertEquals(locked, clearAll.selectionOnClick)
    }

    @Test
    fun `只有一个奇偶组时禁用重复项 全选仍可往返并保留锁定周次`() {
        val locked = setOf(7, 8)

        for (editable in listOf(setOf(1, 3), setOf(2, 4))) {
            val fullSelection = locked + editable
            for (selection in listOf(fullSelection, locked)) {
                val duplicate = resolveWeekFilter(editable, selection, editable)
                assertFalse(duplicate.isEnabled)
                assertFalse(duplicate.isSelected)
                assertEquals(selection, duplicate.selectionOnClick)
            }
            val clearAll = resolveWeekFilter(editable, fullSelection, editable, isAllFilter = true)
            assertTrue(clearAll.isEnabled)
            assertTrue(clearAll.isSelected)
            assertEquals(locked, clearAll.selectionOnClick)

            val selectAll = resolveWeekFilter(editable, clearAll.selectionOnClick, editable, isAllFilter = true)
            assertTrue(selectAll.isEnabled)
            assertFalse(selectAll.isSelected)
            assertEquals(fullSelection, selectAll.selectionOnClick)
        }
    }

    @Test
    fun `空奇偶组及空可编辑集合不可点选`() {
        val selection = setOf(1, 7)
        val emptyParity = resolveWeekFilter(setOf(1, 3), selection, emptySet())
        val emptyAll = resolveWeekFilter(emptySet(), selection, emptySet(), isAllFilter = true)

        for (filter in listOf(emptyParity, emptyAll)) {
            assertFalse(filter.isEnabled)
            assertFalse(filter.isSelected)
            assertEquals(selection, filter.selectionOnClick)
        }
    }
}
