package com.dawncourse.feature.widget

import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.actionStartActivity as actionStartIntent
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.Text
import com.dawncourse.feature.widget.policy.WidgetContentSource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val minimumBarSize = DpSize(110.dp, 50.dp)
private val datedBarSize = DpSize(190.dp, 50.dp)
private val squareSize = DpSize(120.dp, 96.dp)
private val standardSize = DpSize(datedBarSize.width, 110.dp)
private val largeSize = DpSize(standardSize.width, 220.dp)

private val headerHeight = 30.dp
private val dayToggleTargetSize = 48.dp
private val panelVerticalPadding = 12.dp

/** 供 DawnWidget 的 SizeMode.Responsive 使用。无匹配时，宿主选择最小面积的无图标横条。 */
internal val SchemeCWidgetSizes: Set<DpSize> = setOf(
    minimumBarSize,
    datedBarSize,
    squareSize,
    standardSize,
    DpSize(standardSize.width, 168.dp),
    DpSize(standardSize.width, 218.dp),
    largeSize,
)

internal enum class SchemeCLayout { BAR, SQUARE, STANDARD, LARGE }

internal fun schemeCLayoutFor(size: DpSize): SchemeCLayout = when {
    size.width >= largeSize.width && size.height >= largeSize.height -> SchemeCLayout.LARGE
    size.width >= standardSize.width && size.height >= standardSize.height -> SchemeCLayout.STANDARD
    size.width < standardSize.width && size.width >= squareSize.width && size.height >= squareSize.height ->
        SchemeCLayout.SQUARE
    else -> SchemeCLayout.BAR
}

private fun featuredHeightEstimate(fontScale: Float): Dp = if (fontScale > 1.25f) 88.dp else 76.dp
private fun compactRowHeightEstimate(fontScale: Float): Dp = if (fontScale > 1.25f) 36.dp else 34.dp

/** 标准卡先为顶栏和首节玻璃内卡留空间，超出配额的后续课程进入次标题或底栏。 */
internal data class SchemeCStandardRows(val followUpCount: Int, val footerFits: Boolean)

internal fun schemeCStandardRows(
    height: Dp,
    remainingCount: Int,
    fontScale: Float,
    hasDayToggle: Boolean = false,
): SchemeCStandardRows {
    val headerSpace = when {
        hasDayToggle -> dayToggleTargetSize
        fontScale > 1.25f -> 32.dp
        else -> headerHeight
    }
    val remainingHeight = height - panelVerticalPadding * 2 - headerSpace - featuredHeightEstimate(fontScale)
    val rowHeight = compactRowHeightEstimate(fontScale)
    val rows = (remainingHeight.value / rowHeight.value).toInt().coerceIn(0, 2).coerceAtMost(remainingCount)
    val overflowHeight = (14f * fontScale.coerceAtLeast(1f)).dp
    return SchemeCStandardRows(rows, remainingHeight - rowHeight * rows >= overflowHeight)
}

/** 仅在实际开课前一小时内标记即将开始。过期的投影不能在重绘时继续显示该状态。 */
internal fun isWidgetStartSoon(startAt: Instant?, now: Instant): Boolean =
    startAt != null && startAt > now && startAt <= now.plusSeconds(WIDGET_SOON_SECONDS)

private data class WidgetPage(
    val entries: List<WidgetCourseItem>,
    val date: LocalDate?,
    /** 顶栏左侧加粗主标题（如「第 8 周」或「今日已结 · 明日」）。 */
    val primaryHeading: String,
    /** 顶栏主标题右侧次级信息（如「周五 · 1月30日」）。 */
    val dateSubtitle: String,
    /** 2×2 方格顶部精简标题（如「周五 · 第 8 周」）。 */
    val squareTitle: String,
    val emptyText: String,
    val updateText: String?,
    val dayActionScope: String?,
    val showTomorrow: Boolean,
)

/**
 * 方案 C 液态通透时间轴小组件主视图。
 *
 * 桌面只依赖 RemoteViews 支持的布局、动作与进度条，不引入运行时模糊滤镜。
 */
@Composable
internal fun SchemeCWidget(id: Int, binding: WidgetBinding, resolved: WidgetTimelineResolution?, prefs: Preferences) {
    val context = LocalContext.current
    val size = LocalSize.current
    val layout = schemeCLayoutFor(size)
    val timeline = resolved?.timeline
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val locale = context.resources.configuration.locales[0]
    val selectableDate = timeline?.today?.takeIf {
        binding.purpose == WidgetPurpose.REMAINING && timeline.profileId != null &&
            timeline.semesterId != null && !timeline.isBeforeSemesterStart && it == today
    }
    val selection = selectableDate?.let { date -> widgetSelectedDay(prefs, date) }
    val isAutoTomorrow = selectableDate != null && selection == null &&
        timeline.isTodayFinished && timeline.todayItems.isEmpty() && timeline.tomorrowItems.isNotEmpty()
    val showTomorrow = selection == WidgetSelectedDay.TOMORROW || isAutoTomorrow
    val entries = when {
        timeline == null -> emptyList()
        showTomorrow -> timeline.tomorrowItems
        selection == WidgetSelectedDay.TODAY -> timeline.todayItems
        else -> timeline.displayItems
    }
    val date = if (showTomorrow) timeline?.tomorrowDate else timeline?.today
    val weekdayText = date?.format(DateTimeFormatter.ofPattern("EEE", locale))
    val monthDayText = date?.format(
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale),
    )
    val weekdayAndDate = listOfNotNull(weekdayText, monthDayText).joinToString(" · ")
    val week = if (showTomorrow) timeline?.tomorrowWeek else timeline?.currentWeek
    val weekText = week?.takeIf { it > 0 }?.let { context.getString(R.string.widget_scheme_week, it) }
    val scope = context.getString(binding.purpose.labelRes)
    val primaryHeading = when {
        isAutoTomorrow -> context.getString(R.string.widget_scheme_finished_tomorrow)
        weekText != null -> weekText
        weekdayAndDate.isNotEmpty() -> weekdayAndDate
        else -> scope
    }
    val dateSubtitle = listOfNotNull(
        weekdayAndDate.takeIf { it.isNotEmpty() && primaryHeading != weekdayAndDate },
        timeline?.profileName?.takeIf { binding.profileId != null },
        scope.takeIf { !showTomorrow && binding.purpose != WidgetPurpose.REMAINING },
    ).joinToString(" · ")
    val squareDate = if (isAutoTomorrow) context.getString(R.string.widget_scheme_finished_tomorrow) else weekdayText ?: scope
    val emptyText = when {
        showTomorrow -> context.getString(R.string.widget_scheme_no_tomorrow)
        selection == WidgetSelectedDay.TODAY && timeline?.todayCourseCount == 0 ->
            context.getString(R.string.widget_empty_no_classes_today)
        timeline?.emptyMessage is WidgetEmptyMessage.Label -> context.getString(timeline.emptyMessage.resId)
        timeline?.emptyMessage is WidgetEmptyMessage.DaysUntilSemesterStart -> {
            val days = timeline.emptyMessage.days
            context.resources.getQuantityString(
                R.plurals.widget_empty_days_until_semester, days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), days,
            )
        }
        selection == WidgetSelectedDay.TODAY -> context.getString(R.string.widget_empty_no_classes_today)
        else -> context.getString(R.string.widget_empty_preparing)
    }
    val updateText = when {
        resolved?.source == WidgetContentSource.STARTUP_SNAPSHOT -> context.getString(R.string.widget_status_syncing)
        timeline?.nextUpdateMillis?.let { it <= now.toEpochMilli() } == true ->
            context.getString(R.string.widget_status_stale)
        else -> null
    }
    val page = WidgetPage(
        entries = entries,
        date = date,
        primaryHeading = primaryHeading,
        dateSubtitle = dateSubtitle,
        squareTitle = listOfNotNull(squareDate, weekText).joinToString(" · "),
        emptyText = emptyText,
        updateText = updateText,
        // 两个方向都基于设备今天，明日页面的日期只用于展示和课程详情。
        dayActionScope = selectableDate?.let { widgetDayActionScope(it, zone) },
        showTomorrow = showTomorrow,
    )
    val shell = GlanceModifier.fillMaxSize()
        .background(ImageProvider(WidgetTheme.shell(context)))
        .appWidgetBackground()
        .cornerRadius(26.dp)
    val profileId = timeline?.profileId
    when (layout) {
        SchemeCLayout.BAR, SchemeCLayout.SQUARE ->
            WidgetSingleCourse(shell, size, layout, page, id, profileId, today, now)
        SchemeCLayout.STANDARD, SchemeCLayout.LARGE ->
            WidgetCoursePanel(shell, size, layout, page, id, profileId, today, now)
    }
}

/** 小尺寸（4×1 横条与 2×2 方格）将日期与单节课程合并为一个完整触控区。 */
@Composable
private fun WidgetSingleCourse(
    shell: GlanceModifier,
    size: DpSize,
    layout: SchemeCLayout,
    page: WidgetPage,
    id: Int,
    profileId: Long?,
    today: LocalDate,
    now: Instant,
) {
    val context = LocalContext.current
    val fontScale = context.resources.configuration.fontScale
    val course = page.entries.firstOrNull()
    val text = course?.let { widgetCourseText(context, it, today, now) }
    val action = widgetCourseAction(context, id, profileId, course?.row)
    val description = text?.description ?: context.getString(R.string.widget_scheme_open_timetable, page.emptyText)
    val target = shell.clickable(action).semantics { contentDescription = description }
    if (layout == SchemeCLayout.BAR) {
        val showDateBlock = size.width >= datedBarSize.width
        val date = course?.row?.date ?: page.date
        val locale = context.resources.configuration.locales[0]
        Row(target.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showDateBlock && date != null) {
                Column(GlanceModifier.width(44.dp)) {
                    Text(date.format(DateTimeFormatter.ofPattern("EEE", locale)), style = WidgetTheme.heading, maxLines = 1)
                    Text(shortWidgetDate(date, locale), style = WidgetTheme.detail, maxLines = 1)
                }
            }
            if (showDateBlock && course != null) {
                WidgetAccent(course, 28.dp, 3.5.dp)
                Spacer(GlanceModifier.width(8.dp))
            }
            Column(GlanceModifier.defaultWeight()) {
                Text(course?.name ?: page.emptyText, style = WidgetTheme.courseTitle, maxLines = 1)
                if (course != null && text != null && fontScale <= 1.65f) {
                    val info = listOfNotNull(
                        text.date.takeUnless { showDateBlock },
                        text.range,
                        course.location.takeIf(String::isNotBlank),
                    ).joinToString(" · ")
                    if (info.isNotEmpty()) {
                        Text(info, style = WidgetTheme.detail, maxLines = 1)
                    }
                }
            }
            val badge = text?.badge
            if (showDateBlock && badge != null && fontScale <= 1.4f) {
                Spacer(GlanceModifier.width(6.dp))
                WidgetStatusPill(badge)
            }
        }
    } else {
        Column(
            target.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(page.squareTitle, GlanceModifier.defaultWeight(), style = WidgetTheme.detail, maxLines = 1)
                if (course != null) {
                    Box(GlanceModifier.size(6.dp).background(WidgetTheme.accent(course)).cornerRadius(3.dp)) {}
                }
            }
            if (course == null || text == null) {
                Spacer(GlanceModifier.height(6.dp))
                Text(page.emptyText, style = WidgetTheme.courseTitle, maxLines = 2)
            } else {
                Spacer(GlanceModifier.height(6.dp))
                Text(course.name, style = WidgetTheme.courseTitle, maxLines = if (fontScale <= 1.25f) 2 else 1)
                if (course.location.isNotBlank() && fontScale <= 1.4f) {
                    Spacer(GlanceModifier.height(2.dp))
                    Text(course.location, style = WidgetTheme.detail, maxLines = 1)
                }
                Spacer(GlanceModifier.height(6.dp))
                Box(GlanceModifier.fillMaxWidth().height(1.dp).background(WidgetTheme.track)) {}
                Spacer(GlanceModifier.height(6.dp))
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text.start,
                        modifier = GlanceModifier.defaultWeight(),
                        style = WidgetTheme.featuredStartTime(course, highlighted = text.badge != null),
                        maxLines = 1,
                    )
                    text.badge?.let { WidgetStatusPill(it) }
                }
                if (text.badge?.live == true && fontScale <= 1.65f) {
                    Spacer(GlanceModifier.height(6.dp))
                    WidgetProgress(course)
                }
            }
        }
    }
}

/**
 * 标准卡（4×2）与大卡（4×4）主面板。
 *
 * 顶栏采用单行「第 X 周 周几 · 日期 + 看明日胶囊」，主体为左侧对齐时间轴 + 首节玻璃内卡 + 紧凑后续行。
 */
@Composable
private fun WidgetCoursePanel(
    shell: GlanceModifier,
    size: DpSize,
    layout: SchemeCLayout,
    page: WidgetPage,
    id: Int,
    profileId: Long?,
    today: LocalDate,
    now: Instant,
) {
    val context = LocalContext.current
    val fontScale = context.resources.configuration.fontScale
    val large = layout == SchemeCLayout.LARGE
    val compactVertical = !large && size.height < 140.dp
    val hasDayToggle = page.dayActionScope != null
    val remainingCount = (page.entries.size - 1).coerceAtLeast(0)
    val standardRows = if (large) null else schemeCStandardRows(size.height, remainingCount, fontScale, hasDayToggle)
    val overflow = standardRows?.let { remainingCount - it.followUpCount }?.takeIf { it > 0 }
        ?.let { context.resources.getQuantityString(R.plurals.widget_scheme_more, it, it) }
    val overflowInFooter = standardRows?.footerFits == true
    val headerSubtitle = listOfNotNull(
        page.dateSubtitle.takeIf(String::isNotBlank),
        overflow.takeUnless { overflowInFooter },
        page.updateText,
    ).joinToString(" · ")
    val verticalPad = if (compactVertical) 8.dp else panelVerticalPadding
    // 短卡把顶栏外边距让给胶囊热区；标准高卡上移顶栏，并用下方间距保持课程区起点。
    val topPad = when {
        compactVertical && hasDayToggle -> 0.dp
        !large && !compactVertical -> 4.dp
        else -> verticalPad
    }
    val bottomPad = if (compactVertical && hasDayToggle) 4.dp else verticalPad
    val headerGap = when {
        !large && !compactVertical -> 16.dp
        !compactVertical -> 8.dp
        hasDayToggle -> 0.dp
        else -> 4.dp
    }

    Column(shell.padding(start = 14.dp, top = topPad, end = 14.dp, bottom = bottomPad)) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().height(if (hasDayToggle) dayToggleTargetSize else headerHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.defaultWeight().padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(page.primaryHeading, style = WidgetTheme.weekHeading, maxLines = 1)
                if (headerSubtitle.isNotEmpty()) {
                    Spacer(GlanceModifier.width(8.dp))
                    Text(
                        headerSubtitle,
                        modifier = GlanceModifier.defaultWeight(),
                        style = WidgetTheme.dateSubtitle,
                        maxLines = 1,
                    )
                }
            }
            if (page.dayActionScope != null) {
                WidgetDayTogglePill(page.dayActionScope, showTomorrow = page.showTomorrow)
            }
        }

        Spacer(GlanceModifier.height(headerGap))

        if (page.entries.isEmpty()) {
            Box(
                modifier = GlanceModifier.fillMaxWidth().defaultWeight()
                    .clickable(widgetCourseAction(context, id, profileId, null))
                    .semantics {
                        contentDescription = context.getString(R.string.widget_scheme_open_timetable, page.emptyText)
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(page.emptyText, style = WidgetTheme.courseTitle, maxLines = 2)
            }
        } else if (large) {
            val identities = page.entries.map { course ->
                val row = course.row
                widgetOccurrenceIdentity(row.course.id, row.originalDate, row.date, row.variant)
            }
            val ids = widgetStableItemIds(identities)
            LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                page.entries.forEachIndexed { index, course ->
                    item(itemId = ids[index]) {
                        Column(GlanceModifier.fillMaxWidth()) {
                            WidgetPanelRow(id, profileId, course, today, now, featured = index == 0)
                            Spacer(GlanceModifier.height(if (index == 0) 6.dp else 2.dp))
                        }
                    }
                }
            }
        } else {
            WidgetPanelRow(id, profileId, page.entries.first(), today, now, featured = true)
            if (standardRows != null && standardRows.followUpCount > 0) {
                Spacer(GlanceModifier.height(6.dp))
                for (index in 1..standardRows.followUpCount) {
                    WidgetPanelRow(id, profileId, page.entries[index], today, now, featured = false)
                }
            }
            if (overflowInFooter && overflow != null) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    overflow,
                    modifier = GlanceModifier.fillMaxWidth(),
                    maxLines = 1,
                    style = WidgetTheme.overflow,
                )
            }
        }
    }
}

/** 顶栏右侧「看明日 / 看今日」原地切换圆角胶囊。 */
@Composable
private fun WidgetDayTogglePill(actionScope: String, showTomorrow: Boolean) {
    val context = LocalContext.current
    val target = if (showTomorrow) WidgetSelectedDay.TODAY else WidgetSelectedDay.TOMORROW
    val description = context.getString(
        if (showTomorrow) R.string.widget_scheme_show_today else R.string.widget_scheme_show_tomorrow,
    )
    val label = context.getString(if (showTomorrow) R.string.widget_scheme_today else R.string.widget_scheme_tomorrow)
    Box(
        modifier = GlanceModifier
            .height(dayToggleTargetSize)
            .clickable(selectWidgetDay(target, actionScope))
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        // Glance 的 RemoteViews 无最小宽度修饰符，空白子项提供下限，文案仍可自然扩宽。
        Spacer(GlanceModifier.width(dayToggleTargetSize).height(1.dp))
        Text(
            text = label,
            modifier = GlanceModifier
                .background(WidgetTheme.pill)
                .cornerRadius(100.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1,
            style = WidgetTheme.togglePillText,
        )
    }
}

/**
 * 时间轴单行课程视图。
 *
 * 首节采用「左侧独立起止时间列 + 右侧液态玻璃内卡（含右上状态胶囊与底部进度条）」；
 * 后续节采用与首节同宽的时间列 + 竖向色条 + 课程名 + 右侧地点，形成对齐时间轴。
 */
@Composable
private fun WidgetPanelRow(
    id: Int,
    profileId: Long?,
    course: WidgetCourseItem,
    today: LocalDate,
    now: Instant,
    featured: Boolean,
) {
    val context = LocalContext.current
    val fontScale = context.resources.configuration.fontScale
    val text = widgetCourseText(context, course, today, now)
    val timeColumnWidth = if (fontScale > 1.25f) 54.dp else 48.dp
    val clickAction = widgetCourseAction(context, id, profileId, course.row)

    if (featured) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .clickable(clickAction)
                .semantics { contentDescription = text.description },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = GlanceModifier.width(timeColumnWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = text.start,
                    style = WidgetTheme.featuredStartTime(course, highlighted = text.badge != null),
                    maxLines = 1,
                )
                if (course.endTimeText.isNotBlank()) {
                    Spacer(GlanceModifier.height(2.dp))
                    Text(course.endTimeText, style = WidgetTheme.endTime, maxLines = 1)
                }
            }
            Spacer(GlanceModifier.width(8.dp))
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .background(ImageProvider(R.drawable.bg_widget_glass_inner))
                    .cornerRadius(14.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WidgetAccent(course, height = 18.dp, width = 3.5.dp)
                    Spacer(GlanceModifier.width(8.dp))
                    Text(
                        text = course.name,
                        modifier = GlanceModifier.defaultWeight(),
                        style = WidgetTheme.courseTitle,
                        maxLines = 1,
                    )
                    val badge = text.badge
                    if (badge != null) {
                        Spacer(GlanceModifier.width(6.dp))
                        WidgetStatusPill(badge)
                    }
                }
                val detailLine = listOfNotNull(
                    course.location.takeIf(String::isNotBlank),
                    course.teacher.takeIf(String::isNotBlank),
                ).joinToString(" · ")
                if (detailLine.isNotEmpty()) {
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        text = detailLine,
                        modifier = GlanceModifier.fillMaxWidth().padding(start = 12.dp),
                        style = WidgetTheme.detail,
                        maxLines = 1,
                    )
                }
                if (text.badge?.live == true && fontScale <= 1.65f) {
                    Spacer(GlanceModifier.height(8.dp))
                    Box(GlanceModifier.fillMaxWidth().padding(start = 12.dp)) {
                        WidgetProgress(course)
                    }
                }
            }
        }
    } else {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .clickable(clickAction)
                .semantics { contentDescription = text.description },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = GlanceModifier.width(timeColumnWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text.start, style = WidgetTheme.compactTime, maxLines = 1)
            }
            Spacer(GlanceModifier.width(8.dp))
            WidgetAccent(course, height = 14.dp, width = 3.dp)
            Spacer(GlanceModifier.width(8.dp))
            Text(
                text = course.name,
                modifier = GlanceModifier.defaultWeight(),
                style = WidgetTheme.compactTitle,
                maxLines = 1,
            )
            if (course.location.isNotBlank()) {
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    text = trimCompactLocation(course.location),
                    style = WidgetTheme.locationEnd,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 限制过长地点文本的字符上限，保证紧凑行中课程名始终有足够显示空间。 */
private fun trimCompactLocation(location: String): String {
    val trimmed = location.trim()
    return if (trimmed.length > 14) trimmed.take(13) + "…" else trimmed
}

/** 「进行中」绿色呼吸点胶囊或「XX 分钟后」即将开课胶囊。 */
@Composable
private fun WidgetStatusPill(badge: WidgetCourseBadge) {
    val backgroundModifier = if (badge.live) {
        GlanceModifier.background(ImageProvider(R.drawable.bg_widget_pill_live))
    } else {
        GlanceModifier.background(WidgetTheme.badgeBackground(isLive = false)).cornerRadius(100.dp)
    }
    Row(
        modifier = backgroundModifier.padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (badge.live) {
            Box(GlanceModifier.size(5.dp).background(WidgetTheme.liveDot).cornerRadius(3.dp)) {}
            Spacer(GlanceModifier.width(4.dp))
        }
        Text(badge.label, style = WidgetTheme.badgeText(badge.live), maxLines = 1)
    }
}

/** 原版矢量提供旧系统也可显示的竖条圆角。 */
@Composable
private fun WidgetAccent(course: WidgetCourseItem, height: Dp, width: Dp) {
    Image(
        ImageProvider(R.drawable.widget_course_accent),
        contentDescription = null,
        modifier = GlanceModifier.width(width).height(height),
        contentScale = ContentScale.FillBounds,
        colorFilter = ColorFilter.tint(WidgetTheme.accent(course)),
    )
}

@Composable
private fun WidgetProgress(course: WidgetCourseItem) {
    LinearProgressIndicator(
        progress = course.progressPercent.coerceIn(0, 100) / 100f,
        modifier = GlanceModifier.fillMaxWidth().height(4.dp).cornerRadius(2.dp),
        color = WidgetTheme.accent(course),
        backgroundColor = WidgetTheme.track,
    )
}

private data class WidgetCourseBadge(val label: String, val spokenLabel: String, val live: Boolean)
private data class WidgetCourseText(
    val date: String?,
    val start: String,
    val range: String,
    val badge: WidgetCourseBadge?,
    val description: String,
)

private fun widgetCourseText(context: Context, course: WidgetCourseItem, today: LocalDate, now: Instant): WidgetCourseText {
    val row = course.row
    val date = row.date.takeUnless { it == today }?.let { shortWidgetDate(it, context.resources.configuration.locales[0]) }
    val startSection = row.course.startSection
    val endSection = startSection + row.course.duration - 1
    val start = course.startTimeText.ifBlank {
        if (endSection == startSection) context.getString(R.string.widget_course_period, startSection)
        else context.getString(R.string.widget_scheme_period_range, startSection, endSection)
    }
    val range = if (course.startTimeText.isNotBlank() && course.endTimeText.isNotBlank()) {
        context.getString(R.string.widget_scheme_time_range, start, course.endTimeText)
    } else {
        start
    }
    val badge = when {
        course.status == CourseLiveStatus.LIVE && row.startAt?.let { it <= now } == true &&
            row.endAt?.let { it > now } == true -> {
            val live = context.getString(R.string.widget_scheme_live)
            WidgetCourseBadge(live, live, live = true)
        }
        course.status == CourseLiveStatus.SOON && isWidgetStartSoon(row.startAt, now) -> {
            val liveMinutes = row.startAt?.let { startAt ->
                val remaining = Duration.between(now, startAt)
                val whole = remaining.toMinutes()
                (whole + if (remaining == Duration.ofMinutes(whole)) 0 else 1).toInt()
            } ?: course.minutesUntilStart
            val label = if (liveMinutes != null && liveMinutes in 1..60) {
                context.getString(R.string.widget_scheme_in_minutes, liveMinutes)
            } else {
                context.getString(R.string.widget_scheme_starts_at, start)
            }
            WidgetCourseBadge(
                label = label,
                spokenLabel = context.getString(R.string.widget_scheme_starts_soon_at, start),
                live = false,
            )
        }
        else -> null
    }
    val spokenDetails = listOfNotNull(
        course.name, date, range,
        course.location.takeIf(String::isNotBlank), course.teacher.takeIf(String::isNotBlank), badge?.spokenLabel,
    ).joinToString(" · ")
    return WidgetCourseText(date, start, range, badge, context.getString(R.string.widget_scheme_open_course, spokenDetails))
}

private fun shortWidgetDate(date: LocalDate, locale: Locale): String =
    date.format(DateTimeFormatter.ofPattern("M/d", locale))

private fun widgetCourseAction(context: Context, widgetId: Int, profileId: Long?, row: WidgetCourseRow?): Action =
    if (profileId != null && row != null) {
        actionStartIntent(WidgetCourseLink.intentFor(context, widgetId, profileId, row))
    } else {
        actionStartActivity(ComponentName(context.packageName, "com.dawncourse.app.MainActivity"))
    }

/** Glance 将小于等于 -2^62 的 ID 留作内部使用，冲突处理也必须停留在有效区间。 */
internal fun widgetStableItemIds(
    identities: List<String>,
    hash: (String) -> Long = { UUID.nameUUIDFromBytes(it.toByteArray(Charsets.UTF_8)).mostSignificantBits },
): List<Long> {
    val seen = mutableMapOf<String, Int>()
    val used = mutableSetOf<Long>()
    return identities.map { identity ->
        val count = seen.getOrDefault(identity, 0)
        seen[identity] = count + 1
        var candidate = hash("$identity/$count") and Long.MAX_VALUE
        while (!used.add(candidate)) candidate = if (candidate == Long.MAX_VALUE) 0L else candidate + 1L
        candidate
    }
}

/** 按课程和真实课次日期、变体区分列表身份。 */
internal fun widgetOccurrenceIdentity(courseId: Long, original: LocalDate, actual: LocalDate, variant: String?): String =
    "$courseId/$original/$actual/${variant?.length ?: -1}:$variant"
