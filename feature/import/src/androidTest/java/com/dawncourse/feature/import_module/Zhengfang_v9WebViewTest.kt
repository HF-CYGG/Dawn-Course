package com.dawncourse.feature.import_module

import android.content.Context
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.ZhengfangReviewKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用 App WebView 和本地 HTML，覆盖 DOM 可见性、同页换表和回执作废。 */
@RunWith(AndroidJUnit4::class)
class Zhengfang_v9WebViewTest {
    @Test
    fun extractButtonRouteConsumesHiddenCourseAndInvalidatesRestoredBody() = runBlocking {
        val full = list(TERM_ONE, TERM_ONE, "全学期").replace("</tbody>", """
            <tr class='second-lesson'><td>合成乙</td><td>星期三</td><td>2-4周</td><td>1-2节</td>
                <td>$TERM_ONE</td></tr></tbody>
        """.trimIndent())
        val css = "<style>body.filtered .second-lesson { display: none }</style>"
        withFixture(css + modern(full, weekVisible = false)) { view ->
            val before = extractWithBrowserButton(view)
            assertTrue(before.handled)
            val original = requireNotNull(before.preview)
            assertEquals(2, JSONObject(original.input).getJSONArray("kbList").length())

            evaluateWebViewScript(view, "document.body.classList.add('filtered'); true")
            val blocked = extractWithBrowserButton(view)
            assertTrue(blocked.handled)
            assertEquals("incomplete_schedule", blocked.error)
            assertNull(blocked.preview)
            assertNull(blocked.desktopReview)

            evaluateWebViewScript(view, "document.body.classList.remove('filtered'); true")
            val restored = requireNotNull(extractWithBrowserButton(view).preview)
            assertEquals(original.input, restored.input)
            assertNotEquals(original.revision, restored.revision)
        }
    }

    @Test
    fun modernGroupedTermTableChecksScopeAndSidebarControls() = runBlocking {
        val result = """
            <table id='term-result'>
              <caption id='term-caption'>$TERM_ONE 个人学期课表</caption>
              <thead><tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th><th>学期</th></tr></thead>
              <tbody><tr><td>合成甲</td><td>星期二</td><td>1-5周（单）</td><td>3-4节</td><td>$TERM_ONE</td></tr></tbody>
              <tbody><tr><td>合成乙</td><td>星期二</td><td>2-6周（双）</td><td>3-4节</td><td>$TERM_ONE</td></tr></tbody>
            </table>
        """.trimIndent()
        val sidebar = """
            <aside>
              <div id='announcements'>合成公告</div>
              <input id='fixture-search' type='search' aria-controls='announcements'>
              <nav class='pagination'><button id='fixture-next' aria-controls='announcements'>下一页</button></nav>
            </aside>
        """.trimIndent()
        val panel = "<main id='term-panel'>${modern(result, weekVisible = false)}</main>"
        withFixture(panel + sidebar) { view ->
            val preview = requireNotNull(extractWithBrowserButton(view).preview)
            assertEquals(TERM_ONE, preview.contentTerm)
            val rows = JSONObject(preview.input).getJSONArray("kbList")
            assertEquals(2, rows.length())
            assertEquals("合成甲", rows.getJSONObject(0).getString("kcmc"))
            assertEquals("1,3,5", rows.getJSONObject(0).getString("zcd"))
            assertEquals("合成乙", rows.getJSONObject(1).getString("kcmc"))
            assertEquals("2,4,6", rows.getJSONObject(1).getString("zcd"))
            assertEquals("3,4", rows.getJSONObject(1).getString("jcs"))

            evaluateWebViewScript(view, """
                document.getElementById('fixture-next').setAttribute('aria-controls', 'term-panel'); true
            """.trimIndent())
            val blocked = extractWithBrowserButton(view)
            assertEquals("incomplete_schedule", blocked.error)
            assertNull(blocked.preview)

            evaluateWebViewScript(view, """
                document.getElementById('fixture-next').setAttribute('aria-controls', 'announcements');
                document.getElementById('fixture-search').setAttribute('aria-controls', 'term-panel'); true
            """.trimIndent())
            assertEquals("course_filter_active", extractWithBrowserButton(view).error)

            evaluateWebViewScript(view, """
                document.getElementById('fixture-search').setAttribute('aria-controls', 'announcements');
                document.getElementById('term-caption').append(' 2026-09-14 至 10-12'); true
            """.trimIndent())
            assertEquals("week_scope_unverified", extractWithBrowserButton(view).error)
        }
    }

    @Test
    fun genericLegacyStrictTableDistinguishesSidebarSearch() = runBlocking {
        val url = "$FIXTURE_ORIGIN/jwglxt/kbcx/xskbcxMobile_cxXskbcxIndex.html"
        val html = """
            <div id='xnm'>2026-2027</div><div id='xqm'>第一学期</div>
            <main id='term-panel'><div id='table1'>${list(TERM_ONE, TERM_ONE, "全学期")}</div></main>
            <aside><div id='announcements'>合成公告</div>
              <input id='fixture-search' type='search' aria-controls='announcements'>
            </aside>
        """.trimIndent()
        withFixture(html, url) { view ->
            val preview = requireNotNull(extractWithBrowserButton(view).preview)
            assertEquals(TERM_ONE, preview.contentTerm)

            evaluateWebViewScript(view, """
                document.getElementById('fixture-search').setAttribute('aria-controls', 'term-panel'); true
            """.trimIndent())
            assertEquals("course_filter_active", extractWithBrowserButton(view).error)

            evaluateWebViewScript(view, """
                const search = document.getElementById('fixture-search');
                search.setAttribute('aria-controls', 'announcements'); search.name = 'kcmc'; true
            """.trimIndent())
            assertEquals("course_filter_active", extractWithBrowserButton(view).error)
        }
    }

    @Test
    fun desktopButtonRouteOffersLocalReviewOnlyAfterSameOriginAndResultChecks() = runBlocking {
        val grid = """
            <div id='xnm'>2026-2027</div><div id='xqm'>第一学期</div>
            <table id='kbgrid_table_0'><tbody>
              <tr><td id='result-heading'>$TERM_ONE 个人课表 全学期</td></tr>
              <tr><td id='2-3'><div class='timetable_con'>$TERM_ONE<span class='title'>合成课程</span>
                <span>(3-4节) 2-6周(双)</span></div></td></tr>
            </tbody></table>
        """.trimIndent()
        withFixture(grid, url = DESKTOP_URL) { view ->
            val first = extractWithBrowserButton(view)
            assertTrue(first.handled)
            assertNull(first.preview)
            val review = requireNotNull(first.desktopReview)
            assertEquals(TERM_ONE, review.contentTerm)
            assertEquals("2,4,6", JSONObject(review.input).getJSONArray("kbList").getJSONObject(0).getString("zcd"))
            assertEquals(review, extractWithBrowserButton(view).desktopReview)

            val otherOrigin = importBrowserOriginModeKey("https://other-fixture.invalid")
            val denied = extractWithBrowserButton(view, entryKey = otherOrigin)
            assertTrue(denied.handled)
            assertEquals("entry_mismatch", denied.error)
            assertNull(denied.desktopReview)
            assertEquals("provider_required", extractWithBrowserButton(view, acceptsZhengfang = false).error)

            evaluateWebViewScript(view, """
                document.getElementById('xqm').textContent = '第二学期';
                document.getElementById('result-heading').textContent = '$TERM_TWO 个人课表 全学期';
                true;
            """.trimIndent())
            val stale = extractWithBrowserButton(view)
            assertTrue(stale.handled)
            assertEquals("semester_mismatch", stale.error)
            assertNull(stale.desktopReview)
            assertNull(stale.preview)
            assertEquals(DESKTOP_URL, view.url)
        }
        withFixture(grid, url = DESKTOP_URL.replace("/kbcx/", "/KBCX/")) { view ->
            val denied = extractWithBrowserButton(view)
            assertTrue("已识别的 V9 入口必须消费提取请求", denied.handled)
            assertEquals("entry_mismatch", denied.error)
            assertNull(denied.desktopReview)
            assertNull(denied.preview)
        }
    }

    /** 使用结果区标题证明学期，核对按钮回执及同页切换后的失效。 */
    @Test
    fun desktopPersonalTableOnlyOffersReviewAndInvalidatesOnTermChange() = runBlocking {
        withFixture(desktopPersonalTable(), url = DESKTOP_URL) { view ->
            val extracted = extractWithBrowserButton(view)
            assertTrue(extracted.handled)
            assertNull(extracted.error)
            assertNull(extracted.preview)
            val review = requireNotNull(extracted.desktopReview)
            assertEquals(TERM_ONE, review.contentTerm)

            val projection = JSONObject(review.input)
            assertEquals(setOf("kbList"), projection.keys().asSequence().toSet())
            val courses = projection.getJSONArray("kbList")
            assertEquals(3, courses.length())
            val projectedByName = (0 until courses.length()).associate { index ->
                val course = courses.getJSONObject(index)
                assertEquals(setOf("kcmc", "xqj", "jcs", "zcd", "xm", "cdmc"), course.keys().asSequence().toSet())
                course.getString("kcmc") to listOf(
                    course.getInt("xqj"), course.getString("jcs"), course.getString("zcd"),
                    course.getString("xm"), course.getString("cdmc"),
                )
            }
            assertEquals(
                mapOf(
                    "合成课程甲" to listOf(2, "1,2", "1,3,5", "合成教师甲", "合成楼101"),
                    "合成课程乙" to listOf(2, "1,2", "2,4,6", "合成教师乙", "合成楼202"),
                    "合成课程丙" to listOf(5, "2", "7", "合成教师丙", "合成楼303"),
                ),
                projectedByName,
            )
            assertFalse(review.input.contains("合成学生"))
            assertFalse(review.input.contains("fixture-student-id"))
            assertEquals(review, extractWithBrowserButton(view).desktopReview)

            selectDesktopTerm(view, "12")
            assertDesktopExtractionBlocked(view, "semester_mismatch")
            assertEquals(DESKTOP_URL, view.url)

            selectDesktopTerm(view, "3")
            val restored = requireNotNull(extractWithBrowserButton(view).desktopReview)
            assertEquals(review.contentTerm, restored.contentTerm)
            assertEquals(review.input, restored.input)
            assertNotEquals(review.revision, restored.revision)
        }
    }

    /** 同一格子里仍有可见课程时，隐藏的课段也必须使整表提取失败。 */
    @Test
    fun desktopPersonalTableRejectsPartialReviewWhenOneCourseIsHidden() = runBlocking {
        withFixture(desktopPersonalTable(), url = DESKTOP_URL) { view ->
            val review = requireNotNull(extractWithBrowserButton(view).desktopReview)
            assertEquals(3, JSONObject(review.input).getJSONArray("kbList").length())

            assertEquals("true", evaluateWebViewScript(view, """
                const course = document.querySelector('td[id="2-1"] .timetable_con + .timetable_con');
                course.hidden = true;
                course.getClientRects().length === 0 && course.previousElementSibling.getClientRects().length > 0;
            """.trimIndent()))
            assertDesktopExtractionBlocked(view, "incomplete_schedule")
        }
    }

    @Test
    fun taishanDesktopUsesActiveGridWhenInactivePairedListRenders() = runBlocking {
        val html = desktopSameBodyTableWithOtherCourses()
            .replace("<table id='kbgrid_table_0'", """
                <div class='tab-content'><div id='table1' class='tab-pane active in'>
                  <table id='kbgrid_table_0'
            """.trimIndent())
            .replaceFirst("</table>", """
                </table></div><div id='table2' class='tab-pane'>
                  <table id='kblist_table'><tr><td>仅备用表显示的合成内容</td></tr></table>
                </div></div>
            """.trimIndent())
        val entryKey = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
        withFixture(html, url = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html") { view ->
            val listVisible = evaluateWebViewScript(view, "document.getElementById('kblist_table').getClientRects().length > 0")
            assertEquals("true", listVisible)
            val ready = requireNotNull(extractWithBrowserButton(view, entryKey).desktopReview)
            assertEquals(TERM_ONE, ready.contentTerm)
            val rows = JSONObject(ready.input).getJSONArray("kbList")
            assertEquals(1, rows.length())
            assertEquals("合成网格课程", rows.getJSONObject(0).getString("kcmc"))
            assertEquals("1,2", rows.getJSONObject(0).getString("jcs"))
            assertEquals("1,3,5", rows.getJSONObject(0).getString("zcd"))

            val rejectedChanges = listOf(
                "document.getElementById('table2').classList.add('active'); true",
                """
                    document.getElementById('table2').classList.remove('active');
                    document.body.append(document.getElementById('kblist_table')); true
                """.trimIndent(),
            )
            for (script in rejectedChanges) {
                evaluateWebViewScript(view, script)
                val blocked = extractWithBrowserButton(view, entryKey)
                assertEquals("desktop_unverified", blocked.error)
                assertNull(blocked.desktopReview)
            }
        }
    }

    @Test
    fun desktopSameBodyGridWithOtherCoursesOnlyOffersReviewForScheduledCourses() = runBlocking {
        withFixture(desktopSameBodyTableWithOtherCourses(), url = DESKTOP_URL) { view ->
            val extracted = extractWithBrowserButton(view)
            assertTrue(extracted.handled)
            assertNull(extracted.error)
            assertNull(extracted.preview)
            val review = requireNotNull(extracted.desktopReview)
            assertEquals(ZhengfangReviewKind.DESKTOP, review.reviewKind)
            assertEquals(TERM_ONE, review.contentTerm)

            val projection = JSONObject(review.input)
            assertEquals(setOf("kbList"), projection.keys().asSequence().toSet())
            val courses = projection.getJSONArray("kbList")
            assertEquals(1, courses.length())
            val course = courses.getJSONObject(0)
            assertEquals(setOf("kcmc", "xqj", "jcs", "zcd", "xm", "cdmc"), course.keys().asSequence().toSet())
            assertEquals("合成网格课程", course.getString("kcmc"))
            assertEquals(2, course.getInt("xqj"))
            assertEquals("1,2", course.getString("jcs"))
            assertEquals("1,3,5", course.getString("zcd"))
            assertEquals("合成教师", course.getString("xm"))
            assertEquals("合成教室", course.getString("cdmc"))
        }
    }

    @Test
    fun taishanDirectoryOffersDesktopReviewForSameBodyGrid() = runBlocking {
        val url = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        withFixture(desktopSameBodyTableWithOtherCourses(), url) { view ->
            val adapter = taishanAdapter()
            assertEquals("semester_not_confirmed", captureSchoolSchedule(view, adapter, false, TERM_ONE).errorCode())
            assertEquals("zhengfang_semester_mismatch", captureSchoolSchedule(view, adapter, true, TERM_TWO).errorCode())
            val school = captureSchoolSchedule(view, adapter, true, TERM_ONE).getOrThrow()
            val entryKey = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            val generic = requireNotNull(extractWithBrowserButton(view, entryKey).desktopReview)
            assertEquals(ZhengfangReviewKind.DESKTOP, school.reviewKind)
            assertEquals(SchoolScheduleCapture.Kind.ZHENGFANG_V9, school.kind)
            assertEquals(adapter, school.adapter)
            assertEquals(generic.input, school.input)
            assertEquals(1, JSONObject(school.input).getJSONArray("kbList").length())
            assertEquals("entry_mismatch", extractWithBrowserButton(view).error)
            assertEquals(
                "entry_mismatch",
                captureSchoolSchedule(view, adapter, true, TERM_ONE, sameNavigation = { false }).errorCode(),
            )

            evaluateWebViewScript(view, "document.querySelector('.timetable_con').hidden = true; true")
            assertEquals("incomplete_schedule", captureSchoolSchedule(view, adapter, true, TERM_ONE).errorCode())
            evaluateWebViewScript(view, "document.querySelector('.timetable_con').hidden = false; true")
            val restored = captureSchoolSchedule(view, adapter, true, TERM_ONE).getOrThrow()
            assertEquals(school.input, restored.input)
            assertFalse(school.matchesVisibleResult(restored))
        }
    }

    @Test
    fun taishanMobileTermRequiresReviewAndInvalidatesAfterSelectionRoundTrip() = runBlocking {
        withFixture(taishanLegacyMobileTerm(), TAISHAN_ZHENGFANG_MOBILE_TERM) { view ->
            val adapter = taishanAdapter()
            val entryKey = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            val school = captureSchoolSchedule(view, adapter, true, TERM_ONE).getOrThrow()
            val action = extractWithBrowserButton(view, entryKey)
            val mobile = requireNotNull(action.mobileReview)
            assertNull(action.desktopReview)
            assertNull(action.preview)
            assertEquals(ZhengfangReviewKind.MOBILE, school.reviewKind)
            assertEquals(TERM_ONE, mobile.contentTerm)
            assertEquals(school.input, mobile.input)
            val rows = JSONObject(mobile.input).getJSONArray("kbList")
            assertEquals(2, rows.length())
            assertEquals("1", rows.getJSONObject(0).getString("jcs"))
            assertEquals("3,4", rows.getJSONObject(1).getString("zcd"))
            assertFalse(mobile.input.contains("仅页面保留的合成班级"))
            assertEquals("entry_mismatch", extractWithBrowserButton(view).error)

            // 模拟只更新学期控件，查询尚未更新网格。
            evaluateWebViewScript(view, "document.getElementById('xqm').textContent = '2'; true")
            assertEquals("zhengfang_semester_mismatch", captureSchoolSchedule(view, adapter, true, TERM_ONE).errorCode())
            val schoolWithUnchangedBody = captureSchoolSchedule(view, adapter, true, TERM_TWO).getOrThrow()
            val genericWithUnchangedBody = extractWithBrowserButton(view, entryKey)
            val pending = requireNotNull(genericWithUnchangedBody.mobileReview)
            assertNull(genericWithUnchangedBody.preview)
            assertNull(genericWithUnchangedBody.desktopReview)
            assertEquals(ZhengfangReviewKind.MOBILE, schoolWithUnchangedBody.reviewKind)
            assertEquals(TERM_TWO, pending.contentTerm)
            assertEquals(school.input, schoolWithUnchangedBody.input)
            assertEquals(mobile.input, pending.input)
            assertNotEquals(school.revision, schoolWithUnchangedBody.revision)
            assertNotEquals(mobile.revision, pending.revision)

            evaluateWebViewScript(view, "document.getElementById('xqm').textContent = '1'; true")
            val restored = captureSchoolSchedule(view, adapter, true, TERM_ONE).getOrThrow()
            assertEquals(school.input, restored.input)
            assertFalse(school.matchesVisibleResult(restored))
            val genericRestored = requireNotNull(extractWithBrowserButton(view, entryKey).mobileReview)
            assertEquals(mobile.input, genericRestored.input)
            assertNotEquals(mobile.revision, genericRestored.revision)

            evaluateWebViewScript(view, "document.getElementById('zcview').style.display = 'block'; true")
            assertEquals("week_scope_unverified", captureSchoolSchedule(view, adapter, true, TERM_ONE).errorCode())
        }
    }

    @Test
    fun genericLegacyMobileRequiresVisiblePersonalSemesterAndReview() = runBlocking {
        val url = "$FIXTURE_ORIGIN/jwglxt/kbcx/xskbcxMobile_cxXskbcxIndex.html"
        val css = "<style>.lesson tr:nth-child(2) { display:none }</style>"
        val caption = "<caption id='legacy-caption'>$TERM_ONE 个人学期课表</caption>"
        val html = taishanLegacyMobileTerm().replace("<table id='myTab'>", "<table id='myTab'>$caption")
        withFixture(css + html, url) { view ->
            val action = extractWithBrowserButton(view)
            val review = requireNotNull(action.mobileReview)
            assertNull(action.preview)
            assertNull(action.desktopReview)
            assertFalse(review.queriedModern)
            assertEquals(TERM_ONE, review.contentTerm)
            assertEquals(2, JSONObject(review.input).getJSONArray("kbList").length())
            assertFalse(review.input.contains("仅页面保留的合成班级"))
            assertEquals(review, extractWithBrowserButton(view).mobileReview)

            val otherOrigin = importBrowserOriginModeKey("https://other-fixture.invalid")
            assertEquals("entry_mismatch", extractWithBrowserButton(view, entryKey = otherOrigin).error)
            assertEquals("provider_required", extractWithBrowserButton(view, acceptsZhengfang = false).error)

            evaluateWebViewScript(view, "document.getElementById('xqm').textContent = '2'; true")
            val mismatch = extractWithBrowserButton(view)
            assertEquals("semester_mismatch", mismatch.error)
            assertNull(mismatch.mobileReview)

            evaluateWebViewScript(view, "document.getElementById('xqm').textContent = '1'; true")
            evaluateWebViewScript(view, "document.getElementById('legacy-caption').hidden = true; true")
            val hidden = extractWithBrowserButton(view)
            assertEquals("semester_unverified", hidden.error)
            assertNull(hidden.mobileReview)

            evaluateWebViewScript(view, "document.getElementById('legacy-caption').hidden = false; true")
            val restored = requireNotNull(extractWithBrowserButton(view).mobileReview)
            assertEquals(review.input, restored.input)
            assertNotEquals(review.revision, restored.revision)
        }
    }

    @Test
    fun taishanMobileOverviewRequiresDetailsForTermAndRejectsWeek() = runBlocking {
        withFixture(taishanMobileOverview(), TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) { view ->
            val adapter = taishanAdapter()
            val entryKey = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            assertEquals(TAISHAN_ZHENGFANG_MOBILE_TERM, zhengfangV9MobileDetailsEntry(view.url.orEmpty(), entryKey, null))
            assertEquals("mobile_details_required", extractWithBrowserButton(view, entryKey).error)
            assertEquals("mobile_details_required", captureSchoolSchedule(view, adapter, true, TERM_ONE).errorCode())
            assertEquals(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, view.url)

            evaluateWebViewScript(view, """
                document.querySelector('#tab1 [value="2"]').classList.remove('bg_blue');
                document.querySelector('#tab1 [value="1"]').classList.add('bg_blue');
                document.getElementById('zcview').hidden = false; true
            """.trimIndent())
            assertEquals("week_scope_unverified", extractWithBrowserButton(view, entryKey).error)
            assertEquals("week_scope_unverified", captureSchoolSchedule(view, adapter, true, TERM_ONE).errorCode())
        }
    }

    @Test
    fun taishanModernGenericQueryOnceAndSnapshotRechecksNeverResend() = runBlocking {
        val url = "$TAISHAN_ZHENGFANG_MOBILE_OVERVIEW?fixtureOnly=1"
        withFixture(taishanQueryableMobileTimetable(), url) { view ->
            val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            assertEquals(0, modernRequestCount(view))
            assertEquals("mobile_details_required", extractWithBrowserButton(view, key).error)
            assertEquals(0, modernRequestCount(view))
            val capture = requireNotNull(extractWithBrowserButton(view, key, queryModern = true).mobileReview)
            assertTrue(capture.queriedModern)
            assertEquals(TERM_ONE, capture.contentTerm)
            assertEquals("1,2", JSONObject(capture.input).getJSONArray("kbList").getJSONObject(0).getString("zcd"))
            assertFalse(capture.input.contains("synthetic-do-not-project"))
            repeat(2) {
                assertTrue(matchesZhengfangModernSnapshot(view, capture.contentTerm, capture.revision) { true })
            }
            assertModernRequest(view, "3")
            evaluateWebViewScript(view, """
                (() => {
                  const course = document.querySelector('.course-hasContent');
                  const label = course.firstChild;
                  const original = label.data;
                  label.data = '临时课程';
                  label.data = original;
                  return true;
                })()
            """.trimIndent())
            assertFalse(matchesZhengfangModernSnapshot(view, capture.contentTerm, capture.revision) { true })
            assertEquals(1, modernRequestCount(view))
        }
    }

    @Test
    fun taishanModernSchoolRequiresConfirmedTermAndQueriesSecondTermOnce() = runBlocking {
        withFixture(taishanQueryableMobileTimetable(secondTerm = true), TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) { view ->
            val adapter = taishanAdapter()
            assertEquals("semester_not_confirmed",
                captureSchoolSchedule(view, adapter, false, TERM_TWO, queryModern = true).errorCode())
            assertEquals("zhengfang_semester_mismatch",
                captureSchoolSchedule(view, adapter, true, TERM_ONE, queryModern = true).errorCode())
            assertEquals(0, modernRequestCount(view))
            val capture = captureSchoolSchedule(view, adapter, true, TERM_TWO, queryModern = true).getOrThrow()
            assertTrue(capture.queriedModern)
            assertEquals(ZhengfangReviewKind.MOBILE, capture.reviewKind)
            assertEquals(TERM_TWO, capture.academicTerm)
            val revision = requireNotNull(capture.revision)
            repeat(2) { assertTrue(matchesZhengfangModernSnapshot(view, TERM_TWO, revision) { true }) }
            assertFalse(matchesZhengfangModernSnapshot(view, TERM_TWO, revision) { false })
            assertModernRequest(view, "12")
        }
    }

    @Test
    fun taishanModernWrongEntryAndWeekViewNeverQuery() = runBlocking {
        withFixture(taishanQueryableMobileTimetable(), TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) { view ->
            val foreignKey = importBrowserOriginModeKey(FIXTURE_ORIGIN)
            assertEquals("entry_mismatch", extractWithBrowserButton(view, foreignKey, queryModern = true).error)
            evaluateWebViewScript(view, """document.getElementById('zcview').hidden = false; true""")
            val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            assertEquals("week_scope_unverified", extractWithBrowserButton(view, key, queryModern = true).error)
            assertEquals("week_scope_unverified",
                captureSchoolSchedule(view, taishanAdapter(), true, TERM_ONE, queryModern = true).errorCode())
            assertEquals(0, modernRequestCount(view))
        }
        val foreign = TAISHAN_ZHENGFANG_MOBILE_OVERVIEW.replace(TAISHAN_ZHENGFANG_ORIGIN, FIXTURE_ORIGIN)
        withFixture(taishanQueryableMobileTimetable(), foreign) { view ->
            val extraction = extractWithBrowserButton(view, queryModern = true)
            assertTrue(extraction.handled)
            assertNull(extraction.mobileReview)
            assertEquals("entry_mismatch", captureSchoolSchedule(view, taishanAdapter(), true, TERM_ONE,
                queryModern = true).errorCode())
            assertEquals(0, modernRequestCount(view))
        }
    }

    @Test
    fun taishanModernNavigationInvalidationCancelsAndClearsPendingQuery() = runBlocking {
        withFixture(taishanQueryableMobileTimetable(), TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) { view ->
            evaluateWebViewScript(view, """
                (() => {
                  const reply = window.fetch;
                  window.fixtureAborted = false;
                  window.fetch = async (url, init) => {
                    await reply(url, init);
                    return new Promise((_, reject) => init.signal.addEventListener('abort', () => {
                      window.fixtureAborted = true;
                      reject(new Error('cancelled'));
                    }, {once: true}));
                  };
                  return true;
                })()
            """.trimIndent())
            coroutineScope {
                var ownsNavigation = true
                val attempt = async {
                    val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
                    captureGenericZhengfangPage(view, key, true, { ownsNavigation }, queryModern = true)
                }
                withTimeout(6_000) {
                    while (modernRequestCount(view) == 0) delay(25)
                }
                ownsNavigation = false
                val cancelled = attempt.await() as? ZhengfangMobilePageCapture.NeedsAttention
                assertEquals("entry_mismatch", cancelled?.code)
                assertEquals("true", evaluateWebViewScript(view, "window.fixtureAborted"))
                assertModernRequest(view, "3")
            }
        }
    }

    @Test
    fun taishanModernCompletedReceiptIsClearedWhenDocumentFragmentChangesBeforePoll() = runBlocking {
        val url = TAISHAN_ZHENGFANG_MOBILE_OVERVIEW
        withFixture(taishanQueryableMobileTimetable(), url) { view ->
            evaluateWebViewScript(view, """
                (() => {
                  const define = Object.defineProperty;
                  Object.defineProperty = (object, key, descriptor) => {
                    if (object === window && typeof key === 'string' && key.startsWith('__dawnZf_')) {
                      window.fixtureOriginalAttempt = descriptor.value;
                      let value = null;
                      define(descriptor.value, 'result', {
                        get: () => value,
                        set(next) {
                          value = next;
                          if (next?.kind === 'zhengfang_v9_mobile_review') {
                            window.fixtureCompletedBeforeFragment = true;
                            // replaceState 不触发 hashchange，专门覆盖原生清理片段差异。
                            history.replaceState(null, '', '#changed');
                          }
                        },
                      });
                    }
                    return define(object, key, descriptor);
                  };
                  return true;
                })()
            """.trimIndent())
            val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
            val extraction = extractWithBrowserButton(view, key, queryModern = true)
            assertTrue(extraction.handled)
            assertNull(extraction.mobileReview)
            assertNull(extraction.desktopReview)
            assertNull(extraction.preview)
            assertEquals("true", evaluateWebViewScript(view, "window.fixtureCompletedBeforeFragment"))
            assertEquals("true", evaluateWebViewScript(view, "window.fixtureOriginalAttempt?.result === null"))
            assertEquals("$url#changed", view.url)
            assertModernRequest(view, "3")
        }
    }

    @Test
    fun taishanModernRejectsClosedOrMissingOfficialSwitchWithCoursesPresent() = runBlocking {
        val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
        for (field in listOf("xkkg", "jfckbkg")) {
            for (value in listOf(false, null)) {
                val switches = JSONObject().put("xkkg", true).put("jfckbkg", true)
                if (value == null) switches.remove(field) else switches.put(field, value)
                withFixture(taishanQueryableMobileTimetable(switches = switches), TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) { view ->
                    val result = extractWithBrowserButton(view, key, queryModern = true)
                    assertEquals("mobile_query_failed", result.error)
                    assertNull(result.mobileReview)
                    assertNull(result.preview)
                    assertModernRequest(view, "3")
                }
            }
        }
    }

    @Test
    fun taishanLegacyBlankProbeKeepsRenderedOldTimetable() = runBlocking {
        withFixture("", TAISHAN_ZHENGFANG_MOBILE_TERM) { view ->
            assertTrue(isZhengfangLegacyDocumentBlank(view))
        }
        withFixture(taishanLegacyMobileTerm(), TAISHAN_ZHENGFANG_MOBILE_TERM) { view ->
            assertFalse(isZhengfangLegacyDocumentBlank(view))
        }
    }

    @Test
    fun desktopExternalPressedModeTextRoundTripInvalidatesEarlierReceipt() = runBlocking {
        // 模式按钮独立于结果区。只改文字，避免事件或属性变化掩盖回执失效遗漏。
        val mode = "<button id='fixture-view-mode' type='button' aria-pressed='true'>学期课表</button>"
        withFixture(desktopPersonalTable() + mode, url = DESKTOP_URL) { view ->
            val original = requireNotNull(extractWithBrowserButton(view).desktopReview)
            assertEquals(original, extractWithBrowserButton(view).desktopReview)

            evaluateWebViewScript(view, "document.getElementById('fixture-view-mode').textContent = '周视图'; true")
            assertDesktopExtractionBlocked(view, "week_scope_unverified")
            evaluateWebViewScript(view, "document.getElementById('fixture-view-mode').textContent = '学期课表'; true")

            assertEquals(DESKTOP_URL, view.url)
            val restored = requireNotNull(extractWithBrowserButton(view).desktopReview)
            assertEquals(original.copy(revision = restored.revision), restored)
            assertNotEquals(original.revision, restored.revision)
        }
    }

    @Test
    fun termTabNeedsUpdatedBodyAfterWeekPickerHides() = runBlocking {
        withFixture(modern(list(TERM_ONE, TERM_ONE, "本周"), weekVisible = true)) { view ->
            assertEquals("week_scope_unverified", reason(view))
            evaluateWebViewScript(view, "document.getElementById('zcview').hidden = true; true")
            assertEquals("week_scope_unverified", reason(view))

            evaluateWebViewScript(view, "document.getElementById('xqm').textContent = '第二学期'; true")
            replaceResult(view, list(TERM_TWO, TERM_ONE, "全学期"))
            assertEquals("semester_mismatch", reason(view))
            replaceResult(view, list(TERM_TWO, TERM_TWO, "全学期"))
            val reply = captureZhengfangMobilePage(view) { true } as ZhengfangMobilePageCapture.Ready
            assertEquals(TERM_TWO, reply.contentTerm)
            val item = JSONObject(reply.input).getJSONArray("kbList").getJSONObject(0)
            assertEquals("示例课程", item.getString("kcmc"))
            assertEquals("2,4,6", item.getString("zcd"))
            assertFalse(reply.input.contains("仅页面控件内的测试字样"))

            val newer = JSONObject.quote(list(TERM_ONE, TERM_ONE, "全学期"))
            val url = view.url
            evaluateWebViewScript(view, """
                setTimeout(() => {
                    document.getElementById('xqm').textContent = '第一学期';
                    document.getElementById('coursesTable').innerHTML = $newer;
                }, 60); true
            """.trimIndent())
            withTimeout(3_000) {
                while (captureZhengfangMobilePage(view) { view.url == url } == reply) delay(50)
            }
            assertEquals(url, view.url)
            assertNotEquals(reply, captureZhengfangMobilePage(view) { true })
        }
    }

    @Test
    fun staleCallbackAndOtherPageKindsCannotPublish() = runBlocking {
        withFixture(modern(list(TERM_ONE, TERM_ONE, "全学期"), weekVisible = false)) { view ->
            var validityChecks = 0
            assertEquals("entry_mismatch", reason(view) { ++validityChecks <= 2 })
            assertEquals(3, validityChecks)
            replaceResult(view, "<input type='password'>")
            assertEquals("login_required", reason(view))
            replaceResult(view, list(TERM_ONE, TERM_ONE, "全学期", "专业课表"))
            assertEquals("unrecognized_page", reason(view))
            replaceResult(view, "<div role='grid'>示例课表卡片</div>")
            assertEquals("unrecognized_page", reason(view))
            replaceResult(view, "")
            assertEquals("schedule_pending", reason(view))
        }
    }

    @Test
    fun identicalBodyAfterControlsChangedStillInvalidatesEarlierReceipt() = runBlocking {
        val full = list(TERM_ONE, TERM_ONE, "全学期")
        withFixture(modern(full, weekVisible = false)) { view ->
            val before = captureZhengfangMobilePage(view) { true } as ZhengfangMobilePageCapture.Ready
            evaluateWebViewScript(view, """
                const picker = document.getElementById('zcview');
                picker.hidden = false;
                picker.hidden = true;
                true;
            """.trimIndent())
            val after = captureZhengfangMobilePage(view) { true } as ZhengfangMobilePageCapture.Ready
            assertEquals(before.input, after.input)
            assertEquals(before.contentTerm, after.contentTerm)
            assertNotEquals(before.revision, after.revision)
            assertEquals(after, captureZhengfangMobilePage(view) { true })
        }
    }

    @Test
    fun legacyWeekSelectionOnlyVetoes() = runBlocking {
        val html = """
            <div id='xnm'>2026-2027</div><div id='xqm'>第一学期</div>
            <div><label>周课表</label><input id='week' type='radio' name='radio1' checked></div>
            <div><label>学期课表</label><input id='term' type='radio' name='radio1'></div>
            <div id='table1'></div>
        """.trimIndent()
        withFixture(html) { view ->
            assertEquals("week_scope_unverified", reason(view))
            evaluateWebViewScript(view, "document.getElementById('term').checked = true; true")
            assertEquals("schedule_pending", reason(view))
        }
    }

    @Test
    fun legacyFilterWithoutResponseProofVetoesEvenAfterClear() = runBlocking {
        val html = """
            <div id='xnm'>2026-2027</div><div id='xqm'>第一学期</div>
            <input id='kcmc' type='text' value='示例筛选'>
            <div id='table1'>${list(TERM_ONE, TERM_ONE, "全学期")}</div>
        """.trimIndent()
        withFixture(html) { view ->
            assertEquals("course_filter_active", reason(view))
            evaluateWebViewScript(view, "document.getElementById('kcmc').value = ''; true")
            assertEquals("course_filter_active", reason(view))
            assertEquals("course_filter_active", reason(view))
        }
    }

    private suspend fun reason(view: WebView, isCurrent: () -> Boolean = { true }): String {
        val result = captureZhengfangMobilePage(view, isCurrent = isCurrent)
        return (result as? ZhengfangMobilePageCapture.NeedsAttention)?.code
            ?: throw AssertionError("预期采集提示，实际收到 ${result.javaClass.simpleName}")
    }

    private suspend fun replaceResult(view: WebView, html: String) {
        evaluateWebViewScript(view, "document.getElementById('coursesTable').innerHTML = ${JSONObject.quote(html)}; true")
    }

    private fun modern(result: String, weekVisible: Boolean): String = """
        <div id='tab1'><a class='weui_navbar_item' value='1'>周课表</a>
        <a class='weui_navbar_item' value='2'>学期课表</a></div>
        <form id='zcview' ${if (weekVisible) "" else "hidden"}>周次</form>
        <div id='xnm'>2026-2027</div><div id='xqm'>第一学期</div>
        <div id='coursesTable'>$result</div><div id='app'>仅页面控件内的测试字样</div>
    """.trimIndent()

    private fun list(headingTerm: String, rowTerm: String, scope: String, owner: String = "个人课表"): String = """
        <table><tbody><tr><td colspan='5'>$headingTerm $owner $scope</td></tr>
        <tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th><th>学期</th></tr>
        <tr><td>示例课程</td><td>星期二</td><td>2-6周（双）</td><td>3-4节</td><td>$rowTerm</td></tr></tbody></table>
    """.trimIndent()

    /** 模拟电脑版渲染结果，学期只出现在同一网格的表头。 */
    private fun desktopPersonalTable(): String = """
        <style>.glyphicon { display: inline-block; width: 1em; height: 1em; }</style>
        <h1>个人课表查询</h1>
        <label for='xnm'>学年</label><select id='xnm' name='xnm'>
          <option value='2026' selected>2026-2027</option><option value='2025'>2025-2026</option>
        </select>
        <label for='xqm'>学期</label><select id='xqm' name='xqm'>
          <option value='3' selected>1</option><option value='12'>2</option>
        </select>
        <input type='hidden' name='xh' value='fixture-student-id'>
        <button type='button' aria-pressed='true'>表格模式</button>
        <table id='kbgrid_table_0' class='table table-bordered'>
          <thead>
            <tr><th colspan='9'>2026-2027学年第1学期 合成学生的课表</th></tr>
            <tr><td colspan='9'><span>图例</span> <span>必修</span> <span>选修</span></td></tr>
            <tr><th>时间</th><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th>
              <th>星期五</th><th>星期六</th><th>星期日</th></tr>
          </thead>
          <tbody>
            <tr><th rowspan='2'>上午</th><th>1</th><td id='1-1'>&nbsp;</td><td id='2-1' class='td_wrap'>
              ${desktopCourse("合成课程甲", "(1-2节) 1-5周(单)", "合成教师甲", "合成楼101")}
              ${desktopCourse("合成课程乙", "(1-2节) 2-6周(双)", "合成教师乙", "合成楼202")}
              </td><td id='3-1'></td><td id='4-1'></td><td id='5-1'></td><td id='6-1'></td><td id='7-1'></td></tr>
            <tr><th>2</th><td id='1-2'></td><td id='2-2'></td><td id='3-2'></td><td id='4-2'></td>
              <td id='5-2' class='td_wrap'>${desktopCourse("合成课程丙", "(2节) 7周", "合成教师丙", "合成楼303")}</td>
              <td id='6-2'></td><td id='7-2'></td></tr>
          </tbody>
        </table>
    """.trimIndent()

    private fun desktopCourse(name: String, timing: String, teacher: String, room: String): String = """
        <div class='timetable_con text-left'>
          <div class='title'><font>$name</font></div>
          <p><span class='glyphicon glyphicon-time' title='节/周'></span><font>$timing</font></p>
          <p><span class='glyphicon glyphicon-map-marker' title='上课地点'></span><font>$room</font></p>
          <p><span class='glyphicon glyphicon-user' title='教师'></span><font>$teacher</font></p>
        </div>
    """.trimIndent()

    /** 模拟表头、排课网格和无排课坐标的其它课程共用同一个表体的布局。 */
    private fun desktopSameBodyTableWithOtherCourses(): String = """
        <style>.glyphicon { display: inline-block; width: 1em; height: 1em; }</style>
        <div>
          <select id='xnm' name='xnm' class='chosen-select' hidden>
            <option value='2026' selected>2026-2027</option>
          </select>
          <div id='xnm_chosen' class='chosen-container chosen-container-single'>
            <a class='chosen-single'><span>2026-2027</span></a>
          </div>
        </div>
        <div>
          <select id='xqm' name='xqm' class='chosen-select' hidden>
            <option value='3' selected>1</option>
          </select>
          <div id='xqm_chosen' class='chosen-container chosen-container-single'>
            <a class='chosen-single'><span>1</span></a>
          </div>
        </div>
        <table id='kbgrid_table_0' class='table table-hover table-bordered text-center timetable1'>
          <tbody>
            <tr><td colspan='9'>
              <div class='timetable_title'>
                <h6 class='pull-left'>2026-2027学年第1学期</h6>示例同学的课表<h6 class='pull-right'>学号：fixture-only</h6>
              </div>
            </td></tr>
            <tr>
              <td><span class='time'>时间段</span></td><td><span class='time'>节次</span></td>
              <td>星期一</td><td>星期二</td><td>星期三</td><td>星期四</td>
              <td>星期五</td><td>星期六</td><td>星期日</td>
            </tr>
            <tr>
              <td rowspan='2'><span class='time'>上午</span></td><td><span class='festival'>1</span></td>
              <td id='1-1' class='td_wrap'></td>
              <td id='2-1' rowspan='2' class='td_wrap'>
                <div class='timetable_con text-left'>
                  <span class='title'><font>合成网格课程</font></span>
                  <p>
                    <span title='节/周'><font><span class='glyphicon glyphicon-time'></span></font></span>
                    <font>(1-2节) 1-5周(单)</font>
                  </p>
                  <p>
                    <span title='上课地点'><font><span class='glyphicon glyphicon-map-marker'></span></font></span>
                    <font>合成教室</font>
                  </p>
                  <p>
                    <span title='教师 '><font><span class='glyphicon glyphicon-user'></span></font></span>
                    <font>合成教师</font>
                  </p>
                </div>
              </td>
              <td id='3-1'></td><td id='4-1'></td><td id='5-1'></td><td id='6-1'></td><td id='7-1'></td>
            </tr>
            <tr>
              <td><span class='festival'>2</span></td>
              <td id='1-2'></td><td id='3-2'></td><td id='4-2'></td><td id='5-2'></td><td id='6-2'></td><td id='7-2'></td>
            </tr>
            <tr><td colspan='9'><div class='timetable_title'>
              <span class='red'>其它课程：</span>
              <span>合成未排课程甲（6周）/3-8周/时间待定；合成未排课程乙（4周）/9-12周/时间待定</span><br>
            </div></td></tr>
          </tbody>
        </table>
    """.trimIndent()

    private fun taishanLegacyMobileTerm(): String {
        val headings = "一二三四五六日".map { "<td>周$it</td>" }.joinToString("")
        val rows = (1..10).joinToString("") { section ->
            val hour = (section + 7).toString().padStart(2, '0')
            val slots = (1..7).joinToString("") { day ->
                val lesson = when {
                    section == 1 && day == 2 -> taishanLesson("合成甲", "1-2周")
                    section == 3 && day == 5 -> taishanLesson("合成乙", "3-4周")
                    else -> ""
                }
                "<td id='td_$day-$section' data='$section'>$lesson</td>"
            }
            "<tr><td>$section<br>$hour:00:00</td>$slots</tr>"
        }
        return """
            <style>#myTab td { min-width: 1.5em; height: 1em; }</style>
            <div>
              <div id='dx-block'><div>合成课表</div><form id='zcview' style='display:none'><span id='zs'>1</span></form></div>
              <div id='cx-block' style='display:none'>
                <div id='xnm'>2026-2027</div><div id='xqm'>1</div>
                <label>周次课表</label><input type='radio' name='radio1' value='1' checked>
                <label>学期课表</label><input type='radio' name='radio1' value='2'>
              </div>
              <div id='table1'></div>
              <div class='sccon'><div class='kbsec'>
                <table id='myTab'><tbody id='table_tb'><tr><td></td>$headings</tr>$rows</tbody></table>
              </div></div>
            </div>
        """.trimIndent()
    }

    private fun taishanLesson(name: String, weeks: String): String =
        listOf(name, "仅页面保留的合成班级", "示例室", "示例教师", weeks).joinToString(
            separator = "", prefix = "<div class='lesson'><table><tbody>", postfix = "</tbody></table></div>",
        ) { "<tr><td><p class='weui-grid__label'>$it</p></td></tr>" }

    private fun taishanMobileOverview(): String = """
        <div id='app'>
          <div id='tab1'><span class='weui_navbar_item' value='1'>周课表</span>
            <span class='weui_navbar_item bg_blue' value='2'>学期课表</span></div>
          <form id='zcview' hidden><span id='zs'>1</span></form>
          <div id='coursesTable'><div class='Courses-content'><span class='course-hasContent'>示例课</span></div></div>
        </div>
    """.trimIndent()

    /** 在禁网 HTTPS 合成文档上记录请求形状。随包采集器仍由原生实际加载和轮询。 */
    private fun taishanQueryableMobileTimetable(
        secondTerm: Boolean = false,
        switches: JSONObject = JSONObject().put("xkkg", true).put("jfckbkg", true),
    ): String {
        val part = if (secondTerm) "2" else "1"
        val code = if (secondTerm) "12" else "3"
        val days = "一二三四五六日".map { "<span>周$it</span>" }.joinToString("")
        val stages = (1..10).joinToString("") { stage ->
            val cells = (1..7).joinToString("") { day ->
                val block = if (day == 1 && stage == 1) {
                    "<span class='course-hasContent' data-qsj='1' data-k-index='0'>示例课<br>示例室</span>"
                } else ""
                "<li>$block</li>"
            }
            "<ul class='stage_$stage'>$cells</ul>"
        }
        return taishanMobileOverview().replace(
            "<div class='Courses-content'><span class='course-hasContent'>示例课</span></div>",
            "<div id='courseWrapper'><div class='Courses-head'>$days</div><div class='Courses-content'>$stages</div></div>",
        ) + """
            <style>.Courses-content li { min-height: 12px; }</style>
            <div id='cx-block' hidden><div id='xnm'>2026</div><div id='xqm'>$part</div></div>
            <script>
              window.fixtureRequests = [];
              window.fetch = async (url, init) => {
                window.fixtureRequests.push([url, init.method, init.mode, init.credentials, init.redirect, init.body.toString()]);
                const response = new Response(JSON.stringify({
                  ...$switches,
                  xsxx: {XNM:'2026', XQM:'$code', XH:'synthetic-do-not-project'},
                  kbList: [{kcmc:'示例课', xqj:'1', jcs:'1-2', zcd:'1-2周', cdmc:'示例室', xm:'示例教师'}]
                }), {headers: {'Content-Type': 'application/json'}});
                Object.defineProperty(response, 'url', {value: url});
                return response;
              };
            </script>
        """.trimIndent()
    }

    private suspend fun modernRequestCount(view: WebView): Int =
        evaluateWebViewScript(view, "window.fixtureRequests.length").toInt()

    private suspend fun assertModernRequest(view: WebView, termCode: String) {
        val calls = JSONArray(evaluateWebViewScript(view, "window.fixtureRequests"))
        assertEquals(1, calls.length())
        val request = calls.getJSONArray(0)
        assertEquals("https://jw.tskjxy.edu.cn/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151", request.getString(0))
        assertEquals("POST", request.getString(1))
        assertEquals("same-origin", request.getString(2))
        assertEquals("same-origin", request.getString(3))
        assertEquals("error", request.getString(4))
        assertEquals("xnm=2026&xqm=$termCode&kzlx=ck&xsdm=&kclbdm=&kclxdm=", request.getString(5))
        assertEquals("0", evaluateWebViewScript(view, "Object.getOwnPropertyNames(window).filter(k => k.startsWith('__dawnZf_')).length"))
    }

    /** 官网地址只用于触发生产白名单，整个主文档由本地拦截器提供。 */
    private fun taishanAdapter() = SchoolCatalogAdapter(
        id = "tskjxy-web", schoolId = "taishan-university-of-science-and-technology", name = "合成适配项",
        studentType = "undergraduate", campus = null, provider = "zhengfang", loginUrl = "$TAISHAN_ZHENGFANG_ORIGIN/",
        loginOrigins = listOf(TAISHAN_ZHENGFANG_ORIGIN), captureOrigins = listOf(TAISHAN_ZHENGFANG_ORIGIN),
        capturePathPrefixes = listOf("/kbcx/", "/jwglxt/kbcx/"), mode = SchoolCatalogMode.WEB,
        status = SchoolCatalogStatus.TRIAL, evidenceUrl = null, entryCheckedOn = null, parserCheckedOn = null,
    )

    private fun Result<SchoolScheduleCapture>.errorCode(): String? =
        (exceptionOrNull() as? SchoolCatalogImportException)?.errorCode

    private suspend fun selectDesktopTerm(view: WebView, value: String) {
        val selected = JSONObject.quote(value)
        assertEquals("true", evaluateWebViewScript(view, """(() => {
            const term = document.getElementById('xqm');
            term.value = $selected;
            term.dispatchEvent(new Event('change', { bubbles: true }));
            return term.value === $selected;
        })()""".trimIndent()))
    }

    private suspend fun assertDesktopExtractionBlocked(view: WebView, reason: String) {
        val blocked = extractWithBrowserButton(view)
        assertTrue(blocked.handled)
        assertEquals(reason, blocked.error)
        assertNull(blocked.desktopReview)
        assertNull(blocked.preview)
    }

    /** 走提取按钮使用的实际路由，记录被调用的界面动作。 */
    private suspend fun extractWithBrowserButton(
        view: WebView,
        entryKey: String? = importBrowserOriginModeKey(FIXTURE_ORIGIN),
        acceptsZhengfang: Boolean = true,
        queryModern: Boolean = false,
    ): ExtractionAction {
        val url = view.url
        val isCurrent = { view.url == url }
        var error: String? = null
        var desktopReview: ZhengfangMobilePageCapture.Ready? = null
        var mobileReview: ZhengfangMobilePageCapture.Ready? = null
        var preview: ZhengfangMobilePageCapture.Ready? = null
        val handled = handleZhengfangWebExtract(
            read = { captureGenericZhengfangPage(view, entryKey, acceptsZhengfang, isCurrent, queryModern = queryModern) },
            isCurrent = isCurrent,
            onBlocked = { error = it.code },
            onReview = {
                when (it.reviewKind) {
                    ZhengfangReviewKind.DESKTOP -> desktopReview = it
                    ZhengfangReviewKind.MOBILE -> mobileReview = it
                    null -> throw AssertionError("复核必须有类型")
                }
            },
            onLocalPreview = { preview = it },
        )
        return ExtractionAction(handled, error, desktopReview, preview, mobileReview)
    }

    private data class ExtractionAction(
        val handled: Boolean,
        val error: String?,
        val desktopReview: ZhengfangMobilePageCapture.Ready?,
        val preview: ZhengfangMobilePageCapture.Ready?,
        val mobileReview: ZhengfangMobilePageCapture.Ready?,
    )

    private suspend fun withFixture(
        body: String,
        url: String = FIXTURE_URL,
        check: suspend (WebView) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loaded = CompletableDeferred<Unit>()
        val html = "<!doctype html><meta charset='utf-8'><body id='zhengfang-v9-fixture'>$body</body>"
        val view = WebView(context).apply {
            layout(0, 0, 900, 700)
            settings.javaScriptEnabled = true
            settings.blockNetworkLoads = true
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                    // 合成 HTTPS 主帧由本地响应提供。其余请求也在此终止，避免回退到网络。
                    if (request?.isForMainFrame == true && request.method == "GET" && request.url.toString() == url) {
                        return WebResourceResponse(
                            "text/html", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"), html.byteInputStream(),
                        )
                    }
                    return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), "".byteInputStream())
                }

                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    if (finishedUrl == url) loaded.complete(Unit)
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true && request.url.toString() == url) {
                        loaded.completeExceptionally(AssertionError("夹具主帧加载失败，WebView 错误码 ${error?.errorCode}"))
                    }
                }
            }
        }
        try {
            view.loadUrl(url)
            val finished = withTimeoutOrNull(5_000) { loaded.await() }
            assertNotNull("等待合成 HTTPS 主文档完成，当前 WebView.url=${view.url}", finished)
            assertEquals("原生 WebView 的当前地址", url, view.url)
            val document = JSONObject(
                evaluateWebViewScript(view, """
                    ({ url: location.href, origin: location.origin, mainFrame: window === window.top,
                       fixtureVisible: document.body?.id === 'zhengfang-v9-fixture' &&
                           document.body.getClientRects().length > 0 })
                """.trimIndent()),
            )
            assertEquals("脚本文档地址", url, document.getString("url"))
            assertEquals("脚本文档来源", SchoolCatalogUrls.httpsOrigin(url), document.getString("origin"))
            assertTrue("脚本运行于主帧", document.getBoolean("mainFrame"))
            assertTrue("合成文档正文可见", document.getBoolean("fixtureVisible"))
            check(view)
        } finally {
            view.destroy()
        }
    }

    private companion object {
        const val FIXTURE_ORIGIN = "https://dawn-zhengfang-v9.invalid"
        const val FIXTURE_URL = "$FIXTURE_ORIGIN/jwglxt/kbcx/fixture.html"
        const val DESKTOP_URL = "$FIXTURE_ORIGIN/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        const val TERM_ONE = "2026-2027-1"
        const val TERM_TWO = "2026-2027-2"
    }
}
