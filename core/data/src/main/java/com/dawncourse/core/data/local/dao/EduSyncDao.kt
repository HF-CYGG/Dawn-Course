package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.dawncourse.core.data.local.INVALIDATE_EDU_SYNC_AUTHORIZATION
import com.dawncourse.core.data.local.entity.EduSyncRunEntity
import com.dawncourse.core.data.local.entity.EduSyncSourceEntity
import kotlinx.coroutines.flow.Flow

/** 历史附带当前审阅租约的有效性，读取不会更改运行记录。 */
data class EduSyncHistoryRecord(
    @Embedded val run: EduSyncRunEntity,
    val reviewIsCurrent: Boolean,
)

/** 恢复前仍属于同一课表代际的来源及当前修订。 */
data class EduSyncRestoreSource(
    @Embedded val source: EduSyncSourceEntity,
    val provider: String,
    val revision: Long,
)

/** 状态、基线和课程提交由同步仓库统一控制事务。 */
@Dao
interface EduSyncDao {
    @Query("SELECT * FROM edu_sync_sources WHERE sourceBindingId = :bindingId")
    suspend fun source(bindingId: String): EduSyncSourceEntity?

    @Query("""
        SELECT source.*, binding.provider, stamp.revision FROM edu_sync_sources AS source
        JOIN sync_source_bindings AS binding ON binding.sourceBindingId = source.sourceBindingId
            AND binding.semesterId = source.semesterId
        JOIN semesters AS semester ON semester.id = source.semesterId AND semester.profileId = binding.profileId
        JOIN timetable_profiles AS profile ON profile.id = binding.profileId AND profile.uuid = source.profileUuid
        JOIN schedule_changes AS stamp ON stamp.profileUuid = source.profileUuid AND stamp.semesterId = source.semesterId
            AND stamp.generation = source.restoreEpoch AND stamp.deleted = 0
    """)
    suspend fun sourcesForBackupRollback(): List<EduSyncRestoreSource>

    /** 预像只包含绑定删除触发器会修改的运行。 */
    @Query("""
        SELECT run.* FROM edu_sync_runs AS run
        JOIN sync_source_bindings AS binding ON binding.sourceBindingId = run.sourceBindingId
    """)
    suspend fun runsForBackupRollback(): List<EduSyncRunEntity>

    /** 保留历史摘要，关闭无法映射到补偿后课表的提交凭证。 */
    @Query("""
        UPDATE edu_sync_runs SET committedRevision = NULL,
            invalidation = COALESCE(invalidation, 'TARGET_CHANGED')
        WHERE id IN (:runIds) AND committedRevision IS NOT NULL
    """)
    suspend fun expireBackupRollbackCommitEvidence(runIds: List<String>)

    @Upsert
    suspend fun saveSource(source: EduSyncSourceEntity)

    @Query("DELETE FROM edu_sync_sources WHERE profileUuid = :profileUuid")
    suspend fun deleteSourcesForProfile(profileUuid: String)

    @Query("DELETE FROM edu_sync_sources WHERE sourceBindingId = :bindingId")
    suspend fun deleteSource(bindingId: String)

    @Query(INVALIDATE_EDU_SYNC_AUTHORIZATION + " WHERE profileUuid = :profileUuid")
    suspend fun redactRunsForProfile(profileUuid: String)

    /** 凭据按 Profile 保存，因此换号使其所有学期的确认同时失效。 */
    @Transaction
    suspend fun invalidateProfileAuthorization(profileUuid: String) {
        deleteSourcesForProfile(profileUuid)
        redactRunsForProfile(profileUuid)
    }

    @Query(INVALIDATE_EDU_SYNC_AUTHORIZATION + " WHERE sourceBindingId = :bindingId")
    suspend fun redactRunsForBinding(bindingId: String)

    @Query("DELETE FROM edu_sync_runs WHERE profileUuid = :profileUuid AND (:semesterId IS NULL OR semesterId = :semesterId)")
    suspend fun deleteHistory(profileUuid: String, semesterId: Long? = null)

    @Query("DELETE FROM edu_sync_runs")
    suspend fun deleteAllHistory()

    @Query("SELECT * FROM edu_sync_runs WHERE id = :runId")
    suspend fun run(runId: String): EduSyncRunEntity?

    @Query("""
        SELECT id FROM edu_sync_runs WHERE state = 'NOTIFYING' AND (:afterId IS NULL OR id > :afterId)
        ORDER BY id LIMIT :limit
    """)
    suspend fun notificationRunIds(afterId: String?, limit: Int): List<String>

    @Query("""
        SELECT run.*, CASE
            WHEN run.state <> 'CONFLICT_PENDING' THEN 1
            WHEN run.reviewJson IS NOT NULL
                AND binding.provider = run.provider AND binding.semesterId = run.semesterId
                AND profile.uuid = run.profileUuid AND semester.profileId = profile.id
                AND stamp.deleted = 0 AND stamp.generation = run.restoreEpoch AND stamp.revision = run.revision
                AND source.profileUuid = run.profileUuid AND source.semesterId = run.semesterId
                AND source.restoreEpoch = run.restoreEpoch AND source.remoteTermKey = run.remoteTermKey
                AND source.credentialGeneration IS run.credentialGeneration THEN 1
            ELSE 0 END AS reviewIsCurrent
        FROM edu_sync_runs AS run
        LEFT JOIN sync_source_bindings AS binding ON binding.sourceBindingId = run.sourceBindingId
        LEFT JOIN timetable_profiles AS profile ON profile.id = binding.profileId
        LEFT JOIN semesters AS semester ON semester.id = run.semesterId
        LEFT JOIN schedule_changes AS stamp ON stamp.profileUuid = run.profileUuid AND stamp.semesterId = run.semesterId
        LEFT JOIN edu_sync_sources AS source ON source.sourceBindingId = run.sourceBindingId
        WHERE run.sourceBindingId = :bindingId AND run.profileUuid = :profileUuid AND run.semesterId = :semesterId
        ORDER BY run.createdAt DESC, run.id DESC LIMIT 60
    """)
    fun observeHistory(bindingId: String, profileUuid: String, semesterId: Long): Flow<List<EduSyncHistoryRecord>>

    @Query("""
        SELECT * FROM edu_sync_runs WHERE sourceBindingId = :bindingId AND state IN (:states)
        ORDER BY createdAt DESC, id DESC
    """)
    suspend fun pending(bindingId: String, states: List<String>): List<EduSyncRunEntity>

    @Insert
    suspend fun insertRun(run: EduSyncRunEntity)

    @Update
    suspend fun updateRun(run: EduSyncRunEntity): Int
}
