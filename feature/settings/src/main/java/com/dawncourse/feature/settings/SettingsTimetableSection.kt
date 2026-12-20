package com.dawncourse.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import kotlin.math.roundToInt

/** 保留全局和学期作息的独立入口及当前启动器实例状态。 */
@Composable
internal fun SettingsTimetableSection(
    settings: AppSettings,
    currentSemester: Semester?,
    viewModel: SettingsViewModel,
    onOpenSemester: () -> Unit,
    onOpenSectionTime: () -> Unit,
    calendarTarget: SettingsCalendarTarget?,
    onOpenCalendar: (SettingsCalendarTarget) -> Unit,
    onOpenTeachingDays: (SettingsCalendarTarget) -> Unit,
    onOpenBatchUpdate: () -> Unit,
    hasWidgetInstances: Boolean?,
    showWidgetManualAddHint: Boolean,
    onAddWidget: () -> Unit,
    onRefreshWidget: (() -> Unit)? = null,
    onConfigureWidget: (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val currentSettings = rememberUpdatedState(settings)
    val sectionsDraft = remember { SettingsSliderDraft(wholeNumbers = true) }
    val durationDraft = remember { SettingsSliderDraft(wholeNumbers = true) }
    sectionsDraft.ObservePersistedValue { currentSettings.value.maxDailySections.toFloat() }
    durationDraft.ObservePersistedValue { currentSettings.value.defaultCourseDuration.toFloat() }
    val sectionFormat = stringResource(R.string.settings_number_sections)
    PreferenceCategory(title = stringResource(R.string.settings_schedule_semester_group)) {
        SettingRow(
            title = stringResource(R.string.settings_current_semester),
            description = currentSemester?.let { stringResource(R.string.settings_semester_week_summary, it.name, it.weekCount) }
                ?: stringResource(R.string.settings_no_semester_hint),
            icon = { Icon(Icons.Default.DateRange, null) },
            onClick = onOpenSemester.takeIf { currentSemester != null },
            showArrow = currentSemester != null,
            showDivider = true
        )
        SettingRow(
            title = stringResource(R.string.settings_global_times),
            description = stringResource(R.string.settings_global_times_explanation),
            icon = { Icon(Icons.Default.AccessTime, null) },
            onClick = onOpenSectionTime,
            showArrow = true,
            showDivider = true,
        )
        SettingRow(
            title = stringResource(R.string.settings_semester_times),
            description = when {
                calendarTarget == null -> stringResource(R.string.settings_choose_semester_for_times)
                calendarTarget.policy.defaultSectionTimes != null ->
                    stringResource(R.string.settings_independent_times, calendarTarget.policy.datedSectionTimes.size)
                else -> stringResource(R.string.settings_global_times_count, calendarTarget.policy.datedSectionTimes.size)
            },
            icon = { Icon(Icons.Default.DateRange, null) },
            onClick = calendarTarget?.let { target -> { onOpenCalendar(target) } },
            showArrow = calendarTarget != null,
            showDivider = true,
        )
        SettingRow(
            title = stringResource(R.string.settings_teaching_days),
            description = if (calendarTarget == null) stringResource(R.string.settings_choose_semester_for_rules)
                else stringResource(R.string.settings_day_rule_count, calendarTarget.policy.teachingDayOverrides.size),
            icon = { Icon(Icons.Default.CalendarToday, null) },
            onClick = calendarTarget?.let { target -> { onOpenTeachingDays(target) } },
            showArrow = calendarTarget != null,
        )
    }
    PreferenceCategory(title = stringResource(R.string.settings_schedule_course_defaults)) {
        SmoothSliderSetting(
            title = stringResource(R.string.settings_daily_sections),
            value = settings.maxDailySections.toFloat(),
            draft = sectionsDraft,
            onSave = { value, finish -> viewModel.saveMaxDailySections(value.roundToInt(), finish) },
            valueRange = 8f..16f,
            steps = 7,
            valueText = { sectionFormat.format(it.roundToInt()) },
            showDivider = true,
        )
        SmoothSliderSetting(
            title = stringResource(R.string.settings_default_duration),
            value = settings.defaultCourseDuration.toFloat(),
            draft = durationDraft,
            onSave = { value, finish -> viewModel.saveDefaultCourseDuration(value.roundToInt(), finish) },
            valueRange = 1f..4f,
            steps = 2,
            valueText = { sectionFormat.format(it.roundToInt()) },
            showDivider = true,
        )
        SettingRow(
            title = stringResource(R.string.settings_apply_all_courses),
            onClick = onOpenBatchUpdate,
            showArrow = true,
        )
    }
    Text(
        text = stringResource(R.string.settings_schedule_apply_all_hint),
        modifier = Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val showWidgetSection = hasWidgetInstances == false ||
        hasWidgetInstances == true && (onRefreshWidget != null || onConfigureWidget != null)
    LayoutSection(settings, viewModel, !showWidgetSection, widget = {
        AnimatedContent(
            targetState = hasWidgetInstances,
            transitionSpec = {
                DawnMotionTokens.cardTabTransform(reducedMotion).using(
                    SizeTransform { _, _ -> DawnMotionTokens.cardSizeSpec(reducedMotion) },
                )
            },
            label = "TimetableWidgetState",
        ) { hasInstances ->
            if (hasInstances != null) {
                Column {
                    if (hasInstances) {
                        if (onRefreshWidget != null) {
                            SettingRow(
                                title = stringResource(R.string.settings_widget_refresh_title),
                                description = stringResource(R.string.settings_widget_refresh_desc),
                                icon = { Icon(Icons.Default.Refresh, null) },
                                onClick = onRefreshWidget,
                                showDivider = onConfigureWidget != null,
                            )
                        }
                        if (onConfigureWidget != null) {
                            SettingRow(
                                title = stringResource(R.string.settings_widget_configure_title),
                                description = stringResource(R.string.settings_widget_configure_desc),
                                icon = { Icon(Icons.Default.Tune, null) },
                                onClick = onConfigureWidget,
                                showArrow = true,
                            )
                        }
                    } else {
                        // 初始查询结束后未检测到实例时显示添加入口，并支持不支持固定时的手动引导。
                        SettingRow(
                            title = stringResource(R.string.settings_widget_title),
                            description = if (showWidgetManualAddHint) null
                                else stringResource(R.string.settings_widget_description),
                            action = {
                                val addDescription = stringResource(R.string.settings_widget_add_description)
                                TextButton(
                                    onClick = onAddWidget,
                                    enabled = !hasInstances,
                                    modifier = Modifier.semantics { contentDescription = addDescription },
                                ) {
                                    Text(stringResource(R.string.settings_widget_add))
                                }
                            },
                        ) {
                            SettingsExpandable(visible = showWidgetManualAddHint) {
                                Text(
                                    text = stringResource(R.string.settings_widget_manual_add),
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    })
}

@Composable
private fun LayoutSection(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    lastSwitchIsLastRow: Boolean,
    widget: @Composable () -> Unit,
) {
    PreferenceCategory(title = stringResource(R.string.settings_timetable_layout)) {
        SwitchSetting(
            title = stringResource(R.string.settings_show_weekend),
            description = stringResource(R.string.settings_show_weekend_desc),
            icon = { Icon(Icons.Default.ViewWeek, null) },
            checked = settings.showWeekend,
            onCheckedChange = { viewModel.setShowWeekend(it) },
            showDivider = true
        )
        SwitchSetting(
            title = stringResource(R.string.settings_show_sidebar_time),
            icon = { Icon(Icons.Default.Schedule, null) },
            checked = settings.showSidebarTime,
            onCheckedChange = { viewModel.setShowSidebarTime(it) },
            showDivider = true
        )
        SwitchSetting(
            title = stringResource(R.string.settings_show_sidebar_index),
            icon = { Icon(Icons.Default.FormatListNumbered, null) },
            checked = settings.showSidebarIndex,
            onCheckedChange = { viewModel.setShowSidebarIndex(it) },
            showDivider = true
        )
        SwitchSetting(
            title = stringResource(R.string.settings_show_header_date),
            description = stringResource(R.string.settings_show_header_date_desc),
            icon = { Icon(Icons.Default.CalendarToday, null) },
            checked = settings.showDateInHeader,
            onCheckedChange = { viewModel.setShowDateInHeader(it) },
            showDivider = true
        )
        SwitchSetting(
            title = stringResource(R.string.settings_hide_other_weeks),
            description = stringResource(R.string.settings_hide_other_weeks_desc),
            icon = { Icon(Icons.Default.VisibilityOff, null) },
            checked = settings.hideNonThisWeek,
            onCheckedChange = { viewModel.setHideNonThisWeek(it) },
            showDivider = !lastSwitchIsLastRow,
        )
        widget()
    }
}
