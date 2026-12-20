package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.ImportCommitImpact
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportUndoPreview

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

    /**
     * 按本次预览的变更 ID 提交，空选择无变化。
     *
     * @param isCurrent 首次写入前的准入检查。实现可在事务线程调用，检查必须线程安全、
     * 非阻塞，且只读取请求的生命周期状态。返回 `false` 时拒绝整批，写入开始后完整提交。
     */
    suspend fun commitChanges(
        preview: ImportChangePreview,
        selectedChangeIds: Set<Int>,
        isCurrent: () -> Boolean = { true },
    ): ImportChangeResult

    /**
     * 读取指定持久批次的当前归属和撤销资格。
     * 批次不存在时成功返回 `null`，读取或归属校验失败时返回失败。
     */
    suspend fun previewUndo(batchId: String): Result<ImportUndoPreview?>

    /** 只在持久化批次的提交后状态仍匹配时还原该批次。 */
    suspend fun undo(batchId: String): ImportChangeResult
}
