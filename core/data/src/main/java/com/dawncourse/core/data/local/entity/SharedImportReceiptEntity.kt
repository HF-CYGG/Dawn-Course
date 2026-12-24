package com.dawncourse.core.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** 一次共享导入的幂等回执。撤销或删除目标时随导入批次失效。 */
@Entity(
    tableName = "shared_import_receipts",
    primaryKeys = ["packageId", "targetKey"],
    foreignKeys = [ForeignKey(entity = ImportBatchEntity::class, parentColumns = ["id"],
        childColumns = ["batchId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("batchId", unique = true)],
)
data class SharedImportReceiptEntity(
    val packageId: String,
    val targetKey: String,
    val payloadSha256: String,
    val batchId: String,
    val profileUuid: String,
    val semesterId: Long,
    val addedCourseCount: Int,
    val removedCourseCount: Int,
    val generation: String,
    val revision: Long,
    val requestDigest: String,
    val commitToken: String,
)
