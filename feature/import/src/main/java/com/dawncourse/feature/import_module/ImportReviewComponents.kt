package com.dawncourse.feature.import_module

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.theme.*
import com.dawncourse.core.ui.util.CourseColorUtils
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.toDomainCourse
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** 按实际发生日显示课次，课程块时间来自各日本身的作息和调课。 */
@Composable
internal fun ImportWeekGrid(
    projection: ImportReviewProjection,
    weeks: Int,
    sectionCount: Int,
    zoneId: ZoneId,
    active: Boolean,
    editable: Boolean,
    onEdit: (Int) -> Unit,
) {
    val firstDate = projection.firstDate
    val weekStarts = remember(projection, weeks) {
        val regular = (0 until weeks).map { firstDate.plusWeeks(it.toLong()) }
        val extra = projection.lessons.map { lesson ->
            val offset = Math.floorDiv(ChronoUnit.DAYS.between(firstDate, lesson.occurrence.actualDate), 7L)
            firstDate.plusWeeks(offset)
        }
        (regular + extra).distinct().sorted()
    }
    var selectedWeek by remember(firstDate) { mutableStateOf(firstDate) }
    val weekStart = selectedWeek.takeIf { it in weekStarts } ?: weekStarts.firstOrNull() ?: firstDate
    val currentWeek by rememberUpdatedState(weekStart)
    val weekIndex = weekStarts.indexOf(weekStart)
    val week = ChronoUnit.DAYS.between(firstDate, weekStart) / 7 + 1
    val reduced = LocalReducedMotion.current
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val timeFormat = remember(zoneId) { DateTimeFormatter.ofPattern("HH:mm").withZone(zoneId) }
    val horizontalScroll = rememberScrollState()
    // 连续点按从最新游标推进，包含跨学期的实际周次。
    fun moveWeek(offset: Int) {
        val from = selectedWeek.takeIf { it in weekStarts } ?: weekStart
        weekStarts.getOrNull(weekStarts.indexOf(from) + offset)?.let { selectedWeek = it }
    }

    DawnSectionCard(title = stringResource(R.string.review_v2_grid)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { moveWeek(-1) },
                enabled = active && weekIndex > 0,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.review_v2_previous_week))
            }
            Surface(
                color = rememberDawnSurfacePalette().cardMutedBackground,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            ) {
                Text(
                    if (week in 1..weeks.toLong()) stringResource(R.string.review_v2_week, week, weeks)
                    else stringResource(R.string.review_v2_outside_week, weekStart.toString()),
                    style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            IconButton(
                onClick = { moveWeek(1) },
                enabled = active && weekIndex in 0 until weekStarts.lastIndex,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.review_v2_next_week))
            }
        }
        // 各行的日期列共用同一滚动位置，周过渡保留横向位置。
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))) {
            AnimatedContent(
                targetState = weekStart,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform((targetState > initialState) == leftToRight, reduced)
                        .using(if (reduced) null else SizeTransform { _, _ -> DawnMotionTokens.cardSizeSpec(false) })
                },
                label = "importWeek",
            ) { shown ->
                ImportWeekTable(
                    projection, shown, sectionCount, timeFormat, horizontalScroll,
                    active = active && shown == currentWeek,
                    editable = editable,
                    onEdit = { if (editable && shown == currentWeek) onEdit(it) },
                )
            }
        }
    }
}

/** 连堂共享课程配色与首尾圆角，重叠课次逐项保留并使用投影中的真实 ID。 */
@Composable
private fun ImportWeekTable(
    projection: ImportReviewProjection,
    weekStart: LocalDate,
    sectionCount: Int,
    timeFormat: DateTimeFormatter,
    horizontalScroll: ScrollState,
    active: Boolean,
    editable: Boolean,
    onEdit: (Int) -> Unit,
) {
    val dates = remember(weekStart) { (0L..6L).map(weekStart::plusDays) }
    val cells = remember(projection, weekStart, sectionCount) {
        projection.lessons.filter { it.occurrence.actualDate in weekStart..dates.last() }
            .flatMap { lesson ->
                val course = lesson.occurrence.course
                val end = (course.startSection.toLong() + course.duration - 1)
                    .coerceAtMost(sectionCount.toLong()).toInt()
                if (course.startSection < 1) emptyList()
                else (course.startSection..end).map { section ->
                    (section to lesson.occurrence.actualDate) to lesson
                }
            }.groupBy({ it.first }, { it.second })
    }
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    Column(if (active) Modifier else Modifier.semantics { hideFromAccessibility() }) {
        ImportGridRow(stringResource(R.string.review_v2_period), horizontalScroll, active) {
            dates.forEach { date ->
                ImportGridCell(
                    stringResource(R.string.review_v2_day_header, weekdayLabel(date.dayOfWeek.value), date.monthValue, date.dayOfMonth),
                    124,
                )
            }
        }
        (1..sectionCount).forEach { section ->
            ImportGridRow(stringResource(R.string.review_v2_period_number, section), horizontalScroll, active) {
                dates.forEach { date ->
                    val lessons = cells[section to date].orEmpty()
                    Column(
                        Modifier.width(124.dp).heightIn(min = 48.dp).fillMaxHeight()
                            .border(0.5.dp, outline).padding(horizontal = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        lessons.forEach { lesson ->
                            val candidate = lesson.candidateIndex
                            val course = lesson.occurrence.course
                            val last = (course.startSection.toLong() + course.duration - 1).coerceAtMost(sectionCount.toLong())
                            ImportLessonBlock(
                                lesson = lesson,
                                first = section == course.startSection,
                                last = section.toLong() == last,
                                conflict = candidate?.let { projection.statuses.getOrNull(it)?.conflict } == true,
                                active = active && editable,
                                timeFormat = timeFormat,
                                onEdit = onEdit,
                                // 多门冲突课时按各自最小热区自然撑开行高，避免平分 48dp 导致可点高度不足。
                                modifier = if (lessons.size == 1) Modifier.weight(1f) else Modifier,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 固定节次列，日期列和节次列按同一行的实际内容高度对齐。 */
@Composable
private fun ImportGridRow(label: String, horizontalScroll: ScrollState, active: Boolean, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        ImportGridCell(label, 68)
        Row(
            Modifier.weight(1f).fillMaxHeight().horizontalScroll(horizontalScroll, enabled = active),
            content = content,
        )
    }
}

/** 表头与节次列保持轻底色和等宽数值。 */
@Composable
private fun ImportGridCell(label: String, width: Int) {
    Box(
        Modifier.width(width.dp).heightIn(min = 30.dp).fillMaxHeight()
            .background(rememberDawnSurfacePalette().cardMutedBackground)
            .border(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
            .padding(6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium.tabularNumbers())
    }
}

/** 首节展示课次详情和冲突，后续节保留连堂色块、无障碍说明和同一个编辑目标。 */
@Composable
private fun ImportLessonBlock(
    lesson: ImportReviewLesson,
    first: Boolean,
    last: Boolean,
    conflict: Boolean,
    active: Boolean,
    timeFormat: DateTimeFormatter,
    onEdit: (Int) -> Unit,
    modifier: Modifier,
) {
    val occurrence = lesson.occurrence
    val course = occurrence.course
    val index = lesson.candidateIndex
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val color = CourseColorUtils.getCourseColor(course)
    val palette = remember(color, dark) {
        CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(color), dark)
    }
    val start = occurrence.startAt
    val end = occurrence.endAt
    val time = if (start != null && end != null) {
        stringResource(R.string.review_v2_time_range, timeFormat.format(start), timeFormat.format(end))
    } else {
        stringResource(R.string.review_v2_time_pending)
    }
    val source = stringResource(if (index == null) R.string.review_v2_existing else R.string.review_v2_draft)
    val shape = RoundedCornerShape(
        topStart = if (first) 8.dp else 2.dp, topEnd = if (first) 8.dp else 2.dp,
        bottomStart = if (last) 8.dp else 2.dp, bottomEnd = if (last) 8.dp else 2.dp,
    )
    val tint = if (index == null) scheme.onSurfaceVariant else palette.content
    val container = if (index == null) scheme.surfaceContainerHigh else palette.container
    val conflictLabel = if (conflict) stringResource(R.string.review_v2_conflict) else ""
    val description = listOf(source, course.name, time, occurrence.location, conflictLabel)
        .filter(String::isNotBlank).joinToString(" · ")
    val edit = stringResource(R.string.review_v2_edit)
    Column(
        modifier.fillMaxWidth().heightIn(min = if (index != null) 48.dp else 12.dp).clip(shape).background(container)
            .border(0.75.dp, if (conflict) scheme.error else if (index != null) palette.border else scheme.outlineVariant, shape)
            .then(if (index != null) Modifier.clickable(enabled = active, role = Role.Button, onClickLabel = edit) { onEdit(index) } else Modifier)
            .then(if (first) Modifier else Modifier.semantics { contentDescription = description })
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (first) {
            Text(source, style = MaterialTheme.typography.labelSmall, color = tint)
            Text(course.name, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(time, style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = tint)
            if (occurrence.location.isNotBlank()) {
                Text(occurrence.location, style = MaterialTheme.typography.bodySmall, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (conflict) DawnStatusPill(conflictLabel, scheme.errorContainer, scheme.onErrorContainer)
        }
    }
}

/** 编辑草稿课程的基本信息、节次与周次，仍允许分次补全未填字段。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportCourseEditor(course: ParsedCourse, onDismiss: () -> Unit, onSave: (ParsedCourse) -> Unit) {
    var name by remember(course) { mutableStateOf(course.name) }
    var teacher by remember(course) { mutableStateOf(course.teacher) }
    var location by remember(course) { mutableStateOf(course.location) }
    var day by remember(course) { mutableStateOf(course.dayOfWeek.takeIf { it > 0 }?.toString().orEmpty()) }
    var start by remember(course) { mutableStateOf(course.startSection.takeIf { it > 0 }?.toString().orEmpty()) }
    var duration by remember(course) { mutableStateOf(course.duration.takeIf { it > 0 }?.toString().orEmpty()) }
    var startWeek by remember(course) { mutableStateOf(course.startWeek.takeIf { it > 0 }?.toString().orEmpty()) }
    var endWeek by remember(course) { mutableStateOf(course.endWeek.takeIf { it > 0 }?.toString().orEmpty()) }
    var weekType by remember(course) { mutableIntStateOf(course.weekType) }
    val draft = course.copy(
        name = name.trim(), teacher = teacher.trim(), location = location.trim(),
        dayOfWeek = day.toIntOrNull() ?: 0, startSection = start.toIntOrNull() ?: 0,
        duration = duration.toIntOrNull() ?: 0, startWeek = startWeek.toIntOrNull() ?: 0,
        endWeek = endWeek.toIntOrNull() ?: 0, weekType = weekType,
    )
    // 此入口没有目标学期信息，使用通用上限提示；最终仍由检查页按实际周数及节数验证。
    val problems = draft.toDomainCourse().importProblems(MAX_WEEKS, MAX_SECTIONS)
    val weekTypes = listOf(Course.WEEK_TYPE_ALL, Course.WEEK_TYPE_ODD, Course.WEEK_TYPE_EVEN)
    val weekLabels = listOf(
        stringResource(R.string.review_v2_every_week), stringResource(R.string.review_v2_odd_weeks),
        stringResource(R.string.review_v2_even_weeks),
    )
    DawnActionDialog(
        title = stringResource(R.string.review_v2_edit),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        actions = { enabled ->
            TextButton(onClick = onDismiss, enabled = enabled) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
            Button(onClick = { onSave(draft) }, enabled = enabled) { Text(stringResource(R.string.review_v2_save_draft)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ImportFormHeading(R.string.review_v2_basic)
            ImportEditField(R.string.review_v2_name, name, Modifier.fillMaxWidth()) { name = it }
            ImportEditGroup(
                { field -> ImportEditField(R.string.review_v2_location, location, field) { location = it } },
                { field -> ImportEditField(R.string.review_v2_teacher, teacher, field) { teacher = it } },
            )
            ImportFormHeading(R.string.review_v2_periods)
            ImportEditField(R.string.review_v2_weekday, day, Modifier.fillMaxWidth(), numeric = true) { day = it }
            ImportEditGroup(
                { field -> ImportEditField(R.string.review_v2_first_period, start, field, numeric = true) { start = it } },
                { field -> ImportEditField(R.string.review_v2_duration, duration, field, numeric = true) { duration = it } },
            )
            ImportFormHeading(R.string.review_v2_weeks)
            ImportEditGroup(
                { field -> ImportEditField(R.string.review_v2_first_week, startWeek, field, numeric = true) { startWeek = it } },
                { field -> ImportEditField(R.string.review_v2_last_week, endWeek, field, numeric = true) { endWeek = it } },
            )
            if (weekType in weekTypes) {
                DawnSegmentedControl(weekTypes, weekTypes.indexOf(weekType), { weekLabels[weekTypes.indexOf(it)] }, { _, type -> weekType = type })
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    weekTypes.forEachIndexed { index, type ->
                        FilterChip(selected = false, onClick = { weekType = type }, label = { Text(weekLabels[index]) })
                    }
                }
            }
            if (problems.isNotEmpty()) {
                Text(
                    stringResource(R.string.review_v2_draft_problems, problems.map { importProblemLabel(it) }.joinToString(" · ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** 紧凑布局在极窄屏幕或较大字体下回退到单列。 */
@Composable
private fun ImportEditGroup(vararg fields: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        if (maxWidth < 240.dp * fontScale.coerceAtLeast(1f)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                fields.forEach { it(Modifier.fillMaxWidth()) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fields.forEach { it(Modifier.weight(1f)) }
            }
        }
    }
}

/** 编辑字段继续使用原始长度与数字输入规则。 */
@Composable
private fun ImportEditField(
    label: Int,
    value: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    onValue: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { input -> onValue(if (numeric) input.filter(Char::isDigit).take(3) else input.take(300)) },
        modifier = modifier,
        label = { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
    )
}

/** 复用现有业务校验结果，在课程表单和列表中使用同一组字段译名。 */
@Composable
internal fun importProblemLabel(problem: String): String {
    val label = when (problem) {
        "课程名" -> R.string.review_v2_name
        "星期" -> R.string.review_v2_problem_day
        "节次" -> R.string.review_v2_problem_periods
        "周次" -> R.string.review_v2_problem_weeks
        "单双周" -> R.string.review_v2_problem_week_type
        else -> return problem
    }
    return stringResource(label)
}

/** 分组标题不占用额外卡片内边距。 */
@Composable
private fun ImportFormHeading(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
}

/** 核对事务返回的真实差异。合并允许逐条勾选，替换必须再次明确确认。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportChangesDialog(
    preview: ImportChangePreview,
    target: String,
    onDismiss: () -> Unit,
    onConfirm: (Set<Int>) -> Unit,
    allowSelection: Boolean = preview.mode == ImportApplyMode.MERGE,
) {
    var selected by remember(preview) { mutableStateOf(initialImportSelection(preview.changes)) }
    val (additions, removals) = remember(preview) { preview.changes.partition { it.after != null } }
    val toggle: (Int, Boolean) -> Unit = { id, checked -> selected = if (checked) selected + id else selected - id }
    val replace = preview.mode == ImportApplyMode.REPLACE
    val added = preview.changes.count { it.before == null && it.id in selected }
    val removed = preview.changes.count { it.after == null && it.id in selected }
    val updated = selected.size - added - removed
    val reduced = LocalReducedMotion.current
    val scheme = MaterialTheme.colorScheme
    val title = when {
        replace && allowSelection -> R.string.review_v2_sync_title
        replace -> R.string.review_v2_replace_title
        else -> R.string.review_v2_merge_title
    }
    val submit = when {
        replace && allowSelection -> R.string.review_v2_apply_changes
        replace -> R.string.review_v2_replace
        else -> R.string.review_v2_merge
    }

    DawnActionDialog(
        title = stringResource(title),
        subtitle = target.takeIf(String::isNotBlank),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        scrollContent = false,
        actions = { enabled ->
            TextButton(onClick = onDismiss, enabled = enabled) { Text(stringResource(R.string.review_v2_return)) }
            Button(
                onClick = { if (selected.isNotEmpty()) onConfirm(selected) },
                enabled = enabled && selected.isNotEmpty(),
                colors = if (removed > 0) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
                else ButtonDefaults.buttonColors(),
            ) { Text(stringResource(submit)) }
        },
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "summary") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DawnStatusPill(stringResource(R.string.review_v2_added_count, added), scheme.primaryContainer, scheme.onPrimaryContainer)
                    DawnStatusPill(stringResource(R.string.review_v2_updated_count, updated), scheme.secondaryContainer, scheme.onSecondaryContainer)
                    DawnStatusPill(stringResource(R.string.review_v2_removed_count, removed), scheme.errorContainer, scheme.onErrorContainer)
                }
            }
            items(additions, key = { it.id }) { change ->
                ImportChangeRow(change, change.id in selected, allowSelection, if (reduced) Modifier else Modifier.animateItem()) {
                    toggle(change.id, it)
                }
            }
            if (removals.isNotEmpty()) {
                item(key = "remove_note") {
                    Text(stringResource(R.string.review_v2_confirm_each_removal), style = MaterialTheme.typography.labelLarge, color = scheme.error)
                }
                items(removals, key = { it.id }) { change ->
                    ImportChangeRow(change, change.id in selected, true, if (reduced) Modifier else Modifier.animateItem()) {
                        toggle(change.id, it)
                    }
                }
            }
        }
    }
}

/** 变更行只传回原差异 ID，整行和复选框提供一个可访问的选中动作。 */
@Composable
private fun ImportChangeRow(
    change: ImportCourseChange,
    checked: Boolean,
    selectable: Boolean,
    modifier: Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    val course = change.after ?: change.before ?: return
    val scheme = MaterialTheme.colorScheme
    val removing = change.after == null
    val adding = change.before == null
    val label = when {
        removing -> R.string.review_v2_removed
        adding -> R.string.review_v2_added
        else -> R.string.review_v2_updated
    }
    val (container, content) = when {
        removing -> scheme.errorContainer to scheme.onErrorContainer
        adding -> scheme.primaryContainer to scheme.onPrimaryContainer
        else -> scheme.secondaryContainer to scheme.onSecondaryContainer
    }
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
    Surface(
        modifier = modifier.fillMaxWidth().clip(shape)
            .then(if (selectable) Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange) else Modifier),
        shape = shape,
        color = rememberDawnSurfacePalette().cardBackground,
        border = dawnCardBorder(),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectable) Checkbox(checked, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DawnStatusPill(stringResource(label), container, content)
                Text(course.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(
                        R.string.review_v2_change_schedule, weekdayLabel(course.dayOfWeek),
                        course.startSection, course.startWeek, course.endWeek,
                    ),
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 星期与投影日期使用同一套周一至周日的顺序。 */
@Composable
private fun weekdayLabel(day: Int): String =
    androidx.compose.ui.res.stringArrayResource(R.array.review_v2_weekdays).getOrNull(day - 1).orEmpty()
