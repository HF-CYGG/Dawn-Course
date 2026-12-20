package com.dawncourse.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDatePickerContent
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.feedback.DawnSnapSheet
import com.dawncourse.core.ui.feedback.DawnSnapSheetPrimaryButton
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private enum class TeachingDateField { First, Last, Original }

private val teachingWeekdays = DayOfWeek.entries.take(5)

/** 已提交整日安排列表。每次新增、编辑或移除都独立提交。 */
@Composable
internal fun TeachingDayRulesSettingsPage(
    target: SettingsCalendarTarget,
    saving: Boolean,
    error: Throwable?,
    onAdd: () -> Unit,
    onEdit: (TeachingDayOverride) -> Unit,
    onRemove: (TeachingDayOverride) -> Unit,
    onDismissError: () -> Unit,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val canInteract = ownsPage() && !saving
    val surfaces = rememberDawnSettingsSurfacePalette()
    val rules = remember(target.policy.teachingDayOverrides) { target.policy.teachingDayOverrides.sortedBy { it.firstDate } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.settings_current_semester), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                target.semester.name,
                Modifier.weight(1f, fill = false).clip(CircleShape).background(surfaces.card)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                color = surfaces.onSurface, style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            )
            if (rules.isNotEmpty()) Text(
                stringResource(R.string.settings_day_rule_count, rules.size),
                style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        error?.let { TeachingDayWarning(teachingDayFailureText(it), onDismissError) }
        if (rules.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(surfaces.card),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Default.EventBusy, null, tint = surfaces.onSurface) }
                    Text(stringResource(R.string.profile_v2_rules_empty), style = MaterialTheme.typography.titleMedium,
                        color = surfaces.onSurface, textAlign = TextAlign.Center)
                    Text(
                        stringResource(R.string.profile_v2_rules_empty_explanation), Modifier.widthIn(max = 240.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FilledTonalButton(onAdd, enabled = canInteract) { Text(stringResource(R.string.profile_v2_rules_add)) }
                }
            }
        } else {
            ScheduleSettingsList {
                Text(stringResource(R.string.profile_v2_rules_active), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(surfaces.card)) {
                    rules.forEachIndexed { index, rule ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 14.dp), 0.5.dp, surfaces.divider)
                        val dateLabel = if (rule.firstDate == rule.lastDate) calendarDateLabel(rule.firstDate)
                            else stringResource(R.string.profile_v2_date_range, rule.firstDate, rule.lastDate)
                        val source = rule.teachingDate
                        Row(
                            Modifier.fillMaxWidth().padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier.weight(1f).heightIn(min = 56.dp)
                                    .dawnSettingsClickable(onClick = { onEdit(rule) }, enabled = canInteract, role = Role.Button)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(dateLabel, style = MaterialTheme.typography.titleSmall.tabularNumbers(), color = surfaces.onSurface)
                                Text(
                                    when {
                                        source != null -> stringResource(R.string.profile_v2_rules_source_summary, calendarDateLabel(source))
                                        rule.firstDate != rule.lastDate -> stringResource(R.string.profile_v2_rules_duration,
                                            ChronoUnit.DAYS.between(rule.firstDate, rule.lastDate) + 1)
                                        else -> stringResource(R.string.profile_v2_rules_single)
                                    },
                                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                                    color = if (source != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (rule.moveOriginal) Text(
                                    stringResource(R.string.profile_v2_rules_move_on),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                rule.note?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(onClick = { onRemove(rule) }, enabled = canInteract) {
                                Box(Modifier.size(32.dp).clip(CircleShape).background(surfaces.block), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Close, stringResource(R.string.profile_v2_rules_remove_date, dateLabel),
                                        Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                Surface(
                    onClick = onAdd, enabled = canInteract, shape = RoundedCornerShape(18.dp),
                    color = surfaces.card, contentColor = MaterialTheme.colorScheme.primary,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.profile_v2_rules_add), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** 日期选择复用独立日期窗口，返回后继续原草稿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TeachingDayRuleEditor(
    editor: TeachingDayEditorState,
    latest: SettingsCalendarTarget,
    saving: Boolean,
    onChange: (TeachingDayRuleEdit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val fields = editor.fields
    val (resolved, _) = fields.resolve(editor.target, editor.deviceZone)
    val range = fields.kind == TeachingDayRuleKind.RANGE_CANCEL
    val apply = fields.kind == TeachingDayRuleKind.APPLY
    var advanced by rememberSaveable { mutableStateOf(fields.teachingDate != null || fields.moveOriginal) }
    var dateField by rememberSaveable { mutableStateOf<TeachingDateField?>(null) }
    val firstLabel = stringResource(if (range) R.string.profile_v2_date_start else R.string.profile_v2_rules_effective_date)
    val lastLabel = stringResource(R.string.profile_v2_date_end)
    val originalLabel = stringResource(R.string.profile_v2_rules_original_date)
    val others = remember(latest.policy.teachingDayOverrides, editor.original) {
        latest.policy.teachingDayOverrides.filterNot { it == editor.original }
    }
    val fieldError = when {
        resolved == null && fields.weekday != null && apply -> stringResource(R.string.profile_v2_rules_outside_teaching_weeks)
        resolved == null -> null
        else -> {
            val original = editor.original
            val sameDates = original != null && original.firstDate == resolved.firstDate && original.teachingDate == resolved.teachingDate
            teachingDayRuleError(resolved, others, sameDates)?.let { teachingDayErrorText(it) }
        }
    }
    val error = editor.error?.let { teachingDayFailureText(it) } ?: fieldError
    DawnSnapSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_v2_rules_editor),
        isBusy = saving,
        footer = {
            DawnSnapSheetPrimaryButton(
                text = stringResource(if (saving) R.string.profile_v2_saving else R.string.profile_v2_confirm),
                enabled = !saving && resolved != null && fieldError == null,
                onClick = onConfirm,
            )
        },
    ) {
        val surfaces = rememberDawnSettingsSurfacePalette()
        val configuration = LocalConfiguration.current
        val compact = configuration.screenWidthDp < 360 || configuration.fontScale > 1.2f ||
            configuration.locales[0].language != "zh"
        val labels = TeachingDayRuleKind.entries.map { stringResource(it.labelResource(compact)) }
        DawnSegmentedControl(labels, fields.kind.ordinal, { it },
            onSelect = { index, _ -> onChange(fields.copy(kind = TeachingDayRuleKind.entries[index])) },
            modifier = Modifier.minimumInteractiveComponentSize(), enabled = !saving)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(surfaces.inset)) {
            TeachingDayField(firstLabel, calendarDateLabel(fields.firstDate), !saving) { dateField = TeachingDateField.First }
            DawnUnfold(expanded = range) {
                Column {
                    HorizontalDivider(Modifier.padding(start = 14.dp), 0.5.dp, surfaces.divider)
                    TeachingDayField(lastLabel, calendarDateLabel(fields.lastDate), !saving) { dateField = TeachingDateField.Last }
                }
            }
            DawnUnfold(expanded = apply) {
                Column {
                    HorizontalDivider(Modifier.padding(start = 14.dp), 0.5.dp, surfaces.divider)
                    WeekdayField(fields, !saving, onChange)
                }
            }
            HorizontalDivider(Modifier.padding(start = 14.dp), 0.5.dp, surfaces.divider)
            TextField(
                value = fields.note,
                onValueChange = { onChange(fields.copy(note = it)) },
                enabled = !saving,
                label = { Text(stringResource(R.string.profile_v2_rules_note)) },
                placeholder = { Text(stringResource(R.string.profile_v2_rules_note_hint)) },
                modifier = Modifier.fillMaxWidth(),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = surfaces.inset, unfocusedContainerColor = surfaces.inset,
                    disabledContainerColor = surfaces.inset,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
                maxLines = 3,
            )
        }
        DawnUnfold(expanded = range) {
            Text(
                stringResource(R.string.profile_v2_rules_duration, ChronoUnit.DAYS.between(fields.firstDate, fields.lastDate) + 1),
                style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DawnUnfold(expanded = apply) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                resolved?.teachingDate?.let {
                    Text(stringResource(R.string.profile_v2_rules_source_summary, calendarDateLabel(it)),
                        style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = MaterialTheme.colorScheme.primary)
                }
                if (fields.moveOriginal && !advanced) Text(
                    stringResource(R.string.profile_v2_rules_move_on),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { advanced = !advanced }, enabled = !saving) {
                    Text(stringResource(if (advanced) R.string.profile_v2_rules_hide_advanced else R.string.profile_v2_rules_show_advanced))
                }
                SettingsExpandable(visible = advanced) {
                    val canEdit = LocalSettingsPageInteraction.current() && !saving
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(surfaces.inset)) {
                        TeachingDayField(originalLabel, resolved?.teachingDate?.let { calendarDateLabel(it) }
                            ?: stringResource(R.string.profile_v2_date_unselected), canEdit) { dateField = TeachingDateField.Original }
                        HorizontalDivider(Modifier.padding(start = 14.dp), 0.5.dp, surfaces.divider)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                value = fields.moveOriginal, enabled = canEdit, role = Role.Switch,
                                onValueChange = { onChange(fields.copy(moveOriginal = it)) },
                            ).padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.profile_v2_rules_move), Modifier.weight(1f))
                            Switch(checked = fields.moveOriginal, onCheckedChange = null, enabled = canEdit)
                        }
                    }
                }
            }
        }
        error?.let { TeachingDayWarning(it) }
    }
    dateField?.let { field ->
        val (label, date) = when (field) {
            TeachingDateField.First -> firstLabel to fields.firstDate
            TeachingDateField.Last -> lastLabel to fields.lastDate
            TeachingDateField.Original -> originalLabel to resolved?.teachingDate
        }
        val picker = rememberScheduleDatePickerState(date)
        val selected = picker.selectedDateMillis?.toScheduleDate()
        val reversed = field == TeachingDateField.Last && selected != null && selected < fields.firstDate
        val dismiss = { dateField = null }
        DawnActionDialog(
            onDismissRequest = dismiss,
            title = label,
            footer = { enabled ->
                ScheduleFormActions(
                    onCancel = dismiss,
                    confirmLabel = stringResource(R.string.profile_v2_confirm),
                    canConfirm = selected != null && !reversed,
                    enabled = enabled,
                    onConfirm = {
                        if (selected != null && !reversed) {
                            onChange(when (field) {
                                TeachingDateField.First -> fields.changeFirstDate(selected)
                                TeachingDateField.Last -> fields.copy(lastDate = selected)
                                TeachingDateField.Original -> fields.copy(teachingDate = selected, weekday = null)
                            })
                            dismiss()
                        }
                    },
                )
            },
        ) {
            TeachingDayDatePicker(picker)
            if (reversed) TeachingDayWarning(stringResource(R.string.profile_v2_date_order_error))
        }
    }
}

/** 按日期弹窗正文的可用宽度选择布局，两种布局共用同一个日期状态。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeachingDayDatePicker(state: DatePickerState) {
    // Material 3 月历的七列各需 48 dp 触控区，两侧各留 12 dp。按像素合计以匹配布局取整。
    val calendarWidth = with(LocalDensity.current) { 7 * 48.dp.roundToPx() + 2 * 12.dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        when {
            constraints.maxWidth >= calendarWidth -> DawnDatePickerContent(state)
            state.displayMode == DisplayMode.Input -> DatePicker(
                state = state,
                modifier = Modifier.fillMaxWidth(),
                colors = DatePickerDefaults.colors(containerColor = Color.Transparent),
                title = null,
                headline = null,
                showModeToggle = false,
            )
            else -> {
                // 先切换模式，避免窄宽下短暂显示会裁剪的月历。
                LaunchedEffect(state) { state.displayMode = DisplayMode.Input }
            }
        }
    }
}

@Composable
private fun WeekdayField(fields: TeachingDayRuleEdit, enabled: Boolean, onChange: (TeachingDayRuleEdit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val value = if (fields.weekday != null) weekdayLabel(fields.weekday)
        else stringResource(if (fields.teachingDate == null) R.string.profile_v2_date_unselected else R.string.profile_v2_rules_exact)
    Box {
        TeachingDayField(stringResource(R.string.profile_v2_rules_source_label), value, enabled) { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            teachingWeekdays.forEach { day ->
                DropdownMenuItem(text = { Text(weekdayLabel(day)) }, onClick = {
                    onChange(fields.copy(weekday = day))
                    menu = false
                })
            }
        }
    }
}

@Composable
private fun TeachingDayField(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).dawnSettingsClickable(onClick, enabled, role = Role.Button)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(value, style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun weekdayLabel(day: DayOfWeek): String = day.getDisplayName(
    java.time.format.TextStyle.SHORT, androidx.compose.ui.platform.LocalResources.current.configuration.locales[0],
)

@Composable
private fun calendarDateLabel(date: LocalDate): String =
    stringResource(R.string.profile_v2_rules_date_weekday, date.toString(), weekdayLabel(date.dayOfWeek))

private fun TeachingDayRuleKind.labelResource(compact: Boolean) = when (this) {
    TeachingDayRuleKind.SINGLE_CANCEL -> if (compact) R.string.profile_v2_rules_single_short else R.string.profile_v2_rules_single
    TeachingDayRuleKind.RANGE_CANCEL -> if (compact) R.string.profile_v2_rules_range_short else R.string.profile_v2_rules_range
    TeachingDayRuleKind.APPLY -> if (compact) R.string.profile_v2_rules_apply_short else R.string.profile_v2_rules_apply
}

@Composable
private fun TeachingDayWarning(message: String, onDismiss: (() -> Unit)? = null) {
    DawnInlineBanner(kind = FeedbackKind.WARNING, title = message, onDismiss = onDismiss)
}

@Composable
private fun teachingDayFailureText(error: Throwable): String = when (error) {
    is TeachingDayRuleConflict -> teachingDayErrorText(error.message.orEmpty())
    is TeachingDayRulesChanged, is CourseCalendarRepository.UpdateRejected -> stringResource(R.string.profile_v2_rules_changed)
    else -> stringResource(R.string.profile_v2_rules_save_error)
}

@Composable
private fun teachingDayErrorText(error: String): String = stringResource(when (error) {
    "请选择要套用的原教学日" -> R.string.profile_v2_rules_missing_original
    "结束日期须在开始日期当天或之后" -> R.string.profile_v2_date_order_error
    "套用教学日只支持单日" -> R.string.profile_v2_rules_apply_single_only
    "移动时须指定原教学日" -> R.string.profile_v2_rules_move_requires_original
    "原教学日须与生效日期不同" -> R.string.profile_v2_rules_same_date
    "生效日期与已有安排重叠" -> R.string.profile_v2_rules_overlap
    "该原教学日已移到其他日期" -> R.string.profile_v2_rules_already_moved
    else -> R.string.profile_v2_rules_save_error
})
