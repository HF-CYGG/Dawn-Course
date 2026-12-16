package com.dawncourse.app.schedule

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.dawncourse.core.domain.repository.CourseSurface
import com.dawncourse.core.domain.repository.CourseSurfaceBoundaryScheduler
import com.dawncourse.feature.timetable.notification.AlarmDeliveryStrategy
import com.dawncourse.feature.timetable.notification.AlarmOperations
import com.dawncourse.feature.timetable.notification.CourseStatusSurface
import com.dawncourse.feature.timetable.notification.ReceiverTaskRunner
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.Binds
import dagger.hilt.EntryPoint
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** 保存各用途的截止时间，平台侧只维护最近一次唤醒。 */
@Singleton
class CourseSurfaceBoundaryDispatch @Inject constructor(
    @ApplicationContext private val context: Context,
) : CourseSurfaceBoundaryScheduler {
    private val preferences = context.getSharedPreferences("dc_shared_surface_boundaries", Context.MODE_PRIVATE)
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val armLock = Mutex()
    private val deliveryLock = Mutex()
    // 首次读盘和后续提交均在 armLock 内，Android 的进程内缓存不会充当提交凭据。
    private val boundaryState by lazy {
        CourseSurfaceBoundaryState(
            CourseSurface.entries.mapNotNull { surface ->
                readStoredClaim(surface)?.let { surface to it }
            }.toMap(),
            ::commitClaims,
        )
    }
    private var armedAt: Long? = null
    private var armConfirmed = false

    override suspend fun setBoundary(surface: CourseSurface, nextAtMillis: Long?) = armLock.withLock {
        boundaryState.setAndArm(surface, nextAtMillis, ::arm)
    }

    /** 系统时间改变或重启后重新建立 Alarm 和基于相对时间的 Work。 */
    suspend fun restore() = armLock.withLock {
        armConfirmed = false
        arm(currentPlan().nextAtMillis)
    }

    /**
     * 同一批次内独立承接各到期项。各刷新成功后自行提交下一期限，
     * Worker 重试时重新读取仍到期的职责。
     */
    suspend fun deliverDue(refresh: suspend (CourseSurface) -> Boolean): Boolean = deliveryLock.withLock delivery@{
        val due = armLock.withLock {
            val current = boundaryState.claims
            val plan = readSurfaceWakePlan(current.mapValues { it.value.atMillis }, System.currentTimeMillis())
            plan.due.associateWith { current.getValue(it) }
        }
        val completed = coroutineScope {
            due.map { (surface, version) ->
                async {
                    if (armLock.withLock { boundaryState.claims[surface] != version }) return@async true
                    try {
                        val refreshed = refresh(surface)
                        // 成功提交必须推进当前期限。较新的生命周期请求也可以先接过期限。
                        refreshed && armLock.withLock { boundaryState.claims[surface] != version }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        Log.w(TAG, "课程展示刷新失败: ${failure.javaClass.simpleName}")
                        false
                    }
                }
            }.awaitAll().all { it }
        }
        if (!completed) return@delivery false
        armLock.withLock {
            val plan = currentPlan()
            if (plan.due.isNotEmpty()) {
                false
            } else {
                arm(plan.nextAtMillis)
                true
            }
        }
    }

    private fun currentPlan() = readSurfaceWakePlan(
        boundaryState.claims.mapValues { it.value.atMillis }, System.currentTimeMillis(),
    )

    private fun readStoredClaim(surface: CourseSurface): SurfaceBoundaryClaim? {
        val raw = preferences.getString(surface.name, null) ?: return null
        val time = raw.substringBefore(':').toLongOrNull()?.takeIf { it > 0 } ?: return null
        val generation = raw.substringAfter(':', "").takeIf(String::isNotBlank) ?: return null
        return SurfaceBoundaryClaim(time, generation)
    }

    private fun commitClaims(claims: Map<CourseSurface, SurfaceBoundaryClaim>): Boolean {
        val edit = preferences.edit()
        for (surface in CourseSurface.entries) {
            val claim = claims[surface]
            if (claim == null) edit.remove(surface.name)
            else edit.putString(surface.name, "${claim.atMillis}:${claim.generation}")
        }
        // 强制本次编辑产生实际变更，包括上一次提交失败但已从进程内缓存删除期限的情况。
        return edit.putString("write_generation", UUID.randomUUID().toString()).commit()
    }

    private suspend fun arm(target: Long?) {
        if (armConfirmed && target == armedAt) return
        armConfirmed = false
        val manager = alarmManager
        val workManager = WorkManager.getInstance(context)
        if (target == null) {
            pendingIntent(PendingIntent.FLAG_NO_CREATE)?.let {
                manager?.cancel(it)
                it.cancel()
            }
            awaitOperation(workManager.cancelUniqueWork(WATCH_WORK))
            armedAt = null
            armConfirmed = true
            return
        }
        val triggerAt = maxOf(target, System.currentTimeMillis() + 1)
        // 即使精确权限撤销清除了系统 Alarm，一次性 Work 仍能接过同一批次。
        val alarmScheduled = manager != null && runCatching { scheduleAlarm(manager, triggerAt, target) }.isSuccess
        val watchAt = if (alarmScheduled) triggerAt + WATCH_GRACE_MILLIS else triggerAt
        val watch = OneTimeWorkRequestBuilder<CourseSurfaceWatchWorker>()
            .setInputData(workDataOf(INPUT_TARGET to target))
            .setInitialDelay((watchAt - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .build()
        awaitOperation(workManager.enqueueUniqueWork(WATCH_WORK, ExistingWorkPolicy.REPLACE, watch))
        armedAt = target
        armConfirmed = true
    }

    @SuppressLint("ScheduleExactAlarm", "MissingPermission")
    private fun scheduleAlarm(manager: AlarmManager, triggerAt: Long, target: Long) {
        val intent = checkNotNull(pendingIntent(PendingIntent.FLAG_UPDATE_CURRENT, target))
        val canUseExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            runCatching { manager.canScheduleExactAlarms() }.getOrDefault(false)
        AlarmDeliveryStrategy.schedule(canUseExact, triggerAt, object : AlarmOperations {
            override fun setExact(triggerAtMillis: Long) =
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, intent)

            override fun setInexactAllowWhileIdle(triggerAtMillis: Long) =
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, intent)

            override fun setInexact(triggerAtMillis: Long) =
                manager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, intent)
        })
    }

    private fun pendingIntent(flag: Int, target: Long = 0L): PendingIntent? = PendingIntent.getBroadcast(
        context, 0, Intent(context, CourseSurfaceBoundaryReceiver::class.java).apply {
            action = ACTION_WAKE
            putExtra(INPUT_TARGET, target)
        }, flag or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        internal const val ACTION_WAKE = "com.dawncourse.action.COURSE_SURFACES_DUE"
        internal const val INPUT_TARGET = "surface_due_at"
        private const val TAG = "CourseSurfaceBoundary"
        private const val WATCH_WORK = "CourseSurfaceBoundaryWatch"
        private const val WATCH_GRACE_MILLIS = 10 * 60_000L
        private const val ENQUEUE_WAIT_MILLIS = 2_000L

        /** Alarm 和临界补投共用目标期限唯一 Work，终止前确认其 Operation 已落库。 */
        internal suspend fun enqueueDelivery(context: Context, target: Long) {
            val request = OneTimeWorkRequestBuilder<CourseSurfaceDeliveryWorker>().build()
            awaitOperation(WorkManager.getInstance(context).enqueueUniqueWork(
                "CourseSurfaceBoundaryDelivery:$target", ExistingWorkPolicy.KEEP, request,
            ))
        }

        private suspend fun awaitOperation(operation: androidx.work.Operation) {
            check(withTimeoutOrNull(ENQUEUE_WAIT_MILLIS) {
                operation.await()
                true
            } == true) { "课程展示调度操作未确认" }
        }
    }
}

internal data class SurfaceBoundaryClaim(val atMillis: Long, val generation: String)

/** 只向计划和交付公开已落盘的代际，由调用方持有 armLock。 */
internal class CourseSurfaceBoundaryState(
    initialClaims: Map<CourseSurface, SurfaceBoundaryClaim>,
    private val commit: (Map<CourseSurface, SurfaceBoundaryClaim>) -> Boolean,
) {
    var claims: Map<CourseSurface, SurfaceBoundaryClaim> = initialClaims
        private set
    private var writeUnconfirmed = false

    suspend fun setAndArm(surface: CourseSurface, nextAtMillis: Long?, arm: suspend (Long?) -> Unit) {
        val prior = claims[surface]
        if (writeUnconfirmed || prior?.atMillis != nextAtMillis) {
            val next = when {
                nextAtMillis == null -> claims - surface
                prior?.atMillis == nextAtMillis -> claims
                else -> claims + (surface to SurfaceBoundaryClaim(nextAtMillis, UUID.randomUUID().toString()))
            }
            // SharedPreferences 整文件写入，从已确认记录重建，避免附带提交另一用途失败的编辑。
            writeUnconfirmed = true
            check(commit(next)) { "课程展示刷新期限持久化失败" }
            claims = next
            writeUnconfirmed = false
        }
        // 平台安排是独立确认。即使期限已落盘，同值重试也必须再次走 arm。
        arm(claims.values.minOfOrNull { it.atMillis })
    }
}

/** 最近期限负责唤醒；一次唤醒承接所有已经到期的用途。 */
internal data class CourseSurfaceWakePlan(val nextAtMillis: Long?, val due: Set<CourseSurface>)

internal fun readSurfaceWakePlan(deadlines: Map<CourseSurface, Long>, nowMillis: Long) = CourseSurfaceWakePlan(
    nextAtMillis = deadlines.values.minOrNull(),
    due = deadlines.filterValues { it <= nowMillis }.keys,
)

@Module
@InstallIn(SingletonComponent::class)
abstract class CourseSurfaceBoundaryModule {
    @Binds abstract fun bindBoundaryScheduler(implementation: CourseSurfaceBoundaryDispatch): CourseSurfaceBoundaryScheduler
}

/** 收到共享 Alarm 后直接提交到期内容，超时或未完成时持久交接。 */
class CourseSurfaceBoundaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val startedAt = SystemClock.elapsedRealtime()
        if (intent.action != CourseSurfaceBoundaryDispatch.ACTION_WAKE) return
        val target = intent.getLongExtra(CourseSurfaceBoundaryDispatch.INPUT_TARGET, 0L)
        if (target <= 0L) return
        val appContext = context.applicationContext
        val result = goAsync()
        scope.launch {
            ReceiverTaskRunner.run(
                task = {
                    val submitted = try {
                        withTimeoutOrNull(remainingBudget(startedAt, DIRECT_CUTOFF_MILLIS)) {
                            EntryPointAccessors.fromApplication(appContext, CourseSurfaceEntryPoint::class.java)
                                .courseSurfaceDelivery().deliver()
                        } == true
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        Log.w("CourseSurfaceBoundary", "边界首投异常: ${failure.javaClass.simpleName}")
                        false
                    }
                    if (!submitted) {
                        val handedOff = withTimeoutOrNull(remainingBudget(startedAt, RECEIVER_CUTOFF_MILLIS)) {
                            CourseSurfaceBoundaryDispatch.enqueueDelivery(appContext, target)
                            true
                        } == true
                        if (!handedOff) Log.w("CourseSurfaceBoundary", "边界补投入队未确认")
                    }
                },
                onFailureType = { Log.w("CourseSurfaceBoundary", "课程展示边界入队未确认: $it") },
                finish = result::finish,
            )
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val DIRECT_CUTOFF_MILLIS = 6_000L
        const val RECEIVER_CUTOFF_MILLIS = 8_500L

        fun remainingBudget(startedAt: Long, cutoff: Long): Long =
            (cutoff - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(0L)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CourseSurfaceEntryPoint {
    fun courseSurfaceDelivery(): CourseSurfaceDelivery
    fun courseSurfaceBoundaryDispatch(): CourseSurfaceBoundaryDispatch
}

/** 一次性 Work 弥补 Alarm 遗失或广播入队失败。 */
class CourseSurfaceWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val target = inputData.getLong(CourseSurfaceBoundaryDispatch.INPUT_TARGET, 0L)
        if (target > 0L) CourseSurfaceBoundaryDispatch.enqueueDelivery(applicationContext, target)
        Result.success()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        Result.retry()
    }
}

/** 两个展示面共用交付批次，各自获取当前真实课表及下一期限。 */
class CourseSurfaceDelivery @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatch: CourseSurfaceBoundaryDispatch,
    private val status: CourseStatusSurface,
) {
    suspend fun deliver(): Boolean = dispatch.deliverDue { surface ->
        when (surface) {
            CourseSurface.WIDGET -> WidgetSyncManager.refreshDueBoundary(context)
            CourseSurface.STATUS_NOTIFICATION -> status.refresh()
        }
    }
}

@HiltWorker
class CourseSurfaceDeliveryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val delivery: CourseSurfaceDelivery,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        if (delivery.deliver()) Result.success() else Result.retry()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        Result.retry()
    }
}
