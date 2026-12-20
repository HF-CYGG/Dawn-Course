package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.dao.EduSyncRestoreSource
import com.dawncourse.core.data.local.startup.BackupRecoveryActivation
import com.dawncourse.core.data.local.startup.DatabaseStartupRuntime
import com.dawncourse.core.data.local.entity.EduSyncRunEntity
import com.dawncourse.core.data.local.entity.ScheduleChangeEntity
import com.dawncourse.core.data.local.entity.SharedImportReceiptEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.SemesterCalendarPolicy
import com.dawncourse.core.domain.model.SyncSourceBinding
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.TimetableProfile
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** 采集 pre-image、应用新状态并在必要时执行补偿恢复。 */
@Singleton
internal class BackupRestoreCoordinator @Inject constructor(
    private val database: AppDatabase,
    private val settingsRepository: SettingsRepositoryImpl,
    private val activeProfileSelectionStore: ActiveProfileSelectionStore,
    private val profileSelectionCoordinator: ProfileSelectionCoordinator,
    private val databaseStartupRuntime: DatabaseStartupRuntime,
    private val backupRecoveryRequiredStore: BackupRecoveryRequiredStore,
    private val mutationGate: OperationalDataMutationGate,
    private val startupSnapshotRuntime: StartupSnapshotRuntime,
    private val imports: ImportCommitRepositoryImpl,
    private val credentials: CredentialsRepositoryImpl,
) {
    suspend fun restore(
        replacement: ValidatedBackupRestore,
        mode: BackupRestoreMode = BackupRestoreMode.AllData,
    ): Result<Unit> {
        // 从预置 marker 到补偿完成（或永久阻断）的整个窗口必须独占业务写入，不能让其它
        // Repository 在 Room 与 DataStore 的跨存储协议中间插入事务。
        val lease = mutationGate.acquireLease()
        return try {
            profileSelectionCoordinator.withProfileMutationLock {
                credentials.prepareBackupRestore(lease, mutationGate)
                val selected = settingsRepository.selectedSemesterId.first()
                val activeProfileId = activeProfileSelectionStore.activeProfileId.first()
                val settings = settingsRepository.settings.first()
                val roomData = database.withTransaction {
                    val receipts = database.sharedImportReceiptDao().all()
                    val currentReceiptBatchIds = buildSet {
                        for (receipt in receipts) {
                            if (imports.currentSharedReceiptRevision(receipt)?.generation == receipt.generation) add(receipt.batchId)
                        }
                    }
                    RoomRestoreSnapshot(
                        profiles = database.timetableProfileDao().getAllProfilesOnce().map { it.toDomain() },
                        semesters = database.semesterDao().getAllSemestersOnce().map { it.toDomain() },
                        courses = database.courseDao().getAllCoursesOnce().map { it.toDomain() },
                        sourceBindings = database.syncSourceBindingDao().getAllOnce(),
                        calendarPolicies = database.courseCalendarDao().getAll(),
                        importBatches = database.importBatchDao().getAll(),
                        sharedImportReceipts = receipts,
                        currentSharedReceiptBatchIds = currentReceiptBatchIds,
                        eduSources = database.eduSyncDao().sourcesForBackupRollback(),
                        eduRuns = database.eduSyncDao().runsForBackupRollback(),
                    )
                }
                val preImage = BackupRestorePreImage(
                    settings = settings,
                    semesters = roomData.semesters,
                    courses = roomData.courses,
                    selectedSemesterId = selected?.takeIf { it > 0L && idExists(it, roomData.semesters) },
                    activeProfileId = activeProfileId?.takeIf { id -> roomData.profiles.any { it.id == id } },
                    profiles = roomData.profiles,
                    sourceBindings = roomData.sourceBindings,
                    calendarPolicies = roomData.calendarPolicies,
                    importBatches = roomData.importBatches,
                    sharedImportReceipts = roomData.sharedImportReceipts,
                    currentSharedReceiptBatchIds = roomData.currentSharedReceiptBatchIds,
                )
                val eduPreImage = readEduPreImage(roomData.eduSources, roomData.eduRuns)
                startupSnapshotRuntime.withScheduleMutation {
                    BackupRestoreSafetyProtocol.execute(
                        // marker 写入或可见性验证失败时，协议不会调用 runRestore，因此不会触达
                        // deleteAll/insert 等破坏性 Room 写入。
                        prepareMarker = {
                            backupRecoveryRequiredStore.markRequired()
                            check(backupRecoveryRequiredStore.isRequired()) {
                                "恢复保护标记未能确认写入"
                            }
                        },
                        runRestore = {
                            CompensatingBackupRestore.execute(
                                preImage = preImage,
                                replacement = replacement,
                                replaceRoom = { profiles, semesters, courses, bindings ->
                                    replaceRoom(
                                        profiles, semesters, courses, bindings, replacement.calendarPolicies,
                                        eduPreImage.committedRunIds,
                                    )
                                },
                                restorePreImageRoom = { before ->
                                    restorePreImageRoom(before)
                                    restoreEduPreImage(eduPreImage)
                                },
                                replaceSettingsAndSelection = { settings, selectedSemesterId, activeProfileId ->
                                    restoreSettingsAndSelection(
                                        settings,
                                        selectedSemesterId,
                                        activeProfileId,
                                        lease,
                                        mode,
                                    )
                                },
                                enterRecoveryRequired = {
                                    // 补偿不完整时，在释放独占 lease 前先永久阻断业务写入；随后
                                    // 才发布要求重启的 Runtime 状态，避免任何旧 Repository 继续写库。
                                    lease.blockPermanently()
                                    databaseStartupRuntime.enterBackupRestoreRecovery(
                                        BackupRecoveryActivation.MarkerPersisted,
                                    )
                                    BackupRecoveryActivation.MarkerPersisted
                                },
                            ).onSuccess {
                                withContext(NonCancellable) {
                                    credentials.cleanupCommittedOrphans(lease, mutationGate)
                                }
                            }
                        },
                        clearMarkerAndVerify = {
                            backupRecoveryRequiredStore.clearRequired()
                            check(!backupRecoveryRequiredStore.isRequired()) {
                                "恢复保护标记未能确认清除"
                            }
                        },
                        onMarkerUnavailable = { failure ->
                            // marker 从未确认存在时，也停止本进程后续写入，只给用户 marker 重试入口。
                            lease.blockPermanently()
                            databaseStartupRuntime.enterBackupRestoreRecovery(
                                BackupRecoveryActivation.MarkerPersistenceFailed(failure),
                            )
                        },
                        onMarkerStillRequired = {
                            // 替换成功但 marker 无法清除同样必须 fail-closed：冷启动会根据 marker
                            // 进入恢复流程，不允许当前进程继续把看似成功的状态当作可写数据。
                            lease.blockPermanently()
                            databaseStartupRuntime.enterBackupRestoreRecovery(
                                BackupRecoveryActivation.MarkerPersisted,
                            )
                            BackupRecoveryActivation.MarkerPersisted
                        },
                    )
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Result.failure(failure)
        } finally {
            lease.release()
        }
    }

    /**
     * 恢复解析后的活动课表和学期指针，包括由 v1/v2 旧学期桥接的课表。
     * 两个键共用同一 DataStore；失败时由补偿协议恢复前一快照。
     */
    private suspend fun restoreSettingsAndSelection(
        settings: AppSettings,
        selectedSemesterId: Long?,
        activeProfileId: Long?,
        lease: OperationalDataMutationGate.Lease,
        mode: BackupRestoreMode,
    ) {
        if (mode == BackupRestoreMode.CoursesOnly) {
            // 正向写入使用校验后的备份简称，补偿则使用原课表的简称和指针。
            settingsRepository.restoreCourseBackupSelection(settings.courseShortNames, selectedSemesterId, activeProfileId, lease)
            return
        }
        settingsRepository.restoreBackupSelection(settings, selectedSemesterId, lease)
        if (activeProfileId == null) {
            activeProfileSelectionStore.clearSelection()
        } else {
            activeProfileSelectionStore.selectProfile(activeProfileId)
        }
    }

    private suspend fun replaceRoom(
        profiles: List<TimetableProfile>,
        semesters: List<Semester>,
        courses: List<Course>,
        sourceBindings: List<SyncSourceBinding>,
        calendarPolicies: List<SemesterCalendarPolicy>,
        committedRunIds: List<String>,
    ) {
        database.withTransaction {
            database.syncSourceBindingDao().deleteAll()
            // 替换使已有凭证过期。失败补偿仅重建可证明与原课表当前修订一致的凭证。
            committedRunIds.chunked(500).forEach { database.eduSyncDao().expireBackupRollbackCommitEvidence(it) }
            database.courseDao().deleteAllCourses()
            database.semesterDao().deleteAllSemesters()
            database.timetableProfileDao().deleteAll()
            profiles.forEach { database.timetableProfileDao().insert(it.toEntity()) }
            semesters.forEach { database.semesterDao().insertSemester(it.toEntity()) }
            courses.forEach { database.courseDao().insertCourse(it.toEntity()) }
            sourceBindings.forEach { database.syncSourceBindingDao().insert(it.toEntity()) }
            calendarPolicies.forEach { database.courseCalendarDao().save(it.policy.encodePolicy(it.semesterId)) }
        }
    }

    /** 已验证的备份使用领域模型写入；仅补偿 pre-image 直接写回原始 binding 实体。 */
    private suspend fun restorePreImageRoom(preImage: BackupRestorePreImage) {
        database.withTransaction {
            database.syncSourceBindingDao().deleteAll()
            database.courseDao().deleteAllCourses()
            database.semesterDao().deleteAllSemesters()
            database.timetableProfileDao().deleteAll()
            preImage.profiles.forEach { database.timetableProfileDao().insert(it.toEntity()) }
            preImage.semesters.forEach { database.semesterDao().insertSemester(it.toEntity()) }
            preImage.courses.forEach { database.courseDao().insertCourse(it.toEntity()) }
            preImage.sourceBindings.forEach { database.syncSourceBindingDao().insert(it) }
            preImage.calendarPolicies.forEach { database.courseCalendarDao().save(it) }
            preImage.importBatches.forEach { database.importBatchDao().insert(it) }
            preImage.sharedImportReceipts.forEach { receipt ->
                val current = if (receipt.batchId in preImage.currentSharedReceiptBatchIds) {
                    imports.currentSharedReceiptRevision(receipt)
                } else null
                val restored = if (current != null && current.generation != receipt.generation) {
                    // 只恢复回执。已打开的回执预览和首次提交预览均须重新获取。
                    receipt.copy(generation = current.generation, revision = current.revision,
                        commitToken = UUID.randomUUID().toString())
                } else receipt
                database.sharedImportReceiptDao().save(restored)
            }
        }
    }

    /** 校验源预像时以真实凭据代际为准。已经失效的来源由既有隐私触发器清理。 */
    private suspend fun readEduPreImage(
        sources: List<EduSyncRestoreSource>,
        runs: List<EduSyncRunEntity>,
    ): EduRestoreSnapshot {
        val identities = sources.map { it.source.profileUuid }.distinct().associateWith { profileUuid ->
            checkNotNull(credentials.observeCredentialGeneration(profileUuid).first()) { "无法确认备份恢复前的教务授权" }
        }
        val validSources = sources.filter { entry ->
            entry.matchesCredential(identities.getValue(entry.source.profileUuid))
        }
        val bindingIds = validSources.mapTo(hashSetOf()) { it.source.sourceBindingId }
        val committedRunIds = runs.mapNotNull { run ->
            run.id.takeIf { run.committedRevision != null &&
                (run.state == EduSyncState.SUCCESS.name || run.state == EduSyncState.NOTIFYING.name)
            }
        }
        return EduRestoreSnapshot(
            validSources,
            runs.filter { it.sourceBindingId in bindingIds }.groupBy { it.sourceBindingId },
            committedRunIds,
        )
    }

    private suspend fun restoreEduPreImage(preImage: EduRestoreSnapshot) {
        if (preImage.sources.isEmpty()) return

        // 先恢复课表档案再读取凭据，避免基于替换期间的档案列表误判凭据归属。
        // 读取凭据在 Room 事务外，保持凭据锁先于 Room 的顺序。业务写入门禁仍由恢复调用方持有。
        val identities = preImage.sources.map { it.source.profileUuid }.distinct().associateWith { profileUuid ->
            credentials.observeCredentialGeneration(profileUuid).first()
        }
        check(preImage.sources.all { it.matchesCredential(identities[it.source.profileUuid]) }) {
            "原教务授权已变化或无法确认，备份恢复不能完整补偿"
        }

        database.withTransaction {
            val dao = database.eduSyncDao()
            for (entry in preImage.sources) {
                val source = entry.source
                val binding = database.syncSourceBindingDao().getBySemesterOnce(source.semesterId)
                val semester = database.semesterDao().getSemesterById(source.semesterId)
                check(binding != null && semester != null && binding.sourceBindingId == source.sourceBindingId &&
                    binding.provider == entry.provider && binding.profileId == semester.profileId &&
                    database.timetableProfileDao().getProfileById(semester.profileId)?.uuid == source.profileUuid
                ) { "教务来源未能关联回原课表和学期" }
                val stamp = database.scheduleChangeDao().read(source.profileUuid, source.semesterId)
                check(stamp != null && !stamp.deleted) { "恢复后的教务学期缺少有效修订" }
                dao.saveSource(source.copy(restoreEpoch = stamp.generation))
                for (run in preImage.runsByBinding[source.sourceBindingId].orEmpty()) {
                    val restored = restoreEduRun(run, entry, stamp) ?: continue
                    check(dao.updateRun(restored) == 1) { "教务运行记录未能补偿" }
                }
            }
        }
    }

    private fun EduSyncRestoreSource.matchesCredential(identity: Pair<SyncProviderType?, String?>?): Boolean =
        identity != null && source.credentialGeneration == identity.second &&
            (identity.first == null || identity.first?.name == provider)

    private fun restoreEduRun(
        run: EduSyncRunEntity,
        entry: EduSyncRestoreSource,
        stamp: ScheduleChangeEntity,
    ): EduSyncRunEntity? {
        val source = entry.source
        // 已提前失效的运行保持触发器清理后的状态，旧审阅内容不会重新落库。
        if (run.invalidation != null || run.profileUuid != source.profileUuid || run.semesterId != source.semesterId ||
            run.provider != entry.provider || run.credentialGeneration != source.credentialGeneration ||
            run.restoreEpoch != source.restoreEpoch || run.remoteTermKey != source.remoteTermKey
        ) return null

        val state = EduSyncState.entries.firstOrNull { it.name == run.state } ?: return null
        return when (state) {
            EduSyncState.NO_CHANGES, EduSyncState.PARSE_FAILED,
            EduSyncState.VALIDATION_FAILED, EduSyncState.CANCELED, EduSyncState.IDLE -> run
            EduSyncState.SUCCESS, EduSyncState.NOTIFYING -> {
                val committed = run.committedRevision ?: return null
                if (committed != entry.revision || run.revision > committed) return null
                run.copy(restoreEpoch = stamp.generation, revision = stamp.revision, committedRevision = stamp.revision)
            }
            EduSyncState.QUEUED, EduSyncState.FETCHING, EduSyncState.PARSING, EduSyncState.VALIDATING,
            EduSyncState.DIFFING, EduSyncState.NEEDS_AUTHENTICATION, EduSyncState.NEEDS_CAMPUS_NETWORK,
            EduSyncState.NETWORK_FAILED, EduSyncState.RETRY_SCHEDULED, EduSyncState.CONFLICT_PENDING,
            EduSyncState.COMMITTING -> {
                if (run.revision != entry.revision) return null
                if ((state == EduSyncState.CONFLICT_PENDING || state == EduSyncState.COMMITTING) &&
                    run.reviewJson == null
                ) return null
                // 补偿恢复了原课表内容，但触发器已经产生新的课表代际。
                run.copy(restoreEpoch = stamp.generation, revision = stamp.revision)
            }
        }
    }

    private fun idExists(
        id: Long,
        semesters: List<Semester>
    ): Boolean = semesters.any { it.id == id }

    private data class RoomRestoreSnapshot(
        val profiles: List<TimetableProfile>,
        val semesters: List<Semester>,
        val courses: List<Course>,
        val sourceBindings: List<com.dawncourse.core.data.local.entity.SyncSourceBindingEntity>,
        val calendarPolicies: List<com.dawncourse.core.data.local.entity.CourseCalendarEntity>,
        val importBatches: List<com.dawncourse.core.data.local.entity.ImportBatchEntity>,
        val sharedImportReceipts: List<SharedImportReceiptEntity>,
        val currentSharedReceiptBatchIds: Set<String>,
        val eduSources: List<EduSyncRestoreSource>,
        val eduRuns: List<EduSyncRunEntity>,
    )

    private data class EduRestoreSnapshot(
        val sources: List<EduSyncRestoreSource>,
        val runsByBinding: Map<String, List<EduSyncRunEntity>>,
        val committedRunIds: List<String>,
    )
}
