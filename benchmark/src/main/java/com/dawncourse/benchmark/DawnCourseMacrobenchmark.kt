package com.dawncourse.benchmark

import android.os.SystemClock
import android.os.Trace
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** P0 的可重复 Macrobenchmark 旅程；所有数据均由 benchmark-only Provider 写入。 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class DawnCourseMacrobenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Before
    fun requireDedicatedDevice() = requireIsolatedBenchmarkTarget()

    @Test
    fun coldStart_toToday() = measureStartup("coldStart_toToday", StartupMode.COLD, snapshotHit = true)

    @Test
    fun coldStart_toToday_withBaselineProfile() = measureStartup(
        "coldStart_toToday_withBaselineProfile", StartupMode.COLD, snapshotHit = true,
        compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        profileMode = "require",
    )

    @Test
    fun coldStart_toWeekTimetable() = measureStartup(
        "coldStart_toWeekTimetable", StartupMode.COLD, snapshotHit = true, selectWeek = WEEK_FOR_COLD_START,
    )

    @Test
    fun coldStart_toToday_withoutSnapshot() = measureStartup(
        "coldStart_toToday_withoutSnapshot", StartupMode.COLD, snapshotHit = false,
    )

    @Test
    fun warmStart_toToday() = measureStartup("warmStart_toToday", StartupMode.WARM, snapshotHit = true)

    @Test
    fun hotReturn_toSameActivity() = measureStartup("hotReturn_toSameActivity", StartupMode.HOT, snapshotHit = true)

    @Test
    fun switchWeek_fiveTimes() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.None(),
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            BenchmarkSeedClient.seedCourses()
            startActivityAndWait()
            waitForTimetable()
        }
    ) {
        WEEK_SEQUENCE.forEach { week -> selectWeek(week) }
    }

    @Test
    fun flingCourseGrid_withMoreThanOneHundredCourses() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.None(),
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            BenchmarkSeedClient.seedCourses()
            startActivityAndWait()
            waitForTimetable()
        }
    ) {
        repeat(3) {
            device.swipe(
                device.displayWidth / 2,
                device.displayHeight * 3 / 4,
                device.displayWidth / 2,
                device.displayHeight / 4,
                SWIPE_STEPS
            )
            device.waitForIdle()
        }
    }

    @Test
    fun roomColdQuery_toTimetableUiState_withSeededLargeDataset() = measureStartup(
        "roomColdQuery_toTimetableUiState_withSeededLargeDataset", StartupMode.COLD, snapshotHit = false,
    )

    @Test
    @OptIn(ExperimentalMetricApi::class)
    fun widgetDataBuild_throughProductionRepositoryChain() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(TraceSectionMetric(TRACE_WIDGET_DATA_BUILD)),
        compilationMode = CompilationMode.None(),
        iterations = ITERATIONS,
        setupBlock = {
            BenchmarkSeedClient.seedCourses()
            killProcess()
        }
    ) {
        check(BenchmarkSeedClient.buildWidgetTimeline() >= MINIMUM_COURSE_COUNT) {
            "Widget timeline did not read the seeded course dataset"
        }
    }

    /** 启动、课表就绪与首次用户操作共用一轮 Perfetto 采集。 */
    private fun measureStartup(
        journey: String,
        mode: StartupMode,
        snapshotHit: Boolean,
        compilationMode: CompilationMode = CompilationMode.None(),
        profileMode: String = "none",
        selectWeek: Int? = null,
    ) {
        val evidence = DawnStartupEvidence(journey, mode, snapshotHit, profileMode)
        val metrics = buildList {
            if (mode != StartupMode.HOT) add(StartupTimingMetric())
            add(FrameTimingMetric())
            add(evidence)
        }
        var before: BenchmarkSeedClient.ActivityIdentity? = null
        try {
            benchmarkRule.measureRepeated(
                packageName = TARGET_PACKAGE,
                metrics = metrics,
                compilationMode = compilationMode,
                startupMode = mode,
                iterations = ITERATIONS,
                setupBlock = {
                    // 先结束上轮 MainActivity，避免仍在运行的刷新任务污染本轮夹具。
                    // COLD 的最终停进程及缓存准备仍由 Macrobenchmark 在 setup 之后完成。
                    killProcess()
                    evidence.snapshotProtocol = BenchmarkSeedClient.seedStartup(snapshotHit)
                    if (mode != StartupMode.COLD) {
                        startActivityAndWait()
                        waitForTimetable()
                        before = checkNotNull(BenchmarkSeedClient.resumedActivity())
                    }
                    pressHome()
                    check(device.wait(Until.gone(By.pkg(TARGET_PACKAGE).depth(0)), UI_TIMEOUT_MS)) {
                        "The target did not leave the foreground before the measured launch"
                    }
                },
            ) {
                val requestedAt = SystemClock.elapsedRealtimeNanos()
                Trace.beginSection("DawnBenchmark#RequestLaunch")
                try {
                    startActivityAndWait()
                } finally {
                    Trace.endSection()
                }
                val readyAt = if (device.wait(Until.hasObject(By.res(TIMETABLE_READY_TEST_TAG)), UI_TIMEOUT_MS)) {
                    SystemClock.elapsedRealtimeNanos()
                } else null
                val action = if (readyAt != null) openWeekPicker() else null
                val after = BenchmarkSeedClient.resumedActivity()
                evidence.observation = DawnStartupObservation(requestedAt, readyAt, action, before, after)
                if (selectWeek != null && action?.observedAt != null) selectWeekFromOpenPicker(selectWeek)
            }
        } finally {
            evidence.write()
        }
    }

    /** 首次操作实际点击周次控件，观察弹出层的可访问资源节点。 */
    private fun MacrobenchmarkScope.openWeekPicker(): DawnFirstAction? {
        val options = By.res(WEEK_OPTIONS_TEST_TAG)
        if (device.hasObject(options)) return null
        val switch = device.wait(Until.findObject(By.res(WEEK_SWITCH_TEST_TAG)), UI_TIMEOUT_MS) ?: return null
        val clickedAt = SystemClock.elapsedRealtimeNanos()
        Trace.beginSection("DawnBenchmark#FirstActionOpenWeekPicker")
        return try {
            switch.click()
            val popup = device.wait(Until.findObject(options), UI_TIMEOUT_MS)
            val observedAt = if (popup != null) SystemClock.elapsedRealtimeNanos() else null
            val title = popup?.accessibilityNodeInfo?.window?.title?.toString()
                ?.takeIf(String::isNotBlank) ?: if (popup != null) popupWindowTitle() else null
            if (popup != null) device.waitForIdle()
            DawnFirstAction(clickedAt, observedAt, SystemClock.elapsedRealtimeNanos(), title)
        } finally {
            Trace.endSection()
        }
    }

    /** Compose 使用目标 APK 的本地化弹窗标题作为独立 Window 的名称。 */
    private fun popupWindowTitle(): String? {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val resources = instrumentation.context.packageManager.getResourcesForApplication(TARGET_PACKAGE)
        val title = resources.getIdentifier("default_popup_window_title", "string", TARGET_PACKAGE)
        return if (title != 0) resources.getString(title).takeIf(String::isNotBlank) else null
    }

    private fun MacrobenchmarkScope.waitForTimetable() {
        check(device.wait(Until.hasObject(By.res(TIMETABLE_READY_TEST_TAG)), UI_TIMEOUT_MS)) {
            "Timetable content was not rendered from TimetableUiState.Success"
        }
    }

    private fun MacrobenchmarkScope.selectWeek(week: Int) {
        val weekSwitch = checkNotNull(device.wait(Until.findObject(By.res(WEEK_SWITCH_TEST_TAG)), UI_TIMEOUT_MS)) {
            "Week switch was not available after ${UI_TIMEOUT_MS}ms"
        }
        weekSwitch.click()
        selectWeekFromOpenPicker(week)
    }

    private fun MacrobenchmarkScope.selectWeekFromOpenPicker(week: Int) {
        val weekOptions: UiObject2 = checkNotNull(
            device.wait(Until.findObject(By.res(WEEK_OPTIONS_TEST_TAG)), UI_TIMEOUT_MS)
        ) { "Week options were not available in the picker after ${UI_TIMEOUT_MS}ms" }
        val selector = By.res("$WEEK_OPTION_TEST_TAG_PREFIX$week")
        val weekOption = checkNotNull(
            weekOptions.findObject(selector) ?: weekOptions.scrollUntil(Direction.DOWN, Until.findObject(selector))
        ) { "Week $week was not available in the picker after scrolling its options" }
        weekOption.click()
        device.waitForIdle()
    }

    /**
     * P1 再接入 Profile 安装/切换矩阵；当前仅测量 Require 安装态与 None 对照态。
     */
    @Ignore("P1：待接入真实 Baseline Profile 切换与安装态验证后执行")
    @Test
    fun profileSwitching_isDeferredToP1() = Unit

    private companion object {
        const val TARGET_PACKAGE = BenchmarkSeedClient.TARGET_PACKAGE
        const val WEEK_SWITCH_TEST_TAG = "timetable_week_switch"
        const val WEEK_OPTIONS_TEST_TAG = "timetable_week_options"
        const val WEEK_OPTION_TEST_TAG_PREFIX = "timetable_week_option_"
        const val TIMETABLE_READY_TEST_TAG = "timetable_content_ready"
        const val TRACE_WIDGET_DATA_BUILD = "DawnCourseBenchmark#widgetDataBuild"
        const val UI_TIMEOUT_MS = 10_000L
        // P95/P99 至少应基于 100 次重复；dry-run instrumentation 参数会自动缩减为快速单次。
        const val ITERATIONS = 100
        const val MINIMUM_COURSE_COUNT = 120
        const val SWIPE_STEPS = 12
        const val WEEK_FOR_COLD_START = 3
        val WEEK_SEQUENCE = listOf(1, 2, 3, 4, 5)
    }
}
