package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.WebDavBackupCatalog
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavRestoreRevision
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.model.WebDavUploadRequest

/**
 * WebDAV 同步仓库接口
 *
 * 负责云端备份的查询、上传与下载恢复。
 */
interface WebDavSyncRepository {
    /** 以只读请求验证当前配置可访问 WebDAV。 */
    suspend fun checkConnection(): Boolean

    /** 列出当前 WebDAV 配置下可供选择的快照。 */
    suspend fun loadBackupCatalog(): WebDavBackupCatalog

    /**
     * 获取云端备份信息
     */
    suspend fun fetchRemoteInfo(source: WebDavBackupSource = WebDavBackupSource.Latest): WebDavSyncResult

    /**
     * 上传本地备份。只有手动操作可取得覆盖确认。
     *
     * @param canStart 自动任务取得同步操作锁后复核当前执行条件
     */
    suspend fun uploadBackup(
        request: WebDavUploadRequest,
        canStart: suspend () -> Boolean = { true },
    ): WebDavSyncResult

    /** 下载并恢复已预览的版本。旧调用未提供预览时，仓库会拒绝恢复。 */
    suspend fun downloadBackup(
        revision: WebDavRestoreRevision? = null,
        mode: BackupRestoreMode = BackupRestoreMode.AllData,
    ): WebDavSyncResult
}
