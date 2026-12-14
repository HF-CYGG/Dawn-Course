package com.dawncourse.feature.timetable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import java.time.LocalDate
import java.time.ZoneId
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
    var kind by remember { mutableStateOf<CourseAdjustmentKind?>(null) }
    val operation = kind
    val occurrence = selected
    if (operation != null) {
        val currentRule = remember(operation, occurrence?.id) { occurrence?.let(policy::adjustmentFor) }
        CourseAdjustmentForm(
            course, occurrence, currentRule, operation, today,
            onDismiss = { kind = null },
            onSubmit = { request, result ->
                onSubmit(request) { failure ->
                    result(failure)
                    if (failure == null) onDismiss()
                }
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("课次调整") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(course.name, style = MaterialTheme.typography.titleSmall)
                if (occurrence != null) {
                    Text(occurrenceLabel(occurrence, zone))
                }
                TextButton(onClick = { selecting = !selecting }) {
                    Text(if (selecting) "收起课次" else "选择其他课次")
                }
                if (selecting) {
                    if (occurrences.isEmpty()) Text("当前没有可选择的课次")
                    occurrences.forEach { choice ->
                        TextButton(onClick = {
                            selected = choice
                            selecting = false
                        }) { Text(occurrenceLabel(choice, zone)) }
                    }
                } else if (occurrence != null) {
                    listOf(CourseAdjustmentKind.STOP, CourseAdjustmentKind.ROOM, CourseAdjustmentKind.MOVE)
                        .forEach { option ->
                            TextButton(onClick = { kind = option }) { Text(option.title) }
                        }
                }
                TextButton(onClick = { kind = CourseAdjustmentKind.ADD }) { Text(CourseAdjustmentKind.ADD.title) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
internal fun QuickMakeupDialog(
    date: LocalDate,
    section: Int,
    sectionTime: SectionTime?,
    courses: List<Course>,
    onDismiss: () -> Unit,
    onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
) {
    var selectedId by remember { mutableStateOf<Long?>(null) }
    val course = courses.firstOrNull { it.id == selectedId }
    if (course != null) {
        CourseAdjustmentForm(
            course, null, null, CourseAdjustmentKind.ADD, date,
            fixedDate = date,
            sectionTime = sectionTime,
            onDismiss = { selectedId = null },
            onSubmit = { request, result ->
                onSubmit(request) { failure ->
                    result(failure)
                    if (failure == null) onDismiss()
                }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安排单次补课") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text("$date · 第 ${section} 节")
                if (courses.isEmpty()) {
                    Text("请先用课表顶部的添加按钮建立课程，再回来安排这天的补课。")
                } else {
                    Text("选择一门课程，在这一天单独补课。")
                    courses.forEach { choice ->
                        TextButton(onClick = { selectedId = choice.id }) {
                            Text(listOf(choice.name, choice.teacher, choice.location).filter(String::isNotBlank).joinToString(" · "))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 可编辑日期和可选时钟，校验或提交失败时表单保持打开。 */
@Composable
private fun CourseAdjustmentForm(
    course: Course,
    source: CourseOccurrence?,
    currentRule: CourseOccurrenceOverride?,
    operation: CourseAdjustmentKind,
    today: LocalDate,
    fixedDate: LocalDate? = null,
    sectionTime: SectionTime? = null,
    onDismiss: () -> Unit,
    onSubmit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
) {
    val useDate = operation == CourseAdjustmentKind.MOVE || operation == CourseAdjustmentKind.ADD
    val useLocation = operation == CourseAdjustmentKind.ROOM || operation == CourseAdjustmentKind.ADD
    val clock = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var date by remember {
        mutableStateOf((if (operation == CourseAdjustmentKind.ADD) today else source?.actualDate ?: today).toString())
    }
    var location by remember {
        mutableStateOf(if (operation == CourseAdjustmentKind.ROOM) source?.location.orEmpty() else "")
    }
    var start by remember {
        mutableStateOf(
            sectionTime?.startTime?.let(::parseSectionClock)?.format(clock)
                ?: currentRule?.startTime?.format(clock).takeIf { operation == CourseAdjustmentKind.MOVE }.orEmpty(),
        )
    }
    var end by remember {
        mutableStateOf(
            sectionTime?.endTime?.let { value ->
                if (value.trim() == "24:00") "00:00" else parseSectionClock(value)?.format(clock)
            } ?: currentRule?.endTime?.format(clock).takeIf { operation == CourseAdjustmentKind.MOVE }.orEmpty(),
        )
    }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(operation.title) },
        text = {
            Column(
                Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (operation == CourseAdjustmentKind.STOP) Text("停上 ${source?.actualDate} 的「${course.name}」？")
                if (useDate) {
                    if (fixedDate != null) Text("${course.name} · $fixedDate")
                    else AdjustmentField(date, { date = it }, "上课日期（YYYY-MM-DD）", saving)
                    val clockLabel = if (fixedDate == null) "HH:mm，可留空" else "HH:mm"
                    AdjustmentField(start, { start = it }, "开始时间（$clockLabel）", saving)
                    AdjustmentField(end, { end = it }, "结束时间（$clockLabel）", saving)
                    Text(
                        if (fixedDate == null) "时间同时留空时沿用当日作息。结束早于开始表示次日下课。"
                        else "结束早于开始表示次日下课。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (useLocation) {
                    AdjustmentField(
                        location, { location = it },
                        if (operation == CourseAdjustmentKind.ADD) "教室（留空沿用原教室）" else "教室（留空清除该课次教室）",
                        saving,
                    )
                }
                if (saving) Text("正在保存")
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = submit@{
                val target = fixedDate ?: if (useDate) parseAdjustmentDate(date) else source?.actualDate
                if (target == null) {
                    message = "请输入有效日期，例如 2026-12-14"
                    return@submit
                }
                val times = if (useDate) parseAdjustmentTimes(start, end) else null to null
                if (times == null || (fixedDate != null && times.first == null)) {
                    message = if (fixedDate == null) "请输入不同的开始和结束时间，例如 08:00 与 09:45，或同时留空"
                        else "请填写补课的开始和结束时间，例如 08:00 与 09:45"
                    return@submit
                }
                saving = true
                message = null
                onSubmit(
                    CourseAdjustmentRequest(
                        operation, course, source, currentRule, target,
                        location = if (operation == CourseAdjustmentKind.ROOM) location.trim()
                            else location.trim().takeIf(String::isNotEmpty),
                        start = times.first, end = times.second,
                    ),
                ) { failure -> saving = false; message = failure }
            }) { Text(if (operation == CourseAdjustmentKind.STOP) "确认停课" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("返回") } },
    )
}

@Composable
private fun AdjustmentField(value: String, change: (String) -> Unit, label: String, saving: Boolean) {
    OutlinedTextField(
        value = value, onValueChange = change, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, enabled = !saving, singleLine = true,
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
    AlertDialog(
        onDismissRequest = { if (!saving) { if (record == null) onDismiss() else confirmation = null } },
        title = { Text(if (record == null) "课次调整记录" else "撤销这条调整？") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (record != null) {
                    Text(adjustmentLabel(record, courses))
                } else {
                    if (records.isEmpty()) Text("暂无单次课次调整")
                    records.sortedBy { it.actualDate }.forEach { item ->
                        Text(adjustmentLabel(item, courses))
                        TextButton(onClick = { confirmation = item; message = null }) {
                            Text(if (item.additional && item.cancelled) "恢复补课" else "撤销这条")
                        }
                    }
                }
                if (saving) Text("正在撤销")
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (record == null) {
                TextButton(onClick = onDismiss) { Text("关闭") }
            } else {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    message = null
                    onUndo(record) { failure ->
                        saving = false
                        message = failure
                        if (failure == null) confirmation = null
                    }
                }) { Text(if (record.additional && record.cancelled) "确认恢复补课" else "确认撤销") }
            }
        },
        dismissButton = if (record == null) null else {
            { TextButton(enabled = !saving, onClick = { confirmation = null; message = null }) { Text("返回") } }
        },
    )
}

private fun adjustmentLabel(record: CourseOccurrenceOverride, courses: List<Course>): String {
    val course = courses.firstOrNull { it.id == record.courseId }?.name ?: "已移除的课程"
    val kind = when {
        record.sourceVariant != null && record.cancelled -> "副本停课"
        record.sourceVariant != null -> "副本调整"
        record.additional && record.cancelled -> "补课停课"
        record.additional -> "补课"
        record.cancelled -> "停课"
        record.actualDate != record.originalDate -> "改期"
        else -> "本次调整"
    }
    val date = if (record.additional || record.originalDate == record.actualDate) record.actualDate.toString()
        else "${record.originalDate} → ${record.actualDate}"
    val copyDate = record.sourceVariant?.removePrefix("day-")?.let { "副本来源 $it" }
    val time = if (record.startTime != null && record.endTime != null) "${record.startTime}–${record.endTime}" else null
    return listOfNotNull(kind, course, date, copyDate, time, record.location?.takeIf(String::isNotBlank)).joinToString(" · ")
}

private fun occurrenceLabel(occurrence: CourseOccurrence, zone: ZoneId): String =
    listOfNotNull(
        occurrence.actualDate.toString(),
        occurrenceTimeText(occurrence, zone),
        occurrence.location.takeIf(String::isNotBlank),
        when {
            occurrence.id.variant?.startsWith("day-") == true ->
                "副本 " + occurrence.id.variant.orEmpty().removePrefix("day-")
            occurrence.id.variant?.startsWith("extra-") == true -> "补课"
            occurrence.id.originalDate != occurrence.actualDate -> "原日期 ${occurrence.id.originalDate}"
            else -> null
        },
    ).joinToString(" · ")

