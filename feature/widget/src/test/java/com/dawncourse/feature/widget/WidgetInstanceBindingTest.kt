package com.dawncourse.feature.widget

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.work.ExistingWorkPolicy
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.createStartupSnapshot
import com.dawncourse.feature.widget.policy.SerializedWidgetRefreshCoordinator
import com.dawncourse.feature.widget.policy.WidgetContentSource
import com.dawncourse.feature.widget.worker.WidgetRetryWork
import com.dawncourse.feature.widget.worker.refreshWidgetOrEnqueueStartupRetry
import com.dawncourse.feature.widget.worker.requestEachWidgetUpdate
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
    fun `异步读取简称期间快照档案改变后固定和跟随实例都丢弃旧启动批次`() = runBlocking {
        val active = WidgetBinding()
        val fixed = WidgetBinding(1)
        val zone = ZoneId.of("Asia/Shanghai")
        val date = LocalDate.of(2026, 12, 14)
        val now = date.atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
        val semester = Semester(11, 1, "学期", date.atStartOfDay(zone).toInstant().toEpochMilli(), 2)
        val snapshot = createStartupSnapshot(
            activeContext = ActiveTimetableContext(
                TimetableProfile(id = 1, uuid = "profile-1", name = "档案", activeSemesterId = semester.id),
                semester,
            ),
            courses = listOf(
                Course(id = 1, semesterId = semester.id, name = "今日课程", dayOfWeek = 1,
                    startSection = 1, duration = 1, startWeek = 1, endWeek = 2),
                Course(id = 2, semesterId = semester.id, name = "明日课程", dayOfWeek = 2,
                    startSection = 1, duration = 1, startWeek = 1, endWeek = 2),
            ),
            settings = AppSettings(sectionTimes = listOf(SectionTime("08:00", "09:00"))),
            createdAtEpochMillis = now,
            zoneId = zone.id,
        )
        val entered = CompletableDeferred<Unit>()
        val names = CompletableDeferred<Map<Long, String>>()
        val build = async {
            entered.complete(Unit)
            val cachedLesson = WidgetTimelineResolution(
                StartupSnapshotWidgetTimelineMapper().map(snapshot, now, names.await()),
                WidgetContentSource.STARTUP_SNAPSHOT,
            )
            WidgetContentBatch(
                mapOf(11 to (active to cachedLesson), 22 to (fixed to cachedLesson)),
                startupRevision = snapshot.revision,
            )
        }
        entered.await()
        val switchedRevision = StartupSnapshotRevision("selection-changed")
        names.complete(mapOf(1L to "简称"))
        val batch = build.await()
        assertEquals("简称", batch.resolve(11, active, snapshot.revision)?.timeline?.todayItems?.single()?.name)
        assertEquals(2L, batch.resolve(22, fixed, snapshot.revision)?.timeline?.tomorrowItems?.single()?.courseId)
        assertTrue(batch.needsDateRefresh(date.plusDays(1)))
        assertNull(batch.resolve(11, active, snapshot.revision, widgetDate = date.plusDays(1)))
        assertNull(batch.resolve(11, active, switchedRevision))
        assertNull(batch.resolve(22, fixed, switchedRevision))
        assertNull(batch.resolve(11, active))
        assertNull(batch.resolve(22, fixed))
    }

    @Test
    fun `跨日只撤下课程批次并保留恢复态且准备态不会再次请求日期刷新`() {
        val binding = WidgetBinding()
        val live = timeline(1, 300)
        val liveBatch = WidgetContentBatch(mapOf(11 to (binding to live)))
        val date = live.timeline.today
        val nextDate = date.plusDays(1)
        val recovering = statusBatch(R.string.widget_empty_recovery, WidgetContentSource.RECOVERY_SAFE_UI)
        val preparing = statusBatch(R.string.widget_empty_preparing, WidgetContentSource.STARTING_RETRY)

        assertFalse(liveBatch.needsDateRefresh(date))
        assertEquals(live, liveBatch.resolve(11, binding, widgetDate = date))
        assertTrue(liveBatch.needsDateRefresh(nextDate))
        assertNull(liveBatch.resolve(11, binding, widgetDate = nextDate))
        assertFalse(preparing.needsDateRefresh(nextDate))
        assertFalse(recovering.needsDateRefresh(nextDate))
        assertEquals(recovering.fallback, recovering.resolve(11, binding, widgetDate = nextDate))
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
    fun `系统请求重新出图时仍重投相同实例和内容`() {
        val binding = WidgetBinding(2, WidgetPurpose.NEXT)
        val data = timeline(2, 300)
        val previous = WidgetContentBatch(mapOf(11 to (binding to data)))
        val sameContent = data.copy(timeline = data.timeline.copy(resolvedAtMillis = 301L))
        val replay = WidgetContentBatch(mapOf(11 to (binding to sameContent)))

        assertFalse(replay.shouldUpdateLauncher(previous, skipUnchanged = true))
        assertTrue(replay.shouldUpdateLauncher(previous, skipUnchanged = false))
        assertEquals(sameContent, replay.resolve(11, binding))
    }

    @Test
    fun `宿主重投在读库前提交准备态并在就绪后向同一个实例提交课程`() = runBlocking {
        val coordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch>()
        val request = coordinator.registerRequest()
        val binding = WidgetBinding(2, WidgetPurpose.NEXT)
        val preparing = statusBatch(R.string.widget_empty_preparing, WidgetContentSource.STARTING_RETRY)
        val live = WidgetContentBatch(mapOf(11 to (binding to timeline(2, 300))))
        val requested = mutableListOf<WidgetTimelineResolution?>()

        val result = deliverWidgetTimeline(
            replayCandidate = preparing,
            forceUpdate = true,
            publish = { coordinator.publish(request, it) },
            requestUpdate = { batch, force ->
                assertTrue(force)
                assertEquals(batch, coordinator.state.value)
                requested += batch.resolve(11, binding)
                true
            },
        ) {
            assertEquals(listOf(preparing.fallback), requested)
            live
        }

        assertEquals(WidgetTimelineDelivery(live, true), result)
        assertEquals(listOf(preparing.fallback, live.resolve(11, binding)), requested)
    }

    @Test
    fun `宿主首次投递失败保留旧期限并在重投成功后提交新期限`() = runBlocking {
        val binding = WidgetBinding()
        val oldBoundary = 200L
        val nextBoundary = 300L
        val live = WidgetContentBatch(mapOf(11 to (binding to timeline(1, nextBoundary))))
        for (initial in listOf(oldBoundary, null)) {
            var boundary = initial
            val committed = mutableListOf<Long?>()
            var requests = 0
            val coordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch>()
            suspend fun request(): WidgetTimelineDelivery? {
                val generation = coordinator.registerRequest()
                return deliverWidgetTimeline(
                    replayCandidate = null,
                    forceUpdate = false,
                    publish = { coordinator.publish(generation, it) },
                    requestUpdate = { _, _ ->
                        requestEachWidgetUpdate(
                            targets = listOf(11),
                            update = { if (++requests == 1) error("首次 Glance 投递失败") },
                            onFailure = {},
                        )
                    },
                    commitBoundary = {
                        committed += it
                        boundary = it
                    },
                ) { live }
            }

            val retry: suspend () -> WidgetTimelineDelivery? = if (initial != null) {
                // 共享持久任务会重新读取仍到期的旧 claim。
                assertEquals(WidgetTimelineDelivery(live, false), request())
                ::request
            } else {
                var pending: (suspend () -> WidgetTimelineDelivery?)? = null
                refreshWidgetOrEnqueueStartupRetry(
                    refresh = { request()?.delivered == true },
                    enqueueStartupRetry = {
                        WidgetRetryWork.STARTUP.enqueue { _, policy ->
                            assertEquals(ExistingWorkPolicy.KEEP, policy)
                            pending = ::request
                        }
                    },
                )
                checkNotNull(pending)
            }
            assertEquals(1, requests)
            assertTrue(committed.isEmpty())
            assertEquals(initial, boundary)

            assertEquals(WidgetTimelineDelivery(live, true), retry())
            assertEquals(2, requests)
            assertEquals(listOf(nextBoundary), committed)
            assertEquals(nextBoundary, boundary)
        }
    }

    @Test
    fun `跟随活动课表由 P1 切到 P2 后热强刷仅向原实例请求已复核的 P2`() = runBlocking {
        val coordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch>()
        val binding = WidgetBinding()
        val p1 = WidgetContentBatch(mapOf(11 to (binding to timeline(1, 200))))
        val p2 = WidgetContentBatch(mapOf(11 to (binding to timeline(2, 300))))
        coordinator.registerAndPublish(p1)
        val request = coordinator.registerRequest()
        val requestedProfiles = mutableListOf<Long?>()

        val result = deliverWidgetTimeline(
            replayCandidate = coordinator.state.value,
            forceUpdate = true,
            publish = { coordinator.publish(request, it) },
            requestUpdate = { batch, force ->
                assertTrue(force)
                requestedProfiles += batch.resolve(11, binding)?.timeline?.profileId
                true
            },
        ) {
            assertTrue(requestedProfiles.isEmpty())
            assertEquals(1L, coordinator.state.value?.resolve(11, binding)?.timeline?.profileId)
            p2
        }

        assertEquals(WidgetTimelineDelivery(p2, true), result)
        assertEquals(listOf(2L), requestedProfiles)
        assertEquals(2L, coordinator.state.value?.resolve(11, binding)?.timeline?.profileId)
    }

    @Test
    fun `普通重试已在读旧代际时恢复投递失败仍独立入队并覆盖原实例`() = runBlocking {
        val coordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch>()
        val binding = WidgetBinding()
        val instanceId = 11
        val trusted = WidgetContentBatch(mapOf(instanceId to (binding to timeline(1, 200))))
        coordinator.registerAndPublish(trusted)
        val recovery = statusBatch(R.string.widget_empty_recovery, WidgetContentSource.RECOVERY_SAFE_UI)
        val registered = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val pending = mutableMapOf<String, suspend () -> WidgetTimelineDelivery?>()
        var hostContent = trusted.resolve(instanceId, binding)
        val requestUpdate: suspend (WidgetContentBatch, Boolean) -> Boolean = { batch, _ ->
            hostContent = batch.resolve(instanceId, binding)
            true
        }
        fun enqueue(retry: WidgetRetryWork, execute: suspend () -> WidgetTimelineDelivery?) =
            retry.enqueue { name, policy ->
                assertEquals(ExistingWorkPolicy.KEEP, policy)
                pending.getOrPut(name) { execute }
            }

        val startup = enqueue(WidgetRetryWork.STARTUP) {
            val request = coordinator.registerRequest()
            deliverWidgetTimeline(trusted, true, { coordinator.publish(request, it) }, requestUpdate) {
                registered.complete(Unit)
                releaseOldRead.await()
                trusted
            }
        }
        val running = async { startup() }
        registered.await()

        coordinator.registerAndPublish(recovery)
        val firstDelivery = requestEachWidgetUpdate(
            targets = listOf(instanceId),
            update = { throw IllegalStateException("短暂无法启动 Glance session") },
            onFailure = {},
        )
        if (!firstDelivery) {
            enqueue(WidgetRetryWork.RECOVERY) {
                val request = coordinator.registerRequest()
                deliverWidgetTimeline(recovery, true, { coordinator.publish(request, it) }, requestUpdate) {
                    recovery
                }
            }
        }

        assertFalse(firstDelivery)
        assertEquals(2, pending.size)
        releaseOldRead.complete(Unit)
        assertNull(running.await())
        assertEquals(trusted.resolve(instanceId, binding), hostContent)

        val delivered = pending.getValue(WidgetRetryWork.RECOVERY.uniqueName).invoke()
        assertEquals(WidgetTimelineDelivery(recovery, true), delivered)
        assertEquals(recovery.fallback, hostContent)
        assertEquals(recovery.fallback, coordinator.state.value?.resolve(11, binding))
    }

    @Test
    fun `恢复首帧投递失败时维持安全态并报告需要重试`() = runBlocking {
        val coordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch>()
        val recovery = statusBatch(R.string.widget_empty_recovery, WidgetContentSource.RECOVERY_SAFE_UI)
        val request = coordinator.registerAndPublish(recovery)
        val requested = mutableListOf<WidgetContentBatch>()

        val result = deliverWidgetTimeline(
            replayCandidate = recovery,
            forceUpdate = true,
            publish = { coordinator.publish(request, it) },
            requestUpdate = { batch, _ ->
                requested += batch
                false
            },
            resolve = { recovery },
        )

        assertEquals(WidgetTimelineDelivery(recovery, false), result)
        assertEquals(listOf(recovery), requested)
        assertEquals(recovery, coordinator.state.value)
    }

    @Test
    fun `宿主广播和手动刷新持久入队且复用平台绑定的 Glance ID`() {
        val widgetDir = File("src/main/java/com/dawncourse/feature/widget")
        val action = widgetDir.resolve("DawnWidget.kt").readText().substringAfter("class RefreshWidgetAction")
        val receiver = widgetDir.resolve("DawnWidgetReceiver.kt").readText()
        val worker = widgetDir.resolve("worker/WidgetUpdateWorker.kt").readText()
        val launcher = widgetDir.resolve("WidgetLauncher.kt").readText()
        assertTrue(action.contains("WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait"))
        assertTrue(receiver.contains("WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait"))
        assertTrue(worker.contains("WidgetRestorePlan.REFRESH -> enqueueImmediateWidgetUpdateAndAwait"))
        assertTrue(worker.contains("awaitWorkManagerOperation(submitImmediateWidgetUpdate(context))"))
        assertTrue(worker.contains("INPUT_FORCE_LAUNCHER_UPDATE to true"))
        assertTrue(worker.contains("skipUnchanged = !inputData.getBoolean(INPUT_FORCE_LAUNCHER_UPDATE, false)"))
        assertTrue(launcher.contains("platform.getAppWidgetIds(component)"))
        assertTrue(launcher.contains("glance.getGlanceIdBy(id)"))
        assertTrue(worker.contains("WidgetLauncher.getBoundGlanceIds(context)"))
        assertTrue(worker.contains("widget.update(context, glanceId)"))
        assertFalse(worker.contains(".updateAll("))
    }

    private fun timeline(profileId: Long, boundary: Long) = WidgetTimelineResolution(
        WidgetTimeline(profileId, emptyList(), LocalDate.of(2026, 12, 14), 1, emptyList(), null, false, boundary, 0),
        WidgetContentSource.DATABASE,
    )

    /** 准备和恢复使用明确文案，方便验证同一 ID 的实际可读状态。 */
    private fun statusBatch(message: Int, source: WidgetContentSource): WidgetContentBatch {
        val timeline = timeline(0, 0).timeline.copy(
            profileId = null, emptyMessage = WidgetEmptyMessage.Label(message), nextUpdateMillis = null,
        )
        return WidgetContentBatch(fallback = WidgetTimelineResolution(timeline, source))
    }
}
