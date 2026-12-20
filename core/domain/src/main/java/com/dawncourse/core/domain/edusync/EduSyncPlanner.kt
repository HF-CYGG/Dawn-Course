package com.dawncourse.core.domain.edusync

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import java.security.MessageDigest

/** 事务外验证数据边界，事务内基于当前课程和上次可信远端基线计算差异。 */
object EduSyncPlanner {
    private const val MAX_ROWS = 2_000
    private const val MAX_PAYLOAD_BYTES = 700_000

    /** 适配器使用同一规范化摘要，拒绝验证后被替换或被裁切的课程列表。 */
    fun digest(rows: List<EduSyncRemoteCourse>): String {
        val md = MessageDigest.getInstance("SHA-256")
        var size = 0
        rows.forEach { row ->
            val course = row.course
            listOf(row.key?.remoteCourseId.orEmpty(), row.key?.remoteScheduleId.orEmpty(), course.name,
                course.teacher, course.location, course.dayOfWeek.toString(), course.startSection.toString(),
                course.duration.toString(), course.startWeek.toString(), course.endWeek.toString(),
                course.weekType.toString()).forEach { field ->
                val bytes = field.toByteArray(Charsets.UTF_8)
                size += bytes.size
                require(size <= MAX_PAYLOAD_BYTES) { "教务课程体积超出限制" }
                md.update("${bytes.size}:".toByteArray(Charsets.US_ASCII))
                md.update(bytes)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 只有明确授权、来源校验、目标学期和完整结果同时成立时才允许比对。 */
    fun validate(lease: EduSyncLease, source: EduSyncRemoteSnapshot, weekCount: Int): EduSyncRemoteSnapshot {
        require(source.target == lease.target && source.remoteTermKey == lease.remoteTermKey) { "教务来源或学期与授权目标不一致" }
        require(source.authenticated && source.tlsVerified && source.sourceVerified && source.complete) { "教务结果未通过真实性校验" }
        val rows = source.rows.toList()
        require(rows.size <= MAX_ROWS && source.confirmedEmpty == rows.isEmpty()) { "空表未经确认或课程数量无效" }
        val keys = rows.mapNotNull(EduSyncRemoteCourse::key)
        require(keys.distinct().size == keys.size && keys.all { validKey(it.remoteCourseId) && validKey(it.remoteScheduleId) }) {
            "教务课程标识重复或非法"
        }
        require(rows.filter { it.key == null }.map { transferable(it.course) }.distinct().size == rows.count { it.key == null }) {
            "教务结果包含重复的未标识课程"
        }
        require(rows.all { row ->
            val c = row.course
            c.name.isNotBlank() && validText(c.name, 240) && validText(c.teacher, 160) && validText(c.location, 240) &&
                c.dayOfWeek in 1..7 && c.startSection in 1..MAX_SECTIONS && c.duration in 1..(MAX_SECTIONS + 1 - c.startSection) &&
                c.startWeek in 1..weekCount && c.endWeek in c.startWeek..weekCount && c.weekType in 0..2
        }) { "教务课程字段无效" }
        require(digest(rows) == source.payloadSha256) { "教务课表摘要不匹配" }
        return source.copy(rows = rows.map { it.copy(course = transferable(it.course)) })
    }

    /** 匹配只在固定来源内生效。未绑定的课程仍由本地保有。 */
    fun plan(
        runId: String,
        baseline: List<EduSyncBaseline>,
        local: List<Course>,
        remote: EduSyncRemoteSnapshot,
        protectedIds: Set<Long>,
        approvedWeakRows: Map<String, Long> = emptyMap(),
    ): EduSyncReview {
        val localById = local.associateBy(Course::id)
        val localByName = local.groupBy { it.name.trim() }
        val base = baseline.associateBy(EduSyncBaseline::key)
        val boundLocalIds = baseline.mapNotNull(EduSyncBaseline::localId).toSet()
        val exactLocal = local.groupBy(::transferable)
        val incomingCounts = remote.rows.groupingBy { it.course }.eachCount()
        val returnedKeys = remote.rows.mapNotNull(EduSyncRemoteCourse::key).toSet()
        val hasWeakRows = remote.rows.any { it.key == null }
        val representedAsWeak = remote.rows.filter { it.key == null }.mapNotNull { row ->
            approvedWeakRows[weakFingerprint(row.course)]?.takeIf(localById::containsKey)
                ?: exactLocal[row.course]?.singleOrNull()?.id
        }.toSet()
        val missing = baseline.filter { it.key !in returnedKeys && it.localId !in representedAsWeak }
        val largeRemoval = baseline.isNotEmpty() && missing.size * 10 > baseline.size * 3
        val risks = buildSet {
            if (remote.confirmedEmpty) add(EduSyncRisk.CONFIRMED_EMPTY)
            if (largeRemoval) add(EduSyncRisk.LARGE_REMOVAL)
        }.toMutableSet()
        val changes = buildList {
            remote.rows.forEachIndexed { index, row ->
                val previous = base[row.key]
                val actual = previous?.localId?.let(localById::get)
                val id = "remote-$index"
                val exact = exactLocal[row.course].orEmpty()
                if (row.key == null) {
                    if (approvedWeakRows[weakFingerprint(row.course)] in localById || exact.size == 1) return@forEachIndexed
                    val candidates = localByName[row.course.name.trim()].orEmpty()
                    risks += EduSyncRisk.MANUAL_MATCH
                    add(EduSyncChange(id, EduSyncChangeKind.LEGACY_UNKNOWN, null, candidates.singleOrNull(), row.course,
                        requiresDecision = true, canAdoptRemote = exact.isEmpty()))
                } else if (previous == null || actual == null) {
                    if (previous?.remote?.let(::transferable) == row.course ||
                        (incomingCounts[row.course] == 1 && exact.singleOrNull()?.id?.let { it !in boundLocalIds } == true)
                    ) return@forEachIndexed
                    val candidates = localByName[row.course.name.trim()].orEmpty()
                    if (previous != null || candidates.isNotEmpty()) {
                        risks += EduSyncRisk.MANUAL_MATCH
                        add(EduSyncChange(id, EduSyncChangeKind.LEGACY_UNKNOWN, row.key, candidates.singleOrNull(), row.course,
                            requiresDecision = true, canAdoptRemote = true))
                    } else add(EduSyncChange(id, EduSyncChangeKind.ADD, row.key, null, row.course, false, true))
                } else {
                    val update = mergeFields(previous.remote, actual, row.course, protectedIds)
                    val conflict = update.conflicts.isNotEmpty() || update.protectedFields.isNotEmpty()
                    if (!conflict && update.keepLocal == actual) return@forEachIndexed
                    if (conflict) risks += EduSyncRisk.LOCAL_CHANGES
                    add(EduSyncChange(id, if (conflict) EduSyncChangeKind.CONFLICT else EduSyncChangeKind.UPDATE,
                        row.key, actual, row.course, requiresDecision = conflict,
                        canAdoptRemote = !conflict || update.adoptRemote != update.keepLocal, update = update))
                }
            }
            missing.forEachIndexed { index, previous ->
                val actual = previous.localId?.let(localById::get) ?: return@forEachIndexed
                val editable = canRemove(actual, previous, protectedIds)
                if (!editable) risks += EduSyncRisk.LOCAL_CHANGES
                add(EduSyncChange("missing-$index", if (editable) EduSyncChangeKind.REMOVE else EduSyncChangeKind.CONFLICT,
                    previous.key, actual, null, requiresDecision = !editable || largeRemoval || remote.confirmedEmpty || hasWeakRows,
                    canAdoptRemote = editable))
            }
        }
        return EduSyncReview(runId, risks, changes)
    }

    /** 已采用的无标识候选仍由本地拥有。指纹只用于避免重复新增。 */
    fun weakFingerprint(course: Course): String = digest(listOf(EduSyncRemoteCourse(null, course)))

    private fun mergeFields(base: Course, local: Course, remote: Course, protectedIds: Set<Long>): EduSyncCourseUpdate {
        val conflicts = mutableSetOf<EduSyncField>()
        val protected = mutableSetOf<EduSyncField>()
        val keepSchedule = hasProtectedSchedule(local, protectedIds)

        fun merged(adopt: Boolean): Course {
            fun <T> choose(field: EduSyncField, old: T, here: T, there: T): T = when {
                there == old || there == here -> here
                keepSchedule && field in SCHEDULE_FIELDS -> {
                    protected += field
                    here
                }
                here == old -> there
                else -> {
                    conflicts += field
                    if (adopt) there else here
                }
            }

            return local.copy(
                name = choose(EduSyncField.NAME, base.name, local.name, remote.name),
                teacher = choose(EduSyncField.TEACHER, base.teacher, local.teacher, remote.teacher),
                location = choose(EduSyncField.LOCATION, base.location, local.location, remote.location),
                dayOfWeek = choose(EduSyncField.DAY, base.dayOfWeek, local.dayOfWeek, remote.dayOfWeek),
                startSection = choose(EduSyncField.START_SECTION, base.startSection, local.startSection, remote.startSection),
                duration = choose(EduSyncField.DURATION, base.duration, local.duration, remote.duration),
                startWeek = choose(EduSyncField.START_WEEK, base.startWeek, local.startWeek, remote.startWeek),
                endWeek = choose(EduSyncField.END_WEEK, base.endWeek, local.endWeek, remote.endWeek),
                weekType = choose(EduSyncField.WEEK_TYPE, base.weekType, local.weekType, remote.weekType),
            )
        }

        var keep = merged(adopt = false)
        var adopt = merged(adopt = true)
        // 分别合法的字段仍可能组合出非法区间，此时对整组区间请求确认。
        if (!keepSchedule && (!validSections(keep) || !validSections(adopt)) &&
            (local.startSection != remote.startSection || local.duration != remote.duration)
        ) {
            conflicts += SECTION_FIELDS
            keep = keep.copy(startSection = local.startSection, duration = local.duration)
            adopt = adopt.copy(startSection = remote.startSection, duration = remote.duration)
        }
        if (!keepSchedule && (!validWeeks(keep) || !validWeeks(adopt)) &&
            (local.startWeek != remote.startWeek || local.endWeek != remote.endWeek)
        ) {
            conflicts += WEEK_RANGE_FIELDS
            keep = keep.copy(startWeek = local.startWeek, endWeek = local.endWeek)
            adopt = adopt.copy(startWeek = remote.startWeek, endWeek = remote.endWeek)
        }
        return EduSyncCourseUpdate(keep, adopt, conflicts, protected)
    }

    /** 采用可写教务字段时，尚未确认的受保护字段仍保留原基线。 */
    fun retainProtectedBaseline(base: Course, proposed: Course, protected: Set<EduSyncField>): Course = proposed.copy(
        location = if (EduSyncField.LOCATION in protected) base.location else proposed.location,
        dayOfWeek = if (EduSyncField.DAY in protected) base.dayOfWeek else proposed.dayOfWeek,
        startSection = if (EduSyncField.START_SECTION in protected) base.startSection else proposed.startSection,
        duration = if (EduSyncField.DURATION in protected) base.duration else proposed.duration,
        startWeek = if (EduSyncField.START_WEEK in protected) base.startWeek else proposed.startWeek,
        endWeek = if (EduSyncField.END_WEEK in protected) base.endWeek else proposed.endWeek,
        weekType = if (EduSyncField.WEEK_TYPE in protected) base.weekType else proposed.weekType,
    )

    /** 同步字段的规范形式，与本地附加信息和外部携带的本地 ID 无关。 */
    fun transferable(course: Course): Course = course.copy(id = 0, semesterId = 0, color = "", originId = 0,
        isModified = false, locallyEdited = false, note = "")

    private fun canRemove(local: Course, baseline: EduSyncBaseline, protectedIds: Set<Long>): Boolean =
        !local.locallyEdited && !hasProtectedSchedule(local, protectedIds) && local.color.isBlank() && local.note.isBlank() &&
            transferable(local) == transferable(baseline.remote)

    private fun hasProtectedSchedule(course: Course, protectedIds: Set<Long>): Boolean =
        course.isModified || (course.originId > 0 && course.originId != course.id) || course.id in protectedIds

    private fun validSections(course: Course): Boolean =
        course.startSection in 1..MAX_SECTIONS && course.duration in 1..(MAX_SECTIONS + 1 - course.startSection)

    private fun validWeeks(course: Course): Boolean =
        course.startWeek in 1..MAX_WEEKS && course.endWeek in course.startWeek..MAX_WEEKS

    private val SECTION_FIELDS = setOf(EduSyncField.START_SECTION, EduSyncField.DURATION)
    private val WEEK_RANGE_FIELDS = setOf(EduSyncField.START_WEEK, EduSyncField.END_WEEK)
    private val SCHEDULE_FIELDS = SECTION_FIELDS + WEEK_RANGE_FIELDS + setOf(EduSyncField.LOCATION, EduSyncField.DAY, EduSyncField.WEEK_TYPE)

    private fun validKey(key: String): Boolean = key.isNotBlank() && validText(key, 128)
    private fun validText(text: String, max: Int): Boolean = text.length <= max && text.none(Char::isISOControl)
}
