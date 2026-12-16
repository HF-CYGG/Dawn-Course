package com.dawncourse.feature.timetable

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import com.dawncourse.core.ui.components.OptimizedTimePickerDialog
import com.dawncourse.core.ui.theme.*
import com.dawncourse.core.ui.util.CourseColorUtils
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 详情可直接采用当前课次，常规课程入口可选择一个实际发生日。 */
@Composable
internal fun CourseAdjustmentDialog(
    course: Course,
    initial: CourseOccurrence?,
    occurrences: List<CourseOccurrence>,
    policy: CourseCalendarPolicy,
    today: LocalDate,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
) {
    var selected by remember { mutableStateOf(initial) }
    var selecting by remember { mutableStateOf(initial == null) }
    val reducedMotion = LocalReducedMotion.current
    // 箭头和列表同帧响应，减弱动效时直接切换方向。
    val arrowRotation by animateFloatAsState(
        if (selecting) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(200, easing = DawnMotionTokens.EaseOutStrong),
        label = "occurrenceArrow",
    )
    AdjustmentFlowDialog(
        title = stringResource(R.string.timetable_adjust_occurrence),
        subtitle = course.name,
        onDismiss = onDismiss,
        onSubmit = onSubmit,
    ) { active, open ->
        val occurrence = selected
        val toggleLabel = stringResource(
            if (selecting) R.string.course_v2_collapse_occurrences else R.string.course_v2_choose_occurrence,
        )
        AdjustmentChoice(
            title = stringResource(R.string.course_v2_target_occurrence),
            subtitle = occurrence?.let { occurrenceLabel(it, zone) }
                ?: stringResource(R.string.course_v2_no_occurrence),
            enabled = active,
            trailingIcon = Icons.Rounded.ExpandMore,
            trailingRotation = arrowRotation,
            clickLabel = toggleLabel,
            onClick = { if (active) selecting = !selecting },
        )
        // 退出展开态后只保留动画画面，旧候选项立即停止接收操作。
        AnimatedVisibility(
            visible = selecting,
            enter = if (reducedMotion) fadeIn(tween(150)) else
                expandVertically(DawnMotionTokens.smoothSpring()) + fadeIn(tween(200, delayMillis = 40)),
            exit = if (reducedMotion) fadeOut(tween(150)) else
                shrinkVertically(DawnMotionTokens.snappySpring()) + fadeOut(tween(120)),
        ) {
            Column(
                Modifier.then(if (active && selecting) Modifier else Modifier.semantics { hideFromAccessibility() }),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (occurrences.isEmpty()) Text(stringResource(R.string.course_v2_no_occurrences))
                occurrences.forEach { choice ->
                    key(choice.id) {
                        val isSelected = occurrence?.id == choice.id
                        AdjustmentChoice(
                            title = occurrenceLabel(choice, zone),
                            enabled = active && selecting,
                            isSelected = isSelected,
                            trailingIcon = if (isSelected) Icons.Rounded.Check else null,
                            onClick = {
                                if (selecting && active) {
                                    selected = choice
                                    selecting = false
                                }
                            },
                        )
                    }
                }
            }
        }

        // 未选择课次仍可安排独立补课，其他操作只适用于明确的实际课次。
        val operations = if (!selecting && occurrence != null) CourseAdjustmentKind.entries
            else listOf(CourseAdjustmentKind.ADD)
        val scheme = MaterialTheme.colorScheme
        operations.forEach { operation ->
            key(operation) {
                val icon = when (operation) {
                    CourseAdjustmentKind.STOP -> Icons.Rounded.EventBusy
                    CourseAdjustmentKind.ROOM -> Icons.Rounded.MeetingRoom
                    CourseAdjustmentKind.MOVE -> Icons.Rounded.EventRepeat
                    CourseAdjustmentKind.ADD -> Icons.Rounded.AddCircleOutline
                }
                val tint = when (operation) {
                    CourseAdjustmentKind.STOP -> scheme.error
                    CourseAdjustmentKind.ROOM -> scheme.tertiary
                    CourseAdjustmentKind.MOVE, CourseAdjustmentKind.ADD -> scheme.primary
                }
                AdjustmentChoice(
                    title = stringResource(operation.titleResource()),
                    enabled = active,
                    icon = icon,
                    tint = tint,
                    onClick = {
                        if (active && (!selecting || operation == CourseAdjustmentKind.ADD)) {
                            open(AdjustmentDraft(course, occurrence, occurrence?.let(policy::adjustmentFor), operation, today))
                        }
                    },
                )
            }
        }
    }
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
private class AdjustmentDraft(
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
    var submitError by mutableStateOf<String?>(null)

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
            return
        }
        val times = if (useDate) parsedTimes() else null to null
        if (times == null || (fixedDate != null && times.first == null)) {
            validationError = if (fixedDate == null) R.string.course_v2_invalid_time
                else R.string.course_v2_invalid_makeup_time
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
    var current by remember { mutableStateOf<AdjustmentDraft?>(null) }
    val draft = current
    val saving = draft?.saving == true
    val reducedMotion = LocalReducedMotion.current
    val goBack: () -> Unit = {
        if (current?.saving != true) {
            if (current == null) onDismiss() else current = null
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
                    onClick = { if (current === draft) draft.submit(onSubmit, onDismiss) },
                )
            }
        },
    ) {
        AnimatedContent(
            targetState = draft,
            transitionSpec = {
                DawnMotionTokens.horizontalStepTransform(targetState != null, reducedMotion).using(null)
            },
            label = "adjustmentForm",
        ) { shown ->
            val active = shown === current && !saving
            Column(
                modifier = adjustmentBodyModifier(visible = shown === current, scrollEnabled = active),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (shown == null) {
                    choices(active) { next -> if (current == null) current = next }
                } else {
                    CourseAdjustmentForm(shown, active)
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

/** 日期与时钟既可键入、粘贴，也可经共享选择器回填。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CourseAdjustmentForm(draft: AdjustmentDraft, active: Boolean) {
    var picker by remember { mutableStateOf<AdjustmentPicker?>(null) }
    val showingPicker = picker
    if (active && showingPicker == AdjustmentPicker.DATE) {
        val selected = parseAdjustmentDate(draft.date) ?: draft.today
        // Material3 日历的毫秒表示选中日期的 UTC 零点。
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = minOf(1900, selected.year)..maxOf(2100, selected.year),
        )
        DawnDatePickerDialog(
            state = pickerState,
            onDismissRequest = { picker = null },
            onConfirm = {
                pickerState.selectedDateMillis?.let { millis ->
                    draft.date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
                }
                picker = null
            },
        )
    }
    if (active && (showingPicker == AdjustmentPicker.START || showingPicker == AdjustmentPicker.END)) {
        val text = if (showingPicker == AdjustmentPicker.START) draft.start else draft.end
        val initial = runCatching {
            LocalTime.parse(normalizeAdjustmentClock(text), DateTimeFormatter.ISO_LOCAL_TIME)
        }.getOrNull()
        OptimizedTimePickerDialog(
            initialTime = initial ?: LocalTime.of(8, 0),
            is24Hour = true,
            onDismiss = { picker = null },
            onConfirm = { time ->
                if (showingPicker == AdjustmentPicker.START) draft.start = time.format(draft.clock)
                else draft.end = time.format(draft.clock)
                picker = null
            },
        )
    }

    if (draft.operation == CourseAdjustmentKind.STOP && draft.source != null) {
        Text(
            stringResource(R.string.course_v2_stop_description, draft.source.actualDate.toString(), draft.course.name),
            style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
        )
    }
    if (draft.useDate) {
        val fixedDate = draft.fixedDate
        if (fixedDate != null) {
            val scheme = MaterialTheme.colorScheme
            DawnStatusPill(fixedDate.toString(), scheme.primaryContainer, scheme.onPrimaryContainer)
        } else {
            AdjustmentField(
                draft.date, { draft.date = it }, R.string.course_v2_date_input, active,
                picker = AdjustmentPicker.DATE, openPicker = { picker = it },
            )
        }
        AdjustmentField(
            draft.start, { draft.start = it }, R.string.course_v2_start_input, active,
            picker = AdjustmentPicker.START, openPicker = { picker = it },
        )
        AdjustmentField(
            draft.end, { draft.end = it }, R.string.course_v2_end_input, active,
            picker = AdjustmentPicker.END, openPicker = { picker = it },
        )
        val times = draft.parsedTimes()
        val start = times?.first
        val end = times?.second
        if (start != null && end != null && end < start) {
            val scheme = MaterialTheme.colorScheme
            DawnStatusPill(
                stringResource(R.string.course_v2_ends_next_day),
                scheme.secondaryContainer, scheme.onSecondaryContainer,
            )
        }
        Text(
            stringResource(if (fixedDate == null) R.string.course_v2_optional_clock_help else R.string.course_v2_clock_help),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (draft.useLocation) {
        AdjustmentField(
            draft.location,
            { draft.location = it },
            if (draft.operation == CourseAdjustmentKind.ADD) R.string.course_v2_room_inherit else R.string.course_v2_room_clear,
            active,
        )
    }
    draft.validationError?.let { AdjustmentError(stringResource(it)) }
    draft.submitError?.let { AdjustmentError(it) }
}

/** 单数字小时补齐后交给既有解析器，分钟、相等时段和空值规则由原解析器处理。 */
private fun normalizeAdjustmentClock(text: String): String {
    val clock = text.trim()
    return if (clock.length == 4 && clock[1] == ':' && clock[0] in '0'..'9') "0$clock" else clock
}

/** 选择器标识也决定输入行尾部按钮的读屏文案。 */
private enum class AdjustmentPicker(val label: Int, val icon: ImageVector) {
    DATE(R.string.course_v2_pick_date, Icons.Rounded.DateRange),
    START(R.string.course_v2_pick_start, Icons.Rounded.Schedule),
    END(R.string.course_v2_pick_end, Icons.Rounded.Schedule),
}

/** 图标按钮打开选择器，主输入区仍使用系统编辑及剪贴板行为。 */
@Composable
private fun AdjustmentField(
    value: String,
    change: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    picker: AdjustmentPicker? = null,
    openPicker: ((AdjustmentPicker) -> Unit)? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = { if (enabled) change(it) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) }, enabled = enabled, singleLine = true,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
        trailingIcon = if (picker != null && openPicker != null) {
            {
                IconButton(onClick = { openPicker(picker) }, enabled = enabled) {
                    Icon(picker.icon, contentDescription = stringResource(picker.label))
                }
            }
        } else null,
    )
}

/** 从整份学期日历中展示独立规则，停课后依然可以找到并撤销。 */
@Composable
internal fun CourseAdjustmentRecordsDialog(
    records: List<CourseOccurrenceOverride>,
    courses: List<Course>,
    onDismiss: () -> Unit,
    onUndo: (CourseOccurrenceOverride, (String?) -> Unit) -> Unit,
) {
    var confirmation by remember { mutableStateOf<CourseOccurrenceOverride?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val record = confirmation
    val restore = record?.isStoppedMakeup() == true
    val reducedMotion = LocalReducedMotion.current
    val goBack: () -> Unit = {
        if (!saving) {
            if (confirmation == null) onDismiss()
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
                    enabled = available, saving = saving, destructive = !restore,
                    onClick = {
                        // 沿用完整记录快照比较，撤销仍需单独确认并且只能提交一次。
                        if (confirmation == record && !saving) {
                            saving = true
                            message = null
                            onUndo(record) { failure ->
                                message = failure
                                if (failure == null) confirmation = null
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
                DawnMotionTokens.horizontalStepTransform(targetState != null, reducedMotion).using(null)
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
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(interaction, enabled, 0.98f)
            .semantics {
                if (isSelected != null) {
                    role = Role.RadioButton
                    selected = isSelected
                } else {
                    role = Role.Button
                }
            },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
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

/** 保存或撤销中，用进度状态替代按钮文案并播报当前操作。 */
@Composable
private fun AdjustmentSubmitButton(label: Int, enabled: Boolean, saving: Boolean, destructive: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled && !saving,
        modifier = Modifier.heightIn(min = 48.dp),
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
private fun AdjustmentError(message: String) {
    Text(
        text = message,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
private fun CourseAdjustmentKind.titleResource(): Int = when (this) {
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
