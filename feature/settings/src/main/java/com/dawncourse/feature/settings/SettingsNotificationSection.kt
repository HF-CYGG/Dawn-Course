package com.dawncourse.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.feedback.FeedbackKind
import kotlin.math.roundToInt

/** 消费主页面的权限入口和系统能力，保留各通知偏好原有语义。 */
@Composable
internal fun SettingsNotificationSection(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    autoMuteDndCapability: AutoMuteDndCapability,
    scheduleReliabilityAvailability: ScheduleReliabilityAvailability,
    onSetClassReminder: (Boolean) -> Unit,
    onSetCourseStatusNotification: (Boolean) -> Unit,
    onRequestAutoMutePermission: () -> Unit,
    onOpenReminderDiagnostics: (() -> Unit)?,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenSmartAlarm: (() -> Unit)? = null,
) {
    val currentSettings = rememberUpdatedState(settings)
    val reminderDraft = remember { SettingsSliderDraft(wholeNumbers = true) }
    reminderDraft.ObservePersistedValue { currentSettings.value.reminderMinutes.toFloat() }
    val minutesFormat = stringResource(R.string.settings_minutes)
    PreferenceCategory(title = stringResource(R.string.settings_notification_preferences)) {
        if (onOpenSmartAlarm != null) SettingRow(
            title = stringResource(R.string.next_alarm_title),
            icon = { Icon(Icons.Default.Alarm, null) },
            onClick = onOpenSmartAlarm,
            showArrow = true,
            showDivider = true,
        )
        SwitchSetting(
            title = stringResource(R.string.settings_class_reminder),
            description = stringResource(R.string.settings_reminder_desc, settings.reminderMinutes),
            icon = { Icon(Icons.Default.Notifications, null) },
            checked = settings.enableClassReminder,
            onCheckedChange = onSetClassReminder,
            showDivider = true
        )
        SettingsExpandable(visible = settings.enableClassReminder) {
            SmoothSliderSetting(
                title = stringResource(R.string.settings_reminder_lead),
                value = settings.reminderMinutes.toFloat(),
                draft = reminderDraft,
                onSave = { value, finish -> viewModel.saveReminderMinutes(value.roundToInt(), finish) },
                valueRange = 5f..60f,
                steps = 10,
                valueText = { stringResourceValue -> minutesFormat.format(stringResourceValue.roundToInt()) },
                showDivider = true
            )
        }
        SwitchSetting(
            title = stringResource(R.string.course_status_notification_title),
            description = stringResource(R.string.course_status_notification_description),
            icon = { Icon(Icons.Default.ViewAgenda, null) },
            checked = settings.enablePersistentNotification,
            onCheckedChange = onSetCourseStatusNotification,
            showDivider = true
        )
        SwitchSetting(
            title = stringResource(R.string.settings_auto_mute),
            description = when (
                AutoMuteAvailabilityPolicy.resolve(
                    desiredEnabled = settings.enableAutoMute,
                    capability = autoMuteDndCapability,
                )
            ) {
                AutoMuteAvailability.DISABLED -> stringResource(R.string.settings_auto_mute_off)
                AutoMuteAvailability.ENABLED_DND_AVAILABLE -> stringResource(R.string.settings_auto_mute_dnd)
                // 低于 Android 15 是永久的平台事实，不能说成"当前不可用"，否则用户会一直找修复入口。
                AutoMuteAvailability.ENABLED_DND_UNSUPPORTED_VIBRATE ->
                    stringResource(R.string.settings_auto_mute_unsupported)
                AutoMuteAvailability.ENABLED_DND_PERMISSION_REQUIRED_VIBRATE ->
                    stringResource(R.string.settings_auto_mute_no_permission)
            },
            icon = { Icon(Icons.Default.DoNotDisturb, null) },
            checked = settings.enableAutoMute,
            onCheckedChange = {
                if (it) {
                    // 偏好表达用户期望，必须先保存；权限只决定 DND/震动运行时能力。
                    viewModel.setEnableAutoMute(true)
                    if (autoMuteDndCapability.shouldRequestPolicyAccess) {
                        onRequestAutoMutePermission()
                    }
                } else {
                    viewModel.setEnableAutoMute(false)
                }
            },
            showDivider = autoMuteDndCapability.shouldRequestPolicyAccess || onOpenReminderDiagnostics != null,
        )
        SettingsExpandable(visible = autoMuteDndCapability.shouldRequestPolicyAccess) {
            // 权限只在"打开开关那一刻"申请过一次；用户当时取消或事后撤销都必须仍有入口。
            DawnInlineBanner(
                kind = FeedbackKind.WARNING,
                title = stringResource(R.string.settings_dnd_permission),
                detail = stringResource(R.string.settings_dnd_missing),
                actionLabel = stringResource(R.string.sheets_v2_permission_grant),
                onAction = onRequestAutoMutePermission,
            )
        }
        if (onOpenReminderDiagnostics != null) {
            SettingRow(
                title = stringResource(R.string.settings_reminder_diagnostics),
                description = stringResource(R.string.settings_reminder_diagnostics_desc),
                icon = { Icon(Icons.Default.MonitorHeart, null) },
                onClick = onOpenReminderDiagnostics,
                showArrow = true,
            )
        }
    }
    PreferenceCategory(title = stringResource(R.string.settings_notification_reliability)) {
        SettingRow(
            title = stringResource(R.string.settings_exact_alarm),
            description = if (scheduleReliabilityAvailability.exactAlarmAvailable) {
                stringResource(R.string.settings_exact_alarm_available)
            } else {
                stringResource(R.string.settings_exact_alarm_limited)
            },
            icon = { Icon(Icons.Default.Alarm, null) },
            action = { SettingsHealthPill(available = scheduleReliabilityAvailability.exactAlarmAvailable) },
            onClick = onOpenExactAlarmSettings.takeIf { scheduleReliabilityAvailability.shouldRequestExactAlarmAccess },
            showArrow = scheduleReliabilityAvailability.shouldRequestExactAlarmAccess,
            showDivider = true,
        )
        SettingRow(
            title = stringResource(R.string.settings_battery_optimization),
            description = if (scheduleReliabilityAvailability.batteryOptimizationMayDelay) {
                stringResource(R.string.settings_battery_limited)
            } else {
                stringResource(R.string.settings_battery_available)
            },
            icon = { Icon(Icons.Default.BatterySaver, null) },
            action = { SettingsHealthPill(available = !scheduleReliabilityAvailability.batteryOptimizationMayDelay) },
            onClick = onOpenBatterySettings.takeIf { scheduleReliabilityAvailability.batteryOptimizationMayDelay },
            showArrow = scheduleReliabilityAvailability.batteryOptimizationMayDelay,
        )
    }
}
