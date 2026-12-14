package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.ImportCommitImpact
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult

/** 导入候选写入 Operational Model 的唯一事务入口。 */
interface ImportCommitRepository {
    /** 为覆盖操作读取精确影响；目标无效时返回拒绝结果。 */
    suspend fun preview(request: ImportCommitRequest): Result<ImportCommitImpact>

    /** 校验目标后单次事务写入 Profile、Semester 与 Course。 */
    suspend fun commit(request: ImportCommitRequest): ImportCommitResult

    /** 在目标快照上生成导入差异。在已有学期使用 OverwriteSemester 指定目标。 */
    suspend fun previewChanges(
        request: ImportCommitRequest,
        mode: ImportApplyMode,
    ): Result<ImportChangePreview>

    /** 按本次预览的变更 ID 提交，空选择无变化。 */
    suspend fun commitChanges(preview: ImportChangePreview, selectedChangeIds: Set<Int>): ImportChangeResult

    /** 只在持久化批次的提交后状态仍匹配时还原该批次。 */
    suspend fun undo(batchId: String): ImportChangeResult
}
