package com.dawncourse.feature.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.feedback.DawnCourseSheet
import com.dawncourse.core.ui.theme.*
import com.dawncourse.core.ui.util.CourseColorUtils
import java.time.ZoneId

/**
 * 课程详情底部弹窗
 *
 * 显示课程的详细信息，提供编辑和删除操作入口。
 * 由课表贴底窗口承载标题和可滚动正文。
 *
 * @param course 课程数据
 * @param onDismissRequest 关闭弹窗回调
 * @param onEditClick 编辑按钮点击回调
 * @param onRescheduleClick 调课按钮点击回调
 * @param onUndoRescheduleClick 保留只读调用方的既有签名
 * @param onDeleteClick 删除按钮点击回调
 * @param onCloseIntentChanged 可选的关闭意图回调，接受时为 true，回弹或取消时为 false。
 */
@Composable
@Suppress("UNUSED_PARAMETER")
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
    onCloseIntentChanged: ((Boolean) -> Unit)? = null,
) {
    val displayedCourse = occurrence?.course ?: course
    val summary = courseDetailSummary(displayedCourse, occurrence, zone)
    DawnCourseSheet(
        onDismissRequest = onDismissRequest,
        title = displayedCourse.name,
        onCloseIntentChanged = onCloseIntentChanged,
        leading = { CourseDetailColorMark(displayedCourse) },
        header = { Spacer(Modifier.height(8.dp)) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CourseDetailContent(course, displayedCourse, occurrence, summary, onFollowCourse.takeUnless { readOnly })
        }
        if (!readOnly) {
            Spacer(Modifier.height(16.dp))
            CourseDetailActions(onEditClick, onRescheduleClick, onDeleteClick)
        }
    }
}

/** 详情页标题使用课程色，和周表及今日卡片保持识别一致。 */
@Composable
internal fun CourseDetailColorMark(course: Course) {
    val colorKey = CourseColorUtils.getCourseColor(course)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accent = remember(colorKey, dark) {
        CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(colorKey), dark).accent
    }
    Box(Modifier.padding(end = 8.dp).size(width = 3.dp, height = 18.dp).background(accent, CircleShape))
}

/** 详情属性行使用解析后的节次与周次。 */
internal data class CourseDetailSummary(val time: String, val weeks: String)

@Composable
internal fun courseDetailSummary(
    displayedCourse: Course,
    occurrence: CourseOccurrence?,
    zone: ZoneId,
): CourseDetailSummary {
    // 改期等实际课次不读取原课表的星期和节次，避免信息行与发生日期不一致。
    if (occurrence != null) {
        val time = stringResource(
            R.string.course_v2_date_value,
            occurrence.actualDate.toString(),
            occurrenceTimeText(occurrence, zone) ?: stringResource(R.string.course_snap_time_pending),
        )
        val weeks = if (occurrence.teachingWeek > 0) {
            stringResource(R.string.timetable_week_number, occurrence.teachingWeek)
        } else {
            stringResource(R.string.course_v2_before_teaching_weeks)
        }
        return CourseDetailSummary(time, weeks)
    }

    val settings = LocalAppSettings.current
    val startIndex = displayedCourse.startSection - 1
    val endIndex = startIndex + displayedCourse.duration - 1
    val weekday = stringArrayResource(R.array.timetable_weekdays)
        .getOrNull(displayedCourse.dayOfWeek - 1).orEmpty()
    val periods = stringResource(
        R.string.course_v2_day_periods, weekday, displayedCourse.startSection, endIndex + 1,
    )
    val time = if (startIndex in settings.sectionTimes.indices && endIndex in startIndex..settings.sectionTimes.lastIndex) {
        stringResource(
            R.string.course_v2_period_clock, periods,
            settings.sectionTimes[startIndex].startTime, settings.sectionTimes[endIndex].endTime,
        )
    } else periods
    val range = stringResource(
        R.string.course_v2_week_range, displayedCourse.startWeek, displayedCourse.endWeek,
    )
    val pattern = when (displayedCourse.weekType) {
        Course.WEEK_TYPE_ALL -> R.string.course_v2_all_weeks
        Course.WEEK_TYPE_ODD -> R.string.course_v2_odd
        Course.WEEK_TYPE_EVEN -> R.string.course_v2_even
        else -> null
    }
    val weeks = if (pattern == null) range else stringResource(
        R.string.course_v2_week_pattern, range, stringResource(pattern),
    )
    return CourseDetailSummary(time, weeks)
}

/** 普通课表和只读旁路共用详情正文，业务操作由各自宿主提供。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CourseDetailContent(
    course: Course,
    displayedCourse: Course,
    occurrence: CourseOccurrence?,
    summary: CourseDetailSummary,
    onFollowCourse: (() -> Unit)?,
    active: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val savedShortName = LocalAppSettings.current.courseShortNames[course.id].orEmpty()
    if (savedShortName.isNotBlank() || displayedCourse.isModified) {
        FlowRow(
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
    val location = occurrence?.location ?: displayedCourse.location
    val teacher = remember(displayedCourse.teacher) { cleanTeacherText(displayedCourse.teacher) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = rememberDawnCourseSheetPalette().card,
    ) {
        Column {
            CourseDetailItem(Icons.Rounded.Schedule, R.string.course_v2_time, summary.time)
            if (location.isNotEmpty()) {
                DetailDivider()
                CourseDetailItem(Icons.Rounded.Place, R.string.course_v2_location, location)
            }
            if (teacher.isNotEmpty()) {
                DetailDivider()
                CourseDetailItem(Icons.Rounded.Person, R.string.course_v2_teacher, teacher)
            }
            DetailDivider()
            CourseDetailItem(Icons.Rounded.DateRange, R.string.course_v2_weeks, summary.weeks)
            if (displayedCourse.note.isNotEmpty()) {
                DetailDivider()
                CourseDetailItem(Icons.Rounded.Info, R.string.course_v2_note, displayedCourse.note)
            }
        }
    }
    if (onFollowCourse != null) {
        DetailActionChip(Icons.Rounded.NotificationsActive, R.string.course_v2_follow, active, onFollowCourse)
    }
}

/** 快捷操作的图标辅助识别，读屏直接朗读按钮文案。 */
@Composable
private fun DetailActionChip(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick, enabled = enabled,
        label = { Text(stringResource(label)) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        shape = RoundedCornerShape(12.dp),
    )
}

/** 按压反馈限制在底栏的视觉层，文字按钮仍能按内容增高。 */
@Composable
internal fun CourseDetailActions(
    onEdit: () -> Unit,
    onReschedule: () -> Unit,
    onDelete: () -> Unit,
    canReschedule: Boolean = true,
) {
    val rescheduleInteraction = remember { MutableInteractionSource() }
    val deleteInteraction = remember { MutableInteractionSource() }
    val palette = rememberDawnCourseSheetPalette()
    val shape = RoundedCornerShape(DawnCourseSheetTokens.ActionRadius)
    val tintIndication = rememberDawnTintPressIndication()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp)
                .clickable(interactionSource = deleteInteraction, indication = null, role = Role.Button, onClick = onDelete),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(44.dp).clip(shape).background(palette.danger.copy(alpha = 0.10f))
                    .indication(deleteInteraction, tintIndication),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline, stringResource(R.string.course_v2_delete),
                    modifier = Modifier.size(18.dp), tint = palette.danger,
                )
            }
        }
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(interactionSource = rescheduleInteraction, indication = null, enabled = canReschedule, role = Role.Button, onClick = onReschedule)
                .padding(vertical = 2.dp), contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape).background(palette.control)
                    .indication(rescheduleInteraction, tintIndication)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.course_v2_adjust_course), color = palette.primaryText.copy(alpha = if (canReschedule) 1f else 0.38f), textAlign = TextAlign.Center)
            }
        }
        CourseSheetPrimaryButton(
            text = stringResource(R.string.timetable_edit),
            onClick = onEdit,
            modifier = Modifier.weight(1f),
            minVisualHeight = 44.dp,
            horizontalPadding = 8.dp,
        )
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
    if (distinctTimeSlots.size <= 1) {
        DawnConfirmDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.course_v2_delete_title),
            message = stringResource(R.string.course_v2_delete_single, targetCourse.name),
            onConfirm = { onConfirmDelete(coursesToDelete) },
            confirmText = stringResource(R.string.course_v2_delete),
            destructive = true,
        )
        return
    }
    val scheme = MaterialTheme.colorScheme
    val destructive = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)

    DawnActionDialog(
        title = stringResource(R.string.course_v2_delete_title),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        actions = { available ->
            TextButton(onClick = onDismiss, enabled = available) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.course_v2_delete_choice, distinctTimeSlots.size),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            )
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

/** 信息行图标与文本分别呈现，数值使用等宽字形。 */
@Composable
private fun CourseDetailItem(icon: ImageVector, label: Int, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon, contentDescription = null, tint = rememberDawnCourseSheetPalette().secondaryText,
            modifier = Modifier.size(16.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(label), style = MaterialTheme.typography.labelSmall,
                color = rememberDawnCourseSheetPalette().secondaryText,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge.tabularNumbers(), color = rememberDawnCourseSheetPalette().primaryText)
        }
    }
}

/** 分割线从图标列之后开始。 */
@Composable
private fun DetailDivider() {
    CourseActionHairline(Modifier.padding(start = 42.dp, end = 14.dp))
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
