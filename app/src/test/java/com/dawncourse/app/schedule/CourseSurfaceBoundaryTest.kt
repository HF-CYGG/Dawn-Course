package com.dawncourse.app.schedule

import com.dawncourse.core.domain.repository.CourseSurface
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 覆盖各用途的共享期限，以及 Alarm 的直接首投与持久补投接线。 */
class CourseSurfaceBoundaryTest {
    @Test
    fun `最早期限唤醒且同一批交付所有到期用途`() {
        val deadlines = mapOf(CourseSurface.STATUS_NOTIFICATION to 400L, CourseSurface.WIDGET to 300L)
        assertEquals(CourseSurfaceWakePlan(300L, emptySet()), readSurfaceWakePlan(deadlines, 299L))
        assertEquals(CourseSurfaceWakePlan(300L, setOf(CourseSurface.WIDGET)), readSurfaceWakePlan(deadlines, 300L))
        assertEquals(CourseSurfaceWakePlan(300L, CourseSurface.entries.toSet()), readSurfaceWakePlan(deadlines, 500L))
    }

    @Test
    fun `关停一个用途不改变另一个用途的截止时间`() {
        val widgetOnly = mapOf(CourseSurface.WIDGET to 300L)
        assertEquals(CourseSurfaceWakePlan(300L, setOf(CourseSurface.WIDGET)), readSurfaceWakePlan(widgetOnly, 300L))
        assertEquals(CourseSurfaceWakePlan(null, emptySet()), readSurfaceWakePlan(emptyMap(), 300L))
    }

    @Test
    fun `首次提交失败后同值重试重新落盘且进程重建仍可交付`() = runBlocking {
        val disk = BoundaryDisk().apply { failNextCommit = true }
        val state = disk.open()
        val surface = CourseSurface.STATUS_NOTIFICATION
        val armTargets = mutableListOf<Long?>()

        assertTrue(runCatching { state.setAndArm(surface, 300L) { armTargets.add(it) } }.isFailure)
        assertEquals(300L, disk.cached.getValue(surface).atMillis)
        assertTrue(state.claims.isEmpty())
        assertTrue(disk.open().claims.isEmpty())
        assertTrue(armTargets.isEmpty())

        state.setAndArm(surface, 300L) { armTargets.add(it) }

        assertEquals(2, disk.commits)
        assertEquals(listOf(300L), armTargets)
        val restoredDeadlines = disk.open().claims.mapValues { it.value.atMillis }
        assertEquals(setOf(surface), readSurfaceWakePlan(restoredDeadlines, 300L).due)
    }

    @Test
    fun `期限提交成功但首次平台安排失败时同值重试仍安排且保持代际`() = runBlocking {
        val disk = BoundaryDisk()
        val state = disk.open()
        val surface = CourseSurface.WIDGET
        val armTargets = mutableListOf<Long?>()

        assertTrue(runCatching {
            state.setAndArm(surface, 400L) {
                armTargets.add(it)
                error("平台尚未确认")
            }
        }.isFailure)
        val committed = disk.open().claims.getValue(surface)

        state.setAndArm(surface, 400L) { armTargets.add(it) }

        assertEquals(1, disk.commits)
        assertEquals(committed, state.claims.getValue(surface))
        assertEquals(listOf(400L, 400L), armTargets)
    }

    @Test
    fun `取消落盘失败后另一个用途的提交保留原期限且同值取消可重试`() = runBlocking {
        val surface = CourseSurface.STATUS_NOTIFICATION
        val disk = BoundaryDisk(mapOf(surface to SurfaceBoundaryClaim(300L, "original")))
        val state = disk.open()
        disk.failNextCommit = true

        assertTrue(runCatching { state.setAndArm(surface, null) {} }.isFailure)
        assertTrue(disk.cached.isEmpty())
        state.setAndArm(CourseSurface.WIDGET, 400L) { assertEquals(300L, it) }
        assertEquals(disk.open().claims, state.claims)
        assertEquals(300L, state.claims.getValue(surface).atMillis)

        disk.failNextCommit = true
        assertTrue(runCatching { state.setAndArm(surface, null) {} }.isFailure)
        state.setAndArm(surface, null) { assertEquals(400L, it) }

        assertEquals(setOf(CourseSurface.WIDGET), disk.open().claims.keys)
    }

    @Test
    fun `Alarm 在 goAsync 内首投并在剩余预算内确认补投`() {
        val source = File("src/main/java/com/dawncourse/app/schedule/CourseSurfaceBoundaryDispatch.kt").readText()
        val receiver = source.substringAfter("class CourseSurfaceBoundaryReceiver").substringBefore("@EntryPoint")
        val firstDelivery = receiver.indexOf(".courseSurfaceDelivery().deliver()")
        val fallback = receiver.indexOf("CourseSurfaceBoundaryDispatch.enqueueDelivery")
        assertTrue(firstDelivery in 0 until fallback)
        assertTrue(fallback < receiver.indexOf("finish = result::finish"))
        assertTrue(receiver.contains("remainingBudget(startedAt, DIRECT_CUTOFF_MILLIS)"))
        assertTrue(receiver.contains("remainingBudget(startedAt, RECEIVER_CUTOFF_MILLIS)"))
        assertTrue(source.contains("if (delivery.deliver()) Result.success() else Result.retry()"))
    }

    /** 模拟 Android 已更新进程缓存，但同步写入没有获得落盘确认。 */
    private class BoundaryDisk(initial: Map<CourseSurface, SurfaceBoundaryClaim> = emptyMap()) {
        private var durable = initial
        var cached = initial
            private set
        var commits = 0
            private set
        var failNextCommit = false

        fun open() = CourseSurfaceBoundaryState(durable) { claims ->
            commits += 1
            cached = claims
            if (failNextCommit) {
                failNextCommit = false
                false
            } else {
                durable = claims
                true
            }
        }
    }
}
