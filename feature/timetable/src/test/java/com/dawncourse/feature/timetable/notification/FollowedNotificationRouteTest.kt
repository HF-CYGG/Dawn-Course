package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 构建身份、独立的授权位与运行时条件都是厂商模板的必要条件。 */
class FollowedNotificationRouteTest {
    private val os2 = XiaomiFocusApproval(true, "scenario_os2_fixture")
    private val os3 = XiaomiFocusApproval(true, "scenario_os3_fixture")
    private val compatible = FollowedNotificationCapabilities(
        xiaomiDevice = true, protocol = 3, islandSupported = true, focusAllowed = true,
        xiaomiIdentityMatches = true, os2 = os2, os3 = os3, canPostPromoted = true,
    )

    @Test
    fun `无 AppID 缺签名或构建类型不匹配无法绑定小米身份`() {
        val fingerprint = "7a".repeat(32)
        val identity = XiaomiFocusIdentity("com.dawncourse.app", "123456789123", false, false, fingerprint)
        assertTrue(identity.matches { fingerprint.uppercase() })
        assertFalse(identity.matches { "9a".repeat(32) })
        assertFalse(identity.matches { null })
        assertFalse(identity.copy(packageName = "com.example.other").matches { fingerprint })
        assertFalse(identity.copy(appId = "").matches { fingerprint })
        assertFalse(identity.copy(configuredDebug = null).matches { fingerprint })
        assertFalse(identity.copy(actualDebug = true).matches { fingerprint })
        assertFalse(identity.copy(expectedSignature = "").matches { fingerprint })
    }

    @Test
    fun `原生 小米与双协议测试独立构建各自需要的形式`() {
        val native = FollowedNotificationForm(true, null)
        val xiaomi = FollowedNotificationForm(false, XiaomiFocusProtocol.OS3)
        val both = FollowedNotificationForm(true, XiaomiFocusProtocol.OS3)
        assertEquals(native, compatible.form(FollowedTestMode.ANDROID))
        assertEquals(xiaomi, compatible.form(FollowedTestMode.XIAOMI))
        assertEquals(both, compatible.form(FollowedTestMode.BOTH))
        assertEquals(both, compatible.form(FollowedTestMode.AUTOMATIC))
        assertNull(template(compatible, 61, true, FollowedTestMode.ANDROID))
        assertNotNull(template(compatible, 61, true, FollowedTestMode.XIAOMI))
        assertNotNull(template(compatible, 61, true, FollowedTestMode.BOTH))
    }

    @Test
    fun `授权 用户开关及设备探测无效时仅降级小米路径`() {
        assertEquals(XiaomiFocusProtocol.OS2, compatible.copy(protocol = 2, islandSupported = false).form(FollowedTestMode.BOTH).xiaomi)

        val blocks = listOf(
            compatible.copy(os3 = os3.copy(enabled = false)),
            compatible.copy(os3 = os3.copy(business = "")),
            compatible.copy(os3 = os3.copy(business = "taxi")),
            compatible.copy(protocol = 2, os2 = XiaomiFocusApproval()),
            compatible.copy(protocol = 1),
            compatible.copy(protocol = 4),
            compatible.copy(xiaomiIdentityMatches = false),
            compatible.copy(focusAllowed = false),
            compatible.copy(focusAllowed = null),
            compatible.copy(islandSupported = false),
            compatible.copy(xiaomiDevice = false),
        )
        blocks.forEach { caps ->
            assertEquals(FollowedNotificationForm(true, null), caps.form(FollowedTestMode.AUTOMATIC))
            assertFalse(caps.form(FollowedTestMode.BOTH).satisfies(FollowedTestMode.BOTH))
            assertFalse(caps.form(FollowedTestMode.XIAOMI).satisfies(FollowedTestMode.XIAOMI))
            assertNull(template(caps, 61, true))
        }
        assertEquals(FollowedNotificationForm(false, null), FollowedNotificationCapabilities().form(FollowedTestMode.AUTOMATIC))
        assertEquals(
            FollowedNotificationForm(false, XiaomiFocusProtocol.OS3),
            compatible.copy(channelPromotable = false).form(FollowedTestMode.AUTOMATIC),
        )
    }

    @Test
    fun `平台结构不满足时保留小米协议 小米负载超限时保留原生`() {
        val planned = compatible.form(FollowedTestMode.BOTH)
        val xiaomiOnly = planned.validated(nativeStructureOk = false, xiaomiPayloadOk = true)
        assertEquals(FollowedNotificationForm(false, XiaomiFocusProtocol.OS3), xiaomiOnly)
        assertFalse(xiaomiOnly.satisfies(FollowedTestMode.BOTH))

        val maxUtf8 = "课".repeat(1024)
        assertTrue(XiaomiFocusTemplate.fits(maxUtf8))
        val nativeOnly = planned.validated(nativeStructureOk = true, xiaomiPayloadOk = XiaomiFocusTemplate.fits(maxUtf8 + "a"))
        assertEquals(FollowedNotificationForm(true, null), nativeOnly)
        assertFalse(nativeOnly.satisfies(FollowedTestMode.BOTH))
    }

    @Test
    fun `候选先写请求后交平台检查 失败撤销请求且无权限时不请求`() {
        var requesting = false
        val updates = mutableListOf<Boolean>()
        val setRequest: (Boolean) -> Unit = { requesting = it; updates.add(it) }
        assertFalse(validatePromotionCandidate(false, setRequest) { error("无计划时不调用平台检查") })
        assertTrue(updates.isEmpty())
        assertFalse(validatePromotionCandidate(true, setRequest) {
            assertTrue(requesting)
            false
        })
        assertEquals(listOf(true, false), updates)
        assertFalse(requesting)
        assertTrue(validatePromotionCandidate(true, setRequest) { requesting })
        assertTrue(requesting)
    }

    @Test
    fun `八态进度门控和状态栏时间文本与倒计时互斥`() {
        val expected = mapOf(
            FollowedCourseStage.UPCOMING to Triple(false, false, "08:00"),
            FollowedCourseStage.ONGOING to Triple(true, false, "12:00"),
            FollowedCourseStage.ENDING to Triple(true, true, null),
            FollowedCourseStage.ENDED to Triple(false, false, ""),
            FollowedCourseStage.CHANGED_SOON to Triple(true, false, "改J2"),
            FollowedCourseStage.CHANGED_LATER to Triple(false, false, null),
            FollowedCourseStage.MULTI_BLOCK to Triple(true, false, "12:00"),
            FollowedCourseStage.ALL_DAY to Triple(true, false, "12:00"),
        )
        assertEquals(expected, FollowedCourseStage.entries.associateWith { stage ->
            Triple(stage.showsProgress, stage.usesCountdown, stage.shortCriticalText("08:00", "12:00", "改J2"))
        })
    }

    @Test
    fun `真实二大节合并小节并按20分钟大课间生成三段和两个点`() {
        val session = classroomSession(4, "12:00")
        val progress = session.progress(FollowedCourseStage.MULTI_BLOCK, at("09:50"))
        assertEquals(FollowedCourseStage.MULTI_BLOCK, session.stage(at("09:50")))
        assertEquals(
            FollowedProgress(
                listOf(FollowedProgress.Segment(6000, false), FollowedProgress.Segment(1200, true),
                    FollowedProgress.Segment(7200, false)),
                6600, listOf(6000, 7200),
            ),
            progress,
        )
        assertEquals(listOf(at("09:40"), at("10:00"), at("11:55"), at("12:00"), at("12:00").plusSeconds(30)),
            session.boundaries(at("08:00")))
        val ending = session.progress(FollowedCourseStage.ENDING, at("11:55"))
        assertEquals(progress?.segments, ending?.segments)
        assertEquals(progress?.points, ending?.points)
    }

    @Test
    fun `实效日期例外优先并且无外部空档时不制造灰段`() {
        val contiguous = schedule.toMutableList().apply { this[2] = SectionTime("9:40", "10:55") }
        val policy = CourseCalendarPolicy(
            defaultSectionTimes = schedule,
            datedSectionTimes = listOf(DatedSectionTimes(date, date, contiguous)),
            timeZoneId = classroomZone.id,
        )
        val session = classroomSession(4, "12:00", policy = policy)
        assertEquals(FollowedCourseStage.ONGOING, session.stage(at("10:00")))
        assertEquals(FollowedProgress(listOf(FollowedProgress.Segment(14400, false)), 7200, emptyList()),
            session.progress(FollowedCourseStage.ONGOING, at("10:00")))
        assertEquals(emptyList<FollowedCourseBreak>(), classroomSession(4, "12:10").timeline.gaps)
    }

    @Test
    fun `实际午休不展示并以同一课次下午恢复 上午不误进入结束倒计时`() {
        val session = classroomSession(8, "18:00")
        assertEquals(FollowedCourseStage.ALL_DAY, session.stage(at("11:56")))
        assertEquals(at("12:00"), session.anchor(at("11:56")))
        assertEquals(21_870_000L, session.timeoutMillis(at("11:56")))
        assertEquals(240_000L, session.islandTimeoutMillis(at("11:56")))
        assertEquals(7_170_000L, session.timeoutMillis(at("16:01")))
        assertNull(session.stage(at("12:00")))
        assertNull(session.stage(at("13:59")))
        assertEquals(FollowedCourseStage.ALL_DAY, session.stage(at("14:00")))
        assertEquals(at("18:00"), session.anchor(at("14:00")))
        val paused = session.copy(pausedForLunch = true)
        assertFalse(session.canResumeAfterLunch(session, at("14:00")))
        assertFalse(paused.canResumeAfterLunch(session, at("13:59")))
        assertTrue(paused.canResumeAfterLunch(session, at("14:00")))
        assertFalse(paused.canResumeAfterLunch(session, at("18:00")))
        assertEquals(FollowedCourseStage.ENDING, session.stage(at("17:55")))
        assertEquals(listOf(at("12:00"), at("14:00"), at("17:55"), at("18:00"), at("18:00").plusSeconds(30)),
            session.boundaries(at("08:00")))
        assertEquals(FollowedProgress(
            listOf(FollowedProgress.Segment(14400, false), FollowedProgress.Segment(7200, true),
                FollowedProgress.Segment(14400, false)),
            21600, listOf(14400, 21600),
        ), session.progress(FollowedCourseStage.ALL_DAY, at("14:00")))
    }

    @Test
    fun `已关注的变更仅在同日临近时进入缓冲 远期跨天用普通通知`() {
        val occurrence = classroomOccurrence(4, "12:00")
        val session = classroomSession(4, "12:00")
        val moved = occurrence.copy(location = "J2-304")
        assertEquals(FollowedCourseStage.CHANGED_SOON, session.changeStage(moved, at("07:52")))
        assertEquals(FollowedCourseStage.CHANGED_LATER, session.changeStage(moved, at("07:44")))
        assertEquals(FollowedCourseStage.CHANGED_LATER, session.changeStage(moved.copy(actualDate = date.plusDays(1)), at("07:52")))
        val timeOnly = occurrence.copy(startAt = at("08:05"))
        assertEquals(FollowedCourseStage.CHANGED_SOON, session.changeStage(timeOnly, at("07:52")))
        val buffer = session.copy(change = FollowedCourseChange(at("07:52"), "J3-112"))
        assertEquals(FollowedCourseStage.CHANGED_SOON, buffer.stage(at("07:56")))
        assertEquals(FollowedProgress(listOf(FollowedProgress.Segment(480, false)), 240, emptyList()),
            buffer.progress(FollowedCourseStage.CHANGED_SOON, at("07:56")))
        assertEquals(FollowedCourseStage.MULTI_BLOCK, buffer.stage(at("08:00")))
    }

    @Test
    fun `教室和状态栏按码点裁剪保留完整的补充字符`() {
        assertEquals("J2", classroomShortCode("J2-304"))
        assertEquals("𠮷𠮷𠮷", classroomShortCode("𠮷𠮷𠮷𠮷楼"))
        assertEquals("改𠮷𠮷𠮷", FollowedCourseStage.CHANGED_SOON.shortCriticalText("", "", "改𠮷𠮷𠮷𠮷楼"))
        assertEquals("𠮷".repeat(7), FollowedCourseStage.UPCOMING.shortCriticalText("𠮷".repeat(8), "", ""))
    }

    @Test
    fun `OS2 模板只有焦点通知内容且向上取整分钟超时`() {
        val params = parameters(compatible.copy(protocol = 2, islandSupported = false), 61, newSession = true)
        assertEquals(os2.business, params["business"])
        assertEquals(1, params["protocol"])
        assertEquals("上课中", params["ticker"])
        assertEquals(mapOf("type" to 2, "title" to "测试课程", "content" to "上课中 · 10:00 下课"), params["baseInfo"])
        assertEquals(2, params["timeout"])
        assertEquals(false, params["filterWhenNoPermission"])
        assertEquals("reopen", params["reopen"])
        assertNull(params["param_island"])
    }

    @Test
    fun `OS3 模板提供大小岛与本地撤销动作且岛超时单位为秒`() {
        val params = parameters(compatible, 61, newSession = false)
        assertEquals(os3.business, params["business"])
        assertEquals("close", params["reopen"])
        assertEquals(false, params["islandFirstFloat"])
        assertEquals(false, params["enableFloat"])
        val island = params["param_island"] as Map<*, *>
        assertEquals(61, island["islandTimeout"])
        assertEquals(false, island["islandOrder"])
        val big = island["bigIslandArea"] as Map<*, *>
        val small = island["smallIslandArea"] as Map<*, *>
        val left = big["imageTextInfoLeft"] as Map<*, *>
        assertEquals(mapOf("title" to "𠮷战略管"), left["textInfo"])
        assertEquals(mapOf("frontTitle" to "下课", "title" to "10:00"), big["textInfo"])
        assertEquals(mapOf("type" to 1, "pic" to XiaomiFocusTemplate.ICON), small["picInfo"])
        val hint = params["hintInfo"] as Map<*, *>
        assertEquals(mapOf("action" to XiaomiFocusTemplate.STOP), hint["actionInfo"])
        assertNull(template(compatible, 0, false))
    }

    @Test
    fun `OS3 下课倒计时由系统按毫秒锚点渲染并保留左翼`() {
        val timer = XiaomiIslandCountdown(at("11:55"), at("12:00"), at("11:55").plusSeconds(12))
        val params = template(compatible, 288, false, countdown = timer)?.get("param_v2") as Map<*, *>
        val island = params["param_island"] as Map<*, *>
        val big = island["bigIslandArea"] as Map<*, *>
        val digits = big["sameWidthDigitInfo"] as Map<*, *>
        assertEquals("04:48", digits["digit"])
        assertEquals("余", digits["content"])
        assertEquals(mapOf(
            "timerType" to -1,
            "timerWhen" to at("12:00").toEpochMilli(),
            "timerTotal" to 300_000L,
            "timerSystemCurrent" to timer.now.toEpochMilli(),
        ), digits["timerInfo"])
        assertNotNull(big["imageTextInfoLeft"])
        assertNull(big["textInfo"])
    }

    private val date = LocalDate.parse("2026-12-14")
    private val classroomZone = ZoneId.of("Asia/Shanghai")
    private val schedule = listOf(
        SectionTime("08:00", "08:45"), SectionTime("08:55", "09:40"),
        SectionTime("10:00", "10:55"), SectionTime("11:05", "12:00"),
        SectionTime("14:00", "14:45"), SectionTime("14:55", "15:40"),
        SectionTime("16:00", "16:55"), SectionTime("17:05", "18:00"),
    )

    private fun at(time: String): Instant = date.atTime(LocalTime.parse(time)).atZone(classroomZone).toInstant()

    private fun classroomOccurrence(sections: Int, endsAt: String): CourseOccurrence {
        val course = Course(id = 3, semesterId = 4, name = "实训", dayOfWeek = 1, startSection = 1,
            duration = sections, startWeek = 1, endWeek = 16)
        return CourseOccurrence(CourseOccurrenceId(course.id, date), course, date, date, 1, "J3-112", at("08:00"), at(endsAt))
    }

    private fun classroomSession(
        sections: Int,
        endsAt: String,
        policy: CourseCalendarPolicy = CourseCalendarPolicy(timeZoneId = classroomZone.id),
    ): FollowedCourseSession {
        val occurrence = classroomOccurrence(sections, endsAt)
        val start = requireNotNull(occurrence.startAt)
        return FollowedCourseSession("token", start.minusSeconds(900), requireNotNull(occurrence.endAt),
            FollowedOccurrence("profile", occurrence.course.semesterId, date, occurrence.id.stableKey, start, occurrence.location),
            timeline = FollowedCourseTimeline.resolve(occurrence, policy, ZoneId.of("UTC"), schedule))
    }

    private fun parameters(caps: FollowedNotificationCapabilities, seconds: Int, newSession: Boolean): Map<*, *> =
        template(caps, seconds, newSession)?.get("param_v2") as Map<*, *>

    private fun template(
        caps: FollowedNotificationCapabilities,
        seconds: Int,
        newSession: Boolean,
        mode: FollowedTestMode = FollowedTestMode.AUTOMATIC,
        countdown: XiaomiIslandCountdown? = null,
    ) = XiaomiFocusTemplate.build(
        caps, mode, "测试课程", "上课中", "上课中 · 10:00 下课", "结束关注", seconds, newSession,
        XiaomiIslandSummary(" 𠮷战略管理 · 额外信息", if (countdown == null) "下课" else "余", "10:00", countdown),
    )
}
