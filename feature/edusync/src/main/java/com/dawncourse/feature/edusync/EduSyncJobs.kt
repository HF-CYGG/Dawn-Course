package com.dawncourse.feature.edusync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.dawncourse.core.domain.edusync.EduSyncAuthorizedProvider
import com.dawncourse.core.domain.edusync.EduSyncCapability
import com.dawncourse.core.domain.edusync.EduSyncFetchResult
import com.dawncourse.core.domain.edusync.EduSyncMode
import com.dawncourse.core.domain.edusync.EduSyncRemoteSnapshot
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncTarget
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/** App 根据真实可用的公开前台入口声明能力，未登记的来源保持 L0。 */
fun eduSyncCapability(hasAuthorizedForegroundEntry: Boolean): EduSyncCapability =
    if (hasAuthorizedForegroundEntry) EduSyncCapability.L1 else EduSyncCapability.L0

/** 默认集合为空。App 仅在来源独立验证通过后注册可后台运行的适配器。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class EduSyncProviderModule {
    @Multibinds
    abstract fun authorizedProviders(): Set<EduSyncAuthorizedProvider>

    @Multibinds
    abstract fun commitListeners(): Set<EduSyncCommitListener>
}

/** App 在提交后调度已存在的课表效果；重复请求使用同一运行 ID 和修订。 */
fun interface EduSyncCommitListener {
    suspend fun onCommitted(run: EduSyncRun)
}

/** 前台现有授权器和后台合格适配器共用领域运行记录。 */
class EduSyncJobs @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: EduSyncRepository,
    private val providers: Set<@JvmSuppressWildcards EduSyncAuthorizedProvider>,
    private val commitListeners: Set<@JvmSuppressWildcards EduSyncCommitListener>,
) {
    fun capability(provider: SyncProviderType?, hasAuthorizedForegroundEntry: Boolean): EduSyncCapability =
        if (provider != null && providers.singleOrNull { it.provider == provider } != null) EduSyncCapability.L2
        else eduSyncCapability(hasAuthorizedForegroundEntry)

    /** App 收到运行参数后走现有可见的授权流程。 */
    suspend fun startForeground(target: EduSyncTarget): Result<EduSyncRun> = runSuspendCatching {
        val queued = repository.enqueue(target, EduSyncMode.FOREGROUND).getOrThrow()
        repository.verifyFetchLease(queued.id).getOrThrow()
        repository.reportStage(queued.id, EduSyncState.FETCHING).getOrThrow()
    }

    /** 既有可见教务流程在用户明确选定且验证过远端学期后可取得新审阅的运行 ID。 */
    suspend fun beginVerifiedForeground(target: EduSyncTarget, remoteTermKey: String): Result<EduSyncRun> = runSuspendCatching {
        repository.pinRemoteTerm(target, remoteTermKey).getOrThrow()
        startForeground(target).getOrThrow()
    }

    /** 可见授权页只提交已验证的领域数据。 */
    suspend fun completeForeground(runId: String, snapshot: EduSyncRemoteSnapshot): Result<EduSyncRun> = runSuspendCatching {
        val run = requireNotNull(repository.readRun(runId))
        check(run.mode == EduSyncMode.FOREGROUND)
        repository.reportStage(runId, EduSyncState.PARSING).getOrThrow()
        repository.acceptSnapshot(runId, snapshot).getOrThrow().also { run ->
            // 已提交结果由持久状态承接，派发失败不会把已写入的课表伪装成未提交。
            runSuspendCatching { publishCommit(run) }
        }
    }

    suspend fun foregroundFailed(runId: String, stage: EduSyncState): Result<EduSyncRun> = runSuspendCatching {
        val run = requireNotNull(repository.readRun(runId))
        check(run.mode == EduSyncMode.FOREGROUND && stage in PROVIDER_OUTCOMES + EduSyncState.CANCELED)
        repository.reportStage(runId, stage).getOrThrow()
    }

    /** 调度参数只有本地运行 ID，提供者必须重新通过固定作用域完成认证。 */
    suspend fun enqueueBackground(target: EduSyncTarget, provider: SyncProviderType): Result<EduSyncRun> = runSuspendCatching {
        require(providers.singleOrNull { it.provider == provider } != null) { "该来源仅支持前台授权" }
        val run = repository.enqueue(target, EduSyncMode.BACKGROUND).getOrThrow()
        require(run.lease.provider == provider) { "后台教务来源绑定已变化" }
        if (run.state == EduSyncState.NEEDS_AUTHENTICATION) return@runSuspendCatching run
        val request = OneTimeWorkRequestBuilder<EduSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(EduSyncWorker.RUN_ID to run.id)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("timetable-sync:${target.sourceBindingId}",
            ExistingWorkPolicy.APPEND_OR_REPLACE, request).await()
        run
    }

    /** Worker 与前台路线分别受各自的权限入口约束。 */
    internal suspend fun executeBackground(runId: String): EduSyncState {
        val run = repository.readRun(runId) ?: return EduSyncState.VALIDATION_FAILED
        check(run.mode == EduSyncMode.BACKGROUND)
        if (run.state == EduSyncState.COMMITTING) return repository.resumeCommit(runId).getOrThrow().also { publishCommit(it) }.state
        if (run.state == EduSyncState.NOTIFYING) return run.also { publishCommit(it) }.state
        if (run.state !in RESTARTABLE) return run.state
        val provider = providers.singleOrNull { it.provider == run.lease.provider }
        if (run.lease.credentialGeneration == null || provider == null) {
            return repository.reportStage(runId, EduSyncState.NEEDS_AUTHENTICATION).getOrThrow().state
        }
        val current = repository.reportStage(runId, EduSyncState.FETCHING).getOrThrow()
        if (repository.verifyFetchLease(runId).isFailure) {
            return repository.reportStage(runId, EduSyncState.VALIDATION_FAILED).getOrThrow().state
        }
        val result = try {
            provider.fetch(current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            EduSyncFetchResult.Unavailable(EduSyncState.NETWORK_FAILED)
        }
        return when (result) {
            is EduSyncFetchResult.Complete -> {
                repository.reportStage(runId, EduSyncState.PARSING).getOrThrow()
                repository.acceptSnapshot(runId, result.snapshot).getOrThrow().also { publishCommit(it) }.state
            }
            is EduSyncFetchResult.Unavailable -> {
                require(result.stage in PROVIDER_OUTCOMES) { "教务适配器返回了无效状态" }
                repository.reportStage(runId, result.stage).getOrThrow().state
            }
        }
    }

    internal suspend fun markRetry(runId: String) = repository.reportStage(runId, EduSyncState.RETRY_SCHEDULED)

    internal suspend fun needsBackgroundEffects(runId: String) = repository.readRun(runId)?.state == EduSyncState.NOTIFYING

    internal suspend fun publishCommit(run: EduSyncRun) {
        if (run.state == EduSyncState.NOTIFYING && commitListeners.isNotEmpty()) {
            val current = repository.verifyEffectLease(run.id).getOrThrow()
            commitListeners.forEach { it.onCommitted(current) }
        }
    }

    private companion object {
        val PROVIDER_OUTCOMES = setOf(EduSyncState.NEEDS_AUTHENTICATION, EduSyncState.NEEDS_CAMPUS_NETWORK,
            EduSyncState.PARSE_FAILED, EduSyncState.VALIDATION_FAILED, EduSyncState.NETWORK_FAILED)
        val RESTARTABLE = setOf(EduSyncState.QUEUED, EduSyncState.RETRY_SCHEDULED, EduSyncState.FETCHING,
            EduSyncState.PARSING, EduSyncState.VALIDATING, EduSyncState.DIFFING)
    }
}

/** 不启动 WebView，不缓存或传递网页凭据。 */
@HiltWorker
class EduSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val readiness: OperationalDataGate,
    private val jobs: dagger.Lazy<EduSyncJobs>,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val runId = inputData.getString(RUN_ID) ?: return Result.failure()
        if (readiness.awaitReadiness(8_000) != OperationalDataReadiness.READY) return Result.retry()
        return try {
            val handler = jobs.get()
            val state = handler.executeBackground(runId)
            if (state == EduSyncState.NETWORK_FAILED && runAttemptCount < 3 && handler.markRetry(runId).isSuccess) {
                Result.retry()
            } else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (runAttemptCount < 3 && jobs.get().needsBackgroundEffects(runId)) Result.retry() else Result.failure()
        }
    }

    internal companion object { const val RUN_ID = "edu_sync_run_id" }
}
