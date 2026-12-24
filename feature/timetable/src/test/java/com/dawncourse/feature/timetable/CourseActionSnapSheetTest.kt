package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单窗口挂载、两类返回、周次预热与减弱动效的回归护栏。 */
class CourseActionSnapSheetTest {
    @Test
    fun `课表只挂载一次抽屉且子页没有第二个原生窗口`() {
        val timetable = source("TimetableScreen.kt")
        val host = source("CourseActionSnapSheet.kt")
        val adjustments = source("CourseAdjustmentDialogs.kt")
        val legacyQuick = topLevelFunction(adjustments, "QuickMakeupDialog")
        val legacyFlow = topLevelFunction(adjustments, "AdjustmentFlowDialog")
        val legacyPickers = topLevelFunction(adjustments, "QuickMakeupAdjustmentForm")
        val legacyRecords = topLevelFunction(adjustments, "CourseAdjustmentRecordsDialog")
        val single = listOf(legacyQuick, legacyFlow, legacyPickers, legacyRecords)
            .fold(adjustments) { content, legacy -> content.replace(legacy, "") }
        val weeks = source("CourseRescheduleSheet.kt")
        val core = courseSheetSource()

        val shells = Regex("""\b(?:CourseActionSnapSheet|CourseDetailSheet|UnifiedCourseAdjustment|CourseRescheduleSheet)\s*\(""")
        assertEquals(listOf("CourseActionSnapSheet("), shells.findAll(timetable).map { it.value }.toList())
        assertEquals(1, Regex("""\bDawnCourseSheet\s*\(""").findAll(host).count())
        assertEquals(1, Regex("""\bDawnModalWindow\s*\(""").findAll(core).count())
        val extraWindow = Regex(
            """\b(?:ModalBottomSheet|\w*Dialog|DawnModalWindow|Popup|QuickMakeupAdjustmentForm)\s*\(""",
        )
        for ((name, content) in listOf("宿主" to host, "单课次" to single, "部分周次" to weeks)) {
            assertFalse(name, extraWindow.containsMatchIn(content))
        }
        assertFalse(Regex("""\bDawn(?:Snap|Course)Sheet\s*\(""").containsMatchIn(host.replace("DawnCourseSheet(", "") + single + weeks))
        assertTrue(legacyQuick.contains("AdjustmentFlowDialog("))
        assertTrue(legacyFlow.contains("QuickMakeupAdjustmentForm("))
        assertTrue(legacyPickers.contains("OptimizedTimePickerDialog("))
        assertTrue(legacyRecords.contains("DawnActionDialog("))
        assertTrue(host.contains("CourseAdjustmentForm(shown.draft, active)"))
        assertTrue(host.contains("CourseOccurrencePickerContent("))
        val embeddedPickers = topLevelFunction(single, "CourseOccurrencePickerContent")
        assertTrue(embeddedPickers.contains("DawnDatePickerContent(state)"))
        assertTrue(embeddedPickers.contains("DawnInlineTimePicker("))
        assertTrue(host.contains("targetState = page"))
        assertTrue(host.contains("CourseAdjustmentRange.WEEKS -> CourseActionPage.Weeks(weeksSession.step)"))
        assertTrue(host.contains("CourseAdjustmentRange.OCCURRENCE -> CourseActionPage.Occurrences"))
        assertTrue(weeks.contains("TimeGridSelector("))
    }

    @Test
    fun `只让课程同窗时钟把尺寸交给外层过渡`() {
        val adjustments = source("CourseAdjustmentDialogs.kt")
        val embedded = topLevelFunction(adjustments, "CourseOccurrencePickerContent")
        val standalone = topLevelFunction(adjustments, "QuickMakeupAdjustmentForm")
        val picker = coreSource("components/OptimizedTimePicker.kt")
        val pickerContent = topLevelFunction(picker, "DawnTimePickerContent")

        assertTrue(embedded.contains("DawnInlineTimePicker(initialTime = initial, onDismiss = onCancel, animateHeight = false)"))
        assertTrue(standalone.contains("OptimizedTimePickerDialog("))
        assertFalse(standalone.contains("animateHeight = false"))
        assertTrue(picker.contains("animateHeight = true, onConfirm = onConfirm"))
        assertEquals(2, Regex("""DawnTimePickerContent\(state, showInputMode, animateHeight\)""").findAll(picker).count())
        assertTrue(pickerContent.contains("animateHeight: Boolean = true"))
        assertTrue(pickerContent.contains("if (reducedMotion || !animateHeight) Modifier else {"))
        assertTrue(pickerContent.contains("Modifier.animateContentSize("))
    }

    @Test
    fun `日期开始和结束选择器各自回到原草稿且重新打开时取得新状态键`() {
        val course = Course(3, name = "课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
        val draft = AdjustmentDraft(course, null, null, CourseAdjustmentKind.ADD, LocalDate.of(2026, 12, 21))
        draft.start = "9:20"
        draft.end = "10:30"
        draft.location = "教室甲"
        val form = CourseActionPage.OccurrenceForm(draft)
        val pickers = AdjustmentPicker.entries.map { CourseActionPage.OccurrencePicker(form, it) }
        assertEquals(3, pickers.toSet().size)
        pickers.forEach { picker ->
            assertSame(form, picker.parent())
            assertNotEquals(form, picker)
            assertNotEquals(picker, CourseActionPage.OccurrencePicker(form, picker.field))
            assertEquals("2026-12-21", draft.date)
            assertEquals("9:20", draft.start)
            assertEquals("10:30", draft.end)
            assertEquals("教室甲", draft.location)
        }
        val host = source("CourseActionSnapSheet.kt")
        assertTrue(host.contains("scrollKey = current"))
        assertTrue(host.contains("is CourseActionPage.OccurrencePicker -> key(shown)"))
        assertTrue(host.contains("onCancel = { if (page === shown) goBack() }"))
        assertTrue(host.contains("moveTo(CourseActionPage.OccurrencePicker(shown, field))"))
    }

    @Test
    fun `选择器确认只改对应草稿字段`() {
        val course = Course(3, name = "课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
        val draft = AdjustmentDraft(course, null, null, CourseAdjustmentKind.ADD, LocalDate.of(2026, 12, 21))
        draft.start = "09:20"
        draft.end = "10:30"
        draft.location = "教室甲"
        fun values() = listOf(draft.date, draft.start, draft.end, draft.location)

        AdjustmentPicker.DATE.applyTo(draft, "2026-12-23")
        assertEquals(listOf("2026-12-23", "09:20", "10:30", "教室甲"), values())
        AdjustmentPicker.START.applyTo(draft, "08:00")
        assertEquals(listOf("2026-12-23", "08:00", "10:30", "教室甲"), values())
        AdjustmentPicker.END.applyTo(draft, "09:40")
        assertEquals(listOf("2026-12-23", "08:00", "09:40", "教室甲"), values())
    }

    @Test
    fun `有实际课次时详情时间和周次行使用实际日期和时钟`() {
        val summary = topLevelFunction(source("CourseDetailSheet.kt"), "courseDetailSummary")
        val actual = summary.substringAfter("if (occurrence != null) {").substringBefore("val settings =")
        val scheduled = summary.substringAfter("val settings =")
        assertTrue(actual.contains("occurrence.actualDate.toString()"))
        assertTrue(actual.contains("occurrenceTimeText(occurrence, zone) ?: stringResource(R.string.course_snap_time_pending)"))
        assertTrue(actual.contains("occurrence.teachingWeek"))
        assertTrue(actual.contains("return CourseDetailSummary(time, weeks)"))
        assertTrue(scheduled.contains("return CourseDetailSummary(time, weeks)"))
        val detailContent = topLevelFunction(source("CourseDetailSheet.kt"), "CourseDetailContent")
        assertTrue(detailContent.contains("CourseDetailItem(Icons.Rounded.Schedule, R.string.course_v2_time, summary.time)"))
        assertTrue(detailContent.contains("CourseDetailItem(Icons.Rounded.DateRange, R.string.course_v2_weeks, summary.weeks)"))
        assertFalse(actual.contains("displayedCourse.dayOfWeek"))
        assertFalse(actual.contains("displayedCourse.startSection"))
        assertTrue(scheduled.contains("displayedCourse.dayOfWeek"))
        assertTrue(scheduled.contains("displayedCourse.startSection"))
    }

    @Test
    fun `系统 Back 按各自来源回退子表单和周次步骤`() {
        val course = Course(3, name = "课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
        val draft = AdjustmentDraft(course, null, null, CourseAdjustmentKind.ADD, LocalDate.of(2026, 12, 21))
        val form = CourseActionPage.OccurrenceForm(draft)
        val first = CourseActionPage.Weeks(RescheduleStep.SELECT_WEEKS)
        val second = CourseActionPage.Weeks(RescheduleStep.SET_TIME_LOCATION)
        val third = CourseActionPage.Weeks(RescheduleStep.CONFIRM)
        assertEquals(CourseActionPage.Occurrences, initialCourseAdjustmentPage(hasOccurrence = true))
        assertEquals(first, initialCourseAdjustmentPage(hasOccurrence = false))
        assertEquals(CourseActionPage.Occurrences, form.parent())
        assertEquals(CourseActionPage.Detail, form.parent()?.parent())
        assertNull(form.parent()?.parent()?.parent())
        assertEquals(second, third.parent())
        assertEquals(first, third.parent()?.parent())
        assertNull(third.parent()?.parent()?.parent())
        assertEquals(second, second.copy(picker = ReschedulePicker.Time).parent())
        assertEquals(second, second.copy(picker = ReschedulePicker.TargetWeeks(setOf(4))).parent())
        assertEquals(CourseActionPage.Detail, CourseActionPage.Occurrences.headerParent())
        assertEquals(CourseActionPage.Detail, first.headerParent())
        assertEquals(first, second.headerParent())
        assertEquals(second, second.copy(picker = ReschedulePicker.Time).headerParent())
        assertEquals(CourseActionPage.Occurrences, form.headerParent())

        val host = source("CourseActionSnapSheet.kt")
        val core = courseSheetSource()
        assertTrue(host.contains("onBackRequest = { goBack() }"))
        assertTrue(host.contains("onClick = { goBack(fromHeader = true) }"))
        assertTrue(core.contains("onBack?.invoke() != true) dismiss()"))
        assertTrue(core.contains("dismissOnClickOutside = false"))
        assertTrue(core.contains("IconButton(onClick = dismiss,"))
    }

    @Test
    fun `窗口固定在视口且正文和动作区共同驱动唯一尺寸补间`() {
        val host = source("CourseActionSnapSheet.kt")
        val core = courseSheetSource()
        val tokens = coreSource("theme/DawnMotionTokens.kt")
        val routed = host.substringAfter("CourseActionContent(current) {")
        assertTrue(core.contains("usePlatformDefaultWidth = false"))
        assertTrue(core.contains("decorFitsSystemWindows = false"))
        assertTrue(core.contains("Box(Modifier.fillMaxSize().graphicsLayer"))
        assertTrue(core.contains("contentAlignment = Alignment.BottomCenter"))
        assertTrue(core.contains("topStart = DawnDesignTokens.RadiusSheet"))
        assertTrue(core.contains("bottomStart = 0.dp"))
        assertTrue(core.contains("bottomEnd = 0.dp"))
        assertTrue(core.contains(".navigationBarsPadding()"))
        assertTrue(core.contains(".padding(horizontal = 16.dp)"))
        val fixedChrome = core.substringAfter("contentColor = palette.primaryText,")
            .substringBefore("Modifier.fillMaxWidth().then(bodyScrollModifier)")
        assertTrue(fixedChrome.contains("Box(Modifier.fillMaxWidth().height(20.dp)"))
        assertTrue(fixedChrome.contains("DawnFeedbackTitle("))
        assertTrue(fixedChrome.contains("header?.invoke(this)"))
        assertTrue(Regex("""Modifier\.fillMaxWidth\(\)\.then\(bodyScrollModifier\)\.padding\(bottom = 14\.dp\),\s+content = content,""")
            .containsMatchIn(core))
        assertFalse(Regex("""\b(?:BottomSheetScaffold|ModalBottomSheet|AnchoredDraggable|animateContentSize|blur)\s*\(""")
            .containsMatchIn(host + core))
        assertEquals(1, Regex("""\bSizeTransform\s*\(""").findAll(host + core).count())
        assertTrue(host.contains("SizeTransform(clip = true) { _, _ -> DawnMotionTokens.courseSheetSizeSpec(reduced) }"))
        assertTrue(routed.contains("CourseDetailActions("))
        assertTrue(routed.contains("CourseRescheduleFooter("))
        assertTrue(host.substringBefore("CourseActionContent(current) {").contains("DawnCourseSheetSegmentedControl("))
        assertTrue(tokens.contains("if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)"))
    }

    @Test
    fun `窄屏标题有限行且极矮窗口独立保留整区滚动`() {
        val core = courseSheetSource()
        val title = topLevelFunction(coreSource("feedback/DawnFeedbackFocus.kt"), "DawnFeedbackTitle")
        val detail = topLevelFunction(source("CourseDetailSheet.kt"), "CourseDetailSheet")
        val host = source("CourseActionSnapSheet.kt")

        assertTrue(core.contains("maxLines = 2, overflow = TextOverflow.Ellipsis"))
        assertTrue(title.contains("maxLines: Int = Int.MAX_VALUE"))
        assertTrue(Regex("""Text\(\s*title,""").containsMatchIn(title))
        assertTrue(title.contains("semantics { heading() }"))
        assertFalse(detail.contains("subtitle ="))
        assertTrue(detail.contains("header = { Spacer(Modifier.height(8.dp)) }"))
        assertTrue(host.contains("subtitle = if (current == CourseActionPage.Detail) null else {"))
        assertTrue(host.contains("if (current == CourseActionPage.Detail) Spacer(Modifier.height(8.dp))"))
        assertTrue(host.contains("course.name, maxLines = 1, overflow = TextOverflow.Ellipsis"))
        assertTrue(core.contains("val bodyScroll = key(scrollKey) { rememberScrollState() }"))
        assertTrue(core.contains("val wholeSheetScroll = rememberScrollState()"))
        assertTrue(core.contains("val scrollWholeSheet = maxHeight < 144.dp + 84.dp * fontScale"))
        assertTrue(core.contains("if (scrollWholeSheet) Modifier.verticalScroll(wholeSheetScroll) else Modifier"))
        assertTrue(core.contains("if (scrollWholeSheet) Modifier else Modifier.verticalScroll(bodyScroll)"))
    }

    @Test
    fun `减弱动效只淡变且正常拖拽回弹和退出共用规格`() {
        assertEquals(CourseActionMotion(150, 0, 150, 0, 0), courseActionMotion(reduced = true))
        assertEquals(CourseActionMotion(180, 20, 85, 12, 8), courseActionMotion(reduced = false))

        val host = source("CourseActionSnapSheet.kt")
        val core = courseSheetSource()
        val tokens = coreSource("theme/DawnMotionTokens.kt")
        assertTrue(host.contains("val reduced = LocalReducedMotion.current"))
        assertTrue(host.contains("if (motion.enterOffsetDp == 0)"))
        assertTrue(core.contains("if (!reduced && closing && exitVelocity != null)"))
        assertEquals(2, Regex("""courseSheetReboundSpec\(""").findAll(core).count())
        assertTrue(tokens.contains("spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)"))
        assertTrue(core.contains("reduced -> DawnMotionTokens.DURATION_REDUCED_MS"))
        assertTrue(core.contains("if (!drag.released) settleDrag(false, 0f)"))
        assertTrue(core.contains("onCloseIntent?.invoke(true)"))
        assertTrue(core.contains("onCloseIntent?.invoke(false)"))
    }

    @Test
    fun `活动学期网格首帧有单双周资格但未捕获写入范围`() {
        val semester = Semester(id = 2, profileId = 1, name = "学期", startDate = 0, weekCount = 16)
        val course = Course(3, name = "课程", dayOfWeek = 1, startSection = 1, duration = 1,
            startWeek = 2, endWeek = 7, weekType = Course.WEEK_TYPE_ODD, semesterId = semester.id)
        val preview = courseReschedulePreview(course, semester)
        assertEquals(16, preview.semesterWeekCount)
        assertEquals(16, preview.sourceWeekCount)
        assertEquals(setOf(3, 5, 7), preview.availableWeeks)
        assertEquals(
            setOf(2, 4, 6),
            courseReschedulePreview(course.copy(weekType = Course.WEEK_TYPE_EVEN), semester).availableWeeks,
        )
        assertTrue(preview.selectedWeeks.isEmpty())
        assertNull(preview.originalCourse)
        assertNull(preview.capturedProfileId)
        assertNull(preview.capturedProfileUuid)
        assertNull(preview.capturedSemesterId)
        assertFalse(canConfirmReschedule(preview))

        val host = source("CourseActionSnapSheet.kt")
        val opening = host.substringBefore("fun moveTo(")
        assertTrue(opening.contains("courseReschedulePreview(course, it.semester)"))
        assertTrue(opening.contains("LaunchedEffect(viewModel, course, adjustment?.scope)"))
        assertTrue(opening.contains("viewModel.loadCourse(course, adjustment.scope)"))
        assertTrue(opening.contains("weeksSession.ready = loaded.originalCourse == course"))
        assertTrue(host.contains("weeksLoadFinished -> preview?.copy(operationError = editState?.operationError)"))
        assertFalse(host.contains("requestedWeeks"))
        assertTrue(source("TimetableScreen.kt").contains("semester = adjustmentSemester"))
    }

    @Test
    fun `配置十六周时历史第十七十八周可作为源但不能预填为目标`() {
        val semester = Semester(id = 2, profileId = 1, name = "学期", startDate = 0, weekCount = 16)
        val course = Course(3, name = "历史课程", dayOfWeek = 1, startSection = 1, duration = 1,
            startWeek = 17, endWeek = 18, semesterId = semester.id)
        val preview = courseReschedulePreview(course, semester)
        val loaded = RescheduleUiState(originalCourse = course, capturedSemesterId = semester.id)
            .withSemesterWeeks(course, semester)
        assertEquals(18, preview.sourceWeekCount)
        assertEquals(preview.sourceWeekCount, loaded.sourceWeekCount)
        assertEquals(setOf(17, 18), preview.availableWeeks)
        assertEquals(preview.availableWeeks, loaded.availableWeeks)
        assertEquals(16, loaded.semesterWeekCount)
        val selected = loaded.copy(selectedWeeks = loaded.availableWeeks).withInitialRescheduleTarget()
        assertEquals(setOf(17, 18), selected.selectedWeeks)
        assertTrue(selected.targetWeeks.isEmpty())

        val otherAtSource = course.copy(id = 4, name = "同时间的旧周课程", dayOfWeek = 2)
        val otherAtTarget = otherAtSource.copy(id = 5, name = "同时间的目标周课程", startWeek = 8, endWeek = 9)
        val courses = listOf(course, otherAtSource, otherAtTarget)
        val detector = DetectConflictUseCase()
        val newTime = selected.copy(newDay = 2)
        assertTrue(findRescheduleConflicts(newTime, courses, detector).isEmpty())
        assertTrue(findRescheduleConflicts(newTime.copy(targetWeeks = setOf(8)), courses, detector).isEmpty())
        assertTrue(findRescheduleConflicts(newTime.copy(targetWeeks = setOf(8, 17)), courses, detector).isEmpty())
        val complete = newTime.copy(targetWeeks = setOf(8, 9))
        assertEquals(listOf(otherAtTarget), findRescheduleConflicts(complete, courses, detector))
        val reopened = complete.withInitialRescheduleTarget().copy(newDay = 2)
        assertTrue(findRescheduleConflicts(reopened, courses, detector).isEmpty())

        val mixed = course.copy(startWeek = 16)
        val mixedSelected = selected.copy(selectedWeeks = setOf(16, 17, 18))
            .withSemesterWeeks(mixed, semester).withInitialRescheduleTarget()
        assertEquals(setOf(16, 17, 18), mixedSelected.selectedWeeks)
        assertEquals(setOf(16), mixedSelected.targetWeeks)

        val weeks = source("CourseRescheduleSheet.kt")
        assertTrue(weeks.contains("1..uiState.sourceWeekCount"))
        assertTrue(weeks.contains("totalWeeks = uiState.semesterWeekCount"))
    }

    @Test
    fun `网格不启用课表口径之外的周次`() {
        val semester = Semester(id = 2, profileId = 1, name = "学期", startDate = 0, weekCount = 16)
        val course = Course(3, name = "旧课程", dayOfWeek = 1, startSection = 1, duration = 1,
            startWeek = MAX_WEEKS, endWeek = MAX_WEEKS + 1, semesterId = semester.id)
        val state = RescheduleUiState(selectedWeeks = setOf(MAX_WEEKS, MAX_WEEKS + 1))
            .withSemesterWeeks(course, semester)
        assertEquals(MAX_WEEKS, state.sourceWeekCount)
        assertEquals(setOf(MAX_WEEKS), state.availableWeeks)
        assertEquals(setOf(MAX_WEEKS), state.selectedWeeks)
    }

    private fun source(name: String): String =
        File("src/main/java/com/dawncourse/feature/timetable/$name").readText()

    /** 只豁免已命名的顶层函数体，保障其前后的同窗表单与选择器都在检查范围内。 */
    private fun topLevelFunction(source: String, name: String): String =
        Regex("""(?ms)^(?:private |internal )?fun ${Regex.escape(name)}\s*\(.*?^\}""")
            .find(source)?.value ?: error("找不到顶层函数 $name")

    private fun courseSheetSource(): String = coreSource("feedback/DawnCourseSheet.kt")

    private fun coreSource(path: String): String =
        File("../../core/ui/src/main/java/com/dawncourse/core/ui/$path").readText()
}
