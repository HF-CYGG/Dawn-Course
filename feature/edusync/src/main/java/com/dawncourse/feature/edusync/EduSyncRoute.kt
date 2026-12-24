package com.dawncourse.feature.edusync

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dawncourse.core.domain.edusync.EduSyncCapability
import com.dawncourse.core.domain.edusync.EduSyncChange
import com.dawncourse.core.domain.edusync.EduSyncField
import com.dawncourse.core.domain.edusync.EduSyncInvalidation
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.core.domain.edusync.EduSyncReview
import com.dawncourse.core.domain.edusync.EduSyncReviewDecision
import com.dawncourse.core.domain.edusync.EduSyncReviewExpiredException
import com.dawncourse.core.domain.edusync.EduSyncRisk
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncTarget
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.ui.components.DawnSyncConnectionIndicator
import com.dawncourse.core.ui.components.DawnSyncConnectionState
import com.dawncourse.core.ui.components.DawnSyncListItem
import com.dawncourse.core.ui.components.DawnSyncSection
import com.dawncourse.core.ui.components.DawnSyncTonalButton
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import com.dawncourse.core.ui.theme.tabularNumbers
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** 以当前来源显示持久历史；有独立前台授权入口时才允许新建教务运行。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EduSyncRoute(
    target: EduSyncTarget?,
    provider: SyncProviderType?,
    hasAuthorizedForegroundEntry: Boolean,
    onBack: () -> Unit,
    onOpenAuthorization: (EduSyncRun) -> Unit,
    onOpenSourceHelp: () -> Unit,
    onOpenLegacyForeground: () -> Unit,
    onCourseDetails: (ScheduleScope, Long) -> Unit,
    onNotificationDetails: (EduSyncRun) -> Unit,
    onCommitted: (EduSyncRun) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EduSyncViewModel = hiltViewModel(),
    onOpenBinding: (() -> Unit)? = null,
    bindingFocusRequester: FocusRequester? = null,
) {
    val capability = viewModel.capability(provider, hasAuthorizedForegroundEntry)
    val historyFlow = remember(target, viewModel) { target?.let(viewModel::history) ?: flowOf(emptyList()) }
    val history by historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scopedHistory = history.filter { it.lease.target == target && it.lease.provider == provider }
    val latest = scopedHistory.firstOrNull()
    val pendingReview = scopedHistory.firstOrNull { it.state == EduSyncState.CONFLICT_PENDING && it.invalidation == null }
    var review by remember(target) { mutableStateOf<EduSyncReview?>(null) }
    var decisions by remember(target, review?.runId) { mutableStateOf(emptyMap<String, EduSyncReviewDecision>()) }
    var busy by remember(target) { mutableStateOf(false) }
    var rejected by remember(target) { mutableStateOf(false) }
    var expiredRunId by remember(target) { mutableStateOf<String?>(null) }
    var dismissedExpiry by remember(target, latest?.id) { mutableStateOf(false) }
    var reviewAttempt by remember(target) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val currentReview = review?.takeIf { it.runId == pendingReview?.id && it.runId != expiredRunId }
    val reviewRun = scopedHistory.firstOrNull { it.id == review?.runId && it.invalidation == null }
    val visibleReview = currentReview ?: review?.takeIf { reviewRun?.state == EduSyncState.COMMITTING }
    val completedReview = review?.takeIf { reviewRun?.state in eduSyncCommittedStages }
    val reviewVisibility = remember(review?.runId) { MutableTransitionState(visibleReview != null) }
    reviewVisibility.targetState = visibleReview != null
    LaunchedEffect(completedReview?.runId, reviewVisibility.isIdle) {
        if (completedReview != null && reviewVisibility.isIdle && !reviewVisibility.currentState) {
            review = null
        }
    }
    val showExpiry = !dismissedExpiry && latest != null &&
        (expiredRunId == latest.id || latest.invalidation == EduSyncInvalidation.REVIEW_EXPIRED)
    val manualProvider = provider == SyncProviderType.ZF || provider == SyncProviderType.QIDI
    val canStartForegroundRun = target != null && hasAuthorizedForegroundEntry
    val running = latest?.invalidation == null && latest?.state in eduSyncActiveStages

    // 读取审阅时沿用仓库的作用域、代际和过期检查，旧来源切换后立即退出显示。
    LaunchedEffect(target, pendingReview?.id, reviewAttempt) {
        val runId = pendingReview?.id ?: return@LaunchedEffect
        if (review?.runId == runId) return@LaunchedEffect
        rejected = false
        val result = viewModel.readReview(runId)
        result.onSuccess { review = it }
        when (result.exceptionOrNull()) {
            null -> Unit
            is EduSyncReviewExpiredException -> expiredRunId = runId
            else -> rejected = true
        }
    }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        rejected = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: EduSyncReviewExpiredException) {
                expiredRunId = pendingReview?.id
                dismissedExpiry = false
            } catch (_: Exception) {
                rejected = true
            } finally {
                busy = false
            }
        }
    }

    fun openCheck() {
        if (busy) return
        when {
            target != null && hasAuthorizedForegroundEntry ->
                perform { onOpenAuthorization(viewModel.foreground(target).getOrThrow()) }
            manualProvider -> onOpenLegacyForeground()
            else -> onOpenSourceHelp()
        }
    }

    val palette = rememberDawnSyncBackupPalette()
    val reducedMotion = LocalReducedMotion.current
    val title = stringResource(R.string.edu_sync_backup_title)
    val providerLabel = when (provider) {
        SyncProviderType.ZF -> stringResource(R.string.edu_sync_backup_zf)
        SyncProviderType.QIDI -> stringResource(R.string.edu_sync_backup_qidi)
        else -> null
    }
    val dateLocale = LocalConfiguration.current.locales[0]
    val dateTime = remember(dateLocale) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, dateLocale) }

    Scaffold(
        modifier = modifier.semantics { paneTitle = title },
        containerColor = palette.surfaceL0,
        contentColor = palette.textPrimary,
        topBar = {
            TopAppBar(
                title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.edu_back))
                    }
                },
                expandedHeight = TopAppBarDefaults.TopAppBarExpandedHeight,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.surfaceL0,
                    scrolledContainerColor = palette.surfaceL0,
                    navigationIconContentColor = palette.textPrimary,
                    titleContentColor = palette.textPrimary,
                ),
            )
        },
    ) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                Modifier.widthIn(max = 632.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item("status") {
                    DawnSyncSection(
                        title = stringResource(R.string.edu_sync_backup_status),
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                    ) {
                        val capabilityName = when {
                            providerLabel != null -> stringResource(R.string.edu_sync_backup_level, capability.name, providerLabel)
                            capability == EduSyncCapability.L0 -> stringResource(R.string.edu_sync_backup_manual)
                            else -> stringResource(R.string.edu_sync_backup_level, capability.name, stringResource(capability.label()))
                        }
                        DawnSyncListItem(
                            title = capabilityName,
                            subtitle = stringResource(
                                when {
                                    showExpiry -> R.string.edu_review_expired
                                    latest != null -> latest.label()
                                    else -> capability.label()
                                },
                            ),
                            trailing = onOpenBinding?.let { open ->
                                {
                                    DawnSyncTonalButton(
                                        label = stringResource(
                                            if (providerLabel == null) R.string.edu_sync_backup_bind else R.string.edu_sync_backup_edit,
                                        ),
                                        onClick = open,
                                        modifier = bindingFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier,
                                        enabled = !busy,
                                    )
                                }
                            },
                            showDivider = true,
                        )
                        DawnSyncListItem(
                            title = stringResource(when {
                                canStartForegroundRun -> R.string.edu_sync_backup_check
                                manualProvider -> R.string.edu_sync_backup_manual_preview
                                else -> R.string.edu_sync_backup_open_import
                            }),
                            onClick = ::openCheck,
                            enabled = !running && !busy && pendingReview == null,
                            trailing = if (running || busy) {
                                { DawnSyncConnectionIndicator(DawnSyncConnectionState.Checking) }
                            } else null,
                        )
                        if (target != null && provider != null && capability == EduSyncCapability.L2 &&
                            pendingReview == null && !running
                        ) DawnSyncListItem(
                            title = stringResource(R.string.edu_background_check),
                            enabled = !busy,
                            onClick = { perform { viewModel.background(target, provider).getOrThrow() } },
                        )
                        if (showExpiry) {
                            DawnSyncListItem(
                                title = stringResource(R.string.edu_close_review),
                                onClick = { dismissedExpiry = true },
                            )
                        }
                        val cancelRun = pendingReview ?: latest?.takeIf {
                            it.state in eduSyncActiveStages && it.state != EduSyncState.COMMITTING
                        }
                        if (cancelRun != null) DawnSyncListItem(
                            title = stringResource(R.string.edu_cancel),
                            enabled = !busy,
                            onClick = { perform { viewModel.cancel(cancelRun.id).getOrThrow() } },
                        )
                        if (latest?.state == EduSyncState.COMMITTING) DawnSyncListItem(
                            title = stringResource(R.string.edu_resume),
                            enabled = !busy,
                            onClick = {
                                perform {
                                    val run = viewModel.resume(latest.id).getOrThrow()
                                    if (run.state == EduSyncState.NOTIFYING) onCommitted(run)
                                }
                            },
                        )
                        if (latest != null && latest.state == EduSyncState.NOTIFYING &&
                            latest.canOpenNotificationDetails()
                        ) DawnSyncListItem(
                            title = stringResource(R.string.edu_notifications),
                            onClick = { onNotificationDetails(latest) },
                            showChevron = true,
                        )
                        if (latest?.state == EduSyncState.NEEDS_AUTHENTICATION && manualProvider) DawnSyncListItem(
                            title = stringResource(R.string.edu_reauthorize),
                            onClick = ::openCheck,
                            enabled = !busy,
                            showChevron = true,
                        )
                        if (latest?.state in eduSyncSourceHelpStages) DawnSyncListItem(
                            title = stringResource(R.string.edu_source_help),
                            onClick = onOpenSourceHelp,
                            showChevron = true,
                        )
                        if (rejected) DawnSyncListItem(
                            title = stringResource(R.string.edu_rejected),
                            onClick = if (pendingReview != null && currentReview == null) ({ reviewAttempt++ }) else null,
                        )
                    }
                }
                if (visibleReview != null || completedReview != null) {
                    item("review") {
                        val direction = LocalLayoutDirection.current
                        AnimatedVisibility(
                            visibleState = reviewVisibility,
                            modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                            enter = if (reducedMotion) EnterTransition.None else fadeIn(),
                            exit = if (reducedMotion) ExitTransition.None else fadeOut() + slideOutHorizontally(
                                animationSpec = tween(DawnMotionTokens.DURATION_SYNC_DRAWER_MS, easing = DawnMotionTokens.EaseSyncDrawer),
                                targetOffsetX = { width -> if (direction == LayoutDirection.Ltr) width / 5 else -width / 5 },
                            ),
                        ) {
                            val shown = visibleReview ?: completedReview ?: return@AnimatedVisibility
                            val isLiveReview = visibleReview != null
                            EduSyncReviewSection(
                                review = shown,
                                choices = decisions,
                                enabled = !busy && currentReview != null,
                                modifier = if (isLiveReview) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() },
                                onChoice = { id, choice -> decisions = decisions + (id to choice) },
                                onCourseDetails = { id -> target?.let { onCourseDetails(it.scope, id) } },
                                onApply = {
                                    val submitted = decisions
                                    perform {
                                        val run = viewModel.apply(shown.runId, submitted).getOrThrow()
                                        if (run.state == EduSyncState.NOTIFYING) onCommitted(run)
                                    }
                                },
                            )
                        }
                    }
                }
                item("history") {
                    EduSyncHistory(
                        history = scopedHistory,
                        dateTime = dateTime,
                        onNotificationDetails = onNotificationDetails,
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

/** 行内选择只修改当前审阅的决策，完整批次经明确确认后才交给仓库。 */
@Composable
private fun EduSyncReviewSection(
    review: EduSyncReview,
    choices: Map<String, EduSyncReviewDecision>,
    enabled: Boolean,
    modifier: Modifier,
    onChoice: (String, EduSyncReviewDecision) -> Unit,
    onCourseDetails: (Long) -> Unit,
    onApply: () -> Unit,
) {
    val required = review.changes.filter { it.requiresDecision }
    val complete = choices.size == required.size && required.all { change ->
        choices[change.id] == EduSyncReviewDecision.KEEP_LOCAL ||
            (change.canAdoptRemote && choices[change.id] == EduSyncReviewDecision.ADOPT_REMOTE)
    }
    DawnSyncSection(title = stringResource(R.string.edu_sync_backup_pending, review.changes.size), modifier = modifier) {
        review.risks.sortedBy { it.ordinal }.forEach { risk ->
            DawnSyncListItem(title = stringResource(risk.label()), showDivider = true)
        }
        review.changes.forEach { change ->
            key(change.id) {
                ReviewRow(change, choices[change.id], enabled, { onChoice(change.id, it) }, onCourseDetails)
            }
        }
        DawnSyncListItem(
            title = stringResource(R.string.edu_sync_backup_apply_batch),
            subtitle = stringResource(R.string.edu_sync_backup_batch_help, choices.size, required.size),
            enabled = enabled && complete,
            onClick = { if (enabled && complete) onApply() },
        )
    }
}

@Composable
private fun ReviewRow(
    change: EduSyncChange,
    choice: EduSyncReviewDecision?,
    enabled: Boolean,
    select: (EduSyncReviewDecision) -> Unit,
    onDetails: (Long) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val palette = rememberDawnSyncBackupPalette()
    val primary = change.after ?: change.before
    val original = change.before
    val proposed = change.after
    val missing = stringResource(R.string.edu_empty_field)
    val originalSlot = courseSlot(original)
    val proposedSlot = courseSlot(proposed)
    val changedLocation = original != null && proposed != null && original.location != proposed.location
    val differences = when {
        original == null || proposed == null -> originalSlot to proposedSlot
        original.location != proposed.location -> original.location.ifBlank { missing } to proposed.location.ifBlank { missing }
        originalSlot != proposedSlot -> originalSlot to proposedSlot
        original.name != proposed.name -> original.name to proposed.name
        original.teacher != proposed.teacher -> original.teacher.ifBlank { missing } to proposed.teacher.ifBlank { missing }
        else -> courseWeeks(original) to courseWeeks(proposed)
    }
    val summary = buildAnnotatedString {
        append(differences.first)
        withStyle(SpanStyle(color = palette.accent)) { append(" → ") }
        append(differences.second)
        if (changedLocation) append(" · $proposedSlot")
    }
    val choiceLabel = when (choice) {
        EduSyncReviewDecision.KEEP_LOCAL -> stringResource(R.string.edu_keep_selected)
        EduSyncReviewDecision.ADOPT_REMOTE -> stringResource(R.string.edu_adopt_selected)
        null -> ""
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackActions = maxWidth < 300.dp || LocalDensity.current.fontScale > 1.2f
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f)
                        .semantics { if (choiceLabel.isNotEmpty()) stateDescription = choiceLabel }
                        .clickable(enabled = enabled, onClickLabel = stringResource(
                            if (expanded) R.string.edu_sync_backup_close_details else R.string.edu_sync_backup_open_details,
                        )) { expanded = !expanded }
                        .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(primary?.name.orEmpty(), color = palette.textPrimary, fontSize = 15.sp, lineHeight = 20.25.sp)
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                        fontSize = 12.5.sp,
                        lineHeight = 17.5.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!stackActions && change.requiresDecision) ReviewActions(change, choice, enabled, select)
            }
            if (stackActions && change.requiresDecision) Row(Modifier.padding(start = 16.dp)) {
                ReviewActions(change, choice, enabled, select)
            }
            DawnUnfold(expanded = expanded) {
                Column {
                    DawnSyncListItem(
                        title = stringResource(R.string.edu_local_value),
                        subtitle = courseDetail(change.before),
                    )
                    DawnSyncListItem(
                        title = stringResource(R.string.edu_remote_value),
                        subtitle = courseDetail(change.after),
                    )
                    change.update?.let { update ->
                        if (update.conflicts.isNotEmpty()) DawnSyncListItem(
                            title = stringResource(R.string.edu_conflict_fields_title),
                            subtitle = fieldList(update.conflicts),
                        )
                        if (update.protectedFields.isNotEmpty()) DawnSyncListItem(
                            title = stringResource(R.string.edu_protected_fields_title),
                            subtitle = fieldList(update.protectedFields),
                        )
                    }
                    change.before?.let { before ->
                        DawnSyncListItem(
                            title = stringResource(R.string.edu_course_details),
                            onClick = { onDetails(before.id) },
                            enabled = enabled,
                            showChevron = true,
                        )
                    }
                }
            }
            HorizontalDivider(
                Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = palette.hairline,
            )
        }
    }
}

@Composable
private fun ReviewActions(
    change: EduSyncChange,
    choice: EduSyncReviewDecision?,
    enabled: Boolean,
    select: (EduSyncReviewDecision) -> Unit,
) {
    if (change.canAdoptRemote) DawnSyncTonalButton(
        label = stringResource(
            if (choice == EduSyncReviewDecision.ADOPT_REMOTE) R.string.edu_adopt_selected else R.string.edu_sync_backup_select_apply,
        ),
        onClick = { select(EduSyncReviewDecision.ADOPT_REMOTE) },
        enabled = enabled,
    )
    val palette = rememberDawnSyncBackupPalette()
    IconButton(onClick = { select(EduSyncReviewDecision.KEEP_LOCAL) }, enabled = enabled) {
        Icon(
            Icons.Rounded.Close,
            contentDescription = stringResource(R.string.edu_sync_backup_keep_conflicts),
            modifier = Modifier.size(16.dp),
            tint = if (choice == EduSyncReviewDecision.KEEP_LOCAL) palette.accent else palette.textSecondary,
        )
    }
}

@Composable
private fun fieldList(fields: Set<EduSyncField>): String {
    val labels = mutableListOf<String>()
    for (field in fields.sortedBy { it.ordinal }) labels += stringResource(field.label())
    return labels.joinToString(" · ")
}

@Composable
private fun courseSlot(course: Course?): String {
    if (course == null) return stringResource(R.string.edu_no_course_value)
    val locale = LocalConfiguration.current.locales[0]
    val day = DayOfWeek.entries.getOrNull(course.dayOfWeek - 1)?.getDisplayName(TextStyle.SHORT, locale)
        ?: stringResource(R.string.edu_empty_field)
    return stringResource(R.string.edu_sync_backup_slot, day, course.startSection, course.startSection + course.duration - 1)
}

@Composable
private fun courseWeeks(course: Course): String {
    val parity = stringResource(when (course.weekType) {
        Course.WEEK_TYPE_ODD -> R.string.edu_odd_weeks
        Course.WEEK_TYPE_EVEN -> R.string.edu_even_weeks
        else -> R.string.edu_all_weeks
    })
    return stringResource(R.string.edu_sync_backup_weeks, course.startWeek, course.endWeek, parity)
}

@Composable
private fun courseDetail(course: Course?): String {
    if (course == null) return stringResource(R.string.edu_no_course_value)
    val missing = stringResource(R.string.edu_empty_field)
    return stringResource(
        R.string.edu_sync_backup_course_detail, course.name, course.teacher.ifBlank { missing },
        course.location.ifBlank { missing }, courseSlot(course), courseWeeks(course),
    )
}

/** 记录仅来自持久运行，提交与通知对账分别显示实际状态。 */
@Composable
private fun EduSyncHistory(
    history: List<EduSyncRun>,
    dateTime: DateFormat,
    onNotificationDetails: (EduSyncRun) -> Unit,
    modifier: Modifier = Modifier,
) {
    DawnSyncSection(title = stringResource(R.string.edu_sync_backup_history), modifier = modifier) {
        if (history.isEmpty()) DawnSyncListItem(title = stringResource(R.string.edu_empty_history))
        history.forEachIndexed { index, run ->
            val canOpen = run.canOpenNotificationDetails()
            val date = dateTime.format(Date(run.updatedAt))
            DawnSyncListItem(
                title = stringResource(run.label()),
                subtitle = if (run.committedRevision != null && run.invalidation == null &&
                    run.state in eduSyncCommittedStages && run.appliedCount > 0
                ) {
                    stringResource(R.string.edu_history_row, date, run.appliedCount)
                } else date,
                onClick = if (canOpen) ({ onNotificationDetails(run) }) else null,
                showChevron = canOpen,
                showDivider = index < history.lastIndex,
            )
        }
    }
}

/** 恢复后仍可显示历史摘要，只有具备有效提交修订的记录可进入通知详情。 */
private fun EduSyncRun.canOpenNotificationDetails(): Boolean =
    invalidation == null && committedRevision != null &&
        (state == EduSyncState.SUCCESS || state == EduSyncState.NOTIFYING)

private val eduSyncActiveStages = setOf(
    EduSyncState.QUEUED, EduSyncState.FETCHING, EduSyncState.PARSING, EduSyncState.VALIDATING,
    EduSyncState.DIFFING, EduSyncState.COMMITTING, EduSyncState.RETRY_SCHEDULED,
)

private val eduSyncCommittedStages = setOf(EduSyncState.SUCCESS, EduSyncState.NOTIFYING, EduSyncState.NO_CHANGES)

private val eduSyncSourceHelpStages = setOf(
    EduSyncState.PARSE_FAILED, EduSyncState.VALIDATION_FAILED, EduSyncState.NEEDS_CAMPUS_NETWORK,
)

/** UI 层只读运行历史，通过领域接口提交明确的用户动作。 */
@HiltViewModel
class EduSyncViewModel @Inject constructor(private val repository: EduSyncRepository, private val jobs: EduSyncJobs) : ViewModel() {
    fun capability(provider: SyncProviderType?, hasAuthorizedForegroundEntry: Boolean) = jobs.capability(provider, hasAuthorizedForegroundEntry)
    fun history(target: EduSyncTarget): Flow<List<EduSyncRun>> = repository.observeHistory(target)
    suspend fun foreground(target: EduSyncTarget) = jobs.startForeground(target)
    suspend fun background(target: EduSyncTarget, provider: SyncProviderType) = jobs.enqueueBackground(target, provider)
    suspend fun cancel(runId: String) = repository.reportStage(runId, EduSyncState.CANCELED)
    suspend fun readReview(runId: String) = repository.readReview(runId)
    suspend fun apply(runId: String, decisions: Map<String, EduSyncReviewDecision>) = repository.applyReview(runId, decisions)
    suspend fun resume(runId: String) = repository.resumeCommit(runId)
}

@StringRes
private fun EduSyncCapability.label() = when (this) {
    EduSyncCapability.L0 -> R.string.edu_capability_manual
    EduSyncCapability.L1 -> R.string.edu_capability_foreground
    EduSyncCapability.L2 -> R.string.edu_capability_background
    EduSyncCapability.L3 -> R.string.edu_capability_renewal
    EduSyncCapability.L4 -> R.string.edu_capability_incremental
}

@StringRes
private fun EduSyncRisk.label() = when (this) {
    EduSyncRisk.CONFIRMED_EMPTY -> R.string.edu_risk_empty
    EduSyncRisk.LARGE_REMOVAL -> R.string.edu_risk_removal
    EduSyncRisk.MANUAL_MATCH -> R.string.edu_risk_match
    EduSyncRisk.LOCAL_CHANGES -> R.string.edu_risk_local
}

@StringRes
private fun EduSyncRun.label() = when (invalidation) {
    EduSyncInvalidation.REVIEW_EXPIRED -> R.string.edu_review_expired
    EduSyncInvalidation.AUTHORIZATION_CHANGED -> R.string.edu_authorization_changed
    EduSyncInvalidation.TARGET_CHANGED -> R.string.edu_target_changed
    else -> state.label()
}

@StringRes
private fun EduSyncField.label() = when (this) {
    EduSyncField.NAME -> R.string.edu_field_name
    EduSyncField.TEACHER -> R.string.edu_field_teacher
    EduSyncField.LOCATION -> R.string.edu_field_location
    EduSyncField.DAY -> R.string.edu_field_day
    EduSyncField.START_SECTION -> R.string.edu_field_start_section
    EduSyncField.DURATION -> R.string.edu_field_duration
    EduSyncField.START_WEEK -> R.string.edu_field_start_week
    EduSyncField.END_WEEK -> R.string.edu_field_end_week
    EduSyncField.WEEK_TYPE -> R.string.edu_field_week_type
}

@StringRes
private fun EduSyncState.label() = when (this) {
    EduSyncState.IDLE -> R.string.edu_idle
    EduSyncState.QUEUED -> R.string.edu_queued
    EduSyncState.FETCHING -> R.string.edu_fetching
    EduSyncState.PARSING -> R.string.edu_parsing
    EduSyncState.VALIDATING -> R.string.edu_validating
    EduSyncState.DIFFING -> R.string.edu_diffing
    EduSyncState.COMMITTING -> R.string.edu_committing
    EduSyncState.NOTIFYING -> R.string.edu_notifying
    EduSyncState.SUCCESS -> R.string.edu_success
    EduSyncState.NO_CHANGES -> R.string.edu_no_changes
    EduSyncState.NEEDS_AUTHENTICATION -> R.string.edu_authentication
    EduSyncState.NEEDS_CAMPUS_NETWORK -> R.string.edu_campus
    EduSyncState.PARSE_FAILED -> R.string.edu_parse_failed
    EduSyncState.VALIDATION_FAILED -> R.string.edu_validation_failed
    EduSyncState.CONFLICT_PENDING -> R.string.edu_conflict
    EduSyncState.NETWORK_FAILED -> R.string.edu_network_failed
    EduSyncState.RETRY_SCHEDULED -> R.string.edu_retry_scheduled
    EduSyncState.CANCELED -> R.string.edu_canceled
}
