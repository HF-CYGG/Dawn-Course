package com.dawncourse.core.data.repository

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.ScheduleChangeTracking
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.TimetableProfileEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SharedCourseEntry
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedImportTargetException
import com.dawncourse.core.domain.model.SharedImportTargetIssue
import com.dawncourse.core.domain.model.SharedOccurrenceRule
import com.dawncourse.core.domain.model.SharedScheduleContents
import com.dawncourse.core.domain.model.SharedScheduleImportRequest
import com.dawncourse.core.domain.model.SharedScheduleImportResult
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.core.domain.model.TeachingDayOverride
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 用实际 Room 事务核对选课范围扩大、回执复用和撤销。 */
@RunWith(AndroidJUnit4::class)
class SharedScheduleImportInstrumentedTest {
    private lateinit var db: AppDatabase
    private lateinit var prefsScope: CoroutineScope
    private lateinit var prefsFile: File
    private lateinit var imports: ImportCommitRepositoryImpl
    private lateinit var importer: SharedScheduleImportRepositoryImpl
    private val firstDate = LocalDate.of(2026, 9, 7)
    private val startMillis = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(ScheduleChangeTracking.onCreate)
            .build()
        prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        prefsFile = File(context.cacheDir, "shared-schedule-${UUID.randomUUID()}.preferences_pb")
        val prefs = PreferenceDataStoreFactory.create(scope = prefsScope) { prefsFile }
        val gate = OperationalDataMutationGate()
        val activeStore = ActiveProfileSelectionStore(prefs)
        val legacySelection = SemesterSelectionStore(prefs)
        val runtime = scheduleMutationTestRuntime(activeStore)
        val profileDao = db.timetableProfileDao()
        val semesterDao = db.semesterDao()
        val courseDao = db.courseDao()
        val bindingDao = db.syncSourceBindingDao()
        val coordinator = ProfileSelectionCoordinator(
            db, profileDao, semesterDao, courseDao, bindingDao, activeStore, legacySelection,
            CredentialsRepositoryImpl(context, profileDao, semesterDao, legacySelection), gate, runtime,
        )
        val settings = SettingsRepositoryImpl(context, prefs, gate)
        imports = ImportCommitRepositoryImpl(
            db, profileDao, semesterDao, courseDao, bindingDao, activeStore, coordinator, gate, settings, runtime,
        )
        importer = SharedScheduleImportRepositoryImpl(db, gate, runtime, imports)
    }

    @After
    fun tearDown() {
        prefsScope.cancel()
        prefsFile.delete()
        db.close()
    }

    @Test
    fun undoPreviewUsesStoredTargetAndRechecksAfterCourseChanges() = runBlocking {
        val target = createTarget()
        val semester = requireNotNull(db.semesterDao().getSemesterById(target.semesterId))
        val request = ImportCommitRequest(
            destination = ImportDestination.OverwriteSemester(semester.profileId, semester.id),
            semester = NewSemesterSpec(semester.name, semester.startDate, semester.weekCount),
            courses = listOf(Course(
                name = "合成课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 4,
            )),
        )
        val preview = imports.previewChanges(request, ImportApplyMode.MERGE).getOrThrow()
        val result = imports.commitChanges(preview, setOf(preview.changes.single().id)) as ImportChangeResult.Committed
        val eligible = ImportUndoPreview(result.batchId, "接收课表", "接收学期", canUndo = true)
        assertEquals(eligible, imports.previewUndo(result.batchId).getOrThrow())

        val imported = db.courseDao().getCoursesBySemesterOnce(semester.id).single()
        val edited = imported.copy(note = "导入后的编辑")
        db.courseDao().updateCourse(edited)
        assertEquals(eligible.copy(canUndo = false), imports.previewUndo(result.batchId).getOrThrow())
        assertTrue(imports.undo(eligible.batchId) is ImportChangeResult.Rejected)
        assertEquals(listOf(edited), db.courseDao().getCoursesBySemesterOnce(semester.id))

        db.courseDao().updateCourse(imported)
        assertTrue(imports.undo(result.batchId) is ImportChangeResult.Committed)
        assertEquals(null, imports.previewUndo(result.batchId).getOrThrow())
    }

    @Test
    fun expandedSelectionReusesPriorRuleAndUndoRestoresOnlyTheSecondImport() = runBlocking {
        val scope = createTarget()
        val all = fullPackage(scope)
        val first = commit(selectFirstCourse(all))
        val original = db.courseDao().getCoursesBySemesterOnce(scope.semesterId).single()
        val edited = original.copy(note = "本地备注", locallyEdited = true)
        db.courseDao().updateCourse(edited)
        val firstCalendar = requireNotNull(db.courseCalendarDao().get(scope.semesterId))
        val firstRule = firstCalendar.decodePolicy().occurrenceOverrides.single()
        assertEquals("${all.packageId}/o1", firstRule.id)
        assertEquals(original.id, firstRule.courseId)

        val expanded = importer.preview(all).getOrThrow()
        assertEquals(1, expanded.coursesToAdd)
        assertEquals(0, expanded.coursesToRemove)
        val second = importer.commit(expanded).getOrThrow() as SharedScheduleImportResult.Applied
        assertNotEquals(first.batchId, second.batchId)
        val after = db.courseDao().getCoursesBySemesterOnce(scope.semesterId).associateBy { it.name }
        val secondCourse = after.getValue("乙")
        assertEquals(edited, after.getValue("甲"))
        val secondCalendar = requireNotNull(db.courseCalendarDao().get(scope.semesterId))
        val rules = secondCalendar.decodePolicy().occurrenceOverrides
        assertEquals(listOf(firstRule, CourseOccurrenceOverride(
            "${all.packageId}/o2", secondCourse.id, firstDate.plusDays(1), cancelled = true,
        )), rules)

        val repeated = importer.preview(all).getOrThrow()
        assertEquals(second.copy(reusedReceipt = true), importer.commit(repeated).getOrThrow())
        assertEquals(secondCalendar, db.courseCalendarDao().get(scope.semesterId))
        assertEquals(setOf(first.batchId, second.batchId), db.importBatchDao().getAll().map { it.id }.toSet())

        assertTrue(importer.undo(second.batchId) is ImportChangeResult.Committed)
        assertEquals(listOf(edited), db.courseDao().getCoursesBySemesterOnce(scope.semesterId))
        assertEquals(firstCalendar, db.courseCalendarDao().get(scope.semesterId))
        assertEquals(listOf(first.batchId), db.importBatchDao().getAll().map { it.id })
    }

    @Test
    fun expandedSelectionRejectsEditedSharedRuleAndConflictingLocalRule() = runBlocking {
        val scope = createTarget()
        val all = fullPackage(scope)
        val first = commit(selectFirstCourse(all))
        val firstPolicy = requireNotNull(db.courseCalendarDao().get(scope.semesterId)).decodePolicy()
        val imported = firstPolicy.occurrenceOverrides.single()
        val edited = firstPolicy.copy(occurrenceOverrides = listOf(imported.copy(location = "本地改过的教室")))
        db.courseCalendarDao().save(edited.encodePolicy(scope.semesterId))

        val failure = importer.preview(all).exceptionOrNull() as SharedImportTargetException
        assertEquals(SharedImportTargetIssue.CALENDAR_CONFLICT, failure.issue)
        assertEquals(firstDate, failure.date)
        assertEquals(edited, db.courseCalendarDao().get(scope.semesterId)?.decodePolicy())

        val conflict = firstPolicy.copy(occurrenceOverrides = listOf(imported.copy(id = "本地规则")))
        db.courseCalendarDao().save(conflict.encodePolicy(scope.semesterId))
        assertTrue(importer.preview(all).isFailure)
        assertEquals(conflict, db.courseCalendarDao().get(scope.semesterId)?.decodePolicy())
        assertEquals(listOf("甲"), db.courseDao().getCoursesBySemesterOnce(scope.semesterId).map { it.name })
        assertEquals(listOf(first.batchId), db.sharedImportReceiptDao().all().map { it.batchId })
    }

    @Test
    fun schoolCalendarDeduplicatesByDateSemanticsAndKeepsOnlyLocalNotes() = runBlocking {
        val scope = createTarget()
        val local = TeachingDayOverride(firstDate.plusDays(5), teachingDate = firstDate,
            moveOriginal = true, note = "本地调课原因")
        val policy = CourseCalendarPolicy(teachingDayOverrides = listOf(local), timeZoneId = "Asia/Shanghai")
        db.courseCalendarDao().save(policy.encodePolicy(scope.semesterId))
        val closure = TeachingDayOverride(firstDate.plusDays(9), note = "共享请求中的自由备注")
        val request = schoolPackage(scope, listOf(local.copy(note = null), closure))

        val preview = importer.preview(request).getOrThrow()
        val sharedDays = listOf(local.copy(note = null), closure.copy(note = null))
        assertEquals(sharedDays, preview.schoolTeachingDayOverrides)
        importer.commit(preview).getOrThrow()
        assertEquals(policy.copy(teachingDayOverrides = listOf(local, closure.copy(note = null))),
            db.courseCalendarDao().get(scope.semesterId)?.decodePolicy())
    }

    @Test
    fun schoolCalendarRejectsDifferentTeachingSourceMoveFlagAndOverlappingRanges() = runBlocking {
        val scope = createTarget()
        val local = TeachingDayOverride(firstDate.plusDays(5), teachingDate = firstDate, note = "本地安排")
        val saved = CourseCalendarPolicy(teachingDayOverrides = listOf(local), timeZoneId = "Asia/Shanghai")
            .encodePolicy(scope.semesterId)
        db.courseCalendarDao().save(saved)

        for (incoming in listOf(
            local.copy(teachingDate = firstDate.plusDays(1), note = null),
            local.copy(moveOriginal = true, note = null),
            TeachingDayOverride(local.firstDate.minusDays(1), local.lastDate.plusDays(1)),
        )) {
            val failure = importer.preview(schoolPackage(scope, listOf(incoming))).exceptionOrNull()
                as SharedImportTargetException
            assertEquals(SharedImportTargetIssue.CALENDAR_CONFLICT, failure.issue)
            assertEquals(local.firstDate, failure.date)
        }
        assertEquals(saved, db.courseCalendarDao().get(scope.semesterId))
        assertTrue(db.sharedImportReceiptDao().all().isEmpty())
    }

    private suspend fun createTarget(): ScheduleScope {
        val uuid = UUID.randomUUID().toString()
        val profileId = db.timetableProfileDao().insert(TimetableProfileEntity(uuid = uuid, name = "接收课表"))
        val semesterId = db.semesterDao().insertSemester(
            SemesterEntity(profileId = profileId, name = "接收学期", startDate = startMillis, weekCount = 20),
        )
        return ScheduleScope(uuid, semesterId)
    }

    private fun fullPackage(scope: ScheduleScope): SharedScheduleImportRequest {
        val first = Course(name = "甲", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 12)
        val semester = NewSemesterSpec("共享学期", startMillis, 20)
        val courses = listOf(SharedCourseEntry("c1", first), SharedCourseEntry("c2", first.copy(name = "乙", dayOfWeek = 2)))
        val rules = listOf(
            SharedOccurrenceRule("c1", CourseOccurrenceOverride("o1", 0, firstDate, location = "共享教室")),
            SharedOccurrenceRule("c2", CourseOccurrenceOverride("o2", 0, firstDate.plusDays(1), cancelled = true)),
        )
        return SharedScheduleImportRequest(UUID.randomUUID(), "a".repeat(64),
            SharedImportDestination.ExistingSemester(scope, SharedSemesterStrategy.MERGE_SELECTED_COURSES),
            SharedImportPayload.Timetable(SharedScheduleContents(semester, CourseCalendarPolicy(), courses, rules)))
    }

    private fun schoolPackage(scope: ScheduleScope, days: List<TeachingDayOverride>) = SharedScheduleImportRequest(
        UUID.randomUUID(), "b".repeat(64),
        SharedImportDestination.ExistingSemester(scope, SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE),
        SharedImportPayload.SchoolConfig(NewSemesterSpec("共享学期", startMillis, 20),
            CourseCalendarPolicy(teachingDayOverrides = days)),
    )

    private fun selectFirstCourse(request: SharedScheduleImportRequest): SharedScheduleImportRequest {
        val payload = request.payload as SharedImportPayload.Timetable
        return request.copy(payload = payload.copy(schedule = payload.schedule.copy(
            courses = listOf(payload.schedule.courses.first()),
            occurrenceOverrides = listOf(payload.schedule.occurrenceOverrides.first()),
        )))
    }

    private suspend fun commit(request: SharedScheduleImportRequest): SharedScheduleImportResult.Applied =
        importer.commit(importer.preview(request).getOrThrow()).getOrThrow() as SharedScheduleImportResult.Applied
}
