package com.dawncourse.feature.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnWeekMatrixSelector
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.*

/** 会话在调课范围切换时保留，重新打开课程窗口时重置。 */
@Stable
internal class CourseRescheduleSession {
    var ready by mutableStateOf(false)
    var step by mutableStateOf(RescheduleStep.SELECT_WEEKS)
    var undoing by mutableStateOf(false)
        private set
    var undoError by mutableStateOf<String?>(null)
        private set

    fun undo(onUndoReschedule: ((String?) -> Unit) -> Unit, finish: () -> Unit) {
        if (undoing) return
        undoing = true
        undoError = null
        onUndoReschedule { failure ->
            undoing = false
            if (failure == null) finish() else undoError = failure
        }
    }
}

/** 目标周次采取局部草稿，节次网格仍实时回填以更新冲突提示。 */
internal sealed interface ReschedulePicker {
    data object Time : ReschedulePicker

    @Stable
    class TargetWeeks(initial: Set<Int>) : ReschedulePicker {
        var selection by mutableStateOf(initial)
    }
}

/** 点击时校验当前课程及 VM scope，避免退场内容或旧学期继续操作。 */
internal fun CourseRescheduleSession.editableState(
    courseId: Long,
    viewModel: CourseRescheduleViewModel,
): RescheduleUiState? = viewModel.uiState.value.takeIf {
    ready && !undoing && !it.saving && it.belongsToCourse(courseId)
}

/** 固定顶栏显示简短步骤名，已完成的步骤可返回。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RescheduleBreadcrumb(
    step: RescheduleStep,
    enabled: Boolean,
    onStepClick: (RescheduleStep) -> Unit,
) {
    val palette = rememberDawnCourseSheetPalette()
    FlowRow(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        RescheduleStep.entries.forEachIndexed { index, item ->
            if (index > 0) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                    Modifier.size(12.dp), tint = palette.mutedText,
                )
            }
            val complete = item.ordinal < step.ordinal
            val title = stringResource(when (item) {
                RescheduleStep.SELECT_WEEKS -> R.string.course_snap_step_weeks
                RescheduleStep.SET_TIME_LOCATION -> R.string.course_v2_new_time
                RescheduleStep.CONFIRM -> CoreUiR.string.dawn_confirm
            })
            if (complete) {
                TextButton(
                    onClick = { onStepClick(item) },
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = palette.accent,
                        disabledContentColor = palette.mutedText,
                    ),
                ) { Text(title, style = MaterialTheme.typography.labelMedium) }
            } else {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                    Text(
                        title,
                        color = if (item == step) palette.primaryText else palette.secondaryText,
                        fontWeight = if (item == step) FontWeight.SemiBold else FontWeight.Normal,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/** 部分周次正文直接挂在课程窗口内，选择器也使用同一滚动视口。 */
@Composable
internal fun CourseRescheduleContent(
    course: Course,
    page: CourseActionPage.Weeks,
    initialWeek: Int,
    uiState: RescheduleUiState,
    session: CourseRescheduleSession,
    viewModel: CourseRescheduleViewModel,
    isCurrent: () -> Boolean,
    onOpenPicker: (ReschedulePicker) -> Unit,
) {
    val verified = session.ready && uiState.belongsToCourse(course.id)
    fun activeState() = if (verified && isCurrent()) session.editableState(course.id, viewModel) else null
    // 预热快照只提供第一步的网格尺寸和可选状态，其他步骤等待同一课程的真实会话。
    if (!verified && (page.step != RescheduleStep.SELECT_WEEKS || page.picker != null)) return
    val active = activeState() != null
    when (val picker = page.picker) {
        ReschedulePicker.Time -> {
            RescheduleWarning(uiState.conflictInfo.message.takeIf { uiState.conflictInfo.hasConflict })
            TimeGridSelector(
                selectedDay = uiState.newDay,
                startNode = uiState.newStartNode,
                duration = uiState.originalCourse?.duration ?: 2,
                maxDailySections = LocalAppSettings.current.maxDailySections,
                conflictSlots = uiState.conflictInfo.conflictSlots,
                onSelectionChange = { day, start, _ ->
                    if (activeState() != null) viewModel.updateNewTime(day, start)
                },
                originalDay = uiState.originalCourse?.dayOfWeek ?: -1,
                originalStartNode = uiState.originalCourse?.startSection ?: -1,
            )
        }
        is ReschedulePicker.TargetWeeks -> {
            Text(stringResource(R.string.course_v2_target_help, uiState.selectedWeeks.size))
            DawnWeekMatrixSelector(
                totalWeeks = uiState.semesterWeekCount.coerceAtLeast(1),
                selectedWeeks = picker.selection, showQuickFilters = false,
                selectableWeeks = if (active) null else emptySet(),
                onSelectionChange = { if (activeState() != null) picker.selection = it },
            )
        }
        null -> when (page.step) {
            RescheduleStep.SELECT_WEEKS -> WeekSelectionStep(
                uiState, initialWeek, active,
                onToggleWeek = { week ->
                    if (activeState()?.availableWeeks?.contains(week) == true) viewModel.toggleWeekSelection(week)
                },
                onToggleSelectAll = {
                    if (activeState()?.availableWeeks?.isNotEmpty() == true) viewModel.toggleSelectAllWeeks()
                },
                onToggleSelectOdd = {
                    if (activeState()?.availableWeeks?.any { it % 2 != 0 } == true) viewModel.toggleSelectOddWeeks()
                },
                onToggleSelectEven = {
                    if (activeState()?.availableWeeks?.any { it % 2 == 0 } == true) viewModel.toggleSelectEvenWeeks()
                },
            )
            RescheduleStep.SET_TIME_LOCATION -> TimeLocationStep(
                uiState, active,
                onOpenWeeks = { activeState()?.let { onOpenPicker(ReschedulePicker.TargetWeeks(it.targetWeeks)) } },
                onOpenTime = { if (activeState() != null) onOpenPicker(ReschedulePicker.Time) },
                onLocationChange = { if (activeState() != null) viewModel.updateNewLocation(it) },
                onNoteChange = { if (activeState() != null) viewModel.updateNote(it) },
            )
            RescheduleStep.CONFIRM -> ConfirmSummary(uiState)
        }
    }
}

/** 固定底栏保留加载、原 scope 过期、冲突重算和重试反馈。 */
@Composable
internal fun CourseRescheduleFooter(
    course: Course,
    page: CourseActionPage.Weeks,
    uiState: RescheduleUiState,
    session: CourseRescheduleSession,
    viewModel: CourseRescheduleViewModel,
    isCurrent: () -> Boolean,
    onPageChange: (CourseActionPage.Weeks) -> Unit,
    onUndoReschedule: ((String?) -> Unit) -> Unit,
    finish: () -> Unit,
) {
    val verified = session.ready && uiState.belongsToCourse(course.id)
    fun activeState() = if (verified && isCurrent()) session.editableState(course.id, viewModel) else null
    val enabled = activeState() != null
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val scopeError = if (uiState.scopeInvalidated && uiState.originalCourse?.id == course.id) {
            stringResource(R.string.course_v2_reschedule_scope_changed)
        } else null
        val conflictError = if (uiState.conflictsChanged) stringResource(R.string.course_v2_conflicts_changed) else null
        val error = scopeError ?: conflictError ?: uiState.operationError
        (session.undoError ?: error)?.let { message ->
            Box(Modifier.fillMaxWidth().heightIn(max = 88.dp).verticalScroll(rememberScrollState())) {
                RescheduleNotice(message, warning = true)
            }
        }
        if (!verified && (page.step != RescheduleStep.SELECT_WEEKS || page.picker != null)) return@Column
        when (val picker = page.picker) {
            ReschedulePicker.Time -> CourseSheetPrimaryButton(
                text = stringResource(R.string.course_v2_done),
                onClick = { if (isCurrent()) onPageChange(page.copy(picker = null)) },
                modifier = Modifier.fillMaxWidth(),
            )
            is ReschedulePicker.TargetWeeks -> {
                val palette = rememberDawnCourseSheetPalette()
                val difference = picker.selection.size - uiState.selectedWeeks.size
                Text(
                    when {
                        difference < 0 -> stringResource(R.string.course_v2_weeks_short, -difference)
                        difference > 0 -> stringResource(R.string.course_v2_weeks_over, difference)
                        else -> stringResource(R.string.course_v2_weeks_valid)
                    },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (difference == 0) palette.secondaryText else palette.danger,
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                )
                CourseSheetPrimaryButton(
                    text = stringResource(CoreUiR.string.dawn_confirm),
                    onClick = {
                        val current = activeState()
                        if (current != null && picker.selection.size == current.selectedWeeks.size) {
                            viewModel.updateTargetWeeks(picker.selection)
                            onPageChange(page.copy(picker = null))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled && difference == 0,
                )
            }
            null -> when (page.step) {
                RescheduleStep.SELECT_WEEKS -> {
                    if (course.isModified) {
                        val palette = rememberDawnCourseSheetPalette()
                        TextButton(
                            enabled = enabled,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = palette.accent,
                                disabledContentColor = palette.mutedText,
                            ),
                            onClick = { if (activeState() != null) session.undo(onUndoReschedule, finish) },
                        ) { Text(stringResource(R.string.course_v2_undo_week_adjustment)) }
                    }
                    WeekSelectionNextButton(enabled && uiState.selectedWeeks.isNotEmpty()) {
                        if (activeState()?.selectedWeeks?.isNotEmpty() == true) {
                            viewModel.initTargetWeeks()
                            onPageChange(CourseActionPage.Weeks(RescheduleStep.SET_TIME_LOCATION))
                        }
                    }
                }
                RescheduleStep.SET_TIME_LOCATION -> RescheduleNextButton(enabled && uiState.hasMatchingWeeks()) {
                    if (activeState()?.hasMatchingWeeks() == true) {
                        onPageChange(CourseActionPage.Weeks(RescheduleStep.CONFIRM))
                    }
                }
                RescheduleStep.CONFIRM -> {
                    // 仅确认本次画面已展示的冲突，新冲突继续由原提交链拦截。
                    val approvedConflicts = uiState.conflictInfo.conflictCourses.toSet()
                    RescheduleConfirmActions(
                        uiState,
                        enabled && uiState.hasMatchingWeeks() && canConfirmReschedule(uiState),
                        onConfirm = {
                            val current = activeState()
                            if (current != null && current.hasMatchingWeeks() && canConfirmReschedule(current)) {
                                viewModel.confirmReschedule(approvedConflicts, finish)
                            }
                        },
                    )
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

/** 源周次按实际开课情况启用，五列网格在入口周底部绘制短标线。 */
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
    val palette = rememberDawnCourseSheetPalette()
    // 常规宽度下一行显示，窄窗或长译文放不下时允许换行，保留完整控件。
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        WeekQuickFilter(R.string.course_v2_all, available, selected, active, palette, onToggleSelectAll)
        WeekQuickFilter(R.string.course_v2_odd, odd, selected, active, palette, onToggleSelectOdd)
        WeekQuickFilter(R.string.course_v2_even, even, selected, active, palette, onToggleSelectEven)
        Text(
            pluralStringResource(R.plurals.course_snap_selected_weeks, selected.size, selected.size),
            color = palette.secondaryText,
            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
        )
    }
    val columns = 5
    Column {
        // 来源网格覆盖旧课程已存在的周次，目标周次选择器另用当前学期周数。
        (1..uiState.sourceWeekCount.coerceAtLeast(1)).chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { week ->
                    WeekSelectionCell(
                        week, week == initialWeek, week in available, week in selected,
                        active, palette, Modifier.weight(1f), onToggleWeek,
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 连续的 48dp 触控行包住 40dp 可见周次格，垂直相邻的底面相距 8dp。 */
@Composable
private fun WeekSelectionCell(
    week: Int,
    entry: Boolean,
    offered: Boolean,
    checked: Boolean,
    active: Boolean,
    palette: DawnCourseSheetPalette,
    modifier: Modifier,
    onToggleWeek: (Int) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall)
    val label = stringResource(if (entry) R.string.course_snap_entry_week else R.string.timetable_week_number, week)
    val background = when {
        checked -> palette.accent
        offered -> palette.control
        else -> palette.disabledCell
    }
    val foreground = when {
        checked -> palette.onAccent
        offered -> palette.primaryText
        else -> palette.mutedText
    }
    Box(
        modifier
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked, enabled = active && offered, role = Role.Checkbox,
                interactionSource = source, indication = null,
                onValueChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleWeek(week)
                },
            )
            .semantics { contentDescription = label }
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(shape).background(background)
                .indication(source, rememberDawnPressIndication()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = week.toString(),
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp).clearAndSetSemantics {},
                color = foreground,
                fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            )
            if (entry) {
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                        .size(width = 10.dp, height = 2.dp)
                        .background(if (checked) palette.onAccent.copy(alpha = 0.55f) else palette.accent, CircleShape),
                )
            }
            if (focused) {
                Box(Modifier.matchParentSize().border(2.dp, if (checked) palette.onAccent else palette.accent, shape))
            }
        }
    }
}

/** 快捷项沿用 VM 的全选和单双周切换规则。 */
@Composable
private fun WeekQuickFilter(
    label: Int,
    range: Set<Int>,
    selected: Set<Int>,
    active: Boolean,
    palette: DawnCourseSheetPalette,
    onClick: () -> Unit,
) {
    val offered = range.isNotEmpty()
    val checked = offered && range == selected
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(DawnCourseSheetTokens.WeekFilterRadius)
    val textColor = when {
        checked -> palette.accent
        offered -> palette.primaryText
        else -> palette.mutedText
    }
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).toggleable(
            value = checked, enabled = active && offered, role = Role.Checkbox,
            interactionSource = source, indication = null,
            onValueChange = { onClick() },
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = 30.dp).clip(shape).background(palette.card)
                .indication(source, rememberDawnPressIndication()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(label),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                color = textColor,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Box(
                Modifier.matchParentSize()
                    .border(if (focused) 2.dp else 0.5.dp, if (focused) palette.accent else palette.hairline, shape),
            )
        }
    }
}

/** 时间、目标周次和文字字段共用同壳动作，保留原选时与输入契约。 */
@Composable
private fun TimeLocationStep(
    uiState: RescheduleUiState,
    active: Boolean,
    onOpenWeeks: () -> Unit,
    onOpenTime: () -> Unit,
    onLocationChange: (String) -> Unit,
    onNoteChange: (String) -> Unit,
) {
    RescheduleInfoCard(uiState.selectedWeeks, uiState.targetWeeks, active, onOpenWeeks)
    TimeSelectionEntryCard(uiState, active, onOpenTime)
    CourseActionGroup {
        CourseActionField(
            value = uiState.newLocation,
            change = onLocationChange,
            label = R.string.course_v2_location,
            enabled = active,
            placeholder = R.string.course_editor_location_example,
        )
        CourseActionHairline(Modifier.padding(horizontal = 12.dp))
        CourseActionField(
            value = uiState.note,
            change = onNoteChange,
            label = R.string.course_v2_optional_note,
            enabled = active,
            maxLines = 3,
            placeholder = R.string.course_editor_optional,
        )
    }
}

/** 原周次为只读参考，目标周次整行可打开编辑。 */
@Composable
private fun RescheduleInfoCard(source: Set<Int>, target: Set<Int>, active: Boolean, onEdit: () -> Unit) {
    val palette = rememberDawnCourseSheetPalette()
    CourseActionGroup {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.course_v2_source_weeks), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
            Text(weekSummary(source), style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = palette.primaryText)
        }
        CourseActionHairline(Modifier.padding(horizontal = 12.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(
                    interactionSource = null, indication = rememberDawnPressIndication(), enabled = active,
                    role = Role.Button, onClickLabel = stringResource(R.string.course_v2_change_weeks), onClick = onEdit,
                ).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_target_weeks), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
                val summary = if (target.isEmpty()) stringResource(R.string.course_v2_change_weeks) else weekSummary(target)
                // 完整周次留在可换行容器内，超长周次不会被单行胶囊截断。
                Surface(shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall), color = palette.control) {
                    Text(
                        summary, style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        color = palette.accent, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Icon(Icons.Rounded.Edit, null, tint = palette.accent, modifier = Modifier.size(20.dp))
        }
    }
}

/** 选时入口保持课程时段及实时冲突提示。 */
@Composable
private fun TimeSelectionEntryCard(uiState: RescheduleUiState, active: Boolean, onClick: () -> Unit) {
    val palette = rememberDawnCourseSheetPalette()
    val conflict = uiState.conflictInfo.hasConflict
    CourseActionGroup {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(
                    interactionSource = null, indication = rememberDawnPressIndication(), enabled = active,
                    role = Role.Button, onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(if (conflict) Icons.Rounded.Warning else Icons.Rounded.Schedule, null,
                tint = if (conflict) palette.danger else palette.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.course_v2_new_time), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
                Text(
                    periodSummary(uiState.newDay, uiState.newStartNode, uiState.originalCourse?.duration ?: 0),
                    style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                    color = palette.primaryText,
                )
                RescheduleWarning(uiState.conflictInfo.message.takeIf { conflict }, inCard = true)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = palette.secondaryText, modifier = Modifier.size(18.dp))
        }
    }
}

/** 对照原安排与新安排，保留冲突详情及全部备注。 */
@Composable
private fun ConfirmSummary(uiState: RescheduleUiState) {
    val palette = rememberDawnCourseSheetPalette()
    val conflict = uiState.conflictInfo.hasConflict
    val original = uiState.originalCourse
    CourseActionGroup {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.course_v2_compare), style = MaterialTheme.typography.titleSmall, color = palette.primaryText)
            RescheduleWarning(uiState.conflictInfo.message.takeIf { conflict })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.course_v2_source_weeks), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
                    Text(weekSummary(uiState.selectedWeeks), style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = palette.primaryText)
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = palette.secondaryText, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.course_v2_target_weeks), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
                    Text(weekSummary(uiState.targetWeeks), style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = palette.primaryText)
                }
            }
            CourseActionHairline(Modifier.padding(horizontal = 12.dp))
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
}

/** 确认按钮在同一底栏显示冲突校验和可提交状态。 */
@Composable
private fun RescheduleConfirmActions(
    uiState: RescheduleUiState,
    enabled: Boolean,
    onConfirm: () -> Unit,
) {
    val conflict = uiState.conflictInfo.hasConflict
    val checkingConflicts = !uiState.conflictDataReady && uiState.operationError == null && !uiState.scopeInvalidated
    CourseSheetPrimaryButton(
        onClick = onConfirm,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        destructive = conflict,
    ) { contentColor ->
        if (uiState.saving || checkingConflicts) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = contentColor, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            stringResource(when {
                uiState.saving -> R.string.course_v2_working
                checkingConflicts -> R.string.course_v2_checking_conflicts
                !uiState.conflictDataReady -> R.string.course_v2_conflict_check_stopped
                conflict -> R.string.course_v2_confirm_conflict
                else -> R.string.course_v2_confirm_reschedule
            }),
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            textAlign = TextAlign.Center,
        )
    }
}

/** 对照卡的时间、地点与备注行。 */
@Composable
private fun RescheduleSummaryItem(icon: ImageVector, label: Int, value: String) {
    val palette = rememberDawnCourseSheetPalette()
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = palette.secondaryText, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = palette.secondaryText)
            Text(value, style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = palette.primaryText)
        }
    }
}

/** 冲突提示即时参与测量，核心抽屉的路由层负责高度过渡。 */
@Composable
private fun RescheduleWarning(message: String?, inCard: Boolean = false) {
    if (message == null) return
    val palette = rememberDawnCourseSheetPalette()
    if (inCard) {
        Text(
            message,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.danger,
            style = MaterialTheme.typography.bodySmall.tabularNumbers(),
        )
    } else {
        RescheduleNotice(message, warning = true)
    }
}

/** 语义提示在对照卡、选择步骤与时间网格中使用同一冷色视觉。 */
@Composable
private fun RescheduleNotice(message: String, warning: Boolean) {
    val palette = rememberDawnCourseSheetPalette()
    val accent = if (warning) palette.danger else palette.accent
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = accent.copy(alpha = 0.12f).compositeOver(palette.card),
    ) {
        Row(
            Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (warning) Icons.Rounded.Warning else Icons.Rounded.TipsAndUpdates, null, tint = accent, modifier = Modifier.size(20.dp))
            Text(
                message,
                color = palette.primaryText,
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 第一步用紧凑的 46dp 主按钮，外层热区独立保留 48dp。 */
@Composable
private fun WeekSelectionNextButton(enabled: Boolean, onNext: () -> Unit) {
    CourseSheetPrimaryButton(
        text = stringResource(R.string.course_v2_next),
        onClick = onNext,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
    )
}

/** 向导进入下一步的统一主操作。 */
@Composable
private fun RescheduleNextButton(enabled: Boolean, onNext: () -> Unit) {
    CourseSheetPrimaryButton(
        text = stringResource(R.string.course_v2_next),
        onClick = onNext,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
    )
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
