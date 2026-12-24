package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import java.time.LocalDate
import java.time.ZoneId

/** 从已核对归属的学期读取一份可用于分享、调度及忙闲计算的时间快照。 */
interface ScheduleSnapshotRepository {
    /** 设备时区与全局作息是本次读取的输入，旧规则按需继承。 */
    suspend fun readSnapshot(
        scope: ScheduleScope,
        firstDate: LocalDate,
        lastDate: LocalDate,
        deviceZoneId: ZoneId,
        fallbackSectionTimes: List<SectionTime>,
    ): Result<ScheduleSnapshot>

    /**
     * 在业务写入门禁内核对已提交的作用域修订及快照使用的 [fallbackSectionTimes]，再执行同步短操作。
     * 任一证明过期时返回 [ScheduleRevisionClaim.Stale]，调用方可重读快照并重新核对触发条件。
     * 存储和门禁故障仍返回失败。
     * [claim] 在 Room 事务外执行，须避免等待、重入业务门禁及耗时副作用。
     */
    suspend fun <T> claimAtRevision(
        scope: ScheduleScope,
        revision: ScopeRevision,
        fallbackSectionTimes: List<SectionTime>,
        claim: () -> T,
    ): Result<ScheduleRevisionClaim<T>>
}

sealed interface ScheduleRevisionClaim<out T> {
    data class Current<T>(val value: T) : ScheduleRevisionClaim<T>
    data object Stale : ScheduleRevisionClaim<Nothing>
}

/** 按作用域合并的持久化失效信号，消费者可在进程重启后继续对账。 */
interface ScheduleOutboxRepository {
    /**
     * 使用持久的 [consumer] 名称可独立读取和确认。空名称参数表示聚合通道，聚合消费者
     * 须在全部效果成功后才确认。命名通道可读到聚合通道已经确认的最新修订。
     */
    suspend fun pendingChanges(limit: Int, consumer: String? = null): Result<List<PendingScheduleChange>>

    /**
     * 仅在删除标记和修订都匹配时执行删除效果，否则返回 [ScheduleRevisionClaim.Stale]。
     *
     * [claim] 在 Room 查询结束后、业务写入门禁释放前同步执行。调用方须先取得自身的串行锁，
     * 回调不得重入业务门禁。读取或效果失败保留待处理状态，协程取消继续传播。
     */
    suspend fun claimDeletion(
        change: PendingScheduleChange,
        claim: () -> Unit,
    ): Result<ScheduleRevisionClaim<Unit>>

    /** 只确认当前修订。版本过期或已确认时返回 false；副作用应始终在调用前幂等执行。 */
    suspend fun acknowledge(change: PendingScheduleChange, consumer: String? = null): Result<Boolean>

    /**
     * 用于设备时区和旧全局作息变更。空作用域表示所有仍存在的学期。
     * 已不存在的指定作用域无需新增修订，已有删除事件仍由消费者处理。数据库失败继续返回失败。
     */
    suspend fun requestReconciliation(scope: ScheduleScope? = null): Result<Unit>
}
