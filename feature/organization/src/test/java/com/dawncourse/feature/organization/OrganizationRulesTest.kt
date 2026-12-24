package com.dawncourse.feature.organization

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.organization.OrganizationCandidate
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationMember
import com.dawncourse.core.domain.organization.OrganizationOccupied
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationScheduleLimits
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.domain.organization.grantOrganizationAvailability
import com.dawncourse.core.domain.organization.suggestOrganizationSlots
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OrganizationRulesTest {
    private val start = Instant.parse("2026-12-20T08:00:00Z")
    private val now = start.minusSeconds(3_600)
    private val member = OrganizationMember(OrganizationId.create(), "测试成员", OrganizationRole.MEMBER, null, emptySet())

    @Test fun grantClipsEveryPeriodAndConservativelyKeepsUnknown() {
        val profile = AvailabilityProfile(interval(0, 240), listOf(interval(10, 45)), listOf(interval(30, 240)),
            start.plusSeconds(86_400), listOf(interval(80, 100)))
        val consent = grantOrganizationAvailability(profile, interval(20, 120), start.plusSeconds(3_600), now)
        assertEquals(interval(20, 120), consent.coverage)
        assertEquals(listOf(interval(20, 45), interval(80, 100)), consent.busy)
        assertEquals(listOf(interval(45, 80), interval(100, 120)), consent.unknown)
        assertThrows(IllegalArgumentException::class.java) {
            grantOrganizationAvailability(profile, interval(120, 300), start.plusSeconds(3_600), now)
        }
    }

    @Test fun defaultPermitsAdjacentShiftsWhileOptInGapAndWorkCapAreEnforced() {
        val first = OrganizationSlot(OrganizationId.create(), interval(0, 30))
        val next = OrganizationSlot(OrganizationId.create(), interval(30, 60))
        val candidate = OrganizationCandidate(member, AvailabilityProfile(interval(0, 240), emptyList(), emptyList(), start.plusSeconds(8_000)))
        val slots = listOf(first, next)
        assertEquals(listOf(0, 0), suggestOrganizationSlots(slots, listOf(candidate), now).map { it.shortage })
        assertEquals(listOf(0, 1), suggestOrganizationSlots(
            slots, listOf(candidate), now, OrganizationScheduleLimits(minGapMinutes = 1),
        ).map { it.shortage })
        assertEquals(listOf(0, 1), suggestOrganizationSlots(
            slots, listOf(candidate), now, OrganizationScheduleLimits(maxWorkMinutesPerMember = 45),
        ).map { it.shortage })
        val other = OrganizationOccupied(member.id, interval(31, 46))
        assertEquals(listOf(1, 1), suggestOrganizationSlots(
            slots, listOf(candidate), now, OrganizationScheduleLimits(maxWorkMinutesPerMember = 40), listOf(other),
        ).map { it.shortage })
    }

    @Test fun unknownExpiredAndMissingCoverageNeverCreateAnAssignment() {
        val slot = OrganizationSlot(OrganizationId.create(), interval(0, 30))
        val expired = OrganizationCandidate(member, AvailabilityProfile(interval(0, 60), emptyList(), emptyList(), now))
        val missing = OrganizationCandidate(member.copy(id = OrganizationId.create()), null)
        val coveredButUnknown = OrganizationCandidate(member.copy(id = OrganizationId.create()),
            AvailabilityProfile(interval(0, 60), emptyList(), listOf(interval(13, 20)), start.plusSeconds(3_600)))
        val result = suggestOrganizationSlots(listOf(slot), listOf(expired, missing, coveredButUnknown), now).single()
        assertEquals(emptyList<OrganizationId>(), result.suggestions)
        assertEquals(3, result.unknown)
        assertEquals(1, result.shortage)
    }

    private fun interval(firstMinute: Long, lastMinute: Long) =
        AvailabilityInterval(start.plusSeconds(firstMinute * 60), start.plusSeconds(lastMinute * 60))
}
