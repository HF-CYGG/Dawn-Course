package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.collapseRoomAliases
import com.dawncourse.core.domain.model.matchImportEquivalents

/** 导入候选的 ID 和调课关系属于来源，由本地目标重新建立。 */
internal fun List<Course>.asImportCandidates(semesterId: Long): List<Course> = map {
    it.copy(id = 0L, semesterId = semesterId, originId = 0L, isModified = false, locallyEdited = false)
}.distinct().collapseRoomAliases()

/** 同步来源只能证明目标学期。疑似本地编辑、旧调课或有歧义的课留给前台确认。 */
internal fun automaticImportAdditions(current: List<Course>, incoming: List<Course>): List<Course> {
    val byName = current.groupBy(Course::name)
    val anchors = current.legacyFamilyAnchors()
    return incoming.filterNot { candidate ->
        byName[candidate.name].orEmpty().any { stored ->
            // 本地编辑可同时改变教师和时段。同名候选留给前台逐项确认。
            if (stored.locallyEdited) return@any true
            val sameSlot = stored.dayOfWeek == candidate.dayOfWeek && stored.startSection == candidate.startSection &&
                stored.duration == candidate.duration
            val possibleSameTeacher = stored.teacher == candidate.teacher ||
                stored.teacher.isBlank() || candidate.teacher.isBlank()
            // 旧调课改过上课日、周次或地点，不能用当前片段的排程否定原课程身份。
            possibleSameTeacher && (sameSlot || stored.isLegacyFamilyMember(anchors))
        }
    }
}

/** 只有教师地点和排程都明确匹配时才复用本地记录；不猜测课程改名或换教师。 */
internal fun planImportCourses(
    current: List<Course>,
    incoming: List<Course>,
    mode: ImportApplyMode,
    protectedCourseIds: Set<Long>,
): List<ImportCourseChange> {
    val anchors = current.legacyFamilyAnchors()
    val existingBySchedule = current.groupBy { it.exchangeKey() }
    val equivalents = current.matchImportEquivalents(incoming, protectedCourseIds)
    val incomingBySchedule = incoming.filterNot(equivalents.reusedCandidates::contains).groupBy { it.exchangeKey() }
    val additions = mutableListOf<Course>()
    incomingBySchedule.forEach { (key, candidates) ->
        val rows = existingBySchedule[key].orEmpty()
        val available = rows.toMutableList()
        val unmatched = candidates.filter { candidate ->
            val exact = available.firstOrNull {
                it.note == candidate.note && it.color == candidate.color
            } ?: return@filter true
            available.remove(exact)
            false
        }
        val remaining = available.singleOrNull()
        val canReuseRemaining = remaining != null && unmatched.size == 1 &&
            !remaining.isModified && remaining.originId in setOf(0L, remaining.id)
        if (!canReuseRemaining) additions.addAll(unmatched)
    }
    val removals = if (mode == ImportApplyMode.MERGE) emptyList() else current.filter { row ->
        !row.isLegacyFamilyMember(anchors) && !row.locallyEdited && row.id !in protectedCourseIds &&
            row.id !in equivalents.retainedCourseIds && row.note.isBlank()
    }
    return buildList {
        additions.forEach { add(ImportCourseChange(size, before = null, after = it)) }
        removals.forEach { add(ImportCourseChange(size, before = it, after = null)) }
    }
}

private fun List<Course>.legacyFamilyAnchors(): Set<Long> = asSequence()
    .filter { it.originId > 0L && it.originId != it.id }.mapTo(hashSetOf(), Course::originId)

private fun Course.isLegacyFamilyMember(anchors: Set<Long>): Boolean =
    isModified || (originId > 0L && originId != id) || id in anchors

private fun Course.exchangeKey(): Course = copy(
    id = 0, color = "", note = "", originId = 0, isModified = false, locallyEdited = false,
)
