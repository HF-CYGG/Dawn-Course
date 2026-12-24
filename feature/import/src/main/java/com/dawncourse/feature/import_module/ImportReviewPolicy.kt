package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.collapseRoomAliases
import com.dawncourse.core.domain.model.matchImportEquivalents
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.toDomainCourse
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

/**
 * 初始化或清空草稿的来源日期，统一更新显示状态、周网格基准和确认状态。
 *
 * @param academicTerm 来源学期，空值表示来源没有提供可核对的学期。
 * @param sourceStartDate 来源提供的有效公历日，空值时使用当地本周一生成预览。
 * @param zone 将公历日换算为学期本地日首的时区。
 * @param today [zone] 中的当前公历日。
 */
internal fun ImportUiState.withReviewSourceDate(
    academicTerm: String? = null,
    sourceStartDate: LocalDate? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
): ImportUiState {
    val previewStartDate = sourceStartDate ?: today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return copy(
        sourceAcademicTerm = academicTerm,
        sourceStartDateConfirmed = false,
        hasConfiguredDraftStartDate = sourceStartDate != null,
        semesterStartDate = previewStartDate.atStartOfDay(zone).toInstant().toEpochMilli(),
    )
}

/** 显示当前落点的真实开学日，预览兜底和仍在读取的既有学期视为未设置。 */
internal fun ImportUiState.reviewStartDate(zone: ZoneId): LocalDate? {
    val timestamp = when (val target = destination) {
        is ImportDestination.OverwriteSemester -> targetSemester
            ?.takeIf { it.id == target.semesterId && it.profileId == target.profileId }?.startDate
        else -> semesterStartDate.takeIf { hasConfiguredDraftStartDate }
    }
    return timestamp?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
}

/** Material 日期选择器用 UTC 日首表示公历日，无日期时由日历显示默认月份。 */
internal fun LocalDate.toImportDatePickerMillis(): Long =
    atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/** 先按 UTC 解出所选公历日，再存为本地日首，避免跨时区时偏移一天。 */
internal fun Long.toImportSemesterStartMillis(zone: ZoneId): Long =
    Instant.ofEpochMilli(this).atOffset(ZoneOffset.UTC).toLocalDate()
        .atStartOfDay(zone).toInstant().toEpochMilli()

/** 即使旧落点残留了覆盖模式，证据不足的草稿也只请求数据层的新增差异。 */
internal fun ImportUiState.reviewApplyMode(): ImportApplyMode =
    if (reviewAllowsReplace) applyMode else ImportApplyMode.MERGE

/** 拒绝过期的覆盖差异，合并预览必须全部是新增项才能交给仓库事务复核。 */
internal fun ImportUiState.acceptsReviewChanges(preview: ImportChangePreview): Boolean =
    reviewAllowsReplace || (preview.mode == ImportApplyMode.MERGE &&
        preview.changes.all { it.before == null && it.after != null })

/** 草稿错误可逐项修正，教师与地点仍沿用业务模型的可选语义。 */
internal fun Course.importProblems(weeks: Int, sections: Int): List<String> = buildList {
    if (name.isBlank() || name == "-") add("课程名")
    if (dayOfWeek !in 1..7) add("星期")
    if (startSection < 1 || duration < 1 || startSection.toLong() + duration - 1 > sections.coerceAtMost(MAX_SECTIONS)) {
        add("节次")
    }
    if (startWeek < 1 || endWeek !in startWeek..weeks.coerceAtMost(MAX_WEEKS)) add("周次")
    else if (weekType !in Course.WEEK_TYPE_ALL..Course.WEEK_TYPE_EVEN ||
        (startWeek..endWeek).none { appearsInImportWeek(it) }
    ) add("单双周")
}

/** 课程周次与网格使用相同的业务模型字段。 */
internal fun Course.appearsInImportWeek(week: Int): Boolean =
    week in startWeek..endWeek && when (weekType) {
        Course.WEEK_TYPE_ALL -> true
        Course.WEEK_TYPE_ODD -> week % 2 == 1
        Course.WEEK_TYPE_EVEN -> week % 2 == 0
        else -> false
    }

internal data class ImportReviewStatus(
    val missing: List<String>,
    val duplicate: Boolean,
    val conflict: Boolean,
    val timeUnconfigured: Boolean,
) {
    val caption: String get() = buildList {
        if (missing.isNotEmpty()) add("待补全：${missing.joinToString("、")}")
        if (duplicate) add("重复")
        if (conflict) add("冲突")
        if (isEmpty()) add("新增")
        if (timeUnconfigured) add("时间待配置")
    }.joinToString(" · ")
}

/** 检查页使用同一份学期、课程和作息输入计算课次及冲突。 */
internal data class ImportReviewCalendar(
    val semester: Semester,
    val existingCourses: List<Course>,
    val policy: CourseCalendarPolicy,
    val sectionTimes: List<SectionTime>,
    val zoneId: ZoneId,
    /** 随目标课表传入已设置简称的课程 ID。 */
    val protectedCourseIds: Set<Long> = emptySet(),
)

internal data class ImportReviewLesson(val candidateIndex: Int?, val occurrence: CourseOccurrence)

internal data class ImportReviewProjection(
    val firstDate: LocalDate,
    val lessons: List<ImportReviewLesson>,
    val statuses: List<ImportReviewStatus>,
)

/** 使用实际发生日与起止时刻检查冲突，草稿 ID 只在内存使用。 */
internal fun inspectImportCourses(
    candidates: List<ParsedCourse>,
    calendar: ImportReviewCalendar,
    sections: Int,
): ImportReviewProjection {
    val (semester, existing, policy, sectionTimes, zoneId) = calendar
    val courses = candidates.mapIndexed { index, course ->
        course.toDomainCourse().copy(id = -index.toLong() - 1, semesterId = semester.id)
    }
    val missing = courses.map { it.importProblems(semester.weekCount, sections) }
    val known = existing.mapTo(mutableSetOf(), Course::importScheduleKey)
    // 草稿只用有效且原值不同的候选确认别名，保持候选顺序和索引。
    val valid = courses.filterIndexed { index, _ -> missing[index].isEmpty() }.distinctBy(Course::importScheduleKey)
    val projected = valid.collapseRoomAliases()
    val projectedIds = projected.mapTo(hashSetOf(), Course::id)
    val protectedIds = policy.occurrenceOverrides.mapTo(calendar.protectedCourseIds.toHashSet()) { it.courseId }
    val reusedCandidates = existing.matchImportEquivalents(projected, protectedIds).reusedCandidates
    val duplicate = courses.mapIndexed { index, course ->
        !known.add(course.importScheduleKey()) || (missing[index].isEmpty() &&
            (course.id !in projectedIds || course in reusedCandidates))
    }
    val newCourses = courses.filterIndexed { index, _ -> missing[index].isEmpty() && !duplicate[index] }

    val first = Instant.ofEpochMilli(semester.startDate).atZone(zoneId).toLocalDate()
    val last = first.plusDays(semester.weekCount.coerceIn(1, MAX_WEEKS) * 7L - 1)
    val outsideDates = (
        policy.teachingDayOverrides.filter { it.teachingDate != null }.map { it.firstDate } +
            policy.occurrenceOverrides.map { it.actualDate }
        ).filterNot { it in first..last }.distinct()
    val dateRanges = listOf(first..last) + outsideDates.map { it..it }
    val resolver = ResolveCourseOccurrencesUseCase()
    val slots = dateRanges.flatMap { dates ->
        resolver(
            semester, existing + newCourses, dates.start, dates.endInclusive, zoneId, sectionTimes, policy,
            protectedCourseIds = calendar.protectedCourseIds,
        )
    }
    val byDate = slots.groupBy { it.actualDate }
    val candidateSlots = slots.filter { it.course.id < 0 }.groupBy { it.course.id }
    val detection = DetectConflictUseCase()
    val statuses = courses.mapIndexed { index, course ->
        val occurrences = candidateSlots[course.id].orEmpty()
        val conflict = occurrences.any { occurrence ->
            if (occurrence.startAt == null || occurrence.endAt == null) return@any false
            // 跨午夜课次最多跨一天，比较同日及相邻日期。
            val neighbours = (-1L..1L).flatMap { offset ->
                byDate[occurrence.actualDate.plusDays(offset)].orEmpty()
            }
            detection(occurrence, neighbours).isNotEmpty()
        }
        ImportReviewStatus(missing[index], duplicate[index], conflict, occurrences.any { it.startAt == null })
    }
    val lessons = slots.map { ImportReviewLesson(it.course.id.takeIf { id -> id < 0 }?.let { id -> (-id - 1).toInt() }, it) }
    return ImportReviewProjection(first, lessons, statuses)
}

private fun Course.importScheduleKey(): Course = copy(
    id = 0, semesterId = 0, color = "", note = "", isModified = false, originId = 0, locallyEdited = false,
)

/** 现有记录可能早于来源标记，移除须由用户逐条选择。 */
internal fun initialImportSelection(changes: List<ImportCourseChange>): Set<Int> =
    changes.filter { it.after != null }.mapTo(mutableSetOf()) { it.id }
