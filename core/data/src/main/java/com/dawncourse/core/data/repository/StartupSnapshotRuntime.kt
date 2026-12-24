package com.dawncourse.core.data.repository

import com.dawncourse.core.data.local.startup.DawnStartupTrace
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.core.domain.model.contentIdentity
import com.dawncourse.core.domain.repository.StartupSnapshotReadResult
import com.dawncourse.core.domain.repository.StartupSnapshotRepository
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 冷启动快照的稳定可观察状态；它与数据库 Runtime 平行且不持有数据库句柄。 */
sealed interface StartupSnapshotRuntimeState {
    data object Loading : StartupSnapshotRuntimeState
    data class Available(val snapshot: StartupSnapshot) : StartupSnapshotRuntimeState
    data object Missing : StartupSnapshotRuntimeState
}

/** 实时复核对本次缓存的决定。 */
sealed interface StartupSnapshotRefresh {
    /** 活动课表已经变更，本次采集放弃。 */
    data object Skip : StartupSnapshotRefresh

    /** 当前课表的日历不能由基表快照表示，撤下内存和磁盘旧缓存。 */
    data object Discard : StartupSnapshotRefresh

    /** 缓存当前课表经过复核的完整投影。 */
    data class Replace(val snapshot: StartupSnapshot) : StartupSnapshotRefresh
}

/**
 * 应用级启动快照 Runtime。
 *
 * Profile 复核只读 `active_profile_id` DataStore，绝不通过 Repository 或 DAO 回读 Room；
 * 因此数据库迁移、损坏或恢复门禁期间，快照路径也不会意外提前开库。
 */
@Singleton
class StartupSnapshotRuntime(
    private val repository: StartupSnapshotRepository,
    private val activeProfileSelectionStore: ActiveProfileSelectionStore,
    private val nowEpochMillis: () -> Long,
    private val zoneId: () -> String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val invalidated = AtomicBoolean(false)
    private val visibleSnapshotReleased = AtomicBoolean(false)
    /** 新请求先登记 generation，再排队进入写入 mutex，保证 B 可以淘汰仍在执行的 A。 */
    private val mutationGeneration = AtomicLong(0L)
    /** replace 与 Recovery 删除共用同一串行区，删除一定发生在已开始的写入之后。 */
    private val mutationMutex = Mutex()
    /** 只在快照锁内访问。日历事务期间允许等待实时数据，禁止旧基表发布或重新落盘。 */
    private var scheduleEpoch = 0L
    private var activeScheduleMutations = 0
    private val mutableScheduleMutationRevision = MutableStateFlow(0L)
    @Volatile private var readJob: Job? = null
    /** 只在 [mutationMutex] 内读写；用于跳过内容未变的重复加密写入。 */
    private var lastCommitted: CommittedSnapshot? = null
    /** 仅当显式撤下已成功完成，且之后未领取写入或收到数据变更时成立。 */
    private var cacheDiscarded = false
    private val mutableState = MutableStateFlow<StartupSnapshotRuntimeState>(StartupSnapshotRuntimeState.Loading)

    /** UI 与 Splash 只订阅这个稳定 StateFlow，不直接访问文件或 Keystore。 */
    val state: StateFlow<StartupSnapshotRuntimeState> = mutableState.asStateFlow()
    /** 日历事务结束后，实时 Root 可为仍适用快照的活动学期更新缓存。 */
    val scheduleMutationRevision: StateFlow<Long> = mutableScheduleMutationRevision.asStateFlow()

    /** 首次需要快照的调用方启动一次独立于数据库的读取。 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        readJob = scope.launch {
            val (epoch, generation) = mutationMutex.withLock {
                if (invalidated.get() || activeScheduleMutations != 0) return@launch
                scheduleEpoch to mutationGeneration.get()
            }
            val result = runCatching {
                DawnStartupTrace.asyncSection(DawnStartupTrace.SNAPSHOT_READ) {
                    repository.read(
                        expectedProfileId = activeProfileSelectionStore.activeProfileId.first(),
                        nowEpochMillis = nowEpochMillis(),
                        expectedZoneId = zoneId(),
                    )
                }
            }.getOrDefault(StartupSnapshotReadResult.Missing)
            // Recovery/Blocked 可能在 Keystore/文件读取期间到达。此时晚到的可用结果绝不能
            // 重新暴露已撤下的快照，即使底层读取实现没有协作响应 cancel。
            mutationMutex.withLock {
                if (!invalidated.get() && scheduleEpoch == epoch) {
                    if (!visibleSnapshotReleased.get()) {
                        mutableState.value = when (result) {
                            is StartupSnapshotReadResult.Available -> StartupSnapshotRuntimeState.Available(result.snapshot)
                            StartupSnapshotReadResult.Missing -> StartupSnapshotRuntimeState.Missing
                        }
                        if (invalidated.get() || visibleSnapshotReleased.get()) {
                            mutableState.value = StartupSnapshotRuntimeState.Missing
                        }
                    }
                    // 播种磁盘快照的指纹，避免首次实时渲染重复加密相同内容。
                    if (lastCommitted == null && generation == mutationGeneration.get() &&
                        result is StartupSnapshotReadResult.Available
                    ) {
                        lastCommitted = CommittedSnapshot.of(result.snapshot)
                    }
                }
            }
        }
    }

    /** 只提交调用时仍为 latest 的完整快照；副作用由调用方之外的单一实时对账路径负责。 */
    suspend fun replaceLatest(snapshot: StartupSnapshot): Boolean = replaceLatest { snapshot }

    /** 在采集数据库前领取代际。采集时不持有快照锁，避免与活动课表锁交叉等待。 */
    suspend fun replaceLatest(buildSnapshot: suspend () -> StartupSnapshot?): Boolean = refreshLatest {
        val snapshot = buildSnapshot()
        if (snapshot == null) StartupSnapshotRefresh.Skip else StartupSnapshotRefresh.Replace(snapshot)
    }

    suspend fun refreshLatest(buildRefresh: suspend () -> StartupSnapshotRefresh): Boolean =
        refreshLatest(StartupSnapshotRefresh.Skip, buildRefresh)

    /**
     * 撤下与替换使用同一门禁。实时聚合只提供去重提示，正式写入仍由 [buildRefresh] 复核。
     * 只有磁盘已有同内容且尚未到续写点，或上次已成功撤下时，才跳过重复读取实时数据。
     */
    suspend fun refreshLatest(
        expected: StartupSnapshotRefresh,
        buildRefresh: suspend () -> StartupSnapshotRefresh,
    ): Boolean {
        if (invalidated.get()) return false
        val requestGeneration = mutationGeneration.incrementAndGet()
        val expectedIdentity = (expected as? StartupSnapshotRefresh.Replace)?.let {
            withContext(Dispatchers.Default) { it.snapshot.contentIdentity() }
        }
        mutationMutex.withLock {
            if (!canReplace(requestGeneration)) return false
            if (expected == StartupSnapshotRefresh.Discard && cacheDiscarded) return true
            if (expectedIdentity != null && isFresh(expectedIdentity)) return true
        }
        val refresh = buildRefresh()
        if (refresh !is StartupSnapshotRefresh.Replace) {
            return mutationMutex.withLock {
                if (!canReplace(requestGeneration) || refresh != StartupSnapshotRefresh.Discard) return@withLock false
                if (cacheDiscarded) return@withLock true
                scheduleEpoch++
                lastCommitted = null
                mutableState.value = StartupSnapshotRuntimeState.Missing
                withContext(NonCancellable) { repository.invalidate() }
                cacheDiscarded = true
                true
            }
        }
        val snapshot = refresh.snapshot
        // 正式快照的内容指纹在锁外计算，进锁后再复核代际与续写条件。
        val candidate = withContext(Dispatchers.Default) { CommittedSnapshot.of(snapshot) }
        return mutationMutex.withLock {
            if (!canReplace(requestGeneration)) return@withLock false
            // 内容未变时不重复付出 Keystore + AES-GCM + 原子写的代价；但仍必须在既有快照
            // 临近过期前续写一次，否则长期不改课表的用户会在 TTL 到期后失去冷启动加速。
            if (isFresh(candidate.identity)) {
                return@withLock true
            }
            // 原子写可能已经改变文件，但在结束时因更新的请求被判为过时。不能继续拿旧指纹去重。
            cacheDiscarded = false
            lastCommitted = null
            val replaced = try {
                repository.replace(snapshot)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                false
            }
            if (!replaced || invalidated.get() || mutationGeneration.get() != requestGeneration) {
                return@withLock false
            }
            lastCommitted = candidate
            true
        }
    }

    /** 只从快照锁内判断是否允许提交该次采集。 */
    private fun canReplace(requestGeneration: Long): Boolean =
        !invalidated.get() && activeScheduleMutations == 0 && mutationGeneration.get() == requestGeneration

    private fun isFresh(identity: StartupSnapshotRevision): Boolean = lastCommitted?.let {
        it.identity == identity && nowEpochMillis() < it.refreshAfterEpochMillis
    } == true

    /**
     * 改写日历、替换课表或恢复前，撤下内存快照并确认已删除磁盘文件。
     * 数据事务执行期间继续阻止重新落盘。调用方可持有数据层锁，本方法不读 Room。
     */
    suspend fun <T> withScheduleMutation(block: suspend () -> T): T {
        mutationMutex.withLock {
            scheduleEpoch++
            mutationGeneration.incrementAndGet()
            mutableState.value = StartupSnapshotRuntimeState.Missing
            lastCommitted = null
            cacheDiscarded = false
            repository.invalidate()
            activeScheduleMutations++
        }
        return try {
            block()
        } finally {
            withContext(NonCancellable) {
                mutationMutex.withLock {
                    activeScheduleMutations--
                    mutableScheduleMutationRevision.value += 1
                }
            }
        }
    }

    /**
     * Recovery/Blocked 的写入否决。先同步关闭未来 replace、递增代际并撤下 UI，再在与
     * replace 同一 mutex 中完成删除；已进入 repository.replace 的旧请求也不能在删除后重写。
     */
    suspend fun invalidate() {
        invalidated.set(true)
        visibleSnapshotReleased.set(true)
        mutationGeneration.incrementAndGet()
        readJob?.cancel()
        mutableState.value = StartupSnapshotRuntimeState.Missing
        withContext(NonCancellable) {
            mutationMutex.withLock {
                runCatching { repository.invalidate() }
                mutableState.value = StartupSnapshotRuntimeState.Missing
                // 文件已删除；即使后续内容相同也不能再判重跳过。
                lastCommitted = null
            }
        }
    }

    /** 已落盘快照的内容指纹与续写时刻；不持有快照本体，避免延长大对象生命周期。 */
    private data class CommittedSnapshot(
        val identity: StartupSnapshotRevision,
        val refreshAfterEpochMillis: Long,
    ) {
        companion object {
            /** 过半 TTL 后允许续写，使未变更内容最多每半个 TTL 重写一次。 */
            fun of(snapshot: StartupSnapshot): CommittedSnapshot = CommittedSnapshot(
                identity = snapshot.contentIdentity(),
                refreshAfterEpochMillis =
                    snapshot.expiresAtEpochMillis - StartupSnapshot.TTL_MILLIS / 2,
            )
        }
    }

    /** 实时 Root 已稳定渲染后释放大快照引用；绝不删除刚刚替换的 no-backup 文件。 */
    fun releaseVisibleSnapshot() {
        visibleSnapshotReleased.set(true)
        mutableState.value = StartupSnapshotRuntimeState.Missing
    }
}
