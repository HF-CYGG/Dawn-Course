package com.dawncourse.app.schedule

import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.repository.ScheduleOutboxRepository

/** 旧 alarm 的 scope 只影响处理顺序，缺失目标和 tombstone 都不能屏蔽其它修订。 */
internal fun List<PendingScheduleChange>.prioritizeScheduleScope(scope: ScheduleScope?): List<PendingScheduleChange> =
    if (scope == null) this else sortedBy { it.scope != scope }

/** 已确认的页保留其进度，连续编辑时将其余页交给 WorkManager 的下一次执行。 */
internal suspend fun consumeScheduleChangePages(
    repository: ScheduleOutboxRepository,
    consumer: String,
    priority: ScheduleScope?,
    effect: suspend (List<PendingScheduleChange>) -> Unit,
): Boolean {
    val pageSize = 32
    repeat(4) {
        val changes = repository.pendingChanges(pageSize, consumer).getOrThrow().prioritizeScheduleScope(priority)
        if (changes.isEmpty()) return true
        effect(changes)
        val acknowledgments = changes.map { repository.acknowledge(it, consumer).getOrThrow() }
        if (!acknowledgments.all { it }) return false
        if (changes.size < pageSize) return true
    }
    return false
}
