package com.dawncourse.core.domain.model

import java.time.LocalDate
import java.time.ZoneId

/** 学期 ID 必须与拥有它的课表 UUID 一起使用。 */
data class ScheduleScope(val profileUuid: String, val semesterId: Long)

/** 同一代内的修订随写入增长，作用域重建后使用新代际。 */
data class ScopeRevision(val generation: String, val revision: Long)

/** 将现有课次标识绑定到产生它的课表与数据代际。 */
data class ScopedCourseOccurrenceId(
    val scope: ScheduleScope,
    val generation: String,
    val occurrenceId: CourseOccurrenceId,
)

/** 在指定闭日期范围内，以同一份学期、作息和课程输入计算出的只读课表。 */
data class ScheduleSnapshot(
    val scope: ScheduleScope,
    val revision: ScopeRevision,
    val semester: Semester,
    val courses: List<Course>,
    val policy: CourseCalendarPolicy,
    val effectiveZoneId: ZoneId,
    val fallbackSectionTimes: List<SectionTime>,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    val occurrences: List<CourseOccurrence>,
) {
    /** 移课仍引用原课次，恢复或重建作用域后旧引用失效。 */
    fun referenceTo(id: CourseOccurrenceId): ScopedCourseOccurrenceId =
        ScopedCourseOccurrenceId(scope, revision.generation, id)
}

/** 可重复读取的对账信号。删除时同样交付，按最新状态重建或撤销外部结果。 */
data class PendingScheduleChange(
    val scope: ScheduleScope,
    val revision: ScopeRevision,
    val deleted: Boolean,
) {
    /** 传给同一消费者的副作用，用于处理执行成功但确认前进程退出的窗口。 */
    val idempotencyKey: String get() = "${revision.generation}/${revision.revision}"
}
