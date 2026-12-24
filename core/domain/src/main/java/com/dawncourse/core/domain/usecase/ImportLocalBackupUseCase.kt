package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.LocalBackupResult
import com.dawncourse.core.domain.repository.LocalBackupRepository
import javax.inject.Inject

/**
 * 导入本地备份用例
 *
 * 将还原逻辑封装为可测试的业务用例，供 UI 触发。
 */
class ImportLocalBackupUseCase @Inject constructor(
    private val repository: LocalBackupRepository
) {
    /**
     * 执行还原
     *
     * @param uri SAF 返回的文件 URI 字符串
     * @param mode 用户确认的覆盖范围
     * @param expectedDigest 已预览文件的摘要
     */
    suspend operator fun invoke(
        uri: String,
        mode: BackupRestoreMode = BackupRestoreMode.AllData,
        expectedDigest: String? = null,
    ): LocalBackupResult {
        return repository.importFromUri(uri, mode, expectedDigest)
    }
}
