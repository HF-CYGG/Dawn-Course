package com.dawncourse.benchmark

import android.os.Build
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/** 真点击、无障碍确认与静置结束，使用与 Android Perfetto 同源的 BOOTTIME 时钟。 */
internal data class DawnFirstAction(
    val clickedAt: Long,
    val observedAt: Long?,
    val settledAt: Long,
    val popupWindowTitle: String?,
)

/** 由同一测量迭代的 UI 和 Activity 探针提供，无障碍观察包含查询开销。 */
internal data class DawnStartupObservation(
    val requestedAt: Long,
    val readyAt: Long?,
    val action: DawnFirstAction?,
    val before: BenchmarkSeedClient.ActivityIdentity?,
    val after: BenchmarkSeedClient.ActivityIdentity?,
)

/** 在 AndroidX 当前迭代的 Perfetto 会话内关联时间戳、进程、帧和实际 UI 断言。 */
@OptIn(ExperimentalMetricApi::class)
internal class DawnStartupEvidence(
    private val journey: String,
    private val mode: StartupMode,
    private val snapshotHit: Boolean,
    private val profileMode: String,
) : TraceMetric() {
    private val resultId = Random.nextLong(1, 1L shl 52)
    private val samples = JSONArray()
    var snapshotProtocol: Int = 0
    var observation: DawnStartupObservation? = null

    override fun getMeasurements(captureInfo: CaptureInfo, traceSession: TraceProcessor.Session): List<Measurement> {
        val sample = JSONObject().put("iteration", samples.length() + 1)
        val reason = capture(traceSession, captureInfo.targetPackageName, sample)
        if (reason != null) sample.put("invalidReason", reason)
        samples.put(sample)
        // 使用精确可表示的关联标识，阻断旧侧车文件和新 BenchmarkData 被误配。
        return listOf(Measurement("dawnStartupEvidenceId", resultId.toDouble()))
    }

    /** 空缺使用原因记录，正式报告不会为缺失帧或 section 填写占位耗时。 */
    private fun capture(trace: TraceProcessor.Session, target: String, sample: JSONObject): String? {
        val observed = observation ?: return "no_ui_observation"
        val ready = observed.readyAt ?: return "timetable_content_ready_absent"
        val action = observed.action ?: return "first_action_not_dispatched"
        val actionObserved = action.observedAt ?: return "week_picker_not_observed"
        val current = observed.after ?: return "target_activity_not_resumed"
        val previous = observed.before
        if (mode == StartupMode.WARM && (previous == null || previous.pid != current.pid || previous.generation == current.generation)) {
            return "warm_process_or_activity_mismatch"
        }
        if (mode == StartupMode.HOT && previous != current) return "hot_process_or_activity_mismatch"

        val pid = current.pid
        val upid = trace.query(
            "SELECT upid FROM process WHERE pid = $pid AND name IN ('$target', '${target.takeLast(15)}')"
        ).singleOrNull()?.long("upid") ?: return "trace_target_process_absent_or_ambiguous"

        val origin = if (mode == StartupMode.HOT) {
            observed.requestedAt
        } else {
            trace.query(
                """
                INCLUDE PERFETTO MODULE android.startup.startups;
                SELECT s.ts, s.startup_type
                FROM android_startups s JOIN android_startup_processes p USING (startup_id)
                WHERE s.package = '$target' AND p.upid = $upid
                  AND s.ts BETWEEN ${observed.requestedAt} AND $ready
                """.trimIndent()
            ).singleOrNull()?.takeIf { it.nullableString("startup_type") == mode.name.lowercase() }
                ?.long("ts") ?: return "system_startup_absent_or_wrong_mode"
        }
        if (origin > ready || ready > action.clickedAt || actionObserved !in action.clickedAt..action.settledAt) {
            return "inconsistent_ui_timestamps"
        }
        sample.put("targetPid", pid)
            .put("activityGeneration", current.generation)
            .put("launchOriginNs", origin)
            .put("contentReadyObservedNs", ready)
            .put("firstTapNs", action.clickedAt)
            .put("weekPickerObservedNs", actionObserved)
            .put("firstActionSettledNs", action.settledAt)
        previous?.let { sample.put("previousPid", it.pid).put("previousActivityGeneration", it.generation) }

        val popupTitle = action.popupWindowTitle ?: return "week_picker_window_title_absent"
        val popup = sections(trace, upid, action.clickedAt, action.settledAt, setOf(WEEK_MENU_DRAW))
            .singleOrNull() ?: return "week_picker_draw_absent_or_ambiguous"
        val popupPresented = drawPresentation(trace, upid, popup, popupTitle, action.settledAt)
            ?.takeIf { it.presentedAt != null } ?: return "week_picker_frame_not_presented"
        val popupTime = checkNotNull(popupPresented.presentedAt)
        sample.put("weekPickerFrame", popupPresented.evidence(popup.ts))
        val timings = JSONObject()
            .put("launchToContentReadyObservedMs", (ready - origin).inMillis())
            .put("firstTapToPickerObservedMs", (actionObserved - action.clickedAt).inMillis())
            .put("firstTapToWeekMenuPresentedMs", (popupTime - action.clickedAt).inMillis())
        val mainWindow = "$target/com.dawncourse.app.MainActivity"

        if (mode == StartupMode.HOT) {
            val resume = trace.query(
                """
                INCLUDE PERFETTO MODULE slices.with_context;
                SELECT min(ts) AS ts FROM thread_slice
                WHERE upid = $upid AND tid = $pid AND name = 'activityResume'
                  AND ts BETWEEN $origin AND ${action.clickedAt}
                """.trimIndent()
            ).single().nullableLong("ts") ?: return "return_activity_resume_absent"
            val firstPresent = hotReturnPresentedFrame(trace, upid, mainWindow, resume, action.clickedAt, action.settledAt)
                ?: return "return_presented_frame_absent"
            timings.put("returnRequestToPresentedFrameMs", (firstPresent - origin).inMillis())
            timings.put("returnResumeToPresentedFrameMs", (firstPresent - resume).inMillis())
        } else {
            val spans = sections(trace, upid, origin, action.clickedAt, STARTUP_SECTIONS)
            val live = spans.singleOrNull { it.name == LIVE_DRAW }
                ?: return "live_timetable_draw_absent_or_ambiguous"
            val snapshots = spans.filter { it.name == SNAPSHOT_DRAW }
            if (snapshots.size > 1) return "snapshot_draw_ambiguous"
            val snapshot = snapshots.singleOrNull()
            if (mode == StartupMode.COLD && !snapshotHit && snapshot != null) {
                return "unexpected_snapshot_draw_on_miss"
            }
            val liveFrame = drawPresentation(trace, upid, live, mainWindow, action.settledAt)
                ?: return "live_draw_frame_absent_or_ambiguous"
            sample.put("liveTimetableFrame", liveFrame.evidence(live.ts))
            val snapshotFrame = snapshot?.let { draw ->
                drawPresentation(trace, upid, draw, mainWindow, action.settledAt)
                    ?: return "snapshot_draw_frame_absent_or_ambiguous"
            }
            if (snapshot != null && snapshotFrame != null) {
                sample.put("snapshotTimetableFrame", snapshotFrame.evidence(snapshot.ts))
            }
            val livePresented = liveFrame.presentedAt
            // 同一 MainActivity 帧内的两次 draw 只提交一个 buffer，以实时内容为准。
            val snapshotPresented = snapshotFrame?.takeUnless { it.surfaceToken == liveFrame.surfaceToken }?.presentedAt
            val firstSource = when {
                snapshotPresented != null && (livePresented == null || snapshotPresented < livePresented) -> "snapshot"
                livePresented != null -> "live"
                else -> return "timetable_presented_frame_absent"
            }
            val firstPresented = checkNotNull(if (firstSource == "snapshot") snapshotPresented else livePresented)
            sample.put("snapshotDrew", snapshot != null)
                .put("snapshotPresented", snapshotPresented != null)
                .put("firstTimetableSource", firstSource)
            timings.put("launchToFirstTimetablePresentedMs", (firstPresented - origin).inMillis())
            timings.put("launchToFirstLiveTimetableDrawMs", (live.ts - origin).inMillis())
            livePresented?.let { timings.put("launchToLiveTimetablePresentedMs", (it - origin).inMillis()) }
            snapshotPresented?.let { timings.put("launchToSnapshotTimetablePresentedMs", (it - origin).inMillis()) }
            snapshot?.let { draw ->
                timings.put("launchToFirstSnapshotTimetableDrawMs", (draw.ts - origin).inMillis())
                if (draw.ts <= live.ts) timings.put("snapshotToLiveTimetableDrawMs", (live.ts - draw.ts).inMillis())
            }
            val phases = JSONObject()
            spans.filter { it.name in STARTUP_PHASES }.distinctBy(Section::name).forEach { phase ->
                phases.put(phase.name, JSONObject()
                    .put("launchToStartMs", (phase.ts - origin).inMillis())
                    .put("durationMs", phase.duration.inMillis()))
            }
            sample.put("phases", phases)
            if (journey == ROOM_JOURNEY) {
                val results = spans.filter {
                    it.name == COURSES_QUERY_FIRST_RESULT && !it.isAsync && it.duration > 0 && it.end <= live.ts
                }
                val completedQueries = spans.filter {
                    it.name == COURSES_QUERY && it.isAsync && it.duration > 0 && it.end <= live.ts
                }.mapNotNull { query ->
                    results.singleOrNull { query.end in it.ts..it.end }?.let { query to it }
                }
                val (query, firstResult) = completedQueries.singleOrNull()
                    ?: return "courses_first_result_span_absent_or_ambiguous"
                sample.put("coursesQuery", JSONObject()
                    .put("startNs", query.ts).put("endNs", query.end)
                    .put("resultMarkerStartNs", firstResult.ts).put("resultMarkerEndNs", firstResult.end))
                timings.put("launchToCoursesQueryStartMs", (query.ts - origin).inMillis())
                timings.put("coursesQueryToFirstResultMs", query.duration.inMillis())
                timings.put("launchToCoursesFirstResultMs", (query.end - origin).inMillis())
            }
        }
        sample.put("timings", timings)
        return null
    }

    private fun sections(
        trace: TraceProcessor.Session, upid: Long, from: Long, until: Long, names: Set<String>,
    ): List<Section> = trace.query(
        """
        INCLUDE PERFETTO MODULE slices.with_context;
        SELECT id, name, ts, dur, is_async FROM (
            SELECT id, name, ts, dur, 0 AS is_async FROM thread_slice WHERE upid = $upid
            UNION ALL
            SELECT id, name, ts, dur, 1 AS is_async FROM process_slice WHERE upid = $upid
        )
        WHERE ts >= $from AND ts + dur <= $until AND dur >= 0
          AND name IN (${names.joinToString { "'$it'" }})
        ORDER BY ts, id
        """.trimIndent(),
    ).map { Section(it.long("id"), it.string("name"), it.long("ts"), it.long("dur"), it.long("is_async") == 1L) }.toList()

    /** 从 draw 的父级 doFrame 精确取得 vsync token，再按 token 和窗口选出真实 SurfaceFrame。 */
    private fun drawPresentation(
        trace: TraceProcessor.Session, upid: Long, draw: Section, layerTitle: String, until: Long,
    ): FramePresentation? {
        val frameToken = trace.query(
            """
            INCLUDE PERFETTO MODULE android.frames.timeline;
            SELECT frame.frame_id FROM ancestor_slice(${draw.id}) ancestor
            JOIN android_frames_choreographer_do_frame frame ON frame.id = ancestor.id
            JOIN thread ui ON ui.utid = frame.ui_thread_utid
            WHERE frame.upid = $upid AND ui.is_main_thread AND frame.frame_id > 0
            """.trimIndent()
        ).singleOrNull()?.long("frame_id") ?: return null
        val matches = trace.query(
            """
            $DISPLAY_FRAMES_SQL
            SELECT app.display_frame_token AS display_token, app.layer_name, app.present_type AS app_type,
                   display.present_type AS display_type, display.ts + display.dur AS presented_at
            FROM actual_frame_timeline_slice app LEFT JOIN display USING (display_frame_token)
            WHERE app.upid = $upid AND app.surface_frame_token = $frameToken AND app.dur > 0
              AND ${layerMatches(layerTitle)}
            """.trimIndent()
        ).toList()
        val frame = matches.singleOrNull() ?: return null
        val displayToken = frame.nullableLong("display_token")
        val layerName = frame.string("layer_name")
        if (frame.nullableString("app_type") == "Dropped Frame" || frame.nullableString("display_type") == "Dropped Frame") {
            return FramePresentation(frameToken, displayToken?.takeIf { it > 0 }, layerName, null)
        }
        val presented = frame.nullableLong("presented_at") ?: return null
        if (displayToken == null || displayToken <= 0 || presented !in draw.end..until ||
            frame.nullableString("app_type") !in PRESENT_TYPES || frame.nullableString("display_type") !in PRESENT_TYPES
        ) return null
        return FramePresentation(frameToken, displayToken, layerName, presented)
    }

    /** 热返回复用原 Activity，取 resume 后、点击前该窗口提交的首个实际呈现帧。 */
    private fun hotReturnPresentedFrame(
        trace: TraceProcessor.Session, upid: Long, layerTitle: String, resumedAt: Long, tappedAt: Long, until: Long,
    ): Long? =
        trace.query(
            """
            $DISPLAY_FRAMES_SQL
            SELECT min(display.ts + display.dur) AS presented
            FROM actual_frame_timeline_slice app
            JOIN display USING (display_frame_token)
            WHERE app.upid = $upid AND app.surface_frame_token > 0
              AND app.ts >= $resumedAt AND app.ts < $tappedAt AND app.dur > 0
              AND ${layerMatches(layerTitle)}
              AND display.ts + display.dur BETWEEN app.ts AND $until
              AND app.present_type IN ('Early Present', 'On-time Present', 'Late Present')
              AND display.present_type IN ('Early Present', 'On-time Present', 'Late Present')
            """.trimIndent()
        ).single().nullableLong("presented")

    /** FrameTimeline 可能为窗口标题添加事务前缀和 Surface 编号。 */
    private fun layerMatches(title: String): String = listOf(title, "TX - $title").joinToString(" OR ", "(", ")") { name ->
        val escaped = name.replace("'", "''")
        "(app.layer_name = '$escaped' OR instr(app.layer_name, '$escaped#') = 1)"
    }

    /** 与 AndroidX BenchmarkData 同目录交付。Gradle 会提取 additional test output。 */
    fun write() {
        if (samples.length() == 0) return
        val outputDir = checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")) {
            "Set additionalTestOutputDir so Dawn startup trace evidence is pulled with BenchmarkData"
        }
        File(outputDir, "$journey-DawnStartupEvidence.json").writeText(
            JSONObject()
                .put("schemaVersion", 2)
                .put("evidenceId", resultId)
                .put("journey", journey)
                .put("startupMode", mode.name.lowercase())
                .put("snapshotFixture", if (snapshotHit) "hit" else "miss")
                .put("snapshotProtocolVersion", snapshotProtocol)
                .put("fixtureVersion", 1)
                .put("profileMode", profileMode)
                .put("deviceFingerprint", Build.FINGERPRINT)
                .put("api", Build.VERSION.SDK_INT)
                .put("samples", samples)
                .toString(2)
        )
    }

    private data class FramePresentation(
        val surfaceToken: Long, val displayToken: Long?, val layer: String, val presentedAt: Long?,
    ) {
        fun evidence(drawAt: Long): JSONObject = JSONObject()
            .put("drawNs", drawAt)
            .put("surfaceToken", surfaceToken)
            .put("displayToken", displayToken ?: JSONObject.NULL)
            .put("layer", layer)
            .put("presentedNs", presentedAt ?: JSONObject.NULL)
    }

    private data class Section(val id: Long, val name: String, val ts: Long, val duration: Long, val isAsync: Boolean) {
        val end: Long get() = ts + duration
    }

    private fun Long.inMillis(): Double = this / 1_000_000.0

    private companion object {
        const val SNAPSHOT_DRAW = "Dawn#FirstSnapshotTimetableDraw"
        const val LIVE_DRAW = "Dawn#FirstLiveTimetableDraw"
        const val WEEK_MENU_DRAW = "Dawn#StartupWeekMenuFirstDraw"
        const val COURSES_QUERY = "Dawn#StartupCoursesQuery"
        const val COURSES_QUERY_FIRST_RESULT = "Dawn#StartupCoursesQueryFirstResult"
        const val ROOM_JOURNEY = "roomColdQuery_toTimetableUiState_withSeededLargeDataset"
        val PRESENT_TYPES = setOf("Early Present", "On-time Present", "Late Present")
        // 当前 RC01 的 display 记录使用 NULL；兼容只有 display 而没有 surface 的 0 哨兵。
        val DISPLAY_FRAMES_SQL = """
            WITH display_candidates AS (
                SELECT d.display_frame_token, d.ts, d.dur, d.present_type
                FROM actual_frame_timeline_slice d JOIN process sf USING (upid)
                WHERE sf.name IN ('surfaceflinger', '/system/bin/surfaceflinger')
                  AND d.display_frame_token > 0 AND d.dur > 0 AND d.layer_name IS NULL
                  AND (d.surface_frame_token IS NULL OR d.surface_frame_token = 0)
            ), display AS (
                SELECT display_frame_token, min(ts) AS ts, min(dur) AS dur, min(present_type) AS present_type
                FROM display_candidates GROUP BY display_frame_token HAVING count(*) = 1
            )
        """.trimIndent()
        val STARTUP_PHASES = setOf(
            "Dawn#StartupSnapshotRead", "Dawn#StartupSnapshotProjection", "Dawn#StartupDatabaseReady",
            "Dawn#StartupLiveAggregate", "Dawn#StartupLiveProjection", "Dawn#StartupWeekLayout",
        )
        val STARTUP_SECTIONS = STARTUP_PHASES + setOf(SNAPSHOT_DRAW, LIVE_DRAW, COURSES_QUERY, COURSES_QUERY_FIRST_RESULT)
    }
}
