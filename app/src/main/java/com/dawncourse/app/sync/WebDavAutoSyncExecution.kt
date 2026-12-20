package com.dawncourse.app.sync

import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import kotlinx.coroutines.CancellationException

/** WebDAV 自动同步 Worker 可返回的最小外层结果。 */
internal enum class WebDavAutoSyncOutcome {
    /** 正常结束且无需系统重试。 */
    SUCCESS,

    /** 临时失败，交给 WorkManager 重试。 */
    RETRY,

    /** 本次上传未完成，需要用户恢复数据或账号配置。 */
    FAILURE,
}

/** Worker 根据当前持久化设置及选定的网络准备一次上传。 */
internal sealed interface WebDavAutoSyncAvailability {
    /** 用户已关闭自动备份。 */
    data object Disabled : WebDavAutoSyncAvailability
    /** 当前默认网络不满足 Wi-Fi 限制。 */
    data object AwaitingWifi : WebDavAutoSyncAvailability
    /** 此次上传携带准备阶段选定的传输策略。 */
    class Ready(val upload: suspend () -> WebDavSyncResult) : WebDavAutoSyncAvailability
}

/** WebDAV 自动同步的纯 Kotlin 外层执行边界。 */
internal object WebDavAutoSyncExecution {
    /**
     * 覆盖 readiness、设置读取和上传三个阶段。
     *
     * @param readiness 获取数据库可操作状态。
     * @param availability 读取当前设置并准备符合网络约束的非强制上传。
     */
    suspend fun execute(
        readiness: suspend () -> OperationalDataReadiness,
        availability: suspend () -> WebDavAutoSyncAvailability,
    ): WebDavAutoSyncOutcome = try {
        when (readiness()) {
            // 每次有限等待后的 STARTING 仍可恢复；固定日期任务也必须保留上传责任。
            OperationalDataReadiness.STARTING -> WebDavAutoSyncOutcome.RETRY
            OperationalDataReadiness.RECOVERY_REQUIRED -> WebDavAutoSyncOutcome.FAILURE
            OperationalDataReadiness.READY -> when (val attempt = availability()) {
                WebDavAutoSyncAvailability.Disabled -> WebDavAutoSyncOutcome.SUCCESS
                // 即使固定日期已到，没有 Wi-Fi 也应保留这次上传责任。
                WebDavAutoSyncAvailability.AwaitingWifi -> WebDavAutoSyncOutcome.RETRY
                is WebDavAutoSyncAvailability.Ready -> {
                    val result = attempt.upload()
                    when {
                        result.success -> WebDavAutoSyncOutcome.SUCCESS
                        result.code == SyncErrorCode.NO_CREDENTIALS || result.code == SyncErrorCode.AUTH_FAILED ->
                            WebDavAutoSyncOutcome.FAILURE
                        else -> WebDavAutoSyncOutcome.RETRY
                    }
                }
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        WebDavAutoSyncOutcome.RETRY
    }
}
