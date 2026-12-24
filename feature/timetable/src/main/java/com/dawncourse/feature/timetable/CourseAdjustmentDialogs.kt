package com.dawncourse.feature.timetable

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDatePickerContent
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import com.dawncourse.core.ui.components.DawnDialogAction
import com.dawncourse.core.ui.components.DawnDialogActionKind
import com.dawncourse.core.ui.components.DawnDialogActions
import com.dawncourse.core.ui.components.DawnInlineTimePicker
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.OptimizedTimePickerDialog
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.*
import com.dawncourse.core.ui.util.CourseColorUtils
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 选中课次保留在窗口会话内，切换调课范围后可继续查看原目标。 */
@Stable
internal class OccurrenceAdjustmentSession(initial: CourseOccurrence?) {
    var selected by mutableStateOf(initial)
    var selecting by mutableStateOf(initial == null)
}

/** 快速补课入口自己的选择页和草稿状态。 */
@Stable
private class AdjustmentFlowState {
    var current by mutableStateOf<AdjustmentDraft?>(null)
}

/** 单课次列表留在共享抽屉中，选中课次与四项操作共用哑光分组。 */
@Composable
internal fun CourseOccurrenceActions(
    course: Course,
    session: OccurrenceAdjustmentSession,
    occurrences: List<CourseOccurrence>,
    policy: CourseCalendarPolicy,
    today: LocalDate,
    zone: ZoneId,
    active: Boolean,
    onOpen: (AdjustmentDraft) -> Unit,
    onUndo: (CourseOccurrenceOverride) -> Unit,
) {
    val selecting = session.selecting
    val occurrence = session.selected
    val reduced = LocalReducedMotion.current
    val arrowRotation by animateFloatAsState(
        if (selecting) 180f else 0f,
        animationSpec = DawnMotionTokens.quickFloatTween(reduced),
        label = "occurrenceArrow",
    )
    val toggleLabel = stringResource(
        if (selecting) R.string.course_v2_collapse_occurrences else R.string.course_v2_choose_occurrence,
    )
    CourseActionGroup(radius = DawnDesignTokens.RadiusMedium) {
        CourseActionRow(
            title = occurrence?.let { occurrenceLabel(it, zone) } ?: stringResource(R.string.course_v2_no_occurrence),
            active = active,
            clickLabel = toggleLabel,
            trailing = Icons.Rounded.ExpandMore,
            trailingRotation = arrowRotation,
            courseSheetStyle = true,
            verticalPadding = 12.dp,
            onClick = { session.selecting = !session.selecting },
        )
        // 使用无 SizeTransform 的原位过渡，唯一尺寸补间仍由外层 CourseActionSnapSheet 负责。
        AnimatedContent(
            targetState = selecting,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reduced) },
            label = "occurrenceCandidateList",
        ) { isSelecting ->
            if (isSelecting) {
                val listActive = active && selecting
                Column(
                    Modifier.then(if (listActive) Modifier else Modifier.semantics { hideFromAccessibility() }),
                ) {
                    if (occurrences.isEmpty()) {
                        Text(
                            stringResource(R.string.course_v2_no_occurrences),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    occurrences.forEach { choice ->
                        key(choice.id) {
                            val isSelected = occurrence?.id == choice.id
                            CourseActionHairline(Modifier.padding(horizontal = 12.dp))
                            CourseActionRow(
                                title = occurrenceLabel(choice, zone),
                                active = listActive,
                                checked = isSelected,
                                courseSheetStyle = true,
                                trailing = Icons.Rounded.Check.takeIf { isSelected },
                                onClick = {
                                    if (session.selecting) {
                                        session.selected = choice
                                        session.selecting = false
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    AnimatedContent(
        targetState = selecting,
        transitionSpec = { DawnMotionTokens.cardTabTransform(reduced) },
        label = "occurrenceOperations",
    ) { isSelecting ->
        val opsActive = active && (isSelecting == selecting)
        val operations = if (!isSelecting && occurrence != null) {
            listOf(CourseAdjustmentKind.ROOM, CourseAdjustmentKind.MOVE, CourseAdjustmentKind.ADD, CourseAdjustmentKind.STOP)
        } else listOf(CourseAdjustmentKind.ADD)
        CourseActionGroup {
            operations.forEachIndexed { index, operation ->
                if (index > 0) CourseActionHairline(Modifier.padding(start = 40.dp, end = 12.dp))
                val icon = when (operation) {
                    CourseAdjustmentKind.STOP -> Icons.Rounded.EventBusy
                    CourseAdjustmentKind.ROOM -> Icons.Rounded.MeetingRoom
                    CourseAdjustmentKind.MOVE -> Icons.Rounded.EventRepeat
                    CourseAdjustmentKind.ADD -> Icons.Rounded.AddCircleOutline
                }
                CourseActionRow(
                    title = stringResource(operation.titleResource()),
                    active = opsActive,
                    icon = icon,
                    destructive = operation == CourseAdjustmentKind.STOP,
                    courseSheetStyle = true,
                    trailing = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    onClick = {
                        if (session.selecting == isSelecting && (!session.selecting || operation == CourseAdjustmentKind.ADD)) {
                            onOpen(AdjustmentDraft(course, occurrence, occurrence?.let(policy::adjustmentFor), operation, today))
                        }
                    },
                )
            }
        }
    }
    val records = occurrenceUndoRecords(policy, course.id, occurrence.takeUnless { selecting })
    var lastRecords by remember { mutableStateOf(records) }
    if (records.isNotEmpty()) SideEffect { lastRecords = records }
    val shownRecords = if (records.isNotEmpty()) records else lastRecords
    // 撤销记录分组保留上次快照完成折叠，避免选课切换时整组 0ms 消失。
    DawnUnfold(expanded = records.isNotEmpty()) {
        if (shownRecords.isNotEmpty()) {
            val recordsActive = active && records.isNotEmpty()
            CourseActionGroup {
                shownRecords.forEachIndexed { index, record ->
                    if (index > 0) CourseActionHairline(Modifier.padding(horizontal = 12.dp))
                    CourseActionRow(
                        title = stringResource(
                            if (record.isStoppedMakeup()) R.string.course_v2_restore else R.string.course_v2_undo,
                        ),
                        subtitle = stringResource(R.string.course_v2_adjust_record_date, record.actualDate.toString()),
                        active = recordsActive,
                        courseSheetStyle = true,
                        trailing = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        onClick = { if (records.isNotEmpty()) onUndo(record) },
                    )
                }
            }
        }
    }
}

/** 调课列表行使用轻量状态层，有选中态时提供单选语义。 */
@Composable
private fun CourseActionRow(
    title: String,
    active: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    clickLabel: String? = null,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    checked: Boolean? = null,
    trailing: ImageVector? = null,
    trailingRotation: Float = 0f,
    courseSheetStyle: Boolean = false,
    verticalPadding: androidx.compose.ui.unit.Dp = 8.dp,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = if (courseSheetStyle) rememberDawnCourseSheetPalette() else null
    val tint = if (destructive) palette?.danger ?: scheme.error else palette?.secondaryText ?: scheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(
                interactionSource = null, indication = rememberDawnPressIndication(),
                enabled = active, onClickLabel = clickLabel,
                role = if (checked == null) Role.Button else Role.RadioButton, onClick = onClick,
            )
            .semantics { if (checked != null) selected = checked }
            .padding(horizontal = 12.dp, vertical = verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, tint = tint, modifier = Modifier.size(if (courseSheetStyle) 17.dp else 16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.tabularNumbers().let { if (courseSheetStyle) it.copy(fontSize = 15.sp) else it },
                color = if (destructive) tint else palette?.primaryText ?: scheme.onSurface)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = palette?.secondaryText ?: scheme.onSurfaceVariant)
            }
        }
        if (trailing != null) {
            Icon(trailing, null, tint = palette?.secondaryText ?: scheme.onSurfaceVariant, modifier = Modifier.size(if (courseSheetStyle) 17.dp else 16.dp)
                .graphicsLayer { rotationZ = trailingRotation })
        }
    }
}

/** 保留完整记录快照用于单课次撤销与恢复，失败时可在同一页重试。 */
@Stable
internal class OccurrenceUndoDraft(val record: CourseOccurrenceOverride) {
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun submit(onUndo: (CourseOccurrenceOverride, (String?) -> Unit) -> Unit, onSuccess: () -> Unit) {
        if (saving) return
        saving = true
        error = null
        onUndo(record) { failure ->
            if (failure == null) onSuccess()
            error = failure
            saving = false
        }
    }

    val title: Int
        get() = if (record.isStoppedMakeup()) R.string.course_v2_restore_title else R.string.course_v2_undo_title

    val confirmLabel: Int
        get() = if (record.isStoppedMakeup()) R.string.course_v2_confirm_restore else R.string.course_v2_confirm_undo
}

/** 详情内撤销与记录入口展示同一种调整摘要。 */
@Composable
internal fun CourseOccurrenceUndoContent(draft: OccurrenceUndoDraft, course: Course) {
    AdjustmentRecordCard(draft.record, listOf(course), highlighted = true)
    Text(
        stringResource(when {
            draft.record.isStoppedMakeup() -> R.string.course_v2_restore_description
            draft.record.additional -> R.string.course_v2_remove_makeup_description
            else -> R.string.course_v2_undo_description
        }),
        style = MaterialTheme.typography.bodyMedium,
    )
    draft.error?.let { AdjustmentError(it, useCoursePalette = true) }
}

/** 已停课次不会出现在选择列表，仍通过同一课程下的记录提供撤销。 */
internal fun occurrenceUndoRecords(
    policy: CourseCalendarPolicy,
    courseId: Long,
    selected: CourseOccurrence?,
): List<CourseOccurrenceOverride> {
    val current = selected?.takeIf { it.id.courseId == courseId }?.let(policy::adjustmentFor)
    val stopped = policy.occurrenceOverrides.filter { it.courseId == courseId && it.cancelled && it != current }
        .sortedBy { it.actualDate }
    return listOfNotNull(current) + stopped
}

/** 从指定日期和节次安排单次补课。 */
@Composable
internal fun QuickMakeupDialog(
    date: LocalDate,
    section: Int,
    sectionTime: SectionTime?,
    courses: List<Course>,
    onDismiss: () -> Unit,
    onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val slot = stringResource(R.string.course_v2_makeup_slot, date.toString(), section)
    AdjustmentFlowDialog(
        title = stringResource(R.string.course_v2_quick_makeup),
        subtitle = stringResource(R.string.course_v2_quick_makeup_subtitle),
        onDismiss = onDismiss,
        onSubmit = onSubmit,
    ) { active, open ->
        DawnStatusPill(slot, scheme.primaryContainer, scheme.onPrimaryContainer)
        if (courses.isEmpty()) Text(stringResource(R.string.course_v2_no_makeup_courses))
        val dark = scheme.background.luminance() < 0.5f
        courses.forEach { choice ->
            key(choice.id) {
                val rawColor = CourseColorUtils.getCourseColor(choice)
                val accent = remember(rawColor, dark) {
                    CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(rawColor), dark).accent
                }
                AdjustmentChoice(
                    title = choice.name,
                    subtitle = listOf(choice.teacher, choice.location).filter(String::isNotBlank)
                        .joinToString(" · ").takeIf(String::isNotEmpty),
                    enabled = active,
                    courseDot = accent,
                    onClick = { open(AdjustmentDraft(choice, null, null, CourseAdjustmentKind.ADD, date, date, sectionTime)) },
                )
            }
        }
    }
}

/** 一次表单操作冻结来源规则，各字段允许继续编辑或从选择器回填。 */
internal class AdjustmentDraft(
    val course: Course,
    val source: CourseOccurrence?,
    val expected: CourseOccurrenceOverride?,
    val operation: CourseAdjustmentKind,
    val today: LocalDate,
    val fixedDate: LocalDate? = null,
    sectionTime: SectionTime? = null,
) {
    val useDate = operation == CourseAdjustmentKind.MOVE || operation == CourseAdjustmentKind.ADD
    val useLocation = operation == CourseAdjustmentKind.ROOM || operation == CourseAdjustmentKind.ADD
    // 固定格式和 ISO 解析规则对应，继续兼容手动输入的 24 小时时间。
    val clock = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)
    var date by mutableStateOf((if (operation == CourseAdjustmentKind.ADD) today else source?.actualDate ?: today).toString())
    var location by mutableStateOf(if (operation == CourseAdjustmentKind.ROOM) source?.location.orEmpty() else "")
    var start by mutableStateOf(
        sectionTime?.startTime?.let(::parseSectionClock)?.format(clock)
            ?: expected?.startTime?.format(clock).takeIf { operation == CourseAdjustmentKind.MOVE }.orEmpty(),
    )
    var end by mutableStateOf(
        sectionTime?.endTime?.let { if (it.trim() == "24:00") "00:00" else parseSectionClock(it)?.format(clock) }
            ?: expected?.endTime?.format(clock).takeIf { operation == CourseAdjustmentKind.MOVE }.orEmpty(),
    )
    var saving by mutableStateOf(false)
    var validationError by mutableStateOf<Int?>(null)
    // 递增序号确保连续提交非法输入时能重新触发震动与抖动反馈。
    var validationAttempt by mutableIntStateOf(0)
    var submitError by mutableStateOf<String?>(null)

    /** 任一字段发生变化后立即清除旧校验提示。 */
    fun clearValidationError() {
        validationError = null
    }

    /** 表单、跨夜提示和提交共用同一时钟格式与校验。 */
    fun parsedTimes(): Pair<LocalTime?, LocalTime?>? =
        parseAdjustmentTimes(normalizeAdjustmentClock(start), normalizeAdjustmentClock(end))

    /** 同一草稿在结果返回前只允许发出一次请求，失败原地解锁。 */
    fun submit(onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit, onSuccess: () -> Unit) {
        if (saving) return
        validationError = null
        submitError = null
        val target = fixedDate ?: if (useDate) parseAdjustmentDate(date) else source?.actualDate
        if (target == null) {
            validationError = R.string.course_v2_invalid_date
            validationAttempt++
            return
        }
        val times = if (useDate) parsedTimes() else null to null
        if (times == null || (fixedDate != null && times.first == null)) {
            validationError = if (fixedDate == null) R.string.course_v2_invalid_time
                else R.string.course_v2_invalid_makeup_time
            validationAttempt++
            return
        }
        saving = true
        onSubmit(
            CourseAdjustmentRequest(
                operation, course, source, expected, target,
                location = if (operation == CourseAdjustmentKind.ROOM) location.trim()
                    else location.trim().takeIf(String::isNotEmpty),
                start = times.first, end = times.second,
            ),
        ) { failure ->
            if (failure == null) onSuccess()
            else {
                submitError = failure
                saving = false
            }
        }
    }
}

/** 选择页和表单共用弹窗、返回和底栏，保存中统一锁住退出。 */
@Composable
private fun AdjustmentFlowDialog(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
    choices: @Composable ColumnScope.(active: Boolean, open: (AdjustmentDraft) -> Unit) -> Unit,
) {
    val state = remember { AdjustmentFlowState() }
    val draft = state.current
    val saving = draft?.saving == true
    val reducedMotion = LocalReducedMotion.current
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val goBack: () -> Unit = {
        if (state.current?.saving != true) {
            if (state.current == null) onDismiss() else state.current = null
        }
    }
    DawnActionDialog(
        title = if (draft == null) title else stringResource(draft.operation.titleResource()),
        subtitle = draft?.course?.name ?: subtitle,
        onDismissRequest = goBack,
        onClose = goBack,
        isSaving = saving,
        scrollContent = false,
        actions = { available ->
            if (draft == null) {
                TextButton(onClick = goBack, enabled = available) { Text(stringResource(CoreUiR.string.dawn_close)) }
            } else {
                val stop = draft.operation == CourseAdjustmentKind.STOP
                TextButton(onClick = goBack, enabled = available) { Text(stringResource(R.string.timetable_back)) }
                AdjustmentSubmitButton(
                    label = if (stop) R.string.course_v2_confirm_stop else R.string.course_v2_save,
                    enabled = available,
                    saving = saving,
                    destructive = stop,
                    useCoursePalette = false,
                    onClick = {
                        if (state.current === draft) {
                            draft.submit(onSubmit, onDismiss)
                        }
                    },
                )
            }
        },
    ) {
        AnimatedContent(
            targetState = draft,
            transitionSpec = {
                DawnMotionTokens.cardStepTransform((targetState != null) == leftToRight, reducedMotion)
            },
            label = "adjustmentForm",
        ) { shown ->
            val active = shown === state.current && !saving
            Column(
                modifier = adjustmentBodyModifier(visible = shown === state.current, scrollEnabled = active),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (shown == null) {
                    choices(active) { next -> if (state.current == null) state.current = next }
                } else {
                    QuickMakeupAdjustmentForm(shown, active)
                }
            }
        }
    }
}

/** 每个步骤独立滚动，退场期间保留位置并停止接收输入。 */
@Composable
private fun adjustmentBodyModifier(visible: Boolean, scrollEnabled: Boolean): Modifier =
    Modifier.fillMaxWidth()
        .then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() })
        .verticalScroll(rememberScrollState(), enabled = scrollEnabled)

/** 快速补课保留原窗口内的选择器触发与独立弹窗契约。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickMakeupAdjustmentForm(draft: AdjustmentDraft, active: Boolean) {
    var picker by remember { mutableStateOf<AdjustmentPicker?>(null) }
    val showingPicker = picker
    if (active) when (showingPicker) {
        AdjustmentPicker.DATE -> {
            val state = rememberAdjustmentDatePickerState(draft)
            DawnDatePickerDialog(
                state = state,
                onDismissRequest = { picker = null },
                onConfirm = {
                    state.selectedDateMillis?.let { showingPicker.applyTo(draft, adjustmentDateText(it)) }
                    picker = null
                },
            )
        }
        AdjustmentPicker.START, AdjustmentPicker.END -> OptimizedTimePickerDialog(
            initialTime = adjustmentPickerInitialTime(draft, showingPicker),
            is24Hour = true,
            onDismiss = { picker = null },
            onConfirm = { time ->
                showingPicker.applyTo(draft, time.format(draft.clock))
                picker = null
            },
        )
        null -> Unit
    }
    CourseAdjustmentForm(draft, active, useCoursePalette = false) { picker = it }
}

/** 普通调课选择器只在当前抽屉渲染，确认将转换后的值交回宿主。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CourseOccurrencePickerContent(
    draft: AdjustmentDraft,
    picker: AdjustmentPicker,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    when (picker) {
        AdjustmentPicker.DATE -> {
            val state = rememberAdjustmentDatePickerState(draft)
            // 抵消抽屉外层部分水平内边距，避免窄屏 7 列日期被双重留白挤压。
            val bleedPx = with(LocalDensity.current) { 12.dp.roundToPx() }
            Layout(content = { DawnDatePickerContent(state) }) { measurables, constraints ->
                val expandedMax = if (constraints.hasBoundedWidth) {
                    constraints.maxWidth + bleedPx * 2
                } else {
                    constraints.maxWidth
                }
                val placeable = measurables.single().measure(
                    constraints.copy(minWidth = 0, maxWidth = expandedMax),
                )
                val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width
                layout(width, placeable.height) {
                    placeable.placeRelative((width - placeable.width) / 2, 0)
                }
            }
            DawnDialogActions(
                actions = listOf(
                    DawnDialogAction(stringResource(CoreUiR.string.dawn_cancel), onCancel, DawnDialogActionKind.Cancel),
                    DawnDialogAction(stringResource(CoreUiR.string.dawn_confirm), {
                        state.selectedDateMillis?.let { onConfirm(adjustmentDateText(it)) }
                    }, enabled = state.selectedDateMillis != null),
                ),
            )
        }
        AdjustmentPicker.START, AdjustmentPicker.END -> {
            val initial = remember(draft, picker) { adjustmentPickerInitialTime(draft, picker) }
            DawnInlineTimePicker(initialTime = initial, onDismiss = onCancel, animateHeight = false) { time ->
                onConfirm(time.format(draft.clock))
            }
        }
    }
}

/** Material3 日期选择器使用 UTC 零点，保留草稿年份超出默认区间时的边界。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberAdjustmentDatePickerState(draft: AdjustmentDraft): DatePickerState {
    val selected = remember(draft) { parseAdjustmentDate(draft.date) ?: draft.today }
    return rememberDatePickerState(
        initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = minOf(1900, selected.year)..maxOf(2100, selected.year),
    )
}

private fun adjustmentDateText(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()

/** 选择器初值继续接受单数字小时，空值或无效文本回退到 08:00。 */
private fun adjustmentPickerInitialTime(draft: AdjustmentDraft, picker: AdjustmentPicker): LocalTime {
    val text = if (picker == AdjustmentPicker.START) draft.start else draft.end
    return runCatching {
        LocalTime.parse(normalizeAdjustmentClock(text), DateTimeFormatter.ISO_LOCAL_TIME)
    }.getOrNull() ?: LocalTime.of(8, 0)
}

/** 日期与时钟既可直接编辑，也可由所属入口打开选择器。 */
@Composable
internal fun CourseAdjustmentForm(
    draft: AdjustmentDraft,
    active: Boolean,
    useCoursePalette: Boolean = true,
    onOpenPicker: (AdjustmentPicker) -> Unit,
) {
    val palette = if (useCoursePalette) rememberDawnCourseSheetPalette() else null
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val shakeOffset = remember { Animatable(0f) }
    val shakeAmplitudePx = with(LocalDensity.current) { 6.dp.toPx() }
    val hasValidationError = draft.validationError != null
    LaunchedEffect(draft.validationAttempt, hasValidationError) {
        if (draft.validationAttempt > 0 && hasValidationError) {
            haptic.performHapticFeedback(HapticFeedbackType.Reject)
            if (!reducedMotion) {
                shakeOffset.snapTo(0f)
                shakeOffset.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 240
                        0f at 0
                        -shakeAmplitudePx at 40
                        shakeAmplitudePx at 85
                        -shakeAmplitudePx * 0.6f at 135
                        shakeAmplitudePx * 0.4f at 185
                        0f at 240
                    },
                )
            }
        } else {
            shakeOffset.snapTo(0f)
        }
    }
    if (draft.operation == CourseAdjustmentKind.STOP && draft.source != null) {
        Text(
            stringResource(R.string.course_v2_stop_description, draft.source.actualDate.toString(), draft.course.name),
            style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
            color = palette?.primaryText ?: Color.Unspecified,
        )
    }
    if (draft.fixedDate != null) {
        Text(
            draft.fixedDate.toString(),
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = palette?.primaryText ?: Color.Unspecified,
        )
    }
    if (draft.useDate || draft.useLocation) {
        Box(Modifier.graphicsLayer { translationX = shakeOffset.value }) {
            CourseActionGroup(useCoursePalette = useCoursePalette) {
                if (draft.useDate) {
                    if (draft.fixedDate == null) {
                        AdjustmentField(
                            value = draft.date,
                            change = {
                                draft.date = it
                                draft.clearValidationError()
                            },
                            label = R.string.course_v2_date_input,
                            enabled = active,
                            placeholder = R.string.course_v2_date_placeholder,
                            useCoursePalette = useCoursePalette,
                            picker = AdjustmentPicker.DATE,
                            openPicker = onOpenPicker,
                        )
                        CourseActionHairline(Modifier.padding(horizontal = 12.dp), useCoursePalette = useCoursePalette)
                    }
                    AdjustmentField(
                        value = draft.start,
                        change = {
                            draft.start = it
                            draft.clearValidationError()
                        },
                        label = R.string.course_v2_start_input,
                        enabled = active,
                        placeholder = R.string.course_v2_start_placeholder,
                        useCoursePalette = useCoursePalette,
                        picker = AdjustmentPicker.START,
                        openPicker = onOpenPicker,
                    )
                    CourseActionHairline(Modifier.padding(horizontal = 12.dp), useCoursePalette = useCoursePalette)
                    AdjustmentField(
                        value = draft.end,
                        change = {
                            draft.end = it
                            draft.clearValidationError()
                        },
                        label = R.string.course_v2_end_input,
                        enabled = active,
                        placeholder = R.string.course_v2_end_placeholder,
                        useCoursePalette = useCoursePalette,
                        picker = AdjustmentPicker.END,
                        openPicker = onOpenPicker,
                    )
                }
                if (draft.useLocation) {
                    if (draft.useDate) CourseActionHairline(Modifier.padding(horizontal = 12.dp), useCoursePalette = useCoursePalette)
                    AdjustmentField(
                        value = draft.location,
                        change = {
                            draft.location = it
                            draft.clearValidationError()
                        },
                        label = if (draft.operation == CourseAdjustmentKind.ADD) R.string.course_v2_room_inherit else R.string.course_v2_room_clear,
                        enabled = active,
                        placeholder = if (draft.operation == CourseAdjustmentKind.ADD) {
                            R.string.course_v2_room_inherit_placeholder
                        } else {
                            R.string.course_v2_room_clear_placeholder
                        },
                        useCoursePalette = useCoursePalette,
                    )
                }
            }
        }
    }
    if (draft.useDate) {
        val times = draft.parsedTimes()
        val start = times?.first
        val end = times?.second
        if (start != null && end != null && end < start) {
            Text(
                stringResource(R.string.course_v2_ends_next_day),
                color = palette?.accent ?: MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Text(
            stringResource(if (draft.fixedDate == null) R.string.course_v2_optional_clock_help else R.string.course_v2_clock_help),
            color = palette?.secondaryText ?: MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    draft.validationError?.let {
        AdjustmentError(
            stringResource(it),
            useCoursePalette = useCoursePalette,
            modifier = Modifier.graphicsLayer { translationX = shakeOffset.value },
        )
    }
    draft.submitError?.let { AdjustmentError(it, useCoursePalette = useCoursePalette) }
}

/** 单数字小时补齐后交给既有解析器，分钟、相等时段和空值规则由原解析器处理。 */
private fun normalizeAdjustmentClock(text: String): String {
    val clock = text.trim()
    return if (clock.length == 4 && clock[1] == ':' && clock[0] in '0'..'9') "0$clock" else clock
}

/** 选择器字段决定标题、读屏文案和确认后唯一允许更新的草稿字段。 */
internal enum class AdjustmentPicker(val title: Int, val label: Int, val icon: ImageVector) {
    DATE(R.string.course_v2_date_input, R.string.course_v2_pick_date, Icons.Rounded.DateRange),
    START(R.string.course_v2_start_input, R.string.course_v2_pick_start, Icons.Rounded.Schedule),
    END(R.string.course_v2_end_input, R.string.course_v2_pick_end, Icons.Rounded.Schedule);

    fun applyTo(draft: AdjustmentDraft, value: String) {
        when (this) {
            DATE -> draft.date = value
            START -> draft.start = value
            END -> draft.end = value
        }
        draft.clearValidationError()
    }
}

/** 图标按钮打开选择器，主输入区仍使用系统编辑及剪贴板行为。 */
@Composable
private fun AdjustmentField(
    value: String,
    change: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    placeholder: Int? = null,
    useCoursePalette: Boolean = true,
    picker: AdjustmentPicker? = null,
    openPicker: ((AdjustmentPicker) -> Unit)? = null,
) {
    val palette = if (useCoursePalette) rememberDawnCourseSheetPalette() else null
    CourseActionField(
        value = value,
        change = change,
        label = label,
        enabled = enabled,
        placeholder = placeholder,
        useCoursePalette = useCoursePalette,
        trailing = if (picker != null && openPicker != null) {
            {
                IconButton(onClick = { openPicker(picker) }, enabled = enabled, modifier = Modifier.size(48.dp)) {
                    Icon(
                        picker.icon,
                        contentDescription = stringResource(picker.label),
                        tint = palette?.secondaryText ?: LocalContentColor.current,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else null,
    )
}

/** 无框输入保留可见字段名、占位提示、编辑语义与独立选择器热区，避免内外双重 48dp 叠加。 */
@Composable
internal fun CourseActionField(
    value: String,
    change: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    maxLines: Int = 1,
    placeholder: Int? = null,
    useCoursePalette: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = if (useCoursePalette) rememberDawnCourseSheetPalette() else null
    val text = stringResource(label)
    val labelColor = palette?.secondaryText ?: scheme.onSurfaceVariant
    val valueColor = when {
        palette != null -> if (enabled) palette.primaryText else palette.mutedText
        else -> if (enabled) scheme.onSurface else scheme.onSurfaceVariant
    }
    val placeholderColor = (palette?.secondaryText ?: scheme.onSurfaceVariant).copy(alpha = 0.72f)
    val cursorColor = palette?.accent ?: scheme.primary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text, color = labelColor, style = MaterialTheme.typography.labelMedium)
            BasicTextField(
                value = value,
                onValueChange = { if (enabled) change(it) },
                enabled = enabled,
                singleLine = maxLines == 1,
                maxLines = maxLines,
                textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers().copy(color = valueColor),
                cursorBrush = SolidColor(cursorColor),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = text },
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 24.dp), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder != null) {
                            Text(
                                text = stringResource(placeholder),
                                color = placeholderColor,
                                style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                                maxLines = maxLines,
                            )
                        }
                        field()
                    }
                },
            )
        }
        trailing?.invoke()
    }
}

/** 从整份学期日历中展示独立规则，停课后依然可以找到并撤销。 */
@Composable
internal fun CourseAdjustmentRecordsDialog(
    records: List<CourseOccurrenceOverride>,
    courses: List<Course>,
    onDismiss: () -> Unit,
    onUndo: (CourseOccurrenceOverride, (String?) -> Unit) -> Unit,
    initialConfirmation: CourseOccurrenceOverride? = null,
    onUndoComplete: (() -> Unit)? = null,
) {
    var confirmation by remember(initialConfirmation) { mutableStateOf(initialConfirmation) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val record = confirmation
    val restore = record?.isStoppedMakeup() == true
    val reducedMotion = LocalReducedMotion.current
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val goBack: () -> Unit = {
        if (!saving) {
            if (confirmation == null || initialConfirmation != null) onDismiss()
            else {
                confirmation = null
                message = null
            }
        }
    }
    DawnActionDialog(
        title = stringResource(
            when {
                record == null -> R.string.timetable_adjustment_records
                restore -> R.string.course_v2_restore_title
                else -> R.string.course_v2_undo_title
            },
        ),
        subtitle = record?.let { adjustmentCourseName(it, courses) },
        onDismissRequest = goBack,
        onClose = goBack,
        isSaving = saving,
        scrollContent = false,
        actions = { available ->
            if (record == null) {
                TextButton(onClick = goBack, enabled = available) { Text(stringResource(CoreUiR.string.dawn_close)) }
            } else {
                TextButton(onClick = goBack, enabled = available) { Text(stringResource(R.string.timetable_back)) }
                AdjustmentSubmitButton(
                    label = if (restore) R.string.course_v2_confirm_restore else R.string.course_v2_confirm_undo,
                    enabled = available,
                    saving = saving,
                    destructive = !restore,
                    useCoursePalette = false,
                    onClick = {
                        // 沿用完整记录快照比较，撤销仍需单独确认并且只能提交一次。
                        if (confirmation == record && !saving) {
                            saving = true
                            message = null
                            onUndo(record) { failure ->
                                message = failure
                                if (failure == null) {
                                    if (onUndoComplete == null) confirmation = null else onUndoComplete()
                                }
                                saving = false
                            }
                        }
                    },
                )
            }
        },
    ) {
        AnimatedContent(
            targetState = record,
            transitionSpec = {
                DawnMotionTokens.cardStepTransform((targetState != null) == leftToRight, reducedMotion)
            },
            label = "adjustmentHistory",
        ) { shown ->
            val visible = shown == confirmation
            if (shown == null) {
                val sorted = remember(records) { records.sortedBy { it.actualDate } }
                // 弹窗正文已关闭外层滚动，LazyColumn 在剩余可见高度内处理长历史。
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() }),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    userScrollEnabled = visible && !saving,
                ) {
                    if (sorted.isEmpty()) item { Text(stringResource(R.string.course_v2_empty_records)) }
                    items(sorted, key = { it.id }) { entry ->
                        AdjustmentRecordCard(
                            entry, courses,
                            modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                            action = {
                                TextButton(
                                    enabled = visible && !saving,
                                    onClick = {
                                        if (confirmation == null && !saving) {
                                            confirmation = entry
                                            message = null
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                ) {
                                    Text(stringResource(
                                        if (entry.isStoppedMakeup()) R.string.course_v2_restore
                                        else R.string.course_v2_undo,
                                    ))
                                }
                            },
                        )
                    }
                }
            } else {
                Column(adjustmentBodyModifier(visible, visible && !saving), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AdjustmentRecordCard(shown, courses, highlighted = true)
                    Text(
                        stringResource(
                            when {
                                shown.isStoppedMakeup() -> R.string.course_v2_restore_description
                                shown.additional -> R.string.course_v2_remove_makeup_description
                                else -> R.string.course_v2_undo_description
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    message?.let { AdjustmentError(it) }
                }
            }
        }
    }
}

/** 语义行统一承载课次、操作和补课课程的选择。 */
@Composable
private fun AdjustmentChoice(
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    clickLabel: String? = null,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    courseDot: Color? = null,
    isSelected: Boolean? = null,
    trailingIcon: ImageVector? = null,
    trailingRotation: Float = 0f,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusCard)
    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(shape)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = rememberDawnPressIndication(inScrollableContainer = true),
                role = if (isSelected != null) Role.RadioButton else Role.Button,
                onClick = onClick,
            )
            .semantics {
                if (isSelected != null) selected = isSelected
            },
        shape = shape,
        color = if (isSelected == true) scheme.primaryContainer else rememberDawnSurfacePalette().cardBackground,
        border = dawnCardBorder(),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) {
                Box(
                    Modifier.size(36.dp).background(tint.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
                }
            }
            if (courseDot != null) Box(Modifier.size(10.dp).background(courseDot, CircleShape))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall.tabularNumbers())
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = scheme.onSurfaceVariant)
                }
            }
            if (trailingIcon != null) {
                Icon(
                    trailingIcon, contentDescription = clickLabel,
                    modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = trailingRotation },
                )
            }
        }
    }
}

/** 卡片保留规则来源、日期、跨夜时段和地点，操作有独立点击目标。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdjustmentRecordCard(
    record: CourseOccurrenceOverride,
    courses: List<Course>,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val (container, content) = when {
        record.cancelled -> scheme.errorContainer to scheme.onErrorContainer
        record.additional -> scheme.primaryContainer to scheme.onPrimaryContainer
        else -> scheme.secondaryContainer to scheme.onSecondaryContainer
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (highlighted) container.copy(alpha = 0.38f).compositeOver(surfaces.cardBackground) else surfaces.cardBackground,
        contentColor = scheme.onSurface,
        border = if (highlighted) dawnCardBorder(content.copy(alpha = 0.28f)) else dawnCardBorder(surfaces.cardBorder),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DawnStatusPill(stringResource(record.kindResource()), container, content, modifier = Modifier.align(Alignment.CenterVertically))
                action?.invoke()
            }
            Text(adjustmentCourseName(record, courses), style = MaterialTheme.typography.titleMedium)
            val date = if (record.additional || record.originalDate == record.actualDate) record.actualDate.toString()
                else stringResource(R.string.course_v2_change_value, record.originalDate.toString(), record.actualDate.toString())
            Text(date, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            record.sourceVariant?.removePrefix("day-")?.let {
                Text(stringResource(R.string.course_v2_copy_source, it), style = MaterialTheme.typography.bodySmall.tabularNumbers())
            }
            val start = record.startTime
            val end = record.endTime
            if (start != null && end != null) {
                val clock = if (end < start) R.string.course_v2_overnight_range else R.string.course_v2_clock_range
                Text(stringResource(clock, start.toString(), end.toString()), style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            }
            record.location?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** 保存或撤销中，用进度状态替代按钮文案并播报当前操作；三态抽屉内复用冷色主按钮。 */
@Composable
internal fun AdjustmentSubmitButton(
    label: Int,
    enabled: Boolean,
    saving: Boolean,
    destructive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    useCoursePalette: Boolean = true,
) {
    if (useCoursePalette) {
        val status = stringResource(R.string.course_v2_working)
        CourseSheetPrimaryButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled && !saving,
            destructive = destructive,
        ) { contentColor ->
            Box(contentAlignment = Alignment.Center) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    modifier = if (saving) Modifier.alpha(0f).semantics { hideFromAccessibility() } else Modifier,
                )
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = status
                        },
                        color = contentColor,
                        strokeWidth = 2.dp,
                    )
                }
            }
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled && !saving,
        modifier = modifier.heightIn(min = 48.dp),
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
        else ButtonDefaults.buttonColors(),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                stringResource(label),
                modifier = if (saving) Modifier.alpha(0f).semantics { hideFromAccessibility() } else Modifier,
            )
            if (saving) {
                val status = stringResource(R.string.course_v2_working)
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp).semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = status
                    },
                    color = scheme.onSurfaceVariant,
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

/** 错误消息使用礼貌播报，保留原有业务错误内容。 */
@Composable
private fun AdjustmentError(
    message: String,
    useCoursePalette: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val errorColor = if (useCoursePalette) rememberDawnCourseSheetPalette().danger else MaterialTheme.colorScheme.error
    Text(
        text = message,
        color = errorColor,
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** 已取消的独立补课可以恢复同一条补课规则。 */
private fun CourseOccurrenceOverride.isStoppedMakeup() = additional && cancelled

/** 记录类型按副本、补课、停课及其余调整的既有顺序判断。 */
private fun CourseOccurrenceOverride.kindResource(): Int = when {
    sourceVariant != null && cancelled -> R.string.course_v2_stop_copy
    sourceVariant != null -> R.string.course_v2_adjust_copy
    isStoppedMakeup() -> R.string.course_v2_stop_makeup
    additional -> R.string.course_v2_makeup
    cancelled -> R.string.course_v2_stop
    actualDate != originalDate -> R.string.course_v2_move
    location != null -> R.string.course_v2_room
    else -> R.string.course_v2_adjusted
}

/** 操作入口和表单标题使用相同的本地化文案。 */
internal fun CourseAdjustmentKind.titleResource(): Int = when (this) {
    CourseAdjustmentKind.STOP -> R.string.course_v2_stop_action
    CourseAdjustmentKind.ROOM -> R.string.course_v2_room_action
    CourseAdjustmentKind.MOVE -> R.string.course_v2_move_action
    CourseAdjustmentKind.ADD -> R.string.course_v2_makeup_action
}

/** 课程被移除后，历史仍然能显示及撤销。 */
@Composable
private fun adjustmentCourseName(record: CourseOccurrenceOverride, courses: List<Course>): String =
    courses.firstOrNull { it.id == record.courseId }?.name ?: stringResource(R.string.course_v2_removed_course)

/** 按实际发生日期显示时间与地点，同时用简短后缀标识课次来源。 */
@Composable
private fun occurrenceLabel(occurrence: CourseOccurrence, zone: ZoneId): String =
    listOfNotNull(
        occurrence.actualDate.toString(),
        occurrenceTimeText(occurrence, zone),
        occurrence.location.takeIf(String::isNotBlank),
        when {
            occurrence.id.variant?.startsWith("day-") == true ->
                stringResource(R.string.course_v2_copy_occurrence, occurrence.id.variant.orEmpty().removePrefix("day-"))
            occurrence.id.variant?.startsWith("extra-") == true -> stringResource(R.string.course_v2_makeup)
            occurrence.id.originalDate != occurrence.actualDate ->
                stringResource(R.string.course_v2_original_date, occurrence.id.originalDate.toString())
            else -> null
        },
    ).joinToString(" · ")
