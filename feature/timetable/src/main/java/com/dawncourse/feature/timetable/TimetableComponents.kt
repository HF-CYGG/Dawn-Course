package com.dawncourse.feature.timetable

import android.os.Trace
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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.BeachAccess
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.DividerType
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.AnimatedDropdownMenuWithVisibleDraw
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import com.dawncourse.core.ui.components.TimetableCourseCard
import com.dawncourse.core.ui.components.withWallpaperTextEdge
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.feedback.DawnSnapSheet
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.atomic.AtomicBoolean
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

/** 快照和无实际日期的课程网格沿用同一组节次坐标。 */
internal fun recurringWeekLayout(
    settings: AppSettings,
    items: List<TimetableLayoutItem>,
): WeekOccurrenceLayout {
    val maxNodes = settings.maxDailySections
    val breaks = sectionBreaks(settings.sectionTimes, maxNodes)
    val rows = recurringSectionRows(maxNodes, settings.courseItemHeightDp.toFloat(), breaks)
    return WeekOccurrenceLayout(
        rows, rows.last().bottom + rows.last().gapAfter, settings.sectionTimes, items, emptyMap(),
    )
}

private fun recurringSectionRows(maxNodes: Int, nodeHeight: Float, breaks: Set<Int>): List<WeekSectionRow> {
    var top = 0f
    return (1..maxNodes).map { section ->
        val gap = if (section in breaks) TIMETABLE_BREAK_HEIGHT.value else 0f
        WeekSectionRow(top, top + nodeHeight, gap).also { top = it.bottom + gap }
    }
}

/**
 * 课表顶部操作栏
 *
 * 显示当前周次、周次切换下拉菜单以及常用功能入口（导入、添加、设置）。
 *
 * @param displayedWeek 当前展示的周次（用户正在查看的周次）
 * @param realCurrentWeek 当前日期所属的真实周次（用于“当前”标记与本周提示）
 * @param isHolidayMode 是否处于假期模式（开学前或学期结束）
 * @param totalWeeks 有网格的最后一个日历周
 * @param firstGridWeek 有真实补课时可从第 0 周开始的菜单范围
 * @param onWeekSelected 周次选择回调
 * @param onSettingsClick 设置按钮点击回调
 * @param onAddClick 添加按钮点击回调
 * @param onImportClick 导入按钮点击回调
 * @param holidayWeek 假期项代表的真实周次，没有对应页面时置空
 */
/** 顶栏副标题显示内容与高亮语义。 */
private data class TimetableTopBarSubtitle(
    val text: String,
    val isCurrentWeek: Boolean,
)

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
    onSyncClick: () -> Unit,
    onOpenTodayAccessibility: (() -> Unit)? = null,
    onReturnToCurrentWeek: (() -> Unit)? = null,
    onShowAdjustmentRecords: (() -> Unit)? = null,
    holidayWeek: Int? = null,
    firstGridWeek: Int = 1,
    onOpenCollaboration: (() -> Unit)? = null,
    onShareClick: (() -> Unit)? = null,
    onReceiveClick: (() -> Unit)? = null,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    // 每次打开都有独立标记，菜单退场中重新打开也能记录新一轮绘制。
    var weekMenuOpening by remember { mutableStateOf<AtomicBoolean?>(null) }
    val opening = weekMenuOpening
    val showWeekMenu = opening != null
    val hasMenuActions = onReturnToCurrentWeek != null || onShowAdjustmentRecords != null
    val todayActionLabel = stringResource(R.string.timetable_today_courses)
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    // 普通窗口为假期项和前五周留足空间，矮窗口给下方操作留出滚动入口。
    val weekOptionsMaxHeight = if (hasMenuActions) {
        maxOf(minOf(304.dp, screenHeight - 144.dp), screenHeight * 0.55f).coerceAtMost(360.dp)
    } else 360.dp
    val wallpaperForeground = timetableWallpaperForeground(textColor)
    val showIconEdge = wallpaperForeground != Color.Unspecified

    TopAppBar(
        title = {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            testTagsAsResourceId = true
                            // 读屏可从周次标题打开窄屏今日列表。
                            if (!showWeekMenu && onOpenTodayAccessibility != null) {
                                customActions = listOf(CustomAccessibilityAction(todayActionLabel) {
                                    onOpenTodayAccessibility()
                                    true
                                })
                            }
                        }
                        .testTag(TimetableBenchmarkContract.WEEK_SWITCH_TEST_TAG)
                        .clickable {
                            if (weekMenuOpening == null) weekMenuOpening = AtomicBoolean(true)
                        }
                ) {
                    val reducedMotion = LocalReducedMotion.current
                    val weekTitleKey = if (isHolidayMode) Int.MIN_VALUE else displayedWeek
                    val weekTitleText = if (isHolidayMode) stringResource(R.string.timetable_holiday)
                    else stringResource(R.string.timetable_week_number, displayedWeek)
                    val weekTitleStyle = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ).tabularNumbers().withWallpaperTextEdge(wallpaperForeground)
                    // 因 core/ui 的 DawnRollingText 受内部 LocalDawnToolsAppearance 门控且不支持 maxLines/overflow，
                    // 此处保留同款方向滚轮与等宽样式，确保主课表在非工具外观下同样平滑且不溢出。
                    if (reducedMotion) {
                        Text(
                            text = weekTitleText,
                            modifier = Modifier.weight(1f, fill = false),
                            style = weekTitleStyle,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        AnimatedContent(
                            targetState = weekTitleKey to weekTitleText,
                            modifier = Modifier.weight(1f, fill = false).clipToBounds(),
                            contentAlignment = Alignment.CenterStart,
                            transitionSpec = {
                                val fraction = if (targetState.first > initialState.first) 0.4f else -0.4f
                                val duration = DawnMotionTokens.DURATION_QUICK_MS
                                val easing = DawnMotionTokens.EaseOutStrong
                                val enter = slideInVertically(tween(duration, easing = easing)) {
                                    (it * fraction).roundToInt()
                                } + fadeIn(tween(duration, easing = easing))
                                val exit = slideOutVertically(tween(duration, easing = easing)) {
                                    (-it * fraction).roundToInt()
                                } + fadeOut(tween(duration, easing = easing))
                                (enter togetherWith exit).using(SizeTransform(clip = false))
                            },
                            label = "timetableWeekTitle",
                        ) { shown ->
                            val isCurrent = shown.first == weekTitleKey
                            val semantics = if (isCurrent) Modifier else
                                Modifier.clearAndSetSemantics { hideFromAccessibility() }
                            Text(
                                text = shown.second,
                                modifier = semantics,
                                style = weekTitleStyle,
                                color = textColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TimetableToolbarIcon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = stringResource(R.string.timetable_switch_week),
                        showEdge = showIconEdge,
                        modifier = Modifier.padding(start = 4.dp),
                        tint = textColor,
                    )
                }
                val subtitleLineHeight = MaterialTheme.typography.labelSmall.lineHeight
                val subtitleSlotHeight = with(LocalDensity.current) {
                    if (subtitleLineHeight.isSp) subtitleLineHeight.toDp() else 16.dp
                }
                val subtitleState = when {
                    isHolidayMode -> TimetableTopBarSubtitle(
                        text = if (displayedWeek == 0) stringResource(R.string.timetable_showing_holiday)
                        else stringResource(R.string.timetable_showing_week, displayedWeek),
                        isCurrentWeek = false,
                    )
                    displayedWeek == realCurrentWeek -> TimetableTopBarSubtitle(
                        text = stringResource(R.string.timetable_this_week),
                        isCurrentWeek = true,
                    )
                    else -> null
                }
                // 固定预留副标题行高，滑过“本周”与非本周边界时周次标题不会上下跳位。
                val subtitleReducedMotion = LocalReducedMotion.current
                Box(
                    modifier = Modifier.heightIn(min = subtitleSlotHeight),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AnimatedContent(
                        targetState = subtitleState,
                        transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(subtitleReducedMotion) },
                        label = "timetableWeekSubtitle",
                    ) { shown ->
                        if (shown != null) {
                            Text(
                                text = shown.text,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (shown.isCurrentWeek) FontWeight.Bold else FontWeight.Medium,
                                    color = when {
                                        wallpaperForeground != Color.Unspecified -> wallpaperForeground
                                        shown.isCurrentWeek -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                ).tabularNumbers().withWallpaperTextEdge(wallpaperForeground),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Spacer(Modifier.height(subtitleSlotHeight))
                        }
                    }
                }
                
                AnimatedDropdownMenuWithVisibleDraw(
                    expanded = showWeekMenu,
                    onDismissRequest = { weekMenuOpening = null },
                    modifier = Modifier
                        .heightIn(max = 576.dp)
                        .width(220.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    drawVisibleContent = {
                        if (opening != null && weekMenuOpening === opening && opening.compareAndSet(true, false)) {
                            Trace.beginSection("Dawn#StartupWeekMenuFirstDraw")
                            try {
                                drawContent()
                            } finally {
                                Trace.endSection()
                            }
                        } else {
                            drawContent()
                        }
                    },
                ) {
                    // 周次独立滚动，常用操作留在下方。极矮窗口仍可滚动整个弹层。
                    Column(
                        modifier = Modifier
                            .heightIn(max = weekOptionsMaxHeight)
                            .semantics { testTagsAsResourceId = true }
                            .testTag(TimetableBenchmarkContract.WEEK_OPTIONS_TEST_TAG)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        val isHolidaySelected = holidayWeek != null && displayedWeek == holidayWeek
                        val isHolidayCurrent = holidayWeek != null && realCurrentWeek == holidayWeek
                        val holidayTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            .let { if (holidayWeek != null) it else it.copy(alpha = 0.38f) }
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.BeachAccess,
                                        contentDescription = null,
                                        tint = holidayTextColor,
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.timetable_holiday),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = holidayTextColor,
                                        fontWeight = if (isHolidaySelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    if (isHolidayCurrent) {
                                        Text(
                                            text = stringResource(R.string.timetable_current),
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
                            enabled = holidayWeek != null,
                            onClick = {
                                holidayWeek?.let(onWeekSelected)
                                weekMenuOpening = null
                            },
                            modifier = Modifier
                                .semantics { selected = isHolidaySelected }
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
                        for (i in firstGridWeek..totalWeeks) {
                            val isDisplayedWeek = i == displayedWeek
                            val isRealCurrent = i == realCurrentWeek
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = stringResource(R.string.timetable_week_number, i),
                                            style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                                            fontWeight = if (isDisplayedWeek) FontWeight.Bold else FontWeight.Normal
                                        )
                                        Spacer(modifier = Modifier.weight(1f))
                                        if (isRealCurrent) {
                                            Text(
                                                text = stringResource(R.string.timetable_current),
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
                                    weekMenuOpening = null
                                },
                                modifier = Modifier
                                    .semantics {
                                        selected = isDisplayedWeek
                                        testTagsAsResourceId = true
                                    }
                                    .testTag(TimetableBenchmarkContract.weekOptionTag(i))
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
                    if (hasMenuActions) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
                        if (onReturnToCurrentWeek != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.timetable_return_to_this_week)) },
                                onClick = {
                                    weekMenuOpening = null
                                    onReturnToCurrentWeek()
                                },
                            )
                        }
                        if (onShowAdjustmentRecords != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.timetable_adjustment_records)) },
                                onClick = {
                                    weekMenuOpening = null
                                    onShowAdjustmentRecords()
                                },
                            )
                        }
                    }
                }
            }
        },
        actions = {
            IconButton(onClick = onSyncClick) {
                TimetableToolbarIcon(
                    Icons.Default.Refresh,
                    stringResource(R.string.timetable_auto_update),
                    showEdge = showIconEdge,
                )
            }
            var editingMenu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { editingMenu = true }) {
                    TimetableToolbarIcon(
                        Icons.Default.Add,
                        stringResource(R.string.timetable_add_or_import),
                        showEdge = showIconEdge,
                    )
                }
                AnimatedDropdownMenu(
                    expanded = editingMenu,
                    onDismissRequest = { editingMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.timetable_add_course)) },
                        leadingIcon = { Icon(Icons.Default.Add, null) },
                        onClick = {
                            editingMenu = false
                            onAddClick()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.timetable_import_courses)) },
                        leadingIcon = { Icon(Icons.Default.CloudDownload, null) },
                        onClick = {
                            if (editingMenu) {
                                editingMenu = false
                                onImportClick()
                            }
                        },
                    )
                    if (onShareClick != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.timetable_share_current)) },
                        leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = {
                            if (editingMenu) {
                                editingMenu = false
                                onShareClick()
                            }
                        },
                    )
                    if (onReceiveClick != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.timetable_receive_schedule)) },
                        leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                        onClick = {
                            if (editingMenu) {
                                editingMenu = false
                                onReceiveClick()
                            }
                        },
                    )
                }
            }
            if (onOpenCollaboration != null) {
                IconButton(onClick = onOpenCollaboration) {
                    TimetableToolbarIcon(
                        Icons.Default.Groups,
                        stringResource(R.string.timetable_collaboration_tools),
                        showEdge = showIconEdge,
                    )
                }
            }
            IconButton(onClick = onSettingsClick) {
                TimetableToolbarIcon(
                    Icons.Default.Settings,
                    stringResource(R.string.timetable_settings),
                    showEdge = showIconEdge,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            titleContentColor = textColor,
            actionIconContentColor = textColor
        ),
        modifier = Modifier
    )
}

/** 仅在壁纸上的顶栏图标补充反色轮廓，主图标沿用原有色值、语义和按钮热区。 */
@Composable
private fun TimetableToolbarIcon(
    imageVector: ImageVector,
    contentDescription: String,
    showEdge: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val painter = rememberVectorPainter(imageVector)
    val edge = if (showEdge) Modifier.drawWithCache {
        val radius = 1.dp.toPx()
        val edgeColor = if (tint.luminance() >= 0.5f) Color.Black else Color.White
        val edgeFilter = ColorFilter.tint(edgeColor)
        val offsets = listOf(
            Offset(-radius, 0f), Offset(radius, 0f),
            Offset(0f, -radius), Offset(0f, radius),
        )
        onDrawBehind {
            val iconSize = size
            // 同一矢量的四向偏移只扩展图形轮廓，由后绘制的主图标盖住内部。
            with(painter) {
                for (offset in offsets) {
                    translate(left = offset.x, top = offset.y) {
                        draw(iconSize, colorFilter = edgeFilter)
                    }
                }
            }
        }
    } else Modifier
    Icon(
        painter = painter,
        contentDescription = contentDescription,
        modifier = modifier.then(edge),
        tint = tint,
    )
}

internal data class WeekTimeMarker(val positionDp: Float, val label: String)

/** 圆点与网格横线共享纵坐标，轴侧标签提供唯一的当前时间语义。 */
@Composable
internal fun CurrentTimeAxisMarker(
    timeMarker: State<WeekTimeMarker?>,
    modifier: Modifier = Modifier,
    wallpaperForeground: Color = Color.Unspecified,
) {
    val marker = timeMarker.value ?: return
    val primary = MaterialTheme.colorScheme.primary
    val hasWallpaperForeground = wallpaperForeground != Color.Unspecified
    val labelBackground = if (hasWallpaperForeground) Modifier else Modifier.background(MaterialTheme.colorScheme.surface)
    val description = stringResource(R.string.timetable_current_time, marker.label)
    Layout(
        modifier = modifier.drawBehind {
            val edge = if (layoutDirection == LayoutDirection.Ltr) size.width else 0f
            drawCircle(
                color = primary,
                radius = 2.5.dp.toPx(),
                center = Offset(edge, marker.positionDp.dp.toPx()),
            )
        },
        content = {
            Text(
                text = marker.label,
                modifier = Modifier
                    .clearAndSetSemantics { contentDescription = description }
                    .then(labelBackground)
                    .padding(
                        horizontal = if (hasWallpaperForeground) 1.5.dp else 1.dp,
                        vertical = if (hasWallpaperForeground) 0.5.dp else 0.dp,
                    ),
                style = TextStyle(
                    color = if (hasWallpaperForeground) wallpaperForeground else primary,
                    fontSize = with(LocalDensity.current) { 8.dp.toSp() },
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ).withWallpaperTextEdge(wallpaperForeground),
                maxLines = 1,
            )
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val labelSpace = (width - 3.dp.roundToPx()).coerceAtLeast(0)
        val label = measurables.single().measure(
            constraints.copy(minWidth = 0, maxWidth = labelSpace, minHeight = 0),
        )
        val x = (labelSpace - label.width) / 2
        val y = (marker.positionDp.dp.roundToPx() - label.height / 2).coerceIn(0, height - label.height)
        layout(width, height) {
            label.placeRelative(x, y)
        }
    }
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
    val reducedMotion = LocalReducedMotion.current
    val labels = stringArrayResource(R.array.timetable_weekdays)
    val days = weekDates?.map { it.dayOfWeek.value } ?: (1..if (settings.showWeekend) 7 else 5).toList()
    val today = todayDate.dayOfWeek.value // 从周一的 1 到周日的 7。
    val maxDotSize = 4.dp
    val wallpaperForeground = timetableWallpaperForeground(textColor)
    val hasWallpaperForeground = wallpaperForeground != Color.Unspecified
    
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
                targetValue = if (isToday) maxDotSize else 0.dp,
                animationSpec = if (reducedMotion) snap() else DawnMotionTokens.snappySpring(),
                label = "todayDot"
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = labels[dayValue - 1],
                    style = LocalTextStyle.current.withWallpaperTextEdge(wallpaperForeground),
                    color = if (isToday || hasWallpaperForeground) textColor
                        else textColor.copy(alpha = 0.7f),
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
                        style = MaterialTheme.typography.labelSmall.tabularNumbers().withWallpaperTextEdge(wallpaperForeground),
                        color = if (isToday || hasWallpaperForeground) textColor
                            else textColor.copy(alpha = 0.5f),
                        fontSize = if (isToday) 11.sp else 10.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Light
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                } else {
                    Spacer(modifier = Modifier.height(4.dp))
                }

                // 圆点有固定占位，切换日期时只在绘制层改变尺寸。
                Box(
                    modifier = Modifier.size(maxDotSize)
                        .graphicsLayer {
                            val scale = (dotSize / maxDotSize).coerceIn(0f, 1f)
                            scaleX = scale
                            scaleY = scale
                        }
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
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
    val breaks = if (weekLayout == null) remember(times, maxNodes) { sectionBreaks(times, maxNodes) } else emptySet()
    val wallpaperForeground = timetableWallpaperForeground(textColor)
    val timeTextColor = if (wallpaperForeground != Color.Unspecified) textColor else textColor.copy(alpha = 0.8f)
    val timeStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 8.sp,
        fontFamily = FontFamily.Monospace,
    ).withWallpaperTextEdge(wallpaperForeground)

    Column(
        modifier = modifier.width(TIME_COLUMN_WIDTH),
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
                    ).tabularNumbers().withWallpaperTextEdge(wallpaperForeground),
                    color = textColor
                )
                // Show configured time or default
                val sectionTime = times.getOrNull(i - 1)
                val startTime = sectionTime?.startTime
                val endTime = sectionTime?.endTime
                
                if (settings.showSidebarTime && startTime != null) Text(
                    text = startTime,
                    style = timeStyle,
                    color = timeTextColor
                )
                
                if (settings.showSidebarTime && endTime != null) {
                    Text(
                        text = endTime,
                        style = timeStyle,
                        color = timeTextColor
                    )
                }
            }
            val gap = row?.gapAfter?.dp ?: if (i in breaks) TIMETABLE_BREAK_HEIGHT else 0.dp
            if (gap > 0.dp) {
                Box(Modifier.height(gap), contentAlignment = Alignment.Center) {
                    if (gap >= TIMETABLE_BREAK_HEIGHT) {
                        Text(stringResource(R.string.timetable_break), style = MaterialTheme.typography.labelSmall, color = textColor)
                    }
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
 * @param makeupDates 可安排单次补课的教学例外日
 * @param onMakeupSlotClick 教学例外日未占用节次的补课回调
 * @param wallpaperForeground 当前壁纸合成后的前景色，未加载时为 [Color.Unspecified]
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
    weekLayout: WeekOccurrenceLayout? = null,
    makeupDates: Set<LocalDate> = emptySet(),
    onMakeupSlotClick: ((LocalDate, Int) -> Unit)? = null,
    timeMarker: State<WeekTimeMarker?>? = null,
    overlapPageActive: Boolean = interactive,
    onOverlapSheetChange: ((owner: Any, open: Boolean) -> Unit)? = null,
    wallpaperForeground: Color = Color.Unspecified,
) {
    val settings = LocalAppSettings.current
    val maxNodes = settings.maxDailySections
    val nodeHeight = settings.courseItemHeightDp.dp
    val rows = weekLayout?.rows ?: remember(settings.sectionTimes, nodeHeight, maxNodes) {
        recurringSectionRows(maxNodes, nodeHeight.value, sectionBreaks(settings.sectionTimes, maxNodes))
    }
    val totalHeight = (weekLayout?.height ?: (rows.last().bottom + rows.last().gapAfter)).dp
    val timeLineColor = MaterialTheme.colorScheme.primary
    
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

    val layoutItems = weekLayout?.items ?: remember(courses, currentWeek, settings.hideNonThisWeek, settings.showWeekend, maxNodes) {
        TimetableLayoutEngine.calculateLayoutItems(
            courses = courses,
            currentWeek = currentWeek,
            maxNodes = maxNodes,
            hideNonThisWeek = settings.hideNonThisWeek,
            showWeekend = settings.showWeekend
        )
    }
    // 翻周或离开周视图时撤下窗口，并丢弃原来的课程选择。
    var overlapping by remember(layoutItems, overlapPageActive) {
        mutableStateOf<List<TimetableLayoutItem>>(emptyList())
    }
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
                            size = Size(width, row.gapAfter.dp.toPx()),
                        )
                    }
                }
                timeMarker?.value?.let { marker ->
                    // 画在背景和分割线上方，课程卡片及正文随后覆盖。
                    val y = marker.positionDp.dp.toPx()
                    clipRect {
                        drawLine(timeLineColor, Offset(0f, y), Offset(width, y), strokeWidth = 1.dp.toPx())
                    }
                }
            }
    ) {
        if (interactive && weekDates != null && makeupDates.isNotEmpty() && onMakeupSlotClick != null) {
            // 卡片位置由周布局决定，分钟信号不参与空格占用缓存。
            val occupiedSlots = remember(rows, layoutItems, weekDates.size) {
                Array(rows.size) { BooleanArray(weekDates.size) }.also { occupied ->
                    layoutItems.forEach { item ->
                        val day = item.safeDayOfWeek - 1
                        if (day in weekDates.indices) {
                            val top = item.topDp ?: rows[item.safeStartSection - 1].top
                            val bottom = item.bottomDp ?: rows[item.safeEndSection - 1].bottom
                            rows.forEachIndexed { index, row ->
                                if (top < row.bottom && bottom > row.top) occupied[index][day] = true
                            }
                        }
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
                if (rows.first().top > 0f) Spacer(Modifier.height(rows.first().top.dp))
                rows.forEachIndexed { index, row ->
                    val section = index + 1
                    val rowHeight = (row.bottom - row.top).dp
                    Row(Modifier.fillMaxWidth().height(rowHeight)) {
                        weekDates.forEachIndexed { day, date ->
                            val slot = Modifier.weight(1f).height(rowHeight)
                            if (date in makeupDates && !occupiedSlots[index][day]) {
                                val label = stringResource(
                                    R.string.timetable_schedule_makeup_slot,
                                    date.monthValue, date.dayOfMonth, section,
                                )
                                Spacer(slot.clickable(onClickLabel = label) {
                                    onMakeupSlotClick(date, section)
                                })
                            } else {
                                Spacer(slot)
                            }
                        }
                    }
                    if (row.gapAfter > 0f) Spacer(Modifier.height(row.gapAfter.dp))
                }
            }
        }
        // 正常教学周即使无课也保留网格版式，假期提示由实况课表的假期页负责。
        if (layoutItems.isEmpty() && weekDates == null) {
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
                    text = stringResource(R.string.timetable_grid_empty),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    fontWeight = FontWeight.Medium
                )
            }
        } else {
            Layout(
                content = {
                    val isWallpaperSet = !settings.wallpaperUri.isNullOrBlank()
                    CompositionLocalProvider(LocalWallpaperContrastColor provides wallpaperForeground) {
                        layoutItems.forEachIndexed { index, item ->
                            val course = item.course
                            androidx.compose.runtime.key(item.occurrence?.id?.stableKey ?: course.id, index) {
                                CourseCard(
                                    course = course,
                                    isCurrentWeek = item.isCurrentWeek,
                                    isWallpaperSet = isWallpaperSet,
                                    interactive = interactive,
                                    onClick = {
                                        val conflicts = layoutItems.filter(item::overlapsInGrid)
                                        if (conflicts.size > 1) {
                                            if (overlapPageActive) overlapping = conflicts
                                        } else {
                                            openCourse(item)
                                        }
                                    }
                                )
                            }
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
    if (overlapPageActive && overlapping.isNotEmpty()) {
        if (onOverlapSheetChange != null) {
            val report by rememberUpdatedState(onOverlapSheetChange)
            DisposableEffect(Unit) {
                val owner = Any()
                report(owner, true)
                onDispose { report(owner, false) }
            }
        }
        DawnSnapSheet(
            onDismissRequest = { overlapping = emptyList() },
            title = stringResource(R.string.timetable_feedback_overlapping_courses),
        ) {
            overlapping.forEach { item ->
                val name = settings.courseShortNames[item.course.id]?.takeIf(String::isNotBlank) ?: item.course.name
                DawnListRow(
                    title = name,
                    subtitle = item.course.location.takeIf(String::isNotBlank),
                    onClick = {
                        overlapping = emptyList()
                        openCourse(item)
                    },
                )
            }
        }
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
 * @param wallpaperForeground 已选定的壁纸保护前景色，未指定时沿用假期页主题配色。
 */
@Composable
fun HolidayView(
    modifier: Modifier = Modifier,
    isBeforeSemesterStart: Boolean,
    daysUntilSemesterStart: Long? = null,
    wallpaperForeground: Color = Color.Unspecified,
) {
    val foreground = wallpaperForeground.takeUnless { it == Color.Unspecified }
    val accent = foreground ?: MaterialTheme.colorScheme.primary
    // 提示文案：区分“开学前”与“学期结束”
    val titleText = stringResource(
        if (isBeforeSemesterStart) R.string.timetable_holiday_before_title else R.string.timetable_holiday_after_title,
    )
    val descText = if (isBeforeSemesterStart) {
        if (daysUntilSemesterStart != null) {
            if (daysUntilSemesterStart == 0L) {
                stringResource(R.string.timetable_holiday_starts_tomorrow)
            } else {
                pluralStringResource(
                    R.plurals.timetable_holiday_starts_in_days,
                    daysUntilSemesterStart.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    daysUntilSemesterStart,
                )
            }
        } else {
            stringResource(R.string.timetable_holiday_before_detail)
        }
    } else {
        stringResource(R.string.timetable_holiday_after_detail)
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
                tint = accent
            )
            
            Text(
                text = titleText,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ).withWallpaperTextEdge(wallpaperForeground),
                color = accent
            )
            
            Spacer(modifier = Modifier.height(8.dp))
            
            Text(
                text = descText,
                style = MaterialTheme.typography.bodyLarge.withWallpaperTextEdge(wallpaperForeground),
                color = foreground ?: MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp)
            )
        }
    }
}
