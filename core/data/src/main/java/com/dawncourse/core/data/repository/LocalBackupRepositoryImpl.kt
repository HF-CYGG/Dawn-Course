package com.dawncourse.core.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.LocalBackupData
import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.LocalBackupPreviewResult
import com.dawncourse.core.domain.model.LocalBackupResult
import com.dawncourse.core.domain.repository.LocalBackupRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本地备份仓库实现
 *
 * 使用 JSON + SAF 进行备份与还原：
 * - 备份时读取数据库与设置快照，序列化后写入 URI
 * - 还原时解析 JSON 并在事务中覆盖数据库，再恢复设置
 */
@Singleton
class LocalBackupRepositoryImpl @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val backupSnapshotBuilder: BackupSnapshotBuilder,
    private val backupRestoreCoordinator: BackupRestoreCoordinator
) : LocalBackupRepository {

    /** JSON 序列化工具 */
    private val gson = calendarGson

    /**
     * 解析备份文件为结构化数据
     *
     * @param uri SAF 返回的文件 URI
     */
    private fun parseBackupFromUri(uri: Uri): ParsedBackup {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取备份文件")
        val json = stream.use { input -> BoundedBackupInput.readUtf8(DigestInputStream(input, digest)) }
        return ParsedBackup(
            requireNotNull(gson.fromJson(json, LocalBackupData::class.java)),
            digest.digest().joinToString("") { "%02x".format(it) },
        )
    }

    /** 文件名只取 SAF 元数据，失败时由 UI 使用通用文件名。 */
    private fun readDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column < 0 || !cursor.moveToFirst()) null else cursor.getString(column)
        }
    }.getOrNull()?.takeIf { name ->
        name.isNotBlank() && name.length <= 255 && name.none {
            it == '/' || it == '\\' || it.isISOControl() || it.category == CharCategory.FORMAT
        }
    }

    private data class ParsedBackup(val backup: LocalBackupData, val digest: String)

    /**
     * 导出备份到 SAF 文件
     */
    override suspend fun exportToUri(uri: String): LocalBackupResult {
        return withContext(Dispatchers.IO) {
            runCatching {
                val parsedUri = Uri.parse(uri)
                // 读取设置与数据库快照
                val snapshot = backupSnapshotBuilder.build()
                // 获取应用版本号用于写入元数据
                val versionName = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty()
                // 组装备份对象并序列化为 JSON
                val backup = LocalBackupData(
                    exportTime = System.currentTimeMillis(),
                    appVersionName = versionName,
                    settings = snapshot.settings,
                    semesters = snapshot.semesters,
                    courses = snapshot.courses,
                    selectedSemesterId = null,
                    profiles = snapshot.profiles,
                    sourceBindings = snapshot.sourceBindings,
                    activeProfileId = snapshot.activeProfileId,
                    calendarPolicies = snapshot.calendarPolicies,
                )
                val json = gson.toJson(backup)
                // 写入 SAF 输出流
                val outputStream = context.contentResolver.openOutputStream(parsedUri)
                if (outputStream == null) {
                    return@runCatching LocalBackupResult(false, "无法写入备份文件")
                }
                outputStream.use { it.write(json.toByteArray()) }
                LocalBackupResult(true, "备份已保存")
            }.getOrElse {
                LocalBackupResult(false, "备份导出失败，请检查目标文件")
            }
        }
    }

    /**
     * 从 SAF 文件导入备份
     *
     * 还原时必须保证数据库替换的原子性，避免只恢复一半的数据。
     */
    override suspend fun importFromUri(
        uri: String,
        mode: BackupRestoreMode,
        expectedDigest: String?,
    ): LocalBackupResult {
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                // 解析并校验备份文件
                val parsed = runCatching { parseBackupFromUri(Uri.parse(uri)) }.getOrElse {
                    return@runSuspendCatching LocalBackupResult(false, "无法读取备份文件")
                }
                if (expectedDigest != null && parsed.digest != expectedDigest) {
                    return@runSuspendCatching LocalBackupResult(false, "备份文件已变化，请重新预览")
                }
                val validated = BackupRestoreGate.validateThenCommit(parsed.backup.toRestorePayload()) { snapshot ->
                    backupRestoreCoordinator.restore(snapshot, mode).getOrThrow()
                }.getOrElse { error ->
                    if (error is BackupRecoveryRequiredException) {
                        return@runSuspendCatching LocalBackupResult(
                            success = false,
                            message = "数据补偿恢复失败，需要进入恢复流程",
                            recoveryRequired = true
                        )
                    }
                    return@runSuspendCatching LocalBackupResult(
                        false,
                        if (error is BackupRestoreRolledBackException) "备份恢复失败，原数据已完整还原"
                        else "备份校验或还原失败",
                    )
                }
                LocalBackupResult(true, "已完成数据还原${droppedOverridesNotice(validated.droppedOccurrenceOverrideCount)}")
            }.getOrElse {
                LocalBackupResult(false, "备份还原失败，请稍后重试")
            }
        }
    }

    /**
     * 读取备份预览信息
     */
    override suspend fun readPreview(uri: String): LocalBackupPreviewResult {
        return withContext(Dispatchers.IO) {
            runCatching {
                val parsedUri = Uri.parse(uri)
                val parsed = runCatching { parseBackupFromUri(parsedUri) }.getOrElse {
                    return@runCatching LocalBackupPreviewResult(
                        success = false,
                        message = "无法读取备份文件"
                    )
                }
                val backup = parsed.backup
                val validated = runCatching {
                    BackupPayloadValidator.validate(backup.toRestorePayload())
                }.getOrElse {
                    return@runCatching LocalBackupPreviewResult(false, "备份校验失败")
                }
                val preview = LocalBackupPreview(
                    version = backup.version,
                    exportTime = backup.exportTime,
                    appVersionName = backup.appVersionName,
                    semesterNames = validated.semesters.map { it.name },
                    semesterCount = validated.semesters.size,
                    courseCount = validated.courses.size,
                    profileCount = validated.profiles.size,
                    calendarPolicyCount = validated.calendarPolicies.size,
                    dateExceptionCount = validated.calendarPolicies.sumOf {
                        it.policy.teachingDayOverrides.size + it.policy.occurrenceOverrides.size
                    },
                    droppedOccurrenceOverrideCount = validated.droppedOccurrenceOverrideCount,
                    fileName = readDisplayName(parsedUri),
                )
                LocalBackupPreviewResult(
                    true,
                    "已读取备份信息${droppedOverridesNotice(preview.droppedOccurrenceOverrideCount)}",
                    preview,
                    parsed.digest,
                )
            }.getOrElse {
                LocalBackupPreviewResult(false, "读取备份失败，请稍后重试")
            }
        }
    }

    /** 仅报告可安全剔除的悬空规则数量。 */
    private fun droppedOverridesNotice(count: Int): String = if (count > 0) "，已排除 $count 条缺少课程的日期调整" else ""
}
