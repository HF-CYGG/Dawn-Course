package com.dawncourse.core.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 远端学期与基线只属于一个绑定、凭据代际和本地恢复代际。 */
@Entity(
    tableName = "edu_sync_sources",
    foreignKeys = [ForeignKey(entity = SyncSourceBindingEntity::class, parentColumns = ["sourceBindingId"],
        childColumns = ["sourceBindingId"], onDelete = ForeignKey.CASCADE)],
)
data class EduSyncSourceEntity(
    @PrimaryKey val sourceBindingId: String,
    val profileUuid: String,
    val semesterId: Long,
    val restoreEpoch: String,
    val credentialGeneration: String?,
    val remoteTermKey: String,
    val baseline: String,
)

/** 状态和计数可单独保留，解绑时可以原子移除重新发起任务的凭据信息和审阅内容。 */
@Entity(tableName = "edu_sync_runs", indices = [Index(value = ["sourceBindingId", "createdAt"])])
data class EduSyncRunEntity(
    @PrimaryKey val id: String,
    val sourceBindingId: String,
    val profileUuid: String,
    val semesterId: Long,
    val state: String,
    val createdAt: Long,
    val updatedAt: Long,
    val mode: String,
    val provider: String,
    val credentialGeneration: String?,
    val restoreEpoch: String,
    val revision: Long,
    val remoteTermKey: String?,
    val appliedCount: Int,
    val reviewCount: Int,
    val committedRevision: Long?,
    val invalidation: String?,
    val reviewJson: String?,
)
