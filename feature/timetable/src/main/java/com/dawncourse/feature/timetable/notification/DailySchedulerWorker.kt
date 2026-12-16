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
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.usecase.CalculateWeekUseCase
import com.dawncourse.core.domain.usecase.GenerateDailyDesiredTriggersUseCase
import com.dawncourse.feature.timetable.R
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
import java.time.format.DateTimeFormatter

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
    private val calculateWeekUseCase: CalculateWeekUseCase,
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
    private val triggerReadinessRetryScheduler: TriggerReadinessRetryScheduler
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
                return if (shouldRetry) Result.retry() else Result.success()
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
        var ownershipChanges: MuteScheduleChanges? = null
        var muteSessionRecords: Set<MuteSessionRecord>? = null
        val reconcile: suspend (ActiveTimetableContext?) -> SchedulingSnapshot = { active ->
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
                    followedCourseNotification.reconcile(active?.profile?.uuid, snapshot.occurrences, snapshot.now)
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
                triggerReconciled = triggerReconciled,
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
            if (snapshot.settings.enablePersistentNotification) {
                // 不预先取消旧刷新；新通知与下一边界成功发布后由同一 PendingIntent 身份覆盖。
                refreshCourseStatusNotification(
                    semester = snapshot.semester,
                    currentWeek = snapshot.currentWeek,
                    occurrences = snapshot.occurrences,
                    now = snapshot.now,
                    zoneId = snapshot.zoneId
                )
            } else {
                PersistentNotificationRefreshScheduler.cancel(applicationContext)
                NotificationHelper.cancelCourseStatus(applicationContext)
            }
            surfaceRefreshed = true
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
        val zoneId = ZoneId.systemDefault()
        val semester = active?.semester
        val today = now.atZone(zoneId).toLocalDate()
        val occurrences = semester?.let {
            calendarRepository.get().readOccurrences(
                it.id, today.minusDays(1), today.plusDays(ScheduleHorizonPolicy.DAY_COUNT - 1L),
                zoneId, settings.sectionTimes,
            ).getOrThrow()
        }.orEmpty()
        return SchedulingSnapshot(
            settings = settings,
            now = now,
            zoneId = zoneId,
            profileId = active?.profile?.id,
            semester = semester,
            occurrences = occurrences,
            currentWeek = semester?.let { calculateWeekUseCase(it.startDate, now.toEpochMilli()) } ?: 0,
        )
    }

    /**
     * 生成课程状态通知，并只在下一真实边界或本地午夜安排一次刷新。
     */
    private fun refreshCourseStatusNotification(
        semester: Semester?,
        currentWeek: Int,
        occurrences: List<CourseOccurrence>,
        now: Instant,
        zoneId: ZoneId
    ) {
        val initialPlan = PersistentNotificationPlanResolver.resolveActual(now, zoneId, occurrences)
        // 数据读取、格式化与系统调度可能正好跨过课程边界；发布前用新时钟至多重算一次，
        // 避免先展示已过期状态，再因过期 Alarm 被取消后永久失去刷新入口。
        val publicationNow = Instant.now()
        val plan = if (publicationNow < initialPlan.nextRefreshAt) initialPlan else {
            PersistentNotificationPlanResolver.resolveActual(publicationNow, zoneId, occurrences)
        }
        val titleAndContent = when {
            semester == null -> {
                applicationContext.getString(R.string.course_status_no_semester_title) to
                    applicationContext.getString(R.string.course_status_no_semester_content)
            }
            currentWeek !in 1..semester.weekCount && plan.status == PersistentCourseStatus.NO_COURSES -> {
                applicationContext.getString(R.string.course_status_out_of_semester_title) to
                    applicationContext.getString(R.string.course_status_out_of_semester_content)
            }
            plan.status == PersistentCourseStatus.IN_CLASS -> {
                val current = plan.currentCourses.firstOrNull()
                if (current == null) {
                    noCoursesText()
                } else {
                    val label = formatCourseLabel(plan.currentCourses)
                    val location = current.course.location.ifBlank {
                        applicationContext.getString(R.string.course_status_location_unknown)
                    }
                    applicationContext.getString(R.string.course_status_in_class_title, label) to
                        applicationContext.getString(
                            R.string.course_status_in_class_content,
                            formatTime(current.endAt, zoneId),
                            location
                        )
                }
            }
            plan.status == PersistentCourseStatus.UPCOMING -> {
                val next = plan.nextCourses.firstOrNull()
                if (next == null) {
                    noCoursesText()
                } else {
                    val label = formatCourseLabel(plan.nextCourses)
                    val location = next.course.location.ifBlank {
                        applicationContext.getString(R.string.course_status_location_unknown)
                    }
                    applicationContext.getString(R.string.course_status_upcoming_title, label) to
                        applicationContext.getString(
                            R.string.course_status_upcoming_content,
                            formatTime(next.startAt, zoneId),
                            location
                        )
                }
            }
            plan.status == PersistentCourseStatus.FINISHED -> {
                applicationContext.getString(R.string.course_status_finished_title) to
                    applicationContext.getString(R.string.course_status_finished_content)
            }
            else -> noCoursesText()
        }

        NotificationHelper.showCourseStatus(
            context = applicationContext,
            title = titleAndContent.first,
            content = titleAndContent.second
        )
        PersistentNotificationRefreshScheduler.schedule(applicationContext, plan.nextRefreshAt)
    }

    /**
     * 返回“今天无课”的资源化展示文案。
     */
    private fun noCoursesText(): Pair<String, String> =
        applicationContext.getString(R.string.course_status_no_courses_title) to
            applicationContext.getString(R.string.course_status_no_courses_content)

    /**
     * 使用领域层稳定顺序选择主课程，并显式展示被折叠的课程数量。
     */
    private fun formatCourseLabel(courses: List<PersistentCourseOccurrence>): String {
        val primaryName = courses.firstOrNull()?.course?.name.orEmpty()
        val hiddenCount = (courses.size - 1).coerceAtLeast(0)
        return if (hiddenCount == 0) {
            primaryName
        } else {
            applicationContext.getString(
                R.string.course_status_course_with_more,
                primaryName,
                hiddenCount
            )
        }
    }

    /**
     * 以当前系统时区格式化课程边界。
     */
    private fun formatTime(value: Instant, zoneId: ZoneId): String =
        value.atZone(zoneId).toLocalTime().format(STATUS_TIME_FORMATTER)

    /** 显式广播复用 Receiver 的 Profile、课程窗口、设置与 v3 ownership 二次校验。 */
    private fun deliverMissedMute(catchUp: MissedMuteCatchUp) {
        val intent = Intent(applicationContext, SilenceReceiver::class.java).apply {
            action = TriggerIntentPolicy.expectedAction(catchUp.muteKey.kind)
            data = Uri.parse(TriggerUriCodec.encode(catchUp.muteKey))
        }
        applicationContext.sendBroadcast(intent)
    }

    private companion object {
        /** 课程状态通知使用的固定 24 小时时间格式。 */
        val STATUS_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val TAG = "DailySchedulerWorker"
        const val MUTE_RECOVERY_WAIT_MILLIS = 8_000L
        const val DATABASE_READY_WAIT_MILLIS = 15_000L
    }

    private data class SchedulingSnapshot(
        val settings: com.dawncourse.core.domain.model.AppSettings,
        val now: Instant,
        val zoneId: ZoneId,
        val profileId: Long?,
        val semester: Semester?,
        val occurrences: List<CourseOccurrence>,
        val currentWeek: Int
    )
}
