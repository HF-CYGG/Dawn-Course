package com.dawncourse.core.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.dao.CourseDao
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CourseRepository.DeletedCoursesSnapshot
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import com.dawncourse.core.domain.usecase.hasTeachingOccurrence
import com.dawncourse.core.domain.util.runSuspendCatching
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Provider

/**
 * 课程仓库实现类 (Repository Implementation)
 *
 * 实现了 Domain 层定义的 [CourseRepository] 接口。
 * 负责协调数据的获取和存储，当前主要从本地 Room 数据库获取数据。
 *
 * @property courseDao 注入的 DAO 对象，用于操作数据库
 */
class CourseRepositoryImpl @Inject constructor(
    private val courseDao: CourseDao,
    private val database: AppDatabase,
    private val profileSelectionCoordinator: Provider<ProfileSelectionCoordinator>,
    private val mutationGate: OperationalDataMutationGate,
    private val startupSnapshotRuntime: StartupSnapshotRuntime,
    private val settingsRepository: Provider<SettingsRepositoryImpl>,
    private val detectConflict: DetectConflictUseCase,
) : CourseRepository {

    /**
     * 获取所有课程
     * 将数据库实体 [CourseEntity] 列表映射转换为领域模型 [Course] 列表。
     */
    override fun getAllCourses(): Flow<List<Course>> {
        return courseDao.getAllCourses().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun getCoursesBySemester(semesterId: Long): Flow<List<Course>> {
        return courseDao.getCoursesBySemester(semesterId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    /**
     * 根据 ID 获取课程
     * 将数据库实体转换为领域模型。
     */
    override suspend fun getCourseById(id: Long): Course? {
        return courseDao.getCourseById(id)?.toDomain()
    }

    /**
     * 插入课程
     * 将领域模型转换为数据库实体并保存。
     */
    override suspend fun insertCourse(course: Course): Long {
        return mutationGate.withProfileMutation { courseDao.insertCourse(course.copy(locallyEdited = true).toEntity()) }
    }

    override suspend fun insertCourses(courses: List<Course>): List<Long> {
        return mutationGate.withProfileMutation {
            courseDao.insertCourses(courses.map { it.copy(locallyEdited = true).toEntity() })
        }
    }

    override suspend fun saveCoursesAtomically(
        courses: List<Course>,
        editingCourseId: Long
    ): CourseRepository.AtomicSaveResult = saveWithConstraintRejection {
        mutationGate.withProfileMutation {
            val save = suspend { database.withTransaction { saveCoursesLocked(courses, editingCourseId).asAtomicResult() } }
            // 仅拆分可能重写日期规则里的原课程 ID，保留普通课程编辑的快照节奏。
            if (editingCourseId > 0L && courses.size > 1) startupSnapshotRuntime.withScheduleMutation(save) else save()
        }
    }

    override suspend fun saveCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        courses: List<Course>,
        editingCourseId: Long,
        approvedConflicts: Set<Course>?,
    ): CourseRepository.AtomicSaveResult = saveWithConstraintRejection {
        profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId = profileId,
            semesterId = semesterId,
            invalidateStartupSnapshot = editingCourseId > 0L && courses.size > 1,
        ) {
            saveCoursesLocked(courses, editingCourseId, approvedConflicts = approvedConflicts).asAtomicResult()
        } ?: CourseRepository.AtomicSaveResult.Rejected("活动课表或学期已变化，请重新打开后再试")
    }

    override suspend fun saveCourseEditIfScopeActive(
        profileId: Long,
        profileUuid: String,
        original: Course,
        courses: List<Course>,
        approvedConflicts: Set<Course>,
    ): CourseRepository.ScopedEditResult = saveWithConstraintRejection<CourseRepository.ScopedEditResult>(
        reject = { CourseRepository.ScopedEditResult.Rejected(it) },
    ) {
        profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId, original.semesterId, invalidateStartupSnapshot = courses.size > 1,
        ) { profile ->
            if (profile.uuid != profileUuid || original.id <= 0L || courses.any { it.semesterId != original.semesterId }) {
                return@withActiveScopeTransaction CourseRepository.ScopedEditResult.Rejected(
                    "原课表或课程已变化，请重新打开后再试",
                )
            }
            when (val result = saveCoursesLocked(courses, original.id, original, approvedConflicts)) {
                is RoomCourseSave.Saved -> CourseRepository.ScopedEditResult.Saved(
                    CourseRepository.SavedCourseEdit(profileId, profileUuid, original, result.persisted),
                )
                is RoomCourseSave.Rejected -> CourseRepository.ScopedEditResult.Rejected(result.message)
                is RoomCourseSave.ConflictsChanged -> CourseRepository.ScopedEditResult.ConflictsChanged(result.conflicts)
            }
        } ?: CourseRepository.ScopedEditResult.Rejected("活动课表或学期已变化，请重新打开后再试")
    }

    override suspend fun saveCourseEditShortName(receipt: CourseRepository.SavedCourseEdit, shortName: String) {
        val original = receipt.original
        val saved = receipt.persisted
        require(saved.isNotEmpty() && saved.all { it.id > 0 && it.semesterId == original.semesterId })
        val ids = saved.mapTo(linkedSetOf(), Course::id)
        val applied = profileSelectionCoordinator.get().executeActiveAction(receipt.profileId, original.semesterId) { active ->
            if (active.profile.uuid != receipt.profileUuid || !saved.all { isCurrentCourse(it) }) {
                return@executeActiveAction false
            }
            val obsoleteId = original.id.takeIf { it !in ids }
            if (obsoleteId != null && courseDao.getCourseById(obsoleteId) != null) return@executeActiveAction false
            settingsRepository.get().writeCourseEditShortName(ids, obsoleteId, shortName)
            true
        }
        check(applied == true) { "简称的目标课表或课程已变化" }
    }

    private suspend fun isCurrentCourse(expected: Course): Boolean =
        expected.id > 0L && courseDao.getCourseById(expected.id)?.toDomain() == expected

    override suspend fun deleteCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        courseIds: Set<Long>,
    ): Result<DeletedCoursesSnapshot> = runSuspendCatching {
        val deleted = profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId, semesterId, invalidateStartupSnapshot = true,
        ) { profile ->
            check(profile.uuid == expectedProfileUuid) { "原课表已被替换，请刷新后重新删除" }
            require(courseIds.isNotEmpty()) { "请选择要删除的课程" }
            val current = courseIds.map { id ->
                val row = courseDao.getCourseById(id)
                require(row != null && row.semesterId == semesterId) { "课程已变化或不属于当前学期，请刷新后重试" }
                row
            }
            courseIds.forEach { id -> courseDao.deleteCourseById(id) }
            DeletedCoursesSnapshot(current.map { it.toDomain() }, removeCalendarOverrides(semesterId, courseIds), profile.uuid)
        }
        checkNotNull(deleted) { "活动课表或学期已变化，请重新打开后再试" }
    }

    override suspend fun restoreCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        snapshot: DeletedCoursesSnapshot,
    ): CourseRepository.AtomicSaveResult = saveWithConstraintRejection {
        profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId = profileId,
            semesterId = semesterId,
            invalidateStartupSnapshot = true,
        ) { profile ->
            if (profile.uuid != snapshot.profileUuid) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected("原课表已被替换，无法撤销删除")
            }
            val courses = snapshot.courses
            val ids = courses.mapTo(hashSetOf(), Course::id)
            if (courses.isEmpty() || courses.any { it.semesterId != semesterId || it.id <= 0L }) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                    "待恢复课程不属于当前学期"
                )
            }
            if (ids.size != courses.size || ids.any { courseDao.getCourseById(it) != null }) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                    "课程 ID 已被占用，请刷新后重试"
                )
            }
            if (snapshot.occurrenceOverrides.any { it.courseId !in ids }) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected("待恢复的课次规则不属于本次删除的课程")
            }
            val calendarDao = database.courseCalendarDao()
            val merged = if (snapshot.occurrenceOverrides.isEmpty()) null else {
                val latest = calendarDao.get(semesterId)?.decodePolicy() ?: CourseCalendarPolicy()
                val restored = latest.copy(occurrenceOverrides = latest.occurrenceOverrides + snapshot.occurrenceOverrides)
                val allowed = courseDao.getCoursesBySemesterOnce(semesterId).mapTo(ids.toMutableSet()) { it.id }
                try {
                    validateCalendarPolicy(restored) { it in allowed }
                } catch (failure: IllegalArgumentException) {
                    return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                        "无法恢复课次规则：${failure.message}。请处理日期调整后重试",
                    )
                }
                restored
            }
            courseDao.insertCourses(courses.map { course -> course.toEntity() })
            if (merged != null) calendarDao.save(merged.encodePolicy(semesterId))
            CourseRepository.AtomicSaveResult.Success
        } ?: CourseRepository.AtomicSaveResult.Rejected("活动课表或学期已变化，请重新打开后再试")
    }

    override suspend fun undoRescheduleIfScopeActive(
        profileId: Long,
        semesterId: Long,
        originId: Long,
        expectedProfileUuid: String?,
        expectedCourse: Course?,
    ): CourseRepository.AtomicSaveResult = saveWithConstraintRejection {
        profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId = profileId,
            semesterId = semesterId,
            invalidateStartupSnapshot = true,
        ) { profile ->
            if ((expectedProfileUuid != null && profile.uuid != expectedProfileUuid) ||
                (expectedCourse != null && (expectedCourse.semesterId != semesterId ||
                    (expectedCourse.originId.takeIf { it > 0L } ?: expectedCourse.id) != originId ||
                    !isCurrentCourse(expectedCourse)))
            ) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                    "调课记录已变化，请刷新后重试",
                )
            }
            if (originId <= 0L) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected("课程族标识无效")
            }
            val siblings = courseDao.getCoursesByOriginId(semesterId, originId).map { entity -> entity.toDomain() }
            if (siblings.isEmpty()) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                    "调课记录已变化，请刷新后重试"
                )
            }
            if (siblings.size <= 1 && siblings.none { course -> course.isModified }) {
                return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Success
            }
            val template = siblings.firstOrNull { course -> !course.isModified }
                ?: return@withActiveScopeTransaction CourseRepository.AtomicSaveResult.Rejected(
                    "缺少原课程片段，无法安全撤销调课"
                )
            val allWeeks = siblings.flatMapTo(linkedSetOf()) { course ->
                (course.startWeek..course.endWeek).filter { week ->
                    when (course.weekType) {
                        Course.WEEK_TYPE_ODD -> week % 2 != 0
                        Course.WEEK_TYPE_EVEN -> week % 2 == 0
                        else -> true
                    }
                }
            }
            val restored = convertWeeksToSegments(allWeeks).map { (start, end, type) ->
                template.copy(
                    id = 0L,
                    startWeek = start,
                    endWeek = end,
                    weekType = type,
                    isModified = false,
                    note = "",
                    originId = 0L,
                    locallyEdited = siblings.any { it.locallyEdited },
                )
            }
            siblings.forEach { course -> courseDao.deleteCourseById(course.id) }
            val ids = courseDao.insertCourses(restored.map { course -> course.toEntity() })
            val semester = requireNotNull(database.semesterDao().getSemesterById(semesterId)).toDomain()
            preserveCalendarOverrides(semester, siblings, restored.zip(ids) { course, id -> course.copy(id = id) })
            CourseRepository.AtomicSaveResult.Success
        } ?: CourseRepository.AtomicSaveResult.Rejected("活动课表或学期已变化，请重新打开后再试")
    }

    private sealed interface RoomCourseSave {
        data class Saved(val persisted: List<Course>) : RoomCourseSave
        data class Rejected(val message: String) : RoomCourseSave
        data class ConflictsChanged(val conflicts: List<Course>) : RoomCourseSave
    }

    private fun RoomCourseSave.asAtomicResult(): CourseRepository.AtomicSaveResult = when (this) {
        is RoomCourseSave.Saved -> CourseRepository.AtomicSaveResult.Success
        is RoomCourseSave.Rejected -> CourseRepository.AtomicSaveResult.Rejected(message)
        is RoomCourseSave.ConflictsChanged -> CourseRepository.AtomicSaveResult.Rejected("课程冲突已变化，请核对后重新保存")
    }

    /** 调用方必须持有 Room 事务，冲突证据和实际替换共用一次读取到的课程行。 */
    private suspend fun saveCoursesLocked(
        courses: List<Course>,
        editingCourseId: Long,
        expectedOriginal: Course? = null,
        approvedConflicts: Set<Course>? = null,
    ): RoomCourseSave {
        if (courses.isEmpty()) {
            return RoomCourseSave.Rejected("未选择任何周次，无法保存课程")
        }
        val semesterIds = courses.map { it.semesterId }.toSet()
        if (semesterIds.size != 1 || semesterIds.single() <= 0L) {
            return RoomCourseSave.Rejected("未选择有效学期，无法保存课程")
        }
        val semesterId = semesterIds.single()
        val semester = database.semesterDao().getSemesterById(semesterId)?.toDomain()
        if (semester == null) {
            return RoomCourseSave.Rejected(
                "目标学期不存在或已被删除，请重新选择学期"
            )
        }
        val existing = courseDao.getCoursesBySemesterOnce(semesterId)
        val edited = existing.firstOrNull { it.id == editingCourseId }?.toDomain()
        if (editingCourseId > 0L && edited == null) {
            return RoomCourseSave.Rejected(
                "原课程已被删除，请刷新后重试"
            )
        }
        if (expectedOriginal != null && edited != expectedOriginal) {
            return RoomCourseSave.Rejected("原课表或课程已变化，请重新打开后再试")
        }

        // 精确副本始终拒绝，同一时段的不同课程仍可确认重叠。
        val candidates = courses.map { it.copy(id = 0L, locallyEdited = false).toEntity() }
        val otherRows = existing.filter { it.id != editingCourseId }
        val otherCandidates = otherRows.mapTo(hashSetOf()) { it.copy(id = 0L, locallyEdited = false) }
        if (candidates.size != candidates.toSet().size || candidates.any { it in otherCandidates }) {
            return RoomCourseSave.Rejected("存在重复课程或课程已变化，请刷新后重试")
        }
        if (approvedConflicts != null) {
            val otherCourses = otherRows.map { it.toDomain() }
            val conflicts = candidates.flatMap { detectConflict(it.toDomain(), otherCourses) }.distinct()
            if (conflicts.any { it !in approvedConflicts }) return RoomCourseSave.ConflictsChanged(conflicts)
        }
        if (edited != null && courses.size == 1) {
            val replacement = candidates.single().copy(id = editingCourseId)
                .toDomain().withLocalEditMark(edited).toEntity()
            courseDao.updateCourse(replacement)
            val persisted = listOf(replacement.toDomain())
            preserveCalendarOverrides(semester, listOf(edited), persisted)
            return RoomCourseSave.Saved(persisted)
        }
        if (edited != null) courseDao.deleteCourseById(editingCourseId)
        val ids = courseDao.insertCourses(candidates.map { it.copy(locallyEdited = true) })
        val replacements = candidates.zip(ids) { candidate, id -> candidate.copy(id = id, locallyEdited = true).toDomain() }
        if (edited != null) preserveCalendarOverrides(semester, listOf(edited), replacements)
        return RoomCourseSave.Saved(replacements)
    }

    /** 在事务回滚后将可处理的课程与课次冲突返回给调用方。 */
    private suspend fun saveWithConstraintRejection(
        action: suspend () -> CourseRepository.AtomicSaveResult,
    ): CourseRepository.AtomicSaveResult =
        saveWithConstraintRejection<CourseRepository.AtomicSaveResult>({ CourseRepository.AtomicSaveResult.Rejected(it) }, action)

    private suspend fun <T> saveWithConstraintRejection(
        reject: (String) -> T,
        action: suspend () -> T,
    ): T = try {
        action()
    } catch (failure: CalendarCourseIdentityConflict) {
        reject(failure.message.orEmpty())
    } catch (failure: SQLiteConstraintException) {
        reject("存在重复课程或课程已变化，请刷新后重试")
    }

    private fun convertWeeksToSegments(weeks: Set<Int>): List<Triple<Int, Int, Int>> {
        val pending = weeks.toMutableSet()
        val segments = mutableListOf<Triple<Int, Int, Int>>()
        while (pending.isNotEmpty()) {
            val first = pending.minOrNull() ?: break
            var endAll = first
            while (pending.contains(endAll + 1)) endAll += 1
            var endParity = first
            while (pending.contains(endParity + 2)) endParity += 2
            val allCount = endAll - first + 1
            val parityCount = (endParity - first) / 2 + 1
            if (allCount >= parityCount) {
                segments += Triple(first, endAll, Course.WEEK_TYPE_ALL)
                (first..endAll).forEach(pending::remove)
            } else {
                val type = if (first % 2 == 0) Course.WEEK_TYPE_EVEN else Course.WEEK_TYPE_ODD
                segments += Triple(first, endParity, type)
                (first..endParity step 2).forEach(pending::remove)
            }
        }
        return segments
    }

    /**
     * 更新课程
     */
    override suspend fun updateCourse(course: Course) {
        mutationGate.withProfileMutation {
            database.withTransaction {
                val previous = courseDao.getCourseById(course.id)?.toDomain() ?: return@withTransaction
                val semester = database.semesterDao().getSemesterById(previous.semesterId)?.toDomain()
                val edited = course.withLocalEditMark(previous)
                courseDao.updateCourse(edited.toEntity())
                if (semester != null) preserveCalendarOverrides(semester, listOf(previous), listOf(edited))
            }
        }
    }

    /** 编辑器可重建领域对象，本地编辑标记以事务内旧值和实际业务字段变化为准。 */
    private fun Course.withLocalEditMark(previous: Course): Course = copy(
        locallyEdited = previous.locallyEdited || copy(locallyEdited = previous.locallyEdited) != previous,
    )

    /**
     * 删除课程
     */
    override suspend fun deleteCourse(course: Course) {
        deleteCourseById(course.id)
    }

    /**
     * 根据 ID 删除课程
     */
    override suspend fun deleteCourseById(id: Long) {
        mutationGate.withProfileMutation {
            startupSnapshotRuntime.withScheduleMutation {
                database.withTransaction {
                    val stored = courseDao.getCourseById(id) ?: return@withTransaction
                    courseDao.deleteCourseById(id)
                    removeCalendarOverrides(stored.semesterId, setOf(id))
                }
            }
        }
    }

    /**
     * 批量更新所有课程的时长
     *
     * 调用 DAO 层进行事务处理，确保原子性。
     */
    override suspend fun updateAllCoursesDuration(duration: Int) {
        mutationGate.withProfileMutation { courseDao.updateAllCoursesDuration(duration) }
    }

    override suspend fun getMaxWeekInSemester(semesterId: Long): Int {
        return courseDao.getMaxWeekInSemester(semesterId) ?: 0
    }

    override suspend fun deleteCoursesBySemester(semesterId: Long) {
        mutationGate.withProfileMutation {
            startupSnapshotRuntime.withScheduleMutation {
                database.withTransaction {
                    val deletedIds = courseDao.getCoursesBySemesterOnce(semesterId).mapTo(hashSetOf()) { it.id }
                    courseDao.deleteCoursesBySemester(semesterId)
                    removeCalendarOverrides(semesterId, deletedIds)
                }
            }
        }
    }

    override suspend fun deleteAllCourses() {
        mutationGate.withProfileMutation {
            startupSnapshotRuntime.withScheduleMutation {
                database.withTransaction {
                    val deletedBySemester = courseDao.getAllCoursesOnce().groupBy({ it.semesterId }, { it.id })
                    courseDao.deleteAllCourses()
                    deletedBySemester.forEach { (semesterId, ids) ->
                        removeCalendarOverrides(semesterId, ids.toSet())
                    }
                }
            }
        }
    }

    /** 在永久删除事务内，只移除确实删除的课程所拥有的课次规则。 */
    private suspend fun removeCalendarOverrides(semesterId: Long, deletedIds: Set<Long>): List<CourseOccurrenceOverride> {
        if (deletedIds.isEmpty()) return emptyList()
        val calendarDao = database.courseCalendarDao()
        val policy = calendarDao.get(semesterId)?.decodePolicy() ?: return emptyList()
        val (removed, remaining) = policy.occurrenceOverrides.partition { it.courseId in deletedIds }
        if (removed.isNotEmpty()) {
            calendarDao.save(policy.copy(occurrenceOverrides = remaining).encodePolicy(semesterId))
        }
        return removed
    }

    /** 用原教学日归属映射已确定的课程片段；无法唯一映射时回滚当前课程事务。 */
    private suspend fun preserveCalendarOverrides(semester: Semester, previous: List<Course>, replacements: List<Course>) {
        val calendarDao = database.courseCalendarDao()
        val policy = calendarDao.get(semester.id)?.decodePolicy() ?: return
        val previousById = previous.associateBy(Course::id)
        val zone = policy.resolveZone(ZoneId.systemDefault())
        val inSemester = replacements.filter { it.semesterId == semester.id }
        val updated = policy.occurrenceOverrides.map { rule ->
            val before = previousById[rule.courseId] ?: return@map rule
            val sameRow = inSemester.firstOrNull { it.id == before.id }
            val unchangedRecurrence = sameRow != null && sameRow.dayOfWeek == before.dayOfWeek &&
                sameRow.startWeek == before.startWeek && sameRow.endWeek == before.endWeek && sameRow.weekType == before.weekType
            val target = when {
                unchangedRecurrence -> sameRow
                rule.additional && sameRow != null -> sameRow
                rule.additional && inSemester.size == 1 -> inSemester.single()
                rule.additional && !semester.hasTeachingOccurrence(before, rule.originalDate, zone) -> null
                else -> inSemester.singleOrNull { semester.hasTeachingOccurrence(it, rule.originalDate, zone) }
            } ?: throw CalendarCourseIdentityConflict()
            rule.copy(courseId = target.id)
        }
        if (updated == policy.occurrenceOverrides) return
        val moved = policy.copy(occurrenceOverrides = updated)
        val validIds = courseDao.getCoursesBySemesterOnce(semester.id).mapTo(hashSetOf()) { it.id }
        try {
            validateCalendarPolicy(moved) { it in validIds }
        } catch (failure: IllegalArgumentException) {
            throw CalendarCourseIdentityConflict(failure)
        }
        calendarDao.save(moved.encodePolicy(semester.id))
    }

    private class CalendarCourseIdentityConflict(cause: Throwable? = null) :
        IllegalArgumentException("此操作会影响课次调整，请先在日期规则中处理相关调整后重试", cause)
}
