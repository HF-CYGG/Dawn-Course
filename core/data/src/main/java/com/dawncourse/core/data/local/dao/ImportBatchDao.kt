package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.dawncourse.core.data.local.entity.ImportBatchEntity

/** 通过主键定位撤销批次，成功撤销后在同一事务中消费记录。 */
@Dao
interface ImportBatchDao {
    @Insert
    suspend fun insert(batch: ImportBatchEntity)

    @Query("SELECT * FROM import_batches WHERE id = :id")
    suspend fun get(id: String): ImportBatchEntity?

    @Query("SELECT * FROM import_batches ORDER BY id")
    suspend fun getAll(): List<ImportBatchEntity>

    @Query("DELETE FROM import_batches WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM import_batches")
    suspend fun clear()
}
