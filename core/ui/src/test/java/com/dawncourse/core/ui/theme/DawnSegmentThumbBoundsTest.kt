package com.dawncourse.core.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/** 保护快速反向、弹簧越界和 RTL 共享的绘制几何。 */
class DawnSegmentThumbBoundsTest {
    @Test
    fun `两边交叉时保持同一滑块宽度与压缩上限`() {
        val forward = dawnSegmentThumbBounds(1.2f, 1.8f, count = 4, rtl = false)
        val reversed = dawnSegmentThumbBounds(1.8f, 1.2f, count = 4, rtl = false)

        assertEquals(forward, reversed)
        assertEquals(1.2f, reversed.start, 0.001f)
        assertEquals(2.8f, reversed.end, 0.001f)
        assertEquals(0.9f, reversed.heightScale, 0.001f)
    }

    @Test
    fun `弹簧超出首尾时滑块仍在轨道内并恢复一个段宽`() {
        val start = dawnSegmentThumbBounds(-0.3f, -0.1f, count = 3, rtl = false)
        val end = dawnSegmentThumbBounds(2.2f, 2.1f, count = 3, rtl = false)

        assertEquals(DawnSegmentThumbBounds(0f, 1f, 1f), start)
        assertEquals(DawnSegmentThumbBounds(2f, 3f, 1f), end)
    }

    @Test
    fun `RTL 镜像两边并保持展开尺寸`() {
        val ltr = dawnSegmentThumbBounds(0.4f, 0.6f, count = 3, rtl = false)
        val rtl = dawnSegmentThumbBounds(0.4f, 0.6f, count = 3, rtl = true)

        assertEquals(3f - ltr.end, rtl.start, 0.001f)
        assertEquals(3f - ltr.start, rtl.end, 0.001f)
        assertEquals(0.95f, rtl.heightScale, 0.001f)
    }
}
