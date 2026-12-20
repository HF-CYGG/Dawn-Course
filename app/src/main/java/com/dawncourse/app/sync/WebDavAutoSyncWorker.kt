package com.dawncourse.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dawncourse.core.data.repository.WebDavSyncRepositoryImpl
import com.dawncourse.core.data.repository.isWebDavWifi
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WebDavAutoSyncIntervalUnit
import com.dawncourse.core.domain.model.WebDavAutoSyncMode
import com.dawncourse.core.domain.model.WebDavUploadRequest
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.SettingsRepository
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlin.math.max

/**
 * WebDAV 自动同步 Worker
 *
 * 负责在后台触发“上传备份”，避免 UI 阻塞。
 */
@HiltWorker
class WebDavAutoSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val operationalDataGate: OperationalDataGate,
    private val settingsRepository: Lazy<SettingsRepository>,
    private val webDavSyncRepository: Lazy<WebDavSyncRepositoryImpl>
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val outcome = WebDavAutoSyncExecution.execute(
            readiness = { operationalDataGate.awaitReadiness(DATABASE_READY_AWAIT_TIMEOUT_MS) },
            availability = ::prepareUpload,
        )
        return when (outcome) {
            WebDavAutoSyncOutcome.SUCCESS -> Result.success()
            WebDavAutoSyncOutcome.RETRY -> Result.retry()
            WebDavAutoSyncOutcome.FAILURE -> Result.failure()
        }
    }

    private suspend fun prepareUpload(): WebDavAutoSyncAvailability {
        val settings = settingsRepository.get().settings.first()
        if (!settings.enableWebDavAutoSync) return WebDavAutoSyncAvailability.Disabled
        if (!settings.webDavAutoSyncWifiOnly) {
            return WebDavAutoSyncAvailability.Ready {
                webDavSyncRepository.get().uploadBackup(WebDavUploadRequest.Automatic) { canStart(wifiOnly = false) }
            }
        }

        // WorkManager 的约束只决定任务何时启动，这里固定整次上传使用的网络。
        val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return WebDavAutoSyncAvailability.AwaitingWifi
        val wifi = connectivity.activeNetwork?.takeIf(connectivity::isWebDavWifi)
            ?: return WebDavAutoSyncAvailability.AwaitingWifi
        return WebDavAutoSyncAvailability.Ready {
            webDavSyncRepository.get().uploadAutomaticBackupOnWifi(connectivity, wifi) { canStart(wifiOnly = true) }
        }
    }

    /** 取得同步锁后复核设置，变更策略时由下一次工作选择传输。 */
    private suspend fun canStart(wifiOnly: Boolean): Boolean {
        val settings = settingsRepository.get().settings.first()
        return settings.enableWebDavAutoSync && settings.webDavAutoSyncWifiOnly == wifiOnly
    }

    private companion object {
        const val DATABASE_READY_AWAIT_TIMEOUT_MS = 8_000L
    }
}

/**
 * WebDAV 自动同步调度器
 *
 * 根据用户配置选择一次性或周期任务。
 */
object WebDavAutoSyncScheduler {
    private const val TAG = "WebDavAutoSyncScheduler"
    private const val WORK_NAME = "WebDavAutoSyncWork"

    /**
     * 调度自动同步任务
     *
     * 开关关闭时会自动取消任务。
     *
     * 兜底原因：调用方（MainActivity 的 LaunchedEffect）已有兜底，
     * 但本方法也可能从其它入口调用，这里再加一层，保证任何调用方式都不会崩溃。
     * WorkManager.getInstance() 在未初始化时抛 IllegalStateException，
     * enqueue 在部分 OEM ROM 的 JobScheduler 配额超限时也可能抛异常。
     */
    fun schedule(context: Context, settings: AppSettings) {
        runCatching {
            if (!settings.enableWebDavAutoSync) {
                cancelInternal(context)
                return@runCatching
            }

            // 先清理旧任务，避免重复调度
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(WORK_NAME)
            val constraints = constraintsFor(settings.webDavAutoSyncWifiOnly)

            when (settings.webDavAutoSyncMode) {
                WebDavAutoSyncMode.FIXED_TIME -> scheduleFixedTime(context, settings.webDavAutoSyncFixedAt, constraints)
                WebDavAutoSyncMode.INTERVAL -> scheduleInterval(
                    context, settings.webDavAutoSyncIntervalValue, settings.webDavAutoSyncIntervalUnit, constraints,
                )
            }
        }.onFailure {
            Log.w(TAG, "schedule failed", it)
        }
    }

    /**
     * 取消自动同步任务
     */
    fun cancel(context: Context) {
        runCatching { cancelInternal(context) }.onFailure {
            Log.w(TAG, "cancel failed", it)
        }
    }

    private fun cancelInternal(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    private fun constraintsFor(wifiOnly: Boolean): Constraints {
        if (!wifiOnly) return Constraints.NONE
        val builder = Constraints.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val wifi = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            builder.setRequiredNetworkRequest(wifi, NetworkType.CONNECTED)
        } else {
            // API 26–27 只能调度到可联网时，实际 Wi-Fi 限制仍由 Worker 执行。
            builder.setRequiredNetworkType(NetworkType.CONNECTED)
        }
        return builder.build()
    }

    /**
     * 固定日期同步：一次性任务
     */
    private fun scheduleFixedTime(context: Context, timestamp: Long, constraints: Constraints) {
        if (timestamp <= 0L) return
        val delayMillis = max(0L, timestamp - System.currentTimeMillis())
        val request = OneTimeWorkRequestBuilder<WebDavAutoSyncWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * 间隔同步：周期任务
     *
     * WorkManager 最小周期为 15 分钟，因此会做下限保护。
     */
    private fun scheduleInterval(
        context: Context,
        value: Int,
        unit: WebDavAutoSyncIntervalUnit,
        constraints: Constraints,
    ) {
        val safeValue = max(1, value).toLong()
        val intervalMinutes = when (unit) {
            WebDavAutoSyncIntervalUnit.MINUTES -> safeValue
            WebDavAutoSyncIntervalUnit.HOURS -> safeValue * 60
            WebDavAutoSyncIntervalUnit.DAYS -> safeValue * 60 * 24
        }
        val safeIntervalMinutes = max(15L, intervalMinutes)
        val request = PeriodicWorkRequestBuilder<WebDavAutoSyncWorker>(
            safeIntervalMinutes,
            TimeUnit.MINUTES
        ).setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}
