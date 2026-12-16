package com.dawncourse.feature.timetable

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.EditCalendar
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ShortText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.*
import com.dawncourse.core.ui.util.CourseColorUtils

/**
 * 课程详情底部弹窗
 *
 * 显示课程的详细信息，提供编辑和删除操作入口。
 * 使用 Material 3 ModalBottomSheet 实现。
 *
 * @param course 课程数据
 * @param onDismissRequest 关闭弹窗回调
 * @param onEditClick 编辑按钮点击回调
 * @param onRescheduleClick 调课按钮点击回调
 * @param onUndoRescheduleClick 撤销调课按钮点击回调
 * @param onDeleteClick 删除按钮点击回调
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CourseDetailSheet(
    course: Course,
    onDismissRequest: () -> Unit,
    onEditClick: () -> Unit,
    onRescheduleClick: () -> Unit,
    onUndoRescheduleClick: () -> Unit,
    onDeleteClick: () -> Unit,
    occurrence: com.dawncourse.core.domain.model.CourseOccurrence? = null,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    readOnly: Boolean = false,
    onSaveShortName: ((String) -> Unit)? = null,
    onFollowCourse: (() -> Unit)? = null,
    onOpenOccurrenceAdjustments: (() -> Unit)? = null,
) {
    val settings = LocalAppSettings.current
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    // 实际课次可被改期、换教室或补课，其课程快照和发生信息优先于常规课表。
    val displayedCourse = occurrence?.course ?: course
    val colorKey = CourseColorUtils.getCourseColor(displayedCourse)
    val dark = scheme.background.luminance() < 0.5f
    val palette = remember(colorKey, dark) {
        CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(colorKey), dark)
    }
    val savedShortName = settings.courseShortNames[course.id].orEmpty()
    var editingShortName by remember(course.id, readOnly, onSaveShortName != null) {
        mutableStateOf<String?>(null)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(
            topStart = DawnDesignTokens.RadiusSheet, topEnd = DawnDesignTokens.RadiusSheet,
        ),
        sheetMaxWidth = 600.dp,
        containerColor = surfaces.pageBackground,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(width = 6.dp, height = 32.dp).background(palette.accent, CircleShape))
                    Text(
                        displayedCourse.name,
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall.tabularNumbers(),
                    )
                    IconButton(onClick = onDismissRequest) {
                        Icon(Icons.Rounded.Close, stringResource(CoreUiR.string.dawn_close))
                    }
                }
                if (savedShortName.isNotBlank() || displayedCourse.isModified) {
                    FlowRow(
                        modifier = Modifier.padding(start = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (savedShortName.isNotBlank()) {
                            DawnStatusPill(
                                stringResource(R.string.course_v2_short_badge, savedShortName),
                                scheme.secondaryContainer, scheme.onSecondaryContainer,
                            )
                        }
                        if (displayedCourse.isModified) {
                            DawnStatusPill(
                                stringResource(R.string.course_v2_rescheduled),
                                scheme.errorContainer, scheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            // 常规详情仍显示节次和全程周次，实际课次只使用解析后的教学周与作息。
            val startIndex = displayedCourse.startSection - 1
            val endIndex = startIndex + displayedCourse.duration - 1
            val time = if (occurrence != null) {
                stringResource(
                    R.string.course_v2_date_value, occurrence.actualDate.toString(),
                    occurrenceTimeText(occurrence, zone)
                        ?: stringResource(R.string.timetable_time_pending, displayedCourse.startSection),
                )
            } else {
                val weekday = stringArrayResource(R.array.timetable_weekdays)
                    .getOrNull(displayedCourse.dayOfWeek - 1).orEmpty()
                val sections = stringResource(
                    R.string.course_v2_day_periods, weekday, displayedCourse.startSection, endIndex + 1,
                )
                if (startIndex in settings.sectionTimes.indices && endIndex in startIndex..settings.sectionTimes.lastIndex) {
                    stringResource(
                        R.string.course_v2_period_clock, sections,
                        settings.sectionTimes[startIndex].startTime, settings.sectionTimes[endIndex].endTime,
                    )
                } else sections
            }
            val weeks = if (occurrence != null) {
                if (occurrence.teachingWeek > 0) {
                    stringResource(R.string.timetable_week_number, occurrence.teachingWeek)
                } else {
                    stringResource(R.string.course_v2_before_teaching_weeks)
                }
            } else {
                val range = stringResource(
                    R.string.course_v2_week_range, displayedCourse.startWeek, displayedCourse.endWeek,
                )
                val pattern = when (displayedCourse.weekType) {
                    Course.WEEK_TYPE_ALL -> R.string.course_v2_all_weeks
                    Course.WEEK_TYPE_ODD -> R.string.course_v2_odd
                    Course.WEEK_TYPE_EVEN -> R.string.course_v2_even
                    else -> null
                }
                if (pattern == null) range else stringResource(
                    R.string.course_v2_week_pattern, range, stringResource(pattern),
                )
            }
            val location = occurrence?.location ?: displayedCourse.location
            val teacher = remember(displayedCourse.teacher) { cleanTeacherText(displayedCourse.teacher) }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
                color = surfaces.cardBackground,
                border = dawnCardBorder(),
            ) {
                Column {
                    CourseDetailItem(Icons.Rounded.Schedule, R.string.course_v2_time, time, palette.accent)
                    if (location.isNotEmpty()) {
                        DetailDivider()
                        CourseDetailItem(Icons.Rounded.Place, R.string.course_v2_location, location, palette.accent)
                    }
                    if (teacher.isNotEmpty()) {
                        DetailDivider()
                        CourseDetailItem(Icons.Rounded.Person, R.string.course_v2_teacher, teacher, palette.accent)
                    }
                    DetailDivider()
                    CourseDetailItem(Icons.Rounded.DateRange, R.string.course_v2_weeks, weeks, palette.accent)
                    if (displayedCourse.note.isNotEmpty()) {
                        DetailDivider()
                        CourseDetailItem(Icons.Rounded.Info, R.string.course_v2_note, displayedCourse.note, scheme.tertiary)
                    }
                }
            }

            // 只读入口共同约束快捷操作、主操作及简称编辑弹窗。
            if (!readOnly) {
                if (onSaveShortName != null || onFollowCourse != null || onOpenOccurrenceAdjustments != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onSaveShortName != null) {
                            DetailActionChip(Icons.Rounded.ShortText, R.string.course_v2_set_short) {
                                editingShortName = savedShortName
                            }
                        }
                        if (onFollowCourse != null) {
                            DetailActionChip(Icons.Rounded.NotificationsActive, R.string.course_v2_follow, onFollowCourse)
                        }
                        if (onOpenOccurrenceAdjustments != null) {
                            DetailActionChip(Icons.Rounded.EditCalendar, R.string.timetable_adjust_occurrence, onOpenOccurrenceAdjustments)
                        }
                    }
                }
                DetailActions(course.isModified, onEditClick, onRescheduleClick, onUndoRescheduleClick, onDeleteClick)
            }
        }
    }

    val draftShortName = editingShortName
    if (!readOnly && draftShortName != null && onSaveShortName != null) {
        val close = { editingShortName = null }
        DawnActionDialog(
            title = stringResource(R.string.course_v2_short_title),
            onDismissRequest = close,
            onClose = close,
            actions = { available ->
                TextButton(onClick = close, enabled = available) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
                Button(
                    enabled = available,
                    onClick = {
                        editingShortName?.let { onSaveShortName(it.trim()) }
                        close()
                    },
                ) { Text(stringResource(R.string.course_v2_save)) }
            },
        ) {
            OutlinedTextField(
                value = draftShortName,
                onValueChange = { editingShortName = it },
                label = { Text(stringResource(R.string.course_v2_short_name)) },
                supportingText = { Text(stringResource(R.string.course_v2_short_help)) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                singleLine = true,
            )
        }
    }
}

/** 快捷操作的图标辅助识别，读屏直接朗读按钮文案。 */
@Composable
private fun DetailActionChip(icon: ImageVector, label: Int, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(label)) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.pressScale(interaction),
        interactionSource = interaction,
    )
}

/** 调课与编辑同排，删除单列放置，长标签可自然增高。 */
@Composable
private fun DetailActions(
    modified: Boolean,
    onEdit: () -> Unit,
    onReschedule: () -> Unit,
    onUndoReschedule: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val editInteraction = remember { MutableInteractionSource() }
    val rescheduleInteraction = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(
                onClick = if (modified) onUndoReschedule else onReschedule,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().pressScale(rescheduleInteraction),
                interactionSource = rescheduleInteraction,
                colors = if (modified) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = scheme.tertiaryContainer, contentColor = scheme.onTertiaryContainer,
                    )
                } else ButtonDefaults.filledTonalButtonColors(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(if (modified) R.string.timetable_undo_reschedule_course else R.string.timetable_reschedule_course),
                    textAlign = TextAlign.Center,
                )
            }
            Button(
                onClick = onEdit,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().pressScale(editInteraction),
                interactionSource = editInteraction,
                elevation = null,
            ) { Text(stringResource(R.string.timetable_edit)) }
        }
        OutlinedButton(
            onClick = onDelete,
            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
            border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.35f)),
        ) { Text(stringResource(R.string.course_v2_delete)) }
    }
}

/** 保留单时段与多时段的删除选择，包括同一时段内的重复记录。 */
@Composable
fun DeleteConfirmationDialog(
    coursesToDelete: List<Course>,
    targetCourse: Course,
    onConfirmDelete: (List<Course>) -> Unit,
    onDismiss: () -> Unit,
) {
    val distinctTimeSlots = remember(coursesToDelete) {
        coursesToDelete.distinctBy { Triple(it.dayOfWeek, it.startSection, it.duration) }
    }
    val isMultiple = distinctTimeSlots.size > 1
    val scheme = MaterialTheme.colorScheme
    val destructive = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)

    DawnActionDialog(
        title = stringResource(R.string.course_v2_delete_title),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        actions = { available ->
            TextButton(onClick = onDismiss, enabled = available) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
            if (!isMultiple) {
                Button(onClick = { onConfirmDelete(coursesToDelete) }, enabled = available, colors = destructive) {
                    Text(stringResource(R.string.course_v2_delete))
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (isMultiple) stringResource(R.string.course_v2_delete_choice, distinctTimeSlots.size)
                else stringResource(R.string.course_v2_delete_single, targetCourse.name),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            )
            if (isMultiple) {
                FilledTonalButton(
                    onClick = {
                        val duplicates = coursesToDelete.filter {
                            it.dayOfWeek == targetCourse.dayOfWeek &&
                                it.startSection == targetCourse.startSection && it.duration == targetCourse.duration
                        }
                        onConfirmDelete(duplicates)
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.course_v2_delete_slot)) }
                Button(
                    onClick = { onConfirmDelete(coursesToDelete) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = destructive,
                ) {
                    Text(
                        stringResource(R.string.course_v2_delete_all, distinctTimeSlots.size),
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    )
                }
            }
        }
    }
}

/** 信息行图标与文本分别呈现，数值使用等宽字形。 */
@Composable
private fun CourseDetailItem(icon: ImageVector, label: Int, value: String, tint: Color) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).background(tint.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(label), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge.tabularNumbers())
        }
    }
}

/** 分割线从图标列之后开始。 */
@Composable
private fun DetailDivider() {
    HorizontalDivider(Modifier.padding(start = 64.dp, end = 16.dp), color = rememberDawnSurfacePalette().divider)
}

/** 清除教务系统附带的教师字段前缀及尾部元数据。 */
private fun cleanTeacherText(raw: String): String {
    if (raw.isBlank()) return ""
    var cleaned = raw.replace(Regex("\\s+"), " ").trim()
    cleaned = cleaned.replace(Regex("^(教师|任课教师)\\s*[:：]?\\s*"), "")
    val stopRegex = Regex("(教学班组成|教学班|考核方式|课程学时组成|课程学时|课程性质|课程属性|课程类别|课程类型|选课备注|备注|人数|班级组成|班级|课序号|课程号|课程代码|开课单位|上课对象|授课对象|授课形式)")
    val match = stopRegex.find(cleaned)
    if (match != null && match.range.first > 0) {
        cleaned = cleaned.substring(0, match.range.first).trim()
    }
    cleaned = cleaned.trimEnd { it == '，' || it == ',' || it == ';' || it == '；' || it == '/' }
    return cleaned
}
