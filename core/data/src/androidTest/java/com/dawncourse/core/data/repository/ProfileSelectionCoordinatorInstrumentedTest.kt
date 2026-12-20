package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.edusync.EduSyncReviewExpiredException
import com.dawncourse.core.domain.edusync.EduSyncRun
import org.junit.Assert.assertNull
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import com.dawncourse.core.domain.model.SharedScheduleImportResult
import com.dawncourse.core.domain.model.SharedScheduleImportRequest
import com.dawncourse.core.domain.model.SharedScheduleContents
import com.dawncourse.core.domain.model.SharedImportTargetIssue
import com.dawncourse.core.domain.model.SharedImportTargetException
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedCourseEntry
import com.dawncourse.core.domain.repository.CredentialBindingMutationResult
import com.dawncourse.core.domain.model.SyncCredentialType
import com.dawncourse.core.domain.edusync.EduSyncReviewDecision
import com.dawncourse.core.domain.edusync.EduSyncTarget
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncRemoteSnapshot
import com.dawncourse.core.domain.edusync.EduSyncRemoteKey
import com.dawncourse.core.domain.edusync.EduSyncRemoteCourse
import com.dawncourse.core.domain.edusync.EduSyncPlanner
import com.dawncourse.core.domain.edusync.EduSyncInvalidation
import com.dawncourse.core.domain.edusync.EduSyncMode
import com.dawncourse.core.domain.model.Course
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.dawncourse.core.domain.model.TeachingDayOverride
import androidx.room.withTransaction
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import java.time.Duration
import com.dawncourse.core.domain.model.SharedOccurrenceRule
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.core.domain.model.DatedSectionTimes
import android.content.Context
import com.dawncourse.core.data.local.entity.SyncSourceBindingEntity
import com.dawncourse.core.data.local.entity.EduSyncRunEntity
import com.dawncourse.core.data.local.entity.ImportBatchEntity
import com.dawncourse.core.data.local.entity.SharedImportReceiptEntity
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.ScheduleChangeTracking
import com.dawncourse.core.data.local.entity.CourseEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.TimetableProfileEntity
import com.dawncourse.core.data.local.startup.DatabaseStartupRuntime
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ProfileCreationRequest
import com.dawncourse.core.domain.model.ProfileMutationResult
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.SemesterCalendarPolicy
import com.dawncourse.core.domain.model.SyncCredentials
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.CredentialsRepository
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 关键事务结论使用真实 Room，而不是 JVM fake DAO。 */
@RunWith(AndroidJUnit4::class)
class ProfileSelectionCoordinatorInstrumentedTest {
    private lateinit var database: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var preferencesFile: File
    private lateinit var activeStore: ActiveProfileSelectionStore
    private lateinit var failingDataStore: WriteThenThrowDataStore
    private lateinit var coordinator: ProfileSelectionCoordinator
    private lateinit var mutationGate: OperationalDataMutationGate
    private lateinit var repairTransactionRunner: CountingProfileSelectionRepairTransactionRunner
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var persistedSettings: SettingsRepositoryImpl
    private lateinit var startupSnapshotRuntime: StartupSnapshotRuntime

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(ScheduleChangeTracking.onCreate)
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        preferencesFile = File(context.cacheDir, "profile-selection-${UUID.randomUUID()}.preferences_pb")
        val delegate = PreferenceDataStoreFactory.create(scope = scope) { preferencesFile }
        failingDataStore = WriteThenThrowDataStore(delegate)
        mutationGate = OperationalDataMutationGate()
        persistedSettings = SettingsRepositoryImpl(context, failingDataStore, mutationGate)
        settingsRepository = object : SettingsRepository by persistedSettings {
            override val settings = MutableStateFlow(AppSettings(sectionTimes = listOf(SectionTime("07:00", "08:00"))))
            override val selectedSemesterId = MutableStateFlow<Long?>(null)

            override suspend fun restoreAllSettingsAndSelection(settings: AppSettings, selectedSemesterId: Long?) {
                this.settings.value = settings
                this.selectedSemesterId.value = selectedSemesterId
            }

            override suspend fun setSectionTimes(times: List<SectionTime>) {
                settings.value = settings.value.copy(sectionTimes = times)
            }
        }
        activeStore = ActiveProfileSelectionStore(failingDataStore)
        startupSnapshotRuntime = scheduleMutationTestRuntime(activeStore)
        repairTransactionRunner = CountingProfileSelectionRepairTransactionRunner(database)
        coordinator = ProfileSelectionCoordinator(
            database = database,
            profileDao = database.timetableProfileDao(),
            semesterDao = database.semesterDao(),
            courseDao = database.courseDao(),
            bindingDao = database.syncSourceBindingDao(),
            activeSelectionStore = activeStore,
            legacySemesterSelectionStore = SemesterSelectionStore(failingDataStore),
            credentialsRepository = FakeCredentialsRepository(),
            mutationGate = mutationGate,
            startupSnapshotRuntime = startupSnapshotRuntime,
            repairTransactionRunner = repairTransactionRunner,
        )
    }

    @Test
    fun sharedOverwriteRequiresFreshConfirmedPreviewAndRestoresCoursesAndPolicy() = runBlocking {
        val profile = insertProfile("活动课表", 0)
        val semester = insertSemester(profile)
        val profileUuid = requireNotNull(database.timetableProfileDao().getProfileById(profile)).uuid
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val oldId = database.courseDao().insertCourse(course(semester, 0, false).copy(locallyEdited = true))
        val oldPolicy = com.dawncourse.core.domain.model.CourseCalendarPolicy(defaultSectionTimes = emptyList())
        database.courseCalendarDao().save(oldPolicy.encodePolicy(semester))
        val importer = SharedScheduleImportRepositoryImpl(database, mutationGate, startupSnapshotRuntime, importCommitRepository())
        val exported = course(0, 0, false).copy(name = "共享课程", id = 99).toDomain()
        val date = java.time.LocalDate.parse("2026-09-07")
        val rule = com.dawncourse.core.domain.model.CourseOccurrenceOverride("o1", 99, date, cancelled = true)
        val request = SharedScheduleImportRequest(UUID.randomUUID(), "a".repeat(64),
            SharedImportDestination.ExistingSemester(ScheduleScope(profileUuid, semester), SharedSemesterStrategy.OVERWRITE_SEMESTER),
            SharedImportPayload.Timetable(SharedScheduleContents(NewSemesterSpec("共享学期", 1L, 20),
                oldPolicy.copy(timeZoneId = "Asia/Shanghai"), listOf(SharedCourseEntry("c1", exported)),
                listOf(SharedOccurrenceRule("c1", rule)))))
        val stale = importer.preview(request).getOrThrow()
        assertTrue(importer.commit(stale).isFailure)
        val edited = requireNotNull(database.courseDao().getCourseById(oldId)).copy(note = "仍需保留")
        database.courseDao().updateCourse(edited)
        assertTrue(importer.commit(stale, confirmOverwrite = true).isFailure)
        assertEquals(edited, database.courseDao().getCourseById(oldId))

        val reviewed = importer.preview(request).getOrThrow()
        assertEquals(1, reviewed.coursesToRemove)
        val writable = database.openHelper.writableDatabase
        writable.execSQL("""CREATE TRIGGER fail_test_receipt BEFORE INSERT ON shared_import_receipts
            BEGIN SELECT RAISE(ABORT, 'synthetic receipt write failure'); END""")
        try {
            assertTrue(importer.commit(reviewed, confirmOverwrite = true).isFailure)
            assertEquals(edited, database.courseDao().getCoursesBySemesterOnce(semester).single())
            assertEquals(oldPolicy, database.courseCalendarDao().get(semester)?.decodePolicy())
            assertTrue(database.importBatchDao().getAll().isEmpty())
        } finally {
            writable.execSQL("DROP TRIGGER fail_test_receipt")
        }
        val applied = importer.commit(reviewed, confirmOverwrite = true).getOrThrow() as SharedScheduleImportResult.Applied
        val current = database.courseDao().getCoursesBySemesterOnce(semester).single()
        val policy = requireNotNull(database.courseCalendarDao().get(semester)).decodePolicy()
        assertEquals(current.id, policy.occurrenceOverrides.single().courseId)
        assertEquals("共享课程", current.name)
        val replay = importer.commit(reviewed, confirmOverwrite = true).getOrThrow() as SharedScheduleImportResult.Applied
        assertEquals(applied.copy(reusedReceipt = true), replay)
        val receiptPreview = importer.preview(request).getOrThrow()
        assertEquals(replay, importer.commit(receiptPreview, confirmOverwrite = false).getOrThrow())
        val outbox = ScheduleSnapshotRepositoryImpl(database, mutationGate, ResolveCourseOccurrencesUseCase(), persistedSettings)
        outbox.requestReconciliation(applied.scope).getOrThrow()
        assertEquals(replay, importer.commit(receiptPreview).getOrThrow())
        val editedAfterImport = current.copy(note = "导入后的手改")
        database.courseDao().updateCourse(editedAfterImport)
        val expired = importer.commit(receiptPreview).exceptionOrNull() as SharedImportTargetException
        assertEquals(SharedImportTargetIssue.RECEIPT_EXPIRED, expired.issue)
        assertEquals(editedAfterImport, database.courseDao().getCoursesBySemesterOnce(semester).single())
        assertEquals(1, database.sharedImportReceiptDao().all().size)
        database.courseDao().updateCourse(current)
        assertEquals(profile, activeStore.rawActiveProfileId.first())
        assertEquals(semester, database.timetableProfileDao().getProfileById(profile)?.activeSemesterId)

        assertTrue(importer.undo(applied.batchId) is com.dawncourse.core.domain.model.ImportChangeResult.Committed)
        assertEquals(edited, database.courseDao().getCoursesBySemesterOnce(semester).single())
        assertEquals(oldPolicy, database.courseCalendarDao().get(semester)?.decodePolicy())
        assertTrue(database.sharedImportReceiptDao().all().isEmpty())
    }

    @Test
    fun sharedConfigurationNewSemesterAndOfflineComparisonDoNotReplaceActiveSelection() = runBlocking {
        val profile = insertProfile("活动课表", 0)
        val semester = insertSemester(profile)
        val profileUuid = requireNotNull(database.timetableProfileDao().getProfileById(profile)).uuid
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        activeStore.selectProfile(profile)
        val courseId = database.courseDao().insertCourse(course(semester, 0, false))
        val importer = SharedScheduleImportRepositoryImpl(database, mutationGate, startupSnapshotRuntime, importCommitRepository())
        val config = SharedImportPayload.SchoolConfig(NewSemesterSpec("共享学期", 1L, 20),
            com.dawncourse.core.domain.model.CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("09:00", "10:00"))))
        val id = UUID.randomUUID()
        val applyTimes = SharedScheduleImportRequest(id, "b".repeat(64),
            SharedImportDestination.ExistingSemester(ScheduleScope(profileUuid, semester), SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE), config)
        importer.commit(importer.preview(applyTimes).getOrThrow()).getOrThrow()
        val newSemester = applyTimes.copy(destination = SharedImportDestination.NewSemester(profile, profileUuid))
        importer.commit(importer.preview(newSemester).getOrThrow()).getOrThrow()
        val newProfile = applyTimes.copy(destination = SharedImportDestination.NewProfile("独立课表"))
        importer.commit(importer.preview(newProfile).getOrThrow()).getOrThrow()

        assertEquals(semester, database.timetableProfileDao().getProfileById(profile)?.activeSemesterId)
        assertEquals(profile, activeStore.rawActiveProfileId.first())
        assertEquals(courseId, database.courseDao().getCoursesBySemesterOnce(semester).single().id)
        assertEquals(3, database.sharedImportReceiptDao().all().size)
        val overwriteEmpty = applyTimes.copy(destination = SharedImportDestination.ExistingSemester(
            ScheduleScope(profileUuid, semester), SharedSemesterStrategy.OVERWRITE_SEMESTER))
        assertTrue(importer.preview(overwriteEmpty).isFailure)
        val existing = requireNotNull(database.courseDao().getCourseById(courseId)).toDomain()
        val selected = SharedScheduleImportRequest(UUID.randomUUID(), "d".repeat(64),
            SharedImportDestination.ExistingSemester(ScheduleScope(profileUuid, semester), SharedSemesterStrategy.MERGE_SELECTED_COURSES),
            SharedImportPayload.SelectedCourses(SharedScheduleContents(config.semester, config.policy, listOf(
                SharedCourseEntry("c1", existing), SharedCourseEntry("c2", existing.copy(name = "新共享课程")),
            ))))
        val merged = importer.commit(importer.preview(selected).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
        assertEquals(1, merged.addedCourseCount)
        assertEquals(0, merged.removedCourseCount)
        assertEquals(setOf(existing.name, "新共享课程"), database.courseDao().getCoursesBySemesterOnce(semester).map { it.name }.toSet())
        val start = java.time.Instant.parse("2026-12-17T00:00:00Z")
        val coverage = com.dawncourse.core.domain.availability.AvailabilityInterval(start, start.plusSeconds(3600))
        val offline = SharedScheduleImportRequest(UUID.randomUUID(), "c".repeat(64), SharedImportDestination.OfflineComparison,
            SharedImportPayload.Availability(com.dawncourse.core.domain.availability.AvailabilityProfile(
                coverage, listOf(coverage), emptyList(), coverage.end)))
        assertTrue(importer.commit(importer.preview(offline).getOrThrow()).getOrThrow() is SharedScheduleImportResult.OpenAvailability)
        assertEquals(4, database.sharedImportReceiptDao().all().size)
    }

    @Test
    fun coursesOnlyCannotApplyRulesOrOverwriteAndMergesOnlyInOwnedScope() = runBlocking {
        val current = insertProfile("当前课表", 0)
        val target = insertProfile("共享目标", 1)
        val semester = insertSemester(target)
        val uuid = requireNotNull(database.timetableProfileDao().getProfileById(target)).uuid
        val otherUuid = requireNotNull(database.timetableProfileDao().getProfileById(current)).uuid
        activeStore.selectProfile(current)
        val local = course(semester, 0, false)
        val localId = database.courseDao().insertCourse(local)
        val rules = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("08:00", "09:00")))
        database.courseCalendarDao().save(rules.encodePolicy(semester))

        val importer = SharedScheduleImportRepositoryImpl(database, mutationGate, startupSnapshotRuntime, importCommitRepository())
        val scheduleScope = ScheduleScope(uuid, semester)
        val destination = SharedImportDestination.ExistingSemester(scheduleScope, SharedSemesterStrategy.MERGE_SELECTED_COURSES)
        val start = LocalDate.parse("2026-09-07")
        val payload = SharedImportPayload.CoursesOnly("课程学期", start, 20,
            listOf(SharedCourseEntry("c1", local.toDomain().copy(name = "仅课程"))))
        val merge = SharedScheduleImportRequest(UUID.randomUUID(), "a".repeat(64), destination, payload)
        val preview = importer.preview(merge).getOrThrow()
        val denied = listOf(
            destination.copy(strategy = SharedSemesterStrategy.OVERWRITE_SEMESTER),
            destination.copy(strategy = SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE),
            destination.copy(scope = ScheduleScope(otherUuid, semester)),
        )
        denied.forEach { invalidDestination ->
            val request = merge.copy(destination = invalidDestination)
            assertTrue(importer.preview(request).isFailure)
            assertTrue(importer.commit(preview.copy(request = request), confirmOverwrite = true).isFailure)
        }
        assertEquals(listOf(localId), database.courseDao().getCoursesBySemesterOnce(semester).map { it.id })
        assertTrue(database.sharedImportReceiptDao().all().isEmpty())

        val applied = importer.commit(preview).getOrThrow() as SharedScheduleImportResult.Applied
        assertEquals(scheduleScope, applied.scope)
        assertEquals(1, applied.addedCourseCount)
        assertEquals(0, applied.removedCourseCount)
        assertEquals(rules, database.courseCalendarDao().get(semester)?.decodePolicy())
        assertEquals(current, activeStore.rawActiveProfileId.first())

        val create = merge.copy(destination = SharedImportDestination.NewSemester(target, uuid))
        val created = importer.commit(importer.preview(create).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
        assertEquals(listOf("仅课程"), database.courseDao().getCoursesBySemesterOnce(created.scope.semesterId).map { it.name })
        assertEquals(null, database.courseCalendarDao().get(created.scope.semesterId))
        assertEquals(start.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            database.semesterDao().getSemesterById(created.scope.semesterId)?.startDate)
    }

    @Test
    fun schoolCalendarKeepsIndependentRulesAndNewTimetablesKeepTheirEffectiveWeeks() = runBlocking {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDate.parse("2026-09-07")
        val startMillis = start.atStartOfDay(zone).toInstant().toEpochMilli()
        val profile = insertProfile("活动课表", 0)
        val profileUuid = requireNotNull(database.timetableProfileDao().getProfileById(profile)).uuid
        val semester = database.semesterDao().insertSemester(SemesterEntity(profileId = profile, name = "学期",
            startDate = startMillis, weekCount = 4))
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val localId = database.courseDao().insertCourse(course(semester, 0, false).copy(endWeek = 6))
        val localRest = TeachingDayOverride(start.plusDays(2))
        val localDateTimes = DatedSectionTimes(start.plusDays(3), start.plusDays(3), listOf(SectionTime("06:00", "07:00")))
        val individual = CourseOccurrenceOverride("本地补课", localId, start, additional = true)
        val localPolicy = CourseCalendarPolicy(timeZoneId = zone.id, datedSectionTimes = listOf(localDateTimes),
            teachingDayOverrides = listOf(localRest), occurrenceOverrides = listOf(individual))
        database.courseCalendarDao().save(localPolicy.encodePolicy(semester))
        val incomingRest = TeachingDayOverride(start.plusWeeks(5))
        val incomingCopy = TeachingDayOverride(start.plusDays(6), teachingDate = start)
        val incomingMove = TeachingDayOverride(start.plusDays(12), teachingDate = start.plusDays(7), moveOriginal = true)
        val rules = listOf(localRest, incomingCopy, incomingMove, incomingRest)
        val spec = NewSemesterSpec("共享学期", startMillis, 4)
        val importer = SharedScheduleImportRepositoryImpl(database, mutationGate, startupSnapshotRuntime, importCommitRepository())
        val request = SharedScheduleImportRequest(UUID.randomUUID(), "4".repeat(64),
            SharedImportDestination.ExistingSemester(ScheduleScope(profileUuid, semester), SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE),
            SharedImportPayload.SchoolConfig(spec, CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("09:00", "10:00")),
                teachingDayOverrides = rules, timeZoneId = "America/New_York")))
        val preview = importer.preview(request).getOrThrow()
        assertEquals(rules, preview.schoolTeachingDayOverrides)
        assertEquals(localPolicy, database.courseCalendarDao().get(semester)?.decodePolicy())
        importer.commit(preview).getOrThrow()
        val committed = requireNotNull(database.courseCalendarDao().get(semester)).decodePolicy()
        assertEquals(rules, committed.teachingDayOverrides)
        assertEquals(listOf(localDateTimes), committed.datedSectionTimes)
        assertEquals(zone.id, committed.timeZoneId)
        assertEquals(listOf(individual), committed.occurrenceOverrides)
        assertEquals(4, database.semesterDao().getSemesterById(semester)?.weekCount)

        val valid = (request.payload as SharedImportPayload.SchoolConfig).policy
        listOf(
            TeachingDayOverride(incomingRest.firstDate, teachingDate = start) to SharedImportTargetIssue.CALENDAR_CONFLICT,
            TeachingDayOverride(start.plusWeeks(6)) to SharedImportTargetIssue.CALENDAR_OUTSIDE_TERM,
        ).forEach { (other, expected) ->
            val incompatible = request.copy(packageId = UUID.randomUUID(), payload = SharedImportPayload.SchoolConfig(spec,
                valid.copy(teachingDayOverrides = listOf(other))))
            val failure = importer.preview(incompatible).exceptionOrNull() as SharedImportTargetException
            assertEquals(expected, failure.issue)
            assertEquals(committed, database.courseCalendarDao().get(semester)?.decodePolicy())
        }

        val emptyPayload = SharedImportPayload.Timetable(SharedScheduleContents(spec, valid, emptyList()))
        val empty = request.copy(packageId = UUID.randomUUID(), payload = emptyPayload)
        val newSemester = empty.copy(destination = SharedImportDestination.NewSemester(profile, profileUuid))
        val importedSemester = importer.commit(importer.preview(newSemester).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
        assertTrue(database.courseDao().getCoursesBySemesterOnce(importedSemester.scope.semesterId).isEmpty())
        assertEquals(rules, database.courseCalendarDao().get(importedSemester.scope.semesterId)?.decodePolicy()?.teachingDayOverrides)
        val emptyNew = empty.copy(destination = SharedImportDestination.NewProfile("独立空课表"))
        assertTrue(importer.commit(importer.preview(emptyNew).getOrThrow()).isSuccess)
        assertTrue(importer.preview(empty.copy(destination = SharedImportDestination.ExistingSemester(ScheduleScope(profileUuid, semester),
            SharedSemesterStrategy.OVERWRITE_SEMESTER))).isFailure)
        assertTrue(importer.preview(newSemester.copy(payload = SharedImportPayload.SelectedCourses(emptyPayload.schedule))).isFailure)

        val legacy = course(semester, 0, false).copy(endWeek = 6).toDomain()
        val extended = request.copy(packageId = UUID.randomUUID(), destination = SharedImportDestination.NewProfile("旧课表跨度"),
            payload = SharedImportPayload.Timetable(SharedScheduleContents(spec, valid, listOf(SharedCourseEntry("c1", legacy)))))
        val restoredSpan = importer.commit(importer.preview(extended).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
        assertEquals(6, database.semesterDao().getSemesterById(restoredSpan.scope.semesterId)?.weekCount)
        assertEquals(6, database.courseDao().getCoursesBySemesterOnce(restoredSpan.scope.semesterId).single().endWeek)
        assertEquals(profile, activeStore.rawActiveProfileId.first())
        assertEquals(semester, database.timetableProfileDao().getProfileById(profile)?.activeSemesterId)
    }

    @Test
    fun eduSyncRejectsStaleLocalRevisionAndOnlyMarksSuccessAfterCommittedEffects() = runBlocking {
        val profileId = insertProfile("教务测试课表", 0)
        val semesterId = insertSemester(profileId)
        activateTestSemester(profileId, semesterId)
        val profileUuid = requireNotNull(database.timetableProfileDao().getProfileById(profileId)).uuid
        val scope = ScheduleScope(profileUuid, semesterId)
        val vault = CredentialsRepositoryImpl(ApplicationProvider.getApplicationContext(), database.timetableProfileDao(),
            database.semesterDao(), SemesterSelectionStore(failingDataStore))
        val sync = EduSyncRepositoryImpl(database, mutationGate, vault, startupSnapshotRuntime, activeStore)
        assertEquals(null, sync.observeActiveTarget(scope, SyncProviderType.ZF).first())
        assertEquals(0, database.syncSourceBindingDao().countByProfile(profileId))
        val bindingId = UUID.randomUUID().toString()
        database.syncSourceBindingDao().insert(SyncSourceBindingEntity(bindingId, profileId, semesterId,
            SyncProviderType.ZF.name, 1, 1))
        val target = EduSyncTarget(scope, bindingId)
        assertEquals(target, sync.observeActiveTarget(scope, SyncProviderType.ZF).first())
        assertEquals(null, sync.observeActiveTarget(scope, SyncProviderType.QIDI).first())
        val otherSemester = insertSemester(profileId)
        database.timetableProfileDao().updateActiveSemesterId(profileId, otherSemester)
        assertEquals(null, sync.observeActiveTarget(scope, SyncProviderType.ZF).first())
        database.timetableProfileDao().updateActiveSemesterId(profileId, semesterId)
        sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
        val rows = listOf(EduSyncRemoteCourse(EduSyncRemoteKey("course-id", "schedule-id"),
            course(0, 0, false).copy(name = "合成教务课").toDomain()))
        val snapshot = verifiedEduSnapshot(target, rows)

        val stale = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(stale.id, EduSyncState.FETCHING).getOrThrow()
        database.courseDao().insertCourse(course(semesterId, 0, false).copy(name = "独立课程", locallyEdited = true))
        assertTrue(sync.acceptSnapshot(stale.id, snapshot).isFailure)
        assertEquals(EduSyncState.VALIDATION_FAILED, sync.readRun(stale.id)?.state)
        assertEquals(listOf("独立课程"), database.courseDao().getCoursesBySemesterOnce(semesterId).map { it.name })

        val current = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        assertTrue(sync.acknowledgeEffects(current.id).isFailure)
        sync.reportStage(current.id, EduSyncState.FETCHING).getOrThrow()
        val result = sync.acceptSnapshot(current.id, snapshot).getOrThrow()
        assertEquals(EduSyncState.NOTIFYING, result.state)
        assertEquals(1, result.appliedCount)
        assertEquals(setOf("独立课程", "合成教务课"), database.courseDao().getCoursesBySemesterOnce(semesterId).map { it.name }.toSet())
        val dao = database.eduSyncDao()
        val committed = requireNotNull(dao.run(current.id))
        // 两条旧记录排序在真实任务之前。批量上限为一时仍要返回后面的有效任务。
        val invalidProofId = "00000000-0000-0000-0000-000000000001"
        val oldCredentialId = "00000000-0000-0000-0000-000000000002"
        dao.insertRun(committed.copy(id = invalidProofId, committedRevision = null))
        dao.insertRun(committed.copy(id = oldCredentialId, credentialGeneration = "synthetic-old-generation"))
        val restarted = EduSyncRepositoryImpl(database, mutationGate, vault, startupSnapshotRuntime, activeStore)
        assertEquals(listOf(current.id), restarted.pendingNotificationRunIds(1).getOrThrow())
        assertEquals(EduSyncState.CANCELED, restarted.readRun(invalidProofId)?.state)
        assertEquals(EduSyncInvalidation.TARGET_CHANGED, restarted.readRun(invalidProofId)?.invalidation)
        assertEquals(EduSyncState.CANCELED, restarted.readRun(oldCredentialId)?.state)
        assertEquals(EduSyncInvalidation.AUTHORIZATION_CHANGED, restarted.readRun(oldCredentialId)?.invalidation)
        assertEquals(null, dao.run(oldCredentialId)?.remoteTermKey)
        assertTrue(restarted.acknowledgeEffects(invalidProofId).isFailure)
        assertEquals(EduSyncState.NOTIFYING, restarted.verifyEffectLease(current.id).getOrThrow().state)
        assertEquals(EduSyncState.SUCCESS, restarted.acknowledgeEffects(current.id).getOrThrow().state)
        assertEquals(EduSyncState.SUCCESS, restarted.acknowledgeEffects(current.id).getOrThrow().state)
        assertTrue(restarted.pendingNotificationRunIds(1).getOrThrow().isEmpty())

        val weak = EduSyncRemoteCourse(null, course(0, 0, false).copy(name = "合成弱标识课程").toDomain())
        val weakSnapshot = verifiedEduSnapshot(target, rows + weak)
        val weakRun = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(weakRun.id, EduSyncState.FETCHING).getOrThrow()
        assertEquals(EduSyncState.CONFLICT_PENDING, sync.acceptSnapshot(weakRun.id, weakSnapshot).getOrThrow().state)
        val change = sync.readReview(weakRun.id).getOrThrow().changes.single()
        assertEquals(1, sync.applyReview(weakRun.id, mapOf(change.id to EduSyncReviewDecision.ADOPT_REMOTE)).getOrThrow().appliedCount)
        val toEdit = database.courseDao().getCoursesBySemesterOnce(semesterId).single { it.name == weak.course.name }
        database.courseDao().updateCourse(toEdit.copy(location = "已手改", locallyEdited = true))
        val repeated = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(repeated.id, EduSyncState.FETCHING).getOrThrow()
        assertEquals(EduSyncState.NO_CHANGES, sync.acceptSnapshot(repeated.id, weakSnapshot).getOrThrow().state)
        assertEquals(1, database.courseDao().getCoursesBySemesterOnce(semesterId).count { it.name == weak.course.name })

        val nextWeak = weak.copy(course = weak.course.copy(name = "需要重新审阅"))
        val staleReview = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(staleReview.id, EduSyncState.FETCHING).getOrThrow()
        assertEquals(EduSyncState.CONFLICT_PENDING, sync.acceptSnapshot(staleReview.id,
            verifiedEduSnapshot(target, rows + weak + nextWeak)).getOrThrow().state)
        assertEquals(null, sync.observeHistory(target).first().single { it.id == staleReview.id }.invalidation)
        val pending = sync.readReview(staleReview.id).getOrThrow().changes.single()
        database.courseDao().updateCourse(toEdit.copy(location = "审阅后又编辑", locallyEdited = true))
        assertEquals(EduSyncInvalidation.REVIEW_EXPIRED,
            sync.observeHistory(target).first().single { it.id == staleReview.id }.invalidation)
        assertEquals(null, sync.readRun(staleReview.id)?.invalidation)
        val rejected = sync.applyReview(staleReview.id, mapOf(pending.id to EduSyncReviewDecision.ADOPT_REMOTE)).exceptionOrNull()
        assertTrue(rejected is EduSyncReviewExpiredException)
        assertEquals(EduSyncInvalidation.REVIEW_EXPIRED, sync.readRun(staleReview.id)?.invalidation)
        assertEquals(null, database.eduSyncDao().run(staleReview.id)?.reviewJson)
        assertTrue(sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow().id != staleReview.id)
    }

    @Test
    fun profileCredentialRotationRevokesOtherSemestersBeforeTheyCanEnqueueAndClearPurgesTheirDrafts() = runBlocking {
        val profile = insertProfile("多学期教务", 0)
        val profileUuid = requireNotNull(database.timetableProfileDao().getProfileById(profile)).uuid
        val activeSemester = insertSemester(profile)
        val targetSemester = insertSemester(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, activeSemester)
        activeStore.selectProfile(profile)
        val binding = SyncSourceBindingEntity(UUID.randomUUID().toString(), profile, targetSemester, SyncProviderType.ZF.name, 1, 1)
        database.syncSourceBindingDao().insert(binding)
        val target = EduSyncTarget(ScheduleScope(profileUuid, targetSemester), binding.sourceBindingId)
        val vault = CredentialsRepositoryImpl(ApplicationProvider.getApplicationContext(), database.timetableProfileDao(),
            database.semesterDao(), SemesterSelectionStore(failingDataStore))
        val localCoordinator = createCoordinator(activeStore, failingDataStore, mutationGate, credentialsRepository = vault)
        val sync = EduSyncRepositoryImpl(database, mutationGate, vault, startupSnapshotRuntime, activeStore)
        val credential = SyncCredentials(SyncProviderType.ZF, SyncCredentialType.PASSWORD, "synthetic-old", "fixture")
        val strong = EduSyncRemoteCourse(EduSyncRemoteKey("course", "schedule"), course(0, 0, false).toDomain())
        val weak = EduSyncRemoteCourse(null, strong.course.copy(name = "合成待审阅课程"))
        try {
            vault.saveCredentials(profile, credential)
            sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
            val initial = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(initial.id, EduSyncState.FETCHING).getOrThrow()
            sync.acceptSnapshot(initial.id, verifiedEduSnapshot(target, listOf(strong))).getOrThrow()
            sync.acknowledgeEffects(initial.id).getOrThrow()
            val pending = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(pending.id, EduSyncState.FETCHING).getOrThrow()
            assertEquals(EduSyncState.CONFLICT_PENDING, sync.acceptSnapshot(pending.id,
                verifiedEduSnapshot(target, listOf(strong, weak))).getOrThrow().state)

            // 凭据文件已换代但 Room 失效事务尚未提交时，也不能复用仍存在的旧来源。
            val oldUnbind = requireNotNull(localCoordinator.readCredentialUnbindRevision(profile, SyncProviderType.ZF))
            assertEquals(SyncProviderType.ZF to oldUnbind, vault.observeCredentialBindingRevision(profileUuid).first())
            assertEquals(null, sync.observeHistory(target).first().single { it.id == pending.id }.invalidation)
            vault.saveCredentials(profile, credential.copy(username = "synthetic-new-file"))
            assertTrue(vault.observeCredentialBindingRevision(profileUuid).first()?.second != oldUnbind)
            assertTrue(database.eduSyncDao().source(binding.sourceBindingId) != null)
            assertEquals(EduSyncInvalidation.REVIEW_EXPIRED,
                sync.observeHistory(target).first().single { it.id == pending.id }.invalidation)
            assertTrue(localCoordinator.clearCredentialsAndUnbindIfActive(profile, SyncProviderType.ZF, oldUnbind)
                is CredentialBindingMutationResult.Rejected)
            assertEquals("synthetic-new-file", vault.getCredentials(profile)?.username)
            assertTrue(sync.enqueue(target, EduSyncMode.FOREGROUND).isFailure)
            assertEquals(null, database.eduSyncDao().source(binding.sourceBindingId))
            assertEquals(null, database.eduSyncDao().run(pending.id)?.reviewJson)
            // 同一 Profile 里未访问的来源由显式重绑操作统一作废。
            sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
            val beforeRebind = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(beforeRebind.id, EduSyncState.FETCHING).getOrThrow()
            assertEquals(EduSyncState.CONFLICT_PENDING, sync.acceptSnapshot(beforeRebind.id,
                verifiedEduSnapshot(target, listOf(strong, weak))).getOrThrow().state)
            val rotation = localCoordinator.saveCredentialsAndRebindIfActive(profile, credential.copy(username = "synthetic-new"))
            assertTrue(rotation is CredentialBindingMutationResult.Success)
            assertEquals(binding, database.syncSourceBindingDao().getBySemesterOnce(targetSemester))
            assertEquals(null, database.eduSyncDao().source(binding.sourceBindingId))
            assertTrue(sync.enqueue(target, EduSyncMode.FOREGROUND).isFailure)
            val oldReview = requireNotNull(database.eduSyncDao().run(pending.id))
            assertEquals(EduSyncInvalidation.AUTHORIZATION_CHANGED.name, oldReview.invalidation)
            assertEquals(null, oldReview.reviewJson)
            assertEquals(null, oldReview.credentialGeneration)
            assertEquals(null, oldReview.remoteTermKey)
            assertEquals(null, database.eduSyncDao().run(beforeRebind.id)?.reviewJson)
            assertEquals(EduSyncState.SUCCESS, sync.readRun(initial.id)?.state)
            assertTrue(sync.acceptSnapshot(pending.id, verifiedEduSnapshot(target, listOf(strong, weak))).isFailure)

            sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
            val current = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            assertTrue(current.lease.credentialGeneration != initial.lease.credentialGeneration)
            sync.reportStage(current.id, EduSyncState.FETCHING).getOrThrow()
            sync.acceptSnapshot(current.id, verifiedEduSnapshot(target, listOf(strong, weak))).getOrThrow()
            // 模拟备份替换的原事务，即使绑定 UUID 被原样插回，旧审阅也必须失效。
            database.withTransaction {
                database.syncSourceBindingDao().deleteBySemester(targetSemester)
                database.syncSourceBindingDao().insert(binding)
            }
            assertEquals(null, database.eduSyncDao().source(binding.sourceBindingId))
            assertEquals(null, database.eduSyncDao().run(current.id)?.reviewJson)
            assertTrue(sync.enqueue(target, EduSyncMode.FOREGROUND).isFailure)

            sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
            val beforeClear = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(beforeClear.id, EduSyncState.FETCHING).getOrThrow()
            sync.acceptSnapshot(beforeClear.id, verifiedEduSnapshot(target, listOf(strong, weak))).getOrThrow()
            // Settings 全量清除先直调凭据仓库，再清全量学期。
            OperationalCredentialsRepository(vault, database, mutationGate).clearCredentials(profile)
            assertEquals(null, database.eduSyncDao().source(binding.sourceBindingId))
            assertEquals(null, database.eduSyncDao().run(beforeClear.id)?.reviewJson)
            assertTrue(localCoordinator.saveCredentialsAndRebindIfActive(profile, credential) is CredentialBindingMutationResult.Success)
            val currentUnbind = requireNotNull(localCoordinator.readCredentialUnbindRevision(profile, SyncProviderType.ZF))
            assertTrue(localCoordinator.clearCredentialsAndUnbindIfActive(profile, SyncProviderType.QIDI, currentUnbind)
                is CredentialBindingMutationResult.Rejected)
            val differentProfile = insertProfile("别的活动课表", 1)
            activeStore.selectProfile(differentProfile)
            assertTrue(localCoordinator.clearCredentialsAndUnbindIfActive(profile, SyncProviderType.ZF, currentUnbind)
                is CredentialBindingMutationResult.Rejected)
            activeStore.selectProfile(profile)
            assertEquals(credential, vault.getCredentials(profile))
            assertTrue(localCoordinator.clearCredentialsAndUnbindIfActive(profile, SyncProviderType.ZF, currentUnbind)
                is CredentialBindingMutationResult.Success)
            assertEquals(null, vault.getCredentials(profile))
            assertEquals(0, database.syncSourceBindingDao().countByProfile(profile))
            localCoordinator.deleteAllSemesters()
            assertEquals(null, database.eduSyncDao().run(beforeClear.id))
            assertEquals(null, database.eduSyncDao().run(initial.id))
        } finally {
            vault.clearCredentials(profile)
        }
    }

    private fun verifiedEduSnapshot(target: EduSyncTarget, rows: List<EduSyncRemoteCourse>) = EduSyncRemoteSnapshot(
        target, "synthetic-term", authenticated = true, tlsVerified = true, sourceVerified = true, complete = true,
        confirmedEmpty = false, payloadSha256 = EduSyncPlanner.digest(rows), rows = rows,
    )

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
        preferencesFile.delete()
    }

    @Test
    fun invalidSelectionSelfHealsAndDeletionUsesStableNextFallback() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val third = insertProfile("C", 2)
        activeStore.selectProfile(999L)

        assertEquals(first, coordinator.observeActiveContext().firstValue()?.profile?.id)
        coordinator.switch(second)
        val impact = requireNotNull(coordinator.previewDeletion(second))
        assertEquals(0, impact.semesterCount)
        assertTrue(impact.semesterRevisions.isEmpty())
        val result = coordinator.delete(impact)

        assertTrue(result is ProfileMutationResult.Success)
        assertEquals(third, (result as ProfileMutationResult.Success).activeContext.profile.id)
        assertEquals(third, activeStore.activeProfileId.firstValue())
    }

    @Test
    fun createSemesterIsAtomicAndCrossProfileActivationIsRejected() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        activeStore.selectProfile(first)
        val created = coordinator.createSemester(first, NewSemesterSpec("2026 秋", 1L, 20))
        val semesterId = (created as ProfileMutationResult.Success).activeContext.semester?.id

        assertEquals(semesterId, database.timetableProfileDao().getProfileById(first)?.activeSemesterId)
        val rejected = coordinator.setActiveSemester(second, semesterId)
        assertTrue(rejected is ProfileMutationResult.Rejected)
        assertEquals(null, database.timetableProfileDao().getProfileById(second)?.activeSemesterId)
    }

    @Test
    fun invalidActiveSemesterRepairsOnceForMultipleSubscribersAndKeepsEmittingLaterSelectionChanges() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val secondSemester = insertSemester(second)
        database.timetableProfileDao().updateActiveSemesterId(first, 999L)
        activeStore.selectProfile(first)
        val transactionsBeforeObservation = repairTransactionRunner.transactionCount
        val firstObserver = ActiveContextObserver(first, second, secondSemester)
        val secondObserver = ActiveContextObserver(first, second, secondSemester)
        val firstSubscription = launch(Dispatchers.Default) {
            coordinator.observeActiveContext().collect(firstObserver::record)
        }
        val secondSubscription = launch(Dispatchers.Default) {
            coordinator.observeActiveContext().collect(secondObserver::record)
        }

        try {
            awaitWithTimeout("第一个订阅者的初始修复", firstObserver.initial)
            awaitWithTimeout("第二个订阅者的初始修复", secondObserver.initial)
            assertEquals(transactionsBeforeObservation + 1, repairTransactionRunner.transactionCount)
            assertEquals(null, database.timetableProfileDao().getProfileById(first)?.activeSemesterId)

            coordinator.switch(second)
            val firstSwitched = awaitWithTimeout("第一个订阅者的 Profile 切换", firstObserver.switched)
            val secondSwitched = awaitWithTimeout("第二个订阅者的 Profile 切换", secondObserver.switched)
            assertEquals(second, firstSwitched?.profile?.id)
            assertEquals(second, secondSwitched?.profile?.id)
            assertEquals(null, firstSwitched?.semester)
            assertEquals(null, secondSwitched?.semester)

            coordinator.setActiveSemester(second, secondSemester)
            val firstFinal = awaitWithTimeout("第一个订阅者的活动学期更新", firstObserver.final)
            val secondFinal = awaitWithTimeout("第二个订阅者的活动学期更新", secondObserver.final)
            assertEquals(secondSemester, firstFinal?.semester?.id)
            assertEquals(secondSemester, secondFinal?.semester?.id)
        } finally {
            firstSubscription.cancelAndJoin()
            secondSubscription.cancelAndJoin()
        }
    }

    @Test
    fun consistentActiveSemesterDoesNotOpenRepairTransactionOrWriteRepairData() = runBlocking {
        val profileId = insertProfile("一致课表", 0)
        val semesterId = insertSemester(profileId)
        database.timetableProfileDao().updateActiveSemesterId(profileId, semesterId)
        activeStore.selectProfile(profileId)
        val transactionsBeforeObservation = repairTransactionRunner.transactionCount

        val activeContext = coordinator.observeActiveContext().firstValue()

        assertEquals(profileId, activeContext?.profile?.id)
        assertEquals(semesterId, activeContext?.semester?.id)
        assertEquals(transactionsBeforeObservation, repairTransactionRunner.transactionCount)
        assertEquals(semesterId, database.timetableProfileDao().getProfileById(profileId)?.activeSemesterId)
    }

    @Test
    fun newSubscriberReloadsDaoAndDataStoreAfterPreviousSubscribersStop() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val firstSemester = insertSemester(first)
        val secondSemester = insertSemester(second)
        database.timetableProfileDao().updateActiveSemesterId(first, firstSemester)
        activeStore.selectProfile(first)

        assertEquals(firstSemester, coordinator.observeActiveContext().firstValue()?.semester?.id)
        // Waiting past the shared upstream grace period proves replay is not used as a stale manual cache.
        delay(5_500)
        coordinator.switch(second)
        coordinator.setActiveSemester(second, secondSemester)

        assertEquals(secondSemester, coordinator.observeActiveContext().firstValue()?.semester?.id)
    }

    @Test
    fun activeSubscriberDoesNotLetImmediateFreshReadUseStaleSharedReplay() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val secondSemester = insertSemester(second)
        activeStore.selectProfile(first)
        val initial = CompletableDeferred<ActiveTimetableContext?>()
        val subscription = launch(Dispatchers.Default) {
            coordinator.observeActiveContext().collect { context ->
                if (context?.profile?.id == first) initial.complete(context)
            }
        }

        try {
            awaitWithTimeout("共享上游初始上下文", initial)
            coordinator.switch(second)
            assertEquals(second, coordinator.getActiveContext()?.profile?.id)

            coordinator.setActiveSemester(second, secondSemester)
            assertEquals(secondSemester, coordinator.getActiveContext()?.semester?.id)
        } finally {
            subscription.cancelAndJoin()
        }
    }

    @Test
    fun dataStoreFallbackInitializationFailureIsSurfacedInsteadOfRetryingForever() = runBlocking {
        val profile = insertProfile("A", 0)
        val failingStore = AlwaysFailingReadDataStore()
        val localCoordinator = createCoordinator(
            activeStore = ActiveProfileSelectionStore(failingStore),
            dataStore = failingStore,
        )

        val failure = runCatching {
            withTimeout(1_500) { localCoordinator.observeActiveContext().firstValue() }
        }.exceptionOrNull()

        assertTrue("应直接向订阅者暴露初始化失败，实际为 $failure", failure is IllegalStateException)
        assertTrue((failure as? IllegalStateException)?.cause is IOException)
        val readsAfterFailure = failingStore.readCount
        delay(1_100)
        assertEquals(readsAfterFailure, failingStore.readCount)
        assertTrue(readsAfterFailure in 1..2)
        assertTrue(profile > 0L)
    }

    @Test
    fun initializationWriteFailureIsSurfacedWithoutBusyRetry() = runBlocking {
        insertProfile("A", 0)
        val failingStore = AlwaysFailingWriteDataStore()
        val localCoordinator = createCoordinator(
            activeStore = ActiveProfileSelectionStore(failingStore),
            dataStore = failingStore,
        )

        val failure = runCatching {
            withTimeout(1_500) { localCoordinator.observeActiveContext().firstValue() }
        }.exceptionOrNull()

        assertTrue("初始化失败应可见，实际为 $failure", failure is IllegalStateException)
        assertTrue((failure as? IllegalStateException)?.cause is IOException)
        assertEquals(1, failingStore.writeCount)
    }

    @Test
    fun permanentlyBlockedGateFailsFreshReadWithinBoundedTime() = runBlocking {
        insertProfile("A", 0)
        val lease = mutationGate.acquireLease()
        lease.blockPermanently()
        lease.release()

        val failure = runCatching {
            withTimeout(1_500) { coordinator.getActiveContext() }
        }.exceptionOrNull()

        assertTrue(failure is OperationalDataMutationBlockedException)
    }

    @Test
    fun permanentlyBlockedGateFailsSharedObserverInsteadOfRetryingForever() = runBlocking {
        insertProfile("A", 0)
        val blockedGate = OperationalDataMutationGate()
        val lease = blockedGate.acquireLease()
        lease.blockPermanently()
        lease.release()
        val localCoordinator = createCoordinator(
            activeStore = activeStore,
            dataStore = failingDataStore,
            mutationGate = blockedGate,
        )

        val failure = runCatching {
            withTimeout(1_500) { localCoordinator.observeActiveContext().firstValue() }
        }.exceptionOrNull()

        assertTrue(failure is OperationalDataMutationBlockedException)
    }

    @Test
    fun cancellingObserverDoesNotBecomeSharedFailure() = runBlocking {
        val profile = insertProfile("A", 0)
        activeStore.selectProfile(profile)
        val initial = CompletableDeferred<Unit>()
        val subscription = launch(Dispatchers.Default) {
            coordinator.observeActiveContext().collect { initial.complete(Unit) }
        }

        awaitWithTimeout("取消前的活动上下文", initial)
        subscription.cancelAndJoin()

        assertEquals(profile, withTimeout(1_500) { coordinator.getActiveContext() }?.profile?.id)
    }

    @Test
    fun cloneRemapsOnlyOriginsThatExistInsideSourceProfile() = runBlocking {
        val source = insertProfile("来源", 0)
        val sourceSemester = insertSemester(source)
        database.timetableProfileDao().updateActiveSemesterId(source, sourceSemester)
        val base = database.courseDao().insertCourse(course(sourceSemester, originId = 0L, modified = false))
        database.courseDao().insertCourse(course(sourceSemester, originId = base, modified = true))

        val cloned = coordinator.create(ProfileCreationRequest.Clone("副本", source)) as ProfileMutationResult.Success
        val clonedCourses = database.courseDao().getCoursesByProfileOnce(cloned.activeContext.profile.id)
        val clonedBase = clonedCourses.single { !it.isModified }
        val clonedFragment = clonedCourses.single { it.isModified }
        assertEquals(clonedBase.id, clonedFragment.originId)
    }

    @Test
    fun cloneRemapsLegacyFamilyWhoseOriginalAnchorWasRemoved() = runBlocking {
        val source = insertProfile("来源", 0)
        val sourceSemester = insertSemester(source)
        database.timetableProfileDao().updateActiveSemesterId(source, sourceSemester)
        database.courseDao().insertCourse(course(sourceSemester, originId = 777L, modified = false))
        database.courseDao().insertCourse(course(sourceSemester, originId = 777L, modified = true).copy(location = "调课教室"))

        val cloned = coordinator.create(ProfileCreationRequest.Clone("副本", source)) as ProfileMutationResult.Success
        val sourceRows = database.courseDao().getCoursesByProfileOnce(source)
        val clonedRows = database.courseDao().getCoursesByProfileOnce(cloned.activeContext.profile.id)
        assertEquals(listOf(777L, 777L), sourceRows.map { it.originId })
        assertEquals(listOf(clonedRows.first().id, clonedRows.first().id), clonedRows.map { it.originId })
        assertEquals("调课教室", clonedRows.single { it.isModified }.location)
    }

    @Test
    fun cloneRejectsOriginFromAnotherProfileWithoutCreatingPartialProfile() = runBlocking {
        val source = insertProfile("来源", 0)
        val foreign = insertProfile("其他", 1)
        val sourceSemester = insertSemester(source)
        val foreignSemester = insertSemester(foreign)
        database.timetableProfileDao().updateActiveSemesterId(source, sourceSemester)

        val foreignCourse = database.courseDao().insertCourse(course(foreignSemester, originId = 0L, modified = false))
        database.courseDao().insertCourse(course(sourceSemester, originId = foreignCourse, modified = true))
        val before = database.timetableProfileDao().countProfiles()
        val rejected = coordinator.create(ProfileCreationRequest.Clone("非法副本", source))
        assertTrue(rejected is ProfileMutationResult.Rejected)
        assertEquals(before, database.timetableProfileDao().countProfiles())
    }

    @Test
    fun dataStoreWriteThenThrowRestoresExactSelectionBeforeRejectingSwitchAndDelete() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        activeStore.selectProfile(first)

        failingDataStore.failNextWrite = IOException("after write")
        assertTrue(coordinator.switch(second) is ProfileMutationResult.Rejected)
        assertEquals(first, activeStore.rawActiveProfileId.first())

        val impact = requireNotNull(coordinator.previewDeletion(first))
        failingDataStore.failNextWrite = IOException("after write")
        assertTrue(coordinator.delete(impact) is ProfileMutationResult.Rejected)
        assertEquals(first, activeStore.rawActiveProfileId.first())
        assertEquals(2, database.timetableProfileDao().countProfiles())
    }

    @Test
    fun dataStoreWriteThenCancelRestoresSelectionBeforePropagatingCancellation() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        activeStore.selectProfile(first)
        failingDataStore.failNextWrite = CancellationException("after write")
        var cancellationObserved = false

        try {
            coordinator.switch(second)
        } catch (_: CancellationException) {
            cancellationObserved = true
        }

        assertTrue(cancellationObserved)
        assertEquals(first, activeStore.rawActiveProfileId.first())
        assertEquals(0L, database.timetableProfileDao().getProfileById(second)?.lastUsedAt)
    }

    @Test
    fun capturedBindingCommitsAfterUiSwitchAndProviderRebindInvalidatesOldTask() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val firstSemester = insertSemester(first)
        database.timetableProfileDao().updateActiveSemesterId(first, firstSemester)
        activeStore.selectProfile(first)
        val oldBinding = requireNotNull(
            coordinator.ensureSourceBindingIfStillActive(first, firstSemester, SyncProviderType.WAKEUP),
        )

        coordinator.switch(second)
        assertTrue(
            coordinator.replaceCoursesForCapturedBinding(
                profileId = first,
                semesterId = firstSemester,
                provider = SyncProviderType.WAKEUP,
                sourceBindingId = oldBinding,
                courses = listOf(course(firstSemester, originId = 0, modified = false).toDomain()),
            ),
        )
        assertEquals(second, activeStore.activeProfileId.first())

        coordinator.switch(first)
        val rebind = coordinator.saveCredentialsAndRebindIfActive(
            first,
            SyncCredentials(
                provider = SyncProviderType.ZF,
                type = com.dawncourse.core.domain.model.SyncCredentialType.PASSWORD,
                username = "user",
                secret = "secret",
                endpointUrl = "https://example.test",
            ),
        )
        assertTrue(rebind is com.dawncourse.core.domain.repository.CredentialBindingMutationResult.Success)
        val newBinding = database.syncSourceBindingDao().getBySemesterOnce(firstSemester)
        assertTrue(newBinding != null && newBinding.sourceBindingId != oldBinding)
        assertTrue(
            !coordinator.replaceCoursesForCapturedBinding(
                profileId = first,
                semesterId = firstSemester,
                provider = SyncProviderType.WAKEUP,
                sourceBindingId = oldBinding,
                courses = emptyList(),
            ),
        )

        val firstZfBinding = requireNotNull(newBinding).sourceBindingId
        val sameProviderRebind = coordinator.saveCredentialsAndRebindIfActive(
            first,
            SyncCredentials(
                provider = SyncProviderType.ZF,
                type = com.dawncourse.core.domain.model.SyncCredentialType.PASSWORD,
                username = "other-user",
                secret = "other-secret",
                endpointUrl = "https://example.test",
            ),
        )
        assertTrue(sameProviderRebind is com.dawncourse.core.domain.repository.CredentialBindingMutationResult.Success)
        val secondZfBinding = requireNotNull(database.syncSourceBindingDao().getBySemesterOnce(firstSemester))
        assertTrue(secondZfBinding.sourceBindingId != firstZfBinding)
        assertTrue(
            !coordinator.replaceCoursesForCapturedBinding(
                profileId = first,
                semesterId = firstSemester,
                provider = SyncProviderType.ZF,
                sourceBindingId = firstZfBinding,
                courses = emptyList(),
            ),
        )
    }

    @Test
    fun activeActionGateRejectsOldProfileAfterSwitch() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val semester = insertSemester(first)
        database.timetableProfileDao().updateActiveSemesterId(first, semester)
        activeStore.selectProfile(first)
        var calls = 0

        coordinator.executeActiveAction(first, semester) { calls++ }
        coordinator.switch(second)
        val rejected = coordinator.executeActiveAction(first, semester) { calls++ }

        assertEquals(1, calls)
        assertEquals(null, rejected)
    }

    @Test
    fun activeActionGateHoldsSelectionLockUntilSystemActionFinishes() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val semester = insertSemester(first)
        database.timetableProfileDao().updateActiveSemesterId(first, semester)
        activeStore.selectProfile(first)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val action = async(Dispatchers.Default) {
            coordinator.executeActiveAction(first, semester) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val switch = async(Dispatchers.Default) { coordinator.switch(second) }

        delay(50)
        assertFalse(switch.isCompleted)
        release.complete(Unit)
        action.await()
        assertTrue(switch.await() is ProfileMutationResult.Success)
        assertEquals(second, activeStore.activeProfileId.first())
    }

    @Test
    fun queuedProfileSwitchInvalidatesCalendarUpdateAfterCallerPrecheck() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val semester = insertSemester(first)
        database.timetableProfileDao().updateActiveSemesterId(first, semester)
        activeStore.selectProfile(first)
        val observed = requireNotNull(coordinator.getActiveContext())
        val calendar = calendarRepository()
        val initial = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("07:00", "08:00")))
        calendar.savePolicy(semester, initial).getOrThrow()

        val (switching, saving) = mutationGate.withMutation {
            val switching = async(start = CoroutineStart.UNDISPATCHED) { coordinator.switch(second) }
            val saving = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updatePolicyIfScopeActive(first, semester, observed.profile.uuid) {
                    it.copy(defaultSectionTimes = emptyList())
                }
            }
            switching to saving
        }
        assertTrue(switching.await() is ProfileMutationResult.Success)
        assertTrue(saving.await().isFailure)
        assertEquals(initial, calendar.observePolicy(semester).first())
    }

    @Test
    fun queuedSemesterEditRejectsTeachingDayWriteBasedOnThePreviousStartDate() = runBlocking {
        val profile = insertProfile("整日安排", 0)
        val semesterId = insertSemester(profile)
        val active = activateTestSemester(profile, semesterId)
        val original = requireNotNull(active.semester)
        val calendar = calendarRepository()
        val changed = requireNotNull(database.semesterDao().getSemesterById(semesterId))
            .copy(startDate = original.startDate + Duration.ofDays(1).toMillis())
        val target = TeachingDayOverride(LocalDate.parse("2026-09-07"), note = "校运会")
        val saving = mutationGate.withMutation {
            val saving = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updatePolicyIfScopeActive(profile, semesterId, active.profile.uuid, expectedSemester = original) {
                    error("学期已变化时不得执行转换")
                }
            }
            database.semesterDao().updateSemester(changed)
            saving
        }

        assertTrue(saving.await().exceptionOrNull() is CourseCalendarRepository.UpdateRejected)
        assertNull(database.courseCalendarDao().get(semesterId))
        calendar.updatePolicyIfScopeActive(profile, semesterId, active.profile.uuid, expectedSemester = changed.toDomain()) {
            it.copy(teachingDayOverrides = listOf(target))
        }.getOrThrow()
        assertEquals(listOf(target), calendar.observePolicy(semesterId).first().teachingDayOverrides)
    }

    @Test
    fun recreatedSemesterRejectsOldCalendarGenerationEvenWhenMetadataAndPolicyMatch() = runBlocking {
        val profileId = insertProfile("整日安排", 0)
        val semesterId = insertSemester(profileId)
        val active = activateTestSemester(profileId, semesterId)
        val scope = ScheduleScope(active.profile.uuid, semesterId)
        val calendar = calendarRepository()
        val rule = TeachingDayOverride(LocalDate.parse("2026-09-07"), note = "校运会")
        val policy = CourseCalendarPolicy(teachingDayOverrides = listOf(rule))
        calendar.savePolicy(semesterId, policy).getOrThrow()
        val original = requireNotNull(calendar.observeScopedPolicy(scope).first())

        mutationGate.withProfileMutation {
            database.withTransaction {
                val semester = requireNotNull(database.semesterDao().getSemesterById(semesterId))
                database.semesterDao().deleteSemester(semester)
                database.semesterDao().insertSemester(semester)
                database.courseCalendarDao().save(policy.encodePolicy(semesterId))
            }
        }
        val recreated = requireNotNull(calendar.observeScopedPolicy(scope).first())
        assertEquals(original.semester, recreated.semester)
        assertEquals(original.policy, recreated.policy)
        assertTrue(original.generation != recreated.generation)

        val rejected = calendar.updatePolicyIfScopeActive(
            profileId, semesterId, scope.profileUuid,
            expectedSemester = original.semester, expectedGeneration = original.generation,
        ) { error("旧世代不得执行转换") }
        assertTrue(rejected.exceptionOrNull() is CourseCalendarRepository.UpdateRejected)
        assertEquals(recreated, calendar.observeScopedPolicy(scope).first())

        val times = listOf(SectionTime("08:00", "09:00"))
        calendar.updatePolicy(semesterId) { it.copy(defaultSectionTimes = times) }.getOrThrow()
        calendar.updatePolicyIfScopeActive(
            profileId, semesterId, scope.profileUuid,
            expectedSemester = recreated.semester, expectedGeneration = recreated.generation,
        ) { it.copy(teachingDayOverrides = emptyList()) }.getOrThrow()
        assertEquals(CourseCalendarPolicy(defaultSectionTimes = times), calendar.observePolicy(semesterId).first())
    }

    @Test
    fun queuedCourseEditRejectsOccurrenceWriteBasedOnThePreviousCourse() = runBlocking {
        val profile = insertProfile("课次调整", 0)
        val semester = insertSemester(profile)
        val active = activateTestSemester(profile, semester)
        val repository = courseRepository()
        val calendar = calendarRepository()
        val id = repository.insertCourse(course(semester, 0L, false).toDomain())
        val original = requireNotNull(repository.getCourseById(id))
        val changed = requireNotNull(database.courseDao().getCourseById(id)).copy(dayOfWeek = 2)
        val initial = CourseCalendarPolicy(timeZoneId = "Asia/Shanghai")
        calendar.savePolicy(semester, initial).getOrThrow()
        var transformed = false

        val (saving, changedRevision) = mutationGate.withMutation {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updateCoursePolicyIfScopeActive(profile, semester, active.profile.uuid, original) { _, policy, _ ->
                    transformed = true
                    val stop = CourseOccurrenceOverride("过期停课", id, LocalDate.parse("2027-03-08"), cancelled = true)
                    policy.copy(occurrenceOverrides = listOf(stop))
                }
            }
            // 同一个主键仍在学期内，先提交的原地编辑应使旧课次请求失效。
            database.withTransaction { database.courseDao().updateCourse(changed) }
            waiting to requireNotNull(database.scheduleChangeDao().read(active.profile.uuid, semester))
        }

        val rejected = saving.await().exceptionOrNull()
        assertTrue(rejected is CourseCalendarRepository.UpdateRejected)
        assertTrue(rejected?.message.orEmpty().contains("课程已变化"))
        assertFalse(transformed)
        assertEquals(initial, calendar.observePolicy(semester).first())
        assertEquals(changed, database.courseDao().getCourseById(id))
        assertEquals(changedRevision, database.scheduleChangeDao().read(active.profile.uuid, semester))
    }

    @Test
    fun occurrenceCommitReceivesTheLatestSemesterCalendarAndCommittedFallback() = runBlocking {
        val profile = insertProfile("有效排程", 0)
        val date = LocalDate.parse("2027-03-08")
        val zone = ZoneId.of("Asia/Shanghai")
        val semester = database.semesterDao().insertSemester(
            SemesterEntity(profileId = profile, name = "春季", startDate = date.atStartOfDay(zone).toInstant().toEpochMilli(), weekCount = 16),
        )
        val active = activateTestSemester(profile, semester)
        val repository = courseRepository()
        val calendar = calendarRepository()
        val id = repository.insertCourse(course(semester, 0L, false).toDomain())
        val original = requireNotNull(repository.getCourseById(id))
        val latestStart = date.minusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val semesterRow = requireNotNull(database.semesterDao().getSemesterById(semester))
        val policy = CourseCalendarPolicy(timeZoneId = zone.id, teachingDayOverrides = listOf(TeachingDayOverride(date.plusDays(1))))
        val fallback = listOf(SectionTime("08:30", "09:10"), SectionTime("09:20", "10:00"))
        val (settingsWrite, saving) = mutationGate.withMutation {
            val settingsWrite = async(start = CoroutineStart.UNDISPATCHED) { persistedSettings.setSectionTimes(fallback) }
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updateCoursePolicyIfScopeActive(profile, semester, active.profile.uuid, original) { current, latest, times ->
                    assertEquals(latestStart, current.startDate)
                    assertEquals(policy, latest)
                    assertEquals(fallback, times)
                    latest.copy(occurrenceOverrides = listOf(CourseOccurrenceOverride("换教室", id, date, location = "新教室")))
                }
            }
            database.withTransaction {
                database.semesterDao().updateSemester(semesterRow.copy(startDate = latestStart))
                database.courseCalendarDao().save(policy.encodePolicy(semester))
            }
            settingsWrite to waiting
        }
        settingsWrite.await()
        saving.await().getOrThrow()
        val stored = calendar.observePolicy(semester).first()
        assertEquals("新教室", stored.occurrenceOverrides.single().location)
        assertEquals(policy, stored.copy(occurrenceOverrides = emptyList()))
    }

    @Test
    fun wakeUpSyncKeepsLocalRowsAndNeverReintroducesMovedOriginal() = runBlocking {
        val profile = insertProfile("A", 0)
        val semester = insertSemester(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        activeStore.selectProfile(profile)
        val binding = requireNotNull(coordinator.ensureSourceBindingIfStillActive(profile, semester, SyncProviderType.WAKEUP))
        val source = course(semester, 0L, false).copy(name = "实验", teacher = "张老师", location = "旧教室")
        val existing = listOf(
            course(semester, 0L, false).copy(name = "手工课", color = ""),
            course(semester, 0L, false).copy(name = "自选颜色", color = "#AA1133"),
            source.copy(dayOfWeek = 3, location = "移动后的教室", isModified = true, originId = 900L),
        )
        val ids = database.courseDao().insertCourses(existing)
        val differentClass = source.copy(teacher = "李老师", location = "独立教学班")
        val original = course(semester, 0L, false).copy(name = "专题课", teacher = "原教师")
        val editedId = database.courseDao().insertCourse(original)
        val edited = original.toDomain().copy(id = editedId, teacher = "新教师", startSection = 4)
        assertEquals(
            CourseRepository.AtomicSaveResult.Success,
            courseRepository().saveCoursesIfScopeActive(profile, semester, listOf(edited), editedId),
        )
        repeat(2) {
            assertTrue(coordinator.replaceCoursesForCapturedBinding(
                profile, semester, SyncProviderType.WAKEUP, binding,
                listOf(source.toDomain(), differentClass.toDomain(), original.toDomain()),
            ))
        }
        val current = database.courseDao().getCoursesBySemesterOnce(semester)
        assertEquals(existing.zip(ids) { row, id -> row.copy(id = id) }, current.filter { it.id in ids })
        assertEquals(edited.copy(locallyEdited = true), current.single { it.id == editedId }.toDomain())
        assertEquals(listOf(differentClass), current.filterNot { it.id in ids || it.id == editedId }.map { it.copy(id = 0L) })

        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("学期", 1L, 20),
            listOf(original.toDomain()),
        )
        val preview = importCommitRepository().previewChanges(request, ImportApplyMode.MERGE).getOrThrow()
        assertEquals(original.toDomain(), preview.changes.single().after)
    }

    @Test
    fun automaticImportCommitsCapturedProfileWithoutChangingCurrentSelection() = runBlocking {
        val first = insertProfile("A", 0)
        val second = insertProfile("B", 1)
        val semester = insertSemester(first)
        database.timetableProfileDao().updateActiveSemesterId(first, semester)
        activeStore.selectProfile(first)
        val bindingId = requireNotNull(
            coordinator.ensureSourceBindingIfStillActive(first, semester, SyncProviderType.WAKEUP),
        )
        coordinator.switch(second)
        val repository = importCommitRepository()

        val result = repository.commit(
            ImportCommitRequest(
                destination = ImportDestination.OverwriteSemester(first, semester),
                semester = NewSemesterSpec("学期", 1L, 20),
                courses = listOf(course(semester, originId = 0L, modified = false).toDomain()),
                expectedSourceBindingId = bindingId,
            ),
        )

        assertTrue(result is ImportCommitResult.Success)
        assertEquals(second, activeStore.activeProfileId.first())
        assertEquals(1, database.courseDao().getCoursesBySemesterOnce(semester).size)
    }

    @Test
    fun importCommitReportsOnlyExactDistinctRows() = runBlocking {
        val profileId = insertProfile("A", 0)
        val semesterId = insertSemester(profileId)
        database.timetableProfileDao().updateActiveSemesterId(profileId, semesterId)
        activeStore.selectProfile(profileId)
        val duplicate = course(semesterId, originId = 0L, modified = false).toDomain()

        val result = importCommitRepository().commit(
            ImportCommitRequest(
                destination = ImportDestination.OverwriteSemester(profileId, semesterId),
                semester = NewSemesterSpec("学期", 1L, 20),
                courses = listOf(duplicate, duplicate),
            ),
        )

        assertTrue(result is ImportCommitResult.Success)
        assertEquals(1, (result as ImportCommitResult.Success).committedCourseCount)
        assertEquals(1, database.courseDao().getCoursesBySemesterOnce(semesterId).size)
    }

    @Test
    fun importSelectionWriteThenThrowRestoresSelectionAndRoomPreimage() = runBlocking {
        val original = insertProfile("A", 0)
        val other = insertProfile("B", 1)
        val otherSemester = insertSemester(other)
        val existingTimes = listOf(SectionTime("06:00", "07:00"))
        val calendar = calendarRepository()
        calendar.savePolicy(otherSemester, CourseCalendarPolicy(defaultSectionTimes = existingTimes)).getOrThrow()
        val initialGlobalTimes = settingsRepository.settings.first().sectionTimes
        activeStore.selectProfile(original)
        val before = database.timetableProfileDao().countProfiles()
        failingDataStore.failNextWrite = IOException("after write")

        val result = importCommitRepository().commit(
            ImportCommitRequest(
                destination = ImportDestination.NewProfile,
                newProfileName = "临时课表",
                semester = NewSemesterSpec("学期", 1L, 20),
                courses = emptyList(),
                initialSectionTimes = listOf(SectionTime("10:00", "11:00")),
            ),
        )

        assertTrue(result is ImportCommitResult.Rejected)
        assertEquals(original, activeStore.rawActiveProfileId.first())
        assertEquals(before, database.timetableProfileDao().countProfiles())
        assertEquals(listOf(otherSemester), database.courseCalendarDao().getAll().map { it.semesterId })
        assertEquals(existingTimes, calendar.observePolicy(otherSemester).first().defaultSectionTimes)
        assertEquals(initialGlobalTimes, settingsRepository.settings.first().sectionTimes)
    }

    @Test
    fun importUndoSurvivesRepositoryRecreationAndRestoresNewTargetsAndSelection() = runBlocking {
        val profileId = insertProfile("A", 0)
        val oldSemester = insertSemester(profileId)
        val calendar = calendarRepository()
        val oldTimes = listOf(SectionTime("06:00", "07:00"))
        val importTimes = listOf(SectionTime("10:00", "11:00"))
        val initialGlobalTimes = settingsRepository.settings.first().sectionTimes
        calendar.savePolicy(oldSemester, CourseCalendarPolicy(defaultSectionTimes = oldTimes)).getOrThrow()
        activeStore.selectProfile(profileId)
        database.timetableProfileDao().updateActiveSemesterId(profileId, oldSemester)
        for (destination in listOf(ImportDestination.NewProfile, ImportDestination.NewSemester(profileId))) {
            val request = ImportCommitRequest(
                destination, NewSemesterSpec("导入学期", 1L, 20),
                listOf(course(oldSemester, 0, false).toDomain()), newProfileName = "导入课表",
                initialSectionTimes = importTimes,
            )
            val committed = importCommitRepository().commit(request) as ImportCommitResult.Success
            val targetSemesterId = requireNotNull(committed.activeContext.semester).id
            val batchId = requireNotNull(committed.batchId)
            assertEquals(importTimes, calendar.observePolicy(targetSemesterId).first().defaultSectionTimes)
            assertEquals(oldTimes, calendar.observePolicy(oldSemester).first().defaultSectionTimes)
            assertTrue(importCommitRepository().undo(batchId) is ImportChangeResult.Committed)
            assertEquals(null, database.semesterDao().getSemesterById(targetSemesterId))
            assertEquals(null, database.courseCalendarDao().get(targetSemesterId))
            assertEquals(initialGlobalTimes, settingsRepository.settings.first().sectionTimes)
            assertEquals(profileId, activeStore.activeProfileId.first())
            assertEquals(oldSemester, database.timetableProfileDao().getProfileById(profileId)?.activeSemesterId)
            assertEquals(ImportChangeResult.NoChanges, importCommitRepository().undo(batchId))
        }
    }

    @Test
    fun roomAliasesRemainInRoomButRepeatedImportAndOccurrenceReadUseOneCourse() = runBlocking {
        val profile = insertProfile("合成课表", 0)
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDate.of(2026, 9, 7)
        val semester = database.semesterDao().insertSemester(SemesterEntity(
            profileId = profile, name = "合成学期", startDate = start.atStartOfDay(zone).toInstant().toEpochMilli(),
            weekCount = 16,
        ))
        val original = course(semester, 0, false).copy(
            name = "合成课程", teacher = "甲", location = "本部 J1-402A 机房", dayOfWeek = 1,
            startWeek = 1, endWeek = 16, color = "#112233",
        )
        val alternate = original.copy(location = "J1-402A机房", color = "#445566")
        val ids = database.courseDao().insertCourses(listOf(original, alternate))
        val before = database.courseDao().getCoursesBySemesterOnce(semester)
        val import = importCommitRepository()
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("合成学期", 1L, 16),
            listOf(alternate.copy(color = "#778899").toDomain()),
        )
        for (mode in listOf(ImportApplyMode.MERGE, ImportApplyMode.MERGE, ImportApplyMode.REPLACE)) {
            val preview = import.previewChanges(request, mode).getOrThrow()
            assertTrue(preview.changes.isEmpty())
            assertEquals(ImportChangeResult.NoChanges, import.commitChanges(preview, preview.changes.map { it.id }.toSet()))
        }

        val day = start.plusWeeks(11)
        val occurrences = calendarRepository().readOccurrences(semester, day, day, zone, emptyList()).getOrThrow()
        assertEquals(ids.first(), occurrences.single().id.courseId)
        val protectedOccurrences = calendarRepository().readOccurrences(
            semester, day, day, zone, emptyList(), protectedCourseIds = setOf(ids.last()),
        ).getOrThrow()
        assertEquals(ids.toSet(), protectedOccurrences.map { it.id.courseId }.toSet())
        assertEquals(before, database.courseDao().getCoursesBySemesterOnce(semester))
    }

    @Test
    fun repeatedExactImportPreservesBothColoredRowsAndTheShortName() = runBlocking {
        val profile = insertProfile("合成课表", 0)
        val semester = insertSemester(profile)
        val original = course(semester, 0L, false).copy(
            name = "合成课程", teacher = "甲", location = "本部 J3-413", color = "#112233",
        )
        val ids = database.courseDao().insertCourses(listOf(original, original.copy(color = "#445566")))
        val namedId = ids.last()
        persistedSettings.setCourseShortName(namedId, "自定义简称")
        val before = database.courseDao().getCoursesBySemesterOnce(semester)
        val importer = importCommitRepository(persistedSettings)
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("合成学期", 1L, 20),
            listOf(original.copy(color = "").toDomain()),
        )

        for (mode in listOf(ImportApplyMode.MERGE, ImportApplyMode.MERGE, ImportApplyMode.REPLACE)) {
            val preview = importer.previewChanges(request, mode).getOrThrow()
            assertTrue(preview.changes.isEmpty())
            val selected = preview.changes.map { it.id }.toSet()
            assertEquals(ImportChangeResult.NoChanges, importer.commitChanges(preview, selected))
        }

        assertEquals(before, database.courseDao().getCoursesBySemesterOnce(semester))
        assertEquals(mapOf(namedId to "自定义简称"), persistedSettings.settings.first().courseShortNames)
    }

    @Test
    fun replaceKeepsAllStoredSpellingsWhenOneIsProtectedByAShortName() = runBlocking {
        val profile = insertProfile("合成课表", 0)
        val semester = insertSemester(profile)
        val original = course(semester, 0L, false).copy(
            name = "合成课程", teacher = "甲", location = "本部 J1-402A 机房", color = "#112233",
        )
        val other = original.copy(location = "J1-402A机房", color = "#445566")
        val ids = database.courseDao().insertCourses(listOf(original, other))
        persistedSettings.setCourseShortName(ids.first(), "自定义简称")
        val before = database.courseDao().getCoursesBySemesterOnce(semester)
        val import = importCommitRepository(persistedSettings)
        val matchingProtected = original.copy(color = "").toDomain()
        val added = matchingProtected.copy(name = "独立新课", startSection = 3)
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("合成学期", 1L, 20),
            listOf(matchingProtected, added),
        )
        val variant = matchingProtected.copy(location = "J1-402A 机房")
        val protectedMatch = import.previewChanges(request.copy(courses = listOf(variant)), ImportApplyMode.REPLACE).getOrThrow()
        assertEquals(variant, protectedMatch.changes.single().after)
        assertEquals(null, protectedMatch.changes.single().before)

        val reviewed = import.previewChanges(request, ImportApplyMode.REPLACE).getOrThrow()
        assertEquals(added, reviewed.changes.single().after)
        assertEquals(null, reviewed.changes.single().before)
        assertTrue(import.commitChanges(reviewed, reviewed.changes.map { it.id }.toSet()) is ImportChangeResult.Committed)

        val after = database.courseDao().getCoursesBySemesterOnce(semester)
        assertEquals(before, after.filter { it.id in ids })
        assertEquals(added, after.single { it.id !in ids }.copy(id = 0L).toDomain())
    }

    @Test
    fun importDiffRejectsStalePreviewAndUndoAfterLaterEdits() = runBlocking {
        val profileId = insertProfile("A", 0)
        val semesterId = insertSemester(profileId)
        val base = course(semesterId, 0L, false)
        val retainedId = database.courseDao().insertCourse(base.copy(note = "我的备注"))
        val imported = base.copy(teacher = "另一教师", location = "另一个教室").toDomain()
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profileId, semesterId), NewSemesterSpec("学期", 1L, 20),
            listOf(base.toDomain(), imported, imported),
            initialSectionTimes = listOf(SectionTime("10:00", "11:00")),
        )
        val repository = importCommitRepository()
        val calendar = calendarRepository()
        val existingTimes = listOf(SectionTime("07:30", "08:30"))
        calendar.savePolicy(semesterId, CourseCalendarPolicy(defaultSectionTimes = existingTimes)).getOrThrow()
        val stale = repository.previewChanges(request, ImportApplyMode.REPLACE).getOrThrow()
        assertEquals(1, stale.changes.size)
        val retained = requireNotNull(database.courseDao().getCourseById(retainedId))
        database.courseDao().updateCourse(retained.copy(note = "预览后编辑"))
        assertTrue(repository.commitChanges(stale, setOf(stale.changes.single().id)) is ImportChangeResult.Rejected)
        val fresh = repository.previewChanges(request, ImportApplyMode.REPLACE).getOrThrow()
        val completed = repository.commitChanges(fresh, setOf(fresh.changes.single().id)) as ImportChangeResult.Committed
        assertEquals(existingTimes, calendar.observePolicy(semesterId).first().defaultSectionTimes)
        assertEquals(2, database.courseDao().getCoursesBySemesterOnce(semesterId).size)
        assertEquals("预览后编辑", database.courseDao().getCourseById(retainedId)?.note)
        val added = database.courseDao().getCoursesBySemesterOnce(semesterId).first { it.id != retainedId }
        database.courseDao().updateCourse(added.copy(note = "提交后编辑"))
        assertTrue(importCommitRepository().undo(completed.batchId) is ImportChangeResult.Rejected)
        assertEquals("提交后编辑", database.courseDao().getCourseById(added.id)?.note)
    }

    @Test
    fun queuedImportRechecksAdmissionInsideRoomBeforeCreatingABatch() = runBlocking {
        val profile = insertProfile("待导入课表", 0)
        val semester = insertSemester(profile)
        val base = course(semester, 0L, false)
        database.courseDao().insertCourse(base)
        val before = database.courseDao().getCoursesBySemesterOnce(semester)
        val repository = importCommitRepository()
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("学期", 1L, 20),
            listOf(base.copy(name = "候选课程").toDomain()),
        )
        val preview = repository.previewChanges(request, ImportApplyMode.REPLACE).getOrThrow()
        val selection = preview.changes.map { it.id }.toSet()
        val isCurrent = AtomicBoolean(true)
        val checkCount = AtomicInteger()
        val pending = mutationGate.withMutation {
            async(start = CoroutineStart.UNDISPATCHED) {
                repository.commitChanges(preview, selection) {
                    checkCount.incrementAndGet()
                    isCurrent.get()
                }
            }.also {
                assertFalse(it.isCompleted)
                assertEquals(0, checkCount.get())
                isCurrent.set(false)
            }
        }

        assertTrue(withTimeout(5_000) { pending.await() } is ImportChangeResult.Rejected)
        assertEquals(1, checkCount.get())
        assertEquals(before, database.courseDao().getCoursesBySemesterOnce(semester))
        assertTrue(database.importBatchDao().getAll().isEmpty())
        assertTrue(repository.commitChanges(preview, selection) is ImportChangeResult.Committed)
        assertEquals(1, checkCount.get())
    }

    @Test
    fun ordinaryRoomAndColorEditsProtectCoursesFromExplicitReplacement() = runBlocking {
        val profile = insertProfile("A", 0)
        val semester = insertSemester(profile)
        val base = course(semester, 0L, false)
        val ids = database.courseDao().insertCourses(listOf(base.copy(name = "改教室"), base.copy(name = "改颜色")))
        val repository = courseRepository()
        val room = requireNotNull(repository.getCourseById(ids[0]))
        val color = requireNotNull(repository.getCourseById(ids[1]))
        assertEquals(CourseRepository.AtomicSaveResult.Success,
            repository.saveCoursesAtomically(listOf(room), room.id))
        assertFalse(requireNotNull(repository.getCourseById(room.id)).locallyEdited)
        assertEquals(CourseRepository.AtomicSaveResult.Success,
            repository.saveCoursesAtomically(listOf(room.copy(location = "新教室")), room.id))
        repository.updateCourse(color.copy(color = "#FF00FF"))
        assertTrue(ids.map { requireNotNull(repository.getCourseById(it)) }.all { it.locallyEdited && !it.isModified })

        val import = importCommitRepository()
        val replacement = ImportCommitRequest(
            ImportDestination.OverwriteSemester(profile, semester), NewSemesterSpec("学期", 1L, 20),
            listOf(base.copy(name = "导入课程", locallyEdited = true).toDomain()),
        )
        val preview = import.previewChanges(replacement, ImportApplyMode.REPLACE).getOrThrow()
        assertEquals(null, preview.changes.single().before)
        assertTrue(import.commitChanges(preview, setOf(preview.changes.single().id)) is ImportChangeResult.Committed)
        val rows = database.courseDao().getCoursesBySemesterOnce(semester)
        assertEquals(3, rows.size)
        assertFalse(rows.single { it.id !in ids }.locallyEdited)
    }

    @Test
    fun courseEditShortNameRetryUsesActualSplitIdsAndKeepsOtherNames() = runBlocking {
        val profile = insertProfile("简称课表", 0)
        val semester = insertSemester(profile)
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val profileUuid = requireNotNull(coordinator.getActiveContext()).profile.uuid
        val repository = courseRepository()
        val originalId = repository.insertCourse(course(semester, 0L, false).toDomain())
        val otherId = repository.insertCourse(course(semester, 0L, false).toDomain().copy(name = "其他课程"))
        persistedSettings.setCourseShortName(originalId, "旧简称")
        persistedSettings.setCourseShortName(otherId, "保留")
        val original = requireNotNull(repository.getCourseById(originalId))
        val result = repository.saveCourseEditIfScopeActive(
            profile, profileUuid, original,
            listOf(original.copy(endWeek = 7), original.copy(id = 0L, startWeek = 9)),
            approvedConflicts = setOf(requireNotNull(repository.getCourseById(otherId))),
        ) as CourseRepository.ScopedEditResult.Saved
        val output = result.receipt.persisted
        assertEquals(2, output.map { it.id }.distinct().size)
        assertTrue(output.all { it.id > 0 && it.id != originalId })
        assertEquals(null, repository.getCourseById(originalId))
        assertEquals(output, output.map { repository.getCourseById(it.id) })

        val unavailablePreferences = AlwaysFailingWriteDataStore()
        val failingRepository = courseRepository(
            SettingsRepositoryImpl(ApplicationProvider.getApplicationContext<Context>(), unavailablePreferences, mutationGate),
        )
        val failed = runCatching { failingRepository.saveCourseEditShortName(result.receipt, "新简称") }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(1, unavailablePreferences.writeCount)
        assertEquals(mapOf(originalId to "旧简称", otherId to "保留"), persistedSettings.settings.first().courseShortNames)
        val committedCourses = database.courseDao().getCoursesBySemesterOnce(semester)
        val inactiveProfile = insertProfile("另一张课表", 1)
        activeStore.selectProfile(inactiveProfile)
        assertTrue(runCatching { repository.saveCourseEditShortName(result.receipt, "过期简称") }.isFailure)
        assertEquals(mapOf(originalId to "旧简称", otherId to "保留"), persistedSettings.settings.first().courseShortNames)
        activeStore.selectProfile(profile)

        repository.saveCourseEditShortName(result.receipt, " 新简称 ")
        assertEquals(output.associate { it.id to "新简称" } + (otherId to "保留"), persistedSettings.settings.first().courseShortNames)
        assertEquals(committedCourses, database.courseDao().getCoursesBySemesterOnce(semester))
        repository.saveCourseEditShortName(result.receipt, " ")
        assertEquals(mapOf(otherId to "保留"), persistedSettings.settings.first().courseShortNames)
    }

    @Test
    fun changedCourseRejectsStaleEditAndShortNameReceipt() = runBlocking {
        val profile = insertProfile("原课表", 0)
        val semester = insertSemester(profile)
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val profileUuid = requireNotNull(coordinator.getActiveContext()).profile.uuid
        val repository = courseRepository()
        val id = repository.insertCourse(course(semester, 0L, false).toDomain())
        val original = requireNotNull(repository.getCourseById(id))
        val result = repository.saveCourseEditIfScopeActive(
            profile, profileUuid, original, listOf(original.copy(name = "已改名")),
            approvedConflicts = emptySet(),
        ) as CourseRepository.ScopedEditResult.Saved
        assertEquals(id, result.receipt.persisted.single().id)
        assertTrue(repository.saveCourseEditIfScopeActive(profile, profileUuid, original, listOf(original), emptySet())
            is CourseRepository.ScopedEditResult.Rejected)
        repository.updateCourse(result.receipt.persisted.single().copy(location = "后续调整"))
        assertTrue(runCatching { repository.saveCourseEditShortName(result.receipt, "过期简称") }.isFailure)
        assertEquals(null, persistedSettings.getCourseShortName(id))
        assertEquals("后续调整", repository.getCourseById(id)?.location)
    }

    @Test
    fun queuedNonDuplicateOverlapRequiresFreshConfirmationBeforeCourseEditCommits() = runBlocking {
        val profile = insertProfile("编辑冲突", 0)
        val semester = insertSemester(profile)
        val active = activateTestSemester(profile, semester)
        val repository = courseRepository()
        val id = repository.insertCourse(course(semester, 0L, false).toDomain())
        val original = requireNotNull(repository.getCourseById(id))
        val plan = original.copy(dayOfWeek = 2, startSection = 2, weekType = Course.WEEK_TYPE_ODD)
        val overlap = course(semester, 0L, false).copy(dayOfWeek = 2, startSection = 3, duration = 1)
        val approvedId = database.courseDao().insertCourse(overlap.copy(name = "已确认重叠"))
        val approved = requireNotNull(repository.getCourseById(approvedId))

        val saving = mutationGate.withMutation {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                repository.saveCourseEditIfScopeActive(profile, active.profile.uuid, original, listOf(plan), setOf(approved))
            }
            database.withTransaction {
                database.courseDao().insertCourse(overlap.copy(name = "新增重叠"))
                database.courseDao().insertCourse(overlap.copy(name = "仅双周", weekType = Course.WEEK_TYPE_EVEN))
            }
            waiting
        }

        val conflicts = (saving.await() as CourseRepository.ScopedEditResult.ConflictsChanged).conflicts
        assertEquals(setOf("已确认重叠", "新增重叠"), conflicts.mapTo(hashSetOf(), Course::name))
        assertEquals(original, repository.getCourseById(id))
        val retried = repository.saveCourseEditIfScopeActive(profile, active.profile.uuid, original, listOf(plan), conflicts.toSet())
        assertTrue(retried is CourseRepository.ScopedEditResult.Saved)
        assertEquals(plan.dayOfWeek, repository.getCourseById(id)?.dayOfWeek)
    }

    @Test
    fun newOverlapWithARetainedWeekRejectsTheWholeRescheduleSplit() = runBlocking {
        val profile = insertProfile("调课冲突", 0)
        val semester = insertSemester(profile)
        val active = activateTestSemester(profile, semester)
        val repository = courseRepository()
        val id = repository.insertCourse(course(semester, 0L, false).toDomain())
        val original = requireNotNull(repository.getCourseById(id))
        val retained = original.copy(id = 0L, startWeek = 5, originId = id)
        val moved = original.copy(id = 0L, dayOfWeek = 2, endWeek = 4, originId = id, isModified = true)
        val candidates = listOf(retained, moved)

        val saving = mutationGate.withMutation {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                repository.saveCourseEditIfScopeActive(profile, active.profile.uuid, original, candidates, emptySet())
            }
            database.withTransaction {
                val competing = course(semester, 0L, false).copy(name = "保留周次的重叠", startWeek = 7, endWeek = 7)
                database.courseDao().insertCourse(competing)
            }
            waiting
        }

        val conflicts = (saving.await() as CourseRepository.ScopedEditResult.ConflictsChanged).conflicts
        assertEquals("保留周次的重叠", conflicts.single().name)
        assertEquals(original, repository.getCourseById(id))
        assertEquals(setOf(id, conflicts.single().id), database.courseDao().getCoursesBySemesterOnce(semester).map { it.id }.toSet())
        // 旧调用方仍由自己的确认流程决定是否保存重叠。
        assertEquals(CourseRepository.AtomicSaveResult.Success, repository.saveCoursesIfScopeActive(profile, semester, candidates, id))
        assertEquals(null, repository.getCourseById(id))
    }

    @Test
    fun scopedCourseDeleteRestoresSnapshotIntoLatestPolicyAndRejectsConflicts() = runBlocking {
        val profile = insertProfile("A", 0)
        val semester = insertSemester(profile)
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val repository = courseRepository()
        val calendar = calendarRepository()
        val date = LocalDate.parse("2026-09-07")
        val target = repository.insertCourse(course(semester, 0L, false).toDomain().copy(note = "当前备注"))
        val other = repository.insertCourse(course(semester, 0L, false).toDomain().copy(name = "其他课程"))
        val stopped = CourseOccurrenceOverride("stop", target, date, cancelled = true)
        val retained = CourseOccurrenceOverride("other", other, date, location = "保留教室")
        calendar.savePolicy(semester, CourseCalendarPolicy(occurrenceOverrides = listOf(stopped, retained))).getOrThrow()

        val profileUuid = requireNotNull(coordinator.getActiveContext()).profile.uuid
        assertTrue(repository.deleteCoursesIfScopeActive(profile, semester + 1, profileUuid, setOf(target)).isFailure)
        assertTrue(repository.deleteCoursesIfScopeActive(profile, semester, profileUuid, setOf(target, Long.MAX_VALUE)).isFailure)
        val deleted = repository.deleteCoursesIfScopeActive(profile, semester, profileUuid, setOf(target)).getOrThrow()
        assertEquals("当前备注", deleted.courses.single().note)
        assertEquals(coordinator.getActiveContext()?.profile?.uuid, deleted.profileUuid)
        assertEquals(listOf(stopped), deleted.occurrenceOverrides)
        assertEquals(listOf(retained), calendar.observePolicy(semester).first().occurrenceOverrides)
        assertEquals(null, repository.getCourseById(target))

        val defaults = listOf(SectionTime("09:00", "10:00"))
        calendar.updatePolicy(semester) {
            it.copy(defaultSectionTimes = defaults, occurrenceOverrides = listOf(retained.copy(id = stopped.id)))
        }.getOrThrow()
        val conflict = repository.restoreCoursesIfScopeActive(profile, semester, deleted)
        assertTrue(conflict is CourseRepository.AtomicSaveResult.Rejected)
        assertEquals(null, repository.getCourseById(target))
        assertEquals(listOf(retained.copy(id = stopped.id)), calendar.observePolicy(semester).first().occurrenceOverrides)

        calendar.updatePolicy(semester) { it.copy(occurrenceOverrides = listOf(retained)) }.getOrThrow()
        assertEquals(CourseRepository.AtomicSaveResult.Success, repository.restoreCoursesIfScopeActive(profile, semester, deleted))
        assertEquals(deleted.courses.single(), repository.getCourseById(target))
        assertEquals(CourseCalendarPolicy(defaultSectionTimes = defaults, occurrenceOverrides = listOf(retained, stopped)),
            calendar.observePolicy(semester).first())
        assertTrue(repository.restoreCoursesIfScopeActive(profile, semester, deleted) is CourseRepository.AtomicSaveResult.Rejected)
    }

    @Test
    fun coursesOnlyRestoresAliasesWithReusedCourseIdsAndCompensatesWithoutChangingPreferences() = runBlocking {
        val oldProfile = insertProfile("本地课表", 0)
        val oldSemester = insertSemester(oldProfile)
        val oldContext = activateTestSemester(oldProfile, oldSemester)
        val oldCourse = course(oldSemester, 0L, false).copy(id = 501L, name = "原课程")
        database.courseDao().insertCourse(oldCourse)
        val localTimes = listOf(SectionTime("07:45", "08:30"))
        persistedSettings.setAllSettings(persistedSettings.settings.first().copy(
            sectionTimes = localTimes,
            webDavAutoSyncWifiOnly = true,
            courseShortNames = mapOf(oldCourse.id to "原简称"),
        ))
        val before = persistedSettings.settings.first()

        val restoredProfileId = oldProfile + 20L
        val restoredSemesterId = oldSemester + 20L
        val replacementProfile = oldContext.profile.copy(
            id = restoredProfileId,
            uuid = UUID.randomUUID().toString(),
            activeSemesterId = restoredSemesterId,
        )
        val replacementSemester = requireNotNull(oldContext.semester).copy(
            id = restoredSemesterId,
            profileId = restoredProfileId,
        )
        val replacementCourse = course(restoredSemesterId, 0L, false).copy(id = oldCourse.id, name = "恢复的课程").toDomain()
        val backupTimes = listOf(SectionTime("10:00", "11:00"))
        val calendar = CourseCalendarPolicy(defaultSectionTimes = backupTimes)
        val payload = BackupRestorePayload(
            version = 5, timestamp = 1L,
            settings = before.copy(
                sectionTimes = backupTimes,
                webDavAutoSyncWifiOnly = false,
                courseShortNames = mapOf(replacementCourse.id to "恢复的简称", 999L to "悬空简称"),
            ),
            semesters = listOf(replacementSemester), courses = listOf(replacementCourse), selectedSemesterId = null,
            profiles = listOf(replacementProfile), sourceBindings = emptyList(), activeProfileId = restoredProfileId,
            calendarPolicies = listOf(SemesterCalendarPolicy(restoredSemesterId, calendar)),
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val marker = BackupRecoveryRequiredStore(AndroidBackupRecoveryRequiredMarker(File(context.cacheDir, "backup-${UUID.randomUUID()}")))
        val runtime = DatabaseStartupRuntime(context, persistedSettings, activeStore, marker, mutationGate)
        val restore = BackupRestoreCoordinator(database, persistedSettings, activeStore, coordinator, runtime, marker,
            mutationGate, startupSnapshotRuntime, importCommitRepository(), backupCredentialVault())

        val expected = before.copy(courseShortNames = mapOf(replacementCourse.id to "恢复的简称"))
        val stagedFailure = IOException("合成的偏好提交回执失败")
        failingDataStore.failNextWrite = stagedFailure
        failingDataStore.onNextCommittedFailure = {
            assertEquals(expected, persistedSettings.settings.first())
            assertEquals(restoredProfileId, activeStore.activeProfileId.first())
            assertEquals(restoredSemesterId, persistedSettings.selectedSemesterId.first())
        }
        val failed = restore.restore(BackupPayloadValidator.validate(payload), BackupRestoreMode.CoursesOnly).exceptionOrNull()
        assertTrue(failed is BackupRestoreRolledBackException && failed.cause === stagedFailure)
        assertFalse(marker.isRequired())
        assertEquals(before, persistedSettings.settings.first())
        assertEquals(oldProfile, activeStore.activeProfileId.first())
        assertEquals(oldSemester, persistedSettings.selectedSemesterId.first())
        assertEquals(oldCourse, database.courseDao().getCourseById(oldCourse.id))

        BackupRestoreGate.validateThenCommit(payload) {
            restore.restore(it, BackupRestoreMode.CoursesOnly).getOrThrow()
        }.getOrThrow()

        assertFalse(marker.isRequired())
        assertEquals(expected, persistedSettings.settings.first())
        assertEquals(restoredSemesterId, persistedSettings.selectedSemesterId.first())
        assertEquals(restoredProfileId, activeStore.activeProfileId.first())
        assertEquals(replacementProfile, coordinator.getActiveContext()?.profile)
        assertEquals(replacementSemester.id, coordinator.getActiveContext()?.semester?.id)
        assertEquals(listOf(replacementCourse), database.courseDao().getCoursesBySemesterOnce(restoredSemesterId).map { it.toDomain() })
        assertEquals(calendar, calendarRepository().observePolicy(restoredSemesterId).first())
        assertEquals(null, database.timetableProfileDao().getProfileById(oldProfile))
    }

    @Test
    fun backupReplacingProfileUuidRejectsStaleDeletionBeforeChangingSelectionDataOrCredentials() = runBlocking {
        val profileId = insertProfile("活动课表", 0)
        val fallbackId = insertProfile("备用课表", 1)
        val semesterId = insertSemester(profileId)
        val active = activateTestSemester(profileId, semesterId)
        val fallback = requireNotNull(database.timetableProfileDao().getProfileById(fallbackId)).toDomain()
        val clearedCredentials = mutableListOf<Long>()
        val credentials = object : CredentialsRepository by FakeCredentialsRepository() {
            override suspend fun clearCredentials(profileId: Long) {
                clearedCredentials.add(profileId)
            }
        }
        val deletionCoordinator = createCoordinator(activeStore, failingDataStore, mutationGate, credentials)
        val profiles = TimetableProfileRepositoryImpl(deletionCoordinator)
        val preview = requireNotNull(profiles.previewDeletion(profileId))
        assertTrue(preview.canDelete)
        assertEquals(active.profile.uuid, preview.profileUuid)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val marker = BackupRecoveryRequiredStore(AndroidBackupRecoveryRequiredMarker(File(context.cacheDir, "backup-${UUID.randomUUID()}")))
        val runtime = DatabaseStartupRuntime(context, persistedSettings, activeStore, marker, mutationGate)
        val restore = BackupRestoreCoordinator(database, persistedSettings, activeStore, coordinator, runtime, marker,
            mutationGate, startupSnapshotRuntime, importCommitRepository(), backupCredentialVault())
        val replacement = active.profile.copy(uuid = UUID.randomUUID().toString())
        val restoredCourse = course(semesterId, 0L, false).copy(id = 501L, name = "从备份恢复的课程")
        val payload = BackupRestorePayload(
            version = 5, timestamp = 1L, settings = persistedSettings.settings.first(),
            semesters = listOf(requireNotNull(active.semester)), courses = listOf(restoredCourse.toDomain()),
            selectedSemesterId = null, profiles = listOf(replacement, fallback), sourceBindings = emptyList(),
            activeProfileId = profileId, calendarPolicies = emptyList(),
        )
        BackupRestoreGate.validateThenCommit(payload) { restore.restore(it).getOrThrow() }.getOrThrow()

        assertTrue(profiles.delete(preview) is ProfileMutationResult.Rejected)
        assertEquals(profileId, activeStore.rawActiveProfileId.first())
        assertEquals(replacement, database.timetableProfileDao().getProfileById(profileId)?.toDomain())
        assertEquals(fallback, database.timetableProfileDao().getProfileById(fallbackId)?.toDomain())
        assertEquals(listOf(restoredCourse.toDomain()), database.courseDao().getCoursesBySemesterOnce(semesterId).map { it.toDomain() })
        assertTrue(clearedCredentials.isEmpty())
    }

    @Test
    fun courseCountChangesRejectProfileDeletionWithoutChangingSelectionOrData() = runBlocking {
        val profileId = insertProfile("拟删除课表", 0)
        val fallbackId = insertProfile("备用课表", 1)
        val semesterId = insertSemester(profileId)
        val active = activateTestSemester(profileId, semesterId)
        val courses = courseRepository()
        val first = courses.insertCourse(course(semesterId, 0L, false).toDomain())
        val profiles = TimetableProfileRepositoryImpl(coordinator)
        val beforeAdd = requireNotNull(profiles.previewDeletion(profileId))
        assertEquals(1, beforeAdd.courseCount)
        assertEquals(active.profile.uuid, beforeAdd.profileUuid)

        val second = courses.insertCourse(course(semesterId, 0L, false).toDomain().copy(name = "预览后新增加的课"))
        val beforeRemove = requireNotNull(profiles.previewDeletion(profileId))
        assertEquals(beforeAdd.copy(courseCount = 2, semesterRevisions = beforeRemove.semesterRevisions), beforeRemove)
        assertTrue(beforeAdd.semesterRevisions != beforeRemove.semesterRevisions)
        assertTrue(profiles.delete(beforeAdd) is ProfileMutationResult.Rejected)
        assertEquals(setOf(first, second), database.courseDao().getCoursesBySemesterOnce(semesterId).map { it.id }.toSet())
        assertEquals(profileId, activeStore.rawActiveProfileId.first())

        courses.deleteCourseById(second)
        assertTrue(profiles.delete(beforeRemove) is ProfileMutationResult.Rejected)
        assertEquals(listOf(first), database.courseDao().getCoursesBySemesterOnce(semesterId).map { it.id })
        assertEquals(profileId, activeStore.rawActiveProfileId.first())
        assertEquals(active.profile, database.timetableProfileDao().getProfileById(profileId)?.toDomain())
        assertEquals(listOf(semesterId), database.semesterDao().getSemestersByProfileOnce(profileId).map { it.id })
        assertTrue(database.timetableProfileDao().getProfileById(fallbackId) != null)
        val refreshed = requireNotNull(profiles.previewDeletion(profileId))
        assertEquals(beforeAdd.copy(semesterRevisions = refreshed.semesterRevisions), refreshed)
        assertTrue(beforeRemove.semesterRevisions != refreshed.semesterRevisions)
    }

    @Test
    fun equalCountEduSyncReplacementRejectsOldProfileDeletionAndPreservesTheCommittedTarget() = runBlocking {
        val profileId = insertProfile("教务测试课表", 0)
        val fallbackId = insertProfile("备用课表", 1)
        val activeSemesterId = insertSemester(profileId)
        val syncedSemesterId = insertSemester(profileId)
        val active = activateTestSemester(profileId, activeSemesterId)
        val activeScope = ScheduleScope(active.profile.uuid, activeSemesterId)
        val syncedScope = ScheduleScope(active.profile.uuid, syncedSemesterId)
        val binding = SyncSourceBindingEntity(
            UUID.randomUUID().toString(), profileId, syncedSemesterId, SyncProviderType.ZF.name, 1, 1,
        )
        database.syncSourceBindingDao().insert(binding)
        val target = EduSyncTarget(syncedScope, binding.sourceBindingId)
        val vault = CredentialsRepositoryImpl(ApplicationProvider.getApplicationContext(), database.timetableProfileDao(),
            database.semesterDao(), SemesterSelectionStore(failingDataStore))
        val sync = EduSyncRepositoryImpl(database, mutationGate, vault, startupSnapshotRuntime, activeStore)
        sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
        val oldRow = EduSyncRemoteCourse(EduSyncRemoteKey("first-course", "first-slot"),
            course(0, 0, false).copy(name = "替换前的合成课程").toDomain())
        val originalRun = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(originalRun.id, EduSyncState.FETCHING).getOrThrow()
        val initial = sync.acceptSnapshot(originalRun.id, verifiedEduSnapshot(target, listOf(oldRow))).getOrThrow()
        assertEquals(1, initial.appliedCount)
        assertEquals(EduSyncState.SUCCESS, sync.acknowledgeEffects(originalRun.id).getOrThrow().state)
        val oldCourse = database.courseDao().getCoursesBySemesterOnce(syncedSemesterId).single()

        val profiles = TimetableProfileRepositoryImpl(coordinator)
        val confirmed = requireNotNull(profiles.previewDeletion(profileId))
        assertTrue(confirmed.canDelete)
        assertEquals(1, confirmed.courseCount)
        assertEquals(setOf(activeScope, syncedScope), confirmed.semesterRevisions.keys)

        val newRow = EduSyncRemoteCourse(
            EduSyncRemoteKey("second-course", "second-slot"), oldRow.course.copy(name = "替换后的合成课程"),
        )
        val replacementRun = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        sync.reportStage(replacementRun.id, EduSyncState.FETCHING).getOrThrow()
        val staged = sync.acceptSnapshot(replacementRun.id, verifiedEduSnapshot(target, listOf(newRow))).getOrThrow()
        assertEquals(EduSyncState.CONFLICT_PENDING, staged.state)
        val removal = sync.readReview(replacementRun.id).getOrThrow().changes.single { it.after == null }
        val applied = sync.applyReview(replacementRun.id, mapOf(removal.id to EduSyncReviewDecision.ADOPT_REMOTE)).getOrThrow()
        assertEquals(2, applied.appliedCount)
        val newCourse = database.courseDao().getCoursesBySemesterOnce(syncedSemesterId).single()
        assertEquals(newRow.course.name, newCourse.name)
        assertTrue(oldCourse.id != newCourse.id)

        val refreshed = requireNotNull(profiles.previewDeletion(profileId))
        assertEquals(confirmed.copy(semesterRevisions = refreshed.semesterRevisions), refreshed)
        assertEquals(confirmed.semesterRevisions.getValue(activeScope), refreshed.semesterRevisions.getValue(activeScope))
        val beforeRevision = confirmed.semesterRevisions.getValue(syncedScope)
        val afterRevision = refreshed.semesterRevisions.getValue(syncedScope)
        assertEquals(beforeRevision.generation, afterRevision.generation)
        assertTrue(afterRevision.revision > beforeRevision.revision)

        assertEquals(ProfileMutationResult.Rejected("删除影响已变化，请重新打开删除预览"), profiles.delete(confirmed))
        assertEquals(refreshed, profiles.previewDeletion(profileId))
        assertEquals(active, profiles.getActiveContext())
        assertEquals(profileId, activeStore.rawActiveProfileId.first())
        assertEquals(listOf(newCourse), database.courseDao().getCoursesBySemesterOnce(syncedSemesterId))
        assertEquals(binding, database.syncSourceBindingDao().getBySemesterOnce(syncedSemesterId))
        assertTrue(database.timetableProfileDao().getProfileById(fallbackId) != null)
    }

    @Test
    fun backupWithSameNumericScopeCannotReuseDeleteSnapshotAndDropsDanglingRules() = runBlocking {
        val profile = insertProfile("A", 0)
        val semester = insertSemester(profile)
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val repository = courseRepository()
        val calendar = calendarRepository()
        val original = repository.insertCourse(course(semester, 0L, false).toDomain())
        val pendingDelete = repository.insertCourse(course(semester, 0L, false).toDomain().copy(name = "旧课表待删除"))
        val date = LocalDate.parse("2026-09-07")
        val originalRule = CourseOccurrenceOverride("original", original, date)
        calendar.savePolicy(semester, CourseCalendarPolicy(occurrenceOverrides = listOf(originalRule))).getOrThrow()
        val profileUuid = requireNotNull(coordinator.getActiveContext()).profile.uuid
        val snapshot = repository.deleteCoursesIfScopeActive(profile, semester, profileUuid, setOf(original)).getOrThrow()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val marker = BackupRecoveryRequiredStore(AndroidBackupRecoveryRequiredMarker(File(context.cacheDir, "backup-${UUID.randomUUID()}")))
        val runtime = DatabaseStartupRuntime(context, persistedSettings, activeStore, marker, mutationGate)
        val restore = BackupRestoreCoordinator(database, persistedSettings, activeStore, coordinator, runtime, marker,
            mutationGate, startupSnapshotRuntime, importCommitRepository(), backupCredentialVault())
        val current = requireNotNull(coordinator.getActiveContext())
        val newProfile = current.profile.copy(uuid = UUID.randomUUID().toString())
        val newCourse = course(semester, 0L, false).copy(id = pendingDelete, name = "恢复的课程", endWeek = 21).toDomain()
        val kept = originalRule.copy(id = "kept", courseId = newCourse.id)
        val payload = BackupRestorePayload(
            version = 5, timestamp = 1L, settings = persistedSettings.settings.first(),
            semesters = listOf(requireNotNull(current.semester)), courses = listOf(newCourse), selectedSemesterId = null,
            profiles = listOf(newProfile), sourceBindings = emptyList(), activeProfileId = profile,
            calendarPolicies = listOf(SemesterCalendarPolicy(semester, CourseCalendarPolicy(occurrenceOverrides = listOf(originalRule, kept)))),
        )
        val restored = BackupRestoreGate.validateThenCommit(payload) { restore.restore(it).getOrThrow() }.getOrThrow()
        assertEquals(1, restored.droppedOccurrenceOverrideCount)
        val staleDelete = repository.deleteCoursesIfScopeActive(profile, semester, profileUuid, setOf(pendingDelete))
        assertTrue(staleDelete.exceptionOrNull()?.message?.contains("原课表已被替换") == true)
        assertTrue(repository.restoreCoursesIfScopeActive(profile, semester, snapshot) is CourseRepository.AtomicSaveResult.Rejected)
        assertEquals(listOf(newCourse), repository.getCoursesBySemester(semester).first())
        assertTrue(calendar.updatePolicyIfScopeActive(profile, semester, snapshot.profileUuid) { CourseCalendarPolicy() }.isFailure)
        assertEquals(listOf(kept), calendar.observePolicy(semester).first().occurrenceOverrides)
        val times = listOf(SectionTime("11:00", "12:00"))
        calendar.updatePolicyIfScopeActive(profile, semester, newProfile.uuid) { it.copy(defaultSectionTimes = times) }.getOrThrow()
        assertEquals(CourseCalendarPolicy(defaultSectionTimes = times, occurrenceOverrides = listOf(kept)),
            calendar.observePolicy(semester).first())
    }

    private fun backupCredentialVault() = CredentialsRepositoryImpl(
        ApplicationProvider.getApplicationContext(),
        database.timetableProfileDao(),
        database.semesterDao(),
        SemesterSelectionStore(failingDataStore),
    )

    @Test
    fun legacyCredentialIsReadWithoutMigrationThenRemovedWithItsOriginalProfile() = runBlocking {
        val profile = insertProfile("旧凭据所属课表", 0)
        val fallbackId = insertProfile("保留课表", 1)
        val semester = insertSemester(profile)
        val active = activateTestSemester(profile, semester)
        SemesterSelectionStore(failingDataStore).selectSemester(semester)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val legacyFile = File(context.filesDir, "dc_sync_credentials.json")
        assertFalse(legacyFile.exists())
        val vault = backupCredentialVault()
        val localCoordinator = createCoordinator(activeStore, failingDataStore, mutationGate, credentialsRepository = vault)

        try {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedFile.Builder(context, legacyFile, key, EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB)
                .build().openFileOutput().use {
                    it.write("""{"provider":"ZF","type":"PASSWORD","username":"synthetic-legacy","secret":"fixture"}""".toByteArray())
                }
            assertEquals("synthetic-legacy", vault.getCredentials(profile)?.username)
            assertTrue(legacyFile.exists())
            assertNull(vault.observeCredentialBindingRevision(active.profile.uuid).first())

            val preview = requireNotNull(localCoordinator.previewDeletion(profile))
            assertEquals(1, preview.credentialCount)
            assertFalse(legacyFile.exists())
            assertEquals(SyncProviderType.ZF, vault.observeCredentialBindingRevision(active.profile.uuid).first()?.first)
            assertTrue(localCoordinator.delete(preview) is ProfileMutationResult.Success)
            assertEquals(fallbackId, activeStore.activeProfileId.first())
            assertNull(vault.getCredentials(fallbackId))
            assertNull(vault.observeCredentialBindingRevision(active.profile.uuid).first())
        } finally {
            legacyFile.delete()
            vault.clearCredentials(profile)
        }
    }

    @Test
    fun backupCompensationRestoresEduBaselineAndCurrentReviewWithoutRevivingExpiredLeases() = runBlocking {
        val profile = insertProfile("教务恢复课表", 0)
        val activeSemester = insertSemester(profile)
        val staleSemester = insertSemester(profile)
        val active = activateTestSemester(profile, activeSemester)
        val vault = backupCredentialVault()
        val dao = database.eduSyncDao()
        val sync = EduSyncRepositoryImpl(database, mutationGate, vault, startupSnapshotRuntime, activeStore)
        val credential = SyncCredentials(SyncProviderType.ZF, SyncCredentialType.PASSWORD, "synthetic-restore", "fixture")
        val strong = EduSyncRemoteCourse(EduSyncRemoteKey("course", "schedule"), course(0, 0, false).toDomain())
        val weak = EduSyncRemoteCourse(null, strong.course.copy(name = "合成待审阅课"))

        suspend fun stageReview(semester: Long): Pair<EduSyncRun, EduSyncRun> {
            val binding = SyncSourceBindingEntity(UUID.randomUUID().toString(), profile, semester, SyncProviderType.ZF.name, 1, 1)
            database.syncSourceBindingDao().insert(binding)
            val target = EduSyncTarget(ScheduleScope(active.profile.uuid, semester), binding.sourceBindingId)
            sync.pinRemoteTerm(target, "synthetic-term").getOrThrow()
            val initial = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(initial.id, EduSyncState.FETCHING).getOrThrow()
            sync.acceptSnapshot(initial.id, verifiedEduSnapshot(target, listOf(strong))).getOrThrow()
            val completed = sync.acknowledgeEffects(initial.id).getOrThrow()
            val pending = sync.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
            sync.reportStage(pending.id, EduSyncState.FETCHING).getOrThrow()
            return completed to sync.acceptSnapshot(pending.id, verifiedEduSnapshot(target, listOf(strong, weak))).getOrThrow()
        }

        try {
            vault.saveCredentials(profile, credential)
            val (completed, pending) = stageReview(activeSemester)
            val (expiredCompleted, stale) = stageReview(staleSemester)
            assertEquals(EduSyncState.CONFLICT_PENDING, pending.state)
            assertEquals(EduSyncState.CONFLICT_PENDING, stale.state)
            val target = pending.lease.target
            val oldSource = requireNotNull(dao.source(target.sourceBindingId))
            val originalBinding = requireNotNull(vault.observeCredentialBindingRevision(active.profile.uuid).first())
            val oldReview = sync.readReview(pending.id).getOrThrow()
            val staleCourse = database.courseDao().getCoursesBySemesterOnce(staleSemester).single()
            database.courseDao().updateCourse(staleCourse.copy(location = "原审阅后已手改"))
            val revokedId = UUID.randomUUID().toString()
            dao.insertRun(requireNotNull(dao.run(pending.id)).copy(id = revokedId, credentialGeneration = "expired-authorization"))
            val validNotifyingId = UUID.randomUUID().toString()
            val staleNotifyingId = UUID.randomUUID().toString()
            dao.insertRun(requireNotNull(dao.run(completed.id)).copy(id = validNotifyingId, state = EduSyncState.NOTIFYING.name))
            dao.insertRun(requireNotNull(dao.run(expiredCompleted.id)).copy(id = staleNotifyingId, state = EduSyncState.NOTIFYING.name))

            val preferences = persistedSettings.settings.first()
            val replacementUuid = UUID.randomUUID().toString()
            val replacement = BackupPayloadValidator.validate(BackupRestorePayload(
                version = 5, timestamp = 1L, settings = preferences.copy(sectionTimes = listOf(SectionTime("10:00", "11:00"))),
                semesters = database.semesterDao().getAllSemestersOnce().map { it.toDomain() },
                courses = database.courseDao().getAllCoursesOnce().map { it.toDomain() },
                selectedSemesterId = null, profiles = listOf(active.profile.copy(uuid = replacementUuid)),
                sourceBindings = database.syncSourceBindingDao().getAllOnce().map { it.toDomain() },
                activeProfileId = profile, calendarPolicies = emptyList(),
            ))
            val context = ApplicationProvider.getApplicationContext<Context>()
            val marker = BackupRecoveryRequiredStore(AndroidBackupRecoveryRequiredMarker(File(context.cacheDir, "backup-${UUID.randomUUID()}")))
            val runtime = DatabaseStartupRuntime(context, persistedSettings, activeStore, marker, mutationGate)
            val restore = BackupRestoreCoordinator(database, persistedSettings, activeStore, coordinator, runtime, marker,
                mutationGate, startupSnapshotRuntime, importCommitRepository(), vault)
            val preferenceFailure = IOException("写入偏好后未收到回执")
            val operational = OperationalCredentialsRepository(vault, database, mutationGate)
            failingDataStore.failNextWrite = preferenceFailure
            failingDataStore.onNextCommittedFailure = {
                assertEquals(replacementUuid, database.timetableProfileDao().getProfileById(profile)?.uuid)
                assertNull(dao.source(target.sourceBindingId))
                assertNull(dao.run(pending.id)?.reviewJson)
                assertNull(dao.run(pending.id)?.remoteTermKey)
                assertNull(sync.readRun(completed.id)?.committedRevision)
                withTimeout(4_000) {
                    assertNull(vault.getCredentials(profile))
                    assertNull(operational.observeBoundProvider(profile).first())
                    assertNull(operational.observeCredentialBindingRevision(replacementUuid).first())
                    assertEquals(originalBinding, operational.observeCredentialBindingRevision(active.profile.uuid).first())
                }
            }

            val failure = restore.restore(replacement).exceptionOrNull()
            assertTrue(failure is BackupRestoreRolledBackException && failure.cause === preferenceFailure)
            assertFalse(marker.isRequired())
            assertEquals(preferences, persistedSettings.settings.first())
            assertEquals(credential, vault.getCredentials(profile))
            assertEquals(target, sync.observeActiveTarget(target.scope, SyncProviderType.ZF).first())
            val rebased = requireNotNull(sync.readRun(pending.id))
            assertEquals(EduSyncState.CONFLICT_PENDING, rebased.state)
            assertTrue(pending.lease.revision.generation != rebased.lease.revision.generation)
            assertEquals(oldSource.copy(restoreEpoch = rebased.lease.restoreEpoch), dao.source(target.sourceBindingId))
            assertEquals(oldReview, sync.readReview(pending.id).getOrThrow())
            assertNull(sync.observeHistory(target).first().single { it.id == pending.id }.invalidation)
            val completedAfter = requireNotNull(sync.readRun(completed.id))
            assertEquals(EduSyncState.SUCCESS, completedAfter.state)
            assertEquals(rebased.lease.revision, completedAfter.committedRevision)
            assertEquals(rebased.lease.revision, sync.verifyEffectLease(validNotifyingId).getOrThrow().committedRevision)
            val expiredAfter = requireNotNull(sync.readRun(expiredCompleted.id))
            assertEquals(EduSyncState.SUCCESS, expiredAfter.state)
            assertEquals(expiredCompleted.appliedCount, expiredAfter.appliedCount)
            assertNull(expiredAfter.committedRevision)
            assertEquals(EduSyncInvalidation.TARGET_CHANGED, expiredAfter.invalidation)
            assertNull(sync.readRun(staleNotifyingId)?.committedRevision)
            assertTrue(sync.verifyEffectLease(staleNotifyingId).isFailure)
            for (id in listOf(stale.id, revokedId)) {
                val invalidated = requireNotNull(dao.run(id))
                assertEquals(EduSyncState.VALIDATION_FAILED.name, invalidated.state)
                assertNull(invalidated.credentialGeneration)
                assertNull(invalidated.reviewJson)
                assertNull(invalidated.remoteTermKey)
                assertTrue(sync.readReview(id).isFailure)
            }

            restore.restore(replacement).getOrThrow()
            assertNull(dao.source(target.sourceBindingId))
            assertNull(dao.run(pending.id)?.reviewJson)
            assertNull(dao.run(pending.id)?.remoteTermKey)
            assertNull(vault.observeCredentialBindingRevision(active.profile.uuid).first())
            assertNull(sync.readRun(completed.id)?.committedRevision)
        } finally {
            vault.clearCredentials(profile)
        }
    }

    @Test
    fun backupCompensationRebindsValidSharedReceiptAndExpiresOldPreviews() = runBlocking {
        val profile = insertProfile("活动课表", 0)
        val activeSemester = insertSemester(profile)
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, activeSemester)
        val uuid = requireNotNull(database.timetableProfileDao().getProfileById(profile)).uuid
        val imports = importCommitRepository()
        val shared = SharedScheduleImportRepositoryImpl(database, mutationGate, startupSnapshotRuntime, imports)
        val request = SharedScheduleImportRequest(UUID.randomUUID(), "b".repeat(64),
            SharedImportDestination.NewSemester(profile, uuid),
            SharedImportPayload.Timetable(SharedScheduleContents(NewSemesterSpec("共享学期", 1L, 20), CourseCalendarPolicy(),
                listOf(SharedCourseEntry("c1", course(0, 0, false).toDomain())))))
        val initialPreview = shared.preview(request).getOrThrow()
        val applied = shared.commit(initialPreview).getOrThrow() as SharedScheduleImportResult.Applied
        val oldReceiptPreview = shared.preview(request).getOrThrow()
        val batchBefore = requireNotNull(database.importBatchDao().get(applied.batchId))
        val courseBefore = database.courseDao().getCoursesBySemesterOnce(applied.scope.semesterId).single()

        val staleRequest = request.copy(destination = SharedImportDestination.NewProfile("后来手改的课表"))
        val stale = shared.commit(shared.preview(staleRequest).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
        val stalePreview = shared.preview(staleRequest).getOrThrow()
        val courseToEdit = database.courseDao().getCoursesBySemesterOnce(stale.scope.semesterId).single()
        database.courseDao().updateCourse(courseToEdit.copy(note = "本地手改"))
        val staleReceipt = database.sharedImportReceiptDao().all().single { it.batchId == stale.batchId }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val marker = BackupRecoveryRequiredStore(AndroidBackupRecoveryRequiredMarker(File(context.cacheDir, "backup-${UUID.randomUUID()}")))
        val settingsFailure = IOException("synthetic settings write failure")
        val runtime = DatabaseStartupRuntime(context, persistedSettings, activeStore, marker, mutationGate)
        val restore = BackupRestoreCoordinator(database, persistedSettings, activeStore, coordinator, runtime, marker,
            mutationGate, startupSnapshotRuntime, imports, backupCredentialVault())
        val settingsBefore = persistedSettings.settings.first()
        val replacementTimes = listOf(SectionTime("10:00", "11:00"))
        failingDataStore.failNextWrite = settingsFailure
        failingDataStore.onNextCommittedFailure = {
            assertEquals("备份课程", database.courseDao().getCourseById(courseBefore.id)?.name)
            assertTrue(database.sharedImportReceiptDao().all().isEmpty())
            assertEquals(replacementTimes, persistedSettings.readCommittedSectionTimes())
        }
        suspend fun backupPayload(rename: Boolean = false) = BackupRestorePayload(
            version = 5, timestamp = 1L,
            settings = if (rename) settingsBefore.copy(sectionTimes = replacementTimes) else settingsBefore,
            selectedSemesterId = null,
            semesters = database.semesterDao().getAllSemestersOnce().map { it.toDomain() },
            profiles = database.timetableProfileDao().getAllProfilesOnce().map { it.toDomain() },
            courses = database.courseDao().getAllCoursesOnce().map { row ->
                (if (rename && row.id == courseBefore.id) row.copy(name = "备份课程") else row).toDomain()
            }, activeProfileId = profile, sourceBindings = emptyList(),
            calendarPolicies = database.courseCalendarDao().getAll().map { SemesterCalendarPolicy(it.semesterId, it.decodePolicy()) },
        )
        val replacement = BackupPayloadValidator.validate(backupPayload(rename = true))
        val failure = restore.restore(replacement).exceptionOrNull()
        assertTrue(failure is BackupRestoreRolledBackException && failure.cause === settingsFailure)
        assertFalse(marker.isRequired())
        assertEquals(settingsBefore.sectionTimes, persistedSettings.settings.first().sectionTimes)
        assertEquals(courseBefore, database.courseDao().getCourseById(courseBefore.id))
        assertEquals(batchBefore, database.importBatchDao().get(applied.batchId))
        val recovered = shared.preview(request).getOrThrow()
        assertTrue(oldReceiptPreview.targetRevision?.generation != recovered.targetRevision?.generation)
        assertEquals(applied.copy(reusedReceipt = true), shared.commit(recovered).getOrThrow())
        for (preview in listOf(initialPreview, oldReceiptPreview, stalePreview)) {
            val expired = shared.commit(preview).exceptionOrNull() as SharedImportTargetException
            assertEquals(SharedImportTargetIssue.RECEIPT_EXPIRED, expired.issue)
        }
        assertEquals(staleReceipt, database.sharedImportReceiptDao().all().single { it.batchId == stale.batchId })
        assertTrue(shared.undo(applied.batchId) is ImportChangeResult.Committed)
        assertEquals(null, database.semesterDao().getSemesterById(applied.scope.semesterId))

        shared.commit(shared.preview(request).getOrThrow()).getOrThrow()
        val beforeSuccessfulRestore = shared.preview(request).getOrThrow()
        restore.restore(BackupPayloadValidator.validate(backupPayload())).getOrThrow()
        assertTrue(database.sharedImportReceiptDao().all().isEmpty())
        val replaced = shared.commit(beforeSuccessfulRestore).exceptionOrNull() as SharedImportTargetException
        assertEquals(SharedImportTargetIssue.RECEIPT_EXPIRED, replaced.issue)
    }

    @Test
    fun splitMapsOriginalTeachingDateAndRejectsEditingAwayThatDate() = runBlocking {
        val profile = insertProfile("A", 0)
        val monday = LocalDate.parse("2026-09-07")
        val start = monday.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val semester = database.semesterDao().insertSemester(SemesterEntity(profileId = profile, name = "学期", startDate = start, weekCount = 16))
        val repository = courseRepository()
        val calendar = calendarRepository()
        val original = course(semester, 0L, false).toDomain()
        val id = repository.insertCourse(original)
        val stopped = CourseOccurrenceOverride("stop", id, monday, cancelled = true)
        calendar.savePolicy(semester, CourseCalendarPolicy(occurrenceOverrides = listOf(stopped))).getOrThrow()

        val split = repository.saveCoursesAtomically(listOf(original.copy(endWeek = 4), original.copy(startWeek = 5)), id)
        assertEquals(CourseRepository.AtomicSaveResult.Success, split)
        val first = repository.getCoursesBySemester(semester).first().single { it.startWeek == 1 }
        val expected = stopped.copy(courseId = first.id)
        assertEquals(expected, calendar.observePolicy(semester).first().occurrenceOverrides.single())
        val rejected = repository.saveCoursesAtomically(listOf(first.copy(dayOfWeek = 2)), first.id)
        assertTrue(rejected is CourseRepository.AtomicSaveResult.Rejected && rejected.message.contains("日期规则"))
        assertEquals(first, repository.getCourseById(first.id))
        assertEquals(expected, calendar.observePolicy(semester).first().occurrenceOverrides.single())
        assertEquals(CourseRepository.AtomicSaveResult.Success,
            repository.saveCoursesAtomically(listOf(first.copy(note = "保留调整", color = "#FF00FF")), first.id))
        assertEquals(expected, calendar.observePolicy(semester).first().occurrenceOverrides.single())
    }

    @Test
    fun undoLegacyRescheduleRejectsCollidingRulesBeforeAllowingUniqueMapping() = runBlocking {
        val profile = insertProfile("A", 0)
        val monday = LocalDate.parse("2026-09-07")
        val start = monday.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val semester = database.semesterDao().insertSemester(SemesterEntity(profileId = profile, name = "学期", startDate = start, weekCount = 16))
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        val repository = courseRepository()
        val calendar = calendarRepository()
        val origin = 900L
        val original = repository.insertCourse(course(semester, origin, false).toDomain())
        val modified = repository.insertCourse(course(semester, origin, true).toDomain().copy(location = "已调课"))
        val first = CourseOccurrenceOverride("first", original, monday, cancelled = true)
        val second = CourseOccurrenceOverride("second", modified, monday, location = "临时教室")
        calendar.savePolicy(semester, CourseCalendarPolicy(occurrenceOverrides = listOf(first, second))).getOrThrow()

        assertTrue(repository.undoRescheduleIfScopeActive(profile, semester, origin) is CourseRepository.AtomicSaveResult.Rejected)
        assertEquals(setOf(original, modified), repository.getCoursesBySemester(semester).first().map { it.id }.toSet())
        assertEquals(listOf(first, second), calendar.observePolicy(semester).first().occurrenceOverrides)

        calendar.updatePolicy(semester) { it.copy(occurrenceOverrides = listOf(first)) }.getOrThrow()
        assertEquals(CourseRepository.AtomicSaveResult.Success, repository.undoRescheduleIfScopeActive(profile, semester, origin))
        val restored = repository.getCoursesBySemester(semester).first().single()
        assertEquals(listOf(first.copy(courseId = restored.id)), calendar.observePolicy(semester).first().occurrenceOverrides)
    }

    @Test
    fun scopedSemesterDeletionRechecksPreviewAndOnlyRemovesTargetAggregate() = runBlocking {
        val profile = insertProfile("课表 A", 0)
        val other = insertProfile("课表 B", 1)
        val older = insertSemester(profile)
        val latest = database.semesterDao().insertSemester(SemesterEntity(
            profileId = profile, name = "最近", startDate = 3L, weekCount = 20,
        ))
        val tiedLatest = database.semesterDao().insertSemester(SemesterEntity(
            profileId = profile, name = "同日回退", startDate = 3L, weekCount = 20,
        ))
        val target = insertSemester(profile)
        val foreign = insertSemester(other)
        val activeContext = activateTestSemester(profile, target)
        val profileUuid = activeContext.profile.uuid
        val otherUuid = requireNotNull(database.timetableProfileDao().getProfileById(other)).uuid
        database.timetableProfileDao().updateActiveSemesterId(other, foreign)
        val repository = TimetableProfileRepositoryImpl(coordinator)

        suspend fun seedAggregate(profileId: Long, uuid: String, semesterId: Long) {
            val courseId = database.courseDao().insertCourse(course(semesterId, 0, false))
            val adjustment = CourseOccurrenceOverride(
                "调整-$semesterId", courseId, java.time.LocalDate.parse("2026-09-07"), cancelled = true,
            )
            database.courseCalendarDao().save(CourseCalendarPolicy(
                occurrenceOverrides = listOf(adjustment),
            ).encodePolicy(semesterId))
            val id = "fixture-$semesterId"
            val provider = SyncProviderType.WAKEUP.name
            database.syncSourceBindingDao().insert(SyncSourceBindingEntity(id, profileId, semesterId, provider, 0L, 0L))
            val revision = requireNotNull(database.scheduleChangeDao().read(uuid, semesterId))
            database.eduSyncDao().insertRun(EduSyncRunEntity(
                id, id, uuid, semesterId, "NOTIFYING", 0L, 0L, "DIFF", provider,
                null, "fixture", revision.revision, null, 1, 0, revision.revision, null, null,
            ))
            database.importBatchDao().insert(ImportBatchEntity(id, semesterId, "{}"))
            database.sharedImportReceiptDao().save(SharedImportReceiptEntity(
                id, id, "digest", id, uuid, semesterId, 1, 0,
                revision.generation, revision.revision, "request", "commit",
            ))
        }
        seedAggregate(profile, profileUuid, target)
        seedAggregate(profile, profileUuid, tiedLatest)
        seedAggregate(other, otherUuid, foreign)
        val oldPreview = requireNotNull(repository.previewSemesterDeletion(profile, target))
        assertEquals(1, oldPreview.courseCount)
        assertEquals(tiedLatest, oldPreview.fallbackSemester?.id)
        assertEquals(null, repository.previewSemesterDeletion(other, target))
        assertTrue(repository.deleteSemester(oldPreview.copy(profileId = other)) is ProfileMutationResult.Rejected)

        val original = database.courseDao().getCoursesBySemesterOnce(target).single()
        database.courseDao().updateCourse(original.copy(note = "确认后编辑"))
        assertTrue(repository.deleteSemester(oldPreview) is ProfileMutationResult.Rejected)
        assertEquals("确认后编辑", database.courseDao().getCoursesBySemesterOnce(target).single().note)
        assertEquals(target, coordinator.getActiveContext()?.semester?.id)

        val preview = requireNotNull(repository.previewSemesterDeletion(profile, target))
        assertTrue(repository.deleteSemester(preview) is ProfileMutationResult.Success)
        assertTrue(repository.deleteSemester(preview) is ProfileMutationResult.Rejected)
        assertEquals(tiedLatest, coordinator.getActiveContext()?.semester?.id)
        assertEquals(profile, activeStore.rawActiveProfileId.first())
        assertEquals(listOf(older, latest, tiedLatest), repository.observeSemesters(profile).first().map { it.id })
        assertTrue(database.courseDao().getCoursesBySemesterOnce(target).isEmpty())
        assertEquals(null, database.courseCalendarDao().get(target))
        assertEquals(null, database.syncSourceBindingDao().getBySemesterOnce(target))
        assertEquals(null, database.eduSyncDao().run("fixture-$target"))
        assertEquals(null, database.importBatchDao().get("fixture-$target"))
        assertEquals(setOf(tiedLatest, foreign), database.sharedImportReceiptDao().all().map { it.semesterId }.toSet())
        assertEquals(true, database.scheduleChangeDao().read(profileUuid, target)?.deleted)
        for (semesterId in listOf(tiedLatest, foreign)) {
            assertEquals(1, database.courseDao().getCoursesBySemesterOnce(semesterId).size)
            assertEquals(1, database.courseCalendarDao().get(semesterId)?.decodePolicy()?.occurrenceOverrides?.size)
            assertEquals(semesterId, database.syncSourceBindingDao().getBySemesterOnce(semesterId)?.semesterId)
            assertEquals(semesterId, database.eduSyncDao().run("fixture-$semesterId")?.semesterId)
        }
        assertEquals(foreign, database.timetableProfileDao().getProfileById(other)?.activeSemesterId)
    }

    @Test
    fun deletingNonActiveAndLastSemesterPreservesTimetableSelection() = runBlocking {
        val profile = insertProfile("课表", 0)
        val active = insertSemester(profile)
        val inactive = insertSemester(profile)
        activateTestSemester(profile, active)
        val repository = TimetableProfileRepositoryImpl(coordinator)

        val inactivePreview = requireNotNull(repository.previewSemesterDeletion(profile, inactive))
        assertFalse(inactivePreview.isActive)
        assertTrue(repository.deleteSemester(inactivePreview) is ProfileMutationResult.Success)
        assertEquals(active, coordinator.getActiveContext()?.semester?.id)

        val lastPreview = requireNotNull(repository.previewSemesterDeletion(profile, active))
        assertTrue(lastPreview.isActive)
        assertEquals(null, lastPreview.fallbackSemester)
        assertTrue(repository.deleteSemester(lastPreview) is ProfileMutationResult.Success)
        assertEquals(profile, activeStore.rawActiveProfileId.first())
        assertEquals(profile, coordinator.getActiveContext()?.profile?.id)
        assertEquals(null, coordinator.getActiveContext()?.semester)
        assertTrue(repository.observeSemesters(profile).first().isEmpty())
    }

    private suspend fun insertProfile(name: String, order: Int): Long = database.timetableProfileDao().insert(
        TimetableProfileEntity(uuid = UUID.randomUUID().toString(), name = name, sortOrder = order),
    )

    private suspend fun insertSemester(profileId: Long): Long = database.semesterDao().insertSemester(
        SemesterEntity(profileId = profileId, name = "学期", startDate = 1L, weekCount = 20),
    )

    private suspend fun activateTestSemester(profile: Long, semester: Long): ActiveTimetableContext {
        activeStore.selectProfile(profile)
        database.timetableProfileDao().updateActiveSemesterId(profile, semester)
        return requireNotNull(coordinator.getActiveContext())
    }

    private fun course(semesterId: Long, originId: Long, modified: Boolean) = CourseEntity(
        semesterId = semesterId, name = "课程", teacher = "", location = "", dayOfWeek = 1,
        startSection = 1, duration = 2, startWeek = 1, endWeek = 16, weekType = 0,
        color = "#000000", isModified = modified, originId = originId,
    )

    private suspend fun <T> Flow<T>.firstValue(): T = first()

    private fun importCommitRepository(importSettings: SettingsRepository = settingsRepository) = ImportCommitRepositoryImpl(
        database = database,
        profileDao = database.timetableProfileDao(),
        semesterDao = database.semesterDao(),
        courseDao = database.courseDao(),
        bindingDao = database.syncSourceBindingDao(),
        activeSelectionStore = activeStore,
        profileSelectionCoordinator = coordinator,
        mutationGate = mutationGate,
        settingsRepository = importSettings,
        startupSnapshotRuntime = startupSnapshotRuntime,
    )

    private fun calendarRepository() =
        CourseCalendarRepositoryImpl(
            database, mutationGate, ResolveCourseOccurrencesUseCase(), Provider { coordinator }, startupSnapshotRuntime,
            Provider { persistedSettings },
        )

    private fun courseRepository(shortNameSettings: SettingsRepositoryImpl = persistedSettings) =
        CourseRepositoryImpl(
            database.courseDao(), database, Provider { coordinator }, mutationGate, startupSnapshotRuntime,
            Provider { shortNameSettings }, DetectConflictUseCase(),
        )

    private fun createCoordinator(
        activeStore: ActiveProfileSelectionStore,
        dataStore: DataStore<Preferences>,
        mutationGate: OperationalDataMutationGate = OperationalDataMutationGate(),
        credentialsRepository: CredentialsRepository = FakeCredentialsRepository(),
    ) = ProfileSelectionCoordinator(
        database = database,
        profileDao = database.timetableProfileDao(),
        semesterDao = database.semesterDao(),
        courseDao = database.courseDao(),
        bindingDao = database.syncSourceBindingDao(),
        activeSelectionStore = activeStore,
        legacySemesterSelectionStore = SemesterSelectionStore(dataStore),
        credentialsRepository = credentialsRepository,
        mutationGate = mutationGate,
        startupSnapshotRuntime = scheduleMutationTestRuntime(activeStore),
        repairTransactionRunner = CountingProfileSelectionRepairTransactionRunner(database),
    )

    private class FakeCredentialsRepository : CredentialsRepository {
        override suspend fun getCredentials(profileId: Long): SyncCredentials? = null
        override suspend fun saveCredentials(profileId: Long, credentials: SyncCredentials) = Unit
        override suspend fun copyCredentials(sourceProfileId: Long, targetProfileId: Long) = Unit
        override suspend fun clearCredentials(profileId: Long) = Unit
        override fun observeBoundProvider(profileId: Long): Flow<SyncProviderType?> = flowOf(null)
    }

    /** 模拟 DataStore 已提交 updateData 后才向调用方抛错。 */
    private class WriteThenThrowDataStore(
        private val delegate: DataStore<Preferences>,
    ) : DataStore<Preferences> {
        var failNextWrite: Throwable? = null
        var onNextCommittedFailure: (suspend () -> Unit)? = null

        override val data: Flow<Preferences> = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = delegate.updateData(transform)
            failNextWrite?.let { failure ->
                failNextWrite = null
                val checkCommit = onNextCommittedFailure
                onNextCommittedFailure = null
                checkCommit?.invoke()
                throw failure
            }
            return updated
        }
    }

    private class AlwaysFailingReadDataStore : DataStore<Preferences> {
        var readCount = 0
            private set

        override val data: Flow<Preferences> = flow {
            readCount++
            throw IOException("DataStore read failed")
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            throw IOException("DataStore write failed")
    }

    private class AlwaysFailingWriteDataStore : DataStore<Preferences> {
        var writeCount = 0
            private set

        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            writeCount++
            throw IOException("DataStore write failed")
        }
    }

    /** 保留真实 Room 执行，只统计 Profile 解析专用的修复事务入口。 */
    private class CountingProfileSelectionRepairTransactionRunner(
        database: AppDatabase,
    ) : ProfileSelectionRepairTransactionRunner(database) {
        var transactionCount = 0

        override suspend fun <T> run(block: suspend () -> T): T {
            transactionCount++
            return super.run(block)
        }
    }

    /** 两个独立订阅者按状态谓词确认完整路径，不依赖 Room 是否合并中间无效化回调。 */
    private class ActiveContextObserver(
        private val initialProfileId: Long,
        private val switchedProfileId: Long,
        private val switchedSemesterId: Long,
    ) {
        val initial = CompletableDeferred<ActiveTimetableContext?>()
        val switched = CompletableDeferred<ActiveTimetableContext?>()
        val final = CompletableDeferred<ActiveTimetableContext?>()

        fun record(context: ActiveTimetableContext?) {
            when {
                context?.profile?.id == initialProfileId && context.semester == null -> initial.complete(context)
                context?.profile?.id == switchedProfileId && context.semester == null -> switched.complete(context)
                context?.profile?.id == switchedProfileId && context.semester?.id == switchedSemesterId -> {
                    final.complete(context)
                }
            }
        }
    }

    private suspend fun <T> awaitWithTimeout(
        phase: String,
        deferred: CompletableDeferred<T>,
    ): T = try {
        withTimeout(OBSERVATION_TIMEOUT_MS) { deferred.await() }
    } catch (failure: TimeoutCancellationException) {
        throw AssertionError("$phase 未在 $OBSERVATION_TIMEOUT_MS ms 内出现", failure)
    }

    private companion object {
        const val OBSERVATION_TIMEOUT_MS = 10_000L
    }
}
