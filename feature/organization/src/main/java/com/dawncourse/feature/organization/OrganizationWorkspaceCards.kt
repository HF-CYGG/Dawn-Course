package com.dawncourse.feature.organization

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.organization.OrganizationAssignment
import com.dawncourse.core.domain.organization.OrganizationConflictReason
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationResponse
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationScheduleState
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.theme.LocalReducedMotion
import java.time.Instant
import java.time.format.DateTimeFormatter

/** 在同一张卡片里移动有稳定 ID 的行，删除的行立即退出组合。 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun <T> OrganizationGroupedRows(
    rows: List<T>,
    rowKey: (T) -> OrganizationId,
    animate: Boolean = true,
    rowContent: @Composable (row: T, showDivider: Boolean, modifier: Modifier) -> Unit,
) {
    val content: @Composable (Modifier) -> Unit = { placement ->
        // 行列同时补间高度，移除行时卡片末端随剩余行收合。
        Column(placement.fillMaxWidth()) {
            rows.forEachIndexed { index, row ->
                key(rowKey(row)) {
                    rowContent(row, index < rows.lastIndex, placement)
                }
            }
        }
    }
    if (animate && !LocalReducedMotion.current) {
        LookaheadScope {
            content(Modifier.animateBounds(lookaheadScope = this))
        }
    } else {
        content(Modifier)
    }
}

/** 预览明确的授权范围和失效时间，只有用户确认时才上传纯时段。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrganizationGrantCard(
    state: OrganizationScreenState,
    formatter: DateTimeFormatter,
    editor: OrganizationGrantEditor?,
    viewModel: OrganizationViewModel,
    onPreview: () -> Unit,
    onConfirm: (OrganizationGrant) -> Unit,
    canAct: () -> Boolean,
) {
    val currentEditor by rememberUpdatedState(editor)
    var picking by remember(editor) { mutableStateOf<GrantDateField?>(null) }
    val availability = state.availability
    var confirmRevoke by remember(state.selected?.id, availability?.version) { mutableStateOf(false) }
    val enabled = !state.busy && !state.canRetry
    val canShare = state.selected?.role?.canShareAvailability == true
    val live = availability?.grant
    val now = Instant.now()
    val preview = editor?.visiblePreview(state, now)
    val grantExpired = rememberOrganizationExpired(live?.expiresAt)
    val previewExpired = rememberOrganizationExpired(preview?.expiresAt)
    DawnGroupCard(title = stringResource(R.string.org_availability), contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val active = live != null && !grantExpired
            OrganizationStatus(
                stringResource(when {
                    active -> R.string.org_grant_active
                    live != null -> R.string.org_grant_expired
                    else -> R.string.org_no_grant
                }),
                if (active) DawnGlyphTone.Teal else DawnGlyphTone.Neutral,
            )
            OrganizationBlock(Modifier.fillMaxWidth()) {
                OrganizationDetail(stringResource(R.string.org_availability_scope))
            }
            if (live != null) {
                OrganizationDetail(stringResource(R.string.org_grant_range, formatter.format(live.coverage.start), formatter.format(live.coverage.end)))
                OrganizationDetail(stringResource(R.string.org_expires, formatter.format(live.expiresAt)))
            }
            if (canShare && editor != null) {
                OrganizationPairedActions(
                    first = { fieldModifier ->
                        OrganizationPickerField(
                            stringResource(R.string.org_first_day), editor.first.toString(), enabled,
                            onClick = { picking = GrantDateField.FIRST }, modifier = fieldModifier,
                        )
                    },
                    second = { fieldModifier ->
                        OrganizationPickerField(
                            stringResource(R.string.org_last_day), editor.last.toString(), enabled,
                            onClick = { picking = GrantDateField.LAST }, modifier = fieldModifier,
                        )
                    },
                )
                if (!editor.rangeValid) DawnInlineBanner(DawnHealthTone.ATTENTION, stringResource(R.string.org_grant_invalid_dates))
                val previewPress = remember { MutableInteractionSource() }
                val previewEnabled = editor.canPreview(state)
                FilledTonalButton(
                    onClick = onPreview,
                    modifier = Modifier.fillMaxWidth().organizationButton(previewPress, previewEnabled),
                    interactionSource = previewPress, enabled = previewEnabled,
                ) { Text(stringResource(R.string.org_preview_grant)) }
                if (preview != null && !previewExpired) {
                    OrganizationDetail(stringResource(R.string.org_grant_range, formatter.format(preview.coverage.start), formatter.format(preview.coverage.end)))
                    OrganizationDetail(stringResource(R.string.org_expires, formatter.format(preview.expiresAt)))
                    OrganizationPairedActions(
                        first = { statModifier ->
                            OrganizationBlock(statModifier) {
                                OrganizationDetail(stringResource(R.string.org_grant_busy_count, preview.busy.size))
                            }
                        },
                        second = { statModifier ->
                            OrganizationBlock(statModifier) {
                                OrganizationDetail(stringResource(R.string.org_grant_unknown_count, preview.unknown.size))
                            }
                        },
                    )
                    val sharePress = remember { MutableInteractionSource() }
                    Button(
                        onClick = { onConfirm(preview) },
                        modifier = Modifier.fillMaxWidth().organizationButton(sharePress, enabled),
                        interactionSource = sharePress, enabled = enabled,
                    ) {
                        Text(stringResource(R.string.org_share_grant))
                    }
                }
            } else if (canShare) {
                OrganizationDetail(stringResource(R.string.org_need_semester))
            }
            if (live != null) {
                val revokePress = remember { MutableInteractionSource() }
                OutlinedButton(
                    onClick = { if (canAct()) confirmRevoke = true },
                    modifier = Modifier.fillMaxWidth().organizationButton(revokePress, enabled),
                    interactionSource = revokePress, enabled = enabled,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.org_revoke)) }
            }
        }
    }
    val field = picking
    if (canShare && editor != null && field != null) {
        val starts = field == GrantDateField.FIRST
        OrganizationDateDialog(
            title = stringResource(if (starts) R.string.org_first_day else R.string.org_last_day),
            selected = if (starts) editor.first else editor.last,
            onDismiss = { picking = null },
            onSelected = {
                if (editor === currentEditor && canAct() && viewModel.state.value.selected?.role?.canShareAvailability == true) {
                    val changed = if (starts) editor.changeDates(first = it, last = editor.last)
                        else editor.changeDates(first = editor.first, last = it)
                    if (changed) viewModel.clearGrantPreview()
                }
                picking = null
            },
        )
    }
    if (confirmRevoke && live != null) DawnConfirmDialog(
        onDismissRequest = { confirmRevoke = false },
        title = stringResource(R.string.org_revoke),
        message = stringResource(R.string.org_revoke_message),
        destructive = true,
        confirmText = stringResource(R.string.org_confirm),
        cancelText = stringResource(R.string.org_cancel),
        confirmEnabled = enabled,
        closeOnAction = false,
        onConfirm = {
            confirmRevoke = false
            val current = viewModel.state.value.availability
            if (canAct() && current?.grant != null && current.version == availability?.version) {
                viewModel.revokeGrant()
            }
        },
    )
}

/** 当前授权范围正在编辑的一端。 */
private enum class GrantDateField { FIRST, LAST }

/** 候选来自服务端的合规结果。人审和发布是两个独立操作。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrganizationScheduleCard(
    state: OrganizationScreenState,
    formatter: DateTimeFormatter,
    viewModel: OrganizationViewModel,
    enabled: Boolean,
    reviewSelection: MutableState<Set<OrganizationAssignment>>,
    canAct: () -> Boolean,
    onEdit: () -> Unit,
) {
    val row = state.schedule ?: return
    val member = state.selected ?: return
    val labels = state.roster?.members.orEmpty().associate { it.id to it.displayName }
    val basic = viewModel.localSuggestions(state).associateBy { it.slotId }
    var review by reviewSelection
    var confirmPublish by remember(member.id, row.id, row.version) { mutableStateOf(false) }
    val planning = member.role.canPlan && row.state != OrganizationScheduleState.PUBLISHED
    val canPublish = canPublishOrganizationSchedule(state, review)
    DawnGroupCard(title = row.name, contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val statusTone = when (row.state) {
                OrganizationScheduleState.DRAFT -> DawnGlyphTone.Neutral
                OrganizationScheduleState.SOLVED -> DawnGlyphTone.Amber
                OrganizationScheduleState.REVIEWED -> DawnGlyphTone.Primary
                OrganizationScheduleState.PUBLISHED -> DawnGlyphTone.Teal
            }
            OrganizationStatus(stringResource(scheduleLabel(row.state)), statusTone)
            if (planning) {
                OrganizationDetail(stringResource(R.string.org_solver_contract))
                OrganizationActions {
                    val editPress = remember { MutableInteractionSource() }
                    val solvePress = remember { MutableInteractionSource() }
                    OutlinedButton(
                        onClick = { if (canAct()) onEdit() },
                        modifier = Modifier.organizationButton(editPress, enabled),
                        interactionSource = editPress, enabled = enabled,
                    ) { Text(stringResource(R.string.org_edit_draft)) }
                    Button(
                        onClick = { if (canAct()) viewModel.solve() },
                        modifier = Modifier.organizationButton(solvePress, enabled),
                        interactionSource = solvePress, enabled = enabled,
                    ) { Text(stringResource(R.string.org_solve)) }
                }
            }
            row.slots.forEach { slot ->
                key(slot.id) {
                    OrganizationBlock(Modifier.fillMaxWidth()) {
                        val assignments = row.assignments.filter { it.slotId == slot.id }
                        val option = row.candidates.find { it.slotId == slot.id }
                        OrganizationDetail(stringResource(
                            R.string.org_slot_span, formatter.format(slot.interval.start), formatter.format(slot.interval.end),
                        ))
                        if (row.state != OrganizationScheduleState.DRAFT) {
                            val assignmentGap = (slot.requiredCount - assignments.size).coerceAtLeast(0)
                            val shortage = when (row.state) {
                                OrganizationScheduleState.SOLVED -> option?.shortage ?: assignmentGap
                                OrganizationScheduleState.REVIEWED -> maxOf(assignmentGap, option?.shortage ?: 0)
                                else -> assignmentGap
                            }
                            OrganizationStatus(
                                if (shortage > 0) stringResource(R.string.org_slot_gap, shortage)
                                else stringResource(if (row.state == OrganizationScheduleState.SOLVED) {
                                    R.string.org_candidates_complete
                                } else R.string.org_slot_full),
                                if (shortage > 0) DawnGlyphTone.Amber else DawnGlyphTone.Teal,
                            )
                        }
                        if (planning) {
                            basic[slot.id]?.takeIf { state.localProfile != null }?.let { local ->
                                OrganizationDetail(stringResource(R.string.org_local_counts, local.suggestions.size, local.unknown, local.shortage))
                            }
                            if (row.state != OrganizationScheduleState.DRAFT) {
                                val candidates = (assignments.map { it.memberId } + option?.memberIds.orEmpty()).distinct()
                                candidates.forEach { id ->
                                    val assignment = OrganizationAssignment(slot.id, id)
                                    OrganizationReviewChoice(
                                        name = labels[id] ?: stringResource(R.string.org_unknown_member),
                                        checked = assignment in review,
                                        enabled = enabled,
                                        onCheckedChange = { checked ->
                                            if (canAct()) {
                                                if (!checked) review = review - assignment
                                                else if (review.count { it.slotId == slot.id } < slot.requiredCount) review = review + assignment
                                            }
                                        },
                                    )
                                }
                                val conflicts = row.conflicts.filter { it.assignment.slotId == slot.id }
                                if (conflicts.isNotEmpty()) {
                                    val reasons = conflicts.map { it.reason }.toSet()
                                    val work = if (OrganizationConflictReason.WORK_LIMIT in reasons) stringResource(R.string.org_conflict_work) else null
                                    val gap = if (OrganizationConflictReason.MIN_GAP in reasons) stringResource(R.string.org_conflict_gap) else null
                                    val detail = listOfNotNull(work, gap).joinToString("\n").takeIf { it.isNotEmpty() }
                                    DawnInlineBanner(
                                        DawnHealthTone.BLOCKED, stringResource(R.string.org_conflict_count, conflicts.size), detail,
                                    )
                                }
                            }
                        }
                        val own = member.memberId?.let { OrganizationAssignment(slot.id, it) }
                        if (row.state == OrganizationScheduleState.PUBLISHED && own != null && own in assignments &&
                            member.role.canShareAvailability
                        ) {
                            row.responses[own]?.let {
                                val accepted = it == OrganizationResponse.ACCEPTED
                                OrganizationStatus(
                                    stringResource(if (accepted) R.string.org_accepted else R.string.org_declined),
                                    if (accepted) DawnGlyphTone.Teal else DawnGlyphTone.Amber,
                                )
                            }
                            OrganizationPairedActions(
                                first = { actionModifier ->
                                    val press = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = { if (canAct()) viewModel.respond(slot.id, OrganizationResponse.ACCEPTED) },
                                        modifier = actionModifier.organizationButton(press, enabled),
                                        interactionSource = press, enabled = enabled,
                                    ) { Text(stringResource(R.string.org_accept)) }
                                },
                                second = { actionModifier ->
                                    val press = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = { if (canAct()) viewModel.respond(slot.id, OrganizationResponse.DECLINED) },
                                        modifier = actionModifier.organizationButton(press, enabled),
                                        interactionSource = press, enabled = enabled,
                                    ) { Text(stringResource(R.string.org_decline)) }
                                },
                            )
                        }
                    }
                }
            }
            if (planning && (row.state == OrganizationScheduleState.SOLVED || row.state == OrganizationScheduleState.REVIEWED)) {
                val reviewPress = remember { MutableInteractionSource() }
                FilledTonalButton(
                    onClick = { if (canAct()) viewModel.review(review.toList()) },
                    modifier = Modifier.fillMaxWidth().organizationButton(reviewPress, enabled),
                    interactionSource = reviewPress, enabled = enabled,
                ) { Text(stringResource(R.string.org_review)) }
                if (row.state == OrganizationScheduleState.REVIEWED) {
                    val publishPress = remember { MutableInteractionSource() }
                    Button(
                        onClick = { if (canAct()) confirmPublish = true },
                        modifier = Modifier.fillMaxWidth().organizationButton(publishPress, canPublish),
                        interactionSource = publishPress, enabled = canPublish,
                    ) {
                        Text(stringResource(R.string.org_publish))
                    }
                }
            }
        }
    }
    if (confirmPublish) DawnConfirmDialog(
        onDismissRequest = { confirmPublish = false },
        title = stringResource(R.string.org_publish),
        message = stringResource(R.string.org_publish_confirmation),
        confirmText = stringResource(R.string.org_confirm),
        cancelText = stringResource(R.string.org_cancel),
        confirmEnabled = canPublish,
        closeOnAction = false,
        onConfirm = {
            confirmPublish = false
            if (canAct() && canPublishOrganizationSchedule(viewModel.state.value, reviewSelection.value)) {
                viewModel.publish()
            }
        },
    )
}

/** 空集也是有效的人审结果，恢复时不能误用服务端已提交分配。 */
internal val organizationReviewSelectionSaver = Saver<Set<OrganizationAssignment>, ArrayList<String>>(
    save = { review -> ArrayList(review.flatMap { listOf(it.slotId.value, it.memberId.value) }) },
    restore = { saved ->
        saved.chunked(2).map { (slot, member) ->
            OrganizationAssignment(OrganizationId(slot), OrganizationId(member))
        }.toSet()
    },
)

/** 展示与最终确认复用相同的发布门禁。 */
internal fun canPublishOrganizationSchedule(state: OrganizationScreenState, review: Set<OrganizationAssignment>): Boolean {
    val row = state.schedule ?: return false
    val countsComplete = row.slots.isNotEmpty() && row.slots.all { slot ->
        row.assignments.count { it.slotId == slot.id } == slot.requiredCount
    }
    return state.selected?.role?.canPlan == true && row.state == OrganizationScheduleState.REVIEWED &&
        !state.busy && !state.canRetry && countsComplete && row.conflicts.isEmpty() &&
        row.candidates.none { it.shortage > 0 } && review == row.assignments.toSet()
}

/** 勾选班次候选时，整行共享一份复选语义。 */
@Composable
private fun OrganizationReviewChoice(name: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val feedback = LocalHapticFeedback.current
    DawnListRow(
        title = name,
        enabled = enabled,
        modifier = Modifier.toggleable(
            value = checked, enabled = enabled, role = Role.Checkbox,
            interactionSource = null, indication = rememberDawnPressIndication(),
            onValueChange = {
                feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
        ),
        trailing = { Checkbox(checked, onCheckedChange = null, enabled = enabled) },
    )
}

/** 保留组织服务端角色的本地化映射。 */
internal fun roleLabel(role: OrganizationRole): Int = when (role) {
    OrganizationRole.OWNER -> R.string.org_owner
    OrganizationRole.ADMIN -> R.string.org_admin
    OrganizationRole.SCHEDULER -> R.string.org_scheduler
    OrganizationRole.MEMBER -> R.string.org_member
    OrganizationRole.VIEWER -> R.string.org_viewer
}

/** 保留服务端排班状态的本地化映射。 */
internal fun scheduleLabel(status: OrganizationScheduleState): Int = when (status) {
    OrganizationScheduleState.DRAFT -> R.string.org_draft
    OrganizationScheduleState.SOLVED -> R.string.org_solved
    OrganizationScheduleState.REVIEWED -> R.string.org_reviewed
    OrganizationScheduleState.PUBLISHED -> R.string.org_published
}
