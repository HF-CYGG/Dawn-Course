package com.dawncourse.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EduCourseCloseContractTest {
    @Test
    fun reentryFinishesAnAcceptedCloseEvenWithoutHiddenDelivery() {
        assertFalse(isEduCourseCloseReady(delivered = false, closing = true, reentered = false))
        assertTrue(isEduCourseCloseReady(delivered = false, closing = true, reentered = true))
        assertFalse(isEduCourseCloseReady(delivered = false, closing = false, reentered = true))
        assertTrue(isEduCourseCloseReady(delivered = true, closing = false, reentered = false))
    }
}
