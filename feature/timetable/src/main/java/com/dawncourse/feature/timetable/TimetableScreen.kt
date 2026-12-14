package com.dawncourse.feature.timetable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.activity.compose.ReportDrawnWhen
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.ui.theme.LocalAppSettings
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

import androidx.compose.runtime.saveable.rememberSaveable
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * 课表功能入口路由 (Composable Route)
 *
 * 负责连接 ViewModel 和 UI，处理导航事件。
 *
 * @param viewModel [TimetableViewModel] 实例
 * @param onSettingsClick 跳转设置点击回调
 * @param onAddClick 添加课程点击回调
 * @param onImportClick 导入课程点击回调
 * @param onCourseClick 课程点击回调 (用于编辑)
 */
@Composable
fun TimetableRoute(
    viewModel: TimetableViewModel = hiltViewModel(),
    onSettingsClick: () -> Unit,
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onCourseClick: (Long) -> Unit,
    onNavigateToQidiSync: () -> Unit,
    onNavigateToZfSync: () -> Unit,
    onQuickAdd: ((TimetableQuickAdd) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val userMessage by viewModel.userMessage.collectAsState()
    val boundProvider by viewModel.boundProvider.collectAsState()
    
    TimetableScreen(
        uiState = uiState,
        userMessage = userMessage,
        onUserMessageShown = { viewModel.userMessageShown() },
        onAddClick = onAddClick,
        onImportClick = onImportClick,
        onSyncClick = {
            when (boundProvider) {
                SyncProviderType.QIDI -> onNavigateToQidiSync()
                SyncProviderType.ZF -> onNavigateToZfSync()
                SyncProviderType.WAKEUP -> viewModel.showUserMessage("WakeUp 口令自动更新已下线，请绑定正方教务账号")
                // WebDAV 仅在设置页配置与操作
                SyncProviderType.WEBDAV -> viewModel.showUserMessage("WebDAV 同步请在设置页进行")
                null -> viewModel.showUserMessage("未绑定自动更新账号，请在设置→数据与同步绑定正方教务")
            }
        },
        onSettingsClick = onSettingsClick,
        onCourseClick = onCourseClick,
        onUndoReschedule = { viewModel.undoReschedule(it) },
        onConfirmDelete = { viewModel.deleteCoursesWithUndo(it) },
        onUndoDelete = { viewModel.undoDelete() },
        onQuickAdd = onQuickAdd,
        onSaveShortName = viewModel::saveShortName,
        onFollowCourse = viewModel::followCourse,
        onApplyOccurrenceAdjustment = viewModel::applyCourseAdjustment,
        onUndoOccurrenceAdjustment = viewModel::undoCourseAdjustment,
    )
}

/**
 * 课表界面 (Screen)
 *
 * 课表功能的主界面，包含以下核心部分：
 * 1. [TimetableBackground]: 沉浸式背景
 * 2. [TimetableTopBar]: 顶部操作栏 (周次切换、功能入口)
 * 3. [HorizontalPager]: 周次切换容器
 * 4. [TimetableGrid]: 课程网格展示
 * 5. [CourseDetailSheet]: 课程详情弹窗
 *
 * @param uiState UI 状态
 * @param userMessage 用户提示消息
 * @param onUserMessageShown 消息已显示回调
 * @param onAddClick 添加课程回调
 * @param onImportClick 导入课程回调
 * @param onSettingsClick 设置回调
 * @param onCourseClick 课程点击回调
 * @param onUndoReschedule 撤销调课回调
 * @param onConfirmDelete 确认删除回调
 * @param onUndoDelete 撤销删除回调
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalComposeUiApi::class
)
@Composable
internal fun TimetableScreen(
    uiState: TimetableUiState,
    userMessage: String? = null,
    onUserMessageShown: () -> Unit = {},
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onSyncClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onCourseClick: (Long) -> Unit,
    onUndoReschedule: (Course) -> Unit,
    onConfirmDelete: (List<Course>) -> Unit,
    onUndoDelete: () -> Unit,
    onQuickAdd: ((TimetableQuickAdd) -> Unit)? = null,
    onSaveShortName: ((Course, String) -> Unit)? = null,
    onFollowCourse: ((CourseOccurrence) -> Unit)? = null,
    onApplyOccurrenceAdjustment: ((CourseAdjustmentScope, CourseAdjustmentRequest, (String?) -> Unit) -> Unit)? = null,
    onUndoOccurrenceAdjustment: ((CourseAdjustmentScope, CourseOccurrenceOverride, (String?) -> Unit) -> Unit)? = null,
) {
    val readyState = uiState as? TimetableUiState.Success
    val adjustmentScope = readyState?.semester?.let { semester ->
        readyState.activeProfileUuid?.let { uuid -> CourseAdjustmentScope(semester.profileId, semester.id, uuid) }
    }
    // 选中的课程，用于显示详情弹窗
    var selectedCourse by remember(adjustmentScope) { mutableStateOf<Course?>(null) }
    var selectedOccurrence by remember(adjustmentScope) { mutableStateOf<CourseOccurrence?>(null) }
    var adjustmentTarget by remember(adjustmentScope) { mutableStateOf<Pair<Course, CourseOccurrence?>?>(null) }
    var makeupSlot by remember(adjustmentScope) { mutableStateOf<TimetableQuickAdd?>(null) }
    var showAdjustmentRecords by remember(adjustmentScope) { mutableStateOf(false) }
    var showToday by rememberSaveable { mutableStateOf(false) }
    var sundayFirst by rememberSaveable { mutableStateOf(false) }
    // 选中的课程 ID，用于显示调课弹窗
    var rescheduleCourseId by remember { mutableStateOf<Long?>(null) }
    // 待删除的课程列表（用于显示确认弹窗）
    var coursesToDelete by remember { mutableStateOf<List<Course>?>(null) }
    // 待删除的目标课程（用于区分“仅删除本时段”）
    var targetCourseForDelete by remember { mutableStateOf<Course?>(null) }
    
    // 标记是否已自动滚动到当前周 (使用 rememberSaveable 在配置变更/导航返回时保持状态，冷启动时重置)
    var hasScrolledToCurrentWeek by rememberSaveable { mutableStateOf(false) }
    
    val snackbarHostState = remember { SnackbarHostState() }
    
    val settings = LocalAppSettings.current
    // 壁纸亮度判断结果（true 表示亮图，false 表示暗图）
    var isWallpaperLight by remember(settings.wallpaperUri) { mutableStateOf(false) }
    val timetableTextColor = if (settings.wallpaperUri.isNullOrBlank()) {
        MaterialTheme.colorScheme.onSurface
    } else {
        if (isWallpaperLight) Color(0xFF1A1A1A) else Color.White
    }

    // 只在 Repository 驱动的真实 Success 已进入可渲染课表分支时上报 fully drawn。
    // Macrobenchmark 对应等待的 testTag 同样只附着在该分支，避免误等加载期周次按钮。
    ReportDrawnWhen { TimetableBenchmarkContract.isContentReady(uiState) }

    // 显示 Snackbar
    LaunchedEffect(userMessage) {
        if (userMessage != null) {
            val showUndo = userMessage.startsWith("课程已删除") || userMessage.startsWith("已删除")
            val result = if (showUndo) {
                snackbarHostState.showSnackbar(
                    message = userMessage,
                    actionLabel = "撤销",
                    withDismissAction = true
                )
            } else {
                snackbarHostState.showSnackbar(message = userMessage)
            }
            if (showUndo && result == SnackbarResult.ActionPerformed) {
                onUndoDelete()
            }
            onUserMessageShown()
        }
    }
    
    // 计算当前真实周次
    val semesterStartDate = readyState?.semesterStartDate
    val todayDate = readyState?.let { it.now.atZone(it.zone).toLocalDate() } ?: LocalDate.now()
    val isBeforeSemesterStart = semesterStartDate != null && todayDate.isBefore(semesterStartDate)
    val firstDisplayedDate = semesterStartDate?.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        ?.let { monday -> if (settings.showWeekend && sundayFirst) monday.minusDays(1) else monday }
    val realCurrentWeek = when {
        isBeforeSemesterStart -> 0
        firstDisplayedDate != null -> ChronoUnit.WEEKS.between(firstDisplayedDate, todayDate).toInt() + 1
        else -> readyState?.currentWeek ?: 1
    }
    // 学期总周数由 Room 驱动的 UiState 提供，禁止回退到 AppSettings 的旧缓存。
    val configuredWeeks = when (uiState) {
        is TimetableUiState.Success -> uiState.totalWeeks
        else -> 20
    }
    // 同时兜住“课程周数超过学期总周数”的异常/旧数据（issue #109）：
    // 只上一周的课若落在第 N 周且 N > Room 中的学期总周数，不能被“假期页”挡住，
    // 周次选择器也选不到。取当前学期总周数与所有课程最大结束周的较大值。
    // coerceAtMost(53)：即使某条脏数据带了异常大的 endWeek，也不会把 Pager /
    // 周次菜单（TimetableComponents.kt 里的 for i in 1..totalWeeks）撑爆。
    val maxCourseWeek = ((uiState as? TimetableUiState.Success)?.courses?.maxOfOrNull { it.endWeek } ?: 0)
        .coerceAtMost(53)
    val lastActualWeek = readyState?.occurrences?.lastOrNull()?.actualDate?.let { last ->
        firstDisplayedDate?.let { (ChronoUnit.WEEKS.between(it, last).toInt() + 1).coerceAtMost(53) }
    } ?: 0
    val maxWeeks = maxOf(configuredWeeks, maxCourseWeek, lastActualWeek)
    // 允许 Pager 扩展到当前真实周次（如果超过总周数）
    val basePageCount = maxOf(maxWeeks, realCurrentWeek.coerceAtLeast(1))
    val hasHolidayPage = isBeforeSemesterStart
    val pageCount = basePageCount + if (hasHolidayPage) 1 else 0

    // Pager 状态管理
    val pagerState = rememberPagerState(
        initialPage = if (hasHolidayPage) {
            val targetPage = if (realCurrentWeek <= 0) 0 else realCurrentWeek
            targetPage.coerceIn(0, pageCount - 1)
        } else {
            (realCurrentWeek - 1).coerceIn(0, pageCount - 1)
        },
        pageCount = { pageCount }
    )
    
    // 根据 Pager 计算当前展示的周次
    val displayedWeek by remember(hasHolidayPage) {
        derivedStateOf {
            if (hasHolidayPage) pagerState.currentPage else pagerState.currentPage + 1
        }
    }
    
    val scope = rememberCoroutineScope()

    // 首次加载时自动滚动到当前周
    LaunchedEffect(uiState) {
        if (!hasScrolledToCurrentWeek && uiState is TimetableUiState.Success) {
            // 仅当学期数据已加载（semesterStartDate != null）时才执行自动滚动，
            // 避免在数据加载初期（Success 但无 semesterStartDate）错误消耗滚动标记。
            if (uiState.semesterStartDate != null) {
                val targetPage = (if (hasHolidayPage) realCurrentWeek else realCurrentWeek - 1)
                    .coerceIn(0, pageCount - 1)
                if (targetPage != pagerState.currentPage) {
                    pagerState.scrollToPage(targetPage)
                }
                hasScrolledToCurrentWeek = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. 背景图 (沉浸式) - 使用独立组件以优化性能
        TimetableBackground(
            wallpaperUri = settings.wallpaperUri,
            wallpaperMode = settings.wallpaperMode,
            backgroundBlur = settings.backgroundBlur,
            backgroundBrightness = settings.backgroundBrightness,
            transparency = settings.transparency,
            onWallpaperLightChanged = { isWallpaperLight = it }
        )

        // 2. 内容层 (Scaffold)
        // 关键：Scaffold 背景设为透明，否则会挡住下面的壁纸
        Scaffold(
            containerColor = Color.Transparent, // 透明背景
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                // 顶部栏 (透明背景)
                TimetableTopBar(
                    displayedWeek = displayedWeek,
                    realCurrentWeek = realCurrentWeek,
                    isHolidayMode = displayedWeek == 0 || displayedWeek > maxWeeks,
                    totalWeeks = maxWeeks,
                    onWeekSelected = { week ->
                        scope.launch {
                            hasScrolledToCurrentWeek = true
                            val targetPage = if (hasHolidayPage) week else (week - 1)
                            val safeTargetPage = targetPage.coerceIn(0, pageCount - 1)
                            pagerState.animateScrollToPage(safeTargetPage)
                        }
                    },
                    onSettingsClick = onSettingsClick,
                    onAddClick = onAddClick,
                    onImportClick = onImportClick,
                    onSyncClick = onSyncClick
                )
            },
            contentColor = MaterialTheme.colorScheme.onBackground
        ) { padding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                val wide = maxWidth >= 840.dp
                val selectOccurrence: (CourseOccurrence) -> Unit = {
                    selectedOccurrence = it
                    selectedCourse = it.course
                }
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f)) {
                        if (!wide && readyState != null) TodayTimetable(
                            state = readyState, expanded = showToday, onToggle = { showToday = !showToday },
                            onOccurrenceClick = selectOccurrence,
                            modifier = if (showToday) Modifier.weight(1f) else Modifier,
                        )
                        if (wide || !showToday || readyState == null) {
                            if (readyState != null) Row {
                                TextButton(
                                    onClick = {
                                        val page = (if (hasHolidayPage) realCurrentWeek else realCurrentWeek - 1)
                                            .coerceIn(0, pageCount - 1)
                                        scope.launch { pagerState.animateScrollToPage(page) }
                                    },
                                    enabled = displayedWeek != realCurrentWeek,
                                ) { Text("回到本周") }
                                if (settings.showWeekend) {
                                    TextButton(onClick = { sundayFirst = !sundayFirst }) {
                                        Text(if (sundayFirst) "周日开始" else "周一开始")
                                    }
                                }
                                if (adjustmentScope != null && onUndoOccurrenceAdjustment != null) {
                                    TextButton(onClick = { showAdjustmentRecords = true }) { Text("调整记录") }
                                }
                            }
                            // 3. 可滚动的课表区域 (Pager)
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.weight(1f),
                                beyondViewportPageCount = 1 // 预加载前后各1页，大幅提升滑动流畅度（Compose 1.7+ 由 beyondBoundsPageCount 更名）
                            ) { page ->
                                val week = if (hasHolidayPage) page else page + 1

                                if (week > maxWeeks || (hasHolidayPage && week == 0)) {
                                    val daysUntilSemesterStart = if (hasHolidayPage && week == 0) {
                                        semesterStartDate?.let { ChronoUnit.DAYS.between(todayDate, it).coerceAtLeast(0) }
                                    } else {
                                        null
                                    }
                                    HolidayView(
                                        modifier = Modifier.fillMaxSize(),
                                        isBeforeSemesterStart = hasHolidayPage && week == 0,
                                        daysUntilSemesterStart = daysUntilSemesterStart
                                    )
                                } else {
                                    val weekDates = remember(firstDisplayedDate, week, settings.showWeekend) {
                                        firstDisplayedDate?.let { first ->
                                            val weekStart = first.plusWeeks((week - 1).toLong())
                                            List(if (settings.showWeekend) 7 else 5) { weekStart.plusDays(it.toLong()) }
                                        }
                                    }
                                    val weekLayout = if (readyState != null && weekDates != null) {
                                        remember(
                                            weekDates, readyState.occurrences, readyState.courses, readyState.calendar,
                                            readyState.fallbackSectionTimes, readyState.zone, settings.hideNonThisWeek,
                                            settings.maxDailySections, settings.courseItemHeightDp,
                                        ) {
                                            val previews = if (settings.hideNonThisWeek) emptyList() else {
                                                TimetableLayoutEngine.previewCourses(
                                                    readyState.courses, week,
                                                    weekDates.map { it.dayOfWeek.value },
                                                )
                                            }
                                            layoutWeekOccurrences(
                                                weekDates, readyState.occurrences, previews, readyState.calendar,
                                                readyState.fallbackSectionTimes, readyState.zone,
                                                settings.maxDailySections, settings.courseItemHeightDp.toFloat(),
                                            )
                                        }
                                    } else null
                                    val allowMakeup = adjustmentScope != null && onApplyOccurrenceAdjustment != null
                                    fun teachingWeek(date: LocalDate): Int? = semesterStartDate?.let {
                                        Math.floorDiv(ChronoUnit.DAYS.between(it, date), 7L).toInt() + 1
                                    }
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        // 3.1 星期栏头部 (跟随页面滑动)
                                        WeekHeader(
                                            isCurrentWeek = week == realCurrentWeek,
                                            displayedWeek = week,
                                            semesterStartDate = semesterStartDate,
                                            textColor = timetableTextColor,
                                            weekDates = weekDates,
                                            todayDate = todayDate,
                                        )

                                        // 3.2 垂直滚动区域 (时间轴 + 课程网格)
                                        val scrollState = rememberScrollState()
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .verticalScroll(scrollState)
                                        ) {
                                            // 左侧时间轴 (固定宽度)
                                            TimeColumnIndicator(textColor = timetableTextColor, weekLayout = weekLayout)

                                            // 右侧课程网格
                                            if (uiState is TimetableUiState.Success) {
                                                TimetableGrid(
                                                    courses = uiState.courses,
                                                    currentWeek = week,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        // 仅导出 resource-id 供 UiAutomator 等待，不写入无障碍文案。
                                                        .semantics { testTagsAsResourceId = true }
                                                        .testTag(TimetableBenchmarkContract.READY_TEST_TAG),
                                                    onCourseClick = { course ->
                                                        selectedOccurrence = null
                                                        selectedCourse = uiState.courses.firstOrNull { it.id == course.id } ?: course
                                                    },
                                                    weekDates = weekDates,
                                                    weekLayout = weekLayout,
                                                    onOccurrenceClick = selectOccurrence,
                                                    onEmptySlotClick = if (allowMakeup || onQuickAdd != null) { date, section ->
                                                        val dateWeek = teachingWeek(date)
                                                        if (allowMakeup && uiState.calendar.isTeachingDayException(date)) {
                                                            makeupSlot = TimetableQuickAdd(date, dateWeek ?: 0, section)
                                                        } else if (!uiState.calendar.isTeachingDayException(date) &&
                                                            dateWeek != null && dateWeek in 1..uiState.totalWeeks
                                                        ) {
                                                            onQuickAdd?.invoke(TimetableQuickAdd(date, dateWeek, section))
                                                        }
                                                    } else null,
                                                    emptySlotLabel = { date, section ->
                                                        val dateLabel = "${date.monthValue}月${date.dayOfMonth}日第${section}节"
                                                        val dateWeek = teachingWeek(date)
                                                        when {
                                                            uiState.calendar.isTeachingDayException(date) ->
                                                                if (allowMakeup) "${dateLabel}安排单次补课" else null
                                                            onQuickAdd != null && dateWeek != null && dateWeek in 1..uiState.totalWeeks ->
                                                                "${dateLabel}添加课程"
                                                            else -> null
                                                        }
                                                    },
                                                )
                                            } else {
                                                // 空状态、加载或明确根错误态
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .padding(top = 100.dp),
                                                    contentAlignment = androidx.compose.ui.Alignment.Center
                                                ) {
                                                    Text(
                                                        if (uiState is TimetableUiState.Error) "课表加载失败，请稍后重试" else "加载中...",
                                                        style = MaterialTheme.typography.bodyLarge,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (wide && readyState != null) TodayTimetable(
                        state = readyState, expanded = true, onToggle = null,
                        onOccurrenceClick = selectOccurrence, modifier = Modifier.weight(0.48f),
                    )
                }
            }
        }
    }

    // 课程详情弹窗
    val currentSelectedCourse = selectedCourse
    val runningOccurrence = selectedOccurrence?.takeIf { occurrence ->
        val now = readyState?.now ?: return@takeIf false
        occurrence.startAt?.let { it <= now } == true && occurrence.endAt?.isAfter(now) == true
    }
    if (currentSelectedCourse != null) {
        CourseDetailSheet(
            course = currentSelectedCourse,
            occurrence = selectedOccurrence,
            zone = readyState?.zone ?: java.time.ZoneId.systemDefault(),
            onSaveShortName = onSaveShortName?.let { save -> { name -> save(currentSelectedCourse, name) } },
            onFollowCourse = if (runningOccurrence != null && onFollowCourse != null) {
                { onFollowCourse(runningOccurrence); selectedCourse = null }
            } else null,
            onOpenOccurrenceAdjustments = if (adjustmentScope != null && onApplyOccurrenceAdjustment != null) {
                {
                    adjustmentTarget = currentSelectedCourse to selectedOccurrence
                    selectedCourse = null
                }
            } else null,
            onDismissRequest = { selectedCourse = null },
            onEditClick = {
                // 使用 currentSelectedCourse 作为稳定快照，避免回调触发时 state 已被清空导致空指针。
                onCourseClick(currentSelectedCourse.id)
                selectedCourse = null
            },
            onRescheduleClick = {
                // 使用 currentSelectedCourse 作为稳定快照，避免回调触发时 state 已被清空导致空指针。
                rescheduleCourseId = currentSelectedCourse.id
                selectedCourse = null
            },
            onUndoRescheduleClick = {
                // 使用 currentSelectedCourse 作为稳定快照，避免回调触发时 state 已被清空导致空指针。
                onUndoReschedule(currentSelectedCourse)
                selectedCourse = null
            },
            onDeleteClick = {
                // 使用 currentSelectedCourse 作为稳定快照，避免回调触发时 state 已被清空导致空指针。
                val currentCourse = currentSelectedCourse
                targetCourseForDelete = currentCourse
                
                // 查找同名且同地点的所有课程时段 (简单判断是否为同一门课)
                val sameCourses = (uiState as? TimetableUiState.Success)?.courses?.filter {
                    it.name == currentCourse.name && it.teacher == currentCourse.teacher
                } ?: listOf(currentCourse)
                
                coursesToDelete = sameCourses
                selectedCourse = null // 关闭详情弹窗
            }
        )
    }

    val target = adjustmentTarget
    if (target != null && adjustmentScope != null && readyState != null && onApplyOccurrenceAdjustment != null) {
        CourseAdjustmentDialog(
            course = target.first,
            initial = target.second,
            occurrences = readyState.occurrences.filter { it.id.courseId == target.first.id },
            policy = readyState.calendar,
            today = todayDate,
            zone = readyState.zone,
            onDismiss = { adjustmentTarget = null },
            onSubmit = { request, onResult -> onApplyOccurrenceAdjustment(adjustmentScope, request, onResult) },
        )
    }
    val slot = makeupSlot
    if (slot != null && adjustmentScope != null && readyState != null && onApplyOccurrenceAdjustment != null) {
        QuickMakeupDialog(
            date = slot.date,
            section = slot.section,
            sectionTime = readyState.calendar.sectionTimesOn(slot.date, readyState.fallbackSectionTimes)
                .getOrNull(slot.section - 1),
            courses = readyState.courses,
            onDismiss = { makeupSlot = null },
            onSubmit = { request, onResult -> onApplyOccurrenceAdjustment(adjustmentScope, request, onResult) },
        )
    }
    if (showAdjustmentRecords && adjustmentScope != null && readyState != null && onUndoOccurrenceAdjustment != null) {
        CourseAdjustmentRecordsDialog(
            records = readyState.calendar.occurrenceOverrides,
            courses = readyState.courses,
            onDismiss = { showAdjustmentRecords = false },
            onUndo = { record, onResult -> onUndoOccurrenceAdjustment(adjustmentScope, record, onResult) },
        )
    }
    
    // 智能删除确认弹窗
    val currentCoursesToDelete = coursesToDelete
    val currentTargetCourseForDelete = targetCourseForDelete
    if (currentCoursesToDelete != null && currentTargetCourseForDelete != null) {
        DeleteConfirmationDialog(
            coursesToDelete = currentCoursesToDelete,
            targetCourse = currentTargetCourseForDelete,
            onConfirmDelete = { courses ->
                onConfirmDelete(courses)
                coursesToDelete = null
                targetCourseForDelete = null
            },
            onDismiss = {
                coursesToDelete = null
                targetCourseForDelete = null
            }
        )
    }
    
    // 调课弹窗
    val currentRescheduleCourseId = rescheduleCourseId
    if (currentRescheduleCourseId != null) {
        CourseRescheduleSheet(
            courseId = currentRescheduleCourseId,
            initialWeek = displayedWeek,
            onDismissRequest = { rescheduleCourseId = null }
        )
    }
}
