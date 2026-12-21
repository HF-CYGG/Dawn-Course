package com.dawncourse.feature.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.ui.util.CourseColorUtils
import java.time.Instant
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 恢复旧版快捷新增编辑器使用的实际日期、教学周及节次。 */
data class TimetableQuickAdd(val date: LocalDate, val week: Int, val section: Int)

/** 今日列表的状态分组，组内保留实际课次投影的顺序。 */
internal data class TodayTimetableState(
    /** 当前进行中的课次，含前一日开始且尚未结束的课次。 */
    val active: List<CourseOccurrence>,
    /** 今日尚未开始或待配置时间的课次。 */
    val upcoming: List<CourseOccurrence>,
    /** 今日已经到达结束时刻的课次。 */
    val ended: List<CourseOccurrence>,
    /** `null` 时隐藏明日区块，有日期且课次为空时显示明日空态。 */
    val tomorrow: TomorrowTimetable?,
)

/** 明日区块的日期及其实际课次。 */
internal data class TomorrowTimetable(
    /** 课表时区中的下一公历日。 */
    val date: LocalDate,
    /** 实际日期落在明日的课次，保留调课、停课和单双周投影结果。 */
    val occurrences: List<CourseOccurrence>,
)

internal fun todayTimetableState(
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    now: Instant,
): TodayTimetableState {
    val active = mutableListOf<CourseOccurrence>()
    val upcoming = mutableListOf<CourseOccurrence>()
    val ended = mutableListOf<CourseOccurrence>()
    for (occurrence in occurrences) {
        if (occurrence.actualDate > today) continue
        val isToday = occurrence.actualDate == today
        val start = occurrence.startAt
        val end = occurrence.endAt
        // 进行中的时间区间为 [start, end)。待配置时间的今日课次仍算待上。
        when {
            start == null || end == null -> if (isToday) upcoming.add(occurrence)
            end <= now -> if (isToday) ended.add(occurrence)
            start <= now -> active.add(occurrence)
            isToday -> upcoming.add(occurrence)
        }
    }
    val tomorrow = if (active.isEmpty() && upcoming.isEmpty()) {
        val date = today.plusDays(1)
        TomorrowTimetable(date, occurrences.filter { it.actualDate == date })
    } else null
    return TodayTimetableState(active, upcoming, ended, tomorrow)
}

/** 窄屏可打开今日列表，宽屏直接将此列表放在课表旁。 */
@Composable
internal fun TodayTimetable(
    state: TimetableUiState.Success,
    clock: State<Instant>,
    touchSequence: TimetableTouchSequence,
    onOccurrenceClick: (CourseOccurrence) -> Unit,
    modifier: Modifier = Modifier,
    onReturnToWeek: (() -> Unit)? = null,
    allowReturnSwipe: Boolean = true,
    pageMotion: TimetablePageMotion? = null,
    pageActive: Boolean = true,
) {
    val now = clock.value
    val today = now.atZone(state.zone).toLocalDate()
    val content = remember(state.occurrences, today, now) {
        todayTimetableState(state.occurrences, today, now)
    }
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val (overnight, activeToday) = content.active.partition { it.actualDate < today }
    val todayCount = activeToday.size + content.upcoming.size + content.ended.size
    val listState = rememberLazyListState()
    val returnBySwipe = onReturnToWeek?.takeIf { allowReturnSwipe }
    // 退场时保留按钮和卡片的视觉样式，关闭实体键盘的焦点资格。
    val pageFocus = if (pageActive) Modifier else Modifier.focusProperties { canFocus = false }
    var headerHeight by remember { mutableIntStateOf(0) }
    // 用同一个内容区识别标题与列表起手位置，单指资格由外层 Scaffold 提供。
    Column(
        modifier.background(surfaces.pageBackground).timetableEdgeSwipe(
            direction = TimetableSwipeDirection.Up,
            touchSequence = touchSequence,
            atEdge = { !listState.canScrollForward },
            ignoresScrollEdgeFrom = { startY -> startY >= 0f && startY < headerHeight },
            motion = pageMotion,
            onSwipe = returnBySwipe,
        ),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .onSizeChanged { headerHeight = it.height }
                .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val count = if (todayCount == 0) stringResource(R.string.timetable_today_empty)
                else stringResource(R.string.timetable_today_count, todayCount)
            val week = state.semesterStartDate?.let { start ->
                val days = ChronoUnit.DAYS.between(start, today)
                if (days >= 0 && days < state.totalWeeks.toLong() * 7) (days / 7 + 1).toInt() else null
            }
            val weekday = stringArrayResource(R.array.timetable_weekdays)[today.dayOfWeek.value - 1]
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.today_core_date, today.monthValue, today.dayOfMonth),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge.tabularNumbers(), fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (week != null) stringResource(R.string.today_core_subtitle, stringResource(R.string.timetable_week_number, week), weekday, count)
                    else stringResource(R.string.today_core_subtitle_no_week, weekday, count),
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onReturnToWeek != null) FilledTonalButton(
                onClick = onReturnToWeek, modifier = Modifier.heightIn(min = 48.dp).then(pageFocus),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.CalendarViewWeek, null, Modifier.size(18.dp))
                Text(stringResource(R.string.today_core_week), Modifier.padding(start = 4.dp), maxLines = 1)
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().then(pageFocus),
            state = listState,
            contentPadding = PaddingValues(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            fun courseGroup(
                key: String,
                courses: List<CourseOccurrence>,
                isActive: Boolean = false,
                isEnded: Boolean = false,
                title: @Composable () -> String,
            ) {
                if (courses.isEmpty()) return
                item(key = key) {
                    TodayListHeading(title(), if (reducedMotion) Modifier else Modifier.animateItem())
                }
                // 课次在状态组之间移动时沿用同一键，保留列表锚点与重排动画。
                items(courses, key = { "occurrence-${it.id.stableKey}" }) { occurrence ->
                    TodayCourseCard(
                        occurrence, state.zone, now, onOccurrenceClick, isActive, isEnded,
                        if (reducedMotion) pageFocus else pageFocus.animateItem(),
                    )
                }
            }

            courseGroup("overnight-heading", overnight, isActive = true) {
                stringResource(R.string.timetable_overnight_heading)
            }
            courseGroup("active-heading", activeToday, isActive = true) {
                stringResource(R.string.timetable_today_active_heading)
            }
            courseGroup("upcoming-heading", content.upcoming) {
                stringResource(R.string.timetable_today_upcoming_heading)
            }
            courseGroup("ended-heading", content.ended, isEnded = true) {
                stringResource(R.string.timetable_today_ended_heading)
            }
            if (todayCount == 0 && overnight.isEmpty()) {
                item(key = "empty") {
                    Surface(
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
                        color = surfaces.cardMutedBackground,
                        modifier = Modifier.fillMaxWidth().then(if (reducedMotion) Modifier else Modifier.animateItem()),
                    ) {
                        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.course_status_no_courses_title), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            content.tomorrow?.let { tomorrow ->
                if (tomorrow.occurrences.isEmpty()) {
                    item(key = "tomorrow-heading") {
                        TodayListHeading(
                            stringResource(R.string.timetable_tomorrow_empty),
                            if (reducedMotion) Modifier else Modifier.animateItem(),
                        )
                    }
                } else {
                    courseGroup("tomorrow-heading", tomorrow.occurrences) {
                        stringResource(R.string.timetable_next_day_heading, tomorrow.date.monthValue, tomorrow.date.dayOfMonth)
                    }
                }
            }
        }
    }
}

/** 使用统一的文字样式和语义标记显示列表分组标题。 */
@Composable
private fun TodayListHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(top = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 显示实际时间和课程语义色，点击仍进入原有课次详情。 */
@Composable
private fun TodayCourseCard(
    occurrence: CourseOccurrence,
    zone: ZoneId,
    now: Instant,
    onClick: (CourseOccurrence) -> Unit,
    isActive: Boolean,
    isEnded: Boolean,
    modifier: Modifier = Modifier,
) {
    val clock = remember(zone) { DateTimeFormatter.ofPattern("HH:mm").withZone(zone) }
    val hasTime = occurrence.startAt != null && occurrence.endAt != null
    val name = LocalAppSettings.current.courseShortNames[occurrence.course.id]
        ?.takeIf(String::isNotBlank) ?: occurrence.course.name
    val surfaces = rememberDawnSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val colorKey = CourseColorUtils.getCourseColor(occurrence.course)
    val isDark = scheme.background.luminance() < 0.5f
    val palette = remember(colorKey, isDark) {
        CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(colorKey), isDark)
    }
    val interaction = remember { MutableInteractionSource() }
    val cardColor = if (isActive) scheme.surfaceContainerHigh else surfaces.cardBackground
    val fadedText = scheme.onSurface.copy(alpha = 0.44f).compositeOver(cardColor)
    val lighter = maxOf(fadedText.luminance(), cardColor.luminance())
    val darker = minOf(fadedText.luminance(), cardColor.luminance())
    val endedText = if ((lighter + 0.05f) / (darker + 0.05f) >= 4.5f) fadedText else scheme.onSurface
    val secondaryText = if (isEnded) endedText else scheme.onSurfaceVariant
    val timeWidth = (58 * LocalDensity.current.fontScale.coerceIn(1f, 1.8f)).dp
    val start = occurrence.startAt
    val end = occurrence.endAt
    val progress = if (isActive && start != null && end != null && end > start) {
        (Duration.between(start, now).toMillis().toDouble() / Duration.between(start, end).toMillis().coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
    } else 0f
    val remaining = if (isActive && end != null) ((Duration.between(now, end).seconds.coerceAtLeast(0) + 59) / 60) else null
    val status = when {
        remaining != null -> stringResource(R.string.today_core_remaining, remaining)
        isEnded -> stringResource(R.string.timetable_today_ended_heading)
        else -> stringResource(R.string.timetable_today_upcoming_heading)
    }
    val details = listOf(occurrence.location, occurrence.course.teacher).filter(String::isNotBlank).joinToString(" · ")
    val accessible = listOf(name, occurrenceTimeText(occurrence, zone) ?: stringResource(R.string.timetable_time_pending, occurrence.course.startSection), details, status)
        .filter(String::isNotBlank).joinToString(" · ")
    val cardShape = RoundedCornerShape(DawnDesignTokens.RadiusCard)
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(cardShape)
            .clickable(
                interactionSource = interaction,
                indication = rememberDawnPressIndication(inScrollableContainer = true),
                role = Role.Button,
                onClick = { onClick(occurrence) },
            )
            .semantics { contentDescription = accessible },
        shape = cardShape,
        color = cardColor,
        contentColor = if (isEnded) endedText else scheme.onSurface,
    ) {
        Box {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(timeWidth), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        if (hasTime) start?.let(clock::format).orEmpty() else stringResource(R.string.timetable_period_short, occurrence.course.startSection),
                        style = MaterialTheme.typography.titleSmall.tabularNumbers(), fontWeight = FontWeight.Bold,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (hasTime) end?.let(clock::format).orEmpty() else stringResource(R.string.timetable_time_short_pending),
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(), color = secondaryText,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(Modifier.width(2.5.dp).height(38.dp).background(
                    if (isEnded) palette.accent.copy(alpha = 0.44f).compositeOver(cardColor) else palette.accent,
                    RoundedCornerShape(50),
                ))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (details.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (occurrence.location.isNotBlank()) Text(
                            occurrence.location, Modifier.weight(2f, fill = false),
                            style = MaterialTheme.typography.bodySmall, color = secondaryText,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.StartEllipsis,
                        )
                        if (occurrence.location.isNotBlank() && occurrence.course.teacher.isNotBlank()) {
                            Text(" · ", style = MaterialTheme.typography.bodySmall, color = secondaryText)
                        }
                        if (occurrence.course.teacher.isNotBlank()) Text(
                            occurrence.course.teacher, Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodySmall, color = secondaryText,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isActive) Text(status, style = MaterialTheme.typography.labelSmall.tabularNumbers(), color = scheme.onSurfaceVariant)
                }
            }
            if (isActive) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress).height(2.dp).background(palette.accent))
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
