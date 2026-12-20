package com.dawncourse.core.ui.components

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DawnModalDismissGestureTest {
    @Test
    fun releaseRequiresNetDownwardDisplacementStrictlyPastThreshold() {
        // 用 2 倍密度对应的像素距离固定边界，回拖后只按松手点算位移。
        val threshold = 192f
        assertFalse(isDawnModalDownwardPull(Offset(0f, threshold), threshold))
        assertTrue(isDawnModalDownwardPull(Offset(15f, threshold + 1f), threshold))
        assertFalse(isDawnModalDownwardPull(Offset(15f, threshold - 1f), threshold))
    }

    @Test
    fun upwardAndHorizontalGesturesNeverQualify() {
        val threshold = 96f
        assertFalse(isDawnModalDownwardPull(Offset(0f, -120f), threshold))
        assertFalse(isDawnModalDownwardPull(Offset(-140f, 100f), threshold))
        assertFalse(isDawnModalDownwardPull(Offset(120f, 120f), threshold))
        assertTrue(isDawnModalDownwardPull(Offset(-100f, 120f), threshold))
    }
}
