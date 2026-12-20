package com.dawncourse.app.schedule

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.ScheduleOutboxRepository
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.feature.alarm.SmartAlarmController
import com.dawncourse.feature.timetable.notification.ReminderScheduler
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 仅负责投递带参数的工作。课程修订及每个消费者的确认由 Room 保存。 */
internal object ScheduleEffectsWork {
    const val INPUT_PROFILE = "scope_profile"
    const val INPUT_SEMESTER = "scope_semester"
    private const val IMMEDIATE = "dawn-committed-schedule-effects"
    private const val PERIODIC = "dawn-committed-schedule-effects-recovery"

    suspend fun signal(context: Context, scope: ScheduleScope? = null, all: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<CommittedScheduleWorker>()
            .setInputData(workDataOf(INPUT_PROFILE to scope?.profileUuid, INPUT_SEMESTER to scope?.semesterId))
            .build()
        val manager = WorkManager.getInstance(context)
        if (all) {
            // 先由 WorkManager 持久确认失效，再开始消费。消费分页重试时不会推进已确认的修订。
            val invalidate = OneTimeWorkRequestBuilder<InvalidateScheduleEffectsWorker>().build()
            manager.beginUniqueWork(IMMEDIATE, ExistingWorkPolicy.APPEND_OR_REPLACE, invalidate)
                .then(request).enqueue().await()
        } else {
            manager.enqueueUniqueWork(
                IMMEDIATE, if (scope != null) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request,
            ).await()
        }
    }

    suspend fun installRecovery(context: Context) {
        val periodic = PeriodicWorkRequestBuilder<CommittedScheduleWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic).await()
    }
}

@HiltWorker
class InvalidateScheduleEffectsWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val readiness: OperationalDataGate,
    private val outbox: Lazy<ScheduleOutboxRepository>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            if (readiness.awaitReadiness(8_000) != OperationalDataReadiness.READY) return Result.retry()
            outbox.get().requestReconciliation().getOrThrow()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("DawnScheduleEffects", "失效请求待重试 type=${failure.javaClass.simpleName}")
            Result.retry()
        }
    }
}

/** 当前已打开的本地忙闲工作台需要重新读取；未打开的工作台打开时始终读取最新快照。 */
internal object AvailabilityScheduleChanges {
    private val changes = MutableSharedFlow<ScheduleScope>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val invalidations = changes.asSharedFlow()
    suspend fun invalidate(scope: ScheduleScope) = changes.emit(scope)
}

/** 在启动与恢复门禁之后消费已提交修订。独立确认使失败的用途不阻断其他用途。 */
@HiltWorker
class CommittedScheduleWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted config: WorkerParameters,
    private val readiness: OperationalDataGate,
    private val outbox: Lazy<ScheduleOutboxRepository>,
    private val snapshots: Lazy<ScheduleSnapshotRepository>,
    private val settings: Lazy<SettingsRepository>,
    private val profiles: Lazy<TimetableProfileRepository>,
    private val eduSync: Lazy<EduSyncRepository>,
) : CoroutineWorker(context, config) {

    override suspend fun doWork(): Result = serial.withLock {
        try {
            if (readiness.awaitReadiness(8_000) != OperationalDataReadiness.READY) return@withLock Result.retry()
            val explicitlyScoped = inputData.getString(ScheduleEffectsWork.INPUT_PROFILE)?.let { uuid ->
                val semester = inputData.getLong(ScheduleEffectsWork.INPUT_SEMESTER, 0)
                semester.takeIf { it > 0 }?.let { ScheduleScope(uuid, it) }
            }
            val eduRunId = inputData.getString(EduSyncAppEffects.INPUT_RUN_ID)?.takeIf(EduSyncNoticeLink::isRunId)
            val appSettings = settings.get().settings.first()
            val zone = ZoneId.systemDefault()
            val controller = SmartAlarmController(applicationContext, snapshots.get())
            val results = listOf(
                // 响铃拒绝仅催办已提交的作用域修订。不能用旧 PendingIntent 为缺失作用域写入新修订。
                consume("app.smart-alarm.v1", explicitlyScoped) { changes ->
                    changes.forEach { change ->
                        if (change.deleted) controller.removeDeletedScope(change, outbox.get()).getOrThrow()
                        else controller.reconcile(change.scope, zone, appSettings.sectionTimes).getOrThrow()
                    }
                },
                consume("app.course-reminders.v1") { changes ->
                    val selected = profiles.get().getActiveContext()
                    val activeScope = selected?.semester?.let { ScheduleScope(selected.profile.uuid, it.id) }
                    if (changes.any { it.deleted || it.scope == activeScope }) {
                        // 已有 Worker 接受持久化请求后，后续执行重试由它自己承接。
                        check(ReminderScheduler.triggerImmediateWorkAndAwait(applicationContext))
                    }
                },
                consume("app.widgets.v1") {
                    check(WidgetSyncManager.refreshDueBoundary(applicationContext))
                },
                consume("app.local-availability.v1") { changes ->
                    changes.forEach { AvailabilityScheduleChanges.invalidate(it.scope) }
                },
                attempt("alarm horizon") {
                    controller.renewHorizon(zone, appSettings.sectionTimes).getOrThrow()
                },
            )
            if (!results.all { it }) return@withLock Result.retry()
            val pendingNotices = eduSync.get().pendingNotificationRunIds(NOTICE_BATCH).getOrThrow()
            var receivedAllNotices = true
            val completed = (listOfNotNull(eduRunId) + pendingNotices).distinct().map { id ->
                attempt("edu sync completion") {
                    if (!completeEduSync(id)) receivedAllNotices = false
                }
            }
            if (completed.any { !it } || (receivedAllNotices && pendingNotices.size == NOTICE_BATCH)) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "提交效果准备失败 type=${failure.javaClass.simpleName}")
            Result.retry()
        }
    }

    /** 持久确认前重新复核教务世代；每个真实通知沿用原 runId。 */
    private suspend fun completeEduSync(runId: String): Boolean {
        val repository = eduSync.get()
        if (repository.readRun(runId)?.state != EduSyncState.NOTIFYING) return true
        val current = repository.verifyEffectLease(runId).getOrElse { failure ->
            if (failure is CancellationException) throw failure
            if (repository.readRun(runId)?.state != EduSyncState.NOTIFYING) return true
            throw failure
        }
        if (!EduSyncNoticeLink.publish(applicationContext, current)) return false
        repository.acknowledgeEffects(runId).getOrThrow()
        return true
    }

    private suspend fun consume(
        name: String,
        priority: ScheduleScope? = null,
        effect: suspend (List<PendingScheduleChange>) -> Unit,
    ): Boolean {
        return attempt(name) {
            check(consumeScheduleChangePages(outbox.get(), name, priority, effect))
        }
    }

    private suspend fun attempt(name: String, effect: suspend () -> Unit): Boolean = try {
        effect()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w(TAG, "课表效果待重试 consumer=$name type=${failure.javaClass.simpleName}")
        false
    }

    private companion object {
        const val TAG = "DawnScheduleEffects"
        const val NOTICE_BATCH = 32
        val serial = Mutex()
    }
}

/** 旧 alarm 的 scope 只影响处理顺序，缺失目标和 tombstone 都不能屏蔽其它修订。 */
internal fun List<PendingScheduleChange>.prioritizeScheduleScope(scope: ScheduleScope?): List<PendingScheduleChange> =
    if (scope == null) this else sortedBy { it.scope != scope }

/** 已确认的页保留其进度，连续编辑时将其余页交给 WorkManager 的下一次执行。 */
internal suspend fun consumeScheduleChangePages(
    repository: ScheduleOutboxRepository,
    consumer: String,
    priority: ScheduleScope?,
    effect: suspend (List<PendingScheduleChange>) -> Unit,
): Boolean {
    val pageSize = 32
    repeat(4) {
        val changes = repository.pendingChanges(pageSize, consumer).getOrThrow().prioritizeScheduleScope(priority)
        if (changes.isEmpty()) return true
        effect(changes)
        val acknowledgments = changes.map { repository.acknowledge(it, consumer).getOrThrow() }
        if (!acknowledgments.all { it }) return false
        if (changes.size < pageSize) return true
    }
    return false
}
