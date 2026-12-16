package com.dawncourse.feature.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.Place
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.util.CourseColorUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 空格快捷添加所见的真实日期及它在学期中的教学周。 */
data class TimetableQuickAdd(val date: LocalDate, val week: Int, val section: Int)

/** 今日和最近教学日的列表共用实际课次，允许同时显示重叠课程。 */
internal data class TodayTimetableState(
    val active: List<CourseOccurrence>,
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
    // 今天结束或原本无课时，附上最近一个有课的实际日期，含待配置时间的课程。
    val nextDay = if (active.isEmpty() && future.none { it.actualDate == today } &&
        todays.none { it.startAt == null }
    ) future.firstOrNull()?.actualDate else null
    return TodayTimetableState(
        active, todays, future.filter { nextDay != null && it.actualDate == nextDay },
    )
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
    val overnight = content.active.filter { it.actualDate < today }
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
        Column(
            Modifier.fillMaxWidth()
                .onSizeChanged { headerHeight = it.height }
                .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.timetable_today_heading, today.monthValue, today.dayOfMonth),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium.tabularNumbers(), fontWeight = FontWeight.Bold,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                DawnStatusPill(
                    text = if (content.today.isEmpty()) stringResource(R.string.timetable_today_empty)
                        else stringResource(R.string.timetable_today_count, content.today.size),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                )
                if (onReturnToWeek != null) FilledTonalButton(
                    onClick = onReturnToWeek, modifier = Modifier.weight(1.3f, fill = false).then(pageFocus),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.CalendarViewWeek, null, Modifier.size(18.dp).padding(end = 2.dp))
                    Text(stringResource(R.string.timetable_return_to_week_grid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().then(pageFocus),
            state = listState,
            contentPadding = PaddingValues(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (overnight.isNotEmpty()) {
                item(key = "overnight-heading") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)))
                        Text(stringResource(R.string.timetable_overnight_heading), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            items(overnight, key = { "active-${it.id.stableKey}" }) { occurrence ->
                TodayCourseCard(occurrence, state.zone, onOccurrenceClick, true, false, if (reducedMotion) pageFocus else pageFocus.animateItem())
            }
            if (content.today.isEmpty() && overnight.isEmpty()) {
                item(key = "empty") {
                    Surface(shape = RoundedCornerShape(DawnDesignTokens.RadiusCard), color = surfaces.cardMutedBackground, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)) {
                                Icon(Icons.Rounded.EventAvailable, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Text(stringResource(R.string.course_status_no_courses_title), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            items(content.today, key = { "today-${it.id.stableKey}" }) { occurrence ->
                TodayCourseCard(occurrence, state.zone, onOccurrenceClick, occurrence in content.active, occurrence.endAt?.isBefore(now) == true, if (reducedMotion) pageFocus else pageFocus.animateItem())
            }
            val nextDate = content.nextTeachingDay.firstOrNull()?.actualDate
            if (nextDate != null) {
                item(key = "next-heading") {
                    Text(stringResource(R.string.timetable_next_day_heading, nextDate.monthValue, nextDate.dayOfMonth), style = MaterialTheme.typography.labelLarge.tabularNumbers())
                }
                items(content.nextTeachingDay, key = { "next-${it.id.stableKey}" }) { occurrence ->
                    TodayCourseCard(occurrence, state.zone, onOccurrenceClick, occurrence in content.active, occurrence.endAt?.isBefore(now) == true, if (reducedMotion) pageFocus else pageFocus.animateItem())
                }
            }
        }
    }
}

/** 显示实际时间和课程语义色，点击仍进入原有课次详情。 */
@Composable
private fun TodayCourseCard(
    occurrence: CourseOccurrence,
    zone: ZoneId,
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
    Surface(
        onClick = { onClick(occurrence) },
        modifier = modifier.fillMaxWidth().pressScale(interaction, pressedScale = 0.97f),
        interactionSource = interaction,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = when {
            isActive -> palette.container.copy(alpha = 0.55f).compositeOver(surfaces.cardBackground)
            isEnded -> surfaces.cardMutedBackground
            else -> surfaces.cardBackground
        },
        contentColor = if (isEnded && !isActive) scheme.onSurfaceVariant else scheme.onSurface,
        border = dawnCardBorder(if (isActive) palette.border else surfaces.cardBorder),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.widthIn(min = 54.dp, max = 104.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (hasTime) occurrence.startAt?.let(clock::format).orEmpty()
                    else stringResource(R.string.timetable_period_short, occurrence.course.startSection),
                    style = MaterialTheme.typography.titleSmall.tabularNumbers(), fontWeight = FontWeight.Bold,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (hasTime) occurrence.endAt?.let(clock::format).orEmpty()
                    else stringResource(R.string.timetable_time_short_pending),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(), color = scheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.width(3.5.dp).height(38.dp).background(palette.accent, RoundedCornerShape(50)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Top) {
                    Text(
                        name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (isActive) {
                        Surface(shape = RoundedCornerShape(50), color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer) {
                            Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).background(scheme.onPrimaryContainer, RoundedCornerShape(50)))
                                Text(stringResource(R.string.timetable_in_class), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
                if (occurrence.location.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Place, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(occurrence.location, Modifier.padding(start = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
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
