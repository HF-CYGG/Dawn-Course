package com.dawncourse.feature.widget

import android.content.Context
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.currentState
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.action.ActionParameters
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.datastore.preferences.core.Preferences
import com.dawncourse.feature.widget.R
import com.dawncourse.core.data.repository.StartupSnapshotRuntime
import com.dawncourse.core.data.repository.StartupSnapshotRuntimeState
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.feature.widget.policy.WidgetContentSource
import com.dawncourse.feature.widget.policy.WidgetContentDecision
import com.dawncourse.feature.widget.policy.WidgetContentSourcePolicy
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 桌面小组件 (Widget) 主入口
 *
 * 使用 Jetpack Glance 构建。
 * 负责展示当天的课程信息，支持多尺寸响应式布局。
 *
 * 主要功能：
 * 1. 获取当前学期、设置和今日课程数据
 * 2. 根据 Widget 尺寸自动切换展示布局
 * 3. 过滤非当前周次或非当日的课程
 */
internal data class WidgetTimelineResolution(
    val timeline: WidgetTimeline,
    val source: WidgetContentSource,
)

/** 一次刷新只发布当前实例与当前绑定匹配的数据。Recovery 统一覆盖所有实例。 */
internal data class WidgetContentBatch(
    val instances: Map<Int, Pair<WidgetBinding, WidgetTimelineResolution>> = emptyMap(),
    val fallback: WidgetTimelineResolution? = null,
    val startupRevision: StartupSnapshotRevision? = null,
) {
    /** 宿主传入设备本地日时，旧课程直接退回准备态，恢复投影仍有最高优先级。 */
    fun resolve(
        id: Int,
        binding: WidgetBinding,
        availableStartupRevision: StartupSnapshotRevision? = null,
        widgetDate: LocalDate? = null,
    ): WidgetTimelineResolution? {
        val resolution = fallback ?: instances[id]?.takeIf { it.first == binding }?.second ?: return null
        if (resolution.source == WidgetContentSource.RECOVERY_SAFE_UI) return resolution
        if (widgetDate != null && resolution.timeline.today != widgetDate) return null
        if (resolution.source == WidgetContentSource.STARTUP_SNAPSHOT &&
            (startupRevision == null || startupRevision != availableStartupRevision)
        ) return null
        return resolution
    }

    /** 只对已发布的旧课次批次发起日期补刷，避免准备态继续派生重试。 */
    fun needsDateRefresh(widgetDate: LocalDate): Boolean = !isRecoverySafe && instances.values.any { (_, result) ->
        result.timeline.today != widgetDate &&
            (result.source == WidgetContentSource.DATABASE || result.source == WidgetContentSource.STARTUP_SNAPSHOT)
    }

    val nextUpdateMillis: Long?
        get() = instances.values.mapNotNull { it.second.timeline.nextUpdateMillis }.minOrNull()

    val usedStartupSnapshot: Boolean
        get() = instances.values.any { it.second.source == WidgetContentSource.STARTUP_SNAPSHOT }

    val awaitingTrustedData: Boolean
        get() = usedStartupSnapshot || fallback?.source == WidgetContentSource.STARTING_RETRY ||
            instances.values.any { it.second.source == WidgetContentSource.STARTING_RETRY }

    /** 恢复态在这个进程里保持关闭，直到受控重启。 */
    val isRecoverySafe: Boolean
        get() = fallback?.source == WidgetContentSource.RECOVERY_SAFE_UI

    /** 宿主请求重投时，应用已请求过相同画面也不能跳过。 */
    fun shouldUpdateLauncher(previous: WidgetContentBatch?, skipUnchanged: Boolean): Boolean =
        !skipUnchanged || previous == null || !hasSameVisibleContent(previous)

    /** 时间戳与下一唤醒是刷新元数据，不构成 Launcher 内容版本。 */
    fun hasSameVisibleContent(other: WidgetContentBatch): Boolean {
        fun WidgetTimelineResolution.withoutRefreshMetadata() = copy(
            timeline = timeline.copy(nextUpdateMillis = null, resolvedAtMillis = null),
        )
        return startupRevision == other.startupRevision &&
            fallback?.withoutRefreshMetadata() == other.fallback?.withoutRefreshMetadata() &&
            instances.mapValues { (_, value) -> value.first to value.second.withoutRefreshMetadata() } ==
            other.instances.mapValues { (_, value) -> value.first to value.second.withoutRefreshMetadata() }
    }
}

/** 当前代际的最终内容与 Glance 请求交接结果。 */
internal data class WidgetTimelineDelivery(val batch: WidgetContentBatch, val delivered: Boolean)

/** 数据未复核之前，只能先投递准备或恢复状态。同一代际失效后停止发布。 */
internal suspend fun deliverWidgetTimeline(
    replayCandidate: WidgetContentBatch?,
    forceUpdate: Boolean,
    publish: (WidgetContentBatch) -> Boolean,
    requestUpdate: suspend (WidgetContentBatch, force: Boolean) -> Boolean,
    commitBoundary: suspend (triggerAtMillis: Long?) -> Unit = {},
    resolve: suspend () -> WidgetContentBatch,
): WidgetTimelineDelivery? {
    val firstFrame = replayCandidate?.takeIf {
        it.isRecoverySafe || it.fallback?.source == WidgetContentSource.STARTING_RETRY
    }
    val firstFrameDelivered = if (firstFrame != null) {
        if (!publish(firstFrame)) return null
        requestUpdate(firstFrame, true)
    } else {
        false
    }
    val batch = resolve()
    if (!publish(batch)) return null
    val delivered = if (firstFrame?.hasSameVisibleContent(batch) == true) {
        firstFrameDelivered
    } else {
        requestUpdate(batch, forceUpdate || firstFrame != null)
    }
    // NOTE: Glance 未接收时保留旧 claim，持久补投仍须处理同一个已到期期限。
    if (delivered && !batch.awaitingTrustedData) commitBoundary(batch.nextUpdateMillis)
    return WidgetTimelineDelivery(batch, delivered)
}

class DawnWidget : GlanceAppWidget(errorUiLayout = R.layout.widget_render_error) {

    companion object {
        private const val TAG = "DawnWidget"
        private const val SNAPSHOT_WAIT_MILLIS = 250L
        private const val DATABASE_WAIT_MILLIS = 1_500L
    }

    override val sizeMode = SizeMode.Responsive(SchemeCWidgetSizes)
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val startupRuntime = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
            .startupSnapshotRuntime()
        val retryRequestedOn = AtomicReference<LocalDate?>(null)
        fun retryOnceOn(date: LocalDate) {
            // 响应式尺寸共享同一次 session；只从首帧或已提交的组合副作用发一次入队。
            if (retryRequestedOn.getAndSet(date) != date) WidgetSyncManager.scheduleStartupRetry(context)
        }
        val currentBatch = WidgetSyncManager.widgetTimelineState.value
        val widgetDate = LocalDate.now()
        if (currentBatch?.needsDateRefresh(widgetDate) == true ||
            (currentBatch?.fallback == null && currentBatch?.instances?.containsKey(appWidgetId) != true)
        ) {
            // 尺寸变化等系统回调可能在冷进程直接创建 session。先渲染准备态，
            // 内容交由同一 Worker 解析，避免 provideGlance 再次登记更新代际。
            retryOnceOn(widgetDate)
        }
        provideContent {
            // Glance 1.1.x 的活跃 session 不会在 update 时重跑 provideGlance 外层；
            // 共享 StateFlow 让新 snapshot/live 结果进入现有 composition。
            val latestContent by WidgetSyncManager.widgetTimelineState.collectAsState()
            val startupState by startupRuntime.state.collectAsState()
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val today = now.atZone(zone).toLocalDate()
            val startupRevision = startupState.visibleSnapshot(zone, now.toEpochMilli())?.revision
            val preferences = currentState<Preferences>()
            val binding = WidgetBinding.readFrom(preferences)
            if (latestContent?.needsDateRefresh(today) == true) {
                LaunchedEffect(today) {
                    if (LocalDate.now() == today && WidgetSyncManager.widgetTimelineState.value?.needsDateRefresh(today) == true) {
                        retryOnceOn(today)
                    }
                }
            }
            // 新绑定等待下一次刷新时，即使旧实例仍在活跃也不能显示错误课表。
            val resolved = latestContent?.resolve(appWidgetId, binding, startupRevision, widgetDate = today)
            GlanceTheme {
                SchemeCWidget(appWidgetId, binding, resolved, preferences)
            }
        }
    }

    /** 重投首帧与数据发布共用同一代际；活跃 Glance session 消费已发布的批次。 */
    internal suspend fun refreshTimeline(
        context: Context,
        preferLive: Boolean,
        replayBeforeReading: Boolean,
        allowStartupSnapshot: Boolean,
        requestUpdate: suspend (WidgetContentBatch, force: Boolean) -> Boolean,
    ): WidgetTimelineDelivery? {
        val appContext = context.applicationContext
        // 在任何快照/Room 解析前登记代际，较晚开始的 live 更新必须压过较早的旧快照。
        val nextUpdateRequest = WidgetSyncManager.registerNextCourseUpdateRequest()
        val entryPoint = EntryPointAccessors.fromApplication(appContext, WidgetEntryPoint::class.java)
        val gate = entryPoint.operationalDataGate()
        fun recoveryRequired() = gate.readiness() == OperationalDataReadiness.RECOVERY_REQUIRED ||
            WidgetSyncManager.widgetTimelineState.value?.isRecoverySafe == true
        val currentBatch = WidgetSyncManager.widgetTimelineState.value
        val hasStaleDate = currentBatch?.needsDateRefresh(LocalDate.now()) == true
        val replayCandidate = if (replayBeforeReading || hasStaleDate || currentBatch == null) {
            if (recoveryRequired()) recoverySafeTimeline() else {
                currentBatch?.takeUnless { hasStaleDate } ?: WidgetContentBatch(fallback = preparingResolution())
            }
        } else {
            null
        }
        return deliverWidgetTimeline(
            replayCandidate = replayCandidate,
            forceUpdate = replayBeforeReading,
            publish = { WidgetSyncManager.publishWidgetTimeline(nextUpdateRequest, it) },
            requestUpdate = requestUpdate,
            commitBoundary = { boundary ->
                WidgetSyncManager.scheduleNextCourseUpdate(appContext, nextUpdateRequest, boundary)
            },
        ) {
            // 即使读到一半进入恢复，或读取因门禁关闭而失败，也只能发布安全态。
            val resolution = try {
                if (recoveryRequired()) recoverySafeTimeline() else {
                    resolveTimelines(appContext, entryPoint, gate, preferLive, allowStartupSnapshot)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.w(TAG, "resolve Widget content failed type=${failure.javaClass.simpleName}")
                if (recoveryRequired()) recoverySafeTimeline() else {
                    WidgetSyncManager.scheduleStartupRetry(appContext)
                    WidgetContentBatch(fallback = preparingResolution(R.string.widget_empty_unavailable))
                }
            }
            if (recoveryRequired()) recoverySafeTimeline() else resolution
        }
    }

    /** 等待状态沿用可重试的准备态来源。 */
    private fun preparingResolution(@StringRes message: Int = R.string.widget_empty_preparing) =
        WidgetTimelineResolution(safeTimeline(message), WidgetContentSource.STARTING_RETRY)

    /** 不接触 Room/快照的 Recovery 安全投影，可同步发布为更高代际。 */
    internal fun recoverySafeTimeline(): WidgetContentBatch = WidgetContentBatch(
        fallback = WidgetTimelineResolution(
            safeTimeline(R.string.widget_empty_recovery),
            WidgetContentSource.RECOVERY_SAFE_UI,
        ),
    )

    /** 快照缺失时只在有限窗口内等待数据库，禁止 Widget 更新无限占住系统任务。 */
    private suspend fun resolveTimelines(
        context: Context,
        entryPoint: WidgetEntryPoint,
        operationalDataGate: OperationalDataGate,
        preferLive: Boolean,
        allowStartupSnapshot: Boolean,
    ): WidgetContentBatch {
        if (operationalDataGate.readiness() == OperationalDataReadiness.RECOVERY_REQUIRED) {
            Log.w(TAG, "operational data gate is closed; rendering recovery-safe Widget")
            return recoverySafeTimeline()
        }

        val waitForDatabase = preferLive || !allowStartupSnapshot
        val firstReadiness = if (waitForDatabase) {
            operationalDataGate.awaitReadiness(DATABASE_WAIT_MILLIS)
        } else {
            operationalDataGate.readiness()
        }
        if (firstReadiness == OperationalDataReadiness.RECOVERY_REQUIRED) return recoverySafeTimeline()
        val starting = preparingResolution()
        if (!allowStartupSnapshot && firstReadiness == OperationalDataReadiness.STARTING) {
            // 持久重试可能承接上个进程的恢复态。门禁未确认前，只保留当前进程已发布的内容。
            return WidgetSyncManager.widgetTimelineState.value
                ?.takeUnless { it.needsDateRefresh(LocalDate.now()) } ?: WidgetContentBatch(fallback = starting)
        }
        val startupRuntime = entryPoint.startupSnapshotRuntime()
        val snapshotState = if (allowStartupSnapshot && firstReadiness == OperationalDataReadiness.STARTING) {
            startupRuntime.start()
            startupRuntime.awaitSettledSnapshot()
        } else {
            startupRuntime.state.value
        }
        val snapshot = snapshotState.visibleSnapshot(ZoneId.systemDefault(), System.currentTimeMillis())
        val afterSnapshotReadiness = operationalDataGate.readiness()
        val readiness = when {
            afterSnapshotReadiness != OperationalDataReadiness.STARTING -> afterSnapshotReadiness
            waitForDatabase -> afterSnapshotReadiness
            snapshot != null -> operationalDataGate.awaitReadiness(1L)
            else -> operationalDataGate.awaitReadiness(DATABASE_WAIT_MILLIS)
        }
        val decision = WidgetContentSourcePolicy.decide(snapshot, readiness)
        if (decision.requiresStartupRetry) {
            // 快照首帧和准备态都需要有限次重试，数据库/Recovery 分支不应额外调度。
            WidgetSyncManager.scheduleStartupRetry(context)
        }
        if (decision == WidgetContentDecision.RecoverySafeUi) return recoverySafeTimeline()

        val bindings = WidgetLauncher.getBoundGlanceIds(context).mapNotNull { (id, glanceId) ->
            if (glanceId == null) return@mapNotNull null
            val preferences = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            id to WidgetBinding.readFrom(preferences)
        }.toMap()
        if (bindings.isEmpty()) {
            WidgetSyncManager.scheduleStartupRetry(context)
            return WidgetContentBatch(fallback = starting)
        }
        val nowMillis = System.currentTimeMillis()
        val now = Instant.ofEpochMilli(nowMillis)
        val zone = ZoneId.systemDefault()
        // 相同用途和绑定只解析一次，保持同类型桌面实例对同一刷新时刻的观察一致。
        val contentByBinding = bindings.values.distinct().associateWith { binding ->
            when (decision) {
                is WidgetContentDecision.StartupSnapshotContent -> {
                    if (binding.purpose == WidgetPurpose.REMAINING &&
                        binding.acceptsSnapshot(decision.snapshot.profile.id)
                    ) {
                        WidgetTimelineResolution(
                            run {
                                // DataStore 仅附加显示简称，保持快照首帧路径独立于 Room。
                                val shortNames = runSuspendCatching {
                                    withTimeoutOrNull(80L) {
                                        entryPoint.settingsRepository().settings.first().courseShortNames
                                    }
                                }.getOrNull().orEmpty()
                                StartupSnapshotWidgetTimelineMapper().map(decision.snapshot, nowMillis, shortNames)
                            },
                            decision.source,
                        )
                    } else {
                        starting
                    }
                }
                WidgetContentDecision.Database -> WidgetTimelineResolution(
                    entryPoint.widgetTimelineBuilder().build(binding, now, zone),
                    decision.source,
                )
                else -> starting
            }
        }
        if (operationalDataGate.readiness() == OperationalDataReadiness.RECOVERY_REQUIRED) {
            Log.w(TAG, "operational data gate closed after Widget content resolution")
            return recoverySafeTimeline()
        }
        val startupRevision = (decision as? WidgetContentDecision.StartupSnapshotContent)?.snapshot?.revision
        val verified = if (decision == WidgetContentDecision.Database) {
            contentByBinding.mapValues { (binding, result) ->
                val stillBound = entryPoint.widgetTimelineBuilder().matchesBinding(binding, result.timeline)
                val nowAtPublication = System.currentTimeMillis()
                val publicationDate = Instant.ofEpochMilli(nowAtPublication).atZone(zone).toLocalDate()
                if (stillBound && ZoneId.systemDefault() == zone &&
                    result.timeline.today == publicationDate &&
                    result.timeline.nextUpdateMillis?.let { it <= nowAtPublication } != true
                ) {
                    val midnight = result.timeline.today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    result.copy(timeline = result.timeline.copy(
                        nextUpdateMillis = minOf(midnight, result.timeline.nextUpdateMillis ?: midnight),
                    ))
                } else {
                    WidgetSyncManager.scheduleStartupRetry(context)
                    preparingResolution()
                }
            }
        } else if (startupRevision != null) {
            val publicationZone = ZoneId.systemDefault()
            val publicationTime = Instant.now()
            val publicationDate = publicationTime.atZone(publicationZone).toLocalDate()
            val visibleRevision = startupRuntime.state.value.visibleSnapshot(publicationZone, publicationTime.toEpochMilli())?.revision
            if (startupRevision != visibleRevision || contentByBinding.values.any { it.timeline.today != publicationDate }) {
                val freshStarting = preparingResolution()
                contentByBinding.mapValues { freshStarting }
            } else {
                contentByBinding
            }
        } else contentByBinding
        if (operationalDataGate.readiness() == OperationalDataReadiness.RECOVERY_REQUIRED) {
            return recoverySafeTimeline()
        }
        return WidgetContentBatch(
            instances = bindings.mapValues { (_, binding) -> binding to verified.getValue(binding) },
            startupRevision = startupRevision,
        )
    }

    private suspend fun StartupSnapshotRuntime.awaitSettledSnapshot(): StartupSnapshotRuntimeState {
        val current = state.value
        if (current !is StartupSnapshotRuntimeState.Loading) return current
        return withTimeoutOrNull(SNAPSHOT_WAIT_MILLIS) {
            state.first { it !is StartupSnapshotRuntimeState.Loading }
        } ?: state.value
    }

    /** 跨日组合与异步发布均按当前设备时区和已验证快照的有效期复核。 */
    private fun StartupSnapshotRuntimeState.visibleSnapshot(zone: ZoneId, nowMillis: Long): StartupSnapshot? =
        (this as? StartupSnapshotRuntimeState.Available)?.snapshot?.takeIf {
            it.zoneId == zone.id && nowMillis < it.expiresAtEpochMillis
        }

    private fun safeTimeline(@StringRes messageRes: Int): WidgetTimeline = WidgetTimeline(
        profileId = null,
        displayCourses = emptyList(),
        today = LocalDate.now(),
        currentWeek = 0,
        sectionTimes = emptyList(),
        emptyMessage = WidgetEmptyMessage.Label(messageRes),
        isBeforeSemesterStart = false,
        nextUpdateMillis = null,
        sourceCourseCount = 0,
    )

    /**
     * Hilt EntryPoint 用于在 GlanceAppWidget 中注入依赖
     */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WidgetEntryPoint {
        /** 在解析数据库依赖前读取无阻塞启动状态。 */
        fun operationalDataGate(): OperationalDataGate
        fun startupSnapshotRuntime(): StartupSnapshotRuntime
        fun widgetTimelineBuilder(): WidgetTimelineBuilder
        fun settingsRepository(): SettingsRepository
        fun timetableProfileRepository(): com.dawncourse.core.domain.repository.TimetableProfileRepository
    }

}

private const val MAIN_ACTIVITY = "com.dawncourse.app.MainActivity"

/** Widget 只发出详情导航请求，宿主须在当前可读数据中重新确认目标身份。 */
object WidgetCourseLink {
    const val ACTION_OPEN_COURSE = "com.dawncourse.action.OPEN_WIDGET_COURSE"
    const val EXTRA_WIDGET_ID = AppWidgetManager.EXTRA_APPWIDGET_ID
    const val EXTRA_PROFILE_ID = "com.dawncourse.widget.extra.PROFILE_ID"
    const val EXTRA_SEMESTER_ID = "com.dawncourse.widget.extra.SEMESTER_ID"
    const val EXTRA_COURSE_ID = "com.dawncourse.widget.extra.COURSE_ID"
    const val EXTRA_ORIGINAL_EPOCH_DAY = "com.dawncourse.widget.extra.ORIGINAL_EPOCH_DAY"
    const val EXTRA_ACTUAL_EPOCH_DAY = "com.dawncourse.widget.extra.ACTUAL_EPOCH_DAY"
    const val EXTRA_OCCURRENCE_VARIANT = "com.dawncourse.widget.extra.OCCURRENCE_VARIANT"

    /** 宿主用完整范围查询实际课次，无需切换全局活动课表。 */
    data class Request(
        val widgetId: Int,
        val profileId: Long,
        val semesterId: Long,
        val courseId: Long,
        val originalDate: LocalDate,
        val actualDate: LocalDate,
        val variant: String?,
    )

    internal fun intentFor(context: Context, widgetId: Int, profileId: Long, row: WidgetCourseRow): Intent =
        Intent(ACTION_OPEN_COURSE, Uri.Builder().scheme("dawncourse").authority("widget-course")
            .appendPath(profileId.toString()).appendPath(row.course.semesterId.toString())
            .appendPath(row.course.id.toString()).appendPath(row.originalDate.toString())
            .appendQueryParameter("date", row.date.toString())
            .appendQueryParameter("widget", widgetId.toString())
            .apply { row.variant?.let { appendQueryParameter("variant", it) } }
            .build(),
        ).setClassName(context.packageName, MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_WIDGET_ID, widgetId)
            .putExtra(EXTRA_PROFILE_ID, profileId)
            .putExtra(EXTRA_SEMESTER_ID, row.course.semesterId)
            .putExtra(EXTRA_COURSE_ID, row.course.id)
            .putExtra(EXTRA_ORIGINAL_EPOCH_DAY, row.originalDate.toEpochDay())
            .putExtra(EXTRA_ACTUAL_EPOCH_DAY, row.date.toEpochDay())
            .putExtra(EXTRA_OCCURRENCE_VARIANT, row.variant)

    /** 对外部 Intent 做结构校验。应用层仍需核实学期、课程与课次归属。 */
    fun read(intent: Intent?): Request? {
        if (intent?.action != ACTION_OPEN_COURSE) return null
        return runCatching {
            Request(
                widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID),
                profileId = intent.getLongExtra(EXTRA_PROFILE_ID, 0L).also { require(it > 0L) },
                semesterId = intent.getLongExtra(EXTRA_SEMESTER_ID, 0L).also { require(it > 0L) },
                courseId = intent.getLongExtra(EXTRA_COURSE_ID, 0L).also { require(it > 0L) },
                originalDate = LocalDate.ofEpochDay(intent.getLongExtra(EXTRA_ORIGINAL_EPOCH_DAY, Long.MIN_VALUE)),
                actualDate = LocalDate.ofEpochDay(intent.getLongExtra(EXTRA_ACTUAL_EPOCH_DAY, Long.MIN_VALUE)),
                variant = intent.getStringExtra(EXTRA_OCCURRENCE_VARIANT),
            )
        }.getOrNull()
    }
}

/** 手动刷新沿用原有可靠调度，对全局课程提醒没有写入。 */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait(context.applicationContext)
    }
}
