package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.SharedScheduleImportPreview
import com.dawncourse.core.domain.model.SharedScheduleImportRequest
import com.dawncourse.core.domain.model.SharedScheduleImportResult

/** Transfer 适配层到本地预览、入库与撤销的领域入口。 */
interface SharedScheduleImportRepository {
    suspend fun preview(request: SharedScheduleImportRequest): Result<SharedScheduleImportPreview>

    /** 显式覆盖必须同时交回复核预览和二次确认。 */
    suspend fun commit(preview: SharedScheduleImportPreview, confirmOverwrite: Boolean = false): Result<SharedScheduleImportResult>

    /** 使用已提交结果中的 batchId 走统一的导入撤销。 */
    suspend fun undo(batchId: String): ImportChangeResult
}
