package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.dawncourse.core.data.local.entity.SyncSourceBindingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncSourceBindingDao {
    @Query("SELECT * FROM sync_source_bindings ORDER BY profileId, semesterId, sourceBindingId")
    suspend fun getAllOnce(): List<SyncSourceBindingEntity>

    @Query("SELECT * FROM sync_source_bindings WHERE profileId = :profileId ORDER BY semesterId, sourceBindingId")
    suspend fun getByProfileOnce(profileId: Long): List<SyncSourceBindingEntity>

    @Query("SELECT * FROM sync_source_bindings WHERE semesterId = :semesterId LIMIT 1")
    suspend fun getBySemesterOnce(semesterId: Long): SyncSourceBindingEntity?

    /** 只观察活动学期现存的有效绑定，不执行选择修复或来源初始化。 */
    @Query("""
        SELECT binding.sourceBindingId FROM sync_source_bindings AS binding
        JOIN timetable_profiles AS profile ON profile.id = binding.profileId
        JOIN semesters AS semester ON semester.id = binding.semesterId AND semester.profileId = profile.id
        JOIN schedule_changes AS stamp ON stamp.profileUuid = profile.uuid AND stamp.semesterId = semester.id
        WHERE profile.id = :profileId AND profile.uuid = :profileUuid
          AND profile.activeSemesterId = semester.id AND semester.id = :semesterId
          AND binding.provider = :provider AND stamp.deleted = 0
    """)
    fun observeActiveBindingId(profileId: Long, profileUuid: String, semesterId: Long, provider: String): Flow<String?>

    @Query("SELECT COUNT(*) FROM sync_source_bindings WHERE profileId = :profileId")
    suspend fun countByProfile(profileId: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(binding: SyncSourceBindingEntity)

    @Query("DELETE FROM sync_source_bindings WHERE profileId = :profileId")
    suspend fun deleteByProfile(profileId: Long)

    /** 覆盖导入只清理目标学期的来源绑定，禁止扩大到整个 Profile。 */
    @Query("DELETE FROM sync_source_bindings WHERE semesterId = :semesterId")
    suspend fun deleteBySemester(semesterId: Long)

    @Query("DELETE FROM sync_source_bindings")
    suspend fun deleteAll()
}
