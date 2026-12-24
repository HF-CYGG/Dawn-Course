package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject

/** 调整页面打开时确认的课表和学期，避免后续切换重定向编辑。 */
internal data class CourseAdjustmentScope(val profileId: Long, val semesterId: Long, val profileUuid: String)

internal enum class CourseAdjustmentKind(val title: String) {
    STOP("本次停课"),
    ROOM("本次改教室"),
    MOVE("本次改期"),
    ADD("单独补课"),
}

/** 仅使用显式输入的日期、地点及作息；空时间沿用目标日作息。 */
internal data class CourseAdjustmentRequest(
    val kind: CourseAdjustmentKind,
    val course: Course,
    val source: CourseOccurrence?,
    val expected: CourseOccurrenceOverride?,
    val date: LocalDate,
    val location: String? = null,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
)

/** 业务拒绝在表单内保留输入，系统错误使用通用失败提示。 */
internal class CourseAdjustmentRejected(message: String) : IllegalArgumentException(message)

/** 仅生成一个来源调整键对应的文档变更，供仓储在同一事务内验证并保存。 */
class SingleOccurrenceAdjustments @Inject constructor(
    private val resolveOccurrences: ResolveCourseOccurrencesUseCase,
) {
    internal fun apply(
        policy: CourseCalendarPolicy,
        semester: Semester,
        deviceZone: ZoneId,
        fallbackTimes: List<SectionTime>,
        request: CourseAdjustmentRequest,
        adjustmentId: String,
    ): CourseCalendarPolicy {
        val course = request.course
        val zone = policy.resolveZone(deviceZone)
        val source = request.source
        if (source == null && request.kind != CourseAdjustmentKind.ADD) reject("请先选择要调整的实际课次")
        if (source != null) {
            // 课次 ID 在改期或更换作息后仍可保持，须比较用户看到的完整发生信息。
            val visible = resolveOccurrences(
                semester, listOf(course), source.actualDate, source.actualDate, zone, fallbackTimes, policy,
            )
            if (source !in visible) reject("课次已变更，请关闭后重新选择")
        }
        val previous = source?.let { occurrence -> policy.adjustmentFor(occurrence) }
        if (request.kind != CourseAdjustmentKind.ADD && previous != request.expected) {
            reject("这条调整已被修改，请关闭后按最新内容重新编辑")
        }
        val adjustment = when (request.kind) {
            CourseAdjustmentKind.ADD -> CourseOccurrenceOverride(
                id = adjustmentId,
                courseId = course.id,
                originalDate = source?.id?.originalDate ?: request.date,
                actualDate = request.date,
                additional = true,
                location = request.location,
                startTime = request.start,
                endTime = request.end,
            )
            else -> {
                val selected = source ?: reject("请先选择要调整的实际课次")
                val variant = selected.id.variant
                if (variant != null && !variant.startsWith("day-") && previous == null) {
                    reject("课次已变更，请关闭后重新选择")
                }
                val draft = previous ?: CourseOccurrenceOverride(
                    id = adjustmentId,
                    courseId = course.id,
                    originalDate = selected.id.originalDate,
                    actualDate = selected.actualDate,
                    sourceVariant = variant,
                )
                when (request.kind) {
                    CourseAdjustmentKind.STOP -> draft.copy(cancelled = true)
                    CourseAdjustmentKind.ROOM -> draft.copy(location = request.location)
                    CourseAdjustmentKind.MOVE -> {
                        if (request.date == selected.actualDate) reject("请选择与当前上课日不同的日期")
                        draft.copy(actualDate = request.date, startTime = request.start, endTime = request.end)
                    }
                    CourseAdjustmentKind.ADD -> error("补课已单独处理")
                }
            }
        }
        val updated = policy.copy(occurrenceOverrides = if (request.kind == CourseAdjustmentKind.ADD || previous == null) {
            policy.occurrenceOverrides + adjustment
        } else {
            policy.occurrenceOverrides.map { if (it.id == previous.id) adjustment else it }
        })

        if (request.kind == CourseAdjustmentKind.MOVE || request.kind == CourseAdjustmentKind.ADD) {
            validateClock(zone, adjustment, course, policy.sectionTimesOn(adjustment.actualDate, fallbackTimes))
            val expectedVariant = if (adjustment.additional) "extra-${adjustment.id}" else adjustment.sourceVariant
            val changed = resolveOccurrences(
                semester, listOf(course), adjustment.actualDate, adjustment.actualDate, zone, fallbackTimes, updated,
            ).firstOrNull { it.id.originalDate == adjustment.originalDate && it.id.variant == expectedVariant }
            if (changed?.startAt == null || changed.endAt == null) {
                reject("目标日期缺少可用作息，请填写有效的开始和结束时间")
            }
        }
        return updated
    }

    /** 按最新记录比较完整值，避免撤销后来被他人修改的同一规则。 */
    internal fun undo(policy: CourseCalendarPolicy, expected: CourseOccurrenceOverride): CourseCalendarPolicy {
        if (policy.occurrenceOverrides.none { it == expected }) reject("这条调整已变更，请按最新记录重新选择")
        val overrides = if (expected.additional && expected.cancelled) {
            // 停课只改变补课的状态；原补课时间、地点和独立身份都应恢复。
            policy.occurrenceOverrides.map { if (it.id == expected.id) it.copy(cancelled = false) else it }
        } else {
            policy.occurrenceOverrides.filterNot { it.id == expected.id }
        }
        return policy.copy(occurrenceOverrides = overrides)
    }

    private fun validateClock(
        zone: ZoneId,
        adjustment: CourseOccurrenceOverride,
        course: Course,
        sectionTimes: List<SectionTime>,
    ) {
        val explicit = adjustment.startTime != null || adjustment.endTime != null
        val start = if (explicit) adjustment.startTime else sectionTimes.getOrNull(course.startSection - 1)
            ?.startTime?.let(::parseSectionClock)
        val endIndex = course.startSection.toLong() + course.duration - 2
        val scheduledEnd = if (!explicit && endIndex in 0L until sectionTimes.size.toLong()) {
            sectionTimes[endIndex.toInt()].endTime
        } else null
        // 旧作息中的 24:00 表示次日午夜，留空时仍按目标日期的有效作息检查缺口。
        val nextMidnight = scheduledEnd == "24:00"
        val end = when {
            explicit -> adjustment.endTime
            nextMidnight -> LocalTime.MIDNIGHT
            else -> scheduledEnd?.let(::parseSectionClock)
        }
        if (explicit && (start == null || end == null || start == end)) {
            reject("请填写不同的开始和结束时间，或同时留空")
        }
        if (start == null || end == null) return
        val startDate = adjustment.actualDate
        val endDate = if (nextMidnight || end < start) startDate.plusDays(1) else startDate
        if (zone.rules.getValidOffsets(startDate.atTime(start)).isEmpty() ||
            zone.rules.getValidOffsets(endDate.atTime(end)).isEmpty()
        ) reject("上课时刻在该日期的学期时区中不存在，请调整时间")
    }

    private fun reject(message: String): Nothing = throw CourseAdjustmentRejected(message)
}

/** 普通/整日移动、整日副本和独立补课分别匹配完整原始身份。 */
internal fun CourseCalendarPolicy.adjustmentFor(occurrence: CourseOccurrence): CourseOccurrenceOverride? =
    occurrenceOverrides.firstOrNull {
        it.courseId == occurrence.id.courseId && it.originalDate == occurrence.id.originalDate &&
            if (it.additional) occurrence.id.variant == "extra-${it.id}" else occurrence.id.variant == it.sourceVariant
    }

/** 新纪录使用独立于课程基表主键与发生日期的身份。 */
internal fun newCourseAdjustmentId(): String = UUID.randomUUID().toString()

/** 表单日期必须精确到日，拒绝会被宽松解析器自动纠正的值。 */
internal fun parseAdjustmentDate(value: String): LocalDate? =
    value.trim().takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** 明确区分沿用作息、合法时段与非法输入。结束早于开始时由解析器视为次日。 */
internal fun parseAdjustmentTimes(start: String, end: String): Pair<LocalTime?, LocalTime?>? {
    if (start.isBlank() && end.isBlank()) return null to null
    fun parse(value: String): LocalTime? = value.trim().takeIf { it.matches(Regex("[0-9]{2}:[0-9]{2}")) }
        ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
    val from = parse(start) ?: return null
    val to = parse(end) ?: return null
    return (from to to).takeIf { from != to }
}
