package com.dawncourse.core.domain.model

private val horizontalSpaces = Regex("""[\p{Zs}\t]+""")
private val leadingMainCampus = Regex("""^本部[\p{Zs}\t]+(.+)$""")
private val roomSuffixSpace = Regex("""^([A-Za-z][A-Za-z0-9]*(?:-+[0-9]+[A-Za-z]?)+) ([\u4E00-\u9FFF].*)$""")
private val embeddedRoomSuffixSpace = Regex("""^(.* )([A-Za-z][A-Za-z0-9]*(?:-+[0-9]+[A-Za-z]?)+) ([\u4E00-\u9FFF].*)$""")

private const val TEACHING_CLASS_MARKER = " 教学班:"
private val teacherConfirmationMarkers = listOf(" 教学班组成:", " 考核方式:", " 课程学时组成:")

/**
 * 合并连续水平空白，并消除教室编号与中文功能房后缀之间的多余空格
 * （如 "J1-402A 机房" -> "J1-402A机房"、"本部 S1--301 传感器实验室" -> "本部 S1--301传感器实验室"），
 * 保留前导校区/楼群词及其分隔空格。
 */
private fun normalizeRoomSpacing(location: String): String {
    val collapsed = location.trim().replace(horizontalSpaces, " ")
    if (collapsed.isEmpty()) return collapsed
    roomSuffixSpace.matchEntire(collapsed)?.let { match ->
        return match.groupValues[1] + match.groupValues[2]
    }
    embeddedRoomSuffixSpace.matchEntire(collapsed)?.let { match ->
        return match.groupValues[1] + match.groupValues[2] + match.groupValues[3]
    }
    return collapsed
}

/**
 * 规范化教室文本：在空白归一化基础上，剥离历史默认主校区前缀 "本部 "，
 * 保留其他分校区前缀交由同槽位组内唯一前缀规则判定。
 */
private fun canonicalLocation(location: String): String {
    val spaced = normalizeRoomSpacing(location)
    return leadingMainCampus.matchEntire(spaced)?.groupValues?.get(1) ?: spaced
}

/** 折叠教师文本中的多余水平空白，避免老解析器空白差异阻断等价识别。 */
private fun canonicalTeacher(teacher: String): String =
    teacher.trim().replace(horizontalSpaces, " ")

/** 原文排程键保留教师、班级文本和地点，忽略独立保存的行身份与外观。 */
private fun Course.rawScheduleKey(): Course =
    copy(id = 0, color = "", note = "", originId = 0, isModified = false, locallyEdited = false)

private data class LegacyTeacher(val instructor: String, val teachingClass: String, val confirmed: Boolean)

/** 后缀中的已知标记才能确认教师富化。单有教学班字段可用于识别冲突。 */
private fun String.legacyTeacher(): LegacyTeacher? {
    val normalized = canonicalTeacher(this)
    val marker = normalized.indexOf(TEACHING_CLASS_MARKER)
    if (marker <= 0) return null
    val instructor = normalized.substring(0, marker).takeIf(String::isNotBlank) ?: return null
    val fields = normalized.substring(marker + TEACHING_CLASS_MARKER.length)
    val confirmation = teacherConfirmationMarkers
        .mapNotNull { fields.indexOf(it).takeIf { index -> index >= 0 } }
        .minOrNull()
    val teachingClass = fields.substring(0, confirmation ?: fields.length).takeIf(String::isNotBlank) ?: return null
    return LegacyTeacher(instructor, teachingClass, confirmation != null && TEACHING_CLASS_MARKER !in fields)
}

/**
 * 在同一个排程槽位（同课、同师、同时段、同周次）内解析通用地点前缀别名：
 * 若某条完整地点形如 "<校区/楼栋前缀> <短地点>"，且组内对该短地点仅出现唯一一个显式前缀，
 * 则无歧义地归并到短地点；若同一短地点同时出现多个不同前缀（多校区冲突），保留各自原文不误合。
 */
private fun resolveLocationAliases(rows: List<Course>): Map<Course, String> {
    val spacedByRow = rows.associateWith { course ->
        if (course.teacher.isBlank()) course.location else normalizeRoomSpacing(course.location)
    }
    val canonicalByRow = rows.associateWith { course ->
        if (course.teacher.isBlank()) course.location else canonicalLocation(course.location)
    }
    if (rows.size <= 1 || rows.first().teacher.isBlank()) return canonicalByRow

    val nonEmptyLocations = (spacedByRow.values.asSequence() + canonicalByRow.values.asSequence())
        .filter(String::isNotEmpty)
        .distinct()
        .sortedBy(String::length)
        .toList()
    if (nonEmptyLocations.size <= 1) return canonicalByRow

    // 选出组内最短基础地点（本身不是组内任何更短地点的空格分隔后缀）。
    val bases = mutableListOf<String>()
    for (location in nonEmptyLocations) {
        if (bases.none { base -> location.endsWith(" $base") }) {
            bases.add(location)
        }
    }

    // 仅依据保留原始前缀的 spacedByRow 统计每个基础地点的显式前缀集合；匹配多个基础地点视为歧义。
    val matchedBaseByLocation = hashMapOf<String, String>()
    val prefixesByBase = hashMapOf<String, MutableSet<String>>()
    for (location in spacedByRow.values.asSequence().filter(String::isNotEmpty).distinct()) {
        val matches = bases.filter { base -> location == base || location.endsWith(" $base") }
        val base = matches.singleOrNull() ?: continue
        matchedBaseByLocation[location] = base
        if (location != base) {
            val prefix = location.removeSuffix(" $base")
            if (prefix.isNotEmpty()) {
                prefixesByBase.getOrPut(base) { hashSetOf() }.add(prefix)
            }
        }
    }

    return rows.associateWith { course ->
        val spaced = spacedByRow.getValue(course)
        val base = matchedBaseByLocation[spaced]
        if (base != null && prefixesByBase[base]?.size == 1) base else canonicalByRow.getValue(course)
    }
}

/**
 * 先按排程槽位与教师归并通用地点前缀，再在同地点内校验教学班唯一性，
 * 避免未写教学班或未写校区的简写记录把两个明确不同的班级或校区桥接成一组。
 */
private fun List<Course>.equivalenceKeys(): Map<Course, Course> {
    val teachers = asSequence().map(Course::teacher).distinct().associateWith(String::legacyTeacher)
    val bySlotAndInstructor = groupBy { course ->
        val raw = course.rawScheduleKey()
        val legacy = teachers.getValue(course.teacher)
        val instructor = legacy?.instructor ?: canonicalTeacher(course.teacher)
        raw.copy(teacher = instructor, location = "")
    }
    return buildMap(size) {
        bySlotAndInstructor.forEach { (slotKey, slotRows) ->
            val resolvedLocations = resolveLocationAliases(slotRows)
            slotRows.groupBy { resolvedLocations.getValue(it) }.forEach { (resolvedLocation, rows) ->
                val baseKey = slotKey.copy(location = resolvedLocation)
                val classes = rows.mapNotNull { teachers.getValue(it.teacher)?.teachingClass }.toSet()
                rows.forEach { course ->
                    val legacy = teachers.getValue(course.teacher)
                    val keepRawTeacher = legacy != null && (!legacy.confirmed || classes.size != 1)
                    val finalTeacher = if (keepRawTeacher) canonicalTeacher(course.teacher) else baseKey.teacher
                    put(course, baseKey.copy(teacher = finalTeacher))
                }
            }
        }
    }
}

/** 按精确教师及确定性教室格式/历史主校区前缀别名收敛，保留原教师字段供后续匹配。 */
fun List<Course>.collapseRoomAliases(protectedCourseIds: Set<Long> = emptySet()): List<Course> =
    collapseCourseGroups(
        key = { course ->
            val raw = course.rawScheduleKey()
            if (course.teacher.isBlank()) raw else raw.copy(location = canonicalLocation(course.location))
        },
        protectedCourseIds = protectedCourseIds,
    )

/** 实际课次兼容精确副本、通用唯一校区前缀和有佐证的旧教师富化写法，保留干净代表行。 */
fun List<Course>.collapseEquivalentCourses(protectedCourseIds: Set<Long>): List<Course> {
    val keys = equivalenceKeys()
    return collapseCourseGroups({ keys.getValue(it) }, protectedCourseIds)
}

private fun List<Course>.collapseCourseGroups(key: (Course) -> Course, protectedCourseIds: Set<Long>): List<Course> {
    val protectedIds = includeFamilyAnchors(protectedCourseIds)
    val hidden = groupBy(key).values.asSequence()
        .filter { rows -> rows.size > 1 && rows.none { it.isProtected(protectedIds) } }
        .flatMap { rows ->
            // 优先保留非旧版富化尾巴的干净记录，同等条件下保留最早入库的最小正 ID。
            val representative = rows.minWith(
                compareBy<Course>(
                    { it.teacher.legacyTeacher()?.confirmed == true },
                    { if (it.id > 0) it.id else Long.MAX_VALUE },
                ),
            )
            rows.asSequence().filter { it != representative }
        }.toHashSet()
    return if (hidden.isEmpty()) this else filterNot(hidden::contains)
}

/** 原文命中确认课程已存在。别名复用仍需无歧义，已有等价证据足以阻止替换删除。 */
data class ImportCourseEquivalence(
    val reusedCandidates: Set<Course>,
    val retainedCourseIds: Set<Long>,
)

/** 将目标课和候选一起判断，避免不同的显式教学班或校区分别被归并到同一个简写记录。 */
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
