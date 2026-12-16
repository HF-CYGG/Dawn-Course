package com.dawncourse.feature.widget.worker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.hilt.work.HiltWorker
import com.dawncourse.core.domain.repository.CourseSurface
import com.dawncourse.core.domain.repository.CourseSurfaceBoundaryScheduler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import androidx.glance.appwidget.updateAll
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dawncourse.feature.widget.DawnWidget
import com.dawncourse.feature.widget.DawnWidgetForceUpdateReceiver
import com.dawncourse.feature.widget.WidgetLauncher
import com.dawncourse.feature.widget.MidnightUpdateReceiver
import com.dawncourse.feature.widget.WidgetContentBatch
import com.dawncourse.feature.widget.policy.SerializedWidgetRefreshCoordinator
import com.dawncourse.feature.widget.policy.WidgetInstanceTopologyCoordinator
import com.dawncourse.feature.widget.policy.WidgetNextUpdateRequest
import com.dawncourse.feature.widget.policy.WidgetStartupRetryPolicy
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Widget 更新工作器
 *
 * 使用 WorkManager 执行后台更新任务，确保 Widget 内容的及时刷新。
 * 主要应对系统杀后台后 Widget 长期不刷新的情况。
 */
@HiltWorker
class WidgetUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val isStartupRetry = inputData.getBoolean(INPUT_STARTUP_RETRY, false)
        return try {
            val complete = WidgetSyncManager.refreshDueBoundary(
                applicationContext,
                skipUnchanged = !inputData.getBoolean(INPUT_FORCE_LAUNCHER_UPDATE, false),
                preferLive = false,
            )
            if (complete || (isStartupRetry &&
                    !WidgetStartupRetryPolicy.shouldRetryFailure(true, runAttemptCount))
            ) Result.success() else Result.retry()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "Widget worker update failed", failure)
            if (WidgetStartupRetryPolicy.shouldRetryFailure(isStartupRetry, runAttemptCount)) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "WidgetUpdateWorker"
        internal const val INPUT_STARTUP_RETRY = "startup_retry"
        internal const val INPUT_FORCE_LAUNCHER_UPDATE = "force_launcher_update"
    }
}

/**
 * 承接升级前已经持久化的下一课程边界 Work。新刷新由共享期限调度。
 */
class WidgetBoundaryFallbackWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        return try {
            WidgetSyncManager.enqueueBoundaryDelivery(applicationContext)
            Result.success()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            Log.w("WidgetBoundaryWorker", "enqueue durable boundary delivery failed", failure)
            Result.retry()
        }
    }
}

object WidgetSyncManager {
    private const val TAG = "WidgetSyncManager"
    private const val UNIQUE_WORK_NAME = "DawnWidgetUpdateWork"
    /**
     * 系统恢复事件使用的即时 Widget 更新任务唯一名称。
     */
    internal const val IMMEDIATE_RESTORE_WORK_NAME = "DawnWidgetSystemRestore"

    /**
     * 连续系统事件只保留最新一次 Widget 刷新请求。
     */
    internal val IMMEDIATE_RESTORE_WORK_POLICY: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE
    private const val UNIQUE_NEXT_UPDATE_WORK_NAME = "DawnWidgetNextCourseUpdateWork"
    private const val UNIQUE_BOUNDARY_DELIVERY_WORK_NAME = "DawnWidgetBoundaryDeliveryWork"
    internal const val STARTUP_RETRY_WORK_NAME = "DawnWidgetStartupRetryWork"
    internal const val STARTUP_RETRY_DELAY_MILLIS = 2_000L
    internal val STARTUP_RETRY_WORK_POLICY: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    private const val NEXT_UPDATE_REQUEST_CODE = 10001
    private val refreshCoordinator = SerializedWidgetRefreshCoordinator<WidgetContentBatch> { operation, failure ->
        Log.w(TAG, "compensating $operation cleanup failed", failure)
    }
    private val instanceTopologyCoordinator = WidgetInstanceTopologyCoordinator()
    internal val widgetTimelineState get() = refreshCoordinator.state

    private val contentLock = Mutex()
    @Volatile private var lastLauncherUpdate: WidgetContentBatch? = null
    /** 每个进程只迁移一次旧循环任务，随后由共享期限刷新负责。 */
    private var legacyRetired = false

    fun cancelUpdate(context: Context) {
        val appContext = context.applicationContext
        recoverySurfaceScope.launch { cancelUpdateAndAwait(appContext) }
    }

    /** 只有已确认没有实例才撤销，未知时留住共享期限及所有 Worker。 */
    internal suspend fun cancelUpdateAndAwait(context: Context) {
        val appContext = context.applicationContext
        val request = instanceTopologyCoordinator.clearResponsibilities {
            if (widgetPresence(appContext) != false) return@clearResponsibilities null
            refreshCoordinator.registerRequest()
        } ?: return
        try {
            refreshCoordinator.applyLatest(request) {
                if (widgetPresence(appContext) == false) {
                    lastLauncherUpdate = null
                    try {
                        boundaryScheduler(appContext).setBoundary(CourseSurface.WIDGET, null)
                    } finally {
                        val cancellations = instanceTopologyCoordinator.clearResponsibilities {
                            if (widgetPresence(appContext) == false) submitResponsibilityCancellations(appContext) else emptyList()
                        }
                        cancellations.forEach { awaitWorkManagerOperation(it) }
                    }
                }
            }
        } finally {
            if (widgetPresence(appContext) == true) restoreAfterSystemEvent(appContext)
        }
    }

    /** 系统恢复只在确有实例或存在待确定实例时提交 Widget Work。 */
    fun restoreAfterSystemEvent(context: Context) {
        val appContext = context.applicationContext
        instanceTopologyCoordinator.clearResponsibilities {
            when (WidgetRestorePolicy.planFor(widgetPresence(appContext))) {
                WidgetRestorePlan.REFRESH -> enqueueImmediateWidgetUpdate(appContext)
                WidgetRestorePlan.CLEANUP -> Unit
                WidgetRestorePlan.RETRY_QUERY -> scheduleStartupRetry(appContext)
            }
        }
    }

    /** 系统 Receiver 生命周期内确认 Work 已入队。 */
    suspend fun restoreAfterSystemEventAndAwait(context: Context) {
        val appContext = context.applicationContext
        val plan = WidgetRestorePolicy.planFor(widgetPresence(appContext))
        when (plan) {
            WidgetRestorePlan.REFRESH -> enqueueImmediateWidgetUpdateAndAwait(appContext)
            WidgetRestorePlan.CLEANUP -> cancelUpdateAndAwait(appContext)
            WidgetRestorePlan.RETRY_QUERY -> scheduleStartupRetry(appContext)
        }
    }

    private fun submitResponsibilityCancellations(context: Context): List<Operation> {
        val workManager = WorkManager.getInstance(context)
        val cancellations = listOf(
            UNIQUE_WORK_NAME, UNIQUE_NEXT_UPDATE_WORK_NAME, UNIQUE_BOUNDARY_DELIVERY_WORK_NAME,
            STARTUP_RETRY_WORK_NAME, IMMEDIATE_RESTORE_WORK_NAME,
        ).map(workManager::cancelUniqueWork)
        cancelNextCourseAlarm(context)
        MidnightUpdateReceiver.cancelNextMidnightUpdate(context)
        return cancellations
    }

    /** 查询错误保持未知，禁止将它当作最后一个 Widget 已移除。 */
    internal fun widgetPresence(context: Context): Boolean? = try {
        WidgetLauncher.getWidgetIds(context.applicationContext).isNotEmpty()
    } catch (failure: RuntimeException) {
        Log.w(TAG, "query DawnWidget instances failed", failure)
        null
    }

    internal fun hasWidgetInstances(context: Context): Boolean = widgetPresence(context) == true

    /**
     * 将系统恢复后的立即刷新交给 WorkManager，避免 Receiver 返回后裸协程被系统终止。
     */
    internal fun enqueueImmediateWidgetUpdate(context: Context) {
        runCatching {
            val request = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_RESTORE_WORK_NAME,
                IMMEDIATE_RESTORE_WORK_POLICY,
                request
            )
        }.onFailure { Log.w(TAG, "enqueueImmediateRestoreUpdate failed", it) }
    }

    /** 等待立即更新入队；手动刷新即使课程内容相同，也要将新时间提交给 Launcher。 */
    internal suspend fun enqueueImmediateWidgetUpdateAndAwait(context: Context, forceLauncherUpdate: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
            .setInputData(androidx.work.workDataOf(WidgetUpdateWorker.INPUT_FORCE_LAUNCHER_UPDATE to forceLauncherUpdate))
            .build()
        awaitWorkManagerOperation(
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_RESTORE_WORK_NAME,
                IMMEDIATE_RESTORE_WORK_POLICY,
                request,
            ),
        )
    }

    /** 数据库仍在启动且快照缺失时，只保留一个短延迟自愈刷新。 */
    fun scheduleStartupRetry(context: Context) {
        runCatching {
            val request = OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
                .setInputData(
                    androidx.work.workDataOf(WidgetUpdateWorker.INPUT_STARTUP_RETRY to true),
                )
                .setInitialDelay(STARTUP_RETRY_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                STARTUP_RETRY_WORK_NAME,
                STARTUP_RETRY_WORK_POLICY,
                request,
            )
        }.onFailure { Log.w(TAG, "schedule startup widget retry failed", it) }
    }

    /**
     * 将边界 Alarm/Work 的一次触发持久交接给独立更新 Work。
     * 它不使用下一边界的 unique name，因此更新过程重排下一责任时不会取消自己。
     */
    internal suspend fun enqueueBoundaryDelivery(context: Context) {
        val delivery = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().build()
        awaitWorkManagerOperation(
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_BOUNDARY_DELIVERY_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                delivery,
            ),
        )
    }

    /** 边界读取始终在有实例时才进行，完成后由 Widget 提交下一次真实边界。 */
    suspend fun refreshDueBoundary(
        context: Context,
        skipUnchanged: Boolean = true,
        preferLive: Boolean = true,
    ): Boolean =
        contentLock.withLock {
            when (widgetPresence(context)) {
                null -> return@withLock false
                false -> {
                    cancelUpdateAndAwait(context)
                    return@withLock true
                }
                true -> Unit
            }
            val appContext = context.applicationContext
            val widget = DawnWidget()
            val result = widget.refreshTimeline(appContext, preferLive = preferLive) { candidate ->
                val previous = lastLauncherUpdate
                if (!skipUnchanged || previous == null || !candidate.hasSameVisibleContent(previous)) {
                    // 应用确认 StateFlow 已发布并已发起 Glance 更新，Launcher 呈现由宿主完成。
                    widget.updateAll(appContext)
                    Log.d(TAG, "Widget 内容已发布并请求 Glance 更新")
                    lastLauncherUpdate = candidate
                }
            }
            !result.awaitingTrustedData
        }

    internal fun registerNextCourseUpdateRequest(): WidgetNextUpdateRequest =
        refreshCoordinator.registerRequest()

    /** 立即淘汰旧绑定读取。 */
    internal fun invalidateRefreshes() {
        refreshCoordinator.registerRequest()
    }

    internal fun publishWidgetTimeline(
        request: WidgetNextUpdateRequest,
        timeline: WidgetContentBatch,
    ): Boolean = refreshCoordinator.publish(request, timeline)

    internal suspend fun scheduleNextCourseUpdate(
        context: Context,
        request: WidgetNextUpdateRequest,
        triggerAtMillis: Long?,
    ) {
        val appContext = context.applicationContext
        refreshCoordinator.applyLatest(request) {
            when (widgetPresence(appContext)) {
                null -> error("Widget 实例查询失败，保留共享刷新职责")
                false -> boundaryScheduler(appContext).setBoundary(CourseSurface.WIDGET, null)
                true -> {
                    boundaryScheduler(appContext).setBoundary(CourseSurface.WIDGET, triggerAtMillis)
                    if (!legacyRetired) {
                        val workManager = WorkManager.getInstance(appContext)
                        awaitWorkManagerOperation(workManager.cancelUniqueWork(UNIQUE_WORK_NAME))
                        awaitWorkManagerOperation(workManager.cancelUniqueWork(UNIQUE_NEXT_UPDATE_WORK_NAME))
                        cancelNextCourseAlarm(appContext)
                        MidnightUpdateReceiver.cancelNextMidnightUpdate(appContext)
                        legacyRetired = true
                    }
                }
            }
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface BoundaryEntryPoint {
        fun courseSurfaceBoundaryScheduler(): CourseSurfaceBoundaryScheduler
    }

    private fun boundaryScheduler(context: Context): CourseSurfaceBoundaryScheduler =
        EntryPointAccessors.fromApplication(context, BoundaryEntryPoint::class.java)
            .courseSurfaceBoundaryScheduler()

    /** 清除下一课程结束时的精确闹钟，供测试变体在重置隔离状态时收敛调度。 */
    fun cancelNextCourseUpdate(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NEXT_UPDATE_WORK_NAME)
        }.onFailure { Log.w(TAG, "cancel next-course fallback work failed", it) }
        cancelNextCourseAlarm(context)
    }

    private fun cancelNextCourseAlarm(context: Context) {
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            NEXT_UPDATE_REQUEST_CODE,
            nextCourseUpdateIntent(context),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            alarmManager.cancel(pendingIntent)
        } finally {
            pendingIntent.cancel()
        }
    }

    /**
     * 数据门在线关闭时同步发布安全代际；物理快照删除即使阻塞，也不能延迟撤下课程。
     * Alarm/Work 清理与 Glance 唤醒在应用级作用域继续，不阻塞启动恢复状态机。
     */
    fun enterRecoveryState(context: Context) {
        val appContext = context.applicationContext
        val widget = DawnWidget()
        val request = refreshCoordinator.registerAndPublish(widget.recoverySafeTimeline())
        recoverySurfaceScope.launch {
            try {
                if (widgetPresence(appContext) == false) {
                    cancelUpdateAndAwait(appContext)
                    return@launch
                }
                widget.updateAll(appContext)
                scheduleNextCourseUpdate(appContext, request, triggerAtMillis = null)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.w(TAG, "publish recovery-safe Widget failed", failure)
            }
        }
    }

    // 用 Intent(Context, Class) 构造显式广播 Intent：显式 component 能让静态分析
    // 明确识别目标组件，避免 AlarmManager 持有的 PendingIntent 被判定为隐式 Intent。
    private fun nextCourseUpdateIntent(context: Context): Intent =
        Intent(context, DawnWidgetForceUpdateReceiver::class.java).apply {
            action = DawnWidgetForceUpdateReceiver.ACTION_FORCE_UPDATE
            setPackage(context.packageName)
        }

    /**
     * 立即执行 Widget 刷新（使用协程直接更新，非 WorkManager）
     * 仅保留给 App 前台等非系统恢复的交互场景使用。
     */
    fun updateWidgetNow(context: Context) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO + widgetExceptionHandler).launch {
            try {
                if (!refreshDueBoundary(context, skipUnchanged = false, preferLive = false)) {
                    scheduleStartupRetry(context)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.w(TAG, "updateWidgetNow failed", failure)
            }
        }
    }

    internal val widgetExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Widget coroutine failed", throwable)
    }
    private val recoverySurfaceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + widgetExceptionHandler)
}

/** WorkManager Operation 的非阻塞、可取消挂起桥接；失败必须向调度交接层传播。 */
internal suspend fun awaitWorkManagerOperation(operation: Operation) {
    val future = operation.result
    suspendCancellableCoroutine { continuation ->
        future.addListener(
            {
                try {
                    future.get()
                    if (continuation.isActive) continuation.resume(Unit)
                } catch (failure: Throwable) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(failure.cause ?: failure)
                    }
                }
            },
            DIRECT_EXECUTOR,
        )
    }
}

private val DIRECT_EXECUTOR = Executor { command -> command.run() }
