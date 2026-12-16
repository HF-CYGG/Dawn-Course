package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/** 每个关注只安排必要的阶段和结束边界。测试分支不接触真实课表或提醒闹钟。 */
@HiltWorker
class FollowedCourseBoundaryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val followed: FollowedCourseNotification,
    private val readiness: OperationalDataGate,
    private val profiles: Lazy<TimetableProfileRepository>,
    private val gate: Lazy<ActiveTimetableActionGate>,
    private val settings: Lazy<SettingsRepository>,
    private val calendar: Lazy<CourseCalendarRepository>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(TOKEN) ?: return Result.failure()
        val now = Instant.now()
        val session = followed.sessionForBoundary(token, now) ?: return Result.success()
        val at = Instant.ofEpochMilli(inputData.getLong(AT, 0L))
        if (now < at) return Result.retry()
        return runSuspendCatching {
            val target = session.target
            if (target == null) {
                followed.refreshTest(token)
            } else {
                when (readiness.awaitReadiness(DATABASE_READY_AWAIT_TIMEOUT_MS)) {
                    OperationalDataReadiness.STARTING -> {
                        // 只在当前通知仍有有效窗口时补试；交由系统超时撤下已结束通知。
                        val remaining = followed.sessionForBoundary(token, Instant.now())
                        if (remaining != null && runAttemptCount < MAX_DATABASE_STARTUP_RETRIES) {
                            return@runSuspendCatching Result.retry()
                        }
                    }
                    OperationalDataReadiness.RECOVERY_REQUIRED -> followed.stop(token)
                    OperationalDataReadiness.READY -> refreshReal(session, target)
                }
            }
            Result.success()
        }.getOrElse {
            Log.w(LOG_TAG, "关注课程边界刷新失败: ${it.javaClass.simpleName}")
            Result.retry()
        }
    }

    /** 每次刷新重查目标日期和实际窗口。旧任务只持有自己的令牌。 */
    private suspend fun refreshReal(session: FollowedCourseSession, target: FollowedOccurrence) {
        val active = profiles.get().getActiveContext()
        if (active == null || active.profile.uuid != target.profileUuid || active.semester?.id != target.semesterId) {
            followed.stop(session.token)
            return
        }
        val applied = gate.get().executeIfActive(active.profile.id, target.semesterId) {
            if (it.profile.uuid != target.profileUuid) return@executeIfActive false
            val observedAt = Instant.now()
            val times = settings.get().settings.first().sectionTimes
            val actual = calendar.get().readOccurrences(
                target.semesterId, target.date, target.date, ZoneId.systemDefault(), times,
            ).getOrThrow()
            followed.reconcile(target.profileUuid, actual, observedAt, session.token)
            true
        }
        if (applied != true) followed.stop(session.token)
    }

    internal companion object {
        private const val TOKEN = "token"
        private const val AT = "at"
        private const val LOG_TAG = "FollowedCourseBoundary"
        private const val DATABASE_READY_AWAIT_TIMEOUT_MS = 8_000L
        private const val MAX_DATABASE_STARTUP_RETRIES = 2

        /** 延迟任务可以迟到，系统超时仍负责撤下已结束的通知。 */
        fun schedule(context: Context, session: FollowedCourseSession) = runSafely {
            val now = Instant.now()
            val boundaries = if (session.ending > session.posted) listOf(session.ending, session.end) else listOf(session.end)
            val work = boundaries.map { boundary ->
                OneTimeWorkRequestBuilder<FollowedCourseBoundaryWorker>()
                    .setInputData(workDataOf(TOKEN to session.token, AT to boundary.toEpochMilli()))
                    .setInitialDelay(Duration.between(now, boundary).toMillis().coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .addTag(workTag(session.token))
                    .build()
            }
            WorkManager.getInstance(context).enqueue(work)
        }

        fun cancel(context: Context, token: String) = runSafely {
            WorkManager.getInstance(context).cancelAllWorkByTag(workTag(token))
        }

        private fun runSafely(action: () -> Unit) {
            runCatching(action).onFailure { Log.w(LOG_TAG, "通知边界任务操作失败: ${it.javaClass.simpleName}") }
        }

        private fun workTag(token: String): String = "followed-course-boundary:$token"
    }
}
