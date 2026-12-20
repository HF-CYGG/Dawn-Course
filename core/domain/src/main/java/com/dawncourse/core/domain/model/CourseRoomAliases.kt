package com.dawncourse.core.domain.model

// 仅处理已观察到的教室编号、独立的本部前缀和机房后缀间空格。
private val roomLabel = Regex("""(?:本部[\p{Zs}\t]+)?([A-Za-z][A-Za-z0-9]*-[0-9]+[A-Za-z]?)(?:[\p{Zs}\t]*(机房))?""")

private const val TEACHING_CLASS_MARKER = " 教学班:"
private val teacherConfirmationMarkers = listOf(" 教学班组成:", " 考核方式:", " 课程学时组成:")

/** 对比排程内容，保留原始课程与未确认的地点拼写。 */
private fun Course.scheduleKey(): Course {
    val room = if (teacher.isNotBlank()) roomLabel.matchEntire(location) else null
    val rawKey = rawScheduleKey()
    return if (room == null) rawKey else rawKey.copy(location = room.groupValues[1] + room.groupValues[2])
}

/** 原文排程键保留教师、班级文本和地点，忽略独立保存的行身份与外观。 */
private fun Course.rawScheduleKey(): Course =
    copy(id = 0, color = "", note = "", originId = 0, isModified = false, locallyEdited = false)

private data class LegacyTeacher(val instructor: String, val teachingClass: String, val confirmed: Boolean)

/** 后缀中的已知标记才能确认教师富化。单有教学班字段可用于识别冲突。 */
private fun String.legacyTeacher(): LegacyTeacher? {
    val marker = indexOf(TEACHING_CLASS_MARKER)
    if (marker <= 0) return null
    val instructor = substring(0, marker).takeIf(String::isNotBlank) ?: return null
    val fields = substring(marker + TEACHING_CLASS_MARKER.length)
    val confirmation = teacherConfirmationMarkers.mapNotNull { fields.indexOf(it).takeIf { index -> index >= 0 } }.minOrNull()
    val teachingClass = fields.substring(0, confirmation ?: fields.length).takeIf(String::isNotBlank) ?: return null
    return LegacyTeacher(instructor, teachingClass, confirmation != null && TEACHING_CLASS_MARKER !in fields)
}

/**
 * 先按教师及实际排程观察同组课。出现两个不同教学班时使用原教师字段，
 * 避免未写教学班的课程把两个明确不同的班连成一组。
 */
private fun List<Course>.equivalenceKeys(): Map<Course, Course> {
    val teachers = asSequence().map(Course::teacher).distinct().associateWith(String::legacyTeacher)
    val byInstructor = groupBy { course ->
        val key = course.scheduleKey()
        val legacy = teachers.getValue(course.teacher)
        if (legacy == null) key else key.copy(teacher = legacy.instructor)
    }
    return buildMap(size) {
        byInstructor.forEach { (key, rows) ->
            val classes = rows.mapNotNull { teachers.getValue(it.teacher)?.teachingClass }.toSet()
            rows.forEach { course ->
                val legacy = teachers.getValue(course.teacher)
                val keepRawTeacher = legacy != null && (!legacy.confirmed || classes.size != 1)
                put(course, if (keepRawTeacher) key.copy(teacher = course.teacher) else key)
            }
        }
    }
}

/** 按精确字段及教室格式收敛，保留原教师字段供后续匹配。 */
fun List<Course>.collapseRoomAliases(protectedCourseIds: Set<Long> = emptySet()): List<Course> =
    collapseCourseGroups(Course::scheduleKey, protectedCourseIds)

/** 实际课次兼容精确副本和有佐证的旧课程写法，保留原始 ID 与颜色。 */
fun List<Course>.collapseEquivalentCourses(protectedCourseIds: Set<Long>): List<Course> {
    val keys = equivalenceKeys()
    return collapseCourseGroups({ keys.getValue(it) }, protectedCourseIds)
}

private fun List<Course>.collapseCourseGroups(key: (Course) -> Course, protectedCourseIds: Set<Long>): List<Course> {
    val protectedIds = includeFamilyAnchors(protectedCourseIds)
    val hidden = groupBy(key).values.asSequence()
        .filter { rows -> rows.size > 1 && rows.none { it.isProtected(protectedIds) } }
        .flatMap { rows ->
            val representative = rows.minBy { if (it.id > 0) it.id else Long.MAX_VALUE }
            rows.asSequence().filter { it != representative }
        }.toHashSet()
    return if (hidden.isEmpty()) this else filterNot(hidden::contains)
}

/** 原文命中确认课程已存在。别名复用仍需无歧义，已有等价证据足以阻止替换删除。 */
data class ImportCourseEquivalence(
    val reusedCandidates: Set<Course>,
    val retainedCourseIds: Set<Long>,
)

/** 将目标课和候选一起判断，避免不同的显式教学班分别被归并到同一个简写教师。 */
fun List<Course>.matchImportEquivalents(
    incoming: List<Course>,
    protectedCourseIds: Set<Long>,
): ImportCourseEquivalence {
    val keys = (this + incoming).equivalenceKeys()
    val existingGroups = groupBy { keys.getValue(it) }
    val protectedIds = includeFamilyAnchors(protectedCourseIds)
    val reused = hashSetOf<Course>()
    val retained = hashSetOf<Long>()
    incoming.groupBy { keys.getValue(it) }.forEach { (key, candidates) ->
        val existing = existingGroups[key] ?: return@forEach
        existing.mapTo(retained, Course::id)
        val rawKeys = existing.mapTo(hashSetOf(), Course::rawScheduleKey)
        val canReuseAlias = candidates.size == 1 && existing.none { it.isProtected(protectedIds) }
        candidates.filterTo(reused) { candidate ->
            // 原文命中无需选定或改写某条旧行，组内保护仍可阻止用别名推定身份。
            !candidate.isProtected(emptySet()) && (candidate.rawScheduleKey() in rawKeys || canReuseAlias)
        }
    }
    return ImportCourseEquivalence(reused, retained)
}

/** 有调课分支引用的旧版自指锚点也需保留。 */
private fun List<Course>.includeFamilyAnchors(protectedCourseIds: Set<Long>): Set<Long> = asSequence()
    .filter { it.originId > 0 && it.originId != it.id }
    .mapTo(protectedCourseIds.toHashSet(), Course::originId)

private fun Course.isProtected(protectedCourseIds: Set<Long>): Boolean =
    isModified || locallyEdited || note.isNotBlank() || (originId != 0L && originId != id) || id in protectedCourseIds
