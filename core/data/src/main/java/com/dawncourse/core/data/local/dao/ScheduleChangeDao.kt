package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.dawncourse.core.data.local.entity.ScheduleChangeEntity
import com.dawncourse.core.data.local.entity.ScheduleChangeReceiptEntity

/** 供课表快照与 Outbox 使用的修订和确认操作。 */
@Dao
interface ScheduleChangeDao {
    @Query("SELECT * FROM schedule_changes WHERE profileUuid = :profileUuid AND semesterId = :semesterId")
    suspend fun read(profileUuid: String, semesterId: Long): ScheduleChangeEntity?

    @Query("""
        SELECT change.* FROM schedule_changes AS change
        LEFT JOIN schedule_change_receipts AS receipt ON
            receipt.consumer = :consumer AND receipt.profileUuid = change.profileUuid AND receipt.semesterId = change.semesterId
        WHERE change.revision > 0 AND (
            (:consumer IS NULL AND change.pending = 1) OR
            (:consumer IS NOT NULL AND (
                receipt.generation IS NULL OR receipt.generation != change.generation OR receipt.revision != change.revision
            ))
        )
        ORDER BY change.profileUuid, change.semesterId LIMIT :limit
    """)
    suspend fun pending(limit: Int, consumer: String?): List<ScheduleChangeEntity>

    @Query("""
        UPDATE schedule_changes SET pending = 0
        WHERE profileUuid = :profileUuid AND semesterId = :semesterId AND pending = 1
            AND generation = :generation AND revision = :revision
    """)
    suspend fun acknowledgeAggregate(profileUuid: String, semesterId: Long, generation: String, revision: Long): Int

    @Query("""
        SELECT * FROM schedule_change_receipts
        WHERE consumer = :consumer AND profileUuid = :profileUuid AND semesterId = :semesterId
    """)
    suspend fun readReceipt(consumer: String, profileUuid: String, semesterId: Long): ScheduleChangeReceiptEntity?

    @Upsert
    suspend fun saveReceipt(receipt: ScheduleChangeReceiptEntity)

    @Query("""
        UPDATE schedule_changes SET revision = revision + 1, pending = 1
        WHERE deleted = 0 AND (:profileUuid IS NULL OR (profileUuid = :profileUuid AND semesterId = :semesterId))
    """)
    suspend fun requestReconciliation(profileUuid: String?, semesterId: Long?): Int
}
