package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.repository.EduFingerprintRepository
import javax.inject.Inject

/** 获取当前设备可用的教务识别目录。 */
class GetEduFingerprintCatalogUseCase @Inject constructor(private val repository: EduFingerprintRepository) {
    suspend operator fun invoke(): EduFingerprintCatalog? = repository.getCatalog()
}
