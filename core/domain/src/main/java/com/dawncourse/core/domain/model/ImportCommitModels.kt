package com.dawncourse.core.domain.model

/**
 * 导入数据的明确落点。
 *
 * 导入任务启动时即捕获该值，后续切换活动课表不会改变本次提交的归属。
 */
sealed interface ImportDestination {
    /** 在指定课表中新建并激活一个学期。 */
    data class NewSemester(val profileId: Long) : ImportDestination

    /** 新建独立课表及其首学期。 */
    data object NewProfile : ImportDestination

    /** 覆盖指定课表内的指定学期，绝不影响其他学期。 */
    data class OverwriteSemester(
        val profileId: Long,
        val semesterId: Long,
    ) : ImportDestination
}

/**
 * 一次导入提交的不可变输入。
 *
 * 课程的 [Course.semesterId] 会在数据层按 [destination] 重写，调用方提供的旧值不具备写入权限。
 */
data class ImportCommitRequest(
    val destination: ImportDestination,
    val semester: NewSemesterSpec,
    val courses: List<Course>,
    /** 仅 [ImportDestination.NewProfile] 使用，不能为空。 */
    val newProfileName: String? = null,
    /** 网络自动更新固定的来源绑定；普通导入保持为空。 */
    val expectedSourceBindingId: String? = null,
    /** 新学期独立作息；空列表表示待配置，null 表示沿用现有全局作息。 */
    val initialSectionTimes: List<SectionTime>? = null,
)

/** 覆盖前向前台展示的量化影响，不包含任何凭据内容。 */
data class ImportCommitImpact(
    val destination: ImportDestination,
    val profileName: String,
    val semesterName: String,
    val coursesToReplace: Int,
)

/** 导入事务的结构化结果，避免 UI 依赖异常文本判断是否已写入。 */
sealed interface ImportCommitResult {
    data class Success(
        val activeContext: ActiveTimetableContext,
        val committedCourseCount: Int,
        /** 可交还同一仓库撤销。后台更新不会生成可撤销的用户批次。 */
        val batchId: String? = null,
    ) : ImportCommitResult

    data class Rejected(val reason: String) : ImportCommitResult

    /** Room 已提交但选择写入与补偿均失败，调用方必须进入恢复处理，绝不能当作普通拒绝。 */
    data class Inconsistent(val reason: String) : ImportCommitResult
}

/** 对已有学期做选择性合并或明确确认的替换。新增课表沿用 NewProfile 目标。 */
enum class ImportApplyMode { MERGE, REPLACE }

/** 预览中的具体变更。id 只在本次预览内有效。 */
data class ImportCourseChange(
    val id: Int,
    val before: Course?,
    val after: Course?,
)

/** 按预览快照提交。修订由数据层复核，调用方原样传回。 */
data class ImportChangePreview(
    val request: ImportCommitRequest,
    val mode: ImportApplyMode,
    val revision: String,
    val changes: List<ImportCourseChange>,
)

/** 已提交批次的实际归属及预览时的撤销资格。 */
data class ImportUndoPreview(
    /** 确认时原样交回，防止撤销在预览之后提交的另一批导入。 */
    val batchId: String,
    val profileName: String,
    val semesterName: String,
    /** 目标仍与提交后的状态一致，且满足该批次的选择约束。 */
    val canUndo: Boolean,
)

/** 可安全撤销的提交结果。不同的后续修改会阻止撤销。 */
sealed interface ImportChangeResult {
    data class Committed(val batchId: String, val changedCourseCount: Int) : ImportChangeResult
    data object NoChanges : ImportChangeResult
    data class Rejected(val reason: String) : ImportChangeResult
}
