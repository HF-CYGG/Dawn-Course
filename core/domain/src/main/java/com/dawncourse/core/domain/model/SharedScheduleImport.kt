package com.dawncourse.core.domain.model

import com.dawncourse.core.domain.availability.AvailabilityProfile
import java.time.LocalDate
import java.util.UUID

/** 已通过交换协议校验、等待本地预览或确认的一个共享包。 */
data class SharedScheduleImportRequest(
    val packageId: UUID,
    val payloadSha256: String,
    val destination: SharedImportDestination,
    val payload: SharedImportPayload,
)

/** 指向用户明确选择的本地目标，独立于当前活动课表。 */
sealed interface SharedImportDestination {
    data class NewProfile(val name: String) : SharedImportDestination
    data class NewSemester(val profileId: Long, val profileUuid: String) : SharedImportDestination
    data class ExistingSemester(val scope: ScheduleScope, val strategy: SharedSemesterStrategy) : SharedImportDestination
    data object OfflineComparison : SharedImportDestination
}

/** 已有学期的三种操作都有各自的预览。 */
enum class SharedSemesterStrategy { MERGE_SELECTED_COURSES, APPLY_SCHOOL_SCHEDULE, OVERWRITE_SEMESTER }

/** 可由 Transfer 按语言展示的目标校验结果。 */
enum class SharedImportTargetIssue { CALENDAR_OUTSIDE_TERM, CALENDAR_CONFLICT, RECEIPT_EXPIRED }

class SharedImportTargetException(val issue: SharedImportTargetIssue, val date: LocalDate? = null) :
    IllegalArgumentException(when (issue) {
        SharedImportTargetIssue.CALENDAR_OUTSIDE_TERM -> "共享日期规则超出目标学期的有效范围"
        SharedImportTargetIssue.CALENDAR_CONFLICT -> "共享日期规则与目标学期已有规则冲突"
        SharedImportTargetIssue.RECEIPT_EXPIRED -> "原导入回执已失效，请重新预览或选择导入目标"
    })

/** 可导入的交换内容。忙闲信息仅交还离线比对。 */
sealed interface SharedImportPayload {
    data class Timetable(val schedule: SharedScheduleContents) : SharedImportPayload
    /** v1 选课包仍携带作息和日期规则，沿用原有导入行为。 */
    data class SelectedCourses(val schedule: SharedScheduleContents) : SharedImportPayload
    /** v2 仅课程只能新建或合并，结构中没有可写入的作息与日期规则。 */
    data class CoursesOnly(
        val semesterName: String,
        /** 建学期使用收件设备的本地日期，此值不参与已有学期的合并。 */
        val startDate: LocalDate,
        val weekCount: Int,
        val courses: List<SharedCourseEntry>,
    ) : SharedImportPayload
    data class SchoolConfig(val semester: NewSemesterSpec, val policy: CourseCalendarPolicy) : SharedImportPayload
    data class Availability(val profile: AvailabilityProfile) : SharedImportPayload
}

/** 日期规则与包内课程引用，政策中的 occurrenceOverrides 必须为空。 */
data class SharedScheduleContents(
    val semester: NewSemesterSpec,
    val policy: CourseCalendarPolicy,
    val courses: List<SharedCourseEntry>,
    val occurrenceOverrides: List<SharedOccurrenceRule> = emptyList(),
)

/** [key] 只在该共享包内有意义，候选课程携带的本地 ID 由数据层丢弃。 */
data class SharedCourseEntry(val key: String, val course: Course)

/** [courseKey] 确定目标课程，[override] 的 id 为包内规则键，courseId 会被重写。 */
data class SharedOccurrenceRule(val courseKey: String, val override: CourseOccurrenceOverride)

/** 接回仓库返回的完整预览，修改目标或课程选择后须重新生成。 */
data class SharedScheduleImportPreview(
    val request: SharedScheduleImportRequest,
    val targetRevision: ScopeRevision?,
    val token: String,
    val coursesToAdd: Int,
    val coursesToRemove: Int,
    val requiresOverwriteConfirmation: Boolean,
    val priorImport: SharedScheduleImportResult.Applied? = null,
    val schoolTeachingDayOverrides: List<TeachingDayOverride> = emptyList(),
)

/** 入库结果包含撤销批次，忙闲结果仅包含离线视图所需的数据。 */
sealed interface SharedScheduleImportResult {
    data class Applied(
        val scope: ScheduleScope,
        val addedCourseCount: Int,
        val removedCourseCount: Int,
        val batchId: String,
        val reusedReceipt: Boolean,
    ) : SharedScheduleImportResult

    data class OpenAvailability(val profile: AvailabilityProfile) : SharedScheduleImportResult
}
