package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopedCourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.core.domain.util.runSuspendCatching
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 日期规则随学期保存，加入现有恢复隔离门禁。 */
class CourseCalendarRepositoryImpl @Inject constructor(
    private val database: AppDatabase,
    private val mutationGate: OperationalDataMutationGate,
    private val resolveOccurrences: ResolveCourseOccurrencesUseCase,
    private val profileSelectionCoordinator: Provider<ProfileSelectionCoordinator>,
    private val startupSnapshotRuntime: StartupSnapshotRuntime,
    private val settingsRepository: Provider<SettingsRepositoryImpl>,
) : CourseCalendarRepository {
    override fun observePolicy(semesterId: Long): Flow<CourseCalendarPolicy> =
        database.courseCalendarDao().observe(semesterId).map { it?.decodePolicy() ?: CourseCalendarPolicy() }

    override fun observeScopedPolicy(scope: ScheduleScope): Flow<ScopedCourseCalendarPolicy?> =
        database.courseCalendarDao().observeScoped(scope.profileUuid, scope.semesterId).map { row ->
            row?.let {
                ScopedCourseCalendarPolicy(
                    semester = it.semester.toDomain(),
                    policy = it.payload?.let { payload -> CourseCalendarEntity(scope.semesterId, payload).decodePolicy() }
                        ?: CourseCalendarPolicy(),
                    generation = it.generation,
                )
            }
        }

    override suspend fun readOccurrences(
        semesterId: Long,
        firstDate: LocalDate,
        lastDate: LocalDate,
        zoneId: ZoneId,
        sectionTimes: List<SectionTime>,
        protectedCourseIds: Set<Long>,
    ): Result<List<CourseOccurrence>> = runSuspendCatching {
        val (semester, courses, policy) = database.withTransaction {
            val semester = requireNotNull(database.semesterDao().getSemesterById(semesterId)) { "目标学期不存在" }
            val courses = database.courseDao().getCoursesBySemesterOnce(semesterId)
            val policy = readPolicy(semesterId)
            Triple(semester.toDomain(), courses.map { it.toDomain() }, policy)
        }
        resolveOccurrences(semester, courses, firstDate, lastDate, zoneId, sectionTimes, policy, protectedCourseIds)
    }

    override suspend fun savePolicy(semesterId: Long, policy: CourseCalendarPolicy): Result<Unit> =
        withCalendarTransaction(semesterId) { saveValidatedPolicy(semesterId, policy, courseIds(semesterId)) }

    override suspend fun updatePolicy(
        semesterId: Long,
        transform: (CourseCalendarPolicy) -> CourseCalendarPolicy,
    ): Result<Unit> = withCalendarTransaction(semesterId) { updatePolicyLocked(semesterId, transform) }

    override suspend fun updatePolicyIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        expectedCourse: Course?,
        expectedSemester: Semester?,
        expectedGeneration: String?,
        transform: (CourseCalendarPolicy) -> CourseCalendarPolicy,
    ): Result<Unit> = withActiveCalendarTransaction(profileId, semesterId, expectedProfileUuid) {
        if (expectedSemester != null && database.semesterDao().getSemesterById(semesterId) != expectedSemester.toEntity()) {
            throw CourseCalendarRepository.UpdateRejected("学期信息已变化，请重新打开")
        }
        if (expectedGeneration != null) {
            val tracked = database.scheduleChangeDao().read(expectedProfileUuid, semesterId)
            if (tracked?.takeUnless { it.deleted }?.generation != expectedGeneration) {
                throw CourseCalendarRepository.UpdateRejected("学期已被替换，请重新打开")
            }
        }
        if (expectedCourse != null) requireCurrentCourse(semesterId, expectedCourse)
        updatePolicyLocked(semesterId, transform)
    }

    override suspend fun updateCoursePolicyIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        expectedCourse: Course,
        transform: (Semester, CourseCalendarPolicy, List<SectionTime>) -> CourseCalendarPolicy,
    ): Result<Unit> = withActiveCalendarTransaction(profileId, semesterId, expectedProfileUuid) {
        requireCurrentCourse(semesterId, expectedCourse)
        val semester = database.semesterDao().getSemesterById(semesterId)?.toDomain()
            ?: throw CourseCalendarRepository.UpdateRejected("目标学期已变化，请重新打开")
        // 全局作息写入也走当前门禁，在规则落盘前不会再变化。
        val fallback = settingsRepository.get().readCommittedSectionTimes()
        updatePolicyLocked(semesterId) { latest -> transform(semester, latest, fallback) }
    }

    /** 从作用域检查到读取并提交最新日历始终在同一 Room 事务中。 */
    private suspend fun withActiveCalendarTransaction(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        write: suspend () -> Unit,
    ): Result<Unit> = runSuspendCatching {
        val updated = profileSelectionCoordinator.get().withActiveScopeTransaction(
            profileId, semesterId, invalidateStartupSnapshot = true,
        ) { profile ->
            if (profile.uuid != expectedProfileUuid) {
                throw CourseCalendarRepository.UpdateRejected("活动课表已变化，请重新打开")
            }
            write()
        }
        updated ?: throw CourseCalendarRepository.UpdateRejected("活动课表或学期已变化，请重新打开")
    }

    private suspend fun requireCurrentCourse(semesterId: Long, expected: Course) {
        if (expected.semesterId != semesterId || expected.id <= 0L ||
            database.courseDao().getCourseById(expected.id)?.toDomain() != expected
        ) {
            throw CourseCalendarRepository.UpdateRejected("课程已变化，请关闭后重新选择")
        }
    }

    /** 非界面调用方仍可在指定学期上保存，复用恢复门禁。 */
    private suspend fun withCalendarTransaction(semesterId: Long, write: suspend () -> Unit): Result<Unit> = runSuspendCatching {
        mutationGate.withProfileMutation {
            startupSnapshotRuntime.withScheduleMutation {
                database.withTransaction {
                    requireNotNull(database.semesterDao().getSemesterById(semesterId)) { "目标学期不存在" }
                    write()
                }
            }
        }
    }

    /** 清除存量中已删除课程的悬空规则，新写入及跨学期引用仍走严格校验。 */
    private suspend fun updatePolicyLocked(semesterId: Long, transform: (CourseCalendarPolicy) -> CourseCalendarPolicy) {
        val ids = courseIds(semesterId)
        val latest = readPolicy(semesterId)
        val missing = latest.occurrenceOverrides.map { it.courseId }.toSet().filterTo(hashSetOf()) { id ->
            id > 0L && id !in ids && database.courseDao().getCourseById(id) == null
        }
        val current = if (missing.isEmpty()) latest else latest.copy(
            occurrenceOverrides = latest.occurrenceOverrides.filterNot { it.courseId in missing },
        )
        saveValidatedPolicy(semesterId, transform(current), ids)
    }

    private suspend fun courseIds(semesterId: Long): Set<Long> =
        database.courseDao().getCoursesBySemesterOnce(semesterId).mapTo(hashSetOf()) { it.id }

    private suspend fun saveValidatedPolicy(semesterId: Long, policy: CourseCalendarPolicy, ids: Set<Long>) {
        validateCalendarPolicy(policy) { it in ids }
        database.courseCalendarDao().save(policy.encodePolicy(semesterId))
    }

    /** 旧学期没有持久化文档时沿用默认规则。 */
    private suspend fun readPolicy(semesterId: Long): CourseCalendarPolicy =
        database.courseCalendarDao().get(semesterId)?.decodePolicy() ?: CourseCalendarPolicy()
}

/** 用 ISO 字符串交换日期和时间，避免 Gson 反射 java.time 内部字段。 */
internal val calendarGson = GsonBuilder()
    .registerTypeAdapter(LocalDate::class.java, calendarTemporalAdapter(LocalDate::parse))
    .registerTypeAdapter(LocalTime::class.java, calendarTemporalAdapter(LocalTime::parse))
    .create()

private fun <T> calendarTemporalAdapter(parse: (String) -> T): TypeAdapter<T> =
    object : TypeAdapter<T>() {
        override fun write(out: JsonWriter, value: T) {
            out.value(value.toString())
        }
        override fun read(input: JsonReader): T = parse(input.nextString())
    }.nullSafe()

internal fun CourseCalendarEntity.decodePolicy(): CourseCalendarPolicy =
    calendarGson.fromJson(payload, CourseCalendarPolicy::class.java)

internal fun CourseCalendarPolicy.encodePolicy(semesterId: Long): CourseCalendarEntity =
    CourseCalendarEntity(semesterId, calendarGson.toJson(this))

/** 禁止具有歧义的日期覆盖、非法移动和跨学期课次，空作息由解析器显示待配置。 */
internal fun validateCalendarPolicy(policy: CourseCalendarPolicy, acceptsCourseId: (Long) -> Boolean) {
    // 同时覆盖数据库保存和备份输入，旧文档缺省值仍继承设备。
    policy.resolveZone(java.time.ZoneOffset.UTC)
    validateCalendarRanges(policy.datedSectionTimes.map { it.firstDate to it.lastDate })
    validateCalendarRanges(policy.teachingDayOverrides.map { it.firstDate to it.lastDate })
    policy.teachingDayOverrides.forEach { rule ->
        if (rule.teachingDate != null) require(rule.firstDate == rule.lastDate) { "套用教学日只支持单日" }
        if (rule.moveOriginal) {
            require(rule.teachingDate != null && rule.teachingDate != rule.firstDate) { "移课须指定不同的原教学日" }
        }
    }
    val movedDates = policy.teachingDayOverrides.filter { it.moveOriginal }.map { it.teachingDate }
    require(movedDates.size == movedDates.distinct().size) { "同一原教学日不能移到多个日期" }
    val ids = hashSetOf<String>()
    val originalOccurrences = hashSetOf<CourseOccurrenceId>()
    policy.occurrenceOverrides.forEach { rule ->
        require(rule.id.isNotBlank() && ids.add(rule.id)) { "课次调整 ID 重复或为空" }
        require(rule.courseId > 0 && acceptsCourseId(rule.courseId)) { "课次调整引用了其他学期或不存在的课程" }
        rule.originalDate.toEpochDay()
        rule.actualDate.toEpochDay()
        rule.sourceVariant?.let { variant ->
            val date = runCatching { LocalDate.parse(variant.removePrefix("day-")) }.getOrNull()
            require(!rule.additional && date != null && variant == "day-$date" && date != rule.originalDate) {
                "课次调整的整日副本标识无效"
            }
        }
        if (!rule.additional) {
            require(originalOccurrences.add(CourseOccurrenceId(rule.courseId, rule.originalDate, rule.sourceVariant))) {
                "同一课次有多条调整"
            }
        }
    }
}

private fun validateCalendarRanges(ranges: List<Pair<LocalDate, LocalDate>>) {
    ranges.forEach { (first, last) -> require(first <= last) { "日期区间倒置" } }
    ranges.sortedBy { it.first }.zipWithNext { a, b ->
        require(a.second < b.first) { "日期区间重叠" }
    }
}
