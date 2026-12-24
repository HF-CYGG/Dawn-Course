package com.dawncourse.feature.import_module

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportBrowserDockScrollTest {
    @Test
    fun scrollRequiresConsecutiveTravelAndUsesSeparateThresholds() {
        val tracker = ImportBrowserDockScroll()
        assertFalse(tracker.update(40, compact = false, collapsePx = 48f, expandPx = 24f))
        assertFalse(tracker.update(-5, compact = false, collapsePx = 48f, expandPx = 24f))
        assertFalse(tracker.update(8, compact = false, collapsePx = 48f, expandPx = 24f))
        assertTrue(tracker.update(40, compact = false, collapsePx = 48f, expandPx = 24f))
        assertTrue(tracker.update(-23, compact = true, collapsePx = 48f, expandPx = 24f))
        assertFalse(tracker.update(-1, compact = true, collapsePx = 48f, expandPx = 24f))
    }

    @Test
    fun navigationDropsTheOldDocumentScrollDistance() {
        val tracker = ImportBrowserDockScroll()
        assertFalse(tracker.update(47, compact = false, collapsePx = 48f, expandPx = 24f))
        tracker.reset()
        assertFalse(tracker.update(1, compact = false, collapsePx = 48f, expandPx = 24f))
    }
}
