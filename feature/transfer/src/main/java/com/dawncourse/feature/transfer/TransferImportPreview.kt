package com.dawncourse.feature.transfer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedScheduleImportPreview
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.DawnRadioRow
import com.dawncourse.core.ui.components.DawnSelectionSheet
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.codec.DawnShareType
import com.dawncourse.feature.transfer.codec.VerifiedDawnShare
import com.google.gson.JsonObject
import java.time.LocalDate

/** 选项可用性和实际策略仍由包类型与目标共同决定。 */
private enum class ImportOption(val label: Int, val detail: Int, val strategy: SharedSemesterStrategy? = null) {
    NEW_PROFILE(R.string.transfer_new_profile, R.string.transfer_new_profile_detail),
    NEW_SEMESTER(R.string.transfer_new_semester, R.string.transfer_new_semester_detail),
    MERGE(R.string.transfer_merge, R.string.transfer_merge_detail, SharedSemesterStrategy.MERGE_SELECTED_COURSES),
    SCHOOL(R.string.transfer_apply_school, R.string.transfer_apply_school_detail, SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE),
    OVERWRITE(R.string.transfer_overwrite, R.string.transfer_overwrite_detail, SharedSemesterStrategy.OVERWRITE_SEMESTER),
}

private enum class ImportTarget { PROFILE, SEMESTER }

@Composable
internal fun TransferImportPreview(
    state: TransferState,
    share: VerifiedDawnShare,
    viewModel: TransferViewModel,
    onOpenAvailability: (() -> Unit)?,
    active: Boolean,
    modifier: Modifier,
) {
    val disabled = !active || state.committing || state.working
    val reducedMotion = LocalReducedMotion.current

    // 校验运行中的包身份和忙态，避免重组前排队的旧输入作用于下一份文件。
    fun canInteract(): Boolean {
        val current = viewModel.state.value
        return active && current.preview === share && !current.committing && !current.working
    }

    val closePreview: () -> Unit = { if (canInteract()) viewModel.closePreview() }
    val data = remember(share) { share.payload() }
    if (share.type == DawnShareType.AVAILABILITY) {
        BackHandler(enabled = active, onBack = closePreview)
        AvailabilityImportPreview(
            data = data,
            onAccept = onOpenAvailability?.let { open ->
                {
                    if (canInteract()) {
                        open()
                        closePreview()
                    }
                }
            },
            onClose = closePreview,
            active = active,
            enabled = !disabled,
            modifier = modifier,
        )
        return
    }

    val semester = data.getAsJsonObject("semester")
    val school = data.getAsJsonObject("school")?.get("name")?.asString.orEmpty()
    val courses = remember(data) { data.getAsJsonArray("courses")?.map { it.asJsonObject }.orEmpty() }
    val periods = remember(data) { data.getAsJsonArray("sectionTimes")?.map { it.asJsonObject }.orEmpty() }
    val dated = remember(data) { data.getAsJsonArray("datedSectionTimes")?.map { it.asJsonObject }.orEmpty() }
    val teachingDays = remember(data) {
        data.getAsJsonArray("teachingDayOverrides")?.map { entry ->
            val rule = entry.asJsonObject
            TeachingDayOverride(LocalDate.parse(rule.get("firstDate").asString), LocalDate.parse(rule.get("lastDate").asString),
                rule.get("teachingDate")?.asString?.let(LocalDate::parse), rule.get("moveOriginal").asBoolean)
        }.orEmpty()
    }
    val options = remember(share) {
        when {
            share.type == DawnShareType.SCHOOL_CONFIG -> listOf(ImportOption.SCHOOL)
            share.coursesOnly -> listOf(ImportOption.NEW_PROFILE, ImportOption.NEW_SEMESTER, ImportOption.MERGE)
            courses.isEmpty() -> listOf(ImportOption.NEW_PROFILE, ImportOption.NEW_SEMESTER, ImportOption.SCHOOL)
            else -> ImportOption.entries
        }
    }
    var option by rememberSaveable(share.packageId, share.digest) { mutableStateOf(options.first()) }
    var name by rememberSaveable(share.packageId, share.digest) { mutableStateOf(semester.get("name").asString) }
    var savedKeys by rememberSaveable(share.packageId, share.digest) { mutableStateOf(ArrayList(courses.map { it.get("key").asString })) }
    val selectedKeys = remember(savedKeys) { savedKeys.toSet() }
    var profileId by rememberSaveable(share.packageId, share.digest) { mutableStateOf<Long?>(null) }
    var semesterId by rememberSaveable(share.packageId, share.digest) { mutableStateOf<Long?>(null) }
    var overwriteToken by remember(share) { mutableStateOf<String?>(null) }
    var selector by remember(share) { mutableStateOf<ImportTarget?>(null) }
    val profile = state.profiles.firstOrNull { it.id == profileId }
    val target = state.targetSemesters.firstOrNull { it.id == semesterId && it.profileId == profileId }
    val destination = when (option) {
        ImportOption.NEW_PROFILE -> name.trim().takeIf(String::isNotEmpty)?.let { SharedImportDestination.NewProfile(it) }
        ImportOption.NEW_SEMESTER -> profile?.let { SharedImportDestination.NewSemester(it.id, it.uuid) }
        else -> if (profile != null && target != null) {
            SharedImportDestination.ExistingSemester(ScheduleScope(profile.uuid, target.id), requireNotNull(option.strategy))
        } else null
    }
    val prepared = state.importPreview?.takeIf { preview ->
        val request = preview.request
        request.packageId == share.packageId && request.payloadSha256 == share.digest &&
            request.destination == destination && when (val payload = request.payload) {
                is SharedImportPayload.Timetable -> payload.schedule.courses.map { row -> row.key }.toSet() == selectedKeys
                is SharedImportPayload.SelectedCourses -> payload.schedule.courses.map { row -> row.key }.toSet() == selectedKeys
                is SharedImportPayload.CoursesOnly -> payload.courses.map { row -> row.key }.toSet() == selectedKeys
                is SharedImportPayload.SchoolConfig -> true
                is SharedImportPayload.Availability -> false
            }
    }
    val reviewedDays = prepared?.takeIf { it.priorImport == null }?.schoolTeachingDayOverrides ?: teachingDays
    val emptyNew = courses.isEmpty() && (option == ImportOption.NEW_PROFILE || option == ImportOption.NEW_SEMESTER)
    val canSubmit = destination != null && (option == ImportOption.SCHOOL || emptyNew || selectedKeys.isNotEmpty())
    val skippedCourses = prepared?.takeIf { option == ImportOption.MERGE && it.priorImport == null }
        ?.let { (selectedKeys.size - it.coursesToAdd).coerceAtLeast(0) }

    BackHandler(enabled = active) { if (overwriteToken == null) closePreview() }
    if (active && prepared != null && overwriteToken == prepared.token) {
        val warning = stringResource(
            R.string.transfer_overwrite_warning, profile?.name.orEmpty(), target?.name.orEmpty(), prepared.coursesToRemove,
        )
        val revision = prepared.targetRevision?.let { stringResource(R.string.transfer_target_revision, it.revision) }
        DawnConfirmDialog(
            onDismissRequest = { if (overwriteToken == prepared.token) overwriteToken = null },
            title = stringResource(R.string.transfer_overwrite),
            message = listOfNotNull(warning, revision).joinToString("\n\n"),
            confirmText = stringResource(R.string.transfer_overwrite_confirm),
            cancelText = stringResource(R.string.transfer_cancel),
            destructive = true,
            confirmEnabled = !disabled,
            closeOnAction = false,
            onConfirm = {
                if (canInteract() && overwriteToken == prepared.token &&
                    viewModel.state.value.importPreview?.token == prepared.token
                ) {
                    overwriteToken = null
                    viewModel.commitImport(prepared.token, confirmOverwrite = true)
                }
            },
        )
    }

    val selectCourses: (Set<String>) -> Unit = {
        if (canInteract()) {
            savedKeys = ArrayList(it)
            viewModel.clearImportPreview()
        }
    }
    TransferPageWithActions(
        modifier = modifier.then(if (active) Modifier.imePadding() else Modifier),
        active = active,
        content = {
            if (state.committing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.importError?.let { failure ->
                item {
                    DawnInlineBanner(
                        tone = DawnHealthTone.BLOCKED,
                        title = stringResource(failure.label()),
                        detail = state.importErrorDate?.let { stringResource(R.string.transfer_affected_date, it.toString()) },
                    )
                }
            }
            item {
                ImportSummary(
                    type = share.type,
                    coursesOnly = share.coursesOnly,
                    school = school,
                    semester = semester,
                    periodCount = periods.size,
                    courseCount = courses.size,
                    adjustmentCount = data.getAsJsonArray("occurrenceOverrides")?.size() ?: 0,
                    includesTeacher = courses.any { it.get("teacher").asString.isNotBlank() },
                    includesLocation = courses.any { it.get("location").asString.isNotBlank() } ||
                        data.getAsJsonArray("occurrenceOverrides")?.any { it.asJsonObject.has("location") } == true,
                    prepared = prepared,
                    skippedCourses = skippedCourses,
                )
            }
            item {
                DawnGroupCard(title = stringResource(R.string.transfer_strategy)) {
                    Column(Modifier.fillMaxWidth().selectableGroup()) {
                        options.forEachIndexed { index, choice ->
                            DawnRadioRow(
                                title = stringResource(choice.label),
                                subtitle = stringResource(choice.detail),
                                selected = option == choice,
                                enabled = !disabled,
                                showDivider = index > 0,
                                destructive = choice == ImportOption.OVERWRITE,
                                icon = if (choice == ImportOption.OVERWRITE) Icons.Rounded.WarningAmber else null,
                                onClick = {
                                    if (canInteract()) {
                                        option = choice
                                        viewModel.clearImportPreview()
                                    }
                                },
                            )
                        }
                    }
                    val creatingProfile = option == ImportOption.NEW_PROFILE
                    AnimatedContent(
                        targetState = creatingProfile,
                        // 表单切换与学期行变化共用同一个尺寸动画。
                        modifier = Modifier.fillMaxWidth().animateContentSize(
                            animationSpec = DawnMotionTokens.cardSizeSpec(reducedMotion),
                            alignment = Alignment.TopCenter,
                        ),
                        transitionSpec = {
                            DawnMotionTokens.cardStepTransform(
                                forward = !targetState, reducedMotion = reducedMotion,
                            )
                        },
                        label = "transferImportTarget",
                    ) { showName ->
                        val formActive = active && showName == creatingProfile
                        val formEnabled = formActive && !disabled
                        val formModifier = if (formActive) Modifier
                            else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                        if (showName) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = {
                                    if (canInteract() && option == ImportOption.NEW_PROFILE) {
                                        name = it
                                        viewModel.clearImportPreview()
                                    }
                                },
                                modifier = formModifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                enabled = formEnabled,
                                label = { Text(stringResource(R.string.transfer_profile_name)) },
                                singleLine = true,
                                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                            )
                        } else {
                            Column(formModifier.fillMaxWidth()) {
                                DawnListRow(
                                    title = stringResource(R.string.transfer_profile_target),
                                    subtitle = profile?.name ?: stringResource(R.string.transfer_choose_profile),
                                    showArrow = true,
                                    showDivider = true,
                                    enabled = formEnabled && state.profiles.isNotEmpty(),
                                    onClick = {
                                        if (canInteract() && option != ImportOption.NEW_PROFILE) {
                                            selector = ImportTarget.PROFILE
                                        }
                                    },
                                )
                                val needsSemester = !creatingProfile && option != ImportOption.NEW_SEMESTER && profile != null
                                var lastActiveSemesterExpansion by remember { mutableStateOf(needsSemester) }
                                // 离场表单保留上次有效的展开目标，让外层负责目标切换时的高度过渡。
                                SideEffect {
                                    if (!creatingProfile) lastActiveSemesterExpansion = needsSemester
                                }
                                DawnUnfold(expanded = if (creatingProfile) lastActiveSemesterExpansion else needsSemester) {
                                    DawnListRow(
                                        title = stringResource(R.string.transfer_semester_target),
                                        subtitle = target?.name ?: stringResource(R.string.transfer_choose_semester),
                                        showArrow = true,
                                        showDivider = true,
                                        enabled = formEnabled && needsSemester && state.targetSemesters.isNotEmpty(),
                                        onClick = {
                                            if (canInteract() && option != ImportOption.NEW_PROFILE &&
                                                option != ImportOption.NEW_SEMESTER && profileId != null
                                            ) {
                                                selector = ImportTarget.SEMESTER
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (option == ImportOption.SCHOOL) {
                item {
                    DawnGroupCard(
                        title = stringResource(R.string.transfer_school_rules),
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.transfer_school_conditions), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.transfer_school_rules_summary, dated.size, reviewedDays.size),
                                style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (periods.isNotEmpty()) {
                                Text(stringResource(R.string.transfer_default_periods), style = MaterialTheme.typography.titleSmall)
                                SectionTimeGrid(periods)
                            } else {
                                Text(stringResource(R.string.transfer_default_periods_pending), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                items(dated, key = { "period-${it.get("firstDate").asString}" }) { rule ->
                    DawnGroupCard(
                        title = stringResource(R.string.transfer_dated_periods, rule.get("firstDate").asString,
                            rule.get("lastDate").asString),
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        val rulePeriods = rule.getAsJsonArray("sectionTimes").map { it.asJsonObject }
                        if (rulePeriods.isEmpty()) {
                            Text(stringResource(R.string.transfer_periods_pending), style = MaterialTheme.typography.bodySmall)
                        } else {
                            SectionTimeGrid(rulePeriods)
                        }
                    }
                }
                itemsIndexed(reviewedDays, key = { _, rule -> "day-${rule.firstDate}" }) { index, rule ->
                    DawnGroupCard(
                        title = if (index == 0) stringResource(R.string.transfer_teaching_days) else null,
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        TeachingDayRule(rule)
                    }
                }
            } else if (courses.isNotEmpty()) {
                item {
                    ImportCourseActions(
                        selectedCount = selectedKeys.size,
                        courseCount = courses.size,
                        enabled = !disabled,
                        onSelectAll = { selectCourses(courses.mapTo(mutableSetOf()) { it.get("key").asString }) },
                        onClear = { selectCourses(emptySet()) },
                    )
                }
                items(courses, key = { it.get("key").asString }) { course ->
                    val key = course.get("key").asString
                    DawnGroupCard(modifier = if (reducedMotion) Modifier else Modifier.animateItem()) {
                        TransferCourseCheckbox(
                            title = course.get("name").asString,
                            subtitle = transferCourseSubtitle(
                                dayOfWeek = course.get("dayOfWeek").asInt,
                                startSection = course.get("startSection").asInt,
                                duration = course.get("duration").asInt,
                                teacher = course.get("teacher").asString,
                                location = course.get("location").asString,
                            ),
                            checked = key in selectedKeys,
                            enabled = !disabled,
                        ) { checked -> selectCourses(if (checked) selectedKeys + key else selectedKeys - key) }
                    }
                }
            }
        },
    ) {
        TransferActionPair(
            leading = { buttonModifier ->
                OutlinedButton(onClick = closePreview, enabled = !disabled, modifier = buttonModifier) {
                    Text(stringResource(R.string.transfer_cancel))
                }
            },
            trailing = { buttonModifier ->
                Button(
                    onClick = submit@{
                        if (!canInteract() || !canSubmit) return@submit
                        if (prepared != null && viewModel.state.value.importPreview?.token != prepared.token) return@submit
                        when {
                            prepared == null && destination != null -> viewModel.prepareImport(destination, selectedKeys)
                            prepared?.priorImport != null -> viewModel.commitImport(prepared.token, confirmOverwrite = false)
                            prepared?.requiresOverwriteConfirmation == true -> overwriteToken = prepared.token
                            prepared != null -> viewModel.commitImport(prepared.token, confirmOverwrite = false)
                        }
                    },
                    enabled = !disabled && canSubmit,
                    modifier = buttonModifier,
                ) {
                    Text(stringResource(when {
                        prepared == null -> R.string.transfer_review_changes
                        prepared.priorImport != null -> R.string.transfer_receipt
                        else -> R.string.transfer_confirm_import
                    }))
                }
            },
        )
    }

    when (selector.takeIf { active }) {
        ImportTarget.PROFILE -> ImportTargetSheet(
            title = stringResource(R.string.transfer_choose_profile),
            choices = state.profiles,
            selected = profile,
            label = { it.name },
            enabled = !disabled,
            onDismiss = { if (canInteract()) selector = null },
            onSelect = {
                if (canInteract() && option != ImportOption.NEW_PROFILE) {
                    selector = null
                    profileId = it.id
                    semesterId = null
                    viewModel.selectProfile(it.id)
                }
            },
        )
        ImportTarget.SEMESTER -> ImportTargetSheet(
            title = stringResource(R.string.transfer_choose_semester),
            choices = state.targetSemesters,
            selected = target,
            label = { it.name },
            enabled = !disabled,
            onDismiss = { if (canInteract()) selector = null },
            onSelect = {
                if (canInteract() && option != ImportOption.NEW_PROFILE &&
                    option != ImportOption.NEW_SEMESTER && it.profileId == profileId
                ) {
                    selector = null
                    semesterId = it.id
                    viewModel.clearImportPreview()
                }
            },
        )
        null -> Unit
    }
}

/** 接收包类型和完整性状态同时可见，窄屏允许状态换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VerifiedPackageBadges(type: DawnShareType) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DawnStatusPill(stringResource(R.string.transfer_verified), scheme.secondaryContainer, scheme.onSecondaryContainer)
        DawnStatusPill(stringResource(type.label()), surfaces.block, surfaces.onSurface)
    }
}

/** 忙闲文件只保留关闭与交给离线比较两种既有操作。 */
@Composable
private fun AvailabilityImportPreview(
    data: JsonObject,
    onAccept: (() -> Unit)?,
    onClose: () -> Unit,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier,
) {
    TransferPageWithActions(
        modifier = modifier,
        active = active,
        bottomSpacing = 8.dp,
        content = {
            item {
                DawnGroupCard(title = stringResource(R.string.transfer_preview), contentPadding = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VerifiedPackageBadges(DawnShareType.AVAILABILITY)
                        Text(
                            stringResource(R.string.transfer_date_span, data.get("startAt").asString, data.get("endAt").asString),
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        )
                        Text(
                            stringResource(R.string.transfer_expiration, data.get("expiresAt").asString),
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        )
                    }
                }
            }
        },
    ) {
        if (onAccept == null) {
            OutlinedButton(onClick = onClose, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.transfer_close))
            }
        } else {
            TransferActionPair(
                leading = { buttonModifier ->
                    OutlinedButton(onClick = onClose, enabled = enabled, modifier = buttonModifier) {
                        Text(stringResource(R.string.transfer_close))
                    }
                },
                trailing = { buttonModifier ->
                    Button(onClick = onAccept, enabled = enabled, modifier = buttonModifier) {
                        Text(stringResource(R.string.transfer_add_to_availability))
                    }
                },
            )
        }
    }
}

/** 仅展示已验证包和仓库返回的预检结果，选择变化后预检由上层作废。 */
@Composable
private fun ImportSummary(
    type: DawnShareType,
    coursesOnly: Boolean,
    school: String,
    semester: JsonObject,
    periodCount: Int,
    courseCount: Int,
    adjustmentCount: Int,
    includesTeacher: Boolean,
    includesLocation: Boolean,
    prepared: SharedScheduleImportPreview?,
    skippedCourses: Int?,
) {
    DawnGroupCard(contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VerifiedPackageBadges(type)
            if (school.isNotBlank()) {
                Text(school, style = MaterialTheme.typography.titleLarge)
            }
            Text(semester.get("name").asString, style = MaterialTheme.typography.titleMedium.tabularNumbers())
            val metrics = listOf(
                stringResource(R.string.transfer_start_date_label) to semester.get("startDate").asString,
                stringResource(R.string.transfer_calendar_label) to
                    if (coursesOnly) stringResource(R.string.transfer_calendar_weeks, semester.get("weekCount").asInt)
                    else stringResource(R.string.transfer_calendar_metric, semester.get("weekCount").asInt, periodCount),
                stringResource(R.string.transfer_course_count_label) to stringResource(R.string.transfer_number, courseCount),
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 256.dp || LocalDensity.current.fontScale >= 1.3f) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        metrics.forEach { (label, value) -> ImportMetric(label, value, Modifier.fillMaxWidth()) }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        metrics.forEach { (label, value) -> ImportMetric(label, value, Modifier.weight(1f)) }
                    }
                }
            }
            if (coursesOnly) {
                Text(stringResource(R.string.transfer_courses_only_import), style = MaterialTheme.typography.bodySmall)
            } else if (adjustmentCount > 0) {
                Text(stringResource(R.string.transfer_adjustment_count, adjustmentCount), style = MaterialTheme.typography.bodySmall)
            }
            if (includesTeacher || includesLocation) {
                val summary = when {
                    includesTeacher && includesLocation -> R.string.transfer_contains_teacher_location
                    includesTeacher -> R.string.transfer_contains_teacher
                    else -> R.string.transfer_contains_location
                }
                Text(stringResource(summary), style = MaterialTheme.typography.bodySmall)
            }
            if (prepared != null) {
                if (prepared.priorImport != null) {
                    DawnInlineBanner(DawnHealthTone.ATTENTION, stringResource(R.string.transfer_reused_receipt))
                } else {
                    DawnInlineBanner(
                        tone = if (prepared.coursesToRemove > 0) DawnHealthTone.ATTENTION else DawnHealthTone.READY,
                        title = stringResource(R.string.transfer_estimated_changes, prepared.coursesToAdd, prepared.coursesToRemove),
                        detail = skippedCourses?.let { stringResource(R.string.transfer_existing_courses, it) },
                    )
                }
                prepared.targetRevision?.let {
                    Text(
                        stringResource(R.string.transfer_target_revision, it.revision),
                        style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 摘要数据与作息节次使用一致的块级表面。 */
@Composable
private fun ImportMetric(label: String, value: String, modifier: Modifier) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Surface(
        modifier = modifier,
        color = surfaces.block,
        contentColor = surfaces.onSurface,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
        }
    }
}

/** 使用稳定两列排布，最后一条单独占半行。 */
@Composable
private fun SectionTimeGrid(periods: List<JsonObject>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        periods.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { period ->
                    ImportMetric(
                        label = stringResource(R.string.transfer_single_period, period.get("section").asInt),
                        value = stringResource(R.string.transfer_period_times, period.get("startTime").asString,
                            period.get("endTime").asString),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** 停课、移动与套用保留各自的来源日期和动作语义。 */
@Composable
private fun TeachingDayRule(rule: TeachingDayOverride) {
    val first = rule.firstDate.toString()
    val original = rule.teachingDate?.toString()
    Text(
        if (original == null) {
            stringResource(R.string.transfer_suspended_days, first, rule.lastDate.toString())
        } else {
            stringResource(if (rule.moveOriginal) R.string.transfer_moved_day else R.string.transfer_copied_day, first, original)
        },
        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportCourseActions(
    selectedCount: Int,
    courseCount: Int,
    enabled: Boolean,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    DawnGroupCard(title = stringResource(R.string.transfer_course_count_label), contentPadding = PaddingValues(horizontal = 12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            DawnStatusPill(
                stringResource(R.string.transfer_selection_count, selectedCount, courseCount),
                surfaces.block,
                surfaces.onSurface,
            )
            TextButton(
                onClick = onSelectAll,
                enabled = enabled && selectedCount < courseCount,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.transfer_select_all)) }
            TextButton(
                onClick = onClear,
                enabled = enabled && selectedCount > 0,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.transfer_clear_selection)) }
        }
    }
}

/** 目标状态留在预览页，标准选择面板可以独立于回收的列表项关闭。 */
@Composable
private fun <T> ImportTargetSheet(
    title: String,
    choices: List<T>,
    selected: T?,
    label: (T) -> String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    DawnSelectionSheet(title = title, onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            choices.forEachIndexed { index, value ->
                DawnRadioRow(
                    title = label(value),
                    selected = value == selected,
                    enabled = enabled,
                    showDivider = index > 0,
                    onClick = { onSelect(value) },
                )
            }
        }
    }
}

private fun ImportFailure.label(): Int = when (this) {
    ImportFailure.CALENDAR_OUTSIDE_TERM -> R.string.transfer_calendar_outside
    ImportFailure.CALENDAR_CONFLICT -> R.string.transfer_calendar_conflict
    ImportFailure.RECEIPT_EXPIRED -> R.string.transfer_receipt_expired
    ImportFailure.PREVIEW -> R.string.transfer_preview_error
    ImportFailure.COMMIT -> R.string.transfer_commit_error
    ImportFailure.UNDO -> R.string.transfer_undo_error
}
