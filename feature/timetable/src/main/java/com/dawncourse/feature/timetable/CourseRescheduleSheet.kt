package com.dawncourse.feature.timetable

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.components.DawnSheetHeader
import com.dawncourse.core.ui.components.DawnWeekMatrixSelector
import com.dawncourse.core.ui.theme.*

/**
 * 调课底部弹窗
 *
 * 引导用户完成调课流程的向导式界面。
 *
 * 流程：
 * 1. [WeekSelectionStep]: 选择需要调整的周次（例如：第 8 周老师请假）。
 * 2. [TimeLocationStep]: 设置新的上课时间、地点，并可调整目标周次（例如：补课到第 9 周）。
 * 3. [ConfirmSummary]: 预览调整结果并确认。
 *
 * @param courseId 待调整的课程 ID
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CourseRescheduleSheet(
    course: Course,
    scope: CourseAdjustmentScope,
    initialWeek: Int = 1,
    onDismissRequest: () -> Unit,
    viewModel: CourseRescheduleViewModel = hiltViewModel()
) {
    val courseId = course.id
    LaunchedEffect(course, scope, viewModel) {
        viewModel.loadCourse(course, scope)
    }

    val uiState by viewModel.uiState.collectAsState()
    var currentStep by remember(courseId, scope, viewModel) { mutableStateOf(RescheduleStep.SELECT_WEEKS) }
    var sessionOpen by remember(courseId, scope, viewModel) { mutableStateOf(true) }
    // 同一页重开时 VM 可能仍有上次选择，等 loadCourse 清空选周后才开放本次操作。
    var waitingForDraftReset by remember(courseId, scope, viewModel) {
        mutableStateOf(viewModel.uiState.value.let { it.originalCourse?.id == courseId && it.selectedWeeks.isNotEmpty() })
    }
    LaunchedEffect(courseId, viewModel, uiState.originalCourse?.id, uiState.selectedWeeks) {
        if (uiState.originalCourse?.id == courseId && uiState.selectedWeeks.isEmpty()) waitingForDraftReset = false
    }
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val reducedMotion = LocalReducedMotion.current
    DisposableEffect(courseId, scope, viewModel) {
        onDispose { sessionOpen = false }
    }

    // 退场内容可能仍收到已排队的操作，点击时重新读取当前步骤及 VM 会话。
    fun activeState(step: RescheduleStep): RescheduleUiState? =
        viewModel.uiState.value.takeIf {
            sessionOpen && !waitingForDraftReset && currentStep == step && it.belongsToCourse(courseId)
        }

    val close: () -> Unit = {
        if (sessionOpen) {
            sessionOpen = false
            latestDismiss()
        }
    }
    val requestClose = { if (!viewModel.uiState.value.saving) close() }
    val back: () -> Unit = {
        if (sessionOpen && !viewModel.uiState.value.saving) {
            when (currentStep) {
                RescheduleStep.SELECT_WEEKS -> close()
                RescheduleStep.SET_TIME_LOCATION -> currentStep = RescheduleStep.SELECT_WEEKS
                RescheduleStep.CONFIRM -> currentStep = RescheduleStep.SET_TIME_LOCATION
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = requestClose,
        shape = RoundedCornerShape(
            topStart = DawnDesignTokens.RadiusSheet, topEnd = DawnDesignTokens.RadiusSheet,
        ),
        sheetMaxWidth = 600.dp,
        containerColor = rememberDawnSurfacePalette().pageBackground,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !viewModel.uiState.value.saving },
        ),
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        // 返回交给向导推进栈，第一步才关闭整张面板。
        BackHandler(onBack = back)

        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) {
            // 键盘或短屏压缩视口时让出步骤说明的空间，正文仍可滚动到输入框。
            val compact = maxHeight < 300.dp
            val errorMaxHeight = minOf(112.dp, maxHeight / 4)
            val focus = LocalFocusManager.current
            val spacing = if (compact) 4.dp else 12.dp
            val scoped = sessionOpen && !waitingForDraftReset && uiState.belongsToCourse(courseId)
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val canGoBack = currentStep != RescheduleStep.SELECT_WEEKS
                        AnimatedVisibility(
                            visible = canGoBack,
                            enter = if (reducedMotion) fadeIn(tween(150)) else fadeIn() +
                                expandHorizontally(tween(240, easing = DawnMotionTokens.EaseDrawer), expandFrom = Alignment.Start),
                            exit = if (reducedMotion) fadeOut(tween(150)) else fadeOut(tween(130)) +
                                shrinkHorizontally(tween(180, easing = DawnMotionTokens.EaseDrawer), shrinkTowards = Alignment.Start),
                        ) {
                            IconButton(
                                onClick = {
                                    if (currentStep != RescheduleStep.SELECT_WEEKS) {
                                        focus.clearFocus()
                                        back()
                                    }
                                },
                                enabled = canGoBack,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.timetable_back))
                            }
                        }
                        DawnSheetHeader(
                            title = stringResource(currentStep.titleResource()),
                            onClose = requestClose,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (!compact) RescheduleStepper(currentStep, reducedMotion)

                    AnimatedContent(
                        targetState = currentStep,
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                        transitionSpec = {
                            DawnMotionTokens.horizontalStepTransform(
                                forward = targetState.ordinal > initialState.ordinal,
                                reducedMotion = reducedMotion,
                            ).using(null)
                        },
                        label = "rescheduleStep",
                    ) { step ->
                        val visible = step == currentStep
                        val active = visible && scoped
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() })
                                .verticalScroll(rememberScrollState(), enabled = visible),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (scoped) when (step) {
                                RescheduleStep.SELECT_WEEKS -> WeekSelectionStep(
                                    uiState = uiState,
                                    initialWeek = initialWeek,
                                    active = active,
                                    onToggleWeek = { week ->
                                        if (activeState(step)?.availableWeeks?.contains(week) == true) viewModel.toggleWeekSelection(week)
                                    },
                                    onToggleSelectAll = {
                                        if (activeState(step)?.availableWeeks?.isNotEmpty() == true) viewModel.toggleSelectAllWeeks()
                                    },
                                    onToggleSelectOdd = {
                                        if (activeState(step)?.availableWeeks?.any { it % 2 != 0 } == true) viewModel.toggleSelectOddWeeks()
                                    },
                                    onToggleSelectEven = {
                                        if (activeState(step)?.availableWeeks?.any { it % 2 == 0 } == true) viewModel.toggleSelectEvenWeeks()
                                    },
                                )
                                RescheduleStep.SET_TIME_LOCATION -> TimeLocationStep(
                                    uiState = uiState,
                                    active = active,
                                    onTargetWeeksChange = { if (activeState(step) != null) viewModel.updateTargetWeeks(it) },
                                    onTimeChange = { day, start -> if (activeState(step) != null) viewModel.updateNewTime(day, start) },
                                    onLocationChange = { if (activeState(step) != null) viewModel.updateNewLocation(it) },
                                    onNoteChange = { if (activeState(step) != null) viewModel.updateNote(it) },
                                )
                                RescheduleStep.CONFIRM -> ConfirmSummary(uiState)
                            }
                        }
                    }
                }

                // 先为按钮预留高度，长错误独立滚动，整个底栏优先于向导正文测量。
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    val step = currentStep
                    val scopeError = if (uiState.scopeInvalidated && uiState.originalCourse?.id == courseId) {
                        stringResource(R.string.course_v2_reschedule_scope_changed)
                    } else null
                    val conflictError = if (uiState.conflictsChanged) stringResource(R.string.course_v2_conflicts_changed) else null
                    (scopeError ?: conflictError ?: uiState.operationError)?.let { message ->
                        key(message) {
                            Box(
                                Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = errorMaxHeight)
                                    .verticalScroll(rememberScrollState()),
                            ) { RescheduleNotice(message, warning = true) }
                        }
                    }
                    when (step) {
                        RescheduleStep.SELECT_WEEKS -> RescheduleNextButton(scoped && uiState.selectedWeeks.isNotEmpty()) {
                            if (activeState(step)?.selectedWeeks?.isNotEmpty() == true) {
                                viewModel.initTargetWeeks()
                                currentStep = RescheduleStep.SET_TIME_LOCATION
                            }
                        }
                        RescheduleStep.SET_TIME_LOCATION -> RescheduleNextButton(scoped && uiState.hasMatchingWeeks()) {
                            if (activeState(step)?.hasMatchingWeeks() == true) {
                                focus.clearFocus()
                                currentStep = RescheduleStep.CONFIRM
                            }
                        }
                        RescheduleStep.CONFIRM -> RescheduleConfirmActions(
                            uiState = uiState,
                            enabled = scoped && uiState.hasMatchingWeeks() && canConfirmReschedule(uiState),
                            onConfirm = {
                                val current = activeState(step)
                                if (current != null && current.hasMatchingWeeks() && canConfirmReschedule(current)) {
                                    viewModel.confirmReschedule(uiState.conflictInfo.conflictCourses.toSet(), close)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 当前面板只操作这一门课及 VM 捕获的有效学期。 */
private fun RescheduleUiState.belongsToCourse(courseId: Long): Boolean {
    val course = originalCourse ?: return false
    return course.id == courseId && course.semesterId == capturedSemesterId &&
        capturedProfileId != null && !scopeInvalidated
}

/** 目标周次与来源一一对应，选周未完成时不得进入确认或提交。 */
private fun RescheduleUiState.hasMatchingWeeks(): Boolean =
    selectedWeeks.isNotEmpty() && targetWeeks.size == selectedWeeks.size

/** 三步的顺序同时定义导航方向。 */
enum class RescheduleStep {
    SELECT_WEEKS,
    SET_TIME_LOCATION,
    CONFIRM,
}

/** 步骤标题供标题栏和读屏使用。 */
private fun RescheduleStep.titleResource(): Int = when (this) {
    RescheduleStep.SELECT_WEEKS -> R.string.course_v2_choose_source
    RescheduleStep.SET_TIME_LOCATION -> R.string.course_v2_choose_schedule
    RescheduleStep.CONFIRM -> R.string.course_v2_confirm_reschedule
}

/** 顶部步骤状态点和从左向右填充的连接线。 */
@Composable
private fun RescheduleStepper(currentStep: RescheduleStep, reducedMotion: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val labels = listOf(R.string.course_v2_weeks, R.string.course_v2_new_time, CoreUiR.string.dawn_confirm)
    Row(verticalAlignment = Alignment.Top) {
        RescheduleStep.entries.forEachIndexed { index, step ->
            if (index > 0) {
                val progress by animateFloatAsState(
                    targetValue = if (step.ordinal <= currentStep.ordinal) 1f else 0f,
                    animationSpec = if (reducedMotion) snap() else tween(260, easing = DawnMotionTokens.EaseDrawer),
                    label = "stepConnector",
                )
                Box(Modifier.padding(top = 13.dp).width(24.dp).height(2.dp).background(scheme.outlineVariant, CircleShape)) {
                    Box(Modifier.fillMaxWidth(progress).height(2.dp).background(scheme.primary, CircleShape))
                }
            }

            val reached = step.ordinal <= currentStep.ordinal
            val container by animateColorAsState(
                if (reached) scheme.primary else scheme.surfaceContainerHigh,
                animationSpec = if (reducedMotion) snap() else tween(200), label = "stepBackground",
            )
            val foreground by animateColorAsState(
                if (reached) scheme.onPrimary else scheme.onSurfaceVariant,
                animationSpec = if (reducedMotion) snap() else tween(200), label = "stepForeground",
            )
            val status = if (step == currentStep) stringResource(R.string.timetable_current) else null
            Column(
                Modifier.weight(1f).semantics { if (status != null) stateDescription = status },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.size(28.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
                    Text(
                        (index + 1).toString(), style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                        color = foreground,
                    )
                }
                Text(
                    stringResource(labels[index]),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (step == currentStep) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 保留原周次筛选的再次点击取消行为，共享矩阵只承载单周切换。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekSelectionStep(
    uiState: RescheduleUiState,
    initialWeek: Int,
    active: Boolean,
    onToggleWeek: (Int) -> Unit,
    onToggleSelectAll: () -> Unit,
    onToggleSelectOdd: () -> Unit,
    onToggleSelectEven: () -> Unit,
) {
    val available = uiState.availableWeeks
    val selected = uiState.selectedWeeks
    val odd = available.filter { it % 2 != 0 }.toSet()
    val even = available - odd
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = available.isNotEmpty() && selected.containsAll(available),
            enabled = active && available.isNotEmpty(), onClick = onToggleSelectAll,
            label = { Text(stringResource(R.string.course_v2_all)) },
        )
        FilterChip(
            selected = odd.isNotEmpty() && selected == odd, enabled = active && odd.isNotEmpty(),
            onClick = onToggleSelectOdd, label = { Text(stringResource(R.string.course_v2_odd)) },
        )
        FilterChip(
            selected = even.isNotEmpty() && selected == even, enabled = active && even.isNotEmpty(),
            onClick = onToggleSelectEven, label = { Text(stringResource(R.string.course_v2_even)) },
        )
    }
    if (initialWeek in available) {
        RescheduleNotice(stringResource(R.string.course_v2_entry_week, initialWeek), warning = false)
    }
    DawnWeekMatrixSelector(
        totalWeeks = uiState.semesterWeekCount.coerceAtLeast(1),
        selectedWeeks = selected,
        selectableWeeks = if (active) available else emptySet(),
        highlightedWeeks = setOf(initialWeek),
        showQuickFilters = false,
        onSelectionChange = { next ->
            if (active) ((next - selected) + (selected - next)).singleOrNull()?.let(onToggleWeek)
        },
    )
}

/** 设置目标周次、网格时间及课程附加字段，继续使用 ViewModel 草稿。 */
@Composable
private fun TimeLocationStep(
    uiState: RescheduleUiState,
    active: Boolean,
    onTargetWeeksChange: (Set<Int>) -> Unit,
    onTimeChange: (Int, Int) -> Unit,
    onLocationChange: (String) -> Unit,
    onNoteChange: (String) -> Unit,
) {
    var showWeeks by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    if (active && showWeeks) {
        TargetWeekPickerDialog(
            requiredCount = uiState.selectedWeeks.size,
            initialSelection = uiState.targetWeeks,
            semesterWeekCount = uiState.semesterWeekCount,
            onDismiss = { showWeeks = false },
            onConfirm = {
                onTargetWeeksChange(it)
                showWeeks = false
            },
        )
    }
    if (active && showTime) {
        TimeSelectionDialog(uiState, onTimeChange, onDismiss = { showTime = false })
    }

    RescheduleInfoCard(uiState.selectedWeeks, uiState.targetWeeks, active) { showWeeks = true }
    TimeSelectionEntryCard(uiState, active) { showTime = true }
    DawnSectionCard(title = stringResource(R.string.course_v2_location_note)) {
        val shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
        OutlinedTextField(
            value = uiState.newLocation, onValueChange = onLocationChange, enabled = active,
            label = { Text(stringResource(R.string.course_v2_location)) },
            leadingIcon = { Icon(Icons.Rounded.LocationOn, null) },
            modifier = Modifier.fillMaxWidth(), shape = shape, singleLine = true,
        )
        OutlinedTextField(
            value = uiState.note, onValueChange = onNoteChange, enabled = active,
            label = { Text(stringResource(R.string.course_v2_optional_note)) },
            leadingIcon = { Icon(Icons.Rounded.DateRange, null) },
            modifier = Modifier.fillMaxWidth(), shape = shape, maxLines = 3,
        )
    }
}

/** 原周次为只读参考，目标周次整行可打开编辑。 */
@Composable
private fun RescheduleInfoCard(source: Set<Int>, target: Set<Int>, active: Boolean, onEdit: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    DawnSectionCard {
        Column {
            Text(stringResource(R.string.course_v2_source_weeks), style = MaterialTheme.typography.labelMedium)
            Text(weekSummary(source), style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = scheme.onSurfaceVariant)
        }
        HorizontalDivider(color = rememberDawnSurfacePalette().divider)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(interaction, active)
                .clip(RoundedCornerShape(DawnDesignTokens.RadiusMedium))
                .clickable(
                    interactionSource = interaction, indication = ripple(), enabled = active, role = Role.Button,
                    onClickLabel = stringResource(R.string.course_v2_change_weeks), onClick = onEdit,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_target_weeks), style = MaterialTheme.typography.labelMedium)
                val summary = if (target.isEmpty()) stringResource(R.string.course_v2_change_weeks) else weekSummary(target)
                // 完整周次留在可换行容器内，超长周次不会被单行胶囊截断。
                Surface(shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall), color = scheme.primaryContainer) {
                    Text(
                        summary, style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        color = scheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Icon(Icons.Rounded.Edit, null, tint = scheme.primary, modifier = Modifier.size(20.dp))
        }
    }
}

/** 选时入口保持课程时段及实时冲突提示。 */
@Composable
private fun TimeSelectionEntryCard(uiState: RescheduleUiState, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val conflict = uiState.conflictInfo.hasConflict
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val container by animateColorAsState(
        if (conflict) scheme.errorContainer.copy(alpha = 0.45f).compositeOver(surfaces.cardBackground)
        else surfaces.cardBackground,
        animationSpec = if (reducedMotion) snap() else tween(180), label = "timeCard",
    )
    val border by animateColorAsState(
        if (conflict) scheme.error.copy(alpha = 0.35f) else surfaces.cardBorder,
        animationSpec = if (reducedMotion) snap() else tween(180), label = "timeCardBorder",
    )
    Surface(
        onClick = onClick, enabled = active, interactionSource = interaction,
        modifier = Modifier.fillMaxWidth().pressScale(interaction, active),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = container, border = dawnCardBorder(border),
    ) {
        Row(
            Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(if (conflict) Icons.Rounded.Warning else Icons.Rounded.Schedule, null,
                tint = if (conflict) scheme.error else scheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_new_time), style = MaterialTheme.typography.labelMedium)
                Text(periodSummary(uiState.newDay, uiState.newStartNode, uiState.originalCourse?.duration ?: 0),
                    style = MaterialTheme.typography.titleMedium.tabularNumbers())
                AnimatedRescheduleWarning(uiState.conflictInfo.message.takeIf { conflict }, inCard = true)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, modifier = Modifier.size(18.dp))
        }
    }
}

/** 对照原安排与新安排，保留冲突详情及全部备注。 */
@Composable
private fun ConfirmSummary(uiState: RescheduleUiState) {
    val scheme = MaterialTheme.colorScheme
    val conflict = uiState.conflictInfo.hasConflict
    val original = uiState.originalCourse
    DawnSectionCard(title = stringResource(R.string.course_v2_compare), icon = Icons.Rounded.DateRange) {
        AnimatedRescheduleWarning(uiState.conflictInfo.message.takeIf { conflict })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_source_weeks), style = MaterialTheme.typography.labelMedium)
                Text(weekSummary(uiState.selectedWeeks), style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_target_weeks), style = MaterialTheme.typography.labelMedium)
                Text(weekSummary(uiState.targetWeeks), style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            }
        }
        HorizontalDivider(color = rememberDawnSurfacePalette().divider)
        val newTime = periodSummary(uiState.newDay, uiState.newStartNode, original?.duration ?: 0)
        val time = if (original != null) {
            stringResource(R.string.course_v2_change_value, periodSummary(original.dayOfWeek, original.startSection, original.duration), newTime)
        } else newTime
        RescheduleSummaryItem(Icons.Rounded.Schedule, R.string.course_v2_new_time, time)
        val newLocation = uiState.newLocation.ifEmpty { stringResource(R.string.course_v2_no_location) }
        val oldLocation = original?.location.orEmpty().ifEmpty { stringResource(R.string.course_v2_no_location) }
        RescheduleSummaryItem(
            Icons.Rounded.LocationOn, R.string.course_v2_new_location,
            if (newLocation == oldLocation) newLocation else stringResource(R.string.course_v2_change_value, oldLocation, newLocation),
        )
        if (uiState.note.isNotEmpty()) RescheduleSummaryItem(Icons.Rounded.DateRange, R.string.course_v2_note, uiState.note)
    }
}

/** 确认按钮在同一底栏显示冲突校验和可提交状态。 */
@Composable
private fun RescheduleConfirmActions(
    uiState: RescheduleUiState,
    enabled: Boolean,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val conflict = uiState.conflictInfo.hasConflict
    val checkingConflicts = !uiState.conflictDataReady && uiState.operationError == null && !uiState.scopeInvalidated
    Button(
        onClick = onConfirm,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = if (conflict) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
        else ButtonDefaults.buttonColors(),
    ) {
        if (checkingConflicts) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            stringResource(when {
                checkingConflicts -> R.string.course_v2_checking_conflicts
                !uiState.conflictDataReady -> R.string.course_v2_conflict_check_stopped
                conflict -> R.string.course_v2_confirm_conflict
                else -> R.string.course_v2_confirm_reschedule
            }),
        )
    }
}

/** 对照卡的时间、地点与备注行。 */
@Composable
private fun RescheduleSummaryItem(icon: ImageVector, label: Int, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
        }
    }
}

/** 时间子弹窗沿用共享节次网格，固定操作区外只有一个有界滚动视口。 */
@Composable
private fun TimeSelectionDialog(uiState: RescheduleUiState, onTimeChange: (Int, Int) -> Unit, onDismiss: () -> Unit) {
    DawnActionDialog(
        title = stringResource(R.string.course_v2_choose_time),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        scrollContent = false,
        actions = { available ->
            Button(onClick = onDismiss, enabled = available) { Text(stringResource(R.string.course_v2_done)) }
        },
    ) {
        Column(
            // 固定连堂网格只处理点选，整个区域都可纵向滚动。
            Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AnimatedRescheduleWarning(uiState.conflictInfo.message.takeIf { uiState.conflictInfo.hasConflict })
            TimeGridSelector(
                selectedDay = uiState.newDay,
                startNode = uiState.newStartNode,
                duration = uiState.originalCourse?.duration ?: 2,
                // 节次数按设置中的显示上限，学期周数独立来自 ViewModel。
                maxDailySections = LocalAppSettings.current.maxDailySections,
                conflictSlots = uiState.conflictInfo.conflictSlots,
                onSelectionChange = { day, start, _ -> onTimeChange(day, start) },
                originalDay = uiState.originalCourse?.dayOfWeek ?: -1,
                originalStartNode = uiState.originalCourse?.startSection ?: -1,
            )
        }
    }
}

/** 目标周次先保留为局部草稿，数量符合后一次性更新。 */
@Composable
private fun TargetWeekPickerDialog(
    requiredCount: Int,
    initialSelection: Set<Int>,
    semesterWeekCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Set<Int>) -> Unit,
) {
    var selection by remember { mutableStateOf(initialSelection) }
    val diff = selection.size - requiredCount
    val valid = diff == 0
    val scheme = MaterialTheme.colorScheme
    DawnActionDialog(
        title = stringResource(R.string.course_v2_change_weeks),
        subtitle = stringResource(R.string.course_v2_target_help, requiredCount),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        footer = {
            DawnStatusPill(
                text = when {
                    diff < 0 -> stringResource(R.string.course_v2_weeks_short, -diff)
                    diff > 0 -> stringResource(R.string.course_v2_weeks_over, diff)
                    else -> stringResource(R.string.course_v2_weeks_valid)
                },
                containerColor = if (valid) scheme.primaryContainer else scheme.errorContainer,
                contentColor = if (valid) scheme.onPrimaryContainer else scheme.onErrorContainer,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        actions = { available ->
            TextButton(onClick = onDismiss, enabled = available) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
            Button(onClick = { if (selection.size == requiredCount) onConfirm(selection) }, enabled = available && valid) {
                Text(stringResource(CoreUiR.string.dawn_confirm))
            }
        },
    ) {
        DawnWeekMatrixSelector(
            totalWeeks = semesterWeekCount.coerceAtLeast(1),
            selectedWeeks = selection, showQuickFilters = false,
            onSelectionChange = { selection = it },
        )
    }
}

/** 条件警告用短淡入淡出，减弱动效时省略尺寸过渡。 */
@Composable
private fun AnimatedRescheduleWarning(message: String?, inCard: Boolean = false) {
    val reduced = LocalReducedMotion.current
    // 退场期间保留上一条消息，让动画使用原尺寸且不重复播报。
    var lastMessage by remember { mutableStateOf(message) }
    SideEffect { if (message != null) lastMessage = message }
    AnimatedVisibility(
        visible = message != null,
        modifier = if (message != null) Modifier else Modifier.semantics { hideFromAccessibility() },
        enter = if (reduced) fadeIn(tween(150)) else
            expandVertically(DawnMotionTokens.smoothSpring()) + fadeIn(tween(200, delayMillis = 40)),
        exit = if (reduced) fadeOut(tween(150)) else
            shrinkVertically(DawnMotionTokens.snappySpring()) + fadeOut(tween(120)),
    ) {
        (message ?: lastMessage)?.let {
            if (inCard) {
                Text(it, style = MaterialTheme.typography.bodySmall.tabularNumbers())
            } else {
                RescheduleNotice(it, warning = true)
            }
        }
    }
}

/** 语义提示在对照卡、选择步骤与网格弹窗中使用同一视觉。 */
@Composable
private fun RescheduleNotice(message: String, warning: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val base = rememberDawnSurfacePalette().cardBackground
    val color = if (warning) scheme.error else scheme.primary
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = if (warning) scheme.errorContainer.copy(alpha = 0.45f).compositeOver(base)
        else scheme.primaryContainer.copy(alpha = 0.35f).compositeOver(base),
        border = if (warning) dawnCardBorder(color.copy(alpha = 0.35f)) else null,
    ) {
        Row(
            Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (warning) Icons.Rounded.Warning else Icons.Rounded.TipsAndUpdates, null, tint = color, modifier = Modifier.size(20.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium.tabularNumbers(), modifier = Modifier.weight(1f))
        }
    }
}

/** 向导进入下一步的统一主操作。 */
@Composable
private fun RescheduleNextButton(enabled: Boolean, onNext: () -> Unit) {
    Button(onClick = onNext, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.course_v2_next))
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, modifier = Modifier.size(18.dp))
    }
}

/** 保留按周次升序展示。 */
@Composable
private fun weekSummary(weeks: Set<Int>): String =
    stringResource(R.string.course_v2_week_list, weeks.sorted().joinToString(", "))

/** 保留旧版连堂节次计算及星期顺序。 */
@Composable
private fun periodSummary(day: Int, start: Int, duration: Int): String {
    val weekday = stringArrayResource(R.array.timetable_weekdays).getOrNull(day - 1).orEmpty()
    return stringResource(R.string.course_v2_day_periods, weekday, start, start + duration - 1)
}
