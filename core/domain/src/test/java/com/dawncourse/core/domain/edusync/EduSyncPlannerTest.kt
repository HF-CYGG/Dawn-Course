package com.dawncourse.core.domain.edusync

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SyncProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 Kotlin 覆盖认证证据、保护本地编辑和大批删除门槛。 */
class EduSyncPlannerTest {
    private val target = EduSyncTarget(ScheduleScope("profile", 7), "binding")
    private val lease = EduSyncLease(target, SyncProviderType.ZF, "credential-generation", "epoch", ScopeRevision("epoch", 2), "term")

    @Test
    fun validatesIdentityDigestAndExplicitEmptyBeforePlanning() {
        val first = row(1)
        val correct = snapshot(listOf(first))
        assertEquals(first, EduSyncPlanner.validate(lease, correct, 20).rows.single())
        listOf(correct.copy(authenticated = false), correct.copy(tlsVerified = false), correct.copy(sourceVerified = false),
            correct.copy(remoteTermKey = "wrong"), correct.copy(complete = false), correct.copy(payloadSha256 = "bad"),
            snapshot(listOf(first, first)), snapshot(emptyList()).copy(confirmedEmpty = false)).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { EduSyncPlanner.validate(lease, invalid, 20) }
        }
        assertTrue(EduSyncPlanner.validate(lease, snapshot(emptyList()), 20).confirmedEmpty)
    }

    @Test
    fun keepsManualCoursesAndRequiresReviewForWeakMatches() {
        val original = row(1)
        val independent = row(2).course.copy(id = 102, semesterId = 7)
        val current = original.course.copy(id = 101, semesterId = 7, locallyEdited = true, location = "手改", color = "#123456", note = "自用")
        val incoming = original.copy(course = original.course.copy(location = "新地点", teacher = "新教师"))
        val fuzzy = row(2).copy(course = row(2).course.copy(location = "另一个地点"))
        val review = EduSyncPlanner.plan("test", listOf(EduSyncBaseline(requireNotNull(original.key), current.id, original.course)),
            listOf(current, independent), snapshot(listOf(incoming, fuzzy, row(3))), emptySet())
        assertEquals(setOf(EduSyncRisk.LOCAL_CHANGES, EduSyncRisk.MANUAL_MATCH), review.risks)
        assertEquals(listOf(EduSyncChangeKind.CONFLICT, EduSyncChangeKind.LEGACY_UNKNOWN, EduSyncChangeKind.ADD),
            review.changes.map { it.kind })
        val update = requireNotNull(review.changes.first().update)
        assertEquals(setOf(EduSyncField.LOCATION), update.conflicts)
        assertEquals(current.copy(teacher = "新教师"), update.keepLocal)
        assertEquals(current.copy(teacher = "新教师", location = "新地点"), update.adoptRemote)
        assertTrue(review.changes.first().canAdoptRemote)
        assertTrue(review.changes[1].requiresDecision)
    }

    @Test
    fun disjointEditsMergeAndProtectedTimeStillNeedsReviewAfterAdoptingAnotherField() {
        val row = row(1)
        val key = requireNotNull(row.key)
        val base = row.course
        val local = base.copy(id = 41L, semesterId = 7, location = "本地地点", note = "原备注", locallyEdited = true)
        val baseline = listOf(EduSyncBaseline(key, local.id, base))
        val different = row.copy(course = base.copy(teacher = "远端教师"))
        val auto = EduSyncPlanner.plan("disjoint", baseline, listOf(local), snapshot(listOf(different)), emptySet()).changes.single()
        assertFalse(auto.requiresDecision)
        assertEquals(local.copy(teacher = "远端教师"), auto.update?.adoptRemote)

        val edited = local.copy(teacher = "本地教师")
        val postponed = different.copy(course = different.course.copy(dayOfWeek = 2))
        val protected = EduSyncPlanner.plan("protected", baseline, listOf(edited), snapshot(listOf(postponed)), setOf(local.id))
            .changes.single().update ?: error("缺少三方结果")
        assertEquals(setOf(EduSyncField.TEACHER), protected.conflicts)
        assertEquals(setOf(EduSyncField.DAY), protected.protectedFields)
        assertEquals(edited.copy(teacher = "远端教师"), protected.adoptRemote)
        val partiallyAdopted = EduSyncPlanner.retainProtectedBaseline(base, postponed.course, protected.protectedFields)
        val remaining = EduSyncPlanner.plan("remaining", listOf(EduSyncBaseline(key, local.id, partiallyAdopted)),
            listOf(protected.adoptRemote), snapshot(listOf(postponed)), setOf(local.id)).changes.single()
        assertEquals(setOf(EduSyncField.DAY), remaining.update?.protectedFields)
        assertFalse(remaining.canAdoptRemote)
    }

    @Test
    fun weakMatchesDoNotDuplicateAnAdoptedOrExactCourseAndStrongOverlapsRemainDistinct() {
        val weak = row(1).copy(key = null)
        val local = weak.course.copy(id = 51L, semesterId = 7, note = "本地备注")
        assertTrue(EduSyncPlanner.plan("exact", emptyList(), listOf(local), snapshot(listOf(weak)), emptySet()).changes.isEmpty())
        val edited = local.copy(location = "入库后更改")
        val admitted = mapOf(EduSyncPlanner.weakFingerprint(weak.course) to local.id)
        assertTrue(EduSyncPlanner.plan("adopted", emptyList(), listOf(edited), snapshot(listOf(weak)), emptySet(), admitted).changes.isEmpty())
        val fuzzy = EduSyncPlanner.plan("fuzzy", emptyList(), listOf(edited), snapshot(listOf(weak)), emptySet()).changes.single()
        assertTrue(fuzzy.requiresDecision && fuzzy.canAdoptRemote)
        val ambiguous = EduSyncPlanner.plan("ambiguous", emptyList(), listOf(local, local.copy(id = 52L)),
            snapshot(listOf(weak)), emptySet()).changes.single()
        assertTrue(ambiguous.requiresDecision)
        assertFalse(ambiguous.canAdoptRemote)
        val overlap = snapshot(listOf(row(1), row(2).copy(course = weak.course)))
        assertEquals(listOf(EduSyncChangeKind.ADD, EduSyncChangeKind.ADD),
            EduSyncPlanner.plan("overlap", emptyList(), emptyList(), overlap, emptySet()).changes.map { it.kind })
    }

    @Test
    fun removalAboveThirtyPercentAndConfirmedEmptyRequireReview() {
        val original = (1..10).map(::row)
        val baseline = original.mapIndexed { index, remote -> EduSyncBaseline(requireNotNull(remote.key), index + 1L, remote.course) }
        val current = original.mapIndexed { index, remote -> remote.course.copy(id = index + 1L, semesterId = 7) }
        val exact = EduSyncPlanner.plan("exact", baseline, current, snapshot(original.take(7)), emptySet())
        assertFalse(EduSyncRisk.LARGE_REMOVAL in exact.risks)
        assertTrue(exact.changes.all { !it.requiresDecision })
        val above = EduSyncPlanner.plan("above", baseline, current, snapshot(original.take(6)), emptySet())
        assertTrue(EduSyncRisk.LARGE_REMOVAL in above.risks)
        assertTrue(above.changes.all { it.requiresDecision })
        val empty = EduSyncPlanner.plan("empty", baseline, current, snapshot(emptyList()), emptySet())
        assertTrue(EduSyncRisk.CONFIRMED_EMPTY in empty.risks)
        assertTrue(empty.changes.all { it.requiresDecision })
    }

    private fun row(id: Int) = EduSyncRemoteCourse(EduSyncRemoteKey("s$id", "r$id"),
        EduSyncPlanner.transferable(Course(name = "课程 $id", dayOfWeek = 1, startSection = 1, duration = 1,
            startWeek = 1, endWeek = 3)))

    private fun snapshot(rows: List<EduSyncRemoteCourse>) = EduSyncRemoteSnapshot(target, "term", authenticated = true,
        tlsVerified = true, sourceVerified = true, complete = true, confirmedEmpty = rows.isEmpty(),
        payloadSha256 = EduSyncPlanner.digest(rows), rows = rows)
}
