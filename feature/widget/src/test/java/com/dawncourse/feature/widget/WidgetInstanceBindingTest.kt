package com.dawncourse.feature.widget

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.feature.widget.policy.WidgetContentSource
import java.io.File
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

    @Test
    fun `刷新元数据变化不重投相同内容但绑定和实例变化会重投`() {
        val binding = WidgetBinding(2, WidgetPurpose.NEXT)
        val original = timeline(2, 300)
        val batch = WidgetContentBatch(mapOf(11 to (binding to original)))
        val newTiming = original.copy(timeline = original.timeline.copy(
            nextUpdateMillis = 500L, resolvedAtMillis = 301L,
        ))
        assertTrue(batch.hasSameVisibleContent(WidgetContentBatch(mapOf(11 to (binding to newTiming)))))
        assertFalse(batch.hasSameVisibleContent(WidgetContentBatch(mapOf(11 to (WidgetBinding() to newTiming)))))
        assertFalse(batch.hasSameVisibleContent(WidgetContentBatch(mapOf(22 to (binding to newTiming)))))
    }

    @Test
    fun `手动刷新透过持久请求绕过相同内容去重`() {
        val widgetDir = File("src/main/java/com/dawncourse/feature/widget")
        val action = widgetDir.resolve("DawnWidget.kt").readText().substringAfter("class RefreshWidgetAction")
        val worker = widgetDir.resolve("worker/WidgetUpdateWorker.kt").readText()
        assertTrue(action.contains("forceLauncherUpdate = true"))
        assertTrue(worker.contains("forceLauncherUpdate: Boolean = false"))
        assertTrue(worker.contains("INPUT_FORCE_LAUNCHER_UPDATE to forceLauncherUpdate"))
        assertTrue(worker.contains("skipUnchanged = !inputData.getBoolean(INPUT_FORCE_LAUNCHER_UPDATE, false)"))
        assertTrue(worker.contains("if (!skipUnchanged || previous == null || !candidate.hasSameVisibleContent(previous))"))
    }

    private fun timeline(profileId: Long, boundary: Long) = WidgetTimelineResolution(
        WidgetTimeline(profileId, emptyList(), LocalDate.of(2026, 12, 14), 1, emptyList(), null, false, boundary, 0),
        WidgetContentSource.DATABASE,
    )
}
