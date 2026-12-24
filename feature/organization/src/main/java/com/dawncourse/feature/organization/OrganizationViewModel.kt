package com.dawncourse.feature.organization

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.organization.OrganizationAssignment
import com.dawncourse.core.domain.organization.OrganizationAvailability
import com.dawncourse.core.domain.organization.OrganizationCandidate
import com.dawncourse.core.domain.organization.OrganizationDevice
import com.dawncourse.core.domain.organization.OrganizationException
import com.dawncourse.core.domain.organization.OrganizationFailure
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationInvite
import com.dawncourse.core.domain.organization.OrganizationRepository
import com.dawncourse.core.domain.organization.OrganizationResponse
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationRoster
import com.dawncourse.core.domain.organization.OrganizationSchedule
import com.dawncourse.core.domain.organization.OrganizationScheduleLimits
import com.dawncourse.core.domain.organization.OrganizationScheduleState
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.domain.organization.OrganizationSummary
import com.dawncourse.core.domain.organization.grantOrganizationAvailability
import com.dawncourse.core.domain.organization.suggestOrganizationSlots
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OrganizationLocalSource(
    val scope: ScheduleScope,
    val deviceZone: ZoneId,
    val fallbackSectionTimes: List<SectionTime>,
)

internal data class OrganizationScreenState(
    val available: Boolean,
    val enabled: Boolean = false,
    val busy: Boolean = false,
    val device: OrganizationDevice? = null,
    val organizations: List<OrganizationSummary> = emptyList(),
    val selected: OrganizationSummary? = null,
    val roster: OrganizationRoster? = null,
    val invites: List<OrganizationInvite> = emptyList(),
    val nextInviteCursor: String? = null,
    val inviteToRevoke: OrganizationInvite? = null,
    val availability: OrganizationAvailability? = null,
    val schedules: List<OrganizationSchedule> = emptyList(),
    val schedule: OrganizationSchedule? = null,
    val grantPreview: OrganizationGrant? = null,
    val localProfile: AvailabilityProfile? = null,
    val failure: OrganizationFailure? = null,
    val retryAt: Instant? = null,
    val canRetry: Boolean = false,
)

/** 页面所有秘密只在调用的局部变量或短期回调中使用，状态流不含凭据。 */
@HiltViewModel
class OrganizationViewModel @Inject constructor(
    private val repository: OrganizationRepository,
    private val schedules: Lazy<ScheduleSnapshotRepository>,
) : ViewModel() {
    private val mutable = MutableStateFlow(OrganizationScreenState(available = repository.endpointConfigured))
    internal val state = mutable.asStateFlow()
    private var retry: (suspend () -> Unit)? = null

    fun enable() {
        if (!state.value.available) return
        launchAction {
            mutable.update { it.copy(enabled = true) }
            val device = repository.currentDevice()
            mutable.update { it.copy(device = device) }
            if (device != null) refreshOrganizations()
        }
    }

    fun createDeviceSession() {
        if (!state.value.enabled || state.value.device != null) return
        launchAction(retryable = true) {
            val device = repository.bootstrap()
            mutable.update { it.copy(device = device) }
            refreshOrganizations()
        }
    }

    fun recover(code: String?) = launchAction(retryable = true) {
        val device = repository.recover(code)
        mutable.update { OrganizationScreenState(available = it.available, enabled = true, busy = true, device = device) }
        refreshOrganizations()
    }

    fun showRecovery(onReveal: (String) -> Unit) = launchAction {
        repository.recoveryCode()?.let(onReveal)
    }

    fun signOut() = launchAction(retryable = true) {
        repository.signOut()
        mutable.update { OrganizationScreenState(it.available, enabled = true) }
    }

    fun refresh() = launchAction {
        refreshOrganizations()
        state.value.selected?.id?.let { loadWorkspace(it, state.value.schedule?.id) }
    }

    fun select(id: OrganizationId) = launchAction { loadWorkspace(id, scheduleId = null) }

    fun leaveWorkspace() {
        if (state.value.busy || state.value.canRetry) return
        mutable.update { it.copy(selected = null, roster = null, schedules = emptyList(), schedule = null,
            invites = emptyList(), nextInviteCursor = null, inviteToRevoke = null, availability = null, grantPreview = null,
            localProfile = null, failure = null) }
    }

    fun create(name: String, displayName: String) {
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val org = repository.create(name, displayName, intent)
            refreshOrganizations()
            loadWorkspace(org.id, scheduleId = null)
        }
    }

    fun join(code: String, displayName: String) {
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val org = repository.join(code, displayName, intent)
            refreshOrganizations()
            loadWorkspace(org.id, scheduleId = null)
        }
    }

    fun invite(onReveal: (String) -> Unit) {
        val org = state.value.selected?.takeIf { it.role.canInvite } ?: return
        val intent = OrganizationId.create()
        val code = invitationCode()
        val expires = Instant.now().plus(1, ChronoUnit.DAYS)
        launchAction(retryable = true) {
            repository.invite(org.id, OrganizationRole.MEMBER, expires, maxUses = 1, code, intent)
            refreshInvites(org.id)
            onReveal(code)
        }
    }

    fun loadMoreInvites() {
        val workspace = state.value.selected?.takeIf { it.role.canInvite } ?: return
        val cursor = state.value.nextInviteCursor ?: return
        launchAction {
            val next = try {
                repository.invites(workspace.id, cursor)
            } catch (failure: OrganizationException) {
                if (failure.failure != OrganizationFailure.INVALID_INPUT) throw failure
                refreshInvites(workspace.id)
                return@launchAction
            }
            check(next.nextCursor != cursor)
            mutable.update { it.copy(invites = (it.invites + next.invites).associateBy(OrganizationInvite::id).values.toList(),
                nextInviteCursor = next.nextCursor) }
        }
    }

    fun reviewInviteRevocation(id: OrganizationId) {
        val org = state.value.selected?.takeIf { it.role.canInvite } ?: return
        launchAction {
            val invite = repository.inviteDetails(org.id, id)
            val active = invite.takeIf { it.canRevoke(Instant.now()) }
            mutable.update { it.copy(invites = it.invites.mapNotNull { row -> if (row.id == id) active else row },
                inviteToRevoke = active) }
        }
    }

    fun cancelInviteRevocation() {
        if (!state.value.busy && !state.value.canRetry) mutable.update { it.copy(inviteToRevoke = null) }
    }

    fun revokeInvite() {
        val org = state.value.selected?.takeIf { it.role.canInvite } ?: return
        val invitation = state.value.inviteToRevoke ?: return
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            try {
                repository.revokeInvite(org.id, invitation.id, invitation.version, intent)
            } catch (conflict: OrganizationException) {
                if (conflict.failure != OrganizationFailure.VERSION_CONFLICT) throw conflict
                val current = repository.inviteDetails(org.id, invitation.id)
                refreshInvites(org.id)
                mutable.update { it.copy(failure = conflict.failure,
                    inviteToRevoke = current.takeIf { item -> item.canRevoke(Instant.now()) }) }
                return@launchAction
            }
            refreshInvites(org.id)
            mutable.update { it.copy(inviteToRevoke = null) }
        }
    }

    fun previewGrant(source: OrganizationLocalSource, first: LocalDate, last: LocalDate) = launchAction {
        require(last >= first && ChronoUnit.DAYS.between(first, last) < 31)
        val workspace = requireNotNull(state.value.selected).id
        val revision = requireNotNull(state.value.availability).version
        val snapshot = schedules.get().readSnapshot(source.scope, first.minusDays(1), last, source.deviceZone,
            source.fallbackSectionTimes).getOrThrow()
        val now = Instant.now()
        val expires = now.plus(7, ChronoUnit.DAYS)
        val profile = Availability.fromSnapshot(snapshot, first, last, expires)
        val grant = grantOrganizationAvailability(profile, profile.coverage, expires, now).copy(version = revision)
        if (state.value.selected?.id == workspace) mutable.update { it.copy(grantPreview = grant, localProfile = profile) }
    }

    fun clearGrantPreview() {
        mutable.update { it.copy(grantPreview = null) }
    }

    fun shareGrant() {
        val org = state.value.selected?.takeIf { it.role.canShareAvailability } ?: return
        val grant = state.value.grantPreview ?: return
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val saved = repository.shareAvailability(org.id, grant, intent)
            mutable.update { it.copy(availability = OrganizationAvailability(saved.version, saved), grantPreview = null) }
        }
    }

    fun revokeGrant() {
        val org = state.value.selected ?: return
        val grant = state.value.availability ?: return
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            repository.revokeAvailability(org.id, grant.version, intent)
            val refreshed = repository.availability(org.id)
            mutable.update { it.copy(availability = refreshed, grantPreview = null) }
        }
    }

    fun selectSchedule(id: OrganizationId) {
        val org = state.value.selected ?: return
        launchAction {
            val detail = repository.schedule(org.id, id)
            mutable.update { it.copy(schedule = detail) }
        }
    }

    fun newSchedule() {
        if (!state.value.busy && !state.value.canRetry) mutable.update { it.copy(schedule = null) }
    }

    fun saveSchedule(name: String, slots: List<OrganizationSlot>, constraints: OrganizationScheduleLimits?) {
        val org = state.value.selected?.takeIf { it.role.canPlan } ?: return
        val selected = state.value.schedule
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val saved = repository.saveSchedule(org.id, selected?.id, name, slots, selected?.version, intent, constraints)
            val current = repository.schedules(org.id)
            mutable.update { it.copy(schedule = saved, schedules = current) }
        }
    }

    fun solve() = updateSchedule { org, row, intent -> repository.solve(org, row.id, row.version, intent).schedule }

    fun review(assignments: List<OrganizationAssignment>) =
        updateSchedule { org, row, intent -> repository.review(org, row.id, row.version, assignments, intent) }

    fun publish() = updateSchedule { org, row, intent ->
        require(row.state == OrganizationScheduleState.REVIEWED)
        repository.publish(org, row.id, row.version, intent)
    }

    fun respond(slot: OrganizationId, response: OrganizationResponse) {
        val org = state.value.selected?.takeIf { it.role.canShareAvailability } ?: return
        val row = state.value.schedule?.takeIf { it.state == OrganizationScheduleState.PUBLISHED } ?: return
        if (row.assignments.none { it.memberId == org.memberId && it.slotId == slot }) return
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val saved = repository.respond(org.id, row.id, row.version, slot, response, intent)
            mutable.update { it.copy(schedule = saved) }
        }
    }

    internal fun localSuggestions(state: OrganizationScreenState) = suggestOrganizationSlots(
        state.schedule?.slots.orEmpty(),
        state.roster?.members.orEmpty().map { member ->
            OrganizationCandidate(member, state.localProfile?.takeIf { member.id == state.selected?.memberId })
        },
        Instant.now(),
        state.schedule?.constraints ?: OrganizationScheduleLimits(),
    )

    fun retryLast() {
        val retryAt = state.value.retryAt
        if (retryAt != null && retryAt > Instant.now()) return
        val operation = retry ?: return
        launchAction(retryable = true, replay = true, operation = operation)
    }

    fun discardRetry() {
        if (state.value.busy) return
        retry = null
        mutable.update { it.copy(canRetry = false, retryAt = null) }
        refresh()
    }

    private fun updateSchedule(operation: suspend (OrganizationId, OrganizationSchedule, OrganizationId) -> OrganizationSchedule) {
        val org = state.value.selected?.takeIf { it.role.canPlan } ?: return
        val row = state.value.schedule ?: return
        val intent = OrganizationId.create()
        launchAction(retryable = true) {
            val refreshed = operation(org.id, row, intent)
            val labels = repository.schedules(org.id)
            mutable.update { it.copy(schedule = refreshed, schedules = labels) }
        }
    }

    private suspend fun refreshOrganizations() {
        val organizations = repository.organizations()
        mutable.update { it.copy(organizations = organizations) }
    }

    private suspend fun refreshInvites(id: OrganizationId) {
        val page = repository.invites(id)
        mutable.update { it.copy(invites = page.invites, nextInviteCursor = page.nextCursor) }
    }

    private suspend fun loadWorkspace(id: OrganizationId, scheduleId: OrganizationId?) {
        val summary = repository.organization(id)
        val roster = repository.roster(id)
        val rows = repository.schedules(id)
        val details = scheduleId?.let { repository.schedule(id, it) }
        val grant = repository.availability(id)
        mutable.update { original ->
            original.copy(selected = summary, roster = roster, invites = emptyList(), nextInviteCursor = null, inviteToRevoke = null,
                schedules = rows, schedule = details,
                availability = grant, grantPreview = null,
                localProfile = original.localProfile.takeIf { original.selected?.id == id },
            )
        }
        if (summary.role.canInvite) refreshInvites(id)
    }

    private fun launchAction(
        retryable: Boolean = false,
        replay: Boolean = false,
        operation: suspend () -> Unit,
    ) {
        if (state.value.busy || (state.value.canRetry && !replay)) return
        mutable.update { it.copy(busy = true, failure = null, canRetry = false, retryAt = null) }
        viewModelScope.launch {
            retry = null
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val stable = failure as? OrganizationException
                val code = stable?.failure ?: OrganizationFailure.INVALID_INPUT
                val canRetry = retryable && code in setOf(OrganizationFailure.NETWORK, OrganizationFailure.RATE_LIMITED)
                if (canRetry) retry = operation
                mutable.update {
                    if (code == OrganizationFailure.UNAUTHENTICATED) {
                        OrganizationScreenState(it.available, enabled = true, busy = true, failure = code)
                    } else it.copy(failure = code, canRetry = canRetry, retryAt = stable?.retryAt)
                }
                if (code in setOf(OrganizationFailure.VERSION_CONFLICT, OrganizationFailure.INVALID_STATE,
                        OrganizationFailure.SCHEDULE_CONFLICT)
                ) {
                    val snapshot = state.value
                    try {
                        snapshot.selected?.let { loadWorkspace(it.id, snapshot.schedule?.id) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        mutable.update { it.copy(schedule = null, grantPreview = null) }
                    }
                } else if (code == OrganizationFailure.NOT_FOUND) {
                    mutable.update {
                        it.copy(selected = null, roster = null, availability = null, schedule = null, schedules = emptyList(),
                            invites = emptyList(), nextInviteCursor = null, inviteToRevoke = null, grantPreview = null,
                            localProfile = null)
                    }
                }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    private fun invitationCode(): String {
        val bytes = ByteArray(32)
        return try {
            SecureRandom().nextBytes(bytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }
}
