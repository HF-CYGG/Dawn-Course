package com.dawncourse.app

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.dawncourse.app.crash.CrashReporter
import com.dawncourse.core.data.local.startup.DatabaseStartupRuntime
import com.dawncourse.core.data.local.startup.DatabaseRuntimeState
import com.dawncourse.core.data.repository.StartupSnapshotRuntime
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.timetable.notification.CourseStatusSurface
import com.dawncourse.feature.timetable.notification.FollowedCourseNotification
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import com.dawncourse.app.schedule.ScheduleEffectsWork
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.feature.alarm.invalidateStoredSmartAlarmPlans
import com.dawncourse.feature.alarm.SmartAlarmHost
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 应用程序入口类 (Application Class)
 *
 * 必须使用 @HiltAndroidApp 注解标记，以触发 Hilt 的代码生成。
 * Hilt 会生成一个基类 Application，充当应用级别的依赖容器。
 * 所有使用 Hilt 的模块都必须依赖此类。
 */
@HiltAndroidApp
class DawnApp : Application(), Configuration.Provider, SmartAlarmHost {
    @Inject
    lateinit var scheduleSnapshots: Lazy<ScheduleSnapshotRepository>

    @Inject
    lateinit var settingsRepository: Lazy<SettingsRepository>

    override suspend fun readCommittedAlarmDay(scope: ScheduleScope, date: LocalDate): ScheduleSnapshot? = withContext(Dispatchers.IO) {
        val gate = databaseStartupRuntime.get()
        if (gate.awaitReadiness(1_700) != OperationalDataReadiness.READY) return@withContext null
        val fallback = settingsRepository.get().settings.first().sectionTimes
        val snapshot = scheduleSnapshots.get().readSnapshot(scope, date, date, ZoneId.systemDefault(), fallback).getOrThrow()
        snapshot.takeIf { gate.readiness() == OperationalDataReadiness.READY }
    }

    override suspend fun requestAlarmReconciliation(scope: ScheduleScope) {
        ScheduleEffectsWork.signal(this, scope = scope)
    }

    override suspend fun withCurrentAlarmSnapshot(snapshot: ScheduleSnapshot, start: () -> Unit): Boolean {
        val gate = databaseStartupRuntime.get()
        if (gate.readiness() != OperationalDataReadiness.READY) return false
        val result = scheduleSnapshots.get().claimAtRevision(snapshot.scope, snapshot.revision, snapshot.fallbackSectionTimes) {
            if (gate.readiness() != OperationalDataReadiness.READY) false else {
                start()
                true
            }
        }.getOrThrow()
        return result is ScheduleRevisionClaim.Current && result.value
    }

    /** Hilt 为 WorkManager 创建带依赖的 Worker。 */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** 主进程唯一数据库启动 Runtime；隔离脚本进程不会启动它。 */
    @Inject
    lateinit var databaseStartupRuntime: Lazy<DatabaseStartupRuntime>

    /** 仅从 DataStore 和 no-backup 文件读取，绝不触发 AppDatabase 或 DAO。 */
    @Inject
    lateinit var startupSnapshotRuntime: Lazy<StartupSnapshotRuntime>

    /** 仅恢复态需要撤下旧的课程状态通知与展示边界。 */
    @Inject
    lateinit var courseStatusSurface: Lazy<CourseStatusSurface>

    /** 启动时仅安装 Activity 可见性回调，实况服务在后台按需读取系统与课表状态。 */
    @Inject
    lateinit var followedCourseNotification: Lazy<FollowedCourseNotification>

    /** 应用级根协程只记录异常类型，避免 collector 载荷或数据细节进入日志。 */
    private val startupRuntimeExceptionHandler = CoroutineExceptionHandler { _, failure ->
        Log.e(TAG, "startup runtime collector failed type=${failure.javaClass.simpleName}")
    }

    private val startupRuntimeScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + startupRuntimeExceptionHandler,
    )

    /** WorkManager 延迟初始化时读取的应用级配置。 */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // 全局崩溃捕获必须在这里安装，而不是 onCreate()：
        //
        // Android 进程启动顺序为
        //   Application.attachBaseContext() → 各 ContentProvider.onCreate() → Application.onCreate()
        //
        // androidx.startup.InitializationProvider 及其自动 App Startup 初始化器在 onCreate() 之前的
        // provider 阶段执行。冷启动白屏闪退恰恰可能发生在这一段——若等到 onCreate()
        // 再安装 handler，这段崩溃就永远落不了盘。
        CrashReporter.install(base)
    }

    override fun onCreate() {
        try {
            super.onCreate()
            requireHiltWorkerFactoryInjected()
            val processName = ApplicationProcessNameResolver.resolve(this)
            if (ApplicationProcessPolicy.shouldInitializeSystemSurfaces(packageName, processName)) {
                followedCourseNotification.get().observeActivityVisibility(this)
                // 观察安全状态，覆盖首次由后台入口按需打开数据库的进程。
                startupRuntimeScope.launch {
                    databaseStartupRuntime.get().state.collect { state ->
                        if (state is DatabaseRuntimeState.RecoveryRequired ||
                            state == DatabaseRuntimeState.StartupBlocked
                        ) {
                            DatabaseRecoverySurfaceTransition.execute(
                                publishSafeSystemSurface = {
                                    runCatching {
                                        WidgetSyncManager.enterRecoveryState(this@DawnApp)
                                    }.onFailure { failure ->
                                        Log.w(TAG, "enter recovery-safe Widget state failed type=${failure.javaClass.simpleName}")
                                    }
                                },
                                clearCourseStatus = {
                                    runSuspendCatching { courseStatusSurface.get().refresh() }
                                        .onSuccess { cleared ->
                                            if (!cleared) Log.w(TAG, "recovery-safe course status was not cleared")
                                        }
                                        .onFailure { failure ->
                                            Log.w(TAG, "clear recovery-safe course status failed type=${failure.javaClass.simpleName}")
                                        }
                                },
                                invalidateSnapshot = {
                                    startupSnapshotRuntime.get().invalidate()
                                    runSuspendCatching {
                                        invalidateStoredSmartAlarmPlans(this@DawnApp)
                                    }.onFailure { failure ->
                                        Log.w(TAG, "invalidate stored alarm plans failed type=${failure.javaClass.simpleName}")
                                    }
                                },
                            )
                        }
                    }
                }
            }
            hiltWorkerFactoryInitializationGate.markReady()
        } catch (cause: Throwable) {
            hiltWorkerFactoryInitializationGate.markFailed(cause)
            throw cause
        }
    }

    /**
     * Hilt 生成的 Application 会在此类调用 [super.onCreate] 时完成字段注入。
     * benchmark Provider 等待字段注入和恢复态监听任务提交，再访问 WorkManager。
     */
    private fun requireHiltWorkerFactoryInjected() {
        check(::workerFactory.isInitialized) {
            "DawnApp HiltWorkerFactory was not injected before Application.onCreate"
        }
    }

    companion object {
        private const val TAG = "DawnApp"
        private val hiltWorkerFactoryInitializationGate = DawnAppInitializationGate()

        /** 供仅 benchmark 源集的 Provider 等待完整的 Application 初始化。 */
        internal fun awaitBenchmarkInitialization(
            timeoutMillis: Long
        ): DawnAppInitializationGate.AwaitResult =
            hiltWorkerFactoryInitializationGate.await(timeoutMillis)
    }

}
