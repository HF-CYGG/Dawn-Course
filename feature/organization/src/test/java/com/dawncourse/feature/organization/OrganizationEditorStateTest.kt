package com.dawncourse.feature.organization

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.organization.OrganizationAssignment
import com.dawncourse.core.domain.organization.OrganizationAvailability
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationSchedule
import com.dawncourse.core.domain.organization.OrganizationScheduleState
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.domain.organization.OrganizationSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 覆盖授权预检重新绑定和非凭据编辑状态恢复的直接回归。 */
class OrganizationEditorStateTest {
    private val first = LocalDate.of(2026, 12, 20)
    private val last = first.plusDays(6)
    private val now = Instant.parse("2026-12-19T10:00:00Z")
    private val org = OrganizationSummary(OrganizationId.create(), "组织", 1, OrganizationRole.OWNER)
    private val source = OrganizationLocalSource(ScheduleScope("profile", 1), ZoneOffset.UTC, emptyList())
    private val screen = OrganizationScreenState(
        available = true, selected = org, availability = OrganizationAvailability(version = 3, grant = null),
    )
    // 快照可能采用另一时区，UTC 的日期控件不会据此重新推算预检覆盖区间。
    private val coverage = AvailabilityInterval(
        Instant.parse("2026-12-19T16:00:00Z"), Instant.parse("2026-12-26T16:00:00Z"),
    )
    private val grant = OrganizationGrant(
        coverage, Instant.parse("2026-12-26T10:00:00Z"), emptyList(), emptyList(), version = 3,
    )

    @Test fun onlyTheNewResultOfTheCurrentPreviewCanBeConfirmed() {
        val editor = grantEditor()
        val carriedState = screen.copy(grantPreview = grant)
        assertNull(editor.visiblePreview(carriedState, now))
        val previousRequest = requireNotNull(editor.beginPreview(carriedState))
        editor.completePreview(previousRequest, carriedState)
        assertNull(editor.visiblePreview(carriedState, now))

        val request = requireNotNull(editor.beginPreview(carriedState))
        assertEquals(first, request.first)
        assertEquals(last, request.last)
        val fresh = grant.copy()
        val completed = screen.copy(grantPreview = fresh)
        editor.completePreview(request, completed)
        assertSame(fresh, editor.visiblePreview(completed, now))
        assertTrue(editor.canConfirm(fresh, completed, now))
        assertFalse(editor.canConfirm(fresh, carriedState, now))
        assertFalse(editor.canConfirm(fresh, completed.copy(availability = OrganizationAvailability(4, null)), now))
        assertFalse(editor.canConfirm(fresh, completed, fresh.expiresAt))
    }

    @Test fun editingDatesOrChangingSourceDoesNotReviveAnOlderPreview() {
        val editor = grantEditor()
        val firstRequest = requireNotNull(editor.beginPreview(screen))
        assertTrue(editor.changeDates(first.plusDays(1), last))
        assertTrue(editor.changeDates(first, last))
        val secondRequest = requireNotNull(editor.beginPreview(screen))
        val completed = screen.copy(grantPreview = grant)
        editor.completePreview(firstRequest, completed)
        assertNull(editor.visiblePreview(completed, now))
        editor.completePreview(secondRequest, completed)
        assertTrue(editor.canConfirm(grant, completed, now))

        val changedSemester = grantEditor(source.copy(scope = source.scope.copy(semesterId = 2)))
        assertFalse(changedSemester.canConfirm(grant, completed, now))
        assertTrue(editor.changeDates(first, last.minusDays(1)))
        assertFalse(editor.canConfirm(grant, completed, now))
    }

    @Test fun restoredEmptyReviewDoesNotReenablePublish() {
        val slot = OrganizationSlot(OrganizationId.create(), coverage)
        val assignment = OrganizationAssignment(slot.id, OrganizationId.create())
        val reviewed = screen.copy(schedule = OrganizationSchedule(
            id = OrganizationId.create(), name = "排班", version = 5, state = OrganizationScheduleState.REVIEWED,
            slots = listOf(slot), assignments = listOf(assignment), candidates = emptyList(),
            responses = emptyMap(), conflicts = emptyList(),
        ))
        assertTrue(canPublishOrganizationSchedule(reviewed, setOf(assignment)))
        val restored = restoreSaved(organizationReviewSelectionSaver, emptySet())
        assertEquals(emptySet<OrganizationAssignment>(), restored)
        assertFalse(canPublishOrganizationSchedule(reviewed, restored))
    }

    @Test fun restoringAnEditedSlotKeepsItsTimeAndPeopleConstraints() {
        val edited = SlotDraft(
            id = OrganizationId.create(), starts = "2026-12-21 09:15", ends = "2026-12-21 10:45",
            count = 3, department = OrganizationId.create(), tags = setOf(OrganizationId.create()),
        )
        assertEquals(listOf(edited), restoreSaved(organizationSlotDraftsSaver, listOf(edited)))
    }

    private fun grantEditor(localSource: OrganizationLocalSource = source): OrganizationGrantEditor =
        OrganizationGrantEditor(org.id, localSource, mutableStateOf(OrganizationGrantDates(first, last)))

    private fun <T, S : Any> restoreSaved(saver: Saver<T, S>, value: T): T {
        val stored = with(saver) { SaverScope { true }.save(value) }
        return requireNotNull(saver.restore(requireNotNull(stored)))
    }
}
