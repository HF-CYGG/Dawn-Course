package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.repository.EduFingerprintRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 公开指纹沿用 APK 识别能力，可从静态快照补充限域规则。 */
@Singleton
class EduFingerprintRepositoryImpl @Inject constructor(
    private val releases: StaticAndroidReleaseRepository,
) : EduFingerprintRepository {
    override suspend fun getCatalog(): EduFingerprintCatalog? = withContext(Dispatchers.IO) {
        val bundled = releases.bundledFingerprints ?: return@withContext null
        val signed = releases.read(automatic = true).release?.fingerprints
        projectStaticFingerprints(bundled, signed)
    }
}
