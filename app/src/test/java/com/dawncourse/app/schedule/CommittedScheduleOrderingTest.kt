package com.dawncourse.app.schedule

import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.repository.ScheduleOutboxRepository
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommittedScheduleOrderingTest {
    @Test
    fun staleAlarmScopeCanPrioritizeTombstoneWithoutLosingAnotherScope() {
        val active = PendingScheduleChange(ScheduleScope("live", 4), ScopeRevision("new", 2), false)
        val tombstone = PendingScheduleChange(ScheduleScope("deleted", 5), ScopeRevision("old", 3), true)
        val changes = listOf(active, tombstone)
        assertEquals(listOf(tombstone, active), changes.prioritizeScheduleScope(tombstone.scope))
        assertEquals(changes, changes.prioritizeScheduleScope(ScheduleScope("missing", 8)))
        assertEquals(listOf(active), listOf(active).prioritizeScheduleScope(tombstone.scope))
    }

    @Test
    fun resumedPageDrainKeepsFirstPagesConfirmedAfterGlobalInvalidation() = runBlocking {
        val original = (1L..130L).map { semester ->
            PendingScheduleChange(ScheduleScope("profile", semester), ScopeRevision("generation", 3), false)
        }
        val pending = original.toMutableList()
        val completed = mutableListOf<PendingScheduleChange>()
        val repository = object : ScheduleOutboxRepository {
            override suspend fun pendingChanges(limit: Int, consumer: String?) = Result.success(pending.take(limit))
            override suspend fun claimDeletion(
                change: PendingScheduleChange,
                claim: () -> Unit,
            ): Result<ScheduleRevisionClaim<Unit>> = error("分页测试不执行删除效果")
            override suspend fun acknowledge(change: PendingScheduleChange, consumer: String?) = Result.success(pending.remove(change))
            override suspend fun requestReconciliation(scope: ScheduleScope?): Result<Unit> = error("The drain must not reinvalidate")
        }
        assertFalse(consumeScheduleChangePages(repository, "test", null) { completed.addAll(it) })
        assertEquals(original.takeLast(2), pending)
        assertTrue(consumeScheduleChangePages(repository, "test", null) { completed.addAll(it) })
        assertEquals(original, completed)
    }
}
