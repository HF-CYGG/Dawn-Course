package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.Operation
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** 每个关注只安排必要的阶段和结束边界。测试分支不接触真实课表或提醒闹钟。 */
@HiltWorker
class FollowedCourseBoundaryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val followed: FollowedCourseNotification,
    private val readiness: OperationalDataGate,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(TOKEN) ?: return Result.failure()
        val owner = FollowedBoundaryOwner(token, inputData.getString(REVISION))
        val now = Instant.now()
        val session = followed.sessionForBoundary(owner, now) ?: return Result.success()
        val at = Instant.ofEpochMilli(inputData.getLong(AT, 0L))
        if (now < at) return if (runAttemptCount < MAX_DATABASE_STARTUP_RETRIES) Result.retry() else Result.failure()
        return runSuspendCatching {
            val target = session.target
            if (target == null) {
                followed.refreshTest(token)
            } else {
                when (readiness.awaitReadiness(DATABASE_READY_AWAIT_TIMEOUT_MS)) {
                    OperationalDataReadiness.STARTING -> {
                        // 只在当前通知仍有有效窗口时补试；交由系统超时撤下已结束通知。
                        val remaining = followed.sessionForBoundary(owner, Instant.now())
                        if (remaining != null && runAttemptCount < MAX_DATABASE_STARTUP_RETRIES) {
                            return@runSuspendCatching Result.retry()
                        }
                    }
                    OperationalDataReadiness.RECOVERY_REQUIRED -> followed.stopForBoundary(session.boundaryOwner)
                    OperationalDataReadiness.READY -> retryFollowedSubmissionOnce {
                        val current = followed.sessionForBoundary(session.boundaryOwner, Instant.now(), recoverPending = false)
                        if (current == null) FollowedReconcileResult.DONE else followed.recheckReal(current)
                    }
                }
            }
            Result.success()
        }.getOrElse {
            Log.w(LOG_TAG, "关注课程边界刷新失败: ${it.javaClass.simpleName}")
            if (runAttemptCount < MAX_DATABASE_STARTUP_RETRIES) Result.retry() else Result.failure()
        }
    }

    internal companion object {
        private const val TOKEN = "token"
        private const val AT = "at"
        private const val REVISION = "revision"
        private const val LOG_TAG = "FollowedCourseBoundary"
        private const val DATABASE_READY_AWAIT_TIMEOUT_MS = 8_000L
        private const val MAX_DATABASE_STARTUP_RETRIES = 2

        /** 同一令牌和边界版本的任务作为并行集合原子入队，补试沿用已有集合。 */
        fun enqueue(context: Context, session: FollowedCourseSession, after: Instant): Operation? {
            val now = Instant.now()
            val work = session.boundaries(after).map { boundary ->
                OneTimeWorkRequestBuilder<FollowedCourseBoundaryWorker>()
                    .setInputData(workDataOf(TOKEN to session.token, REVISION to session.revision, AT to boundary.toEpochMilli()))
                    .setInitialDelay(Duration.between(now, boundary).toMillis().coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .addTag(workTag(session.token))
                    .addTag(revisionTag(session.boundaryOwner))
                    .build()
            }
            if (work.isEmpty()) return null
            return WorkManager.getInstance(context).enqueueUniqueWork(
                revisionTag(session.boundaryOwner), ExistingWorkPolicy.KEEP, work,
            )
        }

        /** 先查同一令牌下的旧任务。调用方须在锁内重新校验当前版本才可撤下它们。 */
        suspend fun obsoleteWork(context: Context, owner: FollowedBoundaryOwner): List<UUID> =
            WorkManager.getInstance(context).getWorkInfosByTagFlow(workTag(owner.token)).first()
                .filter { !it.state.isFinished && revisionTag(owner) !in it.tags }.map { it.id }

        fun cancelObsolete(context: Context, workIds: List<UUID>) = runSafely {
            val manager = WorkManager.getInstance(context)
            workIds.forEach { manager.cancelWorkById(it) }
        }

        fun cancel(context: Context, token: String) = runSafely {
            WorkManager.getInstance(context).cancelAllWorkByTag(workTag(token))
        }

        private fun revisionTag(owner: FollowedBoundaryOwner): String =
            "${workTag(owner.token)}:${owner.revision.orEmpty()}"

        private fun runSafely(action: () -> Unit) {
            runCatching(action).onFailure { Log.w(LOG_TAG, "通知边界任务操作失败: ${it.javaClass.simpleName}") }
        }

        private fun workTag(token: String): String = "followed-course-boundary:$token"
    }
}

/** 只有命中首次提交异步窗口才等一次，回调每次均重新核对当前令牌和边界版本。 */
internal suspend fun retryFollowedSubmissionOnce(
    waitForSubmission: suspend () -> Unit = { delay(FOLLOWED_SUBMISSION_WINDOW_MS) },
    reconcile: suspend () -> FollowedReconcileResult,
) {
    if (reconcile() == FollowedReconcileResult.AWAITING_SUBMISSION) {
        waitForSubmission()
        reconcile()
    }
}
/** 仅明确入队失败时立即补试一次。每次入队都由调用方核验当前待办，空值表示不再提交。 */
internal suspend fun enqueueFollowedBoundaryWithRetry(enqueueIfCurrent: suspend () -> Boolean?): Boolean =
    when (enqueueIfCurrent()) {
        true -> true
        false -> enqueueIfCurrent() == true
        null -> false
    }