package com.dawncourse.feature.timetable.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 异常提交保持可补投，平台成功后才确认去重。 */
class ReminderSubmissionTest {
    @Test
    fun `提交失败后同一课次仍能补投且只确认一次`() {
        var confirmations = 0
        val confirm = { confirmations += 1 }
        assertFalse(settleReminderDelivery(false, { TestReminderResult.FAILED }, confirm))
        assertEquals(0, confirmations)
        assertTrue(settleReminderDelivery(false, { TestReminderResult.SUBMITTED }, confirm))
        assertTrue(settleReminderDelivery(true, { error("重复提醒触达平台") }, confirm))
        assertEquals(1, confirmations)
    }

    @Test
    fun `权限或通道关闭时收敛并保留未提交状态`() {
        val confirm = { error("平台未接收提醒") }
        assertTrue(settleReminderDelivery(false, { TestReminderResult.PERMISSION_DENIED }, confirm))
        assertTrue(settleReminderDelivery(false, { TestReminderResult.CHANNEL_DISABLED }, confirm))
    }
}
