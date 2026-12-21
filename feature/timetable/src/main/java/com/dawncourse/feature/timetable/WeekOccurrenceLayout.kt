package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

/** 同一组纵坐标同时供课程、空格、分割线和左轴使用。 */
internal data class WeekOccurrenceLayout(
    val rows: List<WeekSectionRow>,
    val height: Float,
    val commonTimes: List<SectionTime>,
    val items: List<TimetableLayoutItem>,
    private val clocksByDate: Map<LocalDate, WeekGridClock>,
) {
    /** 只对当前页真实日期内已有可绘制作息或课次的时段返回坐标。 */
    fun currentTimePosition(now: Instant, zone: ZoneId): Float? {
        val clock = clocksByDate[now.atZone(zone).toLocalDate()] ?: return null
        if (now < clock.visibleStart || now >= clock.visibleEnd) return null
        return positionAt(now, clock.anchors, endBoundary = false)
    }
}

internal data class WeekSectionRow(val top: Float, val bottom: Float, val gapAfter: Float)

internal data class WeekGridClock(
    val anchors: List<Pair<Instant, Float>>,
    val visibleStart: Instant,
    val visibleEnd: Instant,
)

/** 由应用根的同一份活动课表数据建立实时投影。调用方在计算调度器执行。 */
suspend fun projectTimetable(
    resolve: ResolveCourseOccurrencesUseCase,
    semester: Semester?,
    profileUuid: String?,
    courses: List<Course>,
    policy: CourseCalendarPolicy,
    sectionTimes: List<SectionTime>,
    zone: ZoneId,
    protectedCourseIds: Set<Long> = emptySet(),
): TimetableUiState = recoverTimetableUiFlow(flow {
    val effectiveZone = policy.resolveZone(zone)
    val occurrences = if (semester == null) emptyList() else {
        resolveSemesterOccurrences(resolve, semester, courses, effectiveZone, sectionTimes, policy, protectedCourseIds)
    }
    emit(TimetableUiState.Success(
        courses = courses,
        currentWeek = 0,
        totalWeeks = semester?.weekCount ?: 20,
        semesterStartDate = semester?.let { Instant.ofEpochMilli(it.startDate).atZone(effectiveZone).toLocalDate() },
        occurrences = occurrences,
        zone = effectiveZone,
        calendar = policy,
        fallbackSectionTimes = sectionTimes,
        semester = semester,
        activeProfileUuid = profileUuid,
    ))
}).first()

internal fun resolveSemesterOccurrences(
    resolve: ResolveCourseOccurrencesUseCase,
    semester: Semester,
    courses: List<Course>,
    zone: ZoneId,
    sectionTimes: List<SectionTime>,
    policy: CourseCalendarPolicy,
    protectedCourseIds: Set<Long> = emptySet(),
): List<CourseOccurrence> {
    val effectiveZone = policy.resolveZone(zone)
    val first = Instant.ofEpochMilli(semester.startDate).atZone(effectiveZone).toLocalDate()
    val last = first.plusWeeks(semester.effectiveTeachingWeekCount(courses).toLong()).minusDays(1)
    // 稀疏的跨学期调整单独按日查询，避免将某个很远的日期扩成连续查询。
    val inSemester = resolve(semester, courses, first, last, effectiveZone, sectionTimes, policy, protectedCourseIds)
    val outside = (policy.occurrenceOverrides.asSequence().map { it.actualDate } +
        policy.teachingDayOverrides.asSequence().map { it.firstDate })
        .filterNot { it in first..last }.toSet()
    if (outside.isEmpty()) return inSemester // 解析器已按日期、时间、节次和 stableKey 排序。
    val externalOccurrences = outside.flatMap { date ->
        resolve(semester, courses, date, date, effectiveZone, sectionTimes, policy, protectedCourseIds)
    }
    return (inSemester + externalOccurrences)
        .sortedWith(compareBy({ it.actualDate }, { it.startAt }, { it.course.startSection }))
}

/** 显示层按实际日选择作息，与领域解析的日期优先级一致。 */
internal fun CourseCalendarPolicy.sectionTimesOn(date: LocalDate, fallback: List<SectionTime>): List<SectionTime> =
    datedSectionTimes.firstOrNull { date in it.firstDate..it.lastDate }?.sectionTimes ?: defaultSectionTimes ?: fallback

/** 停课日、被套用的日期、整日移动后的源日期都不能当成基表日来新增。 */
internal fun CourseCalendarPolicy.isTeachingDayException(date: LocalDate): Boolean {
    val override = teachingDayOverrides.firstOrNull { date in it.firstDate..it.lastDate }
    return if (override != null) override.teachingDate != date
        else teachingDayOverrides.any { it.moveOriginal && it.teachingDate == date }
}

internal fun layoutWeekOccurrences(
    dates: List<LocalDate>,
    occurrences: List<CourseOccurrence>,
    previews: List<Course>,
    calendar: CourseCalendarPolicy,
    fallbackTimes: List<SectionTime>,
    zone: ZoneId,
    sectionCount: Int,
    sectionHeight: Float,
): WeekOccurrenceLayout {
    val timesByDate = dates.map { calendar.sectionTimesOn(it, fallbackTimes) }
    val dayBounds = dates.associateWith { date ->
        date.atStartOfDay(zone).toInstant() to date.plusDays(1).atStartOfDay(zone).toInstant()
    }
    val coursesByDate = dates.associateWith { mutableListOf<DayCourse>() }
    val firstVisibleInstant = dayBounds.values.minOfOrNull { it.first }
    val lastVisibleInstant = dayBounds.values.maxOfOrNull { it.second }
    // 学期课次只扫一遍。先筛选与可见区间相交的课次，再以本地日的真实起止处理跨午夜和 DST。
    if (firstVisibleInstant != null && lastVisibleInstant != null) for (occurrence in occurrences) {
        val start = occurrence.startAt
        val end = occurrence.endAt
        if (start == null || end == null) {
            coursesByDate[occurrence.actualDate]?.add(DayCourse(occurrence, null, null))
        } else if (start < lastVisibleInstant && end > firstVisibleInstant) {
            for ((date, bounds) in dayBounds) {
                val (dayStart, dayEnd) = bounds
                if (start < dayEnd && end > dayStart) {
                    coursesByDate.getValue(date).add(DayCourse(occurrence, maxOf(start, dayStart), minOf(end, dayEnd)))
                }
            }
        }
    }
    val days = dates.mapIndexed { index, date ->
        val (dayStart, dayEnd) = dayBounds.getValue(date)
        val windows = readSectionWindows(date, zone, timesByDate[index].take(sectionCount), dayEnd)
        WeekDayClock(dayStart, dayEnd, windows, coursesByDate.getValue(date))
    }
    val gaps = FloatArray(sectionCount)
    days.forEach { day ->
        day.windows.zipWithNext().forEach gap@{ (before, after) ->
            if (before.index + 1 != after.index || before.end >= after.start) return@gap
            val gap = when {
                Duration.between(before.end, after.start).toMinutes() >= 30 -> 18f
                day.courses.any { it.start != null && it.end != null && it.start < after.start && it.end > before.end } -> 6f
                else -> 0f
            }
            gaps[before.index] = maxOf(gaps[before.index], gap)
        }
    }
    // 超出所有已配置节次的实际时段仍须在首节前或末节后可见。
    val leading = if (days.any { day ->
            day.windows.firstOrNull()?.let { first ->
                first.index == 0 && day.courses.any { it.start != null && it.start < first.start }
            } == true
        }) 24f else 0f
    val trailing = if (days.any { day ->
            day.windows.lastOrNull()?.let { last ->
                last.index == sectionCount - 1 && day.courses.any { it.end != null && it.end > last.end }
            } == true
        }) 24f else 0f
    var height = leading
    val rows = gaps.map { gap ->
        WeekSectionRow(height, height + sectionHeight, gap).also { height = it.bottom + gap }
    }
    height += trailing
    val clocksByDate = mutableMapOf<LocalDate, WeekGridClock>()
    val items = days.flatMapIndexed { dayIndex, day ->
        val anchors = buildList {
            add(day.start to 0f)
            day.windows.forEach { window ->
                add(window.start to rows[window.index].top)
                add(window.end to rows[window.index].bottom)
            }
            add(day.end to height)
        }
        val firstWindow = day.windows.firstOrNull()
        val lastWindow = day.windows.lastOrNull()
        // 24dp 扩展沿原来的首尾锚点。若中间只有部分合法作息，仍可沿已有的空行绘出真实早晚课。
        var visibleStart = if (leading > 0f && firstWindow?.index == 0) day.start else firstWindow?.start
        var visibleEnd = if (trailing > 0f && lastWindow?.index == rows.lastIndex) day.end else lastWindow?.end
        val actual = day.courses.map { entry ->
            val course = entry.occurrence.course.copy(location = entry.occurrence.location)
            val (first, last) = course.boundSections(sectionCount)
            val top = entry.start?.let { positionAt(it, anchors, endBoundary = false) } ?: rows[first - 1].top
            val bottom = entry.end?.let { positionAt(it, anchors, endBoundary = true) } ?: rows[last - 1].bottom
            if (entry.start != null && entry.end != null && top < bottom) {
                visibleStart = minOf(visibleStart ?: entry.start, entry.start)
                visibleEnd = maxOf(visibleEnd ?: entry.end, entry.end)
            }
            val firstRow = rows.indexOfFirst { it.bottom > top }.takeIf { it >= 0 } ?: rows.lastIndex
            val lastRow = rows.indexOfLast { it.top < bottom }.coerceAtLeast(firstRow)
            TimetableLayoutItem(
                course = course, isCurrentWeek = true, safeDayOfWeek = dayIndex + 1,
                safeStartSection = firstRow + 1, safeEndSection = lastRow + 1,
                laneIndex = 0, laneCount = 1, occurrence = entry.occurrence,
                topDp = top, bottomDp = bottom, intervalStart = entry.start, intervalEnd = entry.end,
            )
        }
        val start = visibleStart
        val end = visibleEnd
        if (start != null && end != null && start < end) {
            clocksByDate[dates[dayIndex]] = WeekGridClock(anchors, start, end)
        }
        val dayPreviews = if (calendar.isTeachingDayException(dates[dayIndex])) emptyList()
            else previews.filter { it.dayOfWeek == dayIndex + 1 }
        val historical = dayPreviews.mapNotNull { preview ->
            val (first, last) = preview.boundSections(sectionCount)
            TimetableLayoutItem(
                preview, false, dayIndex + 1, first, last, 0, 1,
                topDp = rows[first - 1].top, bottomDp = rows[last - 1].bottom,
            ).takeUnless { item -> actual.any(item::overlapsInGrid) }
        }
        assignActualLanes(actual + historical)
    }
    return WeekOccurrenceLayout(rows, height, timesByDate.distinct().singleOrNull().orEmpty(), items, clocksByDate)
}

/** 已配置的两个课次始终按真实的半开区间判断冲突。缺失时间的卡片仍可按画面相交打开。 */
internal fun TimetableLayoutItem.overlapsInGrid(other: TimetableLayoutItem): Boolean {
    if (safeDayOfWeek != other.safeDayOfWeek) return false
    if (intervalStart != null && intervalEnd != null && other.intervalStart != null && other.intervalEnd != null) {
        return intervalStart < other.intervalEnd && other.intervalStart < intervalEnd
    }
    if (topDp != null && bottomDp != null && other.topDp != null && other.bottomDp != null) {
        return topDp < other.bottomDp && other.topDp < bottomDp
    }
    return safeStartSection <= other.safeEndSection && other.safeStartSection <= safeEndSection
}

private fun assignActualLanes(items: List<TimetableLayoutItem>): List<TimetableLayoutItem> = buildList {
    val cluster = mutableListOf<TimetableLayoutItem>()
    fun appendCluster() {
        val tails = mutableListOf<TimetableLayoutItem>()
        val assigned = cluster.map { item ->
            val available = tails.indexOfFirst { !it.overlapsInGrid(item) }
            val lane = if (available < 0) tails.size.also { tails.add(item) }
                else available.also { tails[it] = item }
            item.copy(laneIndex = lane)
        }
        addAll(assigned.map { it.copy(laneCount = tails.size) })
        cluster.clear()
    }
    items.sortedWith(compareBy({ it.topDp }, { it.intervalStart }, { it.bottomDp }, { it.course.id })).forEach { item ->
        if (cluster.isNotEmpty() && cluster.none(item::overlapsInGrid)) appendCluster()
        cluster.add(item)
    }
    appendCluster()
}

private fun positionAt(time: Instant, anchors: List<Pair<Instant, Float>>, endBoundary: Boolean): Float {
    val upper = anchors.indexOfFirst { it.first >= time }.let { if (it < 0) anchors.lastIndex else it }
    if (anchors[upper].first == time) {
        return if (endBoundary) anchors[upper].second else anchors.last { it.first == time }.second
    }
    if (upper == 0) return anchors.first().second
    val (start, from) = anchors[upper - 1]
    val (end, to) = anchors[upper]
    val fraction = Duration.between(start, time).toMillis().toDouble() / Duration.between(start, end).toMillis()
    return from + ((to - from) * fraction).toFloat()
}

private data class WeekDayClock(
    val start: Instant,
    val end: Instant,
    val windows: List<SectionWindow>,
    val courses: List<DayCourse>,
)

private data class SectionWindow(val index: Int, val start: Instant, val end: Instant)
private data class DayCourse(val occurrence: CourseOccurrence, val start: Instant?, val end: Instant?)

private fun readSectionWindows(
    date: LocalDate,
    zone: ZoneId,
    times: List<SectionTime>,
    dayEnd: Instant,
): List<SectionWindow> = buildList {
    times.forEachIndexed { index, time ->
        val start = parseSectionClock(time.startTime) ?: return@forEachIndexed
        val startAt = date.atTime(start).atZone(zone).toInstant()
        val endAt = if (time.endTime.trim() == "24:00") dayEnd else {
            val end = parseSectionClock(time.endTime) ?: return@forEachIndexed
            if (end < start) dayEnd else date.atTime(end).atZone(zone).toInstant()
        }
        if (endAt > startAt && lastOrNull()?.end?.let { it > startAt } != true) {
            add(SectionWindow(index, startAt, endAt))
        }
    }
}

internal fun parseSectionClock(value: String): LocalTime? {
    val fields = value.trim().split(':')
    if (fields.size != 2) return null
    val hour = fields[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
    val minute = fields[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return LocalTime.of(hour, minute)
}

private fun Course.boundSections(count: Int): Pair<Int, Int> {
    val first = startSection.coerceIn(1, count)
    val last = (first.toLong() + duration.coerceAtLeast(1) - 1).coerceAtMost(count.toLong()).toInt()
    return first to last
}
