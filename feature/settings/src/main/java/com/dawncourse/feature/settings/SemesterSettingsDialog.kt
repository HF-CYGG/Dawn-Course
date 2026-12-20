package com.dawncourse.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.DawnDatePickerContent
import com.dawncourse.core.ui.components.DawnFormRow
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnSheetBackHandler
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** 保留名称、周数、开学日期的原公开确认契约。 */
@Composable
fun SemesterSettingsDialog(
    initialName: String,
    initialWeeks: Int,
    initialStartDate: Long,
    maxCourseWeek: Int = 0,
    onDismissRequest: () -> Unit,
    onConfirm: (String, Int, Long) -> Unit,
) {
    SemesterMetadataSheet(
        initialName, initialWeeks, initialStartDate, maxCourseWeek, onDismissRequest,
        onConfirm = onConfirm,
    )
}

/** 设置壳等待精确目标的保存回执，成功后才关闭表单。 */
@Composable
internal fun SemesterSettingsDialog(
    initialName: String,
    initialWeeks: Int,
    initialStartDate: Long,
    maxCourseWeek: Int,
    onDismissRequest: () -> Unit,
    onSave: suspend (String, Int, Long) -> Result<Unit>,
) {
    SemesterMetadataSheet(
        initialName, initialWeeks, initialStartDate, maxCourseWeek, onDismissRequest,
        onSave = onSave,
    )
}

private enum class SemesterFormStep { Fields, Date, ConfirmShorterWeeks }

/** 日期选择和课程周数确认均在同一个窗口内，只有表单确认会调用保存。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SemesterMetadataSheet(
    initialName: String,
    initialWeeks: Int,
    initialStartDate: Long,
    maxCourseWeek: Int,
    onDismissRequest: () -> Unit,
    onConfirm: ((String, Int, Long) -> Unit)? = null,
    onSave: (suspend (String, Int, Long) -> Result<Unit>)? = null,
) {
    key(initialName, initialWeeks, initialStartDate) {
        var name by remember { mutableStateOf(initialName) }
        var weeks by remember { mutableFloatStateOf(initialWeeks.toFloat()) }
        var startDate by remember { mutableLongStateOf(initialStartDate) }
        var step by remember { mutableStateOf(SemesterFormStep.Fields) }
        var saving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val zone = remember { ZoneId.systemDefault() }
        val date = remember(startDate, zone) {
            startDate.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        }
        val picker = if (step == SemesterFormStep.Date) {
            rememberScheduleDatePickerState(date ?: LocalDate.now(zone))
        } else null
        var lastPicker by remember { mutableStateOf<DatePickerState?>(null) }
        // 退场动画期间保留上一帧日历状态，避免步骤切回时日历区瞬间闪空。
        SideEffect { if (picker != null) lastPicker = picker }
        val weekCount = weeks.toInt()
        val warnsAboutCourses = weekCount < maxCourseWeek
        val canSave = name.isNotBlank()
        val dateLabel = stringResource(R.string.profile_v2_semester_start)
        val returnToFields = { step = SemesterFormStep.Fields }

        fun submit() {
            if (saving || !canSave) return
            val save = onSave
            if (save == null) {
                onConfirm?.invoke(name, weekCount, startDate)
                return
            }
            val nameToSave = name
            val startToSave = startDate
            saving = true
            failed = false
            focus.clearFocus()
            scope.launch {
                val result = try {
                    runSuspendCatching { save(nameToSave, weekCount, startToSave).getOrThrow() }
                } finally {
                    saving = false
                }
                if (result.isSuccess) onDismissRequest()
                else {
                    step = SemesterFormStep.Fields
                    failed = true
                }
            }
        }

        DawnFormSheet(
            title = when (step) {
                SemesterFormStep.Fields -> stringResource(R.string.profile_v2_semester_title)
                SemesterFormStep.Date -> dateLabel
                SemesterFormStep.ConfirmShorterWeeks -> stringResource(R.string.profile_v2_semester_confirm_title)
            },
            onDismissRequest = onDismissRequest,
            isSaving = saving,
            error = if (failed && step == SemesterFormStep.Fields) {
                stringResource(R.string.settings_schedule_semester_save_error)
            } else null,
            actions = { enabled ->
                when (step) {
                    SemesterFormStep.Fields -> ScheduleFormActions(
                        onCancel = onDismissRequest,
                        confirmLabel = stringResource(
                            if (saving) R.string.profile_v2_saving else R.string.profile_management_confirm_rename,
                        ),
                        onConfirm = {
                            if (warnsAboutCourses) {
                                focus.clearFocus()
                                step = SemesterFormStep.ConfirmShorterWeeks
                            } else submit()
                        },
                        canConfirm = canSave,
                        enabled = enabled,
                    )
                    SemesterFormStep.Date -> ScheduleFormActions(
                        onCancel = returnToFields,
                        confirmLabel = stringResource(R.string.profile_v2_confirm),
                        onConfirm = {
                            picker?.selectedDateMillis?.toScheduleDate()?.let {
                                startDate = it.atStartOfDay(zone).toInstant().toEpochMilli()
                            }
                            step = SemesterFormStep.Fields
                        },
                        canConfirm = picker?.selectedDateMillis != null,
                        enabled = enabled,
                    )
                    SemesterFormStep.ConfirmShorterWeeks -> ScheduleFormActions(
                        onCancel = returnToFields,
                        confirmLabel = stringResource(if (saving) R.string.profile_v2_saving else R.string.profile_v2_confirm),
                        onConfirm = ::submit,
                        canConfirm = canSave,
                        enabled = enabled,
                    )
                }
            },
        ) {
            DawnSheetBackHandler {
                if (step == SemesterFormStep.Fields) false else {
                    returnToFields()
                    true
                }
            }
            val reducedMotion = LocalReducedMotion.current
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(
                        forward = targetState != SemesterFormStep.Fields,
                        reducedMotion = reducedMotion,
                    )
                },
                label = "SemesterFormStep",
            ) { currentStep ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (currentStep) {
                        SemesterFormStep.Fields -> {
                            val nameLabel = stringResource(R.string.profile_management_semester_name)
                            DawnFormRow(
                                label = nameLabel,
                                supportingText = if (!canSave) {
                                    stringResource(R.string.profile_management_error_empty_semester_name)
                                } else null,
                            ) {
                                BasicTextField(
                                    value = name,
                                    onValueChange = { name = it },
                                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = nameLabel },
                                    enabled = !saving,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.End,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                )
                            }
                            HorizontalDivider()
                            DawnFormRow(label = stringResource(R.string.profile_v2_semester_weeks)) {
                                Text(
                                    stringResource(R.string.profile_v2_semester_week_count, weekCount),
                                    color = if (warnsAboutCourses) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                                )
                            }
                            Slider(
                                value = weeks,
                                onValueChange = { weeks = it },
                                enabled = !saving,
                                valueRange = 10f..30f,
                                steps = 19,
                            )
                            if (warnsAboutCourses) {
                                ScheduleSaveError(stringResource(R.string.profile_v2_semester_weeks_warning))
                            }
                            Spacer(Modifier.height(8.dp))
                            SettingsDateButton(label = dateLabel, date = date, enabled = !saving) {
                                focus.clearFocus()
                                step = SemesterFormStep.Date
                            }
                        }
                        SemesterFormStep.Date -> (picker ?: lastPicker)?.let { DawnDatePickerContent(it) }
                        SemesterFormStep.ConfirmShorterWeeks -> Text(
                            stringResource(R.string.profile_v2_semester_confirm_message, maxCourseWeek, weekCount),
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        )
                    }
                }
            }
        }
    }
}
