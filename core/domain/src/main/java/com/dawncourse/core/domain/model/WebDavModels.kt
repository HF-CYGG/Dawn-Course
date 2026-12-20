package com.dawncourse.core.domain.model

/**
 * WebDAV 账号信息
 *
 * @property serverUrl WebDAV 服务器地址
 * @property username 账号
 * @property password 密码
 */
data class WebDavCredentials(
    val serverUrl: String,
    val username: String,
    val password: String
)

/**
 * WebDAV 备份数据结构
 *
 * @property version 备份版本号，用于后续兼容升级
 * @property lastModified 备份生成时间戳
 * @property settings 应用设置快照
 * @property semesters 学期列表
 * @property courses 课程列表
 */
data class WebDavBackup(
    val version: Int = CURRENT_VERSION,
    val lastModified: Long,
    val settings: AppSettings,
    val semesters: List<Semester>,
    val courses: List<Course>,
    val sourceBindings: List<SyncSourceBinding>? = null,
    val profiles: List<TimetableProfile>? = null,
    val activeProfileId: Long? = null,
    /** 当前选中的学期；v1 缺失时为 null，v2 无选择时必须显式写 0。 */
    val selectedSemesterId: Long? = null,
    /** v5 起保存学期作息及日期例外。 */
    val calendarPolicies: List<SemesterCalendarPolicy>? = if (version >= 5) emptyList() else null,
) {
    companion object {
        /** 当前 WebDAV 备份格式版本。 */
        const val CURRENT_VERSION = 5
    }
}

/** WebDAV 还原时可明确选择的对象。默认选择最新存在的常规备份。 */
sealed interface WebDavBackupSource {
    data object Latest : WebDavBackupSource
    data class Version(val version: Int) : WebDavBackupSource
    data class History(val id: String) : WebDavBackupSource
}

/** 目录中可选的快照。选定后仍需读取并验证备份正文。 */
data class WebDavBackupEntry(
    /** 由受支持的文件名派生的恢复来源。 */
    val source: WebDavBackupSource,
    /** 远端快照的文件名。 */
    val fileName: String,
    /** 服务端可选的最后修改时间。 */
    val lastModifiedMillis: Long? = null,
)

/** 当前 WebDAV 配置下可读取的目录查询结果。 */
data class WebDavBackupCatalog(
    /** 是否成功读取目录或已知版本的索引。 */
    val success: Boolean,
    /** 可供选择的云端快照。 */
    val entries: List<WebDavBackupEntry>,
    /** 查询不可用时的安全提示。 */
    val message: String? = null,
)

/** 只用于确认同一次手动上传冲突。 */
@JvmInline
value class WebDavUploadRevision(val value: String)

/** 已预览目标及其内容的摘要，不携带地址、账号、ETag 或备份正文。 */
data class WebDavRestoreRevision(val source: WebDavBackupSource, val digest: String)

/** 拆开后台上传、手动检查和有版本约束的确认。 */
sealed interface WebDavUploadRequest {
    data object Automatic : WebDavUploadRequest
    data object Manual : WebDavUploadRequest
    data class Confirm(val revision: WebDavUploadRevision) : WebDavUploadRequest
}

/**
 * WebDAV 同步结果
 *
 * @property success 是否成功
 * @property message 提示信息
 * @property code 错误码
 * @property remoteLastModified 云端更新时间戳
 * @property localLastModified 本地更新时间戳
 */
data class WebDavSyncResult(
    val success: Boolean,
    val message: String,
    val code: SyncErrorCode? = null,
    val remoteLastModified: Long? = null,
    val localLastModified: Long? = null,
    /** 下载前可展示的远端快照及日期规则概况。 */
    val preview: LocalBackupPreview? = null,
    /** 被保留的远端历史对象 ID，可供之后预览并恢复。 */
    val historyId: String? = null,
    /** 手动冲突时签发的一次性覆盖确认。 */
    val uploadRevision: WebDavUploadRevision? = null,
    /** 下载请求必须原样传回的预览版本。 */
    val restoreRevision: WebDavRestoreRevision? = null,
)
