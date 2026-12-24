package com.dawncourse.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupSnapshotRootContractTest {
    @Test
    fun `MainActivity delegates all startup gates to the unified policy`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()

        assertTrue(source.contains("DatabaseStartupUiPolicy.decide"))
        assertTrue(source.contains("is DatabaseStartupUiDecision.Snapshot"))
        assertTrue(source.contains("preparationDecision.createDatabaseViewModels"))
        assertTrue(source.contains("DatabaseStartupUiDecision.LiveRoot ->"))
        assertTrue(source.contains("is DatabaseStartupUiDecision.Recovery"))
        assertTrue(source.contains("StartupTimetableContent"))
        assertFalse(source.contains("databaseState is DatabaseRuntimeState.Starting"))
    }

    @Test
    fun `MainActivity creates first database ViewModel under runtime guard and uses current state for rendering`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val creation = source.substring(
            source.indexOf("val databaseViewModel ="),
            source.indexOf("val liveUiState ="),
        )
        val finalDecision = source.substring(
            source.indexOf("val dataDecision = DatabaseStartupUiPolicy.decide("),
            source.indexOf("var automaticRecoveryRestartAttempted"),
        )

        assertTrue(creation.contains("databaseStartupRuntime.runWhileReady"))
        assertTrue(creation.contains("ViewModelProvider(this@MainActivity)[MainViewModel::class.java]"))
        assertTrue(finalDecision.contains("databaseState = databaseStartupRuntime.state.value"))
        assertTrue(finalDecision.contains("(liveUiState as? MainUiState.Success)?.timetable != null"))
    }

    @Test
    fun `live success refreshes the complete snapshot after root replacement`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()

        val effect = source.substringAfter("LaunchedEffect(viewModel, liveRootDrawn)")
            .substringBefore("// 监听设置变化")
        assertTrue(effect.contains("if (!liveRootDrawn) return@LaunchedEffect"))
        assertTrue(effect.contains("lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)"))
        assertTrue(effect.contains("combine(viewModel.uiState, startupSnapshotRuntime.scheduleMutationRevision)"))
        assertTrue(effect.contains("viewModel.refreshStartupSnapshot(state)"))
    }

    @Test
    fun `快照投影完成后才提交渲染决策并放行系统 Splash`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val projectedSnapshot = source.substringAfter("private val projectedSnapshot")
            .substringBefore("override fun onNewIntent")
        assertTrue(projectedSnapshot.contains("withContext(Dispatchers.Default)"))
        assertTrue(projectedSnapshot.contains("toStartupTimetablePresentation("))
        assertTrue(source.contains("it === startupSnapshotRuntime.state.value"))
        assertTrue(source.contains("StartupTimetableWallpaper("))
        assertTrue(source.contains("decision = dataDecision"))
        assertTrue(source.contains("SideEffect { keepStartupSplash = keepSplash }"))
    }

    @Test
    fun `普通启动携带无关参数时仍准备壁纸，只有路由信号跳过`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val gate = source.substringAfter("val startsAtTimetable =").substringBefore("val currentVersionCode")

        assertTrue(gate.contains("savedInstanceState == null"))
        assertTrue(gate.contains("Intent.ACTION_MAIN"))
        assertTrue(gate.contains("intent.data == null"))
        assertTrue(gate.contains("!intent.hasExplicitNavigationDestination()"))
        assertFalse(gate.contains("intent.extras"))
        assertTrue(source.contains("getIntArrayExtra(\"android-support-nav:controller:deepLinkIds\")"))
    }

    @Test
    fun `保留快照背景时子树使用该帧提交的课表设置和主题`() {
        val helper = File("src/main/java/com/dawncourse/app/StartupTimetableWallpaper.kt").readText()
        val previousFrame = helper.substringAfter("if (display.usePreviousFrame").substringBefore(
            "content(root, display.keepSplash, frame.takeUnless",
        )
        assertTrue(previousFrame.contains("LocalAppSettings provides previous.settings"))
        assertTrue(previousFrame.contains("MaterialTheme(colorScheme = previous.colors, typography = previous.typography)"))
        assertTrue(previousFrame.contains("content(root, display.keepSplash, previous.frame, onLiveDrawn)"))
        assertTrue(helper.contains("root, settings, colors, typography, contrastColor, viewport, frame"))
    }

    @Test
    fun `snapshot branch cannot create a live graph entry point`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val snapshotStart = source.indexOf("is DatabaseStartupUiDecision.Snapshot ->")
        val liveStart = source.indexOf("DatabaseStartupUiDecision.LiveRoot ->")

        assertTrue("snapshot branch must exist", snapshotStart >= 0)
        assertTrue("live branch must follow snapshot branch", liveStart > snapshotStart)
        val snapshotBranch = source.substring(snapshotStart, liveStart)

        listOf("ViewModelProvider", "hiltViewModel", "NavHost", "TimetableRoute").forEach { forbidden ->
            assertFalse("snapshot branch must not reference $forbidden", snapshotBranch.contains(forbidden))
        }
    }

    @Test
    fun `snapshot refresh only commits cache and leaves Widget reconciliation to Activity revision effect`() {
        val source = File("src/main/java/com/dawncourse/app/MainViewModel.kt").readText()
        val refreshStart = source.indexOf("suspend fun refreshStartupSnapshot")
        assertTrue("refresh 必须由 LaunchedEffect 结构化等待", refreshStart >= 0)
        val refresh = source.substring(refreshStart)

        assertTrue(source.contains("StartupSnapshotRuntime"))
        assertTrue(refresh.contains("startupSnapshotRuntime.refreshLatest"))
        assertFalse(refresh.contains("WidgetUpdateRepository"))
        assertFalse(refresh.contains("triggerUpdate"))
        assertFalse(refresh.contains("viewModelScope.launch"))
    }

    @Test
    fun `MainActivity keeps one policy gate until live root is successful`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()

        assertTrue(source.contains("liveRootReady"))
        assertTrue(source.contains("DatabaseStartupUiDecision.LiveRoot ->"))
        assertTrue(source.contains("startupSnapshotRuntime.releaseVisibleSnapshot()"))
    }

    @Test
    fun `根 Flow 错误使用安全重启面且不会构造 NavHost`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val errorStart = source.indexOf("DatabaseStartupUiDecision.RootError ->")
        val snapshotStart = source.indexOf("is DatabaseStartupUiDecision.Snapshot ->", errorStart)

        assertTrue("根错误分支必须存在", errorStart >= 0)
        assertTrue("错误分支必须在快照分支之前", snapshotStart > errorStart)
        val errorBranch = source.substring(errorStart, snapshotStart)
        assertTrue(errorBranch.contains("MainRootErrorScreen"))
        assertTrue(errorBranch.contains("ControlledProcessRestarter.restart"))
        assertFalse("错误状态下不能创建导航图", errorBranch.contains("NavHost"))
    }

    @Test
    fun `首绘后由每个真实前台回合在 IO 对账 Widget 并独立于提醒调度`() {
        val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        val onStart = source.substring(source.indexOf("override fun onStart"), source.indexOf("override fun onStop"))
        val onStop = source.substring(source.indexOf("override fun onStop"), source.indexOf("override fun onCreate"))
        val widgetStart = source.indexOf("LaunchedEffect(viewModel) {")
        val liveWorkStart = source.lastIndexOf("if (!isBenchmarkMode && liveRootDrawn) {", widgetStart)
        assertTrue("Widget 对账应位于实时首绘后的联动路径", liveWorkStart >= 0 && widgetStart > liveWorkStart)
        assertTrue(source.substring(liveWorkStart, widgetStart).contains("val calendarSemesterId"))
        val widget = source.substring(widgetStart).substringBefore("LaunchedEffect(scheduleRevision, scheduleForegroundGeneration)")
        val reminders = source.substringAfter("LaunchedEffect(scheduleRevision, scheduleForegroundGeneration)")
            .substringBefore("// 监听 WebDAV")

        assertTrue(onStart.contains("scheduleForegroundGeneration = 0L"))
        assertTrue(onStart.contains("scheduleForegroundGeneration += 1"))
        assertFalse(onStop.contains("scheduleForegroundGeneration"))
        assertFalse(onStart.contains("WidgetSyncManager"))
        assertTrue(widget.contains("lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)"))
        assertTrue(widget.contains("reconcileWidgetInForeground(viewModel.uiState,"))
        assertTrue(widget.contains("runStartupBackgroundWork"))
        assertTrue(widget.contains("WidgetSyncManager.refreshDueBoundary(applicationContext)"))
        assertTrue(widget.contains("if (!refreshed) WidgetSyncManager.scheduleStartupRetry(applicationContext)"))
        assertFalse(widget.contains("ReminderScheduler"))
        assertTrue(reminders.contains("ReminderScheduler.triggerImmediateWork"))
        assertFalse(reminders.contains("WidgetSyncManager"))
    }
}
