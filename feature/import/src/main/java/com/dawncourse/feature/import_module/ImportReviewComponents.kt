package com.dawncourse.feature.import_module

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.feature.import_module.model.ParsedCourse
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/** 按实际发生日显示课次，课程块时间来自各日本身的作息和调课。 */
@Composable
internal fun ImportWeekGrid(
    projection: ImportReviewProjection,
    weeks: Int,
    sectionCount: Int,
    zoneId: ZoneId,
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
    val weekStart = selectedWeek.takeIf { it in weekStarts } ?: firstDate
    val weekIndex = weekStarts.indexOf(weekStart)
    val week = ChronoUnit.DAYS.between(firstDate, weekStart) / 7 + 1
    val dates = (0L..6L).map { weekStart.plusDays(it) }
    val timeFormat = remember(zoneId) { DateTimeFormatter.ofPattern("HH:mm").withZone(zoneId) }
    val cells = remember(projection, weekStart, sectionCount) {
        projection.lessons.filter { it.occurrence.actualDate in weekStart..dates.last() }.flatMap { lesson ->
                val course = lesson.occurrence.course
                val end = (course.startSection.toLong() + course.duration - 1).coerceAtMost(sectionCount.toLong()).toInt()
                if (course.startSection < 1) emptyList()
                else (course.startSection..end).map { section -> (section to lesson.occurrence.actualDate) to lesson }
            }.groupBy({ it.first }, { it.second })
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { selectedWeek = weekStarts[weekIndex - 1] }, enabled = weekIndex > 0) { Text("上周") }
            Text(
                if (week in 1..weeks.toLong()) "第 $week / $weeks 周" else "学期外安排",
                style = MaterialTheme.typography.titleSmall,
            )
            TextButton(
                onClick = { selectedWeek = weekStarts[weekIndex + 1] },
                enabled = weekIndex < weekStarts.lastIndex,
            ) { Text("下周") }
        }
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Row {
                ImportGridCell("节次", 72)
                dates.forEach { date ->
                    ImportGridCell("${weekdays[date.dayOfWeek.value - 1]}\n${date.monthValue}/${date.dayOfMonth}", 108)
                }
            }
            (1..sectionCount).forEach { section ->
                Row {
                    ImportGridCell("第 $section 节", 72)
                    for (date in dates) {
                        Column(
                            Modifier.width(108.dp).heightIn(min = 48.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(3.dp),
                        ) {
                            val lessons = cells[section to date].orEmpty()
                            lessons.take(4).forEach { (index, occurrence) ->
                                val label = if (index == null) "原课" else "草稿"
                                val start = occurrence.startAt
                                val end = occurrence.endAt
                                val time = if (start == null || end == null) "时间待配置"
                                    else "${timeFormat.format(start)}–${timeFormat.format(end)}"
                                Text(
                                    "$label · ${occurrence.course.name}\n$time" +
                                        occurrence.location.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty(),
                                    modifier = Modifier.fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceContainer)
                                        .then(if (index != null) Modifier.clickable { onEdit(index) } else Modifier)
                                        .padding(3.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 4,
                                )
                            }
                            if (lessons.size > 4) Text(
                                "另有 ${lessons.size - 4} 项",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportGridCell(label: String, width: Int) {
    Text(
        label,
        modifier = Modifier.width(width.dp).heightIn(min = 30.dp)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(4.dp),
        style = MaterialTheme.typography.labelSmall,
    )
}

/** 编辑草稿课程的基本信息、节次与周次。 */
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑课程") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ImportEditField("课程名", name) { name = it }
                ImportEditField("教师（选填）", teacher) { teacher = it }
                ImportEditField("地点（选填）", location) { location = it }
                ImportEditField("星期（1–7）", day, numeric = true) { day = it }
                ImportEditField("开始节次", start, numeric = true) { start = it }
                ImportEditField("持续节数", duration, numeric = true) { duration = it }
                ImportEditField("开始周", startWeek, numeric = true) { startWeek = it }
                ImportEditField("结束周", endWeek, numeric = true) { endWeek = it }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("每周", "单周", "双周").forEachIndexed { index, label ->
                        FilterChip(weekType == index, onClick = { weekType = index }, label = { Text(label) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(course.copy(
                    name = name.trim(), teacher = teacher.trim(), location = location.trim(),
                    dayOfWeek = day.toIntOrNull() ?: 0, startSection = start.toIntOrNull() ?: 0,
                    duration = duration.toIntOrNull() ?: 0, startWeek = startWeek.toIntOrNull() ?: 0,
                    endWeek = endWeek.toIntOrNull() ?: 0, weekType = weekType,
                ))
            }) { Text("保存草稿") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ImportEditField(label: String, value: String, numeric: Boolean = false, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { input -> onValue(if (numeric) input.filter(Char::isDigit).take(3) else input.take(300)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
    )
}

/** 核对事务返回的真实差异。合并允许逐条勾选，替换必须再次明确确认。 */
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (replace && allowSelection) "确认同步差异" else if (replace) "确认替换课程" else "确认合并课程") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$target\n新增 $added 项 · 移除 $removed 项 · 更新 $updated 项")
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(additions, key = { it.id }) { change ->
                        ImportChangeRow(change, change.id in selected, allowSelection) { toggle(change.id, it) }
                    }
                    if (removals.isNotEmpty()) {
                        item {
                            Text(
                                "移除原记录需逐条确认",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(removals, key = { it.id }) { change ->
                            ImportChangeRow(change, change.id in selected, true) { toggle(change.id, it) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(selected) }, enabled = selected.isNotEmpty()) {
            Text(if (replace && allowSelection) "应用所选变更" else if (replace) "确认替换" else "确认合并")
        } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回检查") } },
    )
}

/** 显示事务计划中的一条明确变更。 */
@Composable
private fun ImportChangeRow(
    change: ImportCourseChange,
    checked: Boolean,
    selectable: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val course = change.after ?: change.before ?: return
    val label = when {
        change.after == null -> "移除"
        change.before == null -> "新增"
        else -> "更新"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (selectable) Checkbox(checked, onCheckedChange = onCheckedChange)
        Text(
            "$label · ${course.name}\n${weekdays.getOrNull(course.dayOfWeek - 1).orEmpty()} " +
                "第 ${course.startSection} 节起 · ${course.startWeek}–${course.endWeek} 周",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
