package com.dawncourse.feature.timetable

import android.os.Trace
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
import androidx.compose.material3.Text
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DrawTimetableWallpaper
import com.dawncourse.core.ui.components.TimetableWallpaperFrame
import com.dawncourse.core.ui.components.rememberTimetableWallpaperFrame
import com.dawncourse.core.ui.components.WallpaperBackdropOrigin
import com.dawncourse.core.ui.components.rememberTimetableFrostedBackdrop
import com.dawncourse.core.ui.components.trackWallpaperBackdropRoot
import com.dawncourse.core.ui.feedback.DawnToastHandle
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.ExperimentalFoundationApi

import androidx.compose.runtime.saveable.rememberSaveable
import com.dawncourse.feature.timetable.notification.FollowedCourseTimeline
import com.dawncourse.feature.timetable.notification.canStartFollowing
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean

private val CurrentTimeFormat = DateTimeFormatter.ofPattern("HH:mm")

/** 单次补课使用实际日期和显示节次。 */
private data class TimetableMakeupSlot(val date: LocalDate, val section: Int)

/** 每次菜单选择都有独立请求，开始跳转后即使页面复挂也只消费一次。 */
private class TimetableWeekRequest(private var week: Int?) : Serializable {
    fun takeWeek(): Int? = week.also { week = null }
}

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
 * @param startupWallpaper 适用于当前启动视口的共享壁纸和前景色，缺省时由页面加载。
 */
@Composable
fun TimetableRoute(
    viewModel: TimetableViewModel,
    uiState: TimetableUiState,
    clock: StateFlow<Instant>,
    onSettingsClick: () -> Unit,
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onCourseClick: (Long) -> Unit,
    onNavigateToQidiSync: () -> Unit,
    onNavigateToZfSync: () -> Unit,
    onOpenSyncCenter: (() -> Unit)? = null,
    onOpenCollaboration: (() -> Unit)? = null,
    onShareClick: (() -> Unit)? = null,
    onReceiveClick: (() -> Unit)? = null,
    onDesktopReceiveAvailability: ((Boolean?) -> Unit)? = null,
    startupWallpaper: TimetableWallpaperFrame? = null,
) {
    val now = clock.collectAsStateWithLifecycle()
    val boundProvider by viewModel.boundProvider.collectAsStateWithLifecycle()
    TimetableFeedbackEffect(viewModel)
    
    TimetableScreen(
        uiState = uiState,
        now = now,
        startupWallpaper = startupWallpaper,
        onAddClick = onAddClick,
        onImportClick = onImportClick,
        onShareClick = onShareClick,
        onReceiveClick = onReceiveClick,
        onDesktopReceiveAvailability = onDesktopReceiveAvailability,
        onSyncClick = onOpenSyncCenter ?: {
            when (boundProvider) {
                SyncProviderType.QIDI -> onNavigateToQidiSync()
                SyncProviderType.ZF -> onNavigateToZfSync()
                SyncProviderType.WAKEUP -> viewModel.showNotice(TimetableNotice.SYNC_WAKEUP_UNAVAILABLE)
                // WebDAV 仅在设置页配置与操作
                SyncProviderType.WEBDAV -> viewModel.showNotice(TimetableNotice.SYNC_WEBDAV_SETTINGS)
                null -> viewModel.showNotice(TimetableNotice.SYNC_ACCOUNT_MISSING)
            }
        },
        onSettingsClick = onSettingsClick,
        onOpenCollaboration = onOpenCollaboration,
        onCourseClick = onCourseClick,
        onUndoReschedule = viewModel::undoReschedule,
        onConfirmDelete = { scope, courses -> viewModel.deleteCoursesWithUndo(courses, scope) },
        onFollowCourse = viewModel::followCourse,
        onApplyOccurrenceAdjustment = viewModel::applyCourseAdjustment,
        onUndoOccurrenceAdjustment = viewModel::undoCourseAdjustment,
    )
}

/** 收集一次性反馈，并跟随已撤销、过期或切换课表的批次关闭对应提示。 */
@Composable
private fun TimetableFeedbackEffect(viewModel: TimetableViewModel) {
    val feedback = LocalDawnFeedback.current ?: return
    val lifecycleOwner = LocalLifecycleOwner.current
    val resources = LocalResources.current
    LaunchedEffect(viewModel, feedback, lifecycleOwner, resources) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val handles = mutableMapOf<TimetableDeleteUndo.Batch, DawnToastHandle>()
            try {
                launch {
                    viewModel.pendingDeleteBatches.collect { pending ->
                        handles.keys.filterNot { it in pending }.forEach { handles.remove(it)?.dismiss() }
                    }
                }
                viewModel.feedbackEvents.collect { event ->
                    when (event) {
                        is TimetableFeedbackEvent.Notice -> {
                            val kind = when (event.notice) {
                                TimetableNotice.FOLLOWED, TimetableNotice.SYNC_COMPLETED,
                                TimetableNotice.UNDO_COMPLETED -> FeedbackKind.SUCCESS
                                TimetableNotice.OPERATION_FAILED, TimetableNotice.SYNC_FAILED,
                                TimetableNotice.UNDO_REJECTED, TimetableNotice.FOLLOW_FAILED -> FeedbackKind.ERROR
                                TimetableNotice.SCOPE_CHANGED, TimetableNotice.DELETE_TARGET_CHANGED,
                                TimetableNotice.SYNC_WAKEUP_UNAVAILABLE,
                                TimetableNotice.SYNC_ACCOUNT_MISSING -> FeedbackKind.WARNING
                                TimetableNotice.SYNC_WEBDAV_SETTINGS -> FeedbackKind.INFO
                            }
                            feedback.showToast(resources.getString(event.notice.messageRes), kind)
                        }
                        is TimetableFeedbackEvent.Deleted -> {
                            val batch = event.batch
                            if (batch !in viewModel.pendingDeleteBatches.value) return@collect
                            val count = batch.snapshot.courses.size
                            val handle = feedback.showToast(
                                message = resources.getQuantityString(R.plurals.timetable_feedback_deleted, count, count),
                                kind = FeedbackKind.SUCCESS,
                                actionLabel = resources.getString(R.string.course_v2_undo),
                                onAction = { viewModel.undoDelete(batch) },
                                actionKey = batch,
                            )
                            handles[batch] = handle
                            launch {
                                handle.awaitDismissed()
                                handles.remove(batch)
                                viewModel.discardDeleteUndo(batch)
                            }
                        }
                    }
                }
            } finally {
                handles.toList().forEach { (batch, handle) ->
                    handle.dismiss()
                    viewModel.discardDeleteUndo(batch)
                }
            }
        }
    }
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
 * @param onAddClick 添加课程回调
 * @param onImportClick 导入课程回调
 * @param onSettingsClick 设置回调
 * @param onCourseClick 课程点击回调
 * @param onUndoReschedule 撤销调课回调
 * @param onConfirmDelete 确认删除回调
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalComposeUiApi::class
)
@Composable
internal fun TimetableScreen(
    uiState: TimetableUiState,
    now: State<Instant>,
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onSyncClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onCourseClick: (Long) -> Unit,
    onOpenCollaboration: (() -> Unit)? = null,
    onUndoReschedule: (CourseAdjustmentScope, Course, (String?) -> Unit) -> Unit,
    onConfirmDelete: (CourseAdjustmentScope, List<Course>) -> Unit,
    onFollowCourse: ((CourseOccurrence) -> Unit)? = null,
    onApplyOccurrenceAdjustment: ((CourseAdjustmentScope, CourseAdjustmentRequest, (String?) -> Unit) -> Unit)? = null,
    onUndoOccurrenceAdjustment: ((CourseAdjustmentScope, CourseOccurrenceOverride, (String?) -> Unit) -> Unit)? = null,
    onShareClick: (() -> Unit)? = null,
    onReceiveClick: (() -> Unit)? = null,
    onDesktopReceiveAvailability: ((Boolean?) -> Unit)? = null,
    startupWallpaper: TimetableWallpaperFrame? = null,
) {
    val readyState = uiState as? TimetableUiState.Success
    val noActiveSemester = readyState != null && readyState.semester == null
    val adjustmentScope = readyState?.semester?.let { semester ->
        readyState.activeProfileUuid?.let { uuid -> CourseAdjustmentScope(semester.profileId, semester.id, uuid) }
    }
    // 选中的课程，用于显示详情弹窗
    var selectedCourse by remember(adjustmentScope) { mutableStateOf<Course?>(null) }
    var selectedOccurrence by remember(adjustmentScope) { mutableStateOf<CourseOccurrence?>(null) }
    var makeupSlot by remember(adjustmentScope) { mutableStateOf<TimetableMakeupSlot?>(null) }
    var showAdjustmentRecords by remember(adjustmentScope) { mutableStateOf(false) }
    var showToday by rememberSaveable { mutableStateOf(false) }
    var requestedWeek by rememberSaveable { mutableStateOf<TimetableWeekRequest?>(null) }
    // 待删除的课程列表（用于显示确认弹窗）
    var coursesToDelete by remember(adjustmentScope) { mutableStateOf<List<Course>?>(null) }
    // 待删除的目标课程（用于区分“仅删除本时段”）
    var targetCourseForDelete by remember(adjustmentScope) { mutableStateOf<Course?>(null) }
    val currentAdjustmentScope by rememberUpdatedState(adjustmentScope)
    var overlapSheetOwner by remember { mutableStateOf<Any?>(null) }
    var desktopReceiveReporterActive by remember { mutableStateOf(false) }

    fun reportDesktopReceiveAvailability() {
        if (!desktopReceiveReporterActive) return
        onDesktopReceiveAvailability?.invoke(
            selectedCourse == null && makeupSlot == null && !showAdjustmentRecords &&
                coursesToDelete == null && overlapSheetOwner == null,
        )
    }

    if (onDesktopReceiveAvailability != null) {
        val reportAvailability by rememberUpdatedState(onDesktopReceiveAvailability)
        DisposableEffect(Unit) {
            desktopReceiveReporterActive = true
            onDispose {
                desktopReceiveReporterActive = false
                reportAvailability(null)
            }
        }
        SideEffect { reportDesktopReceiveAvailability() }
    }
    
    // 标记是否已自动滚动到当前周 (使用 rememberSaveable 在配置变更/导航返回时保持状态，冷启动时重置)
    var hasScrolledToCurrentWeek by rememberSaveable { mutableStateOf(false) }
    
    val settings = LocalAppSettings.current
    val defaultTextColor = MaterialTheme.colorScheme.onSurface
    var regularTextColor by remember(settings.wallpaperUri, defaultTextColor) {
        mutableStateOf(defaultTextColor)
    }
    val timetableTextColor = if (startupWallpaper != null) {
        startupWallpaper.foreground ?: defaultTextColor
    } else regularTextColor
    val wallpaperForeground = timetableWallpaperForeground(timetableTextColor)

    val firstContentDraw = remember { AtomicBoolean(true) }
    val view = LocalView.current
    // 绘制回调按投影实例作废，内容相等的新投影也要能更新此引用。
    val currentReadyState by remember { mutableStateOf(readyState, referentialEqualityPolicy()) }
        .apply { value = readyState }
    var drawnWeek by remember { mutableStateOf<DrawnTimetableWeek?>(null) }
    var prefetchAdjacentWeeks by remember { mutableStateOf(false) }
    val hasDrawnWeek = drawnWeek != null
    LaunchedEffect(hasDrawnWeek) {
        if (hasDrawnWeek) {
            // 邻页组合从选中页绘制后的下一帧开始，保留常态翻周时的邻页预取。
            withFrameNanos { }
            prefetchAdjacentWeeks = true
        }
    }

    // Pager 保留日历周标签；学期周数由 Room 对应的 UiState 提供。
    val semesterStartDate = readyState?.semesterStartDate
    val zone = readyState?.zone
    val todayDate by remember(now, zone) {
        derivedStateOf(structuralEqualityPolicy()) {
            now.value.atZone(zone ?: java.time.ZoneId.systemDefault()).toLocalDate()
        }
    }
    val courses = readyState?.courses.orEmpty()
    val maxCourseWeek = remember(courses) { courses.maxOfOrNull { it.endWeek } ?: 0 }
    val totalWeeks = readyState?.totalWeeks ?: 20
    val occurrences = readyState?.occurrences.orEmpty()
    val fallbackWeek = readyState?.currentWeek ?: 1
    val weekPages = remember(semesterStartDate, todayDate, totalWeeks, maxCourseWeek, occurrences, zone, fallbackWeek) {
        timetableWeekPages(
            semesterStart = semesterStartDate,
            today = todayDate,
            sundayFirst = false,
            configuredWeeks = totalWeeks,
            maxCourseWeek = maxCourseWeek,
            occurrences = occurrences,
            zone = zone ?: java.time.ZoneId.systemDefault(),
            fallbackWeek = fallbackWeek,
        )
    }
    val firstDisplayedDate = weekPages.firstDisplayedDate
    val realCurrentWeek = weekPages.currentWeek

    val pagerState = rememberPagerState(
        initialPage = weekPages.currentPage,
        pageCount = { weekPages.pageCount },
    )
    
    val displayedWeek by remember(weekPages, pagerState) {
        derivedStateOf {
            weekPages.weekAt(pagerState.currentPage.coerceIn(0, weekPages.pageCount - 1))
        }
    }
    
    val backdropOrigin = remember { WallpaperBackdropOrigin() }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().trackWallpaperBackdropRoot(backdropOrigin)) {
        val wide = maxWidth >= 840.dp
        val semesterId = readyState?.semester?.id
        val profileUuid = readyState?.activeProfileUuid
        val touchSequence = remember(wide, semesterId, profileUuid, semesterStartDate, readyState != null) {
            TimetableTouchSequence()
        }
        val reducedMotion = LocalReducedMotion.current
        val slideDistance = with(LocalDensity.current) { 96.dp.toPx() }
        val pageMotion = if (!wide && readyState != null) {
            val scope = rememberCoroutineScope()
            val motion = remember(semesterId, profileUuid, semesterStartDate, slideDistance, reducedMotion) {
                TimetablePageMotion(scope, slideDistance, reducedMotion)
            }
            DisposableEffect(motion) { onDispose { motion.dispose() } }
            motion
        } else null
        val todayListVisible = !wide && readyState != null && !noActiveSemester && showToday
        val weekIsVisible by rememberUpdatedState(!todayListVisible)
        val currentWeekPages by rememberUpdatedState(weekPages)
        // Fully drawn 和资源标记共用实际绘制记录，避免将预组合、加载或退场页面算作就绪。
        ReportDrawnWhen {
            val selected = displayedWeek.takeIf { weekIsVisible && !pagerState.isScrollInProgress }
            TimetableBenchmarkContract.isContentReady(uiState, selected, drawnWeek)
        }
        val switchPage: (Boolean) -> Unit = { today ->
            if (today != showToday) {
                pageMotion?.switchFrom(showToday)
                showToday = today
            }
        }
        val selectWeek: (Int) -> Unit = { week ->
            if (weekPages.pageFor(week) != null) {
                hasScrolledToCurrentWeek = true
                requestedWeek = TimetableWeekRequest(week)
                switchPage(false)
            }
        }
        // 局部弹窗打开时停用课表手势和打开今日列表的无障碍动作。
        val canSwipeBetweenViews = !wide && readyState != null && !noActiveSemester && selectedCourse == null &&
            makeupSlot == null && !showAdjustmentRecords &&
            coursesToDelete == null
        val openToday: (() -> Unit)? = if (canSwipeBetweenViews && !todayListVisible) {
            { switchPage(true) }
        } else null
        BackHandler(enabled = todayListVisible) { switchPage(false) }

        // 此课表根填满导航视口，壁纸按同一像素约束准备，今日列表与背景共用本次组合的帧。
        val wallpaperFrame = startupWallpaper ?: rememberTimetableWallpaperFrame(
            settings = settings,
            viewport = IntSize(constraints.maxWidth, constraints.maxHeight),
        )
        if (startupWallpaper == null) {
            val foreground = wallpaperFrame.foreground
            LaunchedEffect(foreground, defaultTextColor) {
                regularTextColor = foreground ?: defaultTextColor
            }
        }
        DrawTimetableWallpaper(wallpaperFrame, Modifier.matchParentSize())
        val todayWallpaperForeground = wallpaperFrame.protectedForeground
        val frostedBackdrop = rememberTimetableFrostedBackdrop(wallpaperFrame, backdropOrigin)

        // 2. 内容层 (Scaffold)
        // 关键：Scaffold 背景设为透明，否则会挡住下面的壁纸
        Scaffold(
            modifier = if (wide) Modifier else Modifier.observeTimetableTouches(touchSequence),
            containerColor = Color.Transparent, // 透明背景
            topBar = {
                // 顶部栏 (透明背景)
                TimetableTopBar(
                    textColor = timetableTextColor,
                    displayedWeek = displayedWeek,
                    realCurrentWeek = realCurrentWeek,
                    isHolidayMode = weekPages.isHoliday(displayedWeek),
                    holidayWeek = weekPages.holidayMenuTarget(displayedWeek),
                    totalWeeks = weekPages.lastGridWeek,
                    firstGridWeek = weekPages.firstGridWeek,
                    onWeekSelected = selectWeek,
                    onSettingsClick = onSettingsClick,
                    onAddClick = onAddClick,
                    onImportClick = onImportClick,
                    onShareClick = onShareClick,
                    onReceiveClick = onReceiveClick,
                    onSyncClick = onSyncClick,
                    onOpenCollaboration = onOpenCollaboration,
                    onOpenTodayAccessibility = openToday,
                    onReturnToCurrentWeek = if (readyState != null && displayedWeek != realCurrentWeek) {
                        { selectWeek(realCurrentWeek) }
                    } else null,
                    onShowAdjustmentRecords = if (adjustmentScope != null && onUndoOccurrenceAdjustment != null) {
                        { showAdjustmentRecords = true }
                    } else null,
                )
            },
            contentColor = MaterialTheme.colorScheme.onBackground
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                val selectOccurrence: (CourseOccurrence) -> Unit = {
                    selectedOccurrence = it
                    selectedCourse = it.course
                }
                val weekActive = !todayListVisible
                if (weekActive) {
                    // Pager 成为目标页时才消费请求，退场绘制和分钟更新均不会重放。
                    val weekRequest = requestedWeek
                    LaunchedEffect(pagerState, weekRequest, semesterStartDate, weekPages) {
                        if (weekRequest != null) {
                            if (requestedWeek !== weekRequest) return@LaunchedEffect
                            try {
                                weekRequest.takeWeek()?.let(weekPages::pageFor)?.let { page ->
                                    pagerState.animateScrollToPage(page)
                                }
                            } finally {
                                // 取消旧动画时只清理同一次请求，同目标的新选择也保留。
                                if (requestedWeek === weekRequest) requestedWeek = null
                            }
                        } else if (!hasScrolledToCurrentWeek && semesterStartDate != null) {
                            val page = weekPages.currentPage
                            if (page != pagerState.currentPage) pagerState.scrollToPage(page)
                            hasScrolledToCurrentWeek = true
                        }
                    }
                }
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).then(if (wide) Modifier else Modifier.clipToBounds())) {
                        val outgoingToday = pageMotion?.outgoingToday
                        if (readyState != null && !noActiveSemester && (todayListVisible || outgoingToday == true)) {
                            TimetableMotionPage(today = true, active = todayListVisible, motion = pageMotion) {
                                TodayTimetable(
                                    state = readyState,
                                    clock = now,
                                    touchSequence = touchSequence,
                                    onReturnToWeek = { switchPage(false) },
                                    allowReturnSwipe = canSwipeBetweenViews && todayListVisible,
                                    onOccurrenceClick = selectOccurrence,
                                    modifier = Modifier.fillMaxSize(),
                                    pageMotion = pageMotion,
                                    pageActive = todayListVisible,
                                    frostedBackdrop = frostedBackdrop,
                                    wallpaperForeground = todayWallpaperForeground,
                                )
                            }
                        }
                        if (weekActive || outgoingToday == false) TimetableMotionPage(
                            today = false,
                            active = weekActive,
                            motion = pageMotion,
                        ) {
                            val pageFocus = if (weekActive) Modifier else Modifier.focusProperties { canFocus = false }
                            // 3. 可滚动的课表区域 (Pager)
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxSize().then(pageFocus),
                                userScrollEnabled = weekActive,
                                beyondViewportPageCount = if (prefetchAdjacentWeeks) 1 else 0,
                                key = weekPages::weekAt,
                            ) { page ->
                                val week = weekPages.weekAt(page)
                                // 翻周过程中，由 Pager 独占横向切换。
                                val isSettledPage = { pagerState.settledPage == page && !pagerState.isScrollInProgress }
                                val isSelectedWeek = {
                                    weekIsVisible && isSettledPage() && currentWeekPages.pageFor(week) == page &&
                                        (hasScrolledToCurrentWeek || semesterStartDate == null || page == currentWeekPages.currentPage)
                                }
                                val selectedWeek = week.takeIf { isSelectedWeek() }
                                val readyModifier = if (readyState == null) Modifier else {
                                    val ready = TimetableBenchmarkContract.isContentReady(readyState, selectedWeek, drawnWeek)
                                    // 绑定整页，空网格与真实假期页也能报告。在绘制结束后才更新 Compose 状态。
                                    Modifier.drawWithContent {
                                        val canRecord = size.width > 0 && size.height > 0 && selectedWeek != null &&
                                            isSelectedWeek() && currentReadyState === readyState
                                        if (canRecord && firstContentDraw.compareAndSet(true, false)) {
                                            Trace.beginSection("Dawn#FirstLiveTimetableDraw")
                                            try {
                                                drawContent()
                                            } finally {
                                                Trace.endSection()
                                            }
                                        } else {
                                            drawContent()
                                        }
                                        if (canRecord && !ready) view.post {
                                            // 等待消息出队时可能已翻周、切换课表或退回加载。
                                            if (view.isAttachedToWindow && isSelectedWeek() && currentReadyState === readyState) {
                                                drawnWeek = DrawnTimetableWeek(readyState, week)
                                            }
                                        }
                                    }.then(
                                        if (ready) Modifier.semantics { testTagsAsResourceId = true }
                                            .testTag(TimetableBenchmarkContract.READY_TEST_TAG)
                                        else Modifier,
                                    )
                                }

                                if (noActiveSemester) {
                                    Box(Modifier.fillMaxSize().then(readyModifier).padding(16.dp)) {
                                        DawnInlineBanner(
                                            kind = FeedbackKind.WARNING,
                                            title = stringResource(R.string.course_status_no_semester_title),
                                            detail = stringResource(R.string.course_status_no_semester_content),
                                            actionLabel = stringResource(R.string.timetable_settings),
                                            onAction = onSettingsClick,
                                            modifier = Modifier.align(Alignment.TopCenter),
                                        )
                                    }
                                } else if (weekPages.isHoliday(week)) {
                                    val daysUntilSemesterStart = if (week == 0) {
                                        semesterStartDate?.let { ChronoUnit.DAYS.between(todayDate, it).coerceAtLeast(0) }
                                    } else {
                                        null
                                    }
                                    HolidayView(
                                        modifier = Modifier.fillMaxSize().then(readyModifier).timetableEdgeSwipe(
                                            direction = TimetableSwipeDirection.Down,
                                            touchSequence = touchSequence,
                                            canSwipe = isSettledPage,
                                            motion = pageMotion,
                                            onSwipe = openToday,
                                        ),
                                        isBeforeSemesterStart = week == 0,
                                        daysUntilSemesterStart = daysUntilSemesterStart,
                                        wallpaperForeground = if (startupWallpaper != null) {
                                            startupWallpaper.foreground ?: Color.Unspecified
                                        } else wallpaperForeground,
                                    )
                                } else {
                                    val weekDates = remember(firstDisplayedDate, week, settings.showWeekend) {
                                        weekPages.gridDates(week, settings.showWeekend)
                                    }
                                    val showPreviews = !settings.hideNonThisWeek && weekPages.showsCoursePreviews(week)
                                    val weekLayout = if (readyState != null && weekDates != null) {
                                        remember(
                                            weekDates, readyState.occurrences, readyState.courses, readyState.calendar,
                                            readyState.fallbackSectionTimes, readyState.zone, showPreviews,
                                            settings.maxDailySections, settings.courseItemHeightDp,
                                        ) {
                                            Trace.beginSection("Dawn#StartupWeekLayout")
                                            try {
                                                val previews = if (!showPreviews) emptyList() else {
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
                                            } finally {
                                                Trace.endSection()
                                            }
                                        }
                                    } else null
                                    // 分钟信号由轴标记的组合和网格绘制阶段分别读取。
                                    val timeMarker = if (weekLayout != null && zone != null) {
                                        remember(weekLayout, zone) {
                                            derivedStateOf(structuralEqualityPolicy()) {
                                                val time = now.value
                                                val position = weekLayout.currentTimePosition(time, zone)
                                                    ?: return@derivedStateOf null
                                                WeekTimeMarker(position, CurrentTimeFormat.format(time.atZone(zone)))
                                            }
                                        }
                                    } else null
                                    val scrollState = rememberScrollState()
                                    Column(
                                        modifier = Modifier.fillMaxSize().then(readyModifier).timetableEdgeSwipe(
                                            direction = TimetableSwipeDirection.Down,
                                            touchSequence = touchSequence,
                                            canSwipe = isSettledPage,
                                            atEdge = { !scrollState.canScrollBackward },
                                            motion = pageMotion,
                                            onSwipe = openToday,
                                        ),
                                    ) {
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
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .then(pageFocus)
                                                .verticalScroll(scrollState, enabled = weekActive)
                                        ) {
                                            // 左侧时间轴 (固定宽度)
                                            Box {
                                                TimeColumnIndicator(textColor = timetableTextColor, weekLayout = weekLayout)
                                                if (timeMarker != null) {
                                                    CurrentTimeAxisMarker(
                                                        timeMarker,
                                                        Modifier.matchParentSize(),
                                                        wallpaperForeground,
                                                    )
                                                }
                                            }

                                            // 右侧课程网格
                                            if (uiState is TimetableUiState.Success) {
                                                val calendar = uiState.calendar
                                                // 补课必须能复用当前课表中的课程，并且只能从教学例外日空格打开。
                                                val canScheduleMakeup = adjustmentScope != null &&
                                                    onApplyOccurrenceAdjustment != null && uiState.courses.isNotEmpty()
                                                val makeupDates = remember(weekDates, calendar, canScheduleMakeup) {
                                                    if (canScheduleMakeup && weekDates != null) {
                                                        weekDates.filter(calendar::isTeachingDayException).toSet()
                                                    } else {
                                                        emptySet()
                                                    }
                                                }
                                                TimetableGrid(
                                                    courses = courses,
                                                    currentWeek = week,
                                                    wallpaperForeground = wallpaperForeground,
                                                    interactive = weekActive,
                                                    overlapPageActive = weekActive && isSettledPage(),
                                                    onOverlapSheetChange = if (onDesktopReceiveAvailability != null) {
                                                        { owner, open ->
                                                            // 退场页只能撤销自己的登记，不能解除当前抽屉的忙碌状态。
                                                            if (open || overlapSheetOwner === owner) {
                                                                overlapSheetOwner = owner.takeIf { open }
                                                                reportDesktopReceiveAvailability()
                                                            }
                                                        }
                                                    } else null,
                                                    modifier = Modifier.weight(1f),
                                                    onCourseClick = { course ->
                                                        selectedOccurrence = null
                                                        selectedCourse = courses.firstOrNull { it.id == course.id } ?: course
                                                    },
                                                    weekDates = weekDates,
                                                    weekLayout = weekLayout,
                                                    timeMarker = timeMarker,
                                                    onOccurrenceClick = selectOccurrence,
                                                    makeupDates = makeupDates,
                                                    onMakeupSlotClick = { date, section ->
                                                        makeupSlot = TimetableMakeupSlot(date, section)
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
                    if (wide && readyState != null && !noActiveSemester) TodayTimetable(
                        state = readyState,
                        clock = now,
                        touchSequence = touchSequence,
                        onOccurrenceClick = selectOccurrence, modifier = Modifier.weight(0.48f),
                        frostedBackdrop = frostedBackdrop,
                        wallpaperForeground = todayWallpaperForeground,
                    )
                }
                if (openToday != null && pageMotion != null && !reducedMotion) {
                    TimetableWeekPullHint(
                        motion = pageMotion,
                        hasWallpaper = !settings.wallpaperUri.isNullOrBlank(),
                        frostedBackdrop = frostedBackdrop,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }

    // 普通、今日与冲突课次共享同一个课程操作窗口。
    val currentSelectedCourse = selectedCourse
    val occurrence = selectedOccurrence
    val lunch = remember(occurrence, readyState?.calendar, readyState?.fallbackSectionTimes) {
        if (occurrence == null || readyState == null) null else {
            FollowedCourseTimeline.resolve(
                occurrence, readyState.calendar, java.time.ZoneId.systemDefault(), readyState.fallbackSectionTimes,
            ).lunch
        }
    }
    val followableOccurrence by remember(now, occurrence, lunch) {
        derivedStateOf(structuralEqualityPolicy()) {
            val instant = now.value
            occurrence?.takeIf { it.canStartFollowing(instant) && lunch?.contains(instant) != true }
        }
    }
    if (currentSelectedCourse != null) {
        val followTarget = followableOccurrence
        val adjustmentSemester = readyState?.semester
        val access = if (
            adjustmentScope != null && readyState != null && adjustmentSemester != null &&
            onApplyOccurrenceAdjustment != null && onUndoOccurrenceAdjustment != null
        ) {
            val occurrences = remember(readyState.occurrences, currentSelectedCourse.id) {
                readyState.occurrences.filter { it.id.courseId == currentSelectedCourse.id }
            }
            val entryWeek = remember(currentSelectedCourse, occurrence?.id) {
                occurrence?.teachingWeek?.takeIf { it > 0 } ?: displayedWeek
            }
            CourseAdjustmentAccess(
                scope = adjustmentScope,
                occurrences = occurrences,
                policy = readyState.calendar,
                today = todayDate,
                entryWeek = entryWeek,
                semester = adjustmentSemester,
                submit = { request, onResult ->
                    if (selectedCourse === currentSelectedCourse && adjustmentScope == currentAdjustmentScope) {
                        onApplyOccurrenceAdjustment(adjustmentScope, request, onResult)
                    }
                },
                undoOccurrence = { record, onResult ->
                    if (selectedCourse === currentSelectedCourse && adjustmentScope == currentAdjustmentScope) {
                        onUndoOccurrenceAdjustment(adjustmentScope, record, onResult)
                    }
                },
                undoWeeks = { onResult ->
                    if (selectedCourse === currentSelectedCourse && adjustmentScope == currentAdjustmentScope) {
                        onUndoReschedule(adjustmentScope, currentSelectedCourse, onResult)
                    }
                },
            )
        } else null
        key(currentSelectedCourse, occurrence?.id, access?.scope) {
            CourseActionSnapSheet(
                course = currentSelectedCourse,
                occurrence = occurrence,
                zone = readyState?.zone ?: java.time.ZoneId.systemDefault(),
                adjustment = access,
                onFollow = if (followTarget != null && onFollowCourse != null) {
                    { onFollowCourse(followTarget); selectedCourse = null }
                } else null,
                onDismiss = { if (selectedCourse === currentSelectedCourse) selectedCourse = null },
                onEdit = {
                    onCourseClick(currentSelectedCourse.id)
                    selectedCourse = null
                },
                onDelete = {
                    targetCourseForDelete = currentSelectedCourse
                    // 删除的单时段或同名同教师全时段范围仍由原有二次确认选择。
                    coursesToDelete = readyState?.courses?.filter {
                        it.name == currentSelectedCourse.name && it.teacher == currentSelectedCourse.teacher
                    } ?: listOf(currentSelectedCourse)
                    selectedCourse = null
                },
            )
        }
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
                if (adjustmentScope != null && adjustmentScope == currentAdjustmentScope) {
                    onConfirmDelete(adjustmentScope, courses)
                }
                coursesToDelete = null
                targetCourseForDelete = null
            },
            onDismiss = {
                coursesToDelete = null
                targetCourseForDelete = null
            }
        )
    }
    
}
