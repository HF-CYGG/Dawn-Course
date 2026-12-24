package com.dawncourse.core.domain.organization

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.availability.AvailabilityState
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** 组织接口只接受规范的小写 UUID。 */
@JvmInline
value class OrganizationId(val value: String) {
    init {
        require(UUID.fromString(value).toString() == value)
    }

    companion object {
        fun create() = OrganizationId(UUID.randomUUID().toString())
    }
}

enum class OrganizationRole {
    OWNER, ADMIN, SCHEDULER, MEMBER, VIEWER;

    val canPlan: Boolean get() = this == OWNER || this == ADMIN || this == SCHEDULER
    val canInvite: Boolean get() = this == OWNER || this == ADMIN
    val canShareAvailability: Boolean get() = this != VIEWER
}

data class OrganizationInvite(
    val id: OrganizationId,
    val role: OrganizationRole,
    val expiresAt: Instant,
    val maxUses: Int,
    val remainingUses: Int,
    val revoked: Boolean,
    val version: Int,
) {
    fun canRevoke(now: Instant): Boolean = !revoked && remainingUses > 0 && expiresAt > now
}

data class OrganizationInvitePage(val invites: List<OrganizationInvite>, val nextCursor: String?)

data class OrganizationDevice(val id: OrganizationId, val expiresAt: Instant)

data class OrganizationSummary(
    val id: OrganizationId,
    val name: String,
    val version: Int,
    val role: OrganizationRole,
    val memberId: OrganizationId? = null,
)

data class OrganizationLabel(val id: OrganizationId, val name: String)

data class OrganizationMember(
    val id: OrganizationId,
    val displayName: String,
    val role: OrganizationRole,
    val departmentId: OrganizationId?,
    val tagIds: Set<OrganizationId>,
)

data class OrganizationRoster(
    val departments: List<OrganizationLabel>,
    val tags: List<OrganizationLabel>,
    val members: List<OrganizationMember>,
)

/** 外发模型只含明确授权的时间区间，无法携带课程名、备注或学校凭据。 */
data class OrganizationGrant(
    val coverage: AvailabilityInterval,
    val expiresAt: Instant,
    val busy: List<AvailabilityInterval>,
    val unknown: List<AvailabilityInterval>,
    val version: Int = 0,
)

/** 撤销后的空授权仍有版本，下一次明确授权必须使用这个版本。 */
data class OrganizationAvailability(val version: Int, val grant: OrganizationGrant?)

data class OrganizationSlot(
    val id: OrganizationId,
    val interval: AvailabilityInterval,
    val departmentId: OrganizationId? = null,
    val requiredTagIds: Set<OrganizationId> = emptySet(),
    val requiredCount: Int = 1,
)

data class OrganizationAssignment(val slotId: OrganizationId, val memberId: OrganizationId)

enum class OrganizationScheduleState { DRAFT, SOLVED, REVIEWED, PUBLISHED }
enum class OrganizationResponse { ACCEPTED, DECLINED }

data class OrganizationSlotCandidates(
    val slotId: OrganizationId,
    val memberIds: List<OrganizationId>,
    val shortage: Int,
    val unknown: Int? = null,
)

enum class OrganizationConflictReason {
    INACTIVE, NO_GRANT, OUT_OF_RANGE, UNKNOWN, BUSY, DEPARTMENT, TAGS, OTHER_ASSIGNMENT, DECLINED, PAST_START,
    WORK_LIMIT, MIN_GAP,
}

data class OrganizationConflict(val assignment: OrganizationAssignment, val reason: OrganizationConflictReason)

/** 分钟数按实际 UTC 时间计算。空值没有额外限制。 */
data class OrganizationScheduleLimits(val maxWorkMinutesPerMember: Int? = null, val minGapMinutes: Int? = null) {
    init {
        require(maxWorkMinutesPerMember == null || maxWorkMinutesPerMember in 1..133_920)
        require(minGapMinutes == null || minGapMinutes in 0..1_440)
    }
}

data class OrganizationSchedule(
    val id: OrganizationId,
    val name: String,
    val version: Int,
    val state: OrganizationScheduleState,
    val slots: List<OrganizationSlot>,
    val assignments: List<OrganizationAssignment>,
    val candidates: List<OrganizationSlotCandidates>,
    val responses: Map<OrganizationAssignment, OrganizationResponse>,
    val conflicts: List<OrganizationConflict>,
    val constraints: OrganizationScheduleLimits = OrganizationScheduleLimits(),
)

data class OrganizationPlan(
    val schedule: OrganizationSchedule,
    val engine: String,
    val optimal: Boolean,
)

enum class OrganizationFailure {
    ENDPOINT_UNCONFIGURED, INVALID_INPUT, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, VERSION_CONFLICT,
    INVITE_UNAVAILABLE, INVALID_STATE, SCHEDULE_CONFLICT, IDEMPOTENCY_CONFLICT, LIMIT_REACHED,
    RATE_LIMITED, PAYLOAD_TOO_LARGE, NETWORK, PROTOCOL, STORAGE,
}

/** 对外仅暴露稳定错误，不附带请求、HTTP 原始正文或底层异常。 */
class OrganizationException(
    val failure: OrganizationFailure,
    val retryAt: Instant? = null,
) : IllegalStateException(failure.name)

data class OrganizationCandidate(val member: OrganizationMember, val profile: AvailabilityProfile?)
data class OrganizationOccupied(val memberId: OrganizationId, val interval: AvailabilityInterval)

data class LocalSlotSuggestion(
    val slotId: OrganizationId,
    val suggestions: List<OrganizationId>,
    val unknown: Int,
    val shortage: Int,
)

/** 人工选择区间与本地忙闲求交，手动占用优先于未知。 */
fun grantOrganizationAvailability(
    profile: AvailabilityProfile,
    authorized: AvailabilityInterval,
    expiresAt: Instant,
    now: Instant,
): OrganizationGrant {
    require(authorized.intersection(profile.coverage) == authorized)
    require(expiresAt > now && expiresAt <= profile.expiresAt && authorized.end > now)
    val busy = AvailabilityProfile(authorized, (profile.busy + profile.personalUnavailable)
        .mapNotNull { it.intersection(authorized) }, emptyList(), expiresAt).busy
    val unknown = profile.unknown.mapNotNull { it.intersection(authorized) }.flatMap { interval ->
        busy.fold(listOf(interval)) { remaining, occupied ->
            remaining.flatMap { part ->
                val overlap = part.intersection(occupied)
                if (overlap == null) listOf(part)
                else listOfNotNull(
                    AvailabilityInterval.between(part.start, overlap.start),
                    AvailabilityInterval.between(overlap.end, part.end),
                )
            }
        }
    }
    return OrganizationGrant(authorized, expiresAt, busy, unknown)
}

/** 本地建议只用已获授权的候选覆盖。未知不会被作为可用，时间相邻的安排可以共存。 */
fun suggestOrganizationSlots(
    slots: List<OrganizationSlot>,
    candidates: List<OrganizationCandidate>,
    now: Instant,
    limits: OrganizationScheduleLimits = OrganizationScheduleLimits(),
    existing: List<OrganizationOccupied> = emptyList(),
): List<LocalSlotSuggestion> {
    if (slots.isEmpty()) return emptyList()
    val window = AvailabilityInterval(slots.minOf { it.interval.start }, slots.maxOf { it.interval.end })
    val occupied = existing.groupBy(OrganizationOccupied::memberId)
        .mapValues { (_, entries) -> entries.map(OrganizationOccupied::interval).toMutableList() }.toMutableMap()
    return slots.sortedWith(compareBy({ it.interval.start }, { it.interval.end }, { it.id.value })).map { slot ->
        val eligible = candidates.distinctBy { it.member.id }.filter {
            it.member.role.canShareAvailability &&
                (slot.departmentId == null || slot.departmentId == it.member.departmentId) &&
                it.member.tagIds.containsAll(slot.requiredTagIds)
        }.sortedBy { it.member.id.value }
        val classified = eligible.map { it to (it.profile?.state(slot.interval, now) ?: AvailabilityState.UNKNOWN) }
        val available = classified.filter { (candidate, state) ->
            val work = occupied[candidate.member.id].orEmpty()
            state == AvailabilityState.FREE && slot.interval.start >= now &&
                work.all { separated(it, slot.interval, limits.minGapMinutes ?: 0) } &&
                limits.maxWorkMinutesPerMember?.let { max ->
                    val total = (work + slot.interval).mapNotNull(window::intersection).fold(Duration.ZERO) { sum, interval ->
                        sum.plus(Duration.between(interval.start, interval.end))
                    }
                    total <= Duration.ofMinutes(max.toLong())
                } != false
        }.map { it.first.member.id }.take(slot.requiredCount)
        available.forEach { member -> occupied.getOrPut(member) { mutableListOf() }.add(slot.interval) }
        LocalSlotSuggestion(slot.id, available, classified.count { it.second == AvailabilityState.UNKNOWN },
            (slot.requiredCount - available.size).coerceAtLeast(0))
    }
}

private fun separated(a: AvailabilityInterval, b: AvailabilityInterval, gapMinutes: Int): Boolean {
    val earlier = if (a.start <= b.start) a else b
    val later = if (earlier == a) b else a
    return Duration.between(earlier.end, later.start) >= Duration.ofMinutes(gapMinutes.toLong())
}
