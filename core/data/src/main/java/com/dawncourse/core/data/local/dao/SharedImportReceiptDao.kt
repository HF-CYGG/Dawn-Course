package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.dawncourse.core.data.local.entity.SharedImportReceiptEntity

/** 包身份复核和与恢复补偿共用的本地回执读写。 */
@Dao
interface SharedImportReceiptDao {
    @Query("SELECT * FROM shared_import_receipts WHERE packageId = :packageId")
    suspend fun byPackage(packageId: String): List<SharedImportReceiptEntity>

    @Query("SELECT * FROM shared_import_receipts ORDER BY packageId, targetKey")
    suspend fun all(): List<SharedImportReceiptEntity>

    @Upsert
    suspend fun save(receipt: SharedImportReceiptEntity)
}
