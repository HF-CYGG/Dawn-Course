package com.dawncourse.feature.timetable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.ui.theme.LocalAppSettings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 空格快捷添加所见的真实日期及它在学期中的教学周。 */
data class TimetableQuickAdd(val date: LocalDate, val week: Int, val section: Int)

/** 今日和最近教学日的列表共用实际课次，允许同时显示重叠课程。 */
internal data class TodayTimetableState(
    val active: List<CourseOccurrence>,
    val upcoming: CourseOccurrence?,
    val today: List<CourseOccurrence>,
    val nextTeachingDay: List<CourseOccurrence>,
)

internal fun todayTimetableState(
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    now: Instant,
): TodayTimetableState {
    val todays = occurrences.filter { it.actualDate == today }
    val active = occurrences.filter {
        it.startAt?.let { start -> start <= now } == true && it.endAt?.isAfter(now) == true
    }
    val future = occurrences.filter { it.actualDate > today || it.startAt?.isAfter(now) == true }
    val upcoming = future.firstOrNull()
    // 今天结束或原本无课时，附上最近一个有课的实际日期，含待配置时间的课程。
    val nextDay = if (active.isEmpty() && future.none { it.actualDate == today } &&
        todays.none { it.startAt == null }
    ) upcoming?.actualDate else null
    return TodayTimetableState(
        active, upcoming, todays, future.filter { nextDay != null && it.actualDate == nextDay },
    )
}

/** 窄屏可打开今日列表，宽屏直接将此列表放在课表旁。 */
@Composable
internal fun TodayTimetable(
    state: TimetableUiState.Success,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
    onOccurrenceClick: (CourseOccurrence) -> Unit,
    modifier: Modifier = Modifier,
) {
    val today = state.now.atZone(state.zone).toLocalDate()
    val content = remember(state.occurrences, today, state.now) {
        todayTimetableState(state.occurrences, today, state.now)
    }
    val focus = content.active.firstOrNull() ?: content.upcoming
    val shortNames = LocalAppSettings.current.courseShortNames
    fun nameOf(occurrence: CourseOccurrence) =
        shortNames[occurrence.course.id]?.takeIf(String::isNotBlank) ?: occurrence.course.name
    val summary = when {
        content.active.isNotEmpty() -> "正在上课 · ${content.active.joinToString("、", transform = ::nameOf)}"
        focus != null -> "下一节 · ${nameOf(focus)}"
        content.today.isNotEmpty() -> "今日课程"
        else -> "今天没有安排课程"
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                summary,
                modifier = Modifier.weight(1f),
                maxLines = if (expanded) 3 else 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            if (onToggle != null) TextButton(onClick = onToggle) { Text(if (expanded) "课表" else "今日") }
        }
        if (!expanded) return
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val overnight = content.active.filter { it.actualDate < today }
            items(overnight, key = { "active-${it.id.stableKey}" }) {
                TodayCourseCard(it, state.zone, onOccurrenceClick)
            }
            item { Text("${today.monthValue}月${today.dayOfMonth}日 · 今日课程", style = MaterialTheme.typography.labelLarge) }
            items(content.today, key = { "today-${it.id.stableKey}" }) {
                TodayCourseCard(it, state.zone, onOccurrenceClick)
            }
            val nextDate = content.nextTeachingDay.firstOrNull()?.actualDate
            if (nextDate != null) {
                item { Text("${nextDate.monthValue}月${nextDate.dayOfMonth}日 · 下一教学日", style = MaterialTheme.typography.labelLarge) }
                items(content.nextTeachingDay, key = { "next-${it.id.stableKey}" }) {
                    TodayCourseCard(it, state.zone, onOccurrenceClick)
                }
            }
        }
    }
}

/** 日列表与详情采用同一实际作息，待配置课次仍保留节次和地点。 */
@Composable
private fun TodayCourseCard(
    occurrence: CourseOccurrence,
    zone: ZoneId,
    onClick: (CourseOccurrence) -> Unit,
) {
    val time = occurrenceTimeText(occurrence, zone)
        ?: "第 ${occurrence.course.startSection} 节 · 待配置时间"
    val name = LocalAppSettings.current.courseShortNames[occurrence.course.id]
        ?.takeIf(String::isNotBlank) ?: occurrence.course.name
    OutlinedCard(onClick = { onClick(occurrence) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(
                listOf(time, occurrence.location).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** 日期修改后的绝对起止时钟以当前时区渲染。 */
internal fun occurrenceTimeText(occurrence: CourseOccurrence, zone: ZoneId): String? {
    val start = occurrence.startAt ?: return null
    val end = occurrence.endAt ?: return null
    val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
    return "${clock.format(start)}–${clock.format(end)}"
}
