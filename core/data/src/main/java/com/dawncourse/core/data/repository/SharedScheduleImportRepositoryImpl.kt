package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import com.dawncourse.core.data.local.entity.CourseEntity
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.SharedImportReceiptEntity
import com.dawncourse.core.data.local.entity.TimetableProfileEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SharedCourseEntry
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedImportTargetException
import com.dawncourse.core.domain.model.SharedImportTargetIssue
import com.dawncourse.core.domain.model.SharedScheduleContents
import com.dawncourse.core.domain.model.SharedScheduleImportPreview
import com.dawncourse.core.domain.model.SharedScheduleImportRequest
import com.dawncourse.core.domain.model.SharedScheduleImportResult
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.core.domain.repository.SharedScheduleImportRepository
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import com.dawncourse.core.domain.util.runSuspendCatching
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** 共享只操作用户明确指定的目标，课表、规则、回执和撤销批次同时提交。 */
class SharedScheduleImportRepositoryImpl @Inject constructor(
    private val db: AppDatabase,
    private val gate: OperationalDataMutationGate,
    private val startup: StartupSnapshotRuntime,
    private val imports: ImportCommitRepositoryImpl,
) : SharedScheduleImportRepository {
    override suspend fun preview(request: SharedScheduleImportRequest): Result<SharedScheduleImportPreview> =
        runSuspendCatching {
            val captured = request.capture()
            validate(captured)
            val availability = captured.payload as? SharedImportPayload.Availability
            if (availability != null) return@runSuspendCatching offlinePreview(captured, availability)
            gate.withProfileMutation {
                db.withTransaction {
                    val receipt = reusableReceipt(captured)
                    if (receipt != null) receiptPreview(captured, receipt) else prepare(captured).preview
                }
            }
        }

    override suspend fun commit(
        preview: SharedScheduleImportPreview,
        confirmOverwrite: Boolean,
    ): Result<SharedScheduleImportResult> = runSuspendCatching {
        val request = preview.request.capture()
        val captured = preview.copy(request = request)
        validate(request)
        val availability = request.payload as? SharedImportPayload.Availability
        if (availability != null) {
            require(captured == offlinePreview(request, availability)) { "共享预览已变化" }
            return@runSuspendCatching SharedScheduleImportResult.OpenAvailability(availability.profile)
        }
        gate.withProfileMutation {
            startup.withScheduleMutation {
                db.withTransaction {
                    val receipt = reusableReceipt(request)
                    if (captured.priorImport != null) {
                        if (receipt == null || captured != receiptPreview(request, receipt)) throw expiredReceipt()
                        return@withTransaction receipt.applied(reused = true)
                    }
                    require(!request.overwrites() || confirmOverwrite) { "覆盖指定学期需要二次确认" }
                    if (receipt != null) {
                        if (captured.token != receipt.commitToken) throw expiredReceipt()
                        return@withTransaction receipt.applied(reused = true)
                    }
                    val plan = prepare(request)
                    require(plan.preview == captured) { "目标学期或共享选择已变化，请重新预览" }
                    apply(plan)
                }
            }
        }
    }

    override suspend fun undo(batchId: String) = imports.undo(batchId)

    /** 在同一读事务中捕获目标、旧规则、包内键映射和删除范围。 */
    private suspend fun prepare(request: SharedScheduleImportRequest): Prepared {
        val source = request.schedule()
        val destination = request.destination
        val existing = destination as? SharedImportDestination.ExistingSemester
        val semester = existing?.let { db.semesterDao().getSemesterById(it.scope.semesterId) }
        val profile = when (destination) {
            is SharedImportDestination.NewSemester -> db.timetableProfileDao().getProfileById(destination.profileId)
                ?.takeIf { it.uuid == destination.profileUuid } ?: error("目标课表已变化")
            is SharedImportDestination.ExistingSemester -> {
                val owner = semester?.let { db.timetableProfileDao().getProfileById(it.profileId) }
                require(owner?.uuid == destination.scope.profileUuid) { "目标学期不属于选定课表" }
                owner
            }
            else -> null
        }
        val revision = existing?.let {
            val record = db.scheduleChangeDao().read(it.scope.profileUuid, it.scope.semesterId)
            check(record != null && !record.deleted) { "目标学期已失效" }
            ScopeRevision(record.generation, record.revision)
        }
        val before = semester?.let { db.courseDao().getCoursesBySemesterOnce(it.id) }.orEmpty()
        val oldCalendar = semester?.let { db.courseCalendarDao().get(it.id) }
        val oldPolicy = oldCalendar?.decodePolicy() ?: CourseCalendarPolicy()
        val previousCourses = if (request.overwrites()) before else emptyList()
        val configOnly = existing?.strategy == SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE
        val merge = existing?.strategy == SharedSemesterStrategy.MERGE_SELECTED_COURSES
        val entries = if (configOnly) emptyList() else source.courses
        val currentCourses = before.map { it.toDomain() }
        val sourceSpec = source.semester.copy(weekCount = maxOf(source.semester.weekCount,
            source.courses.maxOfOrNull { it.course.endWeek } ?: 0))
        val targetWeeks = if (merge) requireNotNull(semester).toDomain().effectiveTeachingWeekCount(currentCourses) else sourceSpec.weekCount
        require(entries.all { it.course.endWeek <= targetWeeks }) { "课程周次超出目标学期" }
        val candidates = entries.map { it.copy(course = it.course.asSharedCandidate()) }
        val reuse = if (merge) resolveExisting(candidates, before) else emptyMap()
        val additions = candidates.filter { it.key !in reuse }
        val resultingPolicy = when {
            configOnly -> applySchoolCalendar(requireNotNull(semester), currentCourses, oldPolicy, source.policy)
            merge -> oldPolicy
            else -> source.policy
        }
        val mappedRules = if (configOnly) emptyList() else source.occurrenceOverrides
        val previewInputs = listOf(request, revision, profile?.id, resultingPolicy)
        // 仅课程包的新建日期会按收件设备时区落盘，预览须与实际建学期使用同一天。
        val token = digest(if (request.payload is SharedImportPayload.CoursesOnly && existing == null) {
            previewInputs + sourceSpec
        } else previewInputs)
        val plan = Prepared(request, profile, semester, sourceSpec, oldCalendar, resultingPolicy, mappedRules, reuse, additions,
            previousCourses, preview = SharedScheduleImportPreview(request, revision,
                token, additions.size, previousCourses.size,
                request.overwrites(), schoolTeachingDayOverrides = if (configOnly) source.policy.teachingDayOverrides else emptyList()))

        // 删除前用与真实写入等价的暂用键检查规则归属、冲突和整日副本来源。
        val retained = if (request.overwrites()) emptySet() else before.mapTo(hashSetOf(), CourseEntity::id)
        val temporary = generateSequence(1L) { it + 1 }.filterNot { it in retained }.iterator()
        val ids = reuse + additions.associate { it.key to temporary.next() }
        val provisional = mappedPolicy(plan, ids)
        validateCalendarPolicy(provisional) { it in retained || it in ids.values }
        return plan
    }

    /** 按绝对日期增加目标范围内的作息。冲突时整次拒绝，保留原学期和日期规则。 */
    private fun applySchoolCalendar(semester: SemesterEntity, courses: List<Course>, local: CourseCalendarPolicy,
        incoming: CourseCalendarPolicy): CourseCalendarPolicy {
        val zone = local.resolveZone(ZoneId.systemDefault())
        val start = Instant.ofEpochMilli(semester.startDate).atZone(zone).toLocalDate()
        val end = start.plusWeeks(semester.toDomain().effectiveTeachingWeekCount(courses).toLong()).minusDays(1)
        fun checkDate(date: LocalDate) {
            if (date !in start..end) throw SharedImportTargetException(SharedImportTargetIssue.CALENDAR_OUTSIDE_TERM, date)
        }
        incoming.datedSectionTimes.forEach { rule ->
            checkDate(rule.firstDate)
            checkDate(rule.lastDate)
        }
        incoming.teachingDayOverrides.forEach { rule ->
            checkDate(rule.firstDate)
            checkDate(rule.lastDate)
            rule.teachingDate?.let(::checkDate)
        }
        // 共享教学日只有日期语义。跳过已存在的等价规则，保留本地规则的备注。
        val localTeachingDays = local.teachingDayOverrides.mapTo(hashSetOf()) { it.copy(note = null) }
        val newTeachingDays = incoming.teachingDayOverrides.filterNot { it in localTeachingDays }
        val teaching = mergeCalendarRanges(local.teachingDayOverrides, newTeachingDays) { it.firstDate..it.lastDate }
        teaching.filter { it.moveOriginal }.groupingBy { it.teachingDate }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
            throw SharedImportTargetException(SharedImportTargetIssue.CALENDAR_CONFLICT, it.key)
        }
        return local.copy(
            defaultSectionTimes = incoming.defaultSectionTimes ?: local.defaultSectionTimes,
            datedSectionTimes = mergeCalendarRanges(local.datedSectionTimes, incoming.datedSectionTimes) { it.firstDate..it.lastDate },
            teachingDayOverrides = teaching,
        )
    }

    private fun <T> mergeCalendarRanges(local: List<T>, incoming: List<T>, range: (T) -> ClosedRange<LocalDate>): List<T> {
        val ordered = (local + incoming).distinct().sortedBy { range(it).start }
        ordered.zipWithNext().firstOrNull { (first, second) -> range(first).endInclusive >= range(second).start }?.let {
            throw SharedImportTargetException(SharedImportTargetIssue.CALENDAR_CONFLICT, range(it.second).start)
        }
        return ordered
    }

    /** 只有稳定字段唯一一致的本地课程可用作共享规则映射。 */
    private fun resolveExisting(entries: List<SharedCourseEntry>, before: List<CourseEntity>): Map<String, Long> {
        val stored = before.groupBy { it.toDomain().sharedMatchKey() }
        return buildMap {
            entries.groupBy { it.course.sharedMatchKey() }.forEach { (key, candidates) ->
                val matches = stored[key].orEmpty()
                if (matches.isNotEmpty()) {
                    require(matches.size == 1 && candidates.size == 1) { "目标学期存在重复课程，无法唯一映射共享规则" }
                    put(candidates.single().key, matches.single().id)
                }
            }
        }
    }

    /** 写入前已复核全部计划，最后才登记可复用的收据。 */
    private suspend fun apply(plan: Prepared): SharedScheduleImportResult.Applied {
        val newProfile = plan.request.destination as? SharedImportDestination.NewProfile
        val profile = plan.profile ?: imports.insertProfile(requireNotNull(newProfile).name)
        val spec = plan.sourceSpec
        val semester = plan.semester ?: imports.insertSemester(profile.id, spec)
        val previousSemester = plan.semester?.takeIf { plan.request.overwrites() }
        if (newProfile != null) db.timetableProfileDao().updateActiveSemesterId(profile.id, semester.id)
        if (previousSemester != null) {
            db.courseDao().deleteCoursesBySemester(semester.id)
            db.semesterDao().updateSemester(semester.copy(name = spec.name.trim(), startDate = spec.startDate,
                weekCount = spec.weekCount))
        }
        val added = if (plan.additions.isEmpty()) emptyList() else db.courseDao().insertCourses(
            plan.additions.map { it.course.copy(semesterId = semester.id).toEntity() },
        )
        val ids = plan.existingIds + plan.additions.zip(added).associate { (row, id) -> row.key to id }
        val policy = mappedPolicy(plan, ids)
        val previousPolicy = plan.oldCalendar?.decodePolicy() ?: CourseCalendarPolicy()
        val calendarBackup = if (policy != previousPolicy) {
            db.courseCalendarDao().save(policy.encodePolicy(semester.id))
            ImportCommitRepositoryImpl.CalendarBackup(plan.oldCalendar)
        } else null
        val batchId = imports.recordSharedUndo(semester.id, plan.removals, added, previousSemester, calendarBackup,
            plan.semester == null, newProfile != null)
        val stamp = requireNotNull(db.scheduleChangeDao().read(profile.uuid, semester.id)) { "导入后的学期修订记录缺失" }
        val receipt = SharedImportReceiptEntity(plan.request.packageId.toString(), plan.request.targetKey(),
            plan.request.payloadSha256, batchId, profile.uuid, semester.id, added.size, plan.removals.size,
            stamp.generation, stamp.revision, digest(plan.request), plan.preview.token)
        db.sharedImportReceiptDao().save(receipt)
        return receipt.applied(reused = false)
    }

    private fun mappedPolicy(plan: Prepared, ids: Map<String, Long>): CourseCalendarPolicy {
        if (plan.rules.isEmpty()) return plan.policy
        val existing = plan.policy.occurrenceOverrides
        val byId = existing.associateBy { it.id }
        val copies = plan.policy.teachingDayOverrides.asSequence()
            .filter { !it.moveOriginal && it.firstDate == it.lastDate && it.teachingDate != it.firstDate }
            .associate { "day-${it.firstDate}" to it.teachingDate }
        val additions = plan.rules.mapNotNull { rule ->
            require(rule.override.sourceVariant == null || copies[rule.override.sourceVariant] == rule.override.originalDate) {
                "共享课次引用的教学日副本不存在于目标学期"
            }
            val mapped = rule.override.copy(id = "${plan.request.packageId}/${rule.override.id}", courseId = ids.getValue(rule.courseKey))
            val previous = byId[mapped.id] ?: return@mapNotNull mapped
            // 扩大同包选课范围时复用已经落盘的规则，映射课程或内容变化属于冲突。
            if (previous != mapped) throw SharedImportTargetException(SharedImportTargetIssue.CALENDAR_CONFLICT, mapped.originalDate)
            null
        }
        return plan.policy.copy(occurrenceOverrides = existing + additions)
    }

    private suspend fun reusableReceipt(request: SharedScheduleImportRequest): SharedImportReceiptEntity? {
        val prior = db.sharedImportReceiptDao().byPackage(request.packageId.toString())
        require(prior.all { it.payloadSha256 == request.payloadSha256 }) { "同一共享包 ID 对应不同内容" }
        val receipt = prior.firstOrNull { it.targetKey == request.targetKey() } ?: return null
        val matches = receipt.requestDigest == digest(request) &&
            imports.currentSharedReceiptRevision(receipt)?.generation == receipt.generation
        if (matches) return receipt
        // 新建目标有既有历史时不静默新建副本，用户可选择已经存在的学期或另一个目标。
        if (request.destination !is SharedImportDestination.ExistingSemester) throw expiredReceipt()
        return null
    }

    private fun receiptPreview(request: SharedScheduleImportRequest, receipt: SharedImportReceiptEntity) =
        SharedScheduleImportPreview(request, ScopeRevision(receipt.generation, receipt.revision), digest(receipt), receipt.addedCourseCount,
            receipt.removedCourseCount, requiresOverwriteConfirmation = false, priorImport = receipt.applied(reused = true))

    private fun expiredReceipt() = SharedImportTargetException(SharedImportTargetIssue.RECEIPT_EXPIRED)

    private fun offlinePreview(request: SharedScheduleImportRequest, payload: SharedImportPayload.Availability): SharedScheduleImportPreview {
        val profile = payload.profile
        val token = digest(listOf(request.packageId.toString(), request.payloadSha256, profile.coverage.toString(),
            profile.busy.map { it.toString() }, profile.unknown.map { it.toString() }, profile.expiresAt.toString()))
        return SharedScheduleImportPreview(request, null, token, 0, 0, false)
    }

    private fun validate(request: SharedScheduleImportRequest) {
        require(request.payloadSha256.matches(Regex("[a-f0-9]{64}"))) { "共享包摘要无效" }
        val availability = request.payload as? SharedImportPayload.Availability
        require((availability != null) == (request.destination == SharedImportDestination.OfflineComparison)) { "共享内容与目标不匹配" }
        if (availability != null) {
            val profile = availability.profile
            require(profile.personalUnavailable.isEmpty() && profile.busy.size <= 12_000 && profile.unknown.size <= 12_000 &&
                Duration.between(profile.coverage.start, profile.coverage.end) <= Duration.ofDays(93)) { "忙闲共享范围无效" }
            return
        }
        val newProfile = request.destination as? SharedImportDestination.NewProfile
        require(newProfile == null || newProfile.name.trim().length in 1..160) { "新课表名称无效" }
        val strategy = (request.destination as? SharedImportDestination.ExistingSemester)?.strategy
        val coursesOnly = request.payload as? SharedImportPayload.CoursesOnly
        if (coursesOnly != null) {
            require(strategy == null || strategy == SharedSemesterStrategy.MERGE_SELECTED_COURSES) {
                "仅课程包只支持新建或合并课程"
            }
            require(coursesOnly.startDate.year in 1900..2200) { "共享学期起始日期无效" }
        }
        val schedule = request.schedule()
        require(schedule.semester.name.trim().length in 1..160 && schedule.semester.weekCount in 1..MAX_WEEKS) { "共享学期信息无效" }
        if (request.overwrites() || strategy == SharedSemesterStrategy.MERGE_SELECTED_COURSES ||
            request.payload is SharedImportPayload.SelectedCourses || coursesOnly != null) {
            require(schedule.courses.isNotEmpty()) { "课程包没有可导入的课程" }
        }
        require(schedule.policy.occurrenceOverrides.isEmpty() && schedule.courses.size <= MAX_SHARED_COURSES &&
            schedule.occurrenceOverrides.size <= MAX_SHARED_COURSES) { "共享课程或调整超出限制" }
        val keys = schedule.courses.mapTo(hashSetOf(), SharedCourseEntry::key)
        val rules = schedule.occurrenceOverrides
        require(keys.size == schedule.courses.size && keys.all(COURSE_KEY::matches) &&
            rules.map { it.override.id }.distinct().size == rules.size &&
            rules.all { it.courseKey in keys && RULE_KEY.matches(it.override.id) }) { "共享课程或课次引用无效" }
        require(schedule.courses.all { row ->
            val c = row.course
            c.name.isNotBlank() && c.name.length <= 240 && c.teacher.length <= 160 && c.location.length <= 240 &&
                c.dayOfWeek in 1..7 && c.startSection in 1..MAX_SECTIONS && c.duration in 1..(MAX_SECTIONS + 1 - c.startSection) &&
                c.startWeek in 1..MAX_WEEKS && c.endWeek in c.startWeek..MAX_WEEKS && c.weekType in 0..2
        }) { "共享课程字段无效" }
    }

    private fun SharedScheduleImportRequest.schedule(): SharedScheduleContents = when (val content = payload) {
        is SharedImportPayload.Timetable -> content.schedule
        is SharedImportPayload.SelectedCourses -> content.schedule
        is SharedImportPayload.CoursesOnly -> {
            val start = content.startDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            SharedScheduleContents(NewSemesterSpec(content.semesterName, start, content.weekCount), CourseCalendarPolicy(), content.courses)
        }
        is SharedImportPayload.SchoolConfig -> SharedScheduleContents(content.semester, content.policy, emptyList())
        is SharedImportPayload.Availability -> error("忙闲共享只用于离线比对")
    }

    /** 冻结预览选择，避免外层列表在等待业务写入锁期间改变实际提交。 */
    private fun SharedScheduleImportRequest.capture() = copy(payload = when (val content = payload) {
        is SharedImportPayload.Timetable -> content.copy(schedule = content.schedule.capture())
        is SharedImportPayload.SelectedCourses -> content.copy(schedule = content.schedule.capture())
        is SharedImportPayload.CoursesOnly -> content.copy(courses = content.courses.toList())
        is SharedImportPayload.SchoolConfig -> content.copy(policy = content.policy.capture())
        is SharedImportPayload.Availability -> content
    })

    private fun SharedScheduleContents.capture() = copy(
        policy = policy.capture(), courses = courses.toList(), occurrenceOverrides = occurrenceOverrides.toList(),
    )

    private fun CourseCalendarPolicy.capture() = copy(
        defaultSectionTimes = defaultSectionTimes?.toList(),
        datedSectionTimes = datedSectionTimes.map { it.copy(sectionTimes = it.sectionTimes.toList()) },
        // 共享入口只接收协议字段，直接构造导入请求的调用者也不能传递私有备注。
        teachingDayOverrides = teachingDayOverrides.map { it.copy(note = null) },
        occurrenceOverrides = occurrenceOverrides.toList(),
    )

    private fun SharedScheduleImportRequest.overwrites() =
        (destination as? SharedImportDestination.ExistingSemester)?.strategy == SharedSemesterStrategy.OVERWRITE_SEMESTER

    private fun SharedScheduleImportRequest.targetKey(): String = when (val target = destination) {
        is SharedImportDestination.NewProfile -> "new-profile/${target.name.trim()}"
        is SharedImportDestination.NewSemester -> "new-semester/${target.profileUuid}"
        is SharedImportDestination.ExistingSemester -> "${target.strategy}/${target.scope.profileUuid}/${target.scope.semesterId}"
        SharedImportDestination.OfflineComparison -> error("离线比对没有持久化回执")
    }

    private fun Course.asSharedCandidate() = copy(id = 0, semesterId = 0, originId = 0, isModified = false,
        locallyEdited = false, note = "")

    private fun Course.sharedMatchKey() = asSharedCandidate().copy(color = "")

    private fun SharedImportReceiptEntity.applied(reused: Boolean) = SharedScheduleImportResult.Applied(
        ScheduleScope(profileUuid, semesterId), addedCourseCount, removedCourseCount, batchId, reused,
    )

    private fun digest(value: Any): String = MessageDigest.getInstance("SHA-256")
        .digest(calendarGson.toJson(value).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private data class Prepared(
        val request: SharedScheduleImportRequest,
        val profile: TimetableProfileEntity?,
        val semester: SemesterEntity?,
        val sourceSpec: NewSemesterSpec,
        val oldCalendar: CourseCalendarEntity?,
        val policy: CourseCalendarPolicy,
        val rules: List<com.dawncourse.core.domain.model.SharedOccurrenceRule>,
        val existingIds: Map<String, Long>,
        val additions: List<SharedCourseEntry>,
        val removals: List<CourseEntity>,
        val preview: SharedScheduleImportPreview,
    )

    private companion object {
        // 与 Exchange v1 的课程及规则上限一致。
        const val MAX_SHARED_COURSES = 5_000
        val COURSE_KEY = Regex("c[1-9][0-9]{0,5}")
        val RULE_KEY = Regex("o[1-9][0-9]{0,5}")
    }
}
