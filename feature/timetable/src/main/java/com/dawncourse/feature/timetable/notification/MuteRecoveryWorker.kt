package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.model.TriggerUriCodec
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 专用静音恢复 Worker 的严格输入协议。 */
object MuteRecoveryWorkerInputPolicy {
    /** Work Data 中完整 TriggerKey URI 的键名。 */
    const val INPUT_TRIGGER_URI = "trigger_uri"
    internal const val INPUT_GENERATION = "generation"

    /** 只允许 UNMUTE Key 进入恢复 Worker。 */
    fun createInputData(key: TriggerKey, generation: UUID? = null): Data {
        require(key.kind == TriggerKind.UNMUTE) { "静音恢复 Worker 只接受 UNMUTE Key" }
        return if (generation == null) {
            workDataOf(INPUT_TRIGGER_URI to TriggerUriCodec.encode(key))
        } else {
            workDataOf(INPUT_TRIGGER_URI to TriggerUriCodec.encode(key), INPUT_GENERATION to generation.toString())
        }
    }

    /** 解码时同时验证类型和规范编码，拒绝宽松等价 URI。 */
    fun decode(data: Data): TriggerKey? {
        val raw = data.getString(INPUT_TRIGGER_URI) ?: return null
        if (INPUT_GENERATION in data.keyValueMap &&
            data.getString(INPUT_GENERATION)?.let(::decodeMuteGeneration) == null
        ) return null
        val key = TriggerUriCodec.decode(raw)
            ?.takeIf { value -> value.kind == TriggerKind.UNMUTE }
            ?: return null
        return key.takeIf { value -> TriggerUriCodec.encode(value) == raw }
    }
}

/** UI、Receiver 与 Worker 共用的持久恢复任务调度边界。 */
interface MuteRecoveryWorkScheduler {
    /** C 的课表对账继续使用稳定 Key，由调度器选择当前持久会话。 */
    suspend fun enqueueAt(key: TriggerKey, runAt: Instant): Boolean

    /** 按会话代际和持久截止时间提交，改期可以建立新的唯一 Work。 */
    suspend fun enqueueFor(plan: MuteRecoveryWorkPlan): Boolean
}

/** 使用唯一任务和 KEEP 补齐恢复入口，避免重置在途 Worker 的退避。 */
@Singleton
class WorkManagerMuteRecoveryScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val persistence: MuteSessionPersistence,
) : MuteRecoveryWorkScheduler {
    override suspend fun enqueueAt(key: TriggerKey, runAt: Instant): Boolean {
        val current = persistence.record(key)?.takeIf { it.ownsRecovery } ?: return true
        return enqueueFor(current.recoveryWorkPlan(current.recoveryAt ?: runAt))
    }

    override suspend fun enqueueFor(plan: MuteRecoveryWorkPlan): Boolean {
        val delayMillis = calculateDelayMillis(Instant.now(), plan.runAt)
        val builder = OneTimeWorkRequestBuilder<MuteRecoveryWorker>()
            .setInputData(MuteRecoveryWorkerInputPolicy.createInputData(plan.key, plan.generation))
        if (delayMillis > 0) builder.setInitialDelay(delayMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
        val operation = WorkManager.getInstance(context).enqueueUniqueWork(
            plan.uniqueWorkName,
            ExistingWorkPolicy.KEEP,
            builder.build(),
        )
        return awaitWorkManagerOperation(operation)
    }

    companion object {
        internal fun recoveryDelayMinutes(attempt: Int): Long =
            MuteSessionCoordinator.recoveryDelaySeconds(attempt) / 60

        /** 保留无期限旧记录的任务名，同一会话的新截止时间使用独立任务名。不得写入日志。 */
        internal fun workName(key: TriggerKey, generation: UUID? = null, deadline: Instant? = null): String =
            buildString {
                append("MuteRecovery:").append(TriggerUriCodec.encode(key))
                if (generation != null) append(':').append(generation)
                if (deadline != null) append(":due:").append(deadline.toEpochMilli())
            }

        /** 过去时刻立即执行，未来时刻使用非负延迟。 */
        internal fun calculateDelayMillis(now: Instant, runAt: Instant): Long =
            Duration.between(now, runAt).toMillis().coerceAtLeast(0L)
    }
}

/** 完成回调直接执行，内部只读取已经完成的 Future，不阻塞调用线程。 */
private val workManagerOperationExecutor = Executor { command -> command.run() }

/** 把 WorkManager Operation.result 转换为可取消的非阻塞挂起结果。 */
internal suspend fun awaitWorkManagerOperation(operation: Operation): Boolean {
    val future = operation.result
    return awaitEnqueueCompletion { complete ->
        future.addListener(
            {
                complete(runCatching { future.get(); true }.getOrDefault(false))
            },
            workManagerOperationExecutor
        )
    }
}

/** 可由 JVM fake 驱动的异步入队完成适配器。 */
internal suspend fun awaitEnqueueCompletion(
    register: (((Boolean) -> Unit) -> Unit)
): Boolean = suspendCancellableCoroutine { continuation ->
    register { success ->
        if (continuation.isActive) continuation.resume(success)
    }
}

/**
 * 只恢复一个持久 Key 的专用 Worker；不读取触发器注册表，也不触发每日全量 reconcile。
 */
@HiltWorker
class MuteRecoveryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val silenceHelper: SilenceHelper,
    private val coordinator: MuteSessionCoordinator,
    private val notificationHelper: MuteRecoveryNotificationHelper
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val key = MuteRecoveryWorkerInputPolicy.decode(inputData) ?: return Result.failure()
        val generation = inputData.getString(MuteRecoveryWorkerInputPolicy.INPUT_GENERATION)
            ?.let(::decodeMuteGeneration)
        return try {
            when (silenceHelper.unmuteOwnedSession(applicationContext, key, generation)) {
                is MuteRecoveryOutcome.NotDue -> Result.retry()
                is MuteRecoveryOutcome.RetryRequired -> {
                    // 同一持久 Work 由 WorkManager 退避重试；显式状态保证第三次后必然收敛为 success。
                    Result.retry()
                }
                MuteRecoveryOutcome.Exhausted -> {
                    notificationHelper.refreshForCurrentState()
                    Result.success()
                }
                MuteRecoveryOutcome.Recovered,
                MuteRecoveryOutcome.ResponsibilityReleased -> {
                    notificationHelper.refreshForCurrentState()
                    Result.success()
                }
                MuteRecoveryOutcome.NoAction -> Result.success()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.e(TAG, "静音恢复 Worker 处理失败: ${failure.javaClass.simpleName}")
            // 基础设施异常只推进同一代且已到期的责任。
            try {
                when (coordinator.recordWorkerFailure(key, generation, Instant.now())) {
                    is MuteRecoveryOutcome.RetryRequired, is MuteRecoveryOutcome.NotDue -> Result.retry()
                    MuteRecoveryOutcome.Exhausted,
                    MuteRecoveryOutcome.NoAction -> {
                        notificationHelper.refreshForCurrentState()
                        Result.success()
                    }
                    MuteRecoveryOutcome.Recovered,
                    MuteRecoveryOutcome.ResponsibilityReleased -> Result.retry()
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (persistenceFailure: Exception) {
                Log.e(TAG, "静音恢复失败次数持久化失败: ${persistenceFailure.javaClass.simpleName}")
                Result.retry()
            }
        }
    }

    private companion object {
        /** 日志标签不包含 TriggerKey 或课程数据。 */
        const val TAG = "MuteRecoveryWorker"
    }
}
