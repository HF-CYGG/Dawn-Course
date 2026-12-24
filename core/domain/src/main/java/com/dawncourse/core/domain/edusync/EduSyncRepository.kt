package com.dawncourse.core.domain.edusync

import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SyncProviderType
import kotlinx.coroutines.flow.Flow

/** 供设置入口、前台授权、Worker 和通知对账使用的统一教务数据接口。 */
interface EduSyncRepository {
    /** 观察当前活动课表、学期与教务类型已有的绑定；离开作用域或未绑定时返回空。 */
    fun observeActiveTarget(scope: ScheduleScope, provider: SyncProviderType): Flow<EduSyncTarget?>

    /** 用户在已授权入口明确选定远端学期时，保存当前作用域和绑定的对应关系。 */
    suspend fun pinRemoteTerm(target: EduSyncTarget, remoteTermKey: String): Result<Unit>

    suspend fun enqueue(target: EduSyncTarget, mode: EduSyncMode): Result<EduSyncRun>
    suspend fun readRun(runId: String): EduSyncRun?
    suspend fun verifyFetchLease(runId: String): Result<EduSyncRun>

    /** 最新记录优先。读取时发现审阅已失效，就在返回值标记过期，保留持久历史。 */
    fun observeHistory(target: EduSyncTarget): Flow<List<EduSyncRun>>

    /** 可见阶段只沿状态机更新；访问网络与解析由适配器在事务外完成。 */
    suspend fun reportStage(runId: String, stage: EduSyncState): Result<EduSyncRun>

    /** 经过预校验的返回结果在重新复核固定目标后才进入更新或审阅。 */
    suspend fun acceptSnapshot(runId: String, snapshot: EduSyncRemoteSnapshot): Result<EduSyncRun>
    suspend fun readReview(runId: String): Result<EduSyncReview>
    suspend fun applyReview(runId: String, decisions: Map<String, EduSyncReviewDecision>): Result<EduSyncRun>
    suspend fun resumeCommit(runId: String): Result<EduSyncRun>

    /** 读取可恢复的通知任务。处理方在投递前仍须调用 [verifyEffectLease] 校验同一 runId。 */
    suspend fun pendingNotificationRunIds(limit: Int): Result<List<String>>
    suspend fun verifyEffectLease(runId: String): Result<EduSyncRun>

    /** App 在下游对账实际完成后确认，重复确认使用同一个 runId。 */
    suspend fun acknowledgeEffects(runId: String): Result<EduSyncRun>
}

/** App 只注册通过独立验收的授权适配器。后台队列只保存 runId。 */
interface EduSyncAuthorizedProvider {
    val provider: com.dawncourse.core.domain.model.SyncProviderType
    suspend fun fetch(run: EduSyncRun): EduSyncFetchResult
}

sealed interface EduSyncFetchResult {
    data class Complete(val snapshot: EduSyncRemoteSnapshot) : EduSyncFetchResult
    data class Unavailable(val stage: EduSyncState) : EduSyncFetchResult
}
