package com.dawncourse.feature.widget.worker

import androidx.work.ExistingWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 最后一个实例的清理需要确定的系统拓扑。 */
internal enum class WidgetRestorePlan { REFRESH, CLEANUP, RETRY_QUERY }

/** 恢复态与普通启动各自复用同类有界 Worker；KEEP 只合并相同用途的任务。 */
internal enum class WidgetRetryWork(val uniqueName: String) {
    STARTUP(WidgetSyncManager.STARTUP_RETRY_WORK_NAME),
    RECOVERY("DawnWidgetRecoveryRetryWork");

    fun <T> enqueue(submit: (String, ExistingWorkPolicy) -> T): T =
        submit(uniqueName, WidgetSyncManager.STARTUP_RETRY_WORK_POLICY)
}

/**
 * Widget 系统事件恢复策略。
 */
internal object WidgetRestorePolicy {

    /**
     * 根据 Widget 实例存在性生成唯一的恢复动作计划。
     *
     * @param hasWidget 系统已确认的实例存在性；null 表示查询失败。
     */
    fun planFor(hasWidget: Boolean?): WidgetRestorePlan = when (hasWidget) {
        true -> WidgetRestorePlan.REFRESH
        false -> WidgetRestorePlan.CLEANUP
        null -> WidgetRestorePlan.RETRY_QUERY
    }
}

/** 普通宿主或前台刷新可能没有共享期限，退出前须确认已有的有界重投已入队。 */
internal suspend fun refreshWidgetOrEnqueueStartupRetry(
    refresh: suspend () -> Boolean,
    enqueueStartupRetry: suspend () -> Unit,
) {
    if (!refresh()) enqueueStartupRetry()
}

/** 宿主暂时失去部分绑定时，仍尝试已确认的实例；上游据结果持久化重试。 */
internal suspend fun <T : Any> requestEachWidgetUpdate(
    targets: Collection<T?>,
    update: suspend (T) -> Unit,
    onFailure: (Exception) -> Unit,
): Boolean {
    val coroutineContext = currentCoroutineContext()
    var complete = targets.isNotEmpty()
    for (target in targets) {
        coroutineContext.ensureActive()
        if (target == null) {
            complete = false
            continue
        }
        try {
            update(target)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            onFailure(failure)
            complete = false
        }
    }
    coroutineContext.ensureActive()
    return complete
}
