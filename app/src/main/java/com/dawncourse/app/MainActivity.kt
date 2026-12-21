package com.dawncourse.app

import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.DawnToastHandle
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.catch
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncRun
import androidx.compose.runtime.produceState
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.app.schedule.EduSyncNoticeLink
import com.dawncourse.app.schedule.EduSyncAppEffects
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import android.annotation.SuppressLint
import androidx.compose.runtime.State
import android.content.Intent
import android.content.ContentResolver
import android.net.Uri
import android.app.NotificationManager
import android.os.Bundle
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.enableEdgeToEdge
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.ui.theme.DawnTheme
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.transport.nfc.DawnNfcHandoff
import com.dawncourse.feature.transfer.transport.nfc.recoverDawnNfcCandidateAids
import com.dawncourse.feature.import_module.ImportScreen
import com.dawncourse.feature.settings.SettingsScreen
import com.dawncourse.feature.settings.ProfileManagementScreen
import com.dawncourse.feature.import_module.QidiAutoSyncScreen
import com.dawncourse.feature.timetable.TimetableRoute
import com.dawncourse.feature.update.UpdateDialog
import com.dawncourse.feature.update.UpdateErrorDialog
import com.dawncourse.feature.update.UpdateInfo
import com.dawncourse.feature.update.UpdateLivePill
import com.dawncourse.feature.update.UpdateSheetCloseAction
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import com.dawncourse.feature.settings.SettingsAboutUpdateState
import com.dawncourse.feature.update.formatUpdateShortVersion
import androidx.compose.runtime.key
import com.dawncourse.feature.update.UpdateUiState
import com.dawncourse.feature.update.UpdateViewModel
import com.dawncourse.feature.update.DownloadedUpdatePackage
import com.dawncourse.feature.update.InstallHandoffPhase
import com.dawncourse.feature.update.UpdateInstallAction
import com.dawncourse.feature.update.UpdateInstaller
import dagger.hilt.android.AndroidEntryPoint

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dawncourse.feature.timetable.CourseEditorLoading
import com.dawncourse.feature.timetable.CourseEditorScreen
import com.dawncourse.feature.timetable.CourseEditorViewModel
import com.dawncourse.feature.timetable.CourseDetailSheet
import com.dawncourse.feature.timetable.ScopedCourseDetailLoader
import com.dawncourse.feature.timetable.TimetableQuickAdd
import com.dawncourse.feature.timetable.notification.ReminderDiagnosticsRoute
import com.dawncourse.feature.timetable.notification.ReminderScheduler
import com.dawncourse.app.schedule.ScheduleEffectsWork
import com.dawncourse.app.sync.WebDavAutoSyncScheduler
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text

import com.dawncourse.feature.widget.worker.WidgetSyncManager
import com.dawncourse.feature.widget.WidgetCourseLink
import com.dawncourse.feature.widget.WidgetLauncher
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.app.crash.CrashReportDialog
import com.dawncourse.app.crash.CrashReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import javax.inject.Inject
import dagger.Lazy
import java.time.LocalDate
import java.time.ZoneId
import com.dawncourse.core.data.local.startup.DatabaseRuntimeState
import com.dawncourse.core.data.local.startup.DatabaseStartupRuntime
import com.dawncourse.core.data.local.startup.DawnStartupTrace
import com.dawncourse.core.data.repository.StartupSnapshotRuntime
import com.dawncourse.core.data.repository.StartupSnapshotRuntimeState
import com.dawncourse.feature.timetable.StartupTimetableContent
import com.dawncourse.feature.timetable.StartupTimetablePresentation
import com.dawncourse.feature.timetable.TimetableViewModel
import com.dawncourse.feature.timetable.toStartupTimetablePresentation
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalView
import android.os.Trace
import java.util.concurrent.atomic.AtomicBoolean
import com.dawncourse.core.domain.util.runSuspendCatching
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.LifecycleEventObserver
import com.dawncourse.core.ui.feedback.DawnFeedbackController
import com.dawncourse.core.ui.feedback.DawnFeedbackHost
import com.dawncourse.core.ui.components.DawnSectionCard

/**
 * 应用程序主 Activity
 *
 * 作为单一 Activity 架构 (Single Activity Architecture) 的宿主容器。
 * 使用 @AndroidEntryPoint 注解，允许在 Activity 中注入 Hilt 依赖（如 ViewModel）。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val isBenchmarkMode: Boolean by lazy { BenchmarkMode.isEnabled(applicationContext) }
    private val feedback = DawnFeedbackController()

    /** Activity 注入 Runtime 本身不会解析 AppDatabase。 */
    @Inject
    lateinit var databaseStartupRuntime: DatabaseStartupRuntime

    /** 与数据库 Runtime 并行的 no-backup 加密快照状态；读取路径不解析 Room。 */
    @Inject
    lateinit var startupSnapshotRuntime: StartupSnapshotRuntime

    /** 延迟解析实时 Room 依赖，保持启动快照分支独立。 */
    @Inject
    lateinit var scopedCourseDetails: Lazy<ScopedCourseDetailLoader>
    private var pendingWidgetCourse by mutableStateOf<WidgetCourseLink.Request?>(null)
    private val officialQqGroup: String?
        get() = getString(R.string.official_qq_group).trim().takeIf { it.matches(Regex("[1-9][0-9]{4,14}")) }

    @Inject
    lateinit var scheduleSnapshots: Lazy<ScheduleSnapshotRepository>

    @Inject
    lateinit var eduSync: Lazy<EduSyncRepository>

    @Inject
    lateinit var eduEffects: Lazy<EduSyncAppEffects>

    private var pendingEduNotice by mutableStateOf<String?>(null)

    private val sharedTimetableRequests by lazy { ViewModelProvider(this)[SharedTimetableRequests::class.java] }
    private var timetableActions: TimetableViewModel? = null

    private data class ProjectedSnapshot(
        val source: StartupSnapshotRuntimeState.Available,
        val presentation: StartupTimetablePresentation,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val projectedSnapshot by lazy {
        startupSnapshotRuntime.state.mapLatest { state ->
            if (state !is StartupSnapshotRuntimeState.Available) return@mapLatest null
            withContext(Dispatchers.Default) {
                DawnStartupTrace.section(DawnStartupTrace.SNAPSHOT_PROJECTION) {
                    ProjectedSnapshot(
                        state, state.snapshot.toStartupTimetablePresentation(LocalDate.now(ZoneId.of(state.snapshot.zoneId))),
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        WidgetCourseLink.read(intent)?.let { pendingWidgetCourse = it }
        EduSyncNoticeLink.read(intent)?.let { pendingEduNotice = it }
        enqueueSharedTimetable(intent)
    }

    /** 仅转发导入层需要的数据，外部 Intent 的路由、附带参数和其他 URI 均不转发。 */
    private fun enqueueSharedTimetable(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW && intent?.action != Intent.ACTION_SEND) return
        lifecycleScope.launch {
            runSuspendCatching { importShareInput(intent, packageName, contentResolver) }
                .getOrNull()?.let { input -> sharedTimetableRequests.enqueue(input, intent.flags) }
        }
    }
    /** Splash 只在首次可渲染决策提交到 Composition 后退出。 */
    private var keepStartupSplash = true

    /** 仅由 Activity 主线程读写；onStop 只记录事实，下一次 onStart 才改变 Compose key。 */
    private var hasForegroundStarted = false
    private var hasStoppedSinceStart = false
    private var scheduleForegroundGeneration by mutableLongStateOf(0L)

    override fun onStart() {
        super.onStart()
        when {
            !hasForegroundStarted -> {
                // 首次显式写入初始 key 0，不触发新 effect。
                hasForegroundStarted = true
                scheduleForegroundGeneration = 0L
            }
            hasStoppedSinceStart -> {
                // 只有真正回前台时才让 Compose 看见新 key。
                hasStoppedSinceStart = false
                scheduleForegroundGeneration += 1
            }
        }
    }

    override fun onStop() {
        // 不修改 Compose state，避免后台生命周期阶段重启 LaunchedEffect。
        hasStoppedSinceStart = true
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            pendingWidgetCourse = WidgetCourseLink.read(intent)
            pendingEduNotice = EduSyncNoticeLink.read(intent)
        }
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        startupSnapshotRuntime.start()
        databaseStartupRuntime.start()
        if (savedInstanceState == null) enqueueSharedTimetable(intent)

        // 开启 Edge-to-Edge 沉浸式模式
        //
        // targetSdk 35+ 起系统强制启用 edge-to-edge，无法关闭：
        // 旧的 WindowCompat.setDecorFitsSystemWindows(window, false) 调用在新 targetSdk 下
        // 变为无效果的 no-op（系统已经强制铺满），改用官方推荐的 enableEdgeToEdge()，
        // 它同时兼容新旧系统版本行为。
        // 状态栏图标明暗对比色仍由 core/ui 的 DawnTheme（WindowInsetsControllerCompat.
        // isAppearanceLightStatusBars）单独控制，与这里不冲突。
        enableEdgeToEdge()

        splashScreen.setKeepOnScreenCondition { keepStartupSplash }

        // 与当前 APK 同一构建变体生成，免除启动主线程的 PackageManager IPC。
        val currentVersionCode = BuildConfig.VERSION_CODE.toLong()

        // 设置 Compose 内容视图
        setContent {
            val databaseState by databaseStartupRuntime.state.collectAsStateWithLifecycle()
            val projection by projectedSnapshot.collectAsStateWithLifecycle(initialValue = null)
            @SuppressLint("StateFlowValueCalledInComposition")
            val snapshotState = projection?.source?.takeIf { it === startupSnapshotRuntime.state.value }
                ?: StartupSnapshotRuntimeState.Missing
            // DB Ready 后先创建 MainViewModel 以收集真实 live readiness；但在它 Success 前仍由
            // 同一 policy 保持快照或 Splash，不能提前构造 NavHost/ReportDrawn 的实时 Root。
            val preparationDecision = DatabaseStartupUiPolicy.decide(
                databaseState = databaseState,
                snapshotState = snapshotState,
            )
            val databaseViewModel = if (preparationDecision.createDatabaseViewModels) {
                remember {
                    databaseStartupRuntime.runWhileReady {
                        ViewModelProvider(this@MainActivity)[MainViewModel::class.java]
                    }
                }
            } else {
                null
            }
            val liveUiState = if (databaseViewModel == null) {
                MainUiState.Loading
            } else {
                databaseViewModel.uiState.collectAsStateWithLifecycle().value
            }
            // 在构造 ViewModel 后再读即时状态，避免生命周期暂停时缓存的 Ready 覆盖恢复态。
            @SuppressLint("StateFlowValueCalledInComposition")
            val decision = DatabaseStartupUiPolicy.decide(
                databaseState = databaseStartupRuntime.state.value,
                snapshotState = snapshotState,
                liveRootReady = (liveUiState as? MainUiState.Success)?.timetable != null,
                liveRootFailed = liveUiState is MainUiState.Error,
            )
            SideEffect { keepStartupSplash = decision.keepSplash }
            var automaticRecoveryRestartAttempted by rememberSaveable { mutableStateOf(false) }
            when (decision) {
                is DatabaseStartupUiDecision.Recovery -> {
                    val startupState = decision.state
                    // 只有 marker 已确认落盘时才首次自动交给独立进程重启。启动跳板失败时
                    // 不改变该页状态，用户仍可使用同一页的手动“安全重启”入口重试。
                    if (!automaticRecoveryRestartAttempted &&
                        DatabaseRecoveryRestartPolicy.shouldAutoRestart(startupState)
                    ) {
                        LaunchedEffect(startupState) {
                            automaticRecoveryRestartAttempted = true
                            ControlledProcessRestarter.restart(this@MainActivity)
                        }
                    }
                    DatabaseRecoveryScreen(
                        reason = startupState.reason,
                        entryMode = startupState.entryMode,
                        runtime = databaseStartupRuntime,
                        feedback = feedback,
                        onRestartRequired = { ControlledProcessRestarter.restart(this@MainActivity) }
                    )
                }
                DatabaseStartupUiDecision.Blocked -> DatabaseStartupBlockedScreen()
                DatabaseStartupUiDecision.RootError -> MainRootErrorScreen(
                    onRestart = { ControlledProcessRestarter.restart(this@MainActivity) },
                )
                is DatabaseStartupUiDecision.Snapshot -> {
                    val presentation = requireNotNull(projection).presentation
                    val snapshotSettings = presentation.settings
                    val snapshotDarkTheme = when (snapshotSettings.themeMode) {
                        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                        AppThemeMode.LIGHT -> false
                        AppThemeMode.DARK -> true
                    }
                    DawnTheme(appSettings = snapshotSettings, darkTheme = snapshotDarkTheme) {
                        DawnFeedbackHost(feedback) {
                            StartupTimetableContent(
                                presentation = presentation,
                                modifier = Modifier.onFirstStartupDraw("Dawn#FirstSnapshotTimetableDraw"),
                            )
                        }
                    }
                }
                DatabaseStartupUiDecision.LiveRoot -> {
            val viewModel = requireNotNull(databaseViewModel)
            val uiState = liveUiState
            val exhaustedMuteRecoveries by viewModel.exhaustedMuteRecoveries.collectAsStateWithLifecycle()
            var liveRootDrawn by remember { mutableStateOf(false) }
            // 全局 UpdateViewModel
            val updateViewModel: UpdateViewModel = hiltViewModel()
            val updateUiState by updateViewModel.uiState.collectAsStateWithLifecycle()
            val currentVersionDetails by updateViewModel.currentVersionDetails.collectAsStateWithLifecycle()
            val updateCheckFocusRequester = remember { FocusRequester() }
            val updateVersionFocusRequester = remember { FocusRequester() }
            val updatePillFocusRequester = remember { FocusRequester() }
            // 业务抽屉和本机说明各自保存触发入口，重建后使用当前组合中的焦点对象。
            var updateFocusEntry by rememberSaveable { mutableStateOf<UpdateFocusEntry?>(null) }
            var versionFocusEntry by rememberSaveable { mutableStateOf<UpdateFocusEntry?>(null) }
            fun focusRequesterFor(entry: UpdateFocusEntry?): FocusRequester? = when (entry) {
                UpdateFocusEntry.AboutCheck -> updateCheckFocusRequester
                UpdateFocusEntry.AboutVersion -> updateVersionFocusRequester
                UpdateFocusEntry.LivePill -> updatePillFocusRequester
                null -> null
            }
            var updateSheetClosing by remember { mutableStateOf(false) }
            // 关闭对话框会清空 UI 状态，设置页仍可展示本会话已确认的新版本。
            var verifiedAvailableUpdate by remember(updateViewModel) { mutableStateOf<UpdateInfo?>(null) }
            var installPermissionHint by remember(updateViewModel) {
                mutableStateOf<Pair<UpdateUiState.Available, DawnToastHandle>?>(null)
            }
            LaunchedEffect(updateViewModel) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    updateViewModel.uiState.collect { state ->
                        installPermissionHint?.let { (target, handle) ->
                            if (target !== state) {
                                handle.dismiss()
                                installPermissionHint = null
                            }
                        }
                        when (state) {
                            is UpdateUiState.Available -> verifiedAvailableUpdate = state.updateInfo
                            is UpdateUiState.Downloading -> verifiedAvailableUpdate = state.updateInfo
                            is UpdateUiState.Verifying -> verifiedAvailableUpdate = state.updateInfo
                            is UpdateUiState.ReadyToInstall -> verifiedAvailableUpdate = state.updateInfo
                            is UpdateUiState.InstallHandoff -> verifiedAvailableUpdate = state.updateInfo
                            is UpdateUiState.NoUpdate -> verifiedAvailableUpdate = null
                            else -> Unit
                        }
                    }
                }
            }

            // 未知来源授权页返回后继续使用同一份已验证 APK，不重复下载。
            var pendingUpdateFilePath by rememberSaveable { mutableStateOf<String?>(null) }
            var pendingUpdateFileName by rememberSaveable { mutableStateOf<String?>(null) }
            var pendingUpdateSha256 by rememberSaveable { mutableStateOf<String?>(null) }
            var pendingUpdateVersionCode by rememberSaveable { mutableStateOf<Long?>(null) }
            var pendingInstallAttemptId by rememberSaveable { mutableStateOf<Long?>(null) }
            fun clearPendingUpdate() {
                pendingUpdateFilePath = null
                pendingUpdateFileName = null
                pendingUpdateSha256 = null
                pendingUpdateVersionCode = null
                pendingInstallAttemptId = null
            }
            var crashReport by remember { mutableStateOf<String?>(null) }
            fun rememberPendingUpdate(updatePackage: DownloadedUpdatePackage, attemptId: Long) {
                pendingUpdateFilePath = updatePackage.filePath
                pendingUpdateFileName = updatePackage.fileName
                pendingUpdateSha256 = updatePackage.expectedSha256
                pendingUpdateVersionCode = updatePackage.expectedVersionCode
                pendingInstallAttemptId = attemptId
            }
            fun isCurrentInstallAttempt(attemptId: Long, phase: InstallHandoffPhase): Boolean {
                val current = updateViewModel.uiState.value as? UpdateUiState.InstallHandoff ?: return false
                return pendingInstallAttemptId == attemptId && current.attemptId == attemptId && current.phase == phase
            }
            fun canHandOffUpdate(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                viewModel.exhaustedMuteRecoveries.value.isEmpty() && crashReport == null &&
                !updateSheetClosing && updateViewModel.currentVersionDetails.value == null

            fun canLaunchPendingInstall(
                attemptId: Long,
                phase: InstallHandoffPhase,
                verifiedPackage: DownloadedUpdatePackage,
            ): Boolean {
                if (!isCurrentInstallAttempt(attemptId, phase)) return false
                if (canHandOffUpdate()) return true
                clearPendingUpdate()
                if (!updateViewModel.deferUnlaunchedInstall(attemptId, verifiedPackage, phase)) {
                    updateViewModel.restoreAvailableUpdate(attemptId)
                }
                return false
            }

            val systemInstallerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) {
                // ACTION_VIEW 的结果不能作为安装成败依据；只要旧进程收到返回就恢复可重试入口。
                val completedAttemptId = pendingInstallAttemptId ?: return@rememberLauncherForActivityResult
                if (isCurrentInstallAttempt(completedAttemptId, InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED)) {
                    clearPendingUpdate()
                    updateViewModel.restoreAvailableUpdate(completedAttemptId)
                }
            }
            val unknownSourcePermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) {
                val installAttemptId = pendingInstallAttemptId ?: return@rememberLauncherForActivityResult
                val phase = InstallHandoffPhase.AWAITING_PERMISSION
                if (!isCurrentInstallAttempt(installAttemptId, phase)) return@rememberLauncherForActivityResult
                val updatePackage = pendingUpdateFilePath?.let { filePath ->
                    DownloadedUpdatePackage(
                        filePath = filePath,
                        fileName = pendingUpdateFileName.orEmpty(),
                        expectedSha256 = pendingUpdateSha256.orEmpty(),
                        expectedVersionCode = pendingUpdateVersionCode ?: -1L
                    )
                }
                lifecycleScope.launch {
                    try {
                        val installAction = updatePackage?.let { packageInfo ->
                            runSuspendCatching {
                                UpdateInstaller.prepare(this@MainActivity, packageInfo)
                            }.getOrNull()
                        }
                        // APK 校验会切到 IO，返回后重新确认 Activity 与交接仍有资格启动安装器。
                        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                        if (!isCurrentInstallAttempt(installAttemptId, phase)) return@launch
                        val expectedHandoff = updateViewModel.uiState.value
                        val stillAuthorized = updatePackage == null ||
                            updateViewModel.hasCurrentInstallAuthorization(updatePackage)
                        if (!isCurrentInstallAttempt(installAttemptId, phase) ||
                            updateViewModel.uiState.value !== expectedHandoff
                        ) return@launch
                        if (!stillAuthorized) {
                            clearPendingUpdate()
                            verifiedAvailableUpdate = null
                            updateViewModel.requireInstallRecheck(expectedHandoff)
                            return@launch
                        }
                        if (!canHandOffUpdate()) {
                            clearPendingUpdate()
                            val verified = installAction is UpdateInstallAction.LaunchInstaller ||
                                installAction is UpdateInstallAction.RequestPermission
                            if (!verified || updatePackage == null ||
                                !updateViewModel.deferUnlaunchedInstall(installAttemptId, updatePackage)
                            ) {
                                updateViewModel.restoreAvailableUpdate(installAttemptId)
                            }
                            return@launch
                        }
                        when (installAction) {
                            is UpdateInstallAction.LaunchInstaller -> {
                                val verifiedPackage = updatePackage ?: return@launch
                                if (!updateViewModel.markInstallerPromptLaunched(installAttemptId) ||
                                    !canLaunchPendingInstall(
                                        installAttemptId, InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED, verifiedPackage,
                                    )
                                ) {
                                    return@launch
                                }
                                runCatching { systemInstallerLauncher.launch(installAction.intent) }
                                    .onFailure {
                                        clearPendingUpdate()
                                        feedback.showToast(
                                            getString(R.string.update_installer_unavailable),
                                            FeedbackKind.ERROR,
                                        )
                                        updateViewModel.restoreAvailableUpdate(installAttemptId)
                                    }
                            }
                            is UpdateInstallAction.RequestPermission -> {
                                clearPendingUpdate()
                                updateViewModel.restoreAvailableUpdate(installAttemptId)
                                val target = updateViewModel.uiState.value as? UpdateUiState.Available
                                if (target != null) {
                                    // 重试仍走原下载入口和 APK 校验，不直接启动旧 Intent。
                                    val handle = feedback.showToast(
                                        getString(R.string.update_install_permission_required),
                                        FeedbackKind.WARNING,
                                        actionLabel = getString(com.dawncourse.feature.update.R.string.update_download_and_install),
                                        onAction = {
                                            if (canHandOffUpdate() && installPermissionHint?.first === target &&
                                                updateViewModel.uiState.value === target
                                            ) {
                                                updateViewModel.downloadUpdate(target)
                                            }
                                        },
                                        actionKey = installAttemptId,
                                    )
                                    installPermissionHint = target to handle
                                }
                            }
                            UpdateInstallAction.InvalidPackage, null -> {
                                clearPendingUpdate()
                                feedback.showToast(
                                    getString(R.string.update_package_unavailable),
                                    FeedbackKind.ERROR,
                                )
                                updateViewModel.restoreAvailableUpdate(installAttemptId)
                            }
                        }
                    } catch (cancellation: CancellationException) {
                        if (isCurrentInstallAttempt(installAttemptId, phase)) {
                            clearPendingUpdate()
                            updateViewModel.restoreAvailableUpdate(installAttemptId)
                        }
                        throw cancellation
                    }
                }
            }

            // 调试 HCE 注册可能随同签名覆盖安装保留，首帧后交给 NFC 模块核对并恢复。
            if (!isBenchmarkMode && liveRootDrawn) {
                LaunchedEffect(Unit) { recoverDawnNfcCandidateAids(applicationContext) }
            }

            // 读取上一次启动时捕获的崩溃报告（如果有）
            //
            // 读取即清除文件（见 CrashReporter.readAndClear），保证同一份崩溃报告只弹一次。
            // 文件 IO 放到 Dispatchers.IO 执行，避免阻塞首帧渲染。
            LaunchedEffect(liveRootDrawn) {
                if (!liveRootDrawn) return@LaunchedEffect
                crashReport = withContext(Dispatchers.IO) {
                    runSuspendCatching { CrashReporter.readAndClear(applicationContext) }.getOrNull()
                }
            }

            // 静音恢复的启动/重试/释放失败均只展示固定文案，不泄漏系统实现细节。
            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.eventFlow.collect { event ->
                        when (event) {
                            MainUiEvent.MuteRecoveryOperationFailed -> feedback.showToast(
                                getString(R.string.mute_recovery_operation_failed),
                                FeedbackKind.ERROR,
                            )
                        }
                    }
                }
            }

            // 更新事件由 Activity 转交给当前主题内的反馈宿主。
            if (!isBenchmarkMode) {
                LaunchedEffect(Unit) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        updateViewModel.eventFlow.collect { event ->
                            when (event) {
                                is com.dawncourse.feature.update.UpdateEvent.IgnoreVersionFailed ->
                                    feedback.showToast(event.message, FeedbackKind.ERROR)
                                is com.dawncourse.feature.update.UpdateEvent.DownloadBackgrounded ->
                                    feedback.showToast(event.message, FeedbackKind.INFO)
                            }
                        }
                    }
                }
            }

            // 首次实时绘制后再从前台检查更新；等待期间退到后台时暂停。
            if (!isBenchmarkMode && liveRootDrawn) {
                LaunchedEffect(Unit) {
                    var checked = false
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        if (!checked) {
                            delay(1200)
                            checked = true
                            if (updateViewModel.checkUpdate(isManual = false, currentVersionCode = currentVersionCode)) {
                                updateFocusEntry = null
                            }
                        }
                    }
                }
            }

            // 仅在设置加载成功后渲染界面，避免使用默认设置导致逻辑误触发。
            when (val successState = uiState) {
                is MainUiState.Success -> {
                val settings = successState.settings
                val scheduleRevision = successState.scheduleRevision
                val currentTimetable by rememberUpdatedState(requireNotNull(successState.timetable))
                val currentTimetableContext by rememberUpdatedState(successState.activeTimetableContext)
                val activeSectionTimes by rememberUpdatedState(settings.sectionTimes)
                SideEffect { timetableActions?.updateActiveTimetable(successState.activeTimetableContext) }

                // 只在实时 Root 已取得完整稳定聚合后替换整包快照；不和快照 UI 合并状态。
                LaunchedEffect(viewModel, liveRootDrawn) {
                    if (!liveRootDrawn) return@LaunchedEffect
                    startupSnapshotRuntime.releaseVisibleSnapshot()
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        combine(viewModel.uiState, startupSnapshotRuntime.scheduleMutationRevision) { state, _ -> state }
                            .collectLatest { state ->
                                if (state is MainUiState.Success) viewModel.refreshStartupSnapshot(state)
                            }
                    }
                }

                // 监听设置变化，调度每日闹钟计算任务（WorkManager）
                //
                // 说明：
                // - DailySchedulerWorker 的职责是“根据今日课程 + 用户设置”去设置 AlarmManager 闹钟
                // - 它同时承担两类闹钟的计算与下发：
                //   1) 上课提醒（通知）
                //   2) 自动静音/取消静音
                //   3) 课程状态通知及其下一边界刷新
                //
                // 因此 WorkManager 的调度条件必须与上述“任一功能开关”一致：
                // - 只要【上课提醒】、【自动静音】或【课程状态通知】任一开启，就需要周期保底
                // - 三者都关闭时，仍先执行一次即时对账以清理旧 Alarm/通知，再取消周期保底任务
                // - 编辑、导入和还原后的课程变化也会触发即时对账
                if (!isBenchmarkMode && liveRootDrawn) {
                    LaunchedEffect(startupSnapshotRuntime) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            runSuspendCatching { runStartupBackgroundWork { ScheduleEffectsWork.installRecovery(applicationContext) } }
                            startupSnapshotRuntime.scheduleMutationRevision.collect {
                                runSuspendCatching { runStartupBackgroundWork { ScheduleEffectsWork.signal(applicationContext) } }
                            }
                        }
                    }
                    val latestFallbackTimes by rememberUpdatedState(settings.sectionTimes)
                    LaunchedEffect(viewModel, liveRootDrawn) {
                        snapshotFlow { latestFallbackTimes }.drop(1).collect {
                            runSuspendCatching { runStartupBackgroundWork { ScheduleEffectsWork.signal(applicationContext, all = true) } }
                        }
                    }
                    val calendarSemesterId = scheduleRevision.semester?.id
                    val latestCalendarPolicy = rememberUpdatedState(successState.calendarPolicy)
                    LaunchedEffect(calendarSemesterId) {
                        if (calendarSemesterId == null) return@LaunchedEffect
                        // 学期选择的首次对账由现有 revision effect 负责。日期规则随后变化也要取消旧触发。
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            runSuspendCatching {
                                snapshotFlow { latestCalendarPolicy.value }.drop(1).collectLatest {
                                    ReminderScheduler.triggerImmediateWorkAndAwait(applicationContext)
                                }
                            }.onFailure {
                                android.util.Log.w("MainActivity", "calendar schedule refresh failed")
                            }
                        }
                    }
                    LaunchedEffect(viewModel) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            val day = viewModel.timetableClock.map {
                                val zone = ZoneId.systemDefault()
                                // 时钟可能先重放退到后台前的分钟值。用当前日期生成本回合的输入。
                                LocalDate.now(zone) to zone
                            }
                            reconcileWidgetInForeground(viewModel.uiState, startupSnapshotRuntime.scheduleMutationRevision, day) {
                                runStartupBackgroundWork {
                                    val refreshed = runSuspendCatching {
                                        WidgetSyncManager.refreshDueBoundary(applicationContext)
                                    }.getOrElse {
                                        android.util.Log.w("MainActivity", "widget refresh failed")
                                        false
                                    }
                                    if (!refreshed) WidgetSyncManager.scheduleStartupRetry(applicationContext)
                                }
                            }
                        }
                    }
                    LaunchedEffect(scheduleRevision, scheduleForegroundGeneration) {
                        // LaunchedEffect 中的未捕获异常会冒泡到 Recomposer。此处仅下发后台
                        // 对账任务，WorkManager 或 OEM JobScheduler 的临时失败不应阻断主界面。
                        runSuspendCatching {
                            runStartupBackgroundWork {
                                ReminderScheduler.triggerImmediateWork(
                                    applicationContext,
                                    forceReplay = false,
                                )
                                if (scheduleRevision.hasEnabledSystemSchedule) {
                                    ReminderScheduler.scheduleDailyWork(applicationContext)
                                } else {
                                    ReminderScheduler.cancelWork(applicationContext)
                                }
                            }
                        }.onFailure {
                            android.util.Log.w(
                                "MainActivity",
                                "schedule daily reminder work failed",
                            )
                        }
                    }

                    // 监听 WebDAV 自动同步配置变化，统一调度 WorkManager 任务。
                    LaunchedEffect(
                        settings.enableWebDavAutoSync,
                        settings.webDavAutoSyncMode,
                        settings.webDavAutoSyncFixedAt,
                        settings.webDavAutoSyncIntervalValue,
                        settings.webDavAutoSyncIntervalUnit,
                        settings.webDavAutoSyncWifiOnly,
                    ) {
                        runSuspendCatching {
                            runStartupBackgroundWork {
                                WebDavAutoSyncScheduler.schedule(applicationContext, settings)
                            }
                        }.onFailure {
                            android.util.Log.w(
                                "MainActivity",
                                "schedule WebDAV auto sync failed",
                            )
                        }
                    }
                }

                // 计算是否应使用深色模式
                val darkTheme = when (settings.themeMode) {
                    AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                    AppThemeMode.LIGHT -> false
                    AppThemeMode.DARK -> true
                }

                val liveContent: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier.fillMaxSize().onFirstStartupDraw("Dawn#FirstLiveRootDraw") {
                            liveRootDrawn = true
                        },
                    ) {
                        // 静音恢复要求立即决策时，更新抽屉和胶囊都让出显示位置。
                        val canShowUpdates = !isBenchmarkMode && exhaustedMuteRecoveries.isEmpty() && crashReport == null
                        val releaseState = updateUiState
                        val pendingReleaseInfo = releaseState.foregroundReleaseInfo()
                        val updateError = (releaseState as? UpdateUiState.Error).takeIf { canShowUpdates }
                        val versionDetails = currentVersionDetails.takeIf {
                            canShowUpdates && updateError == null && pendingReleaseInfo?.isForce != true &&
                                releaseState !is UpdateUiState.InstallHandoff
                        }
                        val releaseInfo = if (canShowUpdates) versionDetails ?: pendingReleaseInfo else null
                        val reducedMotion = LocalReducedMotion.current
                        val pageDepth = animateFloatAsState(
                            targetValue = if (!reducedMotion && !updateSheetClosing &&
                                (releaseInfo != null || updateError != null)
                            ) 0.965f else 1f,
                            animationSpec = if (reducedMotion) snap() else tween(
                                durationMillis = DawnMotionTokens.DURATION_UPDATE_SHEET_MS,
                                easing = DawnMotionTokens.EaseDrawer,
                            ),
                            label = "updateBackdropDepth",
                        )

                        val installScope = rememberCoroutineScope()
                        var preparingInstall by remember { mutableStateOf(false) }
                        fun installReadyUpdate(state: UpdateUiState.ReadyToInstall) {
                            if (preparingInstall || !canHandOffUpdate() || state.isBackgrounded ||
                                updateViewModel.uiState.value !== state
                            ) return
                            preparingInstall = true
                            installScope.launch {
                                try {
                                    val installAction = runSuspendCatching {
                                        UpdateInstaller.prepare(
                                            this@MainActivity,
                                            state.updatePackage
                                        )
                                    }.getOrDefault(UpdateInstallAction.InvalidPackage)
                                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                                    if (updateViewModel.uiState.value !== state) return@launch
                                    val stillAuthorized = updateViewModel.hasCurrentInstallAuthorization(state.updatePackage)
                                    if (updateViewModel.uiState.value !== state) return@launch
                                    if (!stillAuthorized) {
                                        clearPendingUpdate()
                                        verifiedAvailableUpdate = null
                                        updateViewModel.requireInstallRecheck(state)
                                        return@launch
                                    }
                                    if (!canHandOffUpdate()) {
                                        if (installAction == UpdateInstallAction.InvalidPackage) {
                                            updateViewModel.restoreAvailableUpdate()
                                        } else {
                                            updateViewModel.deferReadyInstall(state)
                                        }
                                        return@launch
                                    }
                                    when (installAction) {
                                        is UpdateInstallAction.RequestPermission -> {
                                            val attemptId = updateViewModel.markInstallHandoffStarted(
                                                state.updatePackage,
                                                InstallHandoffPhase.AWAITING_PERMISSION
                                            ) ?: return@launch
                                            rememberPendingUpdate(state.updatePackage, attemptId)
                                            if (!canLaunchPendingInstall(
                                                    attemptId, InstallHandoffPhase.AWAITING_PERMISSION, state.updatePackage,
                                                )
                                            ) return@launch
                                            runCatching {
                                                unknownSourcePermissionLauncher.launch(installAction.intent)
                                            }.onFailure {
                                                clearPendingUpdate()
                                                feedback.showToast(
                                                    getString(R.string.update_install_permission_unavailable),
                                                    FeedbackKind.ERROR,
                                                )
                                                updateViewModel.restoreAvailableUpdate(attemptId)
                                            }
                                        }
                                        is UpdateInstallAction.LaunchInstaller -> {
                                            val attemptId = updateViewModel.markInstallHandoffStarted(
                                                state.updatePackage,
                                                InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED
                                            ) ?: return@launch
                                            rememberPendingUpdate(state.updatePackage, attemptId)
                                            if (!canLaunchPendingInstall(
                                                    attemptId, InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED, state.updatePackage,
                                                )
                                            ) return@launch
                                            runCatching {
                                                systemInstallerLauncher.launch(installAction.intent)
                                            }
                                                .onFailure {
                                                    clearPendingUpdate()
                                                    feedback.showToast(
                                                        getString(R.string.update_installer_unavailable),
                                                        FeedbackKind.ERROR,
                                                    )
                                                    updateViewModel.restoreAvailableUpdate(attemptId)
                                                }
                                        }
                                        UpdateInstallAction.InvalidPackage -> {
                                            clearPendingUpdate()
                                            feedback.showToast(
                                                getString(R.string.update_package_unavailable),
                                                FeedbackKind.ERROR,
                                            )
                                            updateViewModel.restoreAvailableUpdate()
                                        }
                                    }
                                } finally {
                                    preparingInstall = false
                                }
                            }
                        }

                        // Navigation Host 导航主机
                        // 管理应用内的页面跳转
                        val navController = rememberNavController()
                        val toolsSession = remember { DawnToolsSession() }
                        val sharedRequest = sharedTimetableRequests.pending.firstOrNull()
                        fun ordinaryDocumentHandler(
                            origin: NavBackStackEntry,
                        ): suspend (Uri, () -> Boolean) -> Boolean = handleDocument@{ uri, isCurrent ->
                            val share = pickedDawnShare(uri, packageName, contentResolver)
                            if (!isCurrent() || navController.currentBackStackEntry != origin) return@handleDocument true
                            if (share == null) return@handleDocument false

                            val id = sharedTimetableRequests.enqueue(
                                share,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                            )
                            // 当前选择直接压在来源页上。排在其他收件后时由现有队列依次打开。
                            if (id != null && sharedTimetableRequests.pending.firstOrNull()?.id == id) {
                                navController.navigate("transfer_preview/$id")
                            }
                            true
                        }
                        var timetableNfcEntryAllowed by remember { mutableStateOf<Boolean?>(null) }
                        var widgetCourse by remember { mutableStateOf<CourseOccurrence?>(null) }
                        val widgetRequest = pendingWidgetCourse
                        LaunchedEffect(widgetRequest) {
                            if (widgetRequest == null) return@LaunchedEffect
                            widgetCourse = null
                            widgetCourse = runSuspendCatching {
                                scopedCourseDetails.get().load(
                                    widgetRequest.profileId, widgetRequest.semesterId, widgetRequest.courseId,
                                    widgetRequest.originalDate, widgetRequest.actualDate, widgetRequest.variant,
                                )
                            }.getOrNull()
                            if (widgetCourse == null) {
                                feedback.showToast(getString(R.string.widget_course_unavailable), FeedbackKind.WARNING)
                            }
                            pendingWidgetCourse = null
                        }
                        // 仅实时导航图过渡，启动决策与快照立即切换。
                        UpdateDepthNavHost(navController, pageDepth) {
                            // 课程表主页面
                            livePage("timetable") { entry ->
                                val timetableViewModel = remember {
                                    databaseStartupRuntime.runWhileReady {
                                        ViewModelProvider(this@MainActivity)[TimetableViewModel::class.java].also {
                                            timetableActions = it
                                        }
                                    }
                                } ?: return@livePage
                                SideEffect { timetableViewModel.updateActiveTimetable(currentTimetableContext) }
                                TimetableRoute(
                                    viewModel = timetableViewModel,
                                    uiState = currentTimetable,
                                    clock = viewModel.timetableClock,
                                    onSettingsClick = {
                                        navController.navigate("settings")
                                    },
                                    onAddClick = {
                                        navController.navigate("course_editor")
                                    },
                                    onImportClick = {
                                        if (navController.currentBackStackEntry == entry) {
                                            navController.navigate(timetableImportRoute(currentTimetableContext))
                                        }
                                    },
                                    onShareClick = {
                                        if (navController.currentBackStackEntry == entry) {
                                            navController.navigate(timetableShareRoute(currentTimetableContext))
                                        }
                                    },
                                    onReceiveClick = {
                                        if (navController.currentBackStackEntry == entry) {
                                            navController.navigate(TIMETABLE_RECEIVE_ROUTE)
                                        }
                                    },
                                    onDesktopReceiveAvailability = if (BuildConfig.DEBUG) {
                                        { available -> timetableNfcEntryAllowed = available }
                                    } else null,
                                    onCourseClick = { courseId ->
                                        // 传递 courseId 进行编辑，若为 0 或 null 则为新建
                                        navController.navigate("course_editor?courseId=$courseId")
                                    },
                                    onNavigateToQidiSync = {
                                        navController.navigate("zf_sync?provider=QIDI")
                                    },
                                    onNavigateToZfSync = {
                                        navController.navigate("zf_sync")
                                    },
                                    onOpenSyncCenter = { navController.navigate("edu_sync_center") },
                                    onOpenCollaboration = { navController.navigate("dawn_tools") },
                                    onQuickAdd = { slot ->
                                        navController.navigate(
                                            "course_editor?slotDay=${slot.date.toEpochDay()}&slotWeek=${slot.week}&slotSection=${slot.section}",
                                        )
                                    }
                                )
                            }
                            
                            registerNextStageDestinations(
                                feedback = feedback,
                                navController = navController,
                                context = this@MainActivity,
                                timetable = { currentTimetableContext },
                                fallbackSectionTimes = { activeSectionTimes },
                                scheduleSnapshots = { scheduleSnapshots.get() },
                                eduSync = { eduSync.get() },
                                eduEffects = { eduEffects.get() },
                                sharedTimetableRequests = sharedTimetableRequests,
                                session = toolsSession,
                                boundProvider = { timetableActions?.boundProvider?.collectAsStateWithLifecycle()?.value },
                            )
                            // 导入页面
                            livePage(
                                "import?targetProfileId={targetProfileId}",
                                arguments = listOf(navArgument("targetProfileId") {
                                    type = NavType.LongType
                                    defaultValue = 0L
                                }),
                            ) { entry ->
                                ImportScreen(
                                    qqGroup = officialQqGroup,
                                    targetProfileId = entry.arguments?.getLong("targetProfileId")?.takeIf { it > 0L },
                                    onOrdinaryDocument = ordinaryDocumentHandler(entry),
                                    onImportSuccess = {
                                        if (navController.currentBackStackEntry == entry) navController.popBackStack()
                                    },
                                )
                            }
                            livePage(
                                route = "shared_timetable/{requestId}",
                                arguments = listOf(navArgument("requestId") { type = NavType.LongType }),
                            ) { entry ->
                                val id = entry.arguments?.getLong("requestId")
                                val input = sharedTimetableRequests.pending.firstOrNull { it.id == id }
                                ImportScreen(
                                    qqGroup = officialQqGroup,
                                    sharedInput = input?.intent,
                                    onOrdinaryDocument = ordinaryDocumentHandler(entry),
                                    onSharedInputConsumed = { input?.let { sharedTimetableRequests.consume(it.id) } },
                                    onImportSuccess = { navController.popBackStack() },
                                )
                            }

                            // 设置页面
                            livePage("settings") { entry ->
                                val topEntry by navController.currentBackStackEntryAsState()
                                val provider = timetableActions?.boundProvider?.collectAsStateWithLifecycle()?.value
                                val eduTarget = observeActiveEduSyncTarget(currentTimetableContext?.scopeOrNull(), provider) {
                                    eduSync.get()
                                }
                                val eduHistory = key(eduTarget, provider) {
                                    val historyFlow = remember {
                                        eduTarget?.let { target ->
                                            eduSync.get().observeHistory(target).catch { failure ->
                                                if (failure is CancellationException || failure !is Exception) throw failure
                                                emit(emptyList())
                                            }
                                        } ?: flowOf(emptyList())
                                    }
                                    historyFlow.collectAsStateWithLifecycle(initialValue = emptyList()).value
                                }
                                val pendingReview = eduHistory.firstOrNull { run ->
                                    run.lease.target == eduTarget && run.lease.provider == provider &&
                                        run.state == EduSyncState.CONFLICT_PENDING && run.invalidation == null
                                }
                                val scheduleRevision by startupSnapshotRuntime.scheduleMutationRevision
                                    .collectAsStateWithLifecycle()
                                // 历史记录可能尚未标记过期，主页先只读复核其课表修订再展示数量。
                                val verifiedReview = key(pendingReview, scheduleRevision, activeSectionTimes) {
                                    produceState<EduSyncRun?>(initialValue = null) {
                                        val run = pendingReview ?: return@produceState
                                        val current = scheduleSnapshots.get().claimAtRevision(
                                            run.lease.target.scope, run.lease.revision, activeSectionTimes,
                                        ) { run }.getOrNull()
                                        value = (current as? ScheduleRevisionClaim.Current)?.value
                                    }.value
                                }
                                var hasWidgetInstances by remember { mutableStateOf<Boolean?>(null) }
                                var showWidgetManualAddHint by rememberSaveable { mutableStateOf(false) }
                                LaunchedEffect(entry) {
                                    // 每次设置页恢复到前台都重新查询，包括未返回结果的启动器确认页。
                                    entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                        WidgetLauncher.observePresence(applicationContext).collect { hasInstances ->
                                            hasWidgetInstances = hasInstances
                                            if (hasInstances) showWidgetManualAddHint = false
                                        }
                                    }
                                }
                                SettingsScreen(
                                    qqGroup = officialQqGroup,
                                    isNavigationTop = {
                                        topEntry?.id == entry.id && navController.currentBackStackEntry?.id == entry.id
                                    },
                                    onBackClick = {
                                        if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack()
                                    },
                                    onCheckUpdate = {
                                        if (canHandOffUpdate() &&
                                            updateViewModel.openUpdateOrCheck(BuildConfig.VERSION_NAME, currentVersionCode)
                                        ) {
                                            updateFocusEntry = UpdateFocusEntry.AboutCheck
                                        }
                                    },
                                    aboutUpdateState = updateUiState.toSettingsAboutUpdateState(),
                                    onShowCurrentVersion = {
                                        val opened = canHandOffUpdate() && updateViewModel.showCurrentVersionInfo(
                                            BuildConfig.VERSION_NAME,
                                            currentVersionCode,
                                            if (currentVersionCode == 141L && BuildConfig.VERSION_NAME == "2.0.0.00_beta_1") {
                                                getString(R.string.installed_release_notes_v2_beta_1)
                                            } else null,
                                        )
                                        if (opened) versionFocusEntry = UpdateFocusEntry.AboutVersion
                                        opened
                                    },
                                    updateCheckFocusRequester = updateCheckFocusRequester,
                                    updateVersionFocusRequester = updateVersionFocusRequester,
                                    onOpenProfileManager = {
                                        navController.navigate("profile_manager")
                                    },
                                    hasWidgetInstances = hasWidgetInstances,
                                    showWidgetManualAddHint = showWidgetManualAddHint,
                                    onAddWidget = {
                                        val result = WidgetLauncher.requestPin(this@MainActivity)
                                        showWidgetManualAddHint = result == WidgetLauncher.PinRequestResult.UNSUPPORTED
                                        if (result == WidgetLauncher.PinRequestResult.FAILED) {
                                            feedback.showToast(getString(R.string.widget_pin_failed), FeedbackKind.ERROR)
                                        }
                                    },
                                    onRefreshWidget = {
                                        WidgetLauncher.refreshNow(applicationContext)
                                        feedback.showToast(getString(R.string.widget_refresh_triggered), FeedbackKind.INFO)
                                    },
                                    onConfigureWidget = {
                                        if (!WidgetLauncher.openConfiguration(this@MainActivity)) {
                                            feedback.showToast(getString(R.string.widget_configure_unavailable), FeedbackKind.WARNING)
                                        }
                                    },
                                    onOpenReminderDiagnostics = {
                                        navController.navigate("reminder_diagnostics")
                                    },
                                    onOpenTransfer = { navController.navigate("transfer_hub") },
                                    onOpenCollaboration = { navController.navigate("collaborate_hub") },
                                    onOpenSmartAlarm = { navController.navigate("smart_alarm") },
                                    onOpenEduSync = { navController.navigate("edu_sync_center?fromSyncBackup=true") },
                                    eduPendingReview = verifiedReview,
                                    hasAvailableUpdate = verifiedAvailableUpdate?.let { info ->
                                        info.versionCode.toLong() > currentVersionCode &&
                                            (info.isForce || info.versionCode != settings.ignoredUpdateVersion)
                                    } == true,
                                )
                            }
                            livePage("reminder_diagnostics") {
                                ReminderDiagnosticsRoute(onBack = { navController.popBackStack() })
                            }

                            // 独立多课表管理页面，feature 仅接收导航回调。
                            livePage("profile_manager") {
                                ProfileManagementScreen(
                                    onBackClick = { navController.popBackStack() },
                                    onImport = { profileId ->
                                        navController.navigate("profile_import?targetProfileId=$profileId")
                                    },
                                    onShare = { profileId -> navController.navigate("transfer_hub?profileId=$profileId") },
                                )
                            }

                            // 从课表管理进入时显式携带目标 Profile；导入 ViewModel 会在页面进入时冻结该落点。
                            livePage(
                                route = "profile_import?targetProfileId={targetProfileId}",
                                arguments = listOf(navArgument("targetProfileId") {
                                    type = NavType.LongType
                                }),
                            ) { backStackEntry ->
                                ImportScreen(
                                    qqGroup = officialQqGroup,
                                    targetProfileId = backStackEntry.arguments?.getLong("targetProfileId") ?: 0L,
                                    onOrdinaryDocument = ordinaryDocumentHandler(backStackEntry),
                                    onImportSuccess = {
                                        navController.popBackStack("timetable", inclusive = false)
                                    },
                                )
                            }
                            

                            // 正方自动同步页面（复用同一实现）
                            livePage(
                                "zf_sync?provider={provider}",
                                arguments = listOf(navArgument("provider") {
                                    type = NavType.StringType
                                    defaultValue = SyncProviderType.ZF.name
                                }),
                            ) { entry ->
                                val provider = if (entry.arguments?.getString("provider") == SyncProviderType.QIDI.name)
                                    SyncProviderType.QIDI else SyncProviderType.ZF
                                QidiAutoSyncScreen(
                                    qqGroup = officialQqGroup,
                                    onBackClick = { navController.popBackStack() },
                                    onFinish = { navController.popBackStack() },
                                    provider = provider,
                                )
                            }
                            
                            // 课程编辑页面，支持添加新课程和编辑已有课程
                            // 使用可选参数 courseId，如果不传则默认为新建模式
                            livePage(
                                route = "course_editor?courseId={courseId}&slotDay={slotDay}&slotWeek={slotWeek}&slotSection={slotSection}",
                                arguments = listOf(navArgument("courseId") {
                                    type = NavType.StringType
                                    nullable = true
                                    defaultValue = null
                                }, navArgument("slotDay") {
                                    type = NavType.LongType
                                    defaultValue = Long.MIN_VALUE
                                }, navArgument("slotWeek") {
                                    type = NavType.IntType
                                    defaultValue = 0
                                }, navArgument("slotSection") {
                                    type = NavType.IntType
                                    defaultValue = 0
                                })
                            ) { backStackEntry ->
                                val courseId = backStackEntry.arguments?.getString("courseId")
                                val courseEditorViewModel: CourseEditorViewModel = hiltViewModel()
                                val course by courseEditorViewModel.course.collectAsStateWithLifecycle()
                                val currentSemesterId by courseEditorViewModel.currentSemesterId.collectAsStateWithLifecycle()
                                val currentSemesterWeekCount by courseEditorViewModel.currentSemesterWeekCount.collectAsStateWithLifecycle()
                                val hasValidTargetSemester by courseEditorViewModel.hasValidTargetSemester.collectAsStateWithLifecycle()
                                val editorOperationError by courseEditorViewModel.operationError.collectAsStateWithLifecycle()
                                val conflictPrompt by courseEditorViewModel.conflictPrompt.collectAsStateWithLifecycle()
                                val initialShortName by courseEditorViewModel.initialShortName.collectAsStateWithLifecycle()
                                val editorSaving by courseEditorViewModel.saving.collectAsStateWithLifecycle()
                                val shortNameRetryRequired by courseEditorViewModel.shortNameRetryRequired.collectAsStateWithLifecycle()
                                val editorCompleted by courseEditorViewModel.saveCompleted.collectAsStateWithLifecycle()
                                val editorLoadFailed by courseEditorViewModel.loadFailed.collectAsStateWithLifecycle()
                                val finishEditor: () -> Unit = {
                                    if (navController.currentBackStackEntry == backStackEntry) navController.popBackStack()
                                }
                                LaunchedEffect(backStackEntry, editorCompleted) {
                                    if (!editorCompleted) return@LaunchedEffect
                                    backStackEntry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                        if (navController.currentBackStackEntry == backStackEntry) {
                                            courseEditorViewModel.onSaveCompletionShown()
                                            navController.popBackStack()
                                        }
                                    }
                                }
                                val quickAdd = backStackEntry.arguments?.let { args ->
                                    val day = args.getLong("slotDay", Long.MIN_VALUE)
                                    val week = args.getInt("slotWeek")
                                    val section = args.getInt("slotSection")
                                    if (day != Long.MIN_VALUE && week > 0 && section > 0) {
                                        TimetableQuickAdd(LocalDate.ofEpochDay(day), week, section)
                                    } else null
                                }
                                LaunchedEffect(editorOperationError) {
                                    editorOperationError?.let {
                                        feedback.showToast(it, FeedbackKind.ERROR)
                                        courseEditorViewModel.onOperationErrorShown()
                                    }
                                }
                                
                                // 如果是编辑模式且课程数据尚未加载完成，显示 Loading
                                val isEditing = courseId != null && courseId != "0"
                                if (isEditing && course == null) {
                                    CourseEditorLoading(editorLoadFailed, courseEditorViewModel::loadExistingCourse, finishEditor)
                                } else {
                                    CourseEditorScreen(
                                        course = course,
                                        currentSemesterId = currentSemesterId,
                                        currentSemesterWeekCount = currentSemesterWeekCount,
                                        hasValidSemester = hasValidTargetSemester,
                                        quickAdd = quickAdd,
                                        conflictPrompt = conflictPrompt,
                                        onConflictAccepted = courseEditorViewModel::confirmConflict,
                                        onConflictDismissed = courseEditorViewModel::dismissConflict,
                                        onBackClick = finishEditor,
                                        initialShortName = initialShortName,
                                        saving = editorSaving,
                                        shortNameRetryRequired = shortNameRetryRequired,
                                        onRetryShortName = { courseEditorViewModel.retryShortName(courseEditorViewModel::onSaveCompleted) },
                                        onSaveClick = { newCourses, shortName ->
                                            courseEditorViewModel.saveCourses(
                                                courses = newCourses,
                                                shortName = shortName,
                                                onSaved = courseEditorViewModel::onSaveCompleted,
                                                onConflict = courseEditorViewModel::showSaveError,
                                            )
                                        }
                                    )
                                }
                            }
                        }
                        if (BuildConfig.DEBUG) {
                            val appDialogOpen by rememberUpdatedState(
                                releaseInfo != null || updateError != null || crashReport != null ||
                                    exhaustedMuteRecoveries.isNotEmpty(),
                            )
                            LaunchedEffect(navController, toolsSession) {
                                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                    DawnNfcHandoff.arrivals.collectLatest { arrival ->
                                        if (arrival == null || toolsSession.desktopNfcArrival === arrival) return@collectLatest
                                        val origin = navController.currentBackStackEntry
                                            ?: navController.currentBackStackEntryFlow.first()
                                        if (origin.destination.route != "timetable") {
                                            DawnNfcHandoff.discard(arrival)
                                            return@collectLatest
                                        }
                                        val allowed = snapshotFlow { timetableNfcEntryAllowed }.first { it != null }
                                        if (allowed != true || navController.currentBackStackEntry != origin ||
                                            appDialogOpen || pendingEduNotice != null || pendingWidgetCourse != null ||
                                            widgetCourse != null || sharedTimetableRequests.pending.isNotEmpty() ||
                                            DawnNfcHandoff.arrivals.value !== arrival
                                        ) {
                                            DawnNfcHandoff.discard(arrival)
                                            return@collectLatest
                                        }
                                        toolsSession.desktopNfcArrival = arrival
                                        navController.navigate(DESKTOP_NFC_RECEIVE_ROUTE)
                                    }
                                }
                            }
                        }
                        LaunchedEffect(sharedRequest?.id) {
                            val id = sharedRequest?.id ?: return@LaunchedEffect
                            if (sharedTimetableRequests.pending.firstOrNull()?.id != id) return@LaunchedEffect
                            val current = navController.currentBackStackEntry
                            val destination = if (sharedRequest.intent.type == DawnShareCodec.MIME_TYPE) {
                                "transfer_preview"
                            } else {
                                "shared_timetable"
                            }
                            if (current?.destination?.route != "$destination/{requestId}" ||
                                current.arguments?.getLong("requestId") != id
                            ) navController.navigate("$destination/$id")
                        }
                        LaunchedEffect(pendingEduNotice) {
                            val runId = pendingEduNotice ?: return@LaunchedEffect
                            navController.navigate("edu_notification/$runId") { launchSingleTop = true }
                            pendingEduNotice = null
                        }
                        widgetCourse?.let { occurrence ->
                            CourseDetailSheet(
                                course = occurrence.course,
                                occurrence = occurrence,
                                readOnly = true,
                                onDismissRequest = { widgetCourse = null },
                                onEditClick = {},
                                onRescheduleClick = {},
                                onUndoRescheduleClick = {},
                                onDeleteClick = {},
                            )
                        }

                        val pillInfo = if (canShowUpdates) when (releaseState) {
                            is UpdateUiState.Downloading -> releaseState.updateInfo.takeIf { releaseState.isBackgrounded }
                            is UpdateUiState.Verifying -> releaseState.updateInfo.takeIf { releaseState.isBackgrounded }
                            is UpdateUiState.ReadyToInstall -> releaseState.updateInfo.takeIf { releaseState.isBackgrounded }
                            else -> null
                        } else null
                        // 版本说明与更新业务独立；后台进度仍由根级胶囊维护。
                        UpdateLivePill(
                            info = pillInfo,
                            progressPercent = (releaseState as? UpdateUiState.Downloading)?.progressPercent,
                            isVerifying = releaseState is UpdateUiState.Verifying,
                            isReadyToInstall = releaseState is UpdateUiState.ReadyToInstall,
                            onClick = {
                                if (pillInfo != null && canShowUpdates && !updateSheetClosing &&
                                    updateViewModel.restoreForegroundDownload(releaseState)
                                ) updateFocusEntry = UpdateFocusEntry.LivePill
                            },
                            modifier = Modifier.align(Alignment.TopCenter),
                            focusRequester = updatePillFocusRequester,
                        )

                        if (releaseInfo != null) {
                            val available = (releaseState as? UpdateUiState.Available).takeIf { versionDetails == null }
                            val download = (releaseState as? UpdateUiState.Downloading).takeIf { versionDetails == null }
                            val ready = (releaseState as? UpdateUiState.ReadyToInstall).takeIf { versionDetails == null }
                            val verifying = versionDetails == null && releaseState is UpdateUiState.Verifying
                            val canBackground = !releaseInfo.isForce && (download != null || verifying)
                            fun dismissRelease(): Boolean = if (versionDetails != null) {
                                updateViewModel.dismissCurrentVersionInfo(versionDetails)
                            } else {
                                updateViewModel.dismissDialog(releaseState)
                            }
                            // 业务阶段复用窗口；主动说明结束后，待展示的发布抽屉拥有新窗口。
                            key(versionDetails) {
                                UpdateDialog(
                                    info = releaseInfo,
                                    onDismiss = { dismissRelease() },
                                    onUpdate = { available?.let(updateViewModel::downloadUpdate) },
                                    onIgnore = { available?.let(updateViewModel::ignoreVersion) },
                                    isUpdate = versionDetails == null,
                                    isDownloading = download != null,
                                    progressPercent = download?.progressPercent,
                                    onBackgroundDownload = if (canBackground) {
                                        { updateViewModel.minimizeDownloadToBackground(releaseState) }
                                    } else null,
                                    isVerifying = verifying,
                                    isReadyToInstall = ready != null,
                                    downloadBytesPerSecond = download?.bytesPerSecond,
                                    onInstallNow = ready?.let { { installReadyUpdate(it) } },
                                    onCancelDownload = if (download != null && !releaseInfo.isForce) {
                                        { updateViewModel.cancelDownload(download) }
                                    } else null,
                                    onClosingChanged = { updateSheetClosing = it },
                                    onCloseAction = { action ->
                                        when (action) {
                                            UpdateSheetCloseAction.Dismiss -> dismissRelease()
                                            UpdateSheetCloseAction.Skip -> available?.let(updateViewModel::ignoreVersion) == true
                                            UpdateSheetCloseAction.Background -> canBackground &&
                                                updateViewModel.minimizeDownloadToBackground(releaseState)
                                            UpdateSheetCloseAction.Retry -> false
                                        }
                                    },
                                    returnFocusRequester = if (versionDetails == null) {
                                        focusRequesterFor(updateFocusEntry)
                                    } else {
                                        focusRequesterFor(versionFocusEntry).takeIf { pendingReleaseInfo == null }
                                    },
                                )
                            }
                        }
                        if (updateError != null) {
                            fun retryError() =
                                updateViewModel.retryError(updateError, currentVersionCode, BuildConfig.VERSION_NAME)
                            key(updateError.presentationId) {
                                UpdateErrorDialog(
                                    qqGroup = officialQqGroup,
                                    message = updateError.message,
                                    onDismiss = { updateViewModel.dismissDialog(updateError) },
                                    fallbackDownloadPageUrl = updateError.fallbackDownloadPageUrl,
                                    onRetry = if (updateError.retry != null) ({ retryError() }) else null,
                                    diagnosticLog = updateError.diagnosticLog,
                                    isDownloadError = updateError.failedUpdate != null,
                                    onClosingChanged = { updateSheetClosing = it },
                                    onCloseAction = { action ->
                                        when (action) {
                                            UpdateSheetCloseAction.Dismiss -> updateViewModel.dismissDialog(updateError)
                                            UpdateSheetCloseAction.Retry -> retryError()
                                            else -> false
                                        }
                                    },
                                    returnFocusRequester = focusRequesterFor(updateFocusEntry)
                                        .takeUnless { updateError.failedUpdate?.isForce == true },
                                )
                            }
                        }

                        // 静音恢复责任来自持久 Store；即使通知权限关闭，前台仍必须可见且不可静默消失。
                        exhaustedMuteRecoveries.firstOrNull()?.let { recovery ->
                            // 权限页返回只刷新当前弹窗的按钮文字，仍在触发动作时读取实际权限。
                            fun canRestoreRinger(): Boolean =
                                Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                                    getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

                            var hasMuteAccess by remember { mutableStateOf(canRestoreRinger()) }
                            DisposableEffect(this@MainActivity) {
                                val observer = LifecycleEventObserver { _, event ->
                                    if (event == Lifecycle.Event.ON_RESUME) hasMuteAccess = canRestoreRinger()
                                }
                                lifecycle.addObserver(observer)
                                onDispose { lifecycle.removeObserver(observer) }
                            }
                            DawnConfirmDialog(
                                onDismissRequest = {},
                                onCancel = { viewModel.releaseMuteRecovery(recovery.key) },
                                dismissOnBackPress = false,
                                dismissOnClickOutside = false,
                                closeOnAction = false,
                                title = stringResource(R.string.mute_recovery_dialog_title),
                                message = stringResource(R.string.mute_recovery_dialog_content),
                                cancelText = stringResource(R.string.mute_recovery_release),
                                confirmText = stringResource(
                                    if (hasMuteAccess) R.string.mute_recovery_retry
                                    else R.string.mute_recovery_open_permission,
                                ),
                                onConfirm = {
                                    val hasAccess = canRestoreRinger()
                                    hasMuteAccess = hasAccess
                                    if (hasAccess) {
                                        viewModel.retryMuteRecovery(recovery.key)
                                    } else {
                                        try {
                                            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                        } catch (_: Exception) {
                                            // 系统设置页不可用时保留当前恢复面板，供用户稍后重试。
                                        }
                                    }
                                },
                            )
                        }

                        // 上次启动崩溃报告弹窗
                        // 关闭后 crashReport 置空，避免同一次 Composition 内重复弹出
                        crashReport?.let { report ->
                            CrashReportDialog(
                                report = report,
                                onDismiss = { crashReport = null }
                            )
                        }
                    }
                }
                DawnTheme(appSettings = settings, darkTheme = darkTheme) {
                    DawnFeedbackHost(feedback, liveContent)
                }
                }
                else -> {
                // 加载中，显示空白（被 Splash Screen 遮挡）
                Box(modifier = Modifier.fillMaxSize())
                }
            }
                }
                is DatabaseStartupUiDecision.Splash -> Box(modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** 在配置变更期间保留尚未交付给导入页的分享，已交付的输入不再重复解析。 */
private val TIMETABLE_FILE_MIME_TYPES = setOf(
    DawnShareCodec.MIME_TYPE,
    "text/calendar",
    "application/ics",
    "text/csv",
    "application/csv",
    "application/json",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
)

/** 仅接受系统课表文件的 content URI 或显式分享的 WakeUp 文本。 */
@Suppress("DEPRECATION")
private suspend fun importShareInput(intent: Intent?, appPackage: String, resolver: ContentResolver): Intent? {
    val action = intent?.action ?: return null
    if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND) return null
    if (action == Intent.ACTION_VIEW) {
        val uri = intent.data?.takeIf { isExternalContent(it, appPackage) } ?: return null
        val type = intent.type ?: withContext(Dispatchers.IO) { resolver.getType(uri) }
        val mime = type?.substringBefore(';')?.trim()?.lowercase()
        return if (mime in TIMETABLE_FILE_MIME_TYPES) Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime) else null
    }
    val mime = intent.type?.substringBefore(';')?.trim()?.lowercase() ?: return null
    if (mime in TIMETABLE_FILE_MIME_TYPES) {
        val uri = (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri)
            ?.takeIf { isExternalContent(it, appPackage) } ?: return null
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
    }
    if (mime != "text/plain" || intent.hasExtra(Intent.EXTRA_STREAM) ||
        intent.clipData?.let { it.itemCount == 1 && it.getItemAt(0).uri != null } == true
    ) return null
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf(String::isNotBlank)
        ?: return null
    return Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_TEXT, text)
}

/** MIME 与显示名仅用于选择收件入口，内容由互传流程验包。 */
internal fun isDawnShareDocument(mime: String? = null, displayName: String? = null): Boolean =
    mime?.substringBefore(';')?.trim()?.equals(DawnShareCodec.MIME_TYPE, ignoreCase = true) == true ||
        displayName?.trim()?.endsWith(DawnShareCodec.EXTENSION, ignoreCase = true) == true

/** SAF 只读元数据，沿用系统分享入口的 URI 边界与请求结构。 */
private suspend fun pickedDawnShare(uri: Uri, appPackage: String, resolver: ContentResolver): Intent? {
    if (!isExternalContent(uri, appPackage)) return null
    val recognized = withContext(Dispatchers.IO) {
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        if (isDawnShareDocument(mime)) return@withContext true
        val displayName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
        isDawnShareDocument(displayName = displayName)
    }
    if (!recognized) return null
    return importShareInput(Intent(Intent.ACTION_VIEW).setDataAndType(uri, DawnShareCodec.MIME_TYPE), appPackage, resolver)
}

/** 只比较授权边界所需的 scheme 与 provider，不解析文件路径。 */
internal fun isExternalContent(uri: Uri, appPackage: String): Boolean {
    val authority = uri.authority?.substringAfterLast('@') ?: return false
    return uri.scheme == ContentResolver.SCHEME_CONTENT && authority.isNotBlank() &&
        authority != appPackage && !authority.startsWith("$appPackage.")
}

/**
 * 调用者每次进入 STARTED 都重新收集，首次对账由 Widget 解析实际绑定。
 * 活动课表输入只负责当前回合的重复信号，无法证明非活动的固定绑定在后台期间没有修改。
 */
internal suspend fun reconcileWidgetInForeground(
    uiState: Flow<MainUiState>,
    scheduleMutationRevision: Flow<Long>,
    localDay: Flow<Pair<LocalDate, ZoneId>>,
    refresh: suspend () -> Unit,
) {
    combine(uiState, scheduleMutationRevision, localDay) { state, revision, date ->
        (state as? MainUiState.Success)?.let { WidgetForegroundInput(it, revision, date) }
    }.distinctUntilChanged().collectLatest { input ->
        if (input != null) refresh()
    }
}

/** 小组件在前台对账时关心的课表、日历、简称和本地日期。 */
private data class WidgetForegroundInput(
    val schedule: ScheduleRevision,
    val calendar: CourseCalendarPolicy?,
    val courseShortNames: Map<Long, String>,
    val mutationRevision: Long,
    val localDay: Pair<LocalDate, ZoneId>,
) {
    constructor(state: MainUiState.Success, mutationRevision: Long, localDay: Pair<LocalDate, ZoneId>) : this(
        state.scheduleRevision, state.calendarPolicy, state.settings.courseShortNames, mutationRevision, localDay,
    )
}

private enum class UpdateFocusEntry {
    /** 关于页的检查更新按钮。 */
    AboutCheck,
    /** 关于页的版本徽章。 */
    AboutVersion,
    /** 根内容的后台更新胶囊。 */
    LivePill,
}

/** 更新抽屉只缩放导航页面，根级胶囊与其他窗口使用原有坐标。 */
@Composable
private fun UpdateDepthNavHost(
    navController: NavHostController,
    pageDepth: State<Float>,
    builder: NavGraphBuilder.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    Box(Modifier.fillMaxSize().graphicsLayer {
        val scale = if (reducedMotion) 1f else pageDepth.value
        scaleX = scale
        scaleY = scale
    }) {
        DawnLiveNavHost(navController, builder)
    }
}


/** 记录真实绘制，后续启动工作从绘制回调返回主线程消息队列后再提交。 */
@Composable
private fun Modifier.onFirstStartupDraw(section: String, onDrawn: (() -> Unit)? = null): Modifier {
    val view = LocalView.current
    val callback by rememberUpdatedState(onDrawn)
    val firstDraw = remember(section) { AtomicBoolean(true) }
    return drawWithContent {
        if (!firstDraw.compareAndSet(true, false)) {
            drawContent()
        } else {
            Trace.beginSection(section)
            try {
                drawContent()
            } finally {
                Trace.endSection()
            }
            if (callback != null) view.post { callback?.invoke() }
        }
    }
}

/** 根数据流失败时的最小安全界面；此处不创建任何导航或功能 ViewModel。 */
@Composable
private fun MainRootErrorScreen(onRestart: () -> Unit) {
    StaticStartupTheme {
        StartupSafeContent(centered = true) {
            DawnSectionCard(
                title = stringResource(R.string.main_root_error_title),
                icon = Icons.Rounded.Warning,
            ) {
                Text(
                    stringResource(R.string.main_root_error_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    onClick = onRestart,
                ) {
                    Text(stringResource(R.string.main_root_error_restart))
                }
            }
        }
    }
}

private fun UpdateUiState.foregroundReleaseInfo(): UpdateInfo? = when (this) {
    is UpdateUiState.Available -> updateInfo.takeIf { isSheetVisible }
    is UpdateUiState.Downloading -> updateInfo.takeUnless { isBackgrounded }
    is UpdateUiState.Verifying -> updateInfo.takeUnless { isBackgrounded }
    is UpdateUiState.ReadyToInstall -> updateInfo.takeUnless { isBackgrounded }
    else -> null
}

private fun UpdateUiState.toSettingsAboutUpdateState(): SettingsAboutUpdateState {
    val update = when (this) {
        is UpdateUiState.Available -> updateInfo
        is UpdateUiState.Downloading -> updateInfo
        is UpdateUiState.Verifying -> updateInfo
        is UpdateUiState.ReadyToInstall -> updateInfo
        is UpdateUiState.InstallHandoff -> updateInfo
        UpdateUiState.Checking -> return SettingsAboutUpdateState.Checking
        is UpdateUiState.NoUpdate -> return SettingsAboutUpdateState.UpToDate
        else -> return SettingsAboutUpdateState.Idle
    }
    return SettingsAboutUpdateState.Available(formatUpdateShortVersion(update.versionName))
}
