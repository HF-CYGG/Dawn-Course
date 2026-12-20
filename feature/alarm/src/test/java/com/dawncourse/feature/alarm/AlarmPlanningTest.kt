package com.dawncourse.feature.alarm

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmPlanningTest {
    private val zone = ZoneId.of("Asia/Hong_Kong")
    private val first = LocalDate.of(2026, 12, 17)
    private val atMidnight = first.atStartOfDay(zone).toInstant()
    private val scope = ScheduleScope("profile-local", 7L)

    @Test fun defaultsOffAndExactlySevenDatesInEffectiveTimeZone() {
        val profile = AlarmProfile(scope)
        val days = plan(profile, listOf(lesson(first), lesson(first.plusDays(7))))
        assertEquals(7, days.size)
        assertEquals(first, days.first().date)
        assertEquals(first.plusDays(6), days.last().date)
        assertEquals(AlarmPhase.DISABLED, days.first().phase)
        assertNull(days.first().triggerRef(scope))

        val enabled = profile.copy(rule = profile.rule.copy(enabled = true))
        val boundary = plan(enabled, listOf(lesson(first.minusDays(1)), lesson(first.plusDays(6)), lesson(first.plusDays(7))))
        assertEquals(listOf(first.plusDays(6)), boundary.filter { it.phase.isScheduled }.map { it.date })
    }

    @Test fun firstCourseUsesFixedOrRelativeTimeAndEarlyCutoffIsExclusive() {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val two = listOf(lesson(first, hour = 8, id = "early"), lesson(first, hour = 9, id = "late"))
        val early = plan(profile, two).first()
        assertEquals("early", early.target?.occurrence)
        assertEquals(first.atTime(7, 15).atZone(zone).toInstant(), early.dueAt)
        assertEquals(AlarmPhase.OUTSIDE_RULE, plan(profile, two.drop(1)).first().phase)

        val fixed = profile.copy(rule = profile.rule.copy(
            courseMode = SmartAlarmCourseMode.FIRST_CLASS,
            timeMode = SmartAlarmTimeMode.FIXED_TIME,
            fixedTime = LocalTime.of(7, 5),
        ))
        val firstLate = plan(fixed, two.drop(1)).first()
        assertEquals(first.atTime(7, 5).atZone(zone).toInstant(), firstLate.dueAt)
        assertEquals("late", firstLate.target?.occurrence)
    }

    @Test fun skipSurvivesReconciliationAndPauseIsInclusive() {
        val rule = SmartAlarmRule(enabled = true, pausedThrough = first.plusDays(1))
        val profile = AlarmProfile(scope, rule, skipped = setOf(first))
        val lessons = (0L..2L).map { lesson(first.plusDays(it)) }
        val days = plan(profile, lessons)
        assertEquals(listOf(AlarmPhase.SKIPPED, AlarmPhase.PAUSED, AlarmPhase.READY), days.take(3).map { it.phase })

        val changed = plan(profile.copy(days = days), listOf(lesson(first, id = "changed")), generation = "new")
        assertEquals(AlarmPhase.SKIPPED, changed.first().phase)
        assertNull(changed.first().triggerRef(scope))
    }

    @Test fun unknownTimesBlockGuessingTheFirstCourseAndPastTimeDoesNotCatchUp() {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val unscheduled = AlarmLesson(first, "unknown", "待配置课程", null)
        assertEquals(AlarmPhase.NEEDS_TIMES, plan(profile, listOf(lesson(first), unscheduled)).first().phase)
        val now = first.atTime(8, 15).atZone(zone).toInstant()
        val past = plan(profile, listOf(lesson(first)), now = now).first()
        assertEquals(AlarmPhase.PAST, past.phase)
        assertNull(past.triggerRef(scope))
    }

    @Test fun sourceGenerationAndTokenMustBothMatchAndDeliveryWindowIsHalfOpen() {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val lesson = listOf(lesson(first))
        val old = plan(profile, lesson).first()
        val oldRef = requireNotNull(old.triggerRef(scope))
        val before = profile.copy(days = listOf(old))
        val new = plan(before, lesson, generation = "gen-2", token = "trigger-2").first()
        val after = profile.copy(days = listOf(new))
        val ref = requireNotNull(new.triggerRef(scope))
        assertNull(after.matching(oldRef))
        assertNull(after.matching(ref.copy(token = oldRef.token)))
        assertNull(after.matching(ref.copy(generation = oldRef.generation)))
        assertNull(after.matching(ref.copy(profileUuid = "other")))
        assertNotEquals(oldRef, ref)
        assertEquals(new, after.matching(ref))
        val due = requireNotNull(new.dueAt)
        assertFalse(new.canDeliver(due.minusMillis(1)))
        assertTrue(new.canDeliver(due))
        assertTrue(new.canDeliver(due.plus(DELIVERY_WINDOW).minusMillis(1)))
        assertFalse(new.canDeliver(due.plus(DELIVERY_WINDOW)))
        assertFalse(new.copy(phase = AlarmPhase.RINGING).canDeliver(due))
    }

    @Test fun repeatKeepsTokenAndSnoozeButCancelledCourseRetiresIt() {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val lessons = listOf(lesson(first))
        val ready = plan(profile, lessons).first()
        val snoozed = ready.copy(phase = AlarmPhase.SNOOZED, dueAt = ready.dueAt?.plus(SNOOZE_DURATION), token = "snooze")
        val previously = profile.copy(days = listOf(snoozed))
        assertEquals(ready, plan(profile.copy(days = listOf(ready)), lessons, token = "different").first())
        assertEquals(snoozed, plan(previously, lessons).first())
        val dropped = profile.copy(days = plan(previously, emptyList()))
        assertEquals(AlarmPhase.CANCELED, dropped.days.first().phase)
        val ledger = AlarmLedger(profiles = mapOf(scope.profileUuid to previously)).replace(scope.profileUuid, dropped)
        assertEquals(setOf(requireNotNull(snoozed.triggerRef(scope))), ledger.retired)
        assertNull(ledger.profiles[scope.profileUuid]?.matching(requireNotNull(snoozed.triggerRef(scope))))
    }

    @Test fun freshEvidenceRejectsCancelledMovedRetimedAndRestoredCoursesButIgnoresUnrelatedChanges() {
        val rule = SmartAlarmRule(enabled = true, timeMode = SmartAlarmTimeMode.FIXED_TIME)
        val profile = AlarmProfile(scope, rule)
        val id = CourseOccurrenceId(11, first)
        val course = Course(id = 11, name = "合成课程", dayOfWeek = 4, startSection = 1,
            duration = 2, startWeek = 1, endWeek = 10)
        val starts = first.atTime(8, 0).atZone(zone).toInstant()
        val occurrence = CourseOccurrence(id, course, first, first, 1, "A101", starts, starts.plusSeconds(3600))
        val day = plan(profile, listOf(AlarmLesson(first, id.stableKey, course.name, starts))).first()
        val semester = Semester(id = scope.semesterId, profileId = 3L, name = "合成学期", startDate = atMidnight.toEpochMilli())
        val fresh = ScheduleSnapshot(
            scope, ScopeRevision("gen-1", 1), semester, listOf(course), CourseCalendarPolicy(), zone,
            emptyList(), first, first, listOf(occurrence),
        )
        assertTrue(hasCurrentAlarmEvidence(profile, day, fresh))
        val unrelated = occurrence.copy(
            location = "B203",
            course = course.copy(name = "更新展示名", note = "手工备注"),
        )
        assertTrue(hasCurrentAlarmEvidence(profile, day, fresh.copy(
            revision = ScopeRevision("gen-1", 2), occurrences = listOf(unrelated),
        )))
        assertFalse(hasCurrentAlarmEvidence(profile, day, fresh.copy(occurrences = emptyList())))
        assertFalse(hasCurrentAlarmEvidence(profile, day, fresh.copy(occurrences = listOf(occurrence.copy(
            actualDate = first.plusDays(1),
        )))))
        assertFalse(hasCurrentAlarmEvidence(profile, day, fresh.copy(occurrences = listOf(occurrence.copy(
            startAt = starts.plusSeconds(900),
        )))))
        assertFalse(hasCurrentAlarmEvidence(profile, day, fresh.copy(revision = ScopeRevision("gen-after-restore", 1))))
        assertFalse(hasCurrentAlarmEvidence(profile, day, fresh.copy(scope = scope.copy(semesterId = 88))))
        assertFalse(hasCurrentAlarmEvidence(profile.copy(skipped = setOf(first)), day, fresh))
        assertFalse(hasCurrentAlarmEvidence(profile, day, null))
    }

    @Test fun mutationBetweenSnapshotAndClaimRejectsCancellationAndRechecksUnrelatedEdits() = runBlocking {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val course = Course(id = 9, name = "首课", dayOfWeek = 4, startSection = 1,
            duration = 1, startWeek = 1, endWeek = 1)
        val occurrenceId = CourseOccurrenceId(course.id, first)
        val starts = first.atTime(8, 0).atZone(zone).toInstant()
        val occurrence = CourseOccurrence(occurrenceId, course, first, first, 1, "A101", starts, starts.plusSeconds(3600))
        val planned = plan(profile, listOf(AlarmLesson(first, occurrenceId.stableKey, course.name, starts))).first()
        val original = ScheduleSnapshot(
            scope, ScopeRevision("gen-1", 1), Semester(id = scope.semesterId, profileId = 3L, name = "测试学期", startDate = atMidnight.toEpochMilli()),
            listOf(course), CourseCalendarPolicy(), zone, emptyList(), first, first, listOf(occurrence),
        )
        for (cancelled in listOf(true, false)) {
            var committed = original
            var claimCount = 0
            val lock = Mutex()
            val beforeClaim = CompletableDeferred<Unit>()
            val afterCommit = CompletableDeferred<Unit>()
            val host = object : SmartAlarmHost {
                override suspend fun readCommittedAlarmDay(scope: ScheduleScope, date: LocalDate): ScheduleSnapshot =
                    lock.withLock { committed }

                override suspend fun withCurrentAlarmSnapshot(snapshot: ScheduleSnapshot, start: () -> Unit): Boolean {
                    if (snapshot == original) {
                        beforeClaim.complete(Unit)
                        afterCommit.await()
                    }
                    return lock.withLock {
                        if (snapshot.revision != committed.revision || snapshot.fallbackSectionTimes != committed.fallbackSectionTimes) {
                            return@withLock false
                        }
                        start()
                        true
                    }
                }

                override suspend fun requestAlarmReconciliation(scope: ScheduleScope) = Unit
            }
            val result = async {
                verifyThenStartAlarm(host, scope, first, { hasCurrentAlarmEvidence(profile, planned, it) }) { claimCount++ }
            }
            beforeClaim.await()
            lock.withLock {
                val current = if (cancelled) emptyList() else listOf(occurrence.copy(location = "B202"))
                committed = original.copy(revision = ScopeRevision("gen-1", 2), occurrences = current)
            }
            afterCommit.complete(Unit)
            assertEquals(if (cancelled) null else committed.revision, result.await()?.revision)
            assertEquals(if (cancelled) 0 else 1, claimCount)
        }
    }

    @Test fun fallbackCommitWithoutRoomRevisionPreventsPreparedAudioFromStartingOrResuming() = runBlocking {
        val profile = AlarmProfile(scope, SmartAlarmRule(enabled = true))
        val course = Course(id = 9, name = "首课", dayOfWeek = 4, startSection = 1,
            duration = 1, startWeek = 1, endWeek = 1)
        val occurrenceId = CourseOccurrenceId(course.id, first)
        val starts = first.atTime(8, 0).atZone(zone).toInstant()
        val occurrence = CourseOccurrence(occurrenceId, course, first, first, 1, "A101", starts, starts.plusSeconds(3600))
        val ringing = plan(profile, listOf(AlarmLesson(first, occurrenceId.stableKey, course.name, starts)))
            .first().copy(phase = AlarmPhase.RINGING)
        val original = ScheduleSnapshot(
            scope, ScopeRevision("gen-1", 1), Semester(id = scope.semesterId, profileId = 3L, name = "测试学期", startDate = atMidnight.toEpochMilli()),
            listOf(course), CourseCalendarPolicy(), zone, listOf(SectionTime("08:00", "09:00")), first, first, listOf(occurrence),
        )
        for (previousStarts in 0..1) {
            var committed = original
            var startsCount = previousStarts
            val preparedRead = CompletableDeferred<Unit>()
            val fallbackCommitted = CompletableDeferred<Unit>()
            val host = object : SmartAlarmHost {
                override suspend fun readCommittedAlarmDay(scope: ScheduleScope, date: LocalDate) = committed

                override suspend fun withCurrentAlarmSnapshot(snapshot: ScheduleSnapshot, start: () -> Unit): Boolean {
                    preparedRead.complete(Unit)
                    fallbackCommitted.await()
                    if (snapshot.revision != committed.revision || snapshot.fallbackSectionTimes != committed.fallbackSectionTimes) {
                        return false
                    }
                    start()
                    return true
                }

                override suspend fun requestAlarmReconciliation(scope: ScheduleScope) = Unit
            }
            val resuming = async {
                verifyThenStartAlarm(host, scope, first, { hasCurrentAlarmEvidence(profile, ringing, it) }) { startsCount++ }
            }
            preparedRead.await()
            committed = original.copy(fallbackSectionTimes = listOf(SectionTime("09:15", "10:15")),
                occurrences = listOf(occurrence.copy(startAt = starts.plusSeconds(4500), endAt = starts.plusSeconds(8100))))
            fallbackCommitted.complete(Unit)
            assertEquals(original.revision, committed.revision)
            assertNull(resuming.await())
            assertEquals(previousStarts, startsCount)
        }
    }

    private fun lesson(date: LocalDate, hour: Int = 8, id: String = "fixture"): AlarmLesson =
        AlarmLesson(date, id, "合成课程", date.atTime(hour, 0).atZone(zone).toInstant())

    private fun plan(
        profile: AlarmProfile, lessons: List<AlarmLesson>, generation: String = "gen-1",
        now: Instant = atMidnight, token: String = "trigger-1",
    ): List<AlarmDay> = planAlarmDays(profile, generation, lessons, now, zone) { token }
}
