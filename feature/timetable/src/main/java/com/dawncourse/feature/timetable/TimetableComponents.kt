package com.dawncourse.feature.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.BeachAccess
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.DividerType
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.components.TimetableCourseCard
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 常量定义
const val TIMETABLE_START_HOUR = 8 // 起始时间 8:00
val TIME_COLUMN_WIDTH = 32.dp // 左侧时间轴宽度

/** 只有配置的较长休息区占独立高度。缺失或无效的时间不会制造空白。 */
private fun sectionBreaks(sectionTimes: List<SectionTime>, maxNodes: Int): Set<Int> {
    val clock = DateTimeFormatter.ofPattern("H:mm")
    return sectionTimes.take(maxNodes).zipWithNext().mapIndexedNotNull { index, (before, after) ->
        val minutes = runCatching {
            ChronoUnit.MINUTES.between(LocalTime.parse(before.endTime, clock), LocalTime.parse(after.startTime, clock))
        }.getOrNull()
        (index + 1).takeIf { minutes != null && minutes >= 30 }
    }.toSet()
}

private val TIMETABLE_BREAK_HEIGHT = 18.dp

/**
 * 课表顶部操作栏
 *
 * 显示当前周次、周次切换下拉菜单以及常用功能入口（导入、添加、设置）。
 *
 * @param displayedWeek 当前展示的周次（用户正在查看的周次）
 * @param realCurrentWeek 当前日期所属的真实周次（用于“当前”标记与本周提示）
 * @param isHolidayMode 是否处于假期模式（开学前或学期结束）
 * @param totalWeeks 学期总周数
 * @param onWeekSelected 周次选择回调
 * @param onSettingsClick 设置按钮点击回调
 * @param onAddClick 添加按钮点击回调
 * @param onImportClick 导入按钮点击回调
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimetableTopBar(
    displayedWeek: Int,
    realCurrentWeek: Int,
    isHolidayMode: Boolean,
    totalWeeks: Int,
    onWeekSelected: (Int) -> Unit,
    onSettingsClick: () -> Unit,
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onSyncClick: () -> Unit
) {
    var showWeekMenu by remember { mutableStateOf(false) }
    val weekMenuScrollState = rememberScrollState()
    val contrastColor = LocalWallpaperContrastColor.current
    val topBarIconColor = if (contrastColor != Color.Unspecified) {
        contrastColor
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    TopAppBar(
        title = {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .semantics { testTagsAsResourceId = true }
                        .testTag(TimetableBenchmarkContract.WEEK_SWITCH_TEST_TAG)
                        .clickable { showWeekMenu = true }
                ) {
                    Text(
                        text = if (isHolidayMode) "假期中" else "第 $displayedWeek 周",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = topBarIconColor
                    )
                    Icon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = "切换周次",
                        modifier = Modifier.padding(start = 4.dp),
                        tint = topBarIconColor
                    )
                }
                if (isHolidayMode) {
                    Text(
                        text = if (displayedWeek <= 0) "当前展示：假期中" else "当前展示：第 $displayedWeek 周",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                } else if (displayedWeek == realCurrentWeek) {
                    Text(
                        text = "本周",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    )
                }
                
                AnimatedDropdownMenu(
                    expanded = showWeekMenu,
                    onDismissRequest = { showWeekMenu = false },
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .width(220.dp)
                        .clip(RoundedCornerShape(16.dp))
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "选择周次",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = { },
                        enabled = false
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    )

                    Column(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(weekMenuScrollState)
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        val isHolidaySelected = displayedWeek <= 0
                        val isHolidayCurrent = realCurrentWeek <= 0
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.BeachAccess,
                                        contentDescription = "假期中",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .padding(end = 8.dp)
                                    )
                                    Text(
                                        text = "假期中",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = if (isHolidaySelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    if (isHolidayCurrent) {
                                        Text(
                                            text = "当前",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            },
                            leadingIcon = if (isHolidaySelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                onWeekSelected(0)
                                showWeekMenu = false
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isHolidaySelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                    } else {
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                                    }
                                )
                        )
                        for (i in 1..totalWeeks) {
                            val isDisplayedWeek = i == displayedWeek
                            val isRealCurrent = i == realCurrentWeek
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "第 $i 周",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (isDisplayedWeek) FontWeight.Bold else FontWeight.Normal
                                        )
                                        Spacer(modifier = Modifier.weight(1f))
                                        if (isRealCurrent) {
                                            Text(
                                                text = "当前",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                },
                                leadingIcon = if (isDisplayedWeek) {
                                    {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    onWeekSelected(i)
                                    showWeekMenu = false
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isDisplayedWeek) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                        } else {
                                            MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                                        }
                                    )
                            )
                        }
                    }
                }
            }
        },
        actions = {
            IconButton(onClick = onSyncClick) {
                Icon(Icons.Default.Refresh, contentDescription = "自动更新")
            }
            IconButton(onClick = onImportClick) {
                Icon(Icons.Default.CloudDownload, contentDescription = "导入课程")
            }
            IconButton(onClick = onAddClick) {
                Icon(Icons.Default.Add, contentDescription = "添加课程")
            }
            IconButton(onClick = onSettingsClick) {
                Icon(Icons.Default.Settings, contentDescription = "设置")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            titleContentColor = topBarIconColor,
            actionIconContentColor = topBarIconColor
        ),
        modifier = Modifier
    )
}

/**
 * 周次头部栏组件
 *
 * 显示周一到周日，并高亮当前日期。
 * 如果设置中开启了日期显示，会根据学期开始日期计算并显示具体的月.日。
 *
 * @param modifier 修饰符
 * @param isCurrentWeek 是否为本周 (只有本周才高亮今天)
 * @param displayedWeek 当前显示的周次 (1-based)
 * @param semesterStartDate 学期开始日期
 */
@Composable
fun WeekHeader(
    modifier: Modifier = Modifier,
    isCurrentWeek: Boolean,
    displayedWeek: Int = 1,
    semesterStartDate: LocalDate? = null,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    weekDates: List<LocalDate>? = null,
    todayDate: LocalDate = LocalDate.now(),
) {
    val settings = LocalAppSettings.current
    // 性能优化：将静态列表放入 remember 中，避免每次重组重复创建
    val labels = remember { listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日") }
    val days = weekDates?.map { it.dayOfWeek.value } ?: (1..if (settings.showWeekend) 7 else 5).toList()
    val today = todayDate.dayOfWeek.value // 1 (Mon) - 7 (Sun)
    
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = TIME_COLUMN_WIDTH)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        days.forEachIndexed { index, dayValue ->
            val isToday = weekDates?.get(index)?.let { it == todayDate } ?: (isCurrentWeek && dayValue == today)
            val dotSize by animateDpAsState(
                targetValue = if (isToday) 4.dp else 0.dp,
                animationSpec = spring(stiffness = Spring.StiffnessLow),
                label = "todayDot"
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = labels[dayValue - 1],
                    color = if (isToday) textColor else textColor.copy(alpha = 0.7f),
                    fontSize = if (isToday) 15.sp else 12.sp,
                    fontWeight = if (isToday) FontWeight.ExtraBold else FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(0.dp))

                if (settings.showDateInHeader && semesterStartDate != null) {
                    val baseMonday = semesterStartDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    val date = weekDates?.get(index) ?: baseMonday.plusWeeks((displayedWeek - 1).toLong())
                        .plusDays(index.toLong())
                    val dateText = "%02d.%02d".format(date.monthValue, date.dayOfMonth)

                    Text(
                        text = dateText,
                        color = if (isToday) textColor else textColor.copy(alpha = 0.5f),
                        fontSize = if (isToday) 11.sp else 10.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Light
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                } else {
                    Spacer(modifier = Modifier.height(4.dp))
                }

                Box(
                    modifier = Modifier
                        .size(dotSize)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}

/**
 * 左侧时间轴指示器
 *
 * 显示节次数字 (1-12) 和对应的时间。
 *
 * @param modifier 修饰符
 */
@Composable
internal fun TimeColumnIndicator(
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    weekLayout: WeekOccurrenceLayout? = null,
) {
    val settings = LocalAppSettings.current
    val maxNodes = settings.maxDailySections
    val nodeHeight = settings.courseItemHeightDp.dp
    val times = weekLayout?.commonTimes ?: settings.sectionTimes
    val breaks = remember(times, maxNodes) { sectionBreaks(times, maxNodes) }

    Column(
        modifier = modifier
            .width(TIME_COLUMN_WIDTH), // 限制宽度
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val leading = weekLayout?.rows?.firstOrNull()?.top ?: 0f
        if (leading > 0f) Spacer(Modifier.height(leading.dp))
        for (i in 1..maxNodes) {
            val row = weekLayout?.rows?.get(i - 1)
            Column(
                modifier = Modifier.height(row?.let { (it.bottom - it.top).dp } ?: nodeHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (settings.showSidebarIndex) Text(
                    text = i.toString(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif
                    ),
                    color = textColor
                )
                // Show configured time or default
                val sectionTime = times.getOrNull(i - 1)
                val startTime = sectionTime?.startTime
                val endTime = sectionTime?.endTime
                
                if (settings.showSidebarTime && startTime != null) Text(
                    text = startTime,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = textColor.copy(alpha = 0.8f)
                )
                
                if (settings.showSidebarTime && endTime != null) {
                    Text(
                        text = endTime,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            fontFamily = FontFamily.Monospace
                        ),
                        color = textColor.copy(alpha = 0.8f)
                    )
                }
            }
            val gap = row?.gapAfter?.dp ?: if (i in breaks) TIMETABLE_BREAK_HEIGHT else 0.dp
            if (gap > 0.dp) {
                Box(Modifier.height(gap), contentAlignment = Alignment.Center) {
                    if (gap >= TIMETABLE_BREAK_HEIGHT) Text("休息", style = MaterialTheme.typography.labelSmall, color = textColor)
                }
            }
        }
        val trailing = weekLayout?.let { it.height - it.rows.last().bottom - it.rows.last().gapAfter } ?: 0f
        if (trailing > 0f) Spacer(Modifier.height(trailing.dp))
    }
}


/**
 * 课表网格布局
 *
 * 使用自定义 Layout 实现，根据课程的星期和节次进行绝对定位。
 *
 * @param courses 课程列表
 * @param currentWeek 当前周次
 * @param modifier 修饰符
 * @param onCourseClick 课程点击回调
 */
@Composable
internal fun TimetableGrid(
    courses: List<Course>,
    currentWeek: Int,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    onCourseClick: (Course) -> Unit,
    weekDates: List<LocalDate>? = null,
    onOccurrenceClick: ((CourseOccurrence) -> Unit)? = null,
    onEmptySlotClick: ((LocalDate, Int) -> Unit)? = null,
    weekLayout: WeekOccurrenceLayout? = null,
    emptySlotLabel: ((LocalDate, Int) -> String?)? = null,
) {
    val settings = LocalAppSettings.current
    val maxNodes = settings.maxDailySections
    val nodeHeight = settings.courseItemHeightDp.dp
    val breaks = remember(settings.sectionTimes, maxNodes) { sectionBreaks(settings.sectionTimes, maxNodes) }
    val rows = remember(weekLayout, breaks, nodeHeight, maxNodes) {
        weekLayout?.rows ?: (1..maxNodes).map { section ->
            val top = nodeHeight.value * (section - 1) + TIMETABLE_BREAK_HEIGHT.value * breaks.count { it < section }
            val gap = if (section in breaks) TIMETABLE_BREAK_HEIGHT.value else 0f
            WeekSectionRow(top, top + nodeHeight.value, gap)
        }
    }
    val totalHeight = (weekLayout?.height ?: (rows.last().bottom + rows.last().gapAfter)).dp
    
    val dividerColor = remember(settings.dividerColor, settings.dividerAlpha) {
        runCatching { Color(android.graphics.Color.parseColor(settings.dividerColor)) }
            .getOrElse { Color(0xFFE5E7EB) }
            .copy(alpha = settings.dividerAlpha)
    }

    val pathEffect = remember(settings.dividerType) {
        when (settings.dividerType) {
            DividerType.SOLID -> null
            DividerType.DASHED -> PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
            DividerType.DOTTED -> PathEffect.dashPathEffect(floatArrayOf(2f, 4f), 0f)
        }
    }

    val layoutItems = remember(weekLayout, courses, currentWeek, settings.hideNonThisWeek, settings.showWeekend, maxNodes) {
        weekLayout?.items ?: TimetableLayoutEngine.calculateLayoutItems(
            courses = courses,
            currentWeek = currentWeek,
            maxNodes = maxNodes,
            hideNonThisWeek = settings.hideNonThisWeek,
            showWeekend = settings.showWeekend
        )
    }
    var overlapping by remember(layoutItems) { mutableStateOf<List<TimetableLayoutItem>>(emptyList()) }
    val openCourse: (TimetableLayoutItem) -> Unit = { item ->
        val occurrence = item.occurrence
        if (occurrence != null && onOccurrenceClick != null) onOccurrenceClick(occurrence) else onCourseClick(item.course)
    }

    Box(
        modifier = modifier
            .height(totalHeight)
            .drawBehind {
                val width = size.width

                (rows.map { it.top } + totalHeight.value).forEach { top ->
                    drawLine(
                        color = dividerColor,
                        start = Offset(0f, top.dp.toPx()),
                        end = Offset(width, top.dp.toPx()),
                        strokeWidth = settings.dividerWidthDp.dp.toPx(),
                        pathEffect = pathEffect
                    )
                }
                rows.forEach { row ->
                    if (row.gapAfter >= TIMETABLE_BREAK_HEIGHT.value) {
                        drawRect(
                            color = dividerColor.copy(alpha = dividerColor.alpha * 0.18f),
                            topLeft = Offset(0f, row.bottom.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(width, row.gapAfter.dp.toPx()),
                        )
                    }
                }
            }
    ) {
        if (interactive && weekDates != null && onEmptySlotClick != null) {
            Column(Modifier.fillMaxSize()) {
                if (rows.first().top > 0f) Spacer(Modifier.height(rows.first().top.dp))
                rows.forEachIndexed { index, row ->
                    val section = index + 1
                    val rowHeight = (row.bottom - row.top).dp
                    Row(Modifier.fillMaxWidth().height(rowHeight)) {
                        weekDates.forEachIndexed { day, date ->
                            val hasCourse = layoutItems.any { item ->
                                item.safeDayOfWeek == day + 1 &&
                                    (item.topDp ?: rows[item.safeStartSection - 1].top) < row.bottom &&
                                    (item.bottomDp ?: rows[item.safeEndSection - 1].bottom) > row.top
                            }
                            val label = if (hasCourse) null else emptySlotLabel?.invoke(date, section)
                            val slot = Modifier.weight(1f).height(rowHeight)
                            Spacer(if (label != null) slot.clickable(onClickLabel = label) {
                                onEmptySlotClick(date, section)
                            } else slot)
                        }
                    }
                    if (row.gapAfter > 0f) Spacer(Modifier.height(row.gapAfter.dp))
                }
            }
        }
        if (layoutItems.isEmpty() && onEmptySlotClick == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 60.dp), // 视觉中心修正
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "☕",
                    style = MaterialTheme.typography.displayMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Text(
                    text = "好好享受假期吧",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    fontWeight = FontWeight.Medium
                )
            }
        } else {
            Layout(
                content = {
                    layoutItems.forEachIndexed { index, item ->
                        val course = item.course
                        val isWallpaperSet = settings.wallpaperUri.isNullOrBlank().not()
                        androidx.compose.runtime.key(item.occurrence?.id?.stableKey ?: course.id, index) {
                            CourseCard(
                                course = course,
                                isCurrentWeek = item.isCurrentWeek,
                                isWallpaperSet = isWallpaperSet,
                                interactive = interactive,
                                onClick = {
                                    val conflicts = layoutItems.filter(item::overlapsInGrid)
                                    if (conflicts.size > 1) overlapping = conflicts else openCourse(item)
                                }
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            ) { measurables, constraints ->
                // 1. 计算基础尺寸
                val width = constraints.maxWidth
                val daysCount = weekDates?.size ?: if (settings.showWeekend) 7 else 5
                val cellWidth = width / daysCount.toFloat()
                
                // 2. 测量所有子元素
                val placeables = measurables.mapIndexed { index, measurable ->
                    val item = layoutItems[index]
                    val top = (item.topDp ?: rows[item.safeStartSection - 1].top).dp.toPx()
                    val bottom = (item.bottomDp ?: rows[item.safeEndSection - 1].bottom).dp.toPx()
                    val height = (bottom.roundToInt() - top.roundToInt()).coerceAtLeast(1)

                    // 同一天列内，使用边界切片法分配列宽，避免舍入误差导致的缝隙或重叠
                    val safeLaneCount = item.laneCount.coerceAtLeast(1).coerceAtMost(12)
                    val safeLaneIndex = item.laneIndex.coerceIn(0, safeLaneCount - 1)
                    val laneWidthF = cellWidth / safeLaneCount
                    val leftF = safeLaneIndex * laneWidthF
                    val rightF = (safeLaneIndex + 1) * laneWidthF
                    val placeableWidth = (rightF.roundToInt() - leftF.roundToInt()).coerceAtLeast(1)
                    
                    measurable.measure(
                        constraints.copy(
                            minWidth = placeableWidth,
                            maxWidth = placeableWidth,
                            minHeight = height,
                            maxHeight = height
                        )
                    )
                }
                
                layout(width, totalHeight.roundToPx()) {
                    placeables.forEachIndexed { index, placeable ->
                        val item = layoutItems[index]
                        
                        // 计算位置
                        // X: (dayOfWeek - 1) * cellWidth + laneOffset
                        val dayX = ((item.safeDayOfWeek - 1) * cellWidth).roundToInt()
                        val safeLaneCount = item.laneCount.coerceAtLeast(1).coerceAtMost(12)
                        val safeLaneIndex = item.laneIndex.coerceIn(0, safeLaneCount - 1)
                        val laneWidthF = cellWidth / safeLaneCount
                        val leftF = safeLaneIndex * laneWidthF
                        val x = dayX + leftF.roundToInt()
                        
                        // Y: (startSection - 1) * nodeHeight
                        val y = (item.topDp ?: rows[item.safeStartSection - 1].top).dp.roundToPx()
                        
                        placeable.place(x, y)
                    }
                }
            }
        }
    }
    if (overlapping.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { overlapping = emptyList() },
            title = { Text("此时段课程") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    overlapping.forEach { item ->
                        TextButton(onClick = {
                            overlapping = emptyList()
                            openCourse(item)
                        }) {
                            val name = settings.courseShortNames[item.course.id]?.takeIf(String::isNotBlank) ?: item.course.name
                            Text(listOf(name, item.course.location).filter(String::isNotBlank).joinToString(" · "))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { overlapping = emptyList() }) { Text("关闭") } },
        )
    }
}

/**
 * 课程卡片组件
 *
 * 在网格中显示的单个课程块。
 *
 * @param course 课程数据
 * @param isCurrentWeek 是否为本周课程 (非本周课程显示半透明)
 * @param onClick 点击回调
 */
@Composable
fun CourseCard(
    course: Course,
    isCurrentWeek: Boolean,
    isWallpaperSet: Boolean,
    interactive: Boolean = true,
    onClick: () -> Unit,
) {
    TimetableCourseCard(
        course = course,
        modifier = Modifier.fillMaxSize(),
        isCurrentWeek = isCurrentWeek,
        isWallpaperSet = isWallpaperSet,
        onClick = onClick.takeIf { interactive },
    )
}

/**
 * 非本周课程卡片颜色计算
 *
 * 处理策略：
 * 1. 基于课程原色
 * 2. 去饱和、降亮度，降低视觉存在感
 * 3. 降低透明度，让背景更柔和
 */
private fun buildNonCurrentCourseColor(rawColor: Color): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(rawColor.toArgb(), hsl)
    hsl[1] = (hsl[1] * 0.2f).coerceIn(0f, 0.6f)
    hsl[2] = (hsl[2] * 0.7f).coerceIn(0.3f, 0.8f)
    return Color(ColorUtils.HSLToColor(hsl)).copy(alpha = 0.3f)
}


/**
 * 假期模式视图
 *
 * 当当前日期超过学期总周数或未到开学日期时显示。
 *
 * @param modifier 修饰符
 * @param isBeforeSemesterStart 是否处于开学前
 */
@Composable
fun HolidayView(
    modifier: Modifier = Modifier,
    isBeforeSemesterStart: Boolean,
    daysUntilSemesterStart: Long? = null
) {
    // 提示文案：区分“开学前”与“学期结束”
    val titleText = if (isBeforeSemesterStart) "还未开学哦" else "好好享受假期吧！"
    val descText = if (isBeforeSemesterStart) {
        if (daysUntilSemesterStart != null) {
            if (daysUntilSemesterStart == 0L) {
                "明天就要接受知识的洗礼了"
            } else {
                "距开学还有 ${daysUntilSemesterStart} 天"
            }
        } else {
            "开学后将自动显示课程表，请耐心等待。"
        }
    } else {
        "本学期课程已全部结束，下学期也要加油哦。"
    }
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.BeachAccess,
                contentDescription = null,
                modifier = Modifier
                    .size(120.dp)
                    .padding(bottom = 24.dp)
                    .alpha(0.8f),
                tint = MaterialTheme.colorScheme.primary
            )
            
            Text(
                text = titleText,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = MaterialTheme.colorScheme.primary
            )
            
            Spacer(modifier = Modifier.height(8.dp))
            
            Text(
                text = descText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp)
            )
        }
    }
}
