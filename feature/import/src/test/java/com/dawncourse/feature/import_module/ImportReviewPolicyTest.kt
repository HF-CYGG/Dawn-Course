package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.toDomainCourse
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportReviewPolicyTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val monday = LocalDate.of(2026, 9, 7)
    private val semester = Semester(42L, 4L, "合成学期", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 10)

    @Test
    fun newSourceWithoutDateResetsThePreviousManualDateForDisplayAndProjection() {
        val manualDate = monday.minusWeeks(3)
        val previousDraft = ImportUiState(
            step = ImportStep.Review,
            destination = ImportDestination.NewSemester(semester.profileId),
            semesterStartDate = manualDate.atStartOfDay(zone).toInstant().toEpochMilli(),
            hasConfiguredDraftStartDate = true,
            sourceStartDateConfirmed = true,
        )
        assertEquals(manualDate, previousDraft.reviewStartDate(zone))

        // 返回时仍是上周，进入新来源时预览基准重新按当地当前周计算。
        val previousWeek = monday.minusWeeks(1)
        val afterBack = previousDraft.withReviewSourceDate(zone = zone, today = monday.minusDays(1))
        assertNull(afterBack.reviewStartDate(zone))
        assertFalse(afterBack.sourceStartDateConfirmed)
        assertEquals(previousWeek.atStartOfDay(zone).toInstant().toEpochMilli(), afterBack.semesterStartDate)

        val draft = afterBack.withReviewSourceDate(academicTerm = "2026-2027-1", zone = zone, today = monday.plusDays(2))
        assertNull(draft.reviewStartDate(zone))
        assertFalse(draft.sourceStartDateConfirmed)
        assertEquals("2026-2027-1", draft.sourceAcademicTerm)
        val candidate = ParsedCourse("合成课程", "", "", 1, 1, 1, 1, 1, 0)
        val draftCalendar = calendar(emptyList()).copy(semester = semester.copy(startDate = draft.semesterStartDate))
        val projection = inspectImportCourses(listOf(candidate), draftCalendar, sections = 12)
        assertEquals(monday, projection.firstDate)
        assertEquals(monday, projection.lessons.single().occurrence.actualDate)
    }

    @Test
    fun reviewDateHidesPreviewFallbackAndKeepsSourceConfirmationIndependent() {
        val unset = ImportUiState(
            semesterStartDate = semester.startDate,
            destination = ImportDestination.NewSemester(semester.profileId),
            sourceAcademicTerm = "2026-2027-1",
        )
        assertNull(unset.reviewStartDate(zone))
        assertNull(unset.copy(weekCount = 16).reviewStartDate(zone))

        val sourceDate = monday.minusWeeks(3)
        val fromSource = unset.withReviewSourceDate(
            academicTerm = unset.sourceAcademicTerm, sourceStartDate = sourceDate, zone = zone, today = monday,
        )
        assertEquals(sourceDate, fromSource.reviewStartDate(zone))
        assertFalse(fromSource.sourceStartDateConfirmed)
        assertEquals(sourceDate, fromSource.copy(sourceStartDateConfirmed = true).reviewStartDate(zone))
    }

    @Test
    fun existingTargetDateNeverFallsBackToNewSemesterDateOrAnotherTarget() {
        val draftDate = monday.minusWeeks(1)
        val draft = ImportUiState(
            semesterStartDate = draftDate.atStartOfDay(zone).toInstant().toEpochMilli(),
            hasConfiguredDraftStartDate = true,
            destination = ImportDestination.NewProfile,
        )
        val existing = draft.copy(destination = ImportDestination.OverwriteSemester(semester.profileId, semester.id))
        assertNull(existing.reviewStartDate(zone))
        assertNull(existing.copy(targetSemester = semester.copy(profileId = 7L)).reviewStartDate(zone))
        assertNull(existing.copy(targetSemester = semester.copy(id = 17L)).reviewStartDate(zone))
        val loaded = existing.copy(targetSemester = semester, applyMode = ImportApplyMode.MERGE)
        assertEquals(monday, loaded.reviewStartDate(zone))
        assertEquals(draftDate, loaded.copy(destination = draft.destination, targetSemester = null).reviewStartDate(zone))
    }

    @Test
    fun datePickerRoundTripPreservesCalendarDayAcrossOppositeOffsets() {
        val pickerMillis = monday.toImportDatePickerMillis()
        for (localZone in listOf(zone, ZoneId.of("Pacific/Kiritimati"))) {
            val localMillis = monday.atStartOfDay(localZone).toInstant().toEpochMilli()
            val state = ImportUiState(
                semesterStartDate = localMillis,
                hasConfiguredDraftStartDate = true,
            )
            assertEquals(pickerMillis, state.reviewStartDate(localZone)?.toImportDatePickerMillis())
            assertEquals(localMillis, pickerMillis.toImportSemesterStartMillis(localZone))
        }
    }

    @Test
    fun limitedWebReviewKeepsMissingTargetCourseOutOfTheCommit() {
        val seen = ParsedCourse("合成甲", "", "", 1, 1, 2, 1, 10, 0).toDomainCourse()
        val missing = seen.copy(id = 8L, name = "合成乙", semesterId = semester.id)
        val request = ImportCommitRequest(
            ImportDestination.OverwriteSemester(semester.profileId, semester.id),
            NewSemesterSpec(semester.name, semester.startDate, semester.weekCount),
            listOf(seen),
        )
        val addition = ImportCourseChange(id = 0, before = null, after = seen)
        val removal = ImportCourseChange(id = 1, before = missing, after = null)
        val limited = ImportUiState(applyMode = ImportApplyMode.REPLACE, reviewAllowsReplace = false)
        val merge = ImportChangePreview(request, ImportApplyMode.MERGE, "合成版本", listOf(addition))

        assertEquals(ImportApplyMode.MERGE, limited.reviewApplyMode())
        assertTrue(limited.acceptsReviewChanges(merge))
        assertFalse(limited.acceptsReviewChanges(merge.copy(mode = ImportApplyMode.REPLACE)))
        assertFalse(limited.acceptsReviewChanges(merge.copy(changes = listOf(addition, removal))))
        assertFalse(limited.acceptsReviewChanges(merge.copy(changes = listOf(addition.copy(before = missing)))))
    }

    @Test
    fun duplicateUsesTargetFieldsWithoutTreatingLocalColorOrNoteAsNewCourse() {
        val candidate = ParsedCourse("合成课程", "", "教室", 7, 1, 2, 1, 10, 1)
        val target = candidate.toDomainCourse().copy(
            id = 4, semesterId = semester.id, note = "本地备注", color = "#ff8000", locallyEdited = true,
        )
        val calendar = calendar(listOf(target))
        val rows = inspectImportCourses(
            listOf(candidate, candidate.copy(name = "双周课程", weekType = 2), candidate.copy(dayOfWeek = 0)),
            calendar, sections = 12,
        ).statuses
        assertTrue(rows[0].duplicate)
        assertFalse(rows[1].conflict)
        assertEquals(listOf("星期"), rows[2].missing)
        val sameWeek = inspectImportCourses(listOf(candidate.copy(name = "同节不同课程")), calendar, 12).statuses
        assertTrue(sameWeek.single().conflict)
    }

    @Test
    fun draftPreviewRecognizesRoomAliasesAndKeepsRealConflicts() {
        val candidate = ParsedCourse("合成课程", "甲", "J3-413", 2, 1, 2, 1, 10, 0)
        val original = candidate.toDomainCourse().copy(id = 4, semesterId = semester.id, location = "本部 J3-413")
        val input = listOf(candidate, candidate.copy(location = "南校区 J3-413"), candidate.copy(teacher = "乙"))
        val projection = inspectImportCourses(input, calendar(listOf(original)), 12)

        assertEquals(listOf(true, false, false), projection.statuses.map { it.duplicate })
        assertEquals(listOf(false, true, true), projection.statuses.map { it.conflict })
        assertEquals(setOf(1, 2), projection.lessons.mapNotNull { it.candidateIndex }.toSet())

        val withoutStored = inspectImportCourses(listOf(candidate, candidate.copy(location = original.location)), calendar(emptyList()), 12)
        assertEquals(listOf(false, true), withoutStored.statuses.map { it.duplicate })
        assertEquals(setOf(0), withoutStored.lessons.mapNotNull { it.candidateIndex }.toSet())
    }

    @Test
    fun customNameProtectionLeavesTheAlternateSpellingAsAnIndependentDraft() {
        val candidate = ParsedCourse("合成课程", "甲", "J1-402A 机房", 2, 1, 2, 1, 10, 0)
        val original = candidate.toDomainCourse().copy(
            id = 4, semesterId = semester.id, location = "本部 J1-402A 机房", color = "#112233",
        )
        val other = original.copy(id = 5, location = "J1-402A机房", color = "#445566")
        val target = calendar(listOf(original, other))
        val settings = AppSettings(courseShortNames = mapOf(original.id to "自定义简称", other.id to " "))

        assertTrue(inspectImportCourses(listOf(candidate), target, 12).statuses.single().duplicate)

        val result = inspectImportCourses(
            listOf(candidate), target.copy(protectedCourseIds = settings.courseIdsWithShortNames()), 12,
        )
        assertFalse(result.statuses.single().duplicate)
        assertTrue(result.statuses.single().conflict)
        assertEquals(setOf(original.id, other.id), result.lessons.filter { it.candidateIndex == null }
            .map { it.occurrence.id.courseId }.toSet())
    }

    @Test
    fun previewConflictsFollowActualDatesAndTimeOverrides() {
        val tuesday = monday.plusDays(1)
        val wednesday = monday.plusDays(2)
        val candidate = ParsedCourse("草稿", "", "", 2, 1, 1, 1, 1, 0)
        val existing = listOf(
            candidate.copy(name = "原周三课", dayOfWeek = 3).toDomainCourse().copy(id = 5, semesterId = semester.id),
            candidate.copy(name = "原周一课", dayOfWeek = 1).toDomainCourse().copy(id = 6, semesterId = semester.id),
        )
        val policy = CourseCalendarPolicy(
            defaultSectionTimes = listOf(SectionTime("09:00", "09:45")),
            datedSectionTimes = listOf(DatedSectionTimes(tuesday, tuesday, listOf(SectionTime("11:00", "11:45")))),
            teachingDayOverrides = listOf(TeachingDayOverride(monday)),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride("synthetic", 5, wednesday, tuesday, startTime = LocalTime.of(11, 15),
                    endTime = LocalTime.of(12, 0), location = "新地点"),
            ),
        )
        val inspected = inspectImportCourses(
            listOf(candidate, candidate.copy(name = "周一草稿", dayOfWeek = 1)), calendar(existing, policy), 12,
        )
        assertTrue(inspected.statuses[0].conflict)
        assertFalse(inspected.statuses[1].conflict)
        assertEquals(setOf(tuesday), inspected.lessons.map { it.occurrence.actualDate }.toSet())
        val moved = inspected.lessons.single { it.occurrence.course.id == 5L }.occurrence
        assertEquals("新地点", moved.location)
        assertEquals(LocalTime.of(11, 15), moved.startAt?.atZone(zone)?.toLocalTime())
        val draft = inspected.lessons.single { it.candidateIndex == 0 }.occurrence
        assertEquals(LocalTime.of(11, 0), draft.startAt?.atZone(zone)?.toLocalTime())
    }

    @Test
    fun configuredDraftTimesGiveOccurrencesAndRemovalsRequireExplicitSelection() {
        val candidate = ParsedCourse("合成课程", "", "", 2, 1, 1, 1, 1, 0)
        val calendar = calendar(emptyList())
        assertFalse(inspectImportCourses(listOf(candidate), calendar, 12).statuses.single().timeUnconfigured)
        assertTrue(
            inspectImportCourses(listOf(candidate), calendar.copy(sectionTimes = emptyList()), 12)
                .statuses.single().timeUnconfigured,
        )
        val course = candidate.toDomainCourse()
        assertEquals(setOf(1), initialImportSelection(listOf(
            ImportCourseChange(1, before = null, after = course),
            ImportCourseChange(2, before = course.copy(id = 99), after = null),
        )))
    }

    /** 删除首项会让剩余课程前移，旧投影中的候选索引不能用于编辑或提交。 */
    @Test
    fun projectionBecomesStaleWhenCandidateIndicesOrDestinationChange() {
        val first = ParsedCourse("第一门", "", "", 1, 1, 1, 1, 1, 0)
        val second = first.copy(name = "第二门", startSection = 2)
        val input = ImportReviewProjectionInput(
            ImportDestination.NewSemester(semester.profileId), calendar(emptyList()), listOf(first, second), sections = 12,
        )
        val projection = inspectImportCourses(input.courses, input.calendar, input.sections)
        val snapshot = ImportReviewSnapshot(input, projection)
        assertSame(projection, snapshot.currentFor(input.copy()))
        assertEquals(first.name, projection.lessons.first { it.candidateIndex == 0 }.occurrence.course.name)
        assertNull(snapshot.currentFor(input.copy(courses = listOf(second))))
        assertNull(snapshot.currentFor(input.copy(courses = listOf(second, first))))
        assertNull(snapshot.currentFor(input.copy(destination = ImportDestination.NewProfile)))
        assertNull(snapshot.currentFor(input.copy(sections = 10)))
    }

    @Test
    fun cloudPayloadKeepsPreviewedScheduleAndDropsPageIdentityAndMetadata() {
        val page = """
            <title>测试用户</title><input value="测试账号">
            <table><tr><td>非课表正文</td></tr></table>
            <table id="kbtable" data-token="测试票据">
              <tr><th>周一</th><th>周二</th><th>周三</th></tr>
              <tr><td>姓名：测试姓名</td></tr>
              <tr><td rowspan="2"><a href="/?ticket=synthetic">合成课</a><br>1-8周
                <span style="font-size: 12px; DISPLAY : none !important">合成隐藏正文</span>
              </td></tr>
            </table>
        """.trimIndent()
        val payload = buildSanitizedDiagnosticExport(page)
        assertTrue(payload.contains("合成课") && payload.contains("1-8周") && payload.contains("rowspan=\"2\""))
        for (removed in listOf("测试用户", "测试账号", "非课表正文", "测试票据", "测试姓名", "ticket=", "href=", "合成隐藏正文")) {
            assertFalse(removed, payload.contains(removed))
        }
        assertTrue(buildSanitizedDiagnosticExport("<form><label>密码</label><input /></form>").isBlank())
        assertTrue(buildSanitizedDiagnosticExport("<p>请打开课程表</p>").isBlank())
    }

    private fun calendar(existing: List<Course>, policy: CourseCalendarPolicy = CourseCalendarPolicy()) =
        ImportReviewCalendar(
            semester, existing, policy, listOf(SectionTime("08:00", "08:45"), SectionTime("09:00", "09:45")), zone,
        )
}
