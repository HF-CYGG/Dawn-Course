package com.dawncourse.feature.widget

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.feature.widget.policy.WidgetContentSource
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证升级默认值、实例别名与跨课表快照边界。 */
class WidgetInstanceBindingTest {
    @Test
    fun `没有实例状态时升级为跟随活动课表且固定实例独立保存`() {
        assertEquals(WidgetBinding(), WidgetBinding.readFrom(emptyPreferences()))
        val custom = WidgetBinding(2, WidgetPurpose.WEEK)
        val preferences = mutablePreferencesOf()
        custom.writeTo(preferences)
        assertEquals(custom, WidgetBinding.readFrom(preferences))
        assertTrue(custom.acceptsSnapshot(2))
        assertFalse(custom.acceptsSnapshot(3))
    }

    @Test
    fun `改变绑定后不显示旧课表且刷新边界取所有实例中最早值`() {
        val active = WidgetBinding()
        val fixed = WidgetBinding(2, WidgetPurpose.NEXT)
        val activeData = timeline(1, 800)
        val fixedData = timeline(2, 300)
        val batch = WidgetContentBatch(mapOf(11 to (active to activeData), 22 to (fixed to fixedData)))
        assertEquals(activeData, batch.resolve(11, active))
        assertEquals(fixedData, batch.resolve(22, fixed))
        assertNull(batch.resolve(22, active))
        assertNull(batch.resolve(33, fixed))
        assertEquals(300L, batch.nextUpdateMillis)
    }

    @Test
    fun `日期规则失效后固定和跟随实例都丢弃旧启动批次`() {
        val active = WidgetBinding()
        val fixed = WidgetBinding(1)
        val cachedLesson = timeline(1, 800).copy(source = WidgetContentSource.STARTUP_SNAPSHOT)
        val revision = StartupSnapshotRevision("before-cancellation")
        val batch = WidgetContentBatch(
            mapOf(11 to (active to cachedLesson), 22 to (fixed to cachedLesson)),
            startupRevision = revision,
        )
        assertEquals(cachedLesson, batch.resolve(11, active, revision))
        assertEquals(cachedLesson, batch.resolve(22, fixed, revision))
        assertNull(batch.resolve(11, active))
        assertNull(batch.resolve(22, fixed))
    }

    private fun timeline(profileId: Long, boundary: Long) = WidgetTimelineResolution(
        WidgetTimeline(profileId, emptyList(), LocalDate.of(2026, 12, 14), 1, emptyList(), null, false, boundary, 0),
        WidgetContentSource.DATABASE,
    )
}
