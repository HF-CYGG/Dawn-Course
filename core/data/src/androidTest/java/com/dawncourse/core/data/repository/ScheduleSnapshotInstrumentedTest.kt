package com.dawncourse.core.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.ScheduleChangeTracking
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperTextMode
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 用实际 Room 验证跨表事务、删除事件和消费者恢复语义。 */
@RunWith(AndroidJUnit4::class)
class ScheduleSnapshotInstrumentedTest {
    private lateinit var database: AppDatabase
    private lateinit var gate: OperationalDataMutationGate
    private lateinit var repository: ScheduleSnapshotRepositoryImpl
    private lateinit var settings: SettingsRepositoryImpl
    private lateinit var preferences: DataStore<Preferences>
    private lateinit var preferencesScope: CoroutineScope
    private lateinit var preferencesFile: File
    private val scope = ScheduleScope("82af28f9-82ac-47e9-85e2-68a9f5cc724a", 42)
    private val schoolZone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.parse("2026-09-07")
    private val fallback = listOf(SectionTime("08:00", "09:00"))

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(ScheduleChangeTracking.onCreate).build()
        gate = OperationalDataMutationGate()
        preferencesScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        preferencesFile = File(context.cacheDir, "alarm-settings-${UUID.randomUUID()}.preferences_pb")
        preferences = PreferenceDataStoreFactory.create(scope = preferencesScope) { preferencesFile }
        settings = SettingsRepositoryImpl(context, preferences, gate)
        runBlocking { settings.setSectionTimes(fallback) }
        repository = ScheduleSnapshotRepositoryImpl(database, gate, ResolveCourseOccurrencesUseCase(), settings)
    }

    @After
    fun tearDown() {
        preferencesScope.cancel()
        preferencesFile.delete()
        database.close()
    }

    @Test
    fun wallpaperSettingsReadOldPreferencesAndPersistAcrossWritePaths() = runBlocking {
        preferences.edit {
            it[stringPreferencesKey("wallpaper_uri")] = "content://wallpaper/legacy"
            it[floatPreferencesKey("background_brightness")] = 0.75f
            it[floatPreferencesKey("background_blur")] = 30f
        }
        val legacy = settings.settings.first()
        assertEquals("content://wallpaper/legacy", legacy.wallpaperUri)
        assertEquals(0.75f, legacy.backgroundBrightness, 0f)
        assertEquals(30f, legacy.backgroundBlur, 0f)
        assertEquals(WallpaperFraming(1f, 0.5f, 0.5f), legacy.wallpaperFraming)
        assertEquals(WallpaperTextMode.AUTO, legacy.wallpaperTextMode)
        assertEquals(WallpaperBlurEffect.GAUSSIAN, legacy.wallpaperBlurEffect)

        settings.setWallpaperScale(3f)
        settings.setWallpaperBlurEffect(WallpaperBlurEffect.HORIZONTAL)
        settings.setBackgroundBlur(Float.NaN)
        settings.setBackgroundBrightness(1.5f)
        val edited = settings.settings.first()
        assertEquals(2.5f, edited.wallpaperScale, 0f)
        assertEquals(WallpaperBlurEffect.HORIZONTAL, edited.wallpaperBlurEffect)
        assertEquals(0f, edited.backgroundBlur, 0f)
        assertEquals(1.5f, edited.backgroundBrightness, 0f)

        val restored = legacy.copy(
            wallpaperScale = 0.5f,
            wallpaperBlurEffect = WallpaperBlurEffect.VERTICAL,
            wallpaperPositionX = 0.25f,
            wallpaperPositionY = 0.8f,
            wallpaperTextMode = WallpaperTextMode.WHITE,
        )
        settings.restoreAllSettingsAndSelection(restored, selectedSemesterId = 42L)
        assertEquals(restored, settings.settings.first())
        assertEquals(42L, settings.selectedSemesterId.first())
    }

    @Test
    fun wallpaperFramingCommitsOnlyForCurrentUriAndResetsPositionWhenUriChanges() = runBlocking {
        val firstUri = "content://wallpaper/first"
        val secondUri = "content://wallpaper/second"
        val framing = WallpaperFraming(1.75f, 0.2f, 0.8f)
        settings.setWallpaperUri(firstUri)
        settings.setWallpaperTextMode(WallpaperTextMode.BLACK)
        assertTrue(settings.setWallpaperFraming(firstUri, framing))
        val edited = settings.settings.first()
        assertEquals(framing, edited.wallpaperFraming)
        assertEquals(WallpaperTextMode.BLACK, edited.wallpaperTextMode)

        settings.setWallpaperUri(firstUri)
        assertEquals(edited, settings.settings.first())

        settings.setWallpaperUri(secondUri)
        val replaced = edited.copy(
            wallpaperUri = secondUri,
            wallpaperPositionX = 0.5f,
            wallpaperPositionY = 0.5f,
        )
        assertFalse(settings.setWallpaperFraming(firstUri, WallpaperFraming()))
        assertEquals(replaced, settings.settings.first())

        assertTrue(settings.setWallpaperFraming(secondUri, WallpaperFraming(3f, Float.NaN, -1f)))
        val normalized = settings.settings.first()
        assertEquals(WallpaperFraming(2.5f, 0.5f, 0f), normalized.wallpaperFraming)

        settings.setWallpaperUri(null)
        assertFalse(settings.setWallpaperFraming(secondUri, framing))
        assertEquals(
            normalized.copy(wallpaperUri = null, wallpaperPositionX = 0.5f, wallpaperPositionY = 0.5f),
            settings.settings.first(),
        )
    }

    @Test
    fun snapshotUsesOwnedScopeAndImmutableCommittedInputs() = runBlocking {
        insertScope()
        val initial = snapshot()
        assertEquals(Instant.parse("2026-09-07T00:00:00Z"), initial.occurrences.single().startAt)
        assertTrue(repository.readSnapshot(scope.copy(profileUuid = "foreign"), day, day, schoolZone, fallback).isFailure)

        val pinned = CourseCalendarPolicy(timeZoneId = schoolZone.id)
        database.courseCalendarDao().save(pinned.encodePolicy(scope.semesterId))
        val changed = repository.readSnapshot(scope, day, day, ZoneId.of("America/Los_Angeles"), fallback).getOrThrow()
        assertEquals(schoolZone, changed.effectiveZoneId)
        assertEquals(initial.occurrences, changed.occurrences)
        assertEquals(initial.revision.generation, changed.revision.generation)
        assertTrue(changed.revision.revision > initial.revision.revision)

        repository.requestReconciliation(scope).getOrThrow()
        assertTrue(snapshot().revision.revision > changed.revision.revision)
    }

    @Test
    fun rolledBackWriteDoesNotPublishAndConsumersAcknowledgeIndependently() = runBlocking {
        insertScope()
        val before = repository.pendingChanges(10).getOrThrow().single()
        assertTrue(repository.acknowledge(before).getOrThrow())
        val summaries = repository.pendingChanges(10, "sync-summary").getOrThrow().single()
        assertEquals(before.idempotencyKey, summaries.idempotencyKey)
        assertTrue(repository.acknowledge(summaries, "sync-summary").getOrThrow())
        assertFalse(repository.acknowledge(summaries, "sync-summary").getOrThrow())
        assertEquals(before, repository.pendingChanges(10, "organization").getOrThrow().single())

        val failure = runCatching {
            database.withTransaction {
                database.courseDao().deleteAllCourses()
                error("模拟事务中断")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals(1, snapshot().courses.size)
        assertTrue(repository.pendingChanges(10).getOrThrow().isEmpty())
        assertTrue(repository.pendingChanges(10, "sync-summary").getOrThrow().isEmpty())

        database.courseDao().deleteAllCourses()
        val newest = repository.pendingChanges(10).getOrThrow().single()
        assertNotEquals(before.idempotencyKey, newest.idempotencyKey)
        assertFalse(repository.acknowledge(before).getOrThrow())
        assertFalse(repository.acknowledge(before, "organization").getOrThrow())
        assertEquals(newest, repository.pendingChanges(10, "sync-summary").getOrThrow().single())
    }

    @Test
    fun profileCascadeAndRestoreOfSameIdsRotateGeneration() = runBlocking {
        insertScope()
        val original = snapshot()
        val sql = database.openHelper.writableDatabase
        sql.execSQL("""CREATE TRIGGER fail_test_reconciliation BEFORE UPDATE ON schedule_changes
            BEGIN SELECT RAISE(ABORT, 'synthetic reconciliation failure'); END""")
        try {
            assertTrue(repository.requestReconciliation(scope).isFailure)
        } finally {
            sql.execSQL("DROP TRIGGER fail_test_reconciliation")
        }
        database.timetableProfileDao().deleteById(PROFILE_ID)
        val deleted = repository.pendingChanges(10, "organization").getOrThrow().single()
        assertTrue(deleted.deleted)
        assertNotEquals(original.revision.generation, deleted.revision.generation)
        repository.requestReconciliation(scope).getOrThrow()
        repository.requestReconciliation(ScheduleScope("missing", 99)).getOrThrow()
        assertEquals(deleted, repository.pendingChanges(10, "organization").getOrThrow().single())
        assertTrue(repository.readSnapshot(scope, day, day, schoolZone, fallback).isFailure)
        assertTrue(repository.acknowledge(deleted, "organization").getOrThrow())

        insertScope()
        val restored = snapshot()
        assertEquals(original.occurrences, restored.occurrences)
        assertNotEquals(original.revision.generation, restored.revision.generation)
        assertNotEquals(deleted.revision.generation, restored.revision.generation)
        val pending = repository.pendingChanges(10, "organization").getOrThrow().single()
        assertFalse(pending.deleted)
        assertEquals(restored.revision, pending.revision)
    }

    @Test
    fun delayedAlarmDeletionAfterSameScopeRestorePreservesNewRuleAndPlan() = runBlocking {
        val consumer = "smart-alarm"
        insertScope()
        val original = "旧规则" to snapshot().revision.generation
        var binding: Pair<String, String>? = original
        gate.withProfileMutation { database.timetableProfileDao().deleteById(PROFILE_ID) }

        withTimeout(5_000L) {
            val captured = CompletableDeferred<PendingScheduleChange>()
            val allowEffect = CompletableDeferred<Unit>()
            val delayed = async {
                val tombstone = repository.pendingChanges(10, consumer).getOrThrow().single()
                captured.complete(tombstone)
                allowEffect.await()
                repository.claimDeletion(tombstone) { binding = null }.getOrThrow()
            }
            val tombstone = captured.await()
            assertTrue(tombstone.deleted)
            assertEquals(original, binding)
            gate.withProfileMutation { insertScope() }
            val restored = snapshot()
            assertEquals(scope, restored.scope)
            assertNotEquals(tombstone.revision.generation, restored.revision.generation)

            // 模拟在延迟消费者恢复前，已为复用同一作用域 ID 的学期保存新规则与计划。
            val rebound = "新规则" to restored.revision.generation
            binding = rebound
            allowEffect.complete(Unit)
            assertEquals(ScheduleRevisionClaim.Stale, delayed.await())
            assertEquals(rebound, binding)
            assertFalse(repository.acknowledge(tombstone, consumer).getOrThrow())

            val live = repository.pendingChanges(10, consumer).getOrThrow().single()
            assertFalse(live.deleted)
            assertEquals(restored.revision, live.revision)
            assertEquals(ScheduleRevisionClaim.Stale,
                repository.claimDeletion(live.copy(deleted = true)) { binding = null }.getOrThrow())
            assertEquals(rebound, binding)
        }
    }

    @Test
    fun currentAlarmDeletionCanRetryAfterEffectFailureWithoutHoldingRoomTransaction() = runBlocking {
        val consumer = "smart-alarm"
        insertScope()
        gate.withProfileMutation { database.timetableProfileDao().deleteById(PROFILE_ID) }
        val previous = repository.pendingChanges(10, consumer).getOrThrow().single()
        gate.withProfileMutation {
            insertScope()
            database.timetableProfileDao().deleteById(PROFILE_ID)
        }
        val current = repository.pendingChanges(10, consumer).getOrThrow().single()
        assertTrue(current.deleted)
        assertNotEquals(previous.revision, current.revision)
        assertEquals(ScheduleRevisionClaim.Stale,
            repository.claimDeletion(previous) { error("旧删除修订不得清理规则") }.getOrThrow())

        val effectFailure = IOException("synthetic alarm cancellation failure")
        val failed = repository.claimDeletion(current) {
            assertFalse(database.inTransaction())
            throw effectFailure
        }
        assertSame(effectFailure, failed.exceptionOrNull())
        assertEquals(current, repository.pendingChanges(10, consumer).getOrThrow().single())

        val cancellation = CancellationException("synthetic deletion cancellation")
        val canceled = runCatching { repository.claimDeletion(current) { throw cancellation } }.exceptionOrNull()
        assertSame(cancellation, canceled)

        val gateReleased = CompletableDeferred<Unit>()
        var removals = 0
        val applied = repository.claimDeletion(current) {
            assertFalse(database.inTransaction())
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.withMutation { gateReleased.complete(Unit) }
            }
            assertFalse(gateReleased.isCompleted)
            removals++
        }.getOrThrow()
        withTimeout(5_000L) { gateReleased.await() }
        assertEquals(ScheduleRevisionClaim.Current(Unit), applied)
        assertEquals(1, removals)
        assertTrue(repository.acknowledge(current, consumer).getOrThrow())
        assertTrue(repository.pendingChanges(10, consumer).getOrThrow().isEmpty())
    }

    @Test
    fun alarmClaimWaitsForCommitAndRejectsOldRevisionUntilRefreshed() = runBlocking {
        insertScope()
        val read = snapshot()
        var claims = 0
        withTimeout(5_000L) {
            val beforeCommit = CompletableDeferred<Unit>()
            val allowCommit = CompletableDeferred<Unit>()
            val writer = async {
                gate.withProfileMutation {
                    database.withTransaction {
                        database.courseDao().deleteCourseById(COURSE_ID)
                        beforeCommit.complete(Unit)
                        allowCommit.await()
                    }
                }
            }
            beforeCommit.await()
            val pendingClaim = async(start = CoroutineStart.UNDISPATCHED) {
                repository.claimAtRevision(scope, read.revision, read.fallbackSectionTimes) { ++claims }.getOrThrow()
            }
            assertFalse(pendingClaim.isCompleted)
            assertEquals(0, claims)
            allowCommit.complete(Unit)
            writer.await()
            assertEquals(ScheduleRevisionClaim.Stale, pendingClaim.await())
        }
        assertEquals(0, claims)
        val afterCommit = snapshot()
        assertTrue(afterCommit.occurrences.isEmpty())
        assertEquals(ScheduleRevisionClaim.Current(1),
            repository.claimAtRevision(scope, afterCommit.revision, afterCommit.fallbackSectionTimes) { ++claims }.getOrThrow())

        gate.withProfileMutation { database.timetableProfileDao().deleteById(PROFILE_ID) }
        assertEquals(ScheduleRevisionClaim.Stale,
            repository.claimAtRevision(scope, afterCommit.revision, afterCommit.fallbackSectionTimes) { ++claims }.getOrThrow())
        gate.withProfileMutation { insertScope() }
        assertEquals(ScheduleRevisionClaim.Stale,
            repository.claimAtRevision(scope, afterCommit.revision, afterCommit.fallbackSectionTimes) { ++claims }.getOrThrow())
        val afterRestore = snapshot()
        gate.forceBlockPermanently()
        val failure = repository.claimAtRevision(scope, afterRestore.revision, afterRestore.fallbackSectionTimes) { ++claims }
            .exceptionOrNull()
        assertTrue(failure is OperationalDataMutationBlockedException)
        assertEquals(1, claims)
    }

    @Test
    fun alarmClaimRejectsCommittedGlobalTimesBeforeRoomReconciliation() = runBlocking {
        insertScope()
        val initial = snapshot()
        val newTimes = listOf(SectionTime("10:00", "11:00"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var claims = 0
        withTimeout(5_000L) {
            val reachedDataStore = CompletableDeferred<Unit>()
            val allowCommit = CompletableDeferred<Unit>()
            val pausedStore = object : DataStore<Preferences> by preferences {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    reachedDataStore.complete(Unit)
                    allowCommit.await()
                    return preferences.updateData(transform)
                }
            }
            val writer = SettingsRepositoryImpl(context, pausedStore, gate)
            val writing = async { writer.setSectionTimes(newTimes) }
            val queuedClaim = try {
                reachedDataStore.await()
                writing.cancel()
                val waitingOnGate = async(start = CoroutineStart.UNDISPATCHED) { gate.withMutation {} }
                assertFalse(waitingOnGate.isCompleted)
                async(start = CoroutineStart.UNDISPATCHED) {
                    repository.claimAtRevision(scope, initial.revision, initial.fallbackSectionTimes) { ++claims }.getOrThrow()
                }
            } finally {
                allowCommit.complete(Unit)
            }
            writing.join()
            assertTrue(writing.isCancelled)
            assertEquals(ScheduleRevisionClaim.Stale, queuedClaim.await())
        }
        assertEquals(0, claims)
        val fresh = snapshot()
        assertEquals(initial.revision, fresh.revision)
        assertEquals(Instant.parse("2026-09-07T02:00:00Z"), fresh.occurrences.single().startAt)
        assertEquals(ScheduleRevisionClaim.Current(1),
            repository.claimAtRevision(scope, fresh.revision, fresh.fallbackSectionTimes) { ++claims }.getOrThrow())

        val readFailure = IOException("synthetic settings read failure")
        val failedStore = object : DataStore<Preferences> by preferences {
            override val data: Flow<Preferences> = flow { throw readFailure }
        }
        val failedRepository = ScheduleSnapshotRepositoryImpl(database, gate, ResolveCourseOccurrencesUseCase(),
            SettingsRepositoryImpl(context, failedStore, gate))
        val failure = failedRepository.claimAtRevision(scope, fresh.revision, fresh.fallbackSectionTimes) { ++claims }
            .exceptionOrNull()
        assertTrue(failure === readFailure)
        assertEquals(1, claims)
    }

    private suspend fun snapshot() = repository.readSnapshot(scope, day, day, schoolZone, settings.settings.first().sectionTimes)
        .getOrThrow()

    private suspend fun insertScope() = database.withTransaction {
        database.timetableProfileDao().insert(TimetableProfile(PROFILE_ID, scope.profileUuid, "测试课表").toEntity())
        database.semesterDao().insertSemester(Semester(scope.semesterId, PROFILE_ID, "测试学期",
            day.atStartOfDay(schoolZone).toInstant().toEpochMilli(), 5).toEntity())
        // 正常 Profile 删除先清理课程。独立测试 FK 级联时保留同一个相同的课行。
        if (database.courseDao().getCourseById(COURSE_ID) == null) {
            database.courseDao().insertCourse(Course(id = COURSE_ID, semesterId = scope.semesterId,
                name = "合成课", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 2).toEntity())
        }
    }

    private companion object {
        const val PROFILE_ID = 7L
        const val COURSE_ID = 15L
    }
}
