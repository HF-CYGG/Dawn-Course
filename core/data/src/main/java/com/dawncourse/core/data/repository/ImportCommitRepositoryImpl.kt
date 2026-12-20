package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.dao.CourseDao
import com.dawncourse.core.data.local.dao.SemesterDao
import com.dawncourse.core.data.local.dao.SyncSourceBindingDao
import com.dawncourse.core.data.local.dao.TimetableProfileDao
import com.dawncourse.core.data.local.entity.CourseEntity
import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import com.dawncourse.core.data.local.entity.ImportBatchEntity
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.SharedImportReceiptEntity
import com.dawncourse.core.data.local.entity.TimetableProfileEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.ImportCommitImpact
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.ImportCommitRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import com.google.gson.JsonParseException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 导入候选的原子提交实现。
 *
 * Room 写入全部收敛至单个事务；活动课表选择位于事务外但受与 Profile 切换共用的锁保护，
 * 选择写入失败时会用精确 pre-image 补偿 Room，避免成功页面指向未完成的导入。
 */
@Singleton
class ImportCommitRepositoryImpl @Inject constructor(
    private val database: AppDatabase,
    private val profileDao: TimetableProfileDao,
    private val semesterDao: SemesterDao,
    private val courseDao: CourseDao,
    private val bindingDao: SyncSourceBindingDao,
    private val activeSelectionStore: ActiveProfileSelectionStore,
    private val profileSelectionCoordinator: ProfileSelectionCoordinator,
    private val mutationGate: OperationalDataMutationGate,
    private val settingsRepository: SettingsRepository,
    private val startupSnapshotRuntime: StartupSnapshotRuntime,
) : ImportCommitRepository {

    override suspend fun previewChanges(
        request: ImportCommitRequest,
        mode: ImportApplyMode,
    ): Result<ImportChangePreview> = runSuspendCatching {
        database.withTransaction { prepareChanges(request, mode) }
    }

    override suspend fun commitChanges(
        preview: ImportChangePreview,
        selectedChangeIds: Set<Int>,
        isCurrent: () -> Boolean,
    ): ImportChangeResult = changeResult {
        if (selectedChangeIds.isEmpty()) return@changeResult ImportChangeResult.NoChanges
        mutationGate.withMutation {
            profileSelectionCoordinator.withProfileMutationLock {
                withImportScheduleMutation(preview.request.destination !is ImportDestination.OverwriteSemester) {
                    database.withTransaction {
                        val verified = prepareChanges(preview.request, preview.mode)
                        require(verified == preview) { "来源或课表已变化，请重新预览" }
                        val selected = verified.changes.filter { it.id in selectedChangeIds }
                        require(selected.size == selectedChangeIds.size) { "所选导入变更已失效" }
                        val destination = preview.request.destination
                        // 门禁和事务都可能排队。只在已复核的事务即将写入时检查一次，之后整批完成。
                        if (!isCurrent()) {
                            return@withTransaction ImportChangeResult.Rejected("原课表页面或学期已变化，请重新提取")
                        }
                        val batch = if (destination is ImportDestination.OverwriteSemester) {
                            val insertedIds = applyChanges(destination.semesterId, selected)
                            storeBatch(
                                semesterId = destination.semesterId,
                                before = selected.mapNotNull { it.before?.toEntity() },
                                insertedIds = insertedIds,
                            )
                        } else {
                            val courses = selected.map { requireNotNull(it.after) }
                            val mutation = commitInTransaction(preview.request.copy(courses = courses))
                            storeLegacyBatch(mutation, priorSelected = null, changedSelection = false)
                        }
                        ImportChangeResult.Committed(batch, selected.size)
                    }
                }
            }
        }
    }

    override suspend fun previewUndo(batchId: String): Result<ImportUndoPreview?> = runSuspendCatching {
        mutationGate.withProfileMutation {
            val activeSelection = activeSelectionStore.rawActiveProfileId.first()
            database.withTransaction {
                val entry = database.importBatchDao().get(batchId) ?: return@withTransaction null
                val batch = entry.readStoredBatch()
                val profile = requireProfile(batch.profileId)
                val semester = requireSemesterInProfile(entry.semesterId, profile.id)
                ImportUndoPreview(
                    batchId = entry.id,
                    profileName = profile.name,
                    semesterName = semester.name,
                    canUndo = !deletesActiveSharedTarget(batch, profile, semester.id, activeSelection) &&
                        undoRejection(batch, profile, semester.id) == null,
                )
            }
        }
    }

    override suspend fun undo(batchId: String): ImportChangeResult = changeResult {
        mutationGate.withMutation {
            profileSelectionCoordinator.withProfileMutationLock {
                val entry = database.importBatchDao().get(batchId)
                    ?: return@withProfileMutationLock ImportChangeResult.NoChanges
                val batch = entry.readStoredBatch()
                val profile = requireProfile(batch.profileId)
                val activeSelection = activeSelectionStore.rawActiveProfileId.first()
                require(!deletesActiveSharedTarget(batch, profile, entry.semesterId, activeSelection)) {
                    "请先切换到其他课表或学期，再撤销共享导入"
                }
                val priorSelection = batch.priorSelected?.takeIf { profileDao.getProfileById(it) != null }
                val restoreSelection = activeSelection == profile.id &&
                    (batch.newProfile || (batch.changedSelection && priorSelection != activeSelection))
                withImportScheduleMutation(batch.createdSemester || batch.previousSemester != null ||
                    batch.calendarBackup != null || restoreSelection) {
                    withContext(NonCancellable) {
                        try {
                            database.withTransaction {
                                val semester = requireSemesterInProfile(entry.semesterId, profile.id)
                                undoRejection(batch, profile, semester.id)
                                    ?.let { throw IllegalArgumentException(it) }
                                if (restoreSelection) setRawSelection(priorSelection)
                                val previousSemester = batch.previousSemester
                                if (previousSemester == null && batch.createdSemester) {
                                    courseDao.deleteCoursesBySemester(semester.id)
                                    semesterDao.deleteSemester(semester)
                                    if (batch.newProfile) {
                                        profileDao.deleteById(profile.id)
                                    } else if (profile.activeSemesterId == semester.id) {
                                        val prior = batch.previousActiveSemesterId?.takeIf {
                                            semesterDao.getSemesterById(it)?.profileId == profile.id
                                        }
                                        profileDao.updateActiveSemesterId(profile.id, prior)
                                    }
                                } else {
                                    batch.insertedIds.forEach { courseDao.deleteCourseById(it) }
                                    if (batch.before.isNotEmpty()) courseDao.insertCourses(batch.before)
                                    batch.calendarBackup?.let { backup ->
                                        if (backup.entity == null) database.courseCalendarDao().delete(entry.semesterId)
                                        else database.courseCalendarDao().save(backup.entity)
                                    }
                                    if (previousSemester != null) {
                                        semesterDao.updateSemester(previousSemester)
                                        if (!batch.shared && profile.activeSemesterId == entry.semesterId) {
                                            val prior = batch.previousActiveSemesterId?.takeIf {
                                                semesterDao.getSemesterById(it)?.profileId == profile.id
                                            }
                                            profileDao.updateActiveSemesterId(profile.id, prior)
                                        }
                                    }
                                }
                                database.importBatchDao().delete(batchId)
                            }
                        } catch (failure: Exception) {
                            if (restoreSelection && activeSelectionStore.rawActiveProfileId.first() != activeSelection) {
                                try {
                                    setRawSelection(activeSelection)
                                } catch (rollbackFailure: Exception) {
                                    failure.addSuppressed(rollbackFailure)
                                    mutationGate.forceBlockPermanently()
                                    error("撤销选择无法补偿，需要进入恢复流程")
                                }
                            }
                            throw failure
                        }
                    }
                }
                ImportChangeResult.Committed(batchId, batch.changedCourseCount)
            }
        }
    }

    private fun ImportBatchEntity.readStoredBatch(): StoredBatch =
        requireNotNull(calendarGson.fromJson(payload, StoredBatch::class.java)) { "导入批次记录无效" }

    /** 共享导入不负责切换活动目标，其新建课表或学期只能在退出该目标后撤销。 */
    private fun deletesActiveSharedTarget(
        batch: StoredBatch,
        profile: TimetableProfileEntity,
        semesterId: Long,
        activeSelection: Long?,
    ): Boolean = batch.shared && batch.createdSemester &&
        (if (batch.newProfile) activeSelection == profile.id else profile.activeSemesterId == semesterId)

    /** 预览与提交共用修订核验，提交须在写入事务内重新读取目标状态。 */
    private suspend fun undoRejection(
        batch: StoredBatch,
        profile: TimetableProfileEntity,
        semesterId: Long,
    ): String? {
        if (batch.afterRevision != targetRevision(semesterId)) {
            return "导入后的课程、学期或日期规则已变化，无法撤销"
        }
        if (batch.newProfile) {
            val changed = batch.createdProfile != profile ||
                semesterDao.getSemestersByProfileOnce(profile.id).map { it.id } != listOf(semesterId)
            if (changed) return "新建课表已有后续编辑，无法撤销"
        }
        return null
    }

    /** 涉及学期、独立作息或活动选择的批次，封锁磁盘快照发布直到提交或补偿完成。 */
    private suspend fun <T> withImportScheduleMutation(required: Boolean, block: suspend () -> T): T =
        if (required) startupSnapshotRuntime.withScheduleMutation(block) else block()

    private suspend fun setRawSelection(profileId: Long?) {
        if (profileId == null) activeSelectionStore.clearSelection() else activeSelectionStore.selectProfile(profileId)
    }

    private suspend fun changeResult(action: suspend () -> ImportChangeResult): ImportChangeResult =
        runSuspendCatching { action() }.getOrElse { ImportChangeResult.Rejected(it.message ?: "导入变更未完成") }

    private suspend fun prepareChanges(request: ImportCommitRequest, mode: ImportApplyMode): ImportChangePreview {
        validateRequest(request)
        val input = request.copy(courses = request.courses.toList(), initialSectionTimes = request.initialSectionTimes?.toList())
        val (revision, changes) = when (val destination = input.destination) {
            is ImportDestination.OverwriteSemester -> {
                val semester = requireSemesterInProfile(destination.semesterId, destination.profileId)
                requireExpectedBinding(input, destination.profileId, semester.id)
                require(input.courses.all { it.endWeek <= semester.weekCount }) { "课程周次超出目标学期" }
                targetRevision(semester.id) to calculateChanges(semester.id, input.courses, mode)
            }
            is ImportDestination.NewSemester -> {
                require(input.expectedSourceBindingId == null) { "同步来源不能创建学期" }
                val profile = requireProfile(destination.profileId)
                digest(listOf(profile.uuid, semesterDao.getSemestersByProfileOnce(profile.id))) to additions(input.courses)
            }
            ImportDestination.NewProfile -> {
                require(input.expectedSourceBindingId == null) { "同步来源不能创建课表" }
                require(!input.newProfileName.isNullOrBlank()) { "新课表名称不能为空" }
                digest(profileDao.getAllProfilesOnce()) to additions(input.courses)
            }
        }
        return ImportChangePreview(input, mode, digest(listOf(revision, input, mode)), changes)
    }

    private fun additions(courses: List<com.dawncourse.core.domain.model.Course>): List<ImportCourseChange> =
        courses.asImportCandidates(0L).mapIndexed { index, course -> ImportCourseChange(index, null, course) }

    private suspend fun calculateChanges(
        semesterId: Long,
        courses: List<com.dawncourse.core.domain.model.Course>,
        mode: ImportApplyMode,
    ): List<ImportCourseChange> = planImportCourses(
        current = courseDao.getCoursesBySemesterOnce(semesterId).map { it.toDomain() },
        incoming = courses.asImportCandidates(semesterId),
        mode = mode,
        protectedCourseIds = run {
            val calendarIds = database.courseCalendarDao().get(semesterId)?.decodePolicy()
                ?.occurrenceOverrides.orEmpty().mapTo(hashSetOf()) { it.courseId }
            calendarIds + settingsRepository.settings.first().courseIdsWithShortNames()
        },
    )

    /** 应用重算后的具体差异，返回真实插入主键以供撤销。 */
    private suspend fun applyChanges(semesterId: Long, changes: List<ImportCourseChange>): List<Long> {
        changes.mapNotNull { it.before?.id }.forEach { courseDao.deleteCourseById(it) }
        val added = changes.mapNotNull { it.after }.map { it.copy(semesterId = semesterId).toEntity() }
        return if (added.isEmpty()) emptyList() else courseDao.insertCourses(added)
    }

    private suspend fun targetRevision(semesterId: Long): String {
        val semester = requireNotNull(semesterDao.getSemesterById(semesterId)) { "目标学期已删除" }
        return digest(listOf(
            requireProfile(semester.profileId).uuid,
            semester,
            courseDao.getCoursesBySemesterOnce(semesterId),
            bindingDao.getBySemesterOnce(semesterId),
            database.courseCalendarDao().get(semesterId),
        ))
    }

    private fun digest(snapshot: Any): String = MessageDigest.getInstance("SHA-256")
        .digest(calendarGson.toJson(snapshot).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private suspend fun storeBatch(
        semesterId: Long,
        before: List<CourseEntity>,
        insertedIds: List<Long> = emptyList(),
        previousSemester: SemesterEntity? = null,
        createdSemester: Boolean = false,
        newProfile: Boolean = false,
        priorSelected: Long? = null,
        changedSelection: Boolean = false,
        previousActiveSemesterId: Long? = null,
        calendarBackup: CalendarBackup? = null,
        shared: Boolean = false,
    ): String {
        val semester = requireNotNull(semesterDao.getSemesterById(semesterId))
        val id = UUID.randomUUID().toString()
        val batch = StoredBatch(
            profileId = semester.profileId,
            afterRevision = targetRevision(semesterId),
            before = before,
            insertedIds = insertedIds,
            previousSemester = previousSemester,
            createdSemester = createdSemester,
            newProfile = newProfile,
            createdProfile = if (newProfile) requireProfile(semester.profileId) else null,
            priorSelected = priorSelected,
            changedSelection = changedSelection,
            previousActiveSemesterId = previousActiveSemesterId,
            changedCourseCount = before.size + insertedIds.size,
            calendarBackup = calendarBackup,
            shared = shared,
        )
        database.importBatchDao().insert(ImportBatchEntity(id, semesterId, calendarGson.toJson(batch)))
        return id
    }

    /** 共享提交在已有 Room 事务内登记同一种撤销批次。 */
    internal suspend fun recordSharedUndo(
        semesterId: Long,
        before: List<CourseEntity>,
        insertedIds: List<Long>,
        previousSemester: SemesterEntity?,
        calendarBackup: CalendarBackup?,
        createdSemester: Boolean,
        newProfile: Boolean,
    ): String = storeBatch(semesterId, before, insertedIds, previousSemester, createdSemester, newProfile,
        calendarBackup = calendarBackup, shared = true)

    /** 在调用方事务内核对归属和撤销批次指纹，返回实际内容所在的当前修订。 */
    internal suspend fun currentSharedReceiptRevision(receipt: SharedImportReceiptEntity): ScopeRevision? {
        val semester = semesterDao.getSemesterById(receipt.semesterId) ?: return null
        if (profileDao.getProfileById(semester.profileId)?.uuid != receipt.profileUuid) return null
        val stamp = database.scheduleChangeDao().read(receipt.profileUuid, receipt.semesterId) ?: return null
        if (stamp.deleted) return null
        val entry = database.importBatchDao().get(receipt.batchId) ?: return null
        if (entry.semesterId != receipt.semesterId) return null
        val batch = try {
            calendarGson.fromJson(entry.payload, StoredBatch::class.java)
        } catch (_: JsonParseException) {
            return null
        } ?: return null
        if (!batch.shared || batch.profileId != semester.profileId || batch.afterRevision != targetRevision(receipt.semesterId)) {
            return null
        }
        return ScopeRevision(stamp.generation, stamp.revision)
    }

    /** null 实体表示提交前没有日期规则行，撤销时恢复缺省继承。 */
    internal data class CalendarBackup(val entity: CourseCalendarEntity?)

    private suspend fun storeLegacyBatch(
        mutation: DatabaseMutation,
        priorSelected: Long?,
        changedSelection: Boolean,
    ): String = when (val changes = mutation.rollback) {
        is Rollback.NewProfile -> storeBatch(
            requireNotNull(mutation.context.semester).id,
            before = emptyList(),
            insertedIds = mutation.insertedIds,
            createdSemester = true,
            newProfile = true,
            priorSelected = priorSelected,
            changedSelection = changedSelection,
        )
        is Rollback.NewSemester -> storeBatch(
            changes.insertedSemesterId,
            before = emptyList(),
            insertedIds = mutation.insertedIds,
            createdSemester = true,
            priorSelected = priorSelected,
            changedSelection = changedSelection,
            previousActiveSemesterId = changes.previousActiveSemesterId,
        )
        is Rollback.OverwriteSemester -> {
            val nowIds = courseDao.getCoursesBySemesterOnce(changes.oldSemester.id).mapTo(hashSetOf()) { it.id }
            storeBatch(
                changes.oldSemester.id,
                before = changes.oldCourses.filterNot { it.id in nowIds },
                insertedIds = mutation.insertedIds,
                previousSemester = changes.oldSemester,
                priorSelected = priorSelected,
                changedSelection = changedSelection,
                previousActiveSemesterId = changes.previousActiveSemesterId,
            )
        }
    }

    /** 持久记录受保护的提交后修订，以及反向变更所需的原值。 */
    private data class StoredBatch(
        val profileId: Long,
        val afterRevision: String,
        val before: List<CourseEntity>,
        val insertedIds: List<Long>,
        val previousSemester: SemesterEntity?,
        val createdSemester: Boolean,
        val newProfile: Boolean,
        val createdProfile: TimetableProfileEntity?,
        val priorSelected: Long?,
        val changedSelection: Boolean,
        val previousActiveSemesterId: Long?,
        val changedCourseCount: Int,
        val calendarBackup: CalendarBackup? = null,
        val shared: Boolean = false,
    )

    override suspend fun preview(request: ImportCommitRequest): Result<ImportCommitImpact> = try {
        Result.success(database.withTransaction {
            when (val destination = request.destination) {
                is ImportDestination.NewSemester -> {
                    val profile = requireProfile(destination.profileId)
                    ImportCommitImpact(
                        destination = destination,
                        profileName = profile.name,
                        semesterName = request.semester.name.trim(),
                        coursesToReplace = 0,
                    )
                }

                ImportDestination.NewProfile -> ImportCommitImpact(
                    destination = destination,
                    profileName = request.newProfileName.orEmpty().trim(),
                    semesterName = request.semester.name.trim(),
                    coursesToReplace = 0,
                )

                is ImportDestination.OverwriteSemester -> {
                    val profile = requireProfile(destination.profileId)
                    val semester = requireSemesterInProfile(destination.semesterId, profile.id)
                    ImportCommitImpact(
                        destination = destination,
                        profileName = profile.name,
                        semesterName = semester.name,
                        coursesToReplace = courseDao.getCoursesBySemesterOnce(semester.id).size,
                    )
                }
            }
        })
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Throwable) {
        Result.failure(failure)
    }

    override suspend fun commit(request: ImportCommitRequest): ImportCommitResult = try {
        mutationGate.withMutation {
            profileSelectionCoordinator.withProfileMutationLock {
                try {
                    validateRequest(request)
                    withImportScheduleMutation(request.expectedSourceBindingId == null) {
                        val selectionPreimage = if (request.expectedSourceBindingId == null) {
                            activeSelectionStore.rawActiveProfileId.first()
                        } else {
                            null
                        }
                        val (mutation, batchId) = database.withTransaction {
                            val applied = commitInTransaction(request)
                            val batch = if (request.expectedSourceBindingId == null) {
                                storeLegacyBatch(applied, selectionPreimage, changedSelection = true)
                            } else {
                                null
                            }
                            applied to batch
                        }
                        // 后台自动更新使用已捕获的固定 binding，绝不能把用户从当前 Profile 切回目标 Profile。
                        if (request.expectedSourceBindingId == null) {
                            try {
                                activeSelectionStore.selectProfile(mutation.context.profile.id)
                            } catch (selectionFailure: Throwable) {
                                val selectionRollbackFailure = withContext(NonCancellable) {
                                    try {
                                        activeSelectionStore.restoreRawSelection(selectionPreimage)
                                        null
                                    } catch (failure: Throwable) {
                                        failure
                                    }
                                }
                                if (selectionRollbackFailure != null) {
                                    selectionFailure.addSuppressed(selectionRollbackFailure)
                                    return@withImportScheduleMutation ImportCommitResult.Inconsistent(
                                        "导入选择写入失败且原选择状态无法确认，已保留新数据等待恢复",
                                    )
                                }
                                val rollbackFailure = withContext(NonCancellable) {
                                    try {
                                        database.withTransaction {
                                            if (batchId != null) database.importBatchDao().delete(batchId)
                                            rollback(mutation.rollback)
                                        }
                                        null
                                    } catch (failure: Throwable) {
                                        failure
                                    }
                                }
                                if (rollbackFailure != null) {
                                    return@withImportScheduleMutation ImportCommitResult.Inconsistent(
                                        "导入选择写入失败且数据补偿失败：${rollbackFailure.message.orEmpty()}",
                                    )
                                }
                                if (selectionFailure is CancellationException) throw selectionFailure
                                return@withImportScheduleMutation ImportCommitResult.Rejected(
                                    "导入未完成：无法保存活动课表选择",
                                )
                            }
                        }
                        ImportCommitResult.Success(
                            activeContext = mutation.context,
                            committedCourseCount = mutation.committedCourseCount,
                            batchId = batchId,
                        )
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Throwable) {
                    ImportCommitResult.Rejected(failure.message ?: "导入目标无效，未写入数据")
                }
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Throwable) {
        ImportCommitResult.Rejected(failure.message ?: "课程数据正在恢复隔离中，未写入导入结果")
    }

    /** Room 事务内按目标写入，并保留刚好足够的回滚信息。 */
    private suspend fun commitInTransaction(request: ImportCommitRequest): DatabaseMutation =
        when (val destination = request.destination) {
            is ImportDestination.NewSemester -> {
                require(request.expectedSourceBindingId == null) { "自动更新不能创建新学期" }
                val profile = requireProfile(destination.profileId)
                val insertedSemester = insertSemester(profile.id, request.semester)
                val insertedIds = insertCourses(request.courses, insertedSemester.id)
                saveInitialSectionTimes(insertedSemester.id, request.initialSectionTimes)
                profileDao.updateActiveSemesterId(profile.id, insertedSemester.id)
                DatabaseMutation(
                    context = context(profile.copy(activeSemesterId = insertedSemester.id), insertedSemester),
                    insertedIds = insertedIds,
                    rollback = Rollback.NewSemester(
                        profileId = profile.id,
                        previousActiveSemesterId = profile.activeSemesterId,
                        insertedSemesterId = insertedSemester.id,
                    ),
                )
            }

            ImportDestination.NewProfile -> {
                require(request.expectedSourceBindingId == null) { "自动更新不能创建新课表" }
                val name = request.newProfileName.orEmpty().trim()
                require(name.isNotEmpty()) { "新课表名称不能为空" }
                val profile = insertProfile(name)
                val semester = insertSemester(profile.id, request.semester)
                val insertedIds = insertCourses(request.courses, semester.id)
                saveInitialSectionTimes(semester.id, request.initialSectionTimes)
                profileDao.updateActiveSemesterId(profile.id, semester.id)
                DatabaseMutation(
                    context = context(profile.copy(activeSemesterId = semester.id), semester),
                    insertedIds = insertedIds,
                    rollback = Rollback.NewProfile(profile.id),
                )
            }

            is ImportDestination.OverwriteSemester -> {
                val profile = requireProfile(destination.profileId)
                val oldSemester = requireSemesterInProfile(destination.semesterId, profile.id)
                requireExpectedBinding(request, profile.id, oldSemester.id)
                val oldCourses = courseDao.getCoursesBySemesterOnce(oldSemester.id)
                val activatesDestination = request.expectedSourceBindingId == null
                val updatedSemester = if (activatesDestination) {
                    oldSemester.copy(name = request.semester.name.trim(), startDate = request.semester.startDate,
                        weekCount = request.semester.weekCount)
                } else oldSemester
                require(updatedSemester.weekCount >= oldSemester.weekCount || oldCourses.none { it.endWeek > updatedSemester.weekCount }) {
                    "新学期周数会截断现有课程，请先调整现有课程"
                }
                require(request.courses.all { it.endWeek <= updatedSemester.weekCount }) { "课程周次超出目标学期" }
                // 没有用户确认的预览时，只允许无歧义的添加。删除只能来自已复核的前台选择。
                val additions = automaticImportAdditions(oldCourses.map { it.toDomain() }, request.courses.asImportCandidates(oldSemester.id))
                if (updatedSemester != oldSemester) semesterDao.updateSemester(updatedSemester)
                val insertedIds = insertCourses(additions, oldSemester.id)
                if (activatesDestination) profileDao.updateActiveSemesterId(profile.id, oldSemester.id)
                val resultingProfile = if (activatesDestination) {
                    profile.copy(activeSemesterId = oldSemester.id)
                } else {
                    profile
                }
                val resultingActiveSemester = when (resultingProfile.activeSemesterId) {
                    null -> null
                    oldSemester.id -> updatedSemester
                    else -> semesterDao.getSemesterById(resultingProfile.activeSemesterId)
                }
                DatabaseMutation(
                    context = context(resultingProfile, resultingActiveSemester),
                    insertedIds = insertedIds,
                    rollback = Rollback.OverwriteSemester(
                        profileId = profile.id,
                        previousActiveSemesterId = profile.activeSemesterId,
                        oldSemester = oldSemester,
                        oldCourses = oldCourses,
                    ),
                )
            }
        }

    /** 同一选择锁与事务内复核固定 binding；UI 切换不改变已捕获任务的提交目标。 */
    private suspend fun requireExpectedBinding(
        request: ImportCommitRequest,
        profileId: Long,
        semesterId: Long,
    ) {
        val expectedBindingId = request.expectedSourceBindingId ?: return
        val binding = bindingDao.getBySemesterOnce(semesterId)
        require(
            binding != null && binding.sourceBindingId == expectedBindingId &&
                binding.profileId == profileId && binding.semesterId == semesterId,
        ) { "同步来源绑定已变化" }
    }

    /** DataStore 选择失败时，仅恢复本次事务变动的 aggregate。 */
    private suspend fun rollback(rollback: Rollback) {
        when (rollback) {
            is Rollback.NewSemester -> {
                courseDao.deleteCoursesBySemester(rollback.insertedSemesterId)
                semesterDao.deleteSemester(
                    requireNotNull(semesterDao.getSemesterById(rollback.insertedSemesterId)),
                )
                profileDao.updateActiveSemesterId(rollback.profileId, rollback.previousActiveSemesterId)
            }

            is Rollback.NewProfile -> {
                courseDao.deleteCoursesByProfile(rollback.profileId)
                semesterDao.deleteByProfile(rollback.profileId)
                profileDao.deleteById(rollback.profileId)
            }

            is Rollback.OverwriteSemester -> {
                courseDao.deleteCoursesBySemester(rollback.oldSemester.id)
                semesterDao.updateSemester(rollback.oldSemester)
                if (rollback.oldCourses.isNotEmpty()) courseDao.insertCourses(rollback.oldCourses)
                profileDao.updateActiveSemesterId(rollback.profileId, rollback.previousActiveSemesterId)
            }
        }
    }

    internal suspend fun insertProfile(name: String): TimetableProfileEntity {
        val sortOrder = (profileDao.getAllProfilesOnce().maxOfOrNull { it.sortOrder } ?: -1) + 1
        val profile = TimetableProfileEntity(
            uuid = UUID.randomUUID().toString(),
            name = name,
            sortOrder = sortOrder,
        )
        return profile.copy(id = profileDao.insert(profile))
    }

    internal suspend fun insertSemester(profileId: Long, spec: NewSemesterSpec): SemesterEntity {
        val semester = SemesterEntity(
            profileId = profileId,
            name = spec.name.trim(),
            startDate = spec.startDate,
            weekCount = spec.weekCount,
        )
        return semester.copy(id = semesterDao.insertSemester(semester))
    }

    /** 与新学期、课程、撤销修订一起提交，失败补偿与撤销由学期外键级联清除。 */
    private suspend fun saveInitialSectionTimes(semesterId: Long, sectionTimes: List<SectionTime>?) {
        if (sectionTimes != null) {
            database.courseCalendarDao().save(CourseCalendarPolicy(defaultSectionTimes = sectionTimes).encodePolicy(semesterId))
        }
    }

    /** 忽略候选对象携带的旧 ID 与 semesterId，防止跨 Profile 写入。 */
    private suspend fun insertCourses(
        courses: List<com.dawncourse.core.domain.model.Course>,
        semesterId: Long,
    ): List<Long> {
        if (courses.isEmpty()) return emptyList()
        return courseDao.insertCourses(courses.asImportCandidates(semesterId).map { it.toEntity() })
    }

    private suspend fun requireProfile(profileId: Long): TimetableProfileEntity =
        requireNotNull(profileDao.getProfileById(profileId)) { "目标课表不存在" }

    private suspend fun requireSemesterInProfile(semesterId: Long, profileId: Long): SemesterEntity {
        val semester = requireNotNull(semesterDao.getSemesterById(semesterId)) { "目标学期不存在" }
        require(semester.profileId == profileId) { "目标学期不属于指定课表" }
        return semester
    }

    private fun validateRequest(request: ImportCommitRequest) {
        require(request.semester.name.trim().isNotEmpty()) { "学期名称不能为空" }
        require(request.semester.weekCount > 0) { "学期周数必须为正数" }
        require(request.destination !is ImportDestination.OverwriteSemester || request.courses.isNotEmpty()) {
            "空导入不能覆盖现有课表"
        }
        request.courses.forEach { course ->
            require(course.name.isNotBlank()) { "课程名称不能为空" }
            require(course.dayOfWeek in 1..7) { "课程星期无效" }
            require(course.startSection > 0 && course.duration > 0) { "课程节次无效" }
            require(course.startWeek > 0 && course.endWeek >= course.startWeek) { "课程周次无效" }
            require(course.endWeek <= request.semester.weekCount) { "课程周次超出学期范围" }
            require(course.weekType in 0..2) { "单双周类型无效" }
        }
    }

    private fun context(profile: TimetableProfileEntity, semester: SemesterEntity?): ActiveTimetableContext =
        ActiveTimetableContext(profile = profile.toDomain(), semester = semester?.toDomain())

    private data class DatabaseMutation(
        val context: ActiveTimetableContext,
        val insertedIds: List<Long>,
        val rollback: Rollback,
    ) {
        val committedCourseCount: Int get() = insertedIds.size
    }

    private sealed interface Rollback {
        data class NewSemester(
            val profileId: Long,
            val previousActiveSemesterId: Long?,
            val insertedSemesterId: Long,
        ) : Rollback

        data class NewProfile(val profileId: Long) : Rollback

        data class OverwriteSemester(
            val profileId: Long,
            val previousActiveSemesterId: Long?,
            val oldSemester: SemesterEntity,
            val oldCourses: List<CourseEntity>,
        ) : Rollback
    }
}
