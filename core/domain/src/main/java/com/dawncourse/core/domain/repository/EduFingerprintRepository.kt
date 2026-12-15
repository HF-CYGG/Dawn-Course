package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.EduFingerprintCatalog

/** 公开识别规则快照。缺少可用的签名目录时返回随包规则。 */
interface EduFingerprintRepository {
    suspend fun getCatalog(): EduFingerprintCatalog?
}
