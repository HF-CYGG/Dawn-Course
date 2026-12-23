package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.DesiredTrigger
import com.dawncourse.core.domain.model.TriggerUriCodec
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.usecase.GenerateDailyDesiredTriggersUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.time.Instant

/**
 * 每日闹钟重建的进程级串行锁。
 *
 * 周期 Worker 与系统事件即时 Worker 使用不同唯一任务名，WorkManager 可能并发执行；
 * 该锁确保两者不会交错对账同一批 TriggerKey。
 */
internal object DailySchedulerExecutionLock {
    private val mutex = Mutex()

    /**
     * 在唯一临界区内执行闹钟 Desired/Scheduled 对账。
     */
    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock {
        block()
    }
}

/**
 * 每日调度任务 (WorkManager)
 *
 * 负责在每天凌晨（或应用启动时）计算当天的课程，并设置精确的闹钟提醒。
 * 包含两个主要功能：
 * 1. 上课提醒 (Reminder)
 * 2. 自动静音 (Auto Mute)
 */
@HiltWorker
class DailySchedulerWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val operationalDataGate: OperationalDataGate,
    private val settingsRepository: Lazy<SettingsRepository>,
    private val timetableProfileRepository: Lazy<TimetableProfileRepository>,
    private val generateDesiredTriggers: GenerateDailyDesiredTriggersUseCase,
    private val calendarRepository: Lazy<CourseCalendarRepository>,
    private val activeTimetableActionGate: Lazy<ActiveTimetableActionGate>,
    private val triggerReconciler: TriggerReconciler,
    private val appMuteSessionStore: AppMuteSessionStore,
    private val muteRecoveryController: MuteRecoveryUserActionController,
    private val silenceHelper: SilenceHelper,
    private val muteRecoveryOutcomeDispatcher: MuteRecoveryOutcomeDispatcher,
    private val muteRecoveryWorkScheduler: MuteRecoveryWorkScheduler,
    private val followedCourseNotification: FollowedCourseNotification,
    private val courseStatusSurface: CourseStatusSurface,
    private val triggerReadinessRetryScheduler: TriggerReadinessRetryScheduler,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = DailySchedulerExecutionLock.withLock {
        doWorkLocked()
    }

    /**
     * 在进程级串行锁内读取课程并重建今日闹钟。
     */
    private suspend fun doWorkLocked(): Result {
        var shouldRetry = false
        try {
            // 开机/升级/每日保底只补齐专用按 Key Worker，不再借 force replay 间接恢复。
            val reconciled = withTimeoutOrNull(MUTE_RECOVERY_WAIT_MILLIS) {
                muteRecoveryController.reconcilePersistedState()
                true
            } == true
            if (!reconciled) {
                Log.w(TAG, "静音恢复状态对账等待超时")
                shouldRetry = true
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "静音恢复状态对账失败: ${failure.javaClass.simpleName}")
            shouldRetry = true
        }
        try {
            // Receiver 先写 journal 再等待 WorkManager；异步入队失败或进程中断后，
            // 下一次启动/系统事件/每日对账在此恢复已经被系统消费的一次性触发器。
            if (!triggerReadinessRetryScheduler.reconcilePending()) {
                shouldRetry = true
                Log.w(TAG, "触发就绪补投 journal 对账未完全入队")
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "触发就绪补投 journal 对账失败: ${failure.javaClass.simpleName}")
            shouldRetry = true
        }
        val readiness = try {
            operationalDataGate.awaitReadiness(DATABASE_READY_WAIT_MILLIS)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "课程调度数据库等待失败: ${failure.javaClass.simpleName}")
            return Result.retry()
        }
        when (readiness) {
            OperationalDataReadiness.STARTING -> return Result.retry()
            OperationalDataReadiness.RECOVERY_REQUIRED -> {
                followedCourseNotification.invalidateReal()
                val surfaceReady = try {
                    courseStatusSurface.refresh()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    Log.w(TAG, "恢复态课程状态通知撤下失败: ${failure.javaClass.simpleName}")
                    false
                }
                return if (shouldRetry || !surfaceReady) Result.retry() else Result.success()
            }
            OperationalDataReadiness.READY -> Unit
        }
        val snapshotContext = try {
            timetableProfileRepository.get().getActiveContext()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "课程调度快照读取失败: ${failure.javaClass.simpleName}")
            return Result.retry()
        }
        val replayJournal = AppSystemScheduleReplayJournal(applicationContext)
        // 捕获本轮代际；读取异常时仍强制幂等重放，但不允许清除未知或更新后的责任。
        val replayClaim = captureSystemScheduleReplayClaim(replayJournal)
        val forceReplay = shouldForceReplay(
            inputForceReplay = inputData.getBoolean(ReminderScheduler.INPUT_FORCE_REPLAY, false),
            markerPending = replayClaim.isPending,
        )
        var triggerReconciled = false
        var followedClockReconciled = !forceReplay
        var ownershipChanges: MuteScheduleChanges? = null
        var muteSessionRecords: Set<MuteSessionRecord>? = null
        val reconcile: suspend (ActiveTimetableContext?) -> SchedulingSnapshot = { active ->
            val followedOwner = followedCourseNotification.ownerForScheduleSnapshot()
            val snapshot = readSchedule(active)
            val profileId = snapshot.profileId
            val desired = try {
                if (profileId == null) emptyList() else generateDesiredTriggers(
                    profileId = profileId,
                    now = snapshot.now,
                    occurrences = snapshot.occurrences,
                    settings = snapshot.settings,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "触发器生成失败: ${failure.javaClass.simpleName}")
                shouldRetry = true
                null
            }
            try {
                val running = if (profileId == null) emptyMap() else MissedMuteCatchUpPolicy.runningUnmuteTimes(
                    generateDesiredTriggers, profileId, snapshot.now, snapshot.occurrences, snapshot.settings,
                )
                // 读取实际课次与修改租约均在活动范围门内。先承接仍有效的重叠责任，再清理旧 Alarm。
                ownershipChanges = silenceHelper.reconcileRunningCourses(
                    applicationContext, running, snapshot.settings.enableAutoMute,
                )
                muteSessionRecords = appMuteSessionStore.records()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "静音责任读取或更新失败: ${failure.javaClass.simpleName}")
                shouldRetry = true
            }
            val records = muteSessionRecords
            if (desired != null && records != null) {
                try {
                    val activeRecords = records.filter { record -> record.status == MuteSessionStatus.ACTIVE }
                    val ownedEnds = activeRecords.mapNotNull { record ->
                        record.recoveryAt?.takeIf { it > snapshot.now }?.let { DesiredTrigger(record.key, it) }
                    }.associateBy { it.key }
                    triggerReconciler.reconcile(
                        desired = desired.filterNot { it.key in ownedEnds } + ownedEnds.values,
                        forceReplay = forceReplay,
                        protectedUnmuteKeys = records.mapTo(mutableSetOf()) { it.key },
                        retainedUnmuteAlarmKeys = activeRecords.mapTo(mutableSetOf()) { it.key },
                    )
                    triggerReconciled = true
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    Log.w(TAG, "系统触发器对账失败: ${failure.javaClass.simpleName}")
                    shouldRetry = true
                }
            }
            // 保留普通提醒对账的优先顺序，并在活动课表门内核实关注的真实课次。
            try {
                if (active?.semester != null || timetableProfileRepository.get().getActiveContext() == active) {
                    val followedResult = followedCourseNotification.reconcile(
                        active?.profile?.uuid, snapshot.semester?.id, snapshot.occurrences, snapshot.now,
                        snapshot.calendar, snapshot.deviceZone, snapshot.settings.sectionTimes,
                        followedOwner, forceReplay,
                    )
                    followedClockReconciled = !forceReplay || followedResult == FollowedReconcileResult.DONE
                    if (!followedClockReconciled) shouldRetry = true
                } else {
                    // 空学期分支没有选择门，先确认读取期间未切表。
                    shouldRetry = true
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "关注课程对账失败: ${failure.javaClass.simpleName}")
                shouldRetry = true
            }
            snapshot
        }
        val snapshot = try {
            val semester = snapshotContext?.semester
            if (snapshotContext != null && semester != null) {
                activeTimetableActionGate.get().executeIfActive(snapshotContext.profile.id, semester.id) { active ->
                    if (active.profile.uuid == snapshotContext.profile.uuid) reconcile(active) else null
                } ?: return Result.retry()
            } else {
                // 没有活动学期时也复核选择，避免把读取期间切入的新课表误判为空。
                val current = timetableProfileRepository.get().getActiveContext()
                if (current != snapshotContext) return Result.retry()
                reconcile(current)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "课程调度快照读取失败: ${failure.javaClass.simpleName}")
            return Result.retry()
        }

        try {
            // WorkManager 的异步提交不占用活动课表锁。责任已同步持久化，失败后可重建。
            ownershipChanges?.released?.forEach { (key, outcome) -> muteRecoveryOutcomeDispatcher.dispatch(key, outcome) }
            ownershipChanges?.reschedule?.forEach { work ->
                if (!muteRecoveryWorkScheduler.enqueueAt(work.key, work.runAt)) shouldRetry = true
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "静音恢复任务重排失败: ${failure.javaClass.simpleName}")
            shouldRetry = true
        }

        val records = muteSessionRecords
        if (records != null && snapshot.profileId != null && snapshot.semester != null) {
            try {
                MissedMuteCatchUpPolicy.find(
                    generateDesired = generateDesiredTriggers,
                    profileId = snapshot.profileId,
                    now = snapshot.now,
                    occurrences = snapshot.occurrences,
                    settings = snapshot.settings,
                    protectedUnmuteKeys = records.mapTo(hashSetOf()) { it.key },
                ).forEach(::deliverMissedMute)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "进行中课程补静音失败: ${failure.javaClass.simpleName}")
                shouldRetry = true
            }
        }

        if (!acknowledgeSystemScheduleReplay(
                journal = replayJournal,
                claim = replayClaim,
                // 等系统卡片显现时保留这一代。由普通 Worker 接管的时钟重放也能在下轮继续。
                triggerReconciled = triggerReconciled && followedClockReconciled,
            )
        ) {
            // 清理失败只会造成下一次幂等重放；当前 Worker 仍请求 retry，避免把责任静默遗留。
            shouldRetry = true
            Log.w(TAG, "系统事件 force replay marker 清理失败")
        }

        val surfaceRefreshJournal = AppCourseSurfaceRefreshJournal(applicationContext)
        // 捕获本轮 Surface 责任代际；并发到达的新边界会因 compare-and-clear 保留下来。
        val surfaceRefreshClaim = captureCourseSurfaceRefreshClaim(surfaceRefreshJournal)
        var surfaceRefreshed = false
        try {
            surfaceRefreshed = courseStatusSurface.refresh()
            if (!surfaceRefreshed) shouldRetry = true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "课程状态 Surface 刷新失败: ${failure.javaClass.simpleName}")
            shouldRetry = true
        }
        if (!acknowledgeCourseSurfaceRefresh(
                journal = surfaceRefreshJournal,
                claim = surfaceRefreshClaim,
                surfaceRefreshed = surfaceRefreshed,
            )
        ) {
            shouldRetry = true
            Log.w(TAG, "课程状态 Surface refresh marker 清理失败")
        }
        return if (shouldRetry) Result.retry() else Result.success()
    }

    /** 在活动学期范围内读取一次实际课次，包含昨天跨午夜仍在进行的课程。 */
    private suspend fun readSchedule(active: ActiveTimetableContext?): SchedulingSnapshot {
        val settings = settingsRepository.get().settings.first()
        val now = Instant.now()
        val deviceZone = ZoneId.systemDefault()
        val semester = active?.semester
        val calendar = semester?.let { calendarRepository.get().observePolicy(it.id).first() }
        val zone = calendar?.resolveZone(deviceZone) ?: deviceZone
        val today = now.atZone(zone).toLocalDate()
        val occurrences = semester?.let {
            calendarRepository.get().readOccurrences(
                it.id, today.minusDays(1), today.plusDays(ScheduleHorizonPolicy.DAY_COUNT - 1L),
                deviceZone, settings.sectionTimes,
            ).getOrThrow()
        }.orEmpty()
        return SchedulingSnapshot(
            settings = settings,
            now = now,
            profileId = active?.profile?.id,
            semester = semester,
            occurrences = occurrences,
            calendar = calendar,
            deviceZone = deviceZone,
        )
    }

    /** 显式广播复用 Receiver 的 Profile、课程窗口、设置与 v3 ownership 二次校验。 */
    private fun deliverMissedMute(catchUp: MissedMuteCatchUp) {
        val intent = Intent(applicationContext, SilenceReceiver::class.java).apply {
            action = TriggerIntentPolicy.expectedAction(catchUp.muteKey.kind)
            data = Uri.parse(TriggerUriCodec.encode(catchUp.muteKey))
        }
        applicationContext.sendBroadcast(intent)
    }

    private companion object {
        const val TAG = "DailySchedulerWorker"
        const val MUTE_RECOVERY_WAIT_MILLIS = 8_000L
        const val DATABASE_READY_WAIT_MILLIS = 15_000L
    }

    private data class SchedulingSnapshot(
        val settings: com.dawncourse.core.domain.model.AppSettings,
        val now: Instant,
        val profileId: Long?,
        val semester: Semester?,
        val occurrences: List<CourseOccurrence>,
        val calendar: CourseCalendarPolicy?,
        val deviceZone: ZoneId,
    )
}
