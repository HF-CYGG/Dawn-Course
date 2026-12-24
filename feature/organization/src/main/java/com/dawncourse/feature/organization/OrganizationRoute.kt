package com.dawncourse.feature.organization

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dawncourse.core.domain.organization.OrganizationFailure
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthCheckRow
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private enum class EntryDialog { CREATE, JOIN, RECOVERY }

/** 进入页面不联网。只有用户开启空间后才建立设备身份或访问组织。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrganizationRoute(
    source: OrganizationLocalSource?,
    onBack: () -> Unit,
    viewModel: OrganizationViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selected = state.selected
    val zone = source?.deviceZone ?: ZoneId.systemDefault()
    val formatter = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(zone) }
    val device = state.device
    val reducedMotion = LocalReducedMotion.current
    val idle = !state.busy && !state.canRetry

    // 退场回调只接受当前设备和工作区，权限及失败处理仍由现有动作决定。
    fun isCurrentPage(workspaceId: OrganizationId?, live: OrganizationScreenState): Boolean =
        live.device?.id == device?.id && live.selected?.id == workspaceId

    fun canUsePage(workspaceId: OrganizationId?): Boolean {
        val live = viewModel.state.value
        return isCurrentPage(workspaceId, live) && !live.busy && !live.canRetry
    }

    var entry by remember(device?.id, selected?.id) { mutableStateOf<EntryDialog?>(null) }
    var revealed by remember(device?.id, selected?.id, selected?.role?.canInvite) {
        mutableStateOf<Pair<Int, String>?>(null)
    }
    val canShareAvailability = selected?.role?.canShareAvailability == true
    val grantDates = remember(viewModel, device?.id, selected?.id, canShareAvailability, source?.scope) {
        val today = LocalDate.now(zone)
        mutableStateOf(OrganizationGrantDates(today, today.plusDays(6)))
    }
    val grantEditor = remember(grantDates, selected?.id, source) {
        if (canShareAvailability && selected != null && source != null) {
            OrganizationGrantEditor(selected.id, source, grantDates)
        } else null
    }
    val currentGrantEditor by rememberUpdatedState(grantEditor)
    val pendingGrant = grantEditor?.pending
    LaunchedEffect(grantEditor, pendingGrant) {
        if (grantEditor != null && pendingGrant != null) {
            grantEditor.completePreview(pendingGrant, viewModel.state.first { !it.busy })
        }
    }
    fun requestGrantPreview() {
        val editor = grantEditor ?: return
        if (editor !== currentGrantEditor || !canUsePage(selected?.id)) return
        val request = editor.beginPreview(viewModel.state.value) ?: return
        viewModel.clearGrantPreview()
        viewModel.previewGrant(editor.source, request.first, request.last)
    }

    fun confirmGrant(shown: OrganizationGrant) {
        val editor = grantEditor ?: return
        if (editor === currentGrantEditor && canUsePage(selected?.id) &&
            editor.canConfirm(shown, viewModel.state.value, Instant.now())
        ) {
            viewModel.shareGrant()
        }
    }

    // 编辑数据持有在列表外，作用域随组织、排班版本和明确开启的草稿会话变化。
    val schedule = state.schedule
    var draftSession by key(device?.id?.value, selected?.id?.value, selected?.role?.canPlan) {
        rememberSaveable { mutableStateOf<String?>(null) }
    }
    val editing = draftSession != null && selected?.role?.canPlan == true
    val draftEditor = if (editing && selected != null) {
        key(selected.id, schedule?.id, schedule?.version, draftSession) { rememberOrganizationDraftEditor(schedule, zone) }
    } else null
    val reviewSelection = if (selected != null && schedule != null) {
        key(device?.id?.value, selected.id, selected.role.canPlan, schedule.id, schedule.version) {
            rememberSaveable(stateSaver = organizationReviewSelectionSaver) { mutableStateOf(schedule.assignments.toSet()) }
        }
    } else null
    DawnTopBarScaffold(
        stringResource(R.string.org_title),
        onBack = {
            when {
                editing -> draftSession = null
                viewModel.state.value.selected != null -> viewModel.leaveWorkspace()
                else -> onBack()
            }
        },
    ) {
        // 丢失设备身份时直接销毁两个过渡层。正常返回时只为退场层保留组织名称。
        key(device?.id) {
            AnimatedContent(
                targetState = selected?.id,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(forward = targetState != null, reducedMotion = reducedMotion)
                },
                label = "organizationWorkspace",
            ) { pageId ->
                val active = pageId == selected?.id
                val workspaceName = selected?.takeIf { it.id == pageId }?.name
                var lastWorkspaceName by remember { mutableStateOf(workspaceName) }
                if (workspaceName != null) SideEffect { lastWorkspaceName = workspaceName }
                val pageModifier = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                val enabled = active && idle
                LazyColumn(
                    pageModifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    userScrollEnabled = active,
                ) {
                    if (active && (!state.enabled || !state.available)) item("connection") {
                        val canConnect = state.available && enabled
                        if (state.available) {
                            DawnInlineBanner(
                                kind = FeedbackKind.WARNING,
                                title = stringResource(R.string.org_offline),
                                detail = stringResource(R.string.org_opt_in),
                                actionLabel = if (canConnect) stringResource(R.string.org_connect) else null,
                                onAction = if (canConnect) ({
                                    val live = viewModel.state.value
                                    if (live.available && !live.enabled && !live.busy && !live.canRetry) viewModel.enable()
                                }) else null,
                            )
                        } else {
                            DawnGroupCard {
                                DawnHealthCheckRow(
                                    title = stringResource(R.string.org_connection),
                                    status = stringResource(R.string.org_unconfigured),
                                    tone = DawnHealthTone.BLOCKED,
                                    detail = stringResource(R.string.org_opt_in),
                                    grouped = true,
                                )
                            }
                        }
                    }
                    if (active && state.busy) item("progress") {
                        val label = stringResource(R.string.org_working)
                        val progress = Modifier.fillMaxWidth().semantics { contentDescription = label }
                        if (reducedMotion) {
                            HorizontalDivider(
                                progress.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
                                color = MaterialTheme.colorScheme.primary, thickness = 3.dp,
                            )
                        } else {
                            LinearProgressIndicator(progress)
                        }
                    }
                    state.failure?.takeIf { active }?.let { failure ->
                        item("failure") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val retryAt = state.retryAt
                                val canRetry = state.canRetry && !state.busy
                                val canUseRetry = {
                                    val live = viewModel.state.value
                                    isCurrentPage(pageId, live) && live.canRetry && !live.busy &&
                                        live.failure == failure && live.retryAt == retryAt
                                }
                                DawnInlineBanner(
                                    tone = if (state.canRetry) DawnHealthTone.ATTENTION else DawnHealthTone.BLOCKED,
                                    title = stringResource(failureLabel(failure)),
                                    detail = retryAt?.let { stringResource(R.string.org_retry_at, formatter.format(it)) },
                                    actionLabel = if (canRetry) stringResource(R.string.org_retry_identical) else null,
                                    onAction = if (canRetry) ({
                                        if (canUseRetry()) viewModel.retryLast()
                                    }) else null,
                                )
                                if (canRetry) {
                                    val press = remember { MutableInteractionSource() }
                                    TextButton(
                                        onClick = { if (canUseRetry()) viewModel.discardRetry() },
                                        modifier = Modifier.align(Alignment.End).organizationButton(press),
                                        interactionSource = press,
                                    ) {
                                        Text(stringResource(R.string.org_refresh_instead))
                                    }
                                }
                            }
                        }
                    }
                    if (active && state.enabled && device == null && state.available) item("identity-entry") {
                        DawnGroupCard(title = stringResource(R.string.org_identity), contentPadding = PaddingValues(16.dp)) {
                            OrganizationActions {
                                val createPress = remember { MutableInteractionSource() }
                                val recoverPress = remember { MutableInteractionSource() }
                                Button(
                                    onClick = { if (canUsePage(null)) viewModel.createDeviceSession() },
                                    modifier = Modifier.organizationButton(createPress, enabled),
                                    interactionSource = createPress, enabled = enabled,
                                ) {
                                    Text(stringResource(R.string.org_create_device_session))
                                }
                                FilledTonalButton(
                                    onClick = { if (canUsePage(null)) entry = EntryDialog.RECOVERY },
                                    modifier = Modifier.organizationButton(recoverPress, enabled),
                                    interactionSource = recoverPress, enabled = enabled,
                                ) {
                                    Text(stringResource(R.string.org_recover))
                                }
                            }
                        }
                    }
                    if (device != null) {
                        item("identity") {
                            DawnGroupCard(title = stringResource(R.string.org_identity), contentPadding = PaddingValues(16.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OrganizationDetail(stringResource(R.string.org_expires, formatter.format(device.expiresAt)))
                                    if (active) OrganizationPairedActions(
                                        first = { actionModifier ->
                                            val press = remember { MutableInteractionSource() }
                                            FilledTonalButton(
                                                onClick = {
                                                    if (canUsePage(pageId)) {
                                                        viewModel.showRecovery { revealed = R.string.org_recovery_secret to it }
                                                    }
                                                },
                                                modifier = actionModifier.organizationButton(press, enabled),
                                                interactionSource = press, enabled = enabled,
                                            ) { Text(stringResource(R.string.org_view_recovery)) }
                                        },
                                        second = { actionModifier ->
                                            val press = remember { MutableInteractionSource() }
                                            OutlinedButton(
                                                onClick = { if (canUsePage(pageId)) viewModel.signOut() },
                                                modifier = actionModifier.organizationButton(press, enabled),
                                                interactionSource = press, enabled = enabled,
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            ) { Text(stringResource(R.string.org_sign_out)) }
                                        },
                                    )
                                }
                            }
                        }
                        if (pageId == null) item("organizations") {
                            DawnGroupCard(
                                title = stringResource(R.string.org_spaces),
                                trailing = if (active) ({
                                    OrganizationRefresh(enabled) {
                                        if (canUsePage(null)) viewModel.refresh()
                                    }
                                }) else null,
                            ) {
                                if (active) Column(
                                    Modifier.fillMaxWidth().padding(PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp)),
                                ) {
                                    OrganizationActions {
                                        val createPress = remember { MutableInteractionSource() }
                                        val joinPress = remember { MutableInteractionSource() }
                                        Button(
                                            onClick = { if (canUsePage(null)) entry = EntryDialog.CREATE },
                                            modifier = Modifier.organizationButton(createPress, enabled),
                                            interactionSource = createPress, enabled = enabled,
                                        ) {
                                            Text(stringResource(R.string.org_create))
                                        }
                                        FilledTonalButton(
                                            onClick = { if (canUsePage(null)) entry = EntryDialog.JOIN },
                                            modifier = Modifier.organizationButton(joinPress, enabled),
                                            interactionSource = joinPress, enabled = enabled,
                                        ) {
                                            Text(stringResource(R.string.org_join_with_code))
                                        }
                                    }
                                }
                                OrganizationGroupedRows(state.organizations, { it.id }, animate = active) { org, divider, placement ->
                                    DawnListRow(
                                        modifier = placement,
                                        title = org.name, icon = Icons.Rounded.Groups, iconTone = DawnGlyphTone.Primary,
                                        trailing = if (active) ({ OrganizationRolePill(org.role) }) else null,
                                        showArrow = active, showDivider = divider,
                                        enabled = enabled,
                                        onClick = if (active) ({
                                            if (canUsePage(null) && viewModel.state.value.organizations.any { it.id == org.id }) {
                                                viewModel.select(org.id)
                                            }
                                        }) else null,
                                    )
                                }
                            }
                        }
                        if (pageId != null) item("workspace-header") {
                            DawnGroupCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(workspaceName ?: lastWorkspaceName.orEmpty(), style = MaterialTheme.typography.titleLarge)
                                        if (active && selected != null) OrganizationRolePill(selected.role)
                                    }
                                    if (active) OrganizationRefresh(enabled) {
                                        if (canUsePage(pageId)) viewModel.refresh()
                                    }
                                }
                            }
                        }
                        if (active && selected != null) {
                            val canAct = { canUsePage(pageId) }
                            val liveScheduleMatches = {
                                val live = viewModel.state.value.schedule
                                live?.id == schedule?.id && live?.version == schedule?.version
                            }
                            if (selected.role.canInvite) {
                                item("invites") {
                                    DawnGroupCard(title = stringResource(R.string.org_active_invites)) {
                                        val invitePress = remember { MutableInteractionSource() }
                                        FilledTonalButton(
                                            onClick = {
                                                if (canAct()) viewModel.invite { revealed = R.string.org_invite_secret to it }
                                            },
                                            enabled = enabled, interactionSource = invitePress,
                                            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 4.dp)
                                                .organizationButton(invitePress, enabled),
                                        ) { Text(stringResource(R.string.org_invite)) }
                                        if (state.invites.isEmpty()) {
                                            OrganizationDetail(
                                                stringResource(R.string.org_no_invites), Modifier.padding(16.dp),
                                            )
                                        }
                                        OrganizationGroupedRows(state.invites, { it.id }) { invite, divider, placement ->
                                            DawnListRow(
                                                modifier = placement,
                                                title = stringResource(R.string.org_invite_uses, invite.remainingUses, invite.maxUses),
                                                subtitle = stringResource(R.string.org_expires, formatter.format(invite.expiresAt)),
                                                trailing = {
                                                    Column(horizontalAlignment = Alignment.End) {
                                                        OrganizationRolePill(invite.role)
                                                        val expired = rememberOrganizationExpired(invite.expiresAt)
                                                        val revokeEnabled = enabled && !expired && invite.canRevoke(Instant.now())
                                                        val press = remember { MutableInteractionSource() }
                                                        IconButton(
                                                            onClick = {
                                                                if (canAct() && viewModel.state.value.invites.any {
                                                                        it.id == invite.id && it.canRevoke(Instant.now())
                                                                    }
                                                                ) viewModel.reviewInviteRevocation(invite.id)
                                                            },
                                                            modifier = Modifier.organizationButton(press, revokeEnabled),
                                                            interactionSource = press, enabled = revokeEnabled,
                                                        ) {
                                                            Icon(
                                                                Icons.Rounded.DeleteOutline,
                                                                contentDescription = stringResource(R.string.org_revoke_invite),
                                                                tint = if (revokeEnabled) MaterialTheme.colorScheme.error
                                                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                                            )
                                                        }
                                                    }
                                                },
                                                showDivider = divider, enabled = enabled,
                                            )
                                        }
                                        val cursor = state.nextInviteCursor
                                        if (cursor != null) {
                                            val press = remember { MutableInteractionSource() }
                                            TextButton(
                                                onClick = {
                                                    if (canAct() && viewModel.state.value.nextInviteCursor == cursor) {
                                                        viewModel.loadMoreInvites()
                                                    }
                                                },
                                                enabled = enabled,
                                                modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp)
                                                    .organizationButton(press, enabled),
                                                interactionSource = press,
                                            ) { Text(stringResource(R.string.org_more_invites)) }
                                        }
                                    }
                                }
                            }
                            item("grant") {
                                OrganizationGrantCard(
                                    state, formatter, grantEditor, viewModel,
                                    onPreview = ::requestGrantPreview, onConfirm = ::confirmGrant,
                                    canAct = canAct,
                                )
                            }
                            item("schedules") {
                                DawnGroupCard(title = stringResource(R.string.org_schedules)) {
                                    if (selected.role.canPlan) {
                                        val press = remember { MutableInteractionSource() }
                                        FilledTonalButton(
                                            onClick = {
                                                if (canAct()) {
                                                    viewModel.newSchedule()
                                                    draftSession = OrganizationId.create().value
                                                }
                                            },
                                            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 4.dp)
                                                .organizationButton(press, enabled),
                                            interactionSource = press, enabled = enabled,
                                        ) { Text(stringResource(R.string.org_new_draft)) }
                                    }
                                    if (state.schedules.isEmpty()) {
                                        OrganizationDetail(stringResource(R.string.org_no_schedules), Modifier.padding(16.dp))
                                    }
                                    OrganizationGroupedRows(state.schedules, { it.id }) { row, divider, placement ->
                                        DawnListRow(
                                            modifier = placement,
                                            title = row.name, subtitle = stringResource(scheduleLabel(row.state)),
                                            enabled = enabled, showArrow = true, showDivider = divider,
                                            onClick = {
                                                if (canAct() && viewModel.state.value.schedules.any { it.id == row.id }) {
                                                    draftSession = null
                                                    viewModel.selectSchedule(row.id)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            if (draftEditor != null) item("draft") {
                                val shownSession = draftSession
                                OrganizationDraftWizard(schedule, state.roster, zone, enabled, draftEditor,
                                    onSave = { name, slots, constraints ->
                                        if (canAct() && liveScheduleMatches() && draftSession == shownSession) {
                                            viewModel.saveSchedule(name, slots, constraints)
                                            draftSession = null
                                        }
                                    },
                                    onCancel = { draftSession = null })
                            }
                            if (!editing && reviewSelection != null) item("schedule-detail") {
                                OrganizationScheduleCard(
                                    state, formatter, viewModel, enabled, reviewSelection,
                                    canAct = { canAct() && liveScheduleMatches() && draftSession == null },
                                    onEdit = { draftSession = OrganizationId.create().value },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    fun canSubmitEntry(mode: EntryDialog): Boolean =
        canUsePage(null) && (viewModel.state.value.device == null) == (mode == EntryDialog.RECOVERY)

    entry?.let { mode ->
        OrganizationEntryDialog(mode, onClose = { entry = null }, onSubmit = submit@{ name, text ->
            if (entry != mode || !canSubmitEntry(mode)) return@submit
            entry = null
            when (mode) {
                EntryDialog.CREATE -> viewModel.create(name, text)
                EntryDialog.JOIN -> viewModel.join(text, name)
                EntryDialog.RECOVERY -> viewModel.recover(text.takeUnless(String::isBlank))
            }
        })
    }
    state.inviteToRevoke?.takeIf { selected?.role?.canInvite == true && !state.canRetry }?.let { invite ->
        val expired = rememberOrganizationExpired(invite.expiresAt)
        val canActOnInvite = {
            val current = viewModel.state.value.inviteToRevoke
            canUsePage(selected?.id) && current != null && current.id == invite.id && current.version == invite.version
        }
        val dismiss = { if (canActOnInvite()) viewModel.cancelInviteRevocation() }
        DawnConfirmDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.org_revoke_invite),
            message = stringResource(
                R.string.org_invite_summary, stringResource(roleLabel(invite.role)),
                formatter.format(invite.expiresAt), invite.remainingUses, invite.maxUses,
            ),
            confirmText = stringResource(R.string.org_confirm),
            cancelText = stringResource(R.string.org_cancel),
            destructive = true,
            isBusy = state.busy,
            confirmEnabled = !expired && invite.canRevoke(Instant.now()),
            closeOnAction = false,
            onConfirm = {
                if (canActOnInvite() && invite.canRevoke(Instant.now())) viewModel.revokeInvite()
            },
        )
    }
    revealed?.let { (title, value) ->
        if (device != null && (title != R.string.org_invite_secret || selected?.role?.canInvite == true)) {
            OrganizationSecretDialog(
                title, value, onClose = { revealed = null },
                canCopy = {
                    val live = viewModel.state.value
                    revealed == (title to value) && isCurrentPage(selected?.id, live) &&
                        (title != R.string.org_invite_secret || live.selected?.role?.canInvite == true)
                },
            )
        }
    }
}

/** 编辑敏感信息时使用阻止剪切、复制和拖动的密码输入框。 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun OrganizationEntryDialog(mode: EntryDialog, onClose: () -> Unit, onSubmit: (String, String) -> Unit) {
    var name by remember(mode) { mutableStateOf("") }
    var value by remember(mode) { mutableStateOf("") }
    val secret = remember(mode) { TextFieldState() }
    val title = when (mode) {
        EntryDialog.CREATE -> R.string.org_create
        EntryDialog.JOIN -> R.string.org_join
        EntryDialog.RECOVERY -> R.string.org_recover
    }
    DawnActionDialog(
        securePolicy = SecureFlagPolicy.SecureOn,
        onDismissRequest = onClose,
        title = stringResource(title),
        actions = { actionsEnabled ->
            val cancelPress = remember { MutableInteractionSource() }
            val confirmPress = remember { MutableInteractionSource() }
            TextButton(
                onClick = onClose, modifier = Modifier.organizationButton(cancelPress, actionsEnabled),
                interactionSource = cancelPress, enabled = actionsEnabled,
            ) { Text(stringResource(R.string.org_cancel)) }
            val input = if (mode == EntryDialog.CREATE) value else secret.text
            val canSubmit = actionsEnabled && (mode == EntryDialog.RECOVERY || (name.isNotBlank() && input.isNotBlank()))
            Button(
                onClick = { onSubmit(name, input.toString()) },
                modifier = Modifier.organizationButton(confirmPress, canSubmit),
                interactionSource = confirmPress, enabled = canSubmit,
            ) {
                Text(stringResource(R.string.org_confirm))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mode != EntryDialog.RECOVERY) {
                OutlinedTextField(name, { if (it.length <= 80) name = it }, label = {
                    Text(stringResource(if (mode == EntryDialog.CREATE) R.string.org_name else R.string.org_display_name))
                }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            if (mode == EntryDialog.CREATE) {
                OutlinedTextField(
                    value, { if (it.length <= 80) value = it },
                    label = { Text(stringResource(R.string.org_display_name)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedSecureTextField(
                    state = secret,
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(stringResource(if (mode == EntryDialog.JOIN) R.string.org_invite_secret else R.string.org_recovery_secret))
                    },
                    inputTransformation = InputTransformation.maxLength(100),
                    textObfuscationMode = TextObfuscationMode.Hidden,
                )
                if (mode == EntryDialog.RECOVERY) Text(stringResource(R.string.org_recover_local))
            }
        }
    }
}

/** 展示期间保持 SecureOn；显式复制是离开该窗口的唯一复制路径。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrganizationSecretDialog(title: Int, value: String, onClose: () -> Unit, canCopy: () -> Boolean) {
    val context = LocalContext.current
    val feedback = LocalDawnFeedback.current
    val label = stringResource(title)
    val copiedMessage = stringResource(R.string.org_secret_copied)
    DawnActionDialog(
        securePolicy = SecureFlagPolicy.SecureOn,
        onDismissRequest = onClose,
        title = label,
        actions = { actionsEnabled ->
            val press = remember { MutableInteractionSource() }
            TextButton(
                onClick = onClose, modifier = Modifier.organizationButton(press, actionsEnabled),
                interactionSource = press, enabled = actionsEnabled,
            ) { Text(stringResource(R.string.org_close)) }
        },
    ) {
        OrganizationBlock(Modifier.fillMaxWidth()) {
            DisableSelection {
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers().copy(fontFamily = FontFamily.Monospace),
                )
            }
            val press = remember { MutableInteractionSource() }
            FilledTonalButton(
                modifier = Modifier.align(Alignment.End).organizationButton(press),
                interactionSource = press,
                onClick = copy@{
                    if (!canCopy()) return@copy
                    context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                        val clip = ClipData.newPlainText(label, value)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        clipboard.setPrimaryClip(clip)
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            feedback?.showToast(copiedMessage, FeedbackKind.SUCCESS)
                        }
                    }
                },
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                Text(stringResource(R.string.org_copy_secret), Modifier.padding(start = 8.dp))
            }
        }
        Text(stringResource(R.string.org_secret_privacy), style = MaterialTheme.typography.bodySmall)
    }
}

/** 保留刷新门禁，并为图标按钮提供独立读屏标签。 */
@Composable
private fun OrganizationRefresh(enabled: Boolean, onRefresh: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    IconButton(
        onClick = onRefresh, modifier = Modifier.organizationButton(press, enabled),
        interactionSource = press, enabled = enabled,
    ) {
        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.org_refresh))
    }
}

/** 到期时刷新显示，实际提交仍按点击时的时间校验。 */
@Composable
internal fun rememberOrganizationExpired(deadline: Instant?): Boolean {
    var expired by remember(deadline) { mutableStateOf(deadline != null && !deadline.isAfter(Instant.now())) }
    if (deadline != null && !expired) {
        LaunchedEffect(deadline) {
            var now = Instant.now()
            while (deadline.isAfter(now)) {
                val remaining = Duration.between(now, deadline).coerceAtMost(Duration.ofDays(1))
                delay(remaining.toMillis().coerceAtLeast(1))
                now = Instant.now()
            }
            expired = true
        }
    }
    return expired
}

/** 共享按压反馈，并为紧凑按钮保留最小触控高度。 */
@Composable
internal fun Modifier.organizationButton(source: MutableInteractionSource, enabled: Boolean = true): Modifier {
    val target = heightIn(min = 48.dp)
    return if (LocalReducedMotion.current) target else target.pressScale(source, enabled = enabled, pressedScale = 0.97f)
}

private fun failureLabel(failure: OrganizationFailure): Int = when (failure) {
    OrganizationFailure.UNAUTHENTICATED -> R.string.org_error_auth
    OrganizationFailure.NETWORK -> R.string.org_error_network
    OrganizationFailure.VERSION_CONFLICT, OrganizationFailure.INVALID_STATE -> R.string.org_error_stale
    OrganizationFailure.SCHEDULE_CONFLICT -> R.string.org_error_conflicts
    OrganizationFailure.INVITE_UNAVAILABLE -> R.string.org_error_invite
    OrganizationFailure.FORBIDDEN, OrganizationFailure.NOT_FOUND -> R.string.org_error_permission
    OrganizationFailure.RATE_LIMITED -> R.string.org_error_rate
    OrganizationFailure.INVALID_INPUT, OrganizationFailure.PAYLOAD_TOO_LARGE -> R.string.org_error_input
    OrganizationFailure.ENDPOINT_UNCONFIGURED -> R.string.org_unconfigured
    OrganizationFailure.STORAGE -> R.string.org_error_storage
    OrganizationFailure.LIMIT_REACHED -> R.string.org_error_limit
    OrganizationFailure.IDEMPOTENCY_CONFLICT -> R.string.org_error_request
    OrganizationFailure.PROTOCOL -> R.string.org_error_protocol
}
