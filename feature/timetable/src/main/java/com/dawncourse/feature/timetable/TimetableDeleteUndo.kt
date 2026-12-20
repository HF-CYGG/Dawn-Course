package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.repository.CourseRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 在主线程上记录当前课表可撤销的删除快照。存储校验仍由课程仓库的原子事务完成。 */
internal class TimetableDeleteUndo {
    /** 同一作用域切走再切回时生成新的实例，旧的异步提交结果不能重新挂到新页面。 */
    class ActiveScope(val scope: CourseAdjustmentScope)

    /** 实例身份就是这次删除的动作键，即使课程数量或作用域相同也能独立处理。 */
    class Batch(
        val activeScope: ActiveScope,
        val snapshot: CourseRepository.DeletedCoursesSnapshot,
    )

    var activeScope: ActiveScope? = null
        private set

    private val pending = MutableStateFlow<List<Batch>>(emptyList())
    val batches = pending.asStateFlow()

    fun updateScope(scope: CourseAdjustmentScope?) {
        if (activeScope?.scope == scope) return
        activeScope = scope?.let(::ActiveScope)
        pending.value = emptyList()
    }

    fun record(origin: ActiveScope, snapshot: CourseRepository.DeletedCoursesSnapshot): Batch? {
        if (origin !== activeScope || snapshot.profileUuid != origin.scope.profileUuid) return null
        val batch = Batch(origin, snapshot)
        pending.value = (pending.value + batch).takeLast(5)
        return batch
    }

    /** 在发起事务前一次性认领指定快照，避免重复点击或旧提示恢复其它批次。 */
    fun take(batch: Batch): CourseRepository.DeletedCoursesSnapshot? {
        if (batch.activeScope !== activeScope || batch !in pending.value) return null
        discard(batch)
        return batch.snapshot
    }

    fun discard(batch: Batch) {
        pending.value = pending.value - batch
    }
}
