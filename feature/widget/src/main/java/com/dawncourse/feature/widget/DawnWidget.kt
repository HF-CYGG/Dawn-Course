package com.dawncourse.feature.widget

import android.content.Context
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.currentState
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity as actionStartIntent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.action.ActionParameters
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.datastore.preferences.core.Preferences
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.layout.size
import androidx.glance.layout.ColumnScope
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.text.TextAlign
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.ColorFilter
import com.dawncourse.feature.widget.R
import com.dawncourse.core.data.repository.StartupSnapshotRuntime
import com.dawncourse.core.data.repository.StartupSnapshotRuntimeState
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.feature.widget.policy.WidgetContentSource
import com.dawncourse.feature.widget.policy.WidgetContentDecision
import com.dawncourse.feature.widget.policy.WidgetContentSourcePolicy
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

// 莫兰迪/马卡龙色系 (Day) / 深色适配 (Night)
private val WidgetCourseColors = listOf(
    ColorProvider(day = Color(0xFFE8DEF8), night = Color(0xFF4A4458)), // 浅紫 -> 深灰紫
    ColorProvider(day = Color(0xFFC4E7FF), night = Color(0xFF004A77)), // 浅蓝 -> 深蓝
    ColorProvider(day = Color(0xFFC3EED0), night = Color(0xFF0F5223)), // 浅绿 -> 深绿
    ColorProvider(day = Color(0xFFFDE2E4), night = Color(0xFF8C1D18)), // 浅粉 -> 深红
    ColorProvider(day = Color(0xFFFFF4DE), night = Color(0xFF5C4F00)), // 浅黄 -> 深黄
    ColorProvider(day = Color(0xFFE1E0FF), night = Color(0xFF303FA2))  // 淡靛 -> 深靛
)

// Widget Semantic Colors (Day/Night)
private object WidgetColors {
    val Background = ColorProvider(day = Color.White, night = Color(0xFF1C1B1F))
    val Surface = ColorProvider(day = Color.White, night = Color(0xFF1C1B1F))
    val SurfaceVariant = ColorProvider(day = Color(0xFFF3F3F3), night = Color(0xFF2B2930)) // Slightly lighter than background for cards
    
    val Primary = ColorProvider(day = Color(0xFF6750A4), night = Color(0xFFD0BCFF))
    val OnPrimary = ColorProvider(day = Color.White, night = Color(0xFF381E72))
    
    val PrimaryContainer = ColorProvider(day = Color(0xFFEADDFF), night = Color(0xFF4F378B))
    val OnPrimaryContainer = ColorProvider(day = Color(0xFF21005D), night = Color(0xFFEADDFF))

    val TextPrimary = ColorProvider(day = Color(0xFF1C1B1F), night = Color(0xFFE6E1E5))
    val TextSecondary = ColorProvider(day = Color(0xFF49454F), night = Color(0xFFCAC4D0))
    val TextTertiary = ColorProvider(day = Color(0xFF79747E), night = Color(0xFF938F99))
    
    val Divider = ColorProvider(day = Color(0xFFE0E0E0), night = Color(0xFF49454F))
    val DateBadgeBackground = ColorProvider(day = Color(0xFFF1F3F4), night = Color(0xFF3C4043))
    val ActiveBackground = ColorProvider(day = Color(0xFFFFF0F0), night = Color(0xFF3A2828))
    val ActiveTextPrimary = ColorProvider(day = Color(0xFF1A1A1A), night = Color.White)
    val ActiveTextSecondary = ColorProvider(day = Color(0xFF5F6368), night = Color(0xFFAAAAAA))
    val UpcomingText = ColorProvider(day = Color(0xFF3C4043), night = Color(0xFFE8EAED))
    val UpcomingSubText = ColorProvider(day = Color(0xFF5F6368), night = Color(0xFFAAAAAA))
    val EdgeFadeStrong = ColorProvider(day = Color(0xE6FFFFFF), night = Color(0xE61C1B1F))
    val EdgeFadeMedium = ColorProvider(day = Color(0xB3FFFFFF), night = Color(0xB31C1B1F))
    val EdgeFadeLight = ColorProvider(day = Color(0x66FFFFFF), night = Color(0x661C1B1F))
    
    val IconTint = TextSecondary // Icons follow secondary text color usually
}

/**
 * 桌面小组件 (Widget) 主入口
 *
 * 使用 Jetpack Glance 构建。
 * 负责展示当天的课程信息，支持多尺寸响应式布局。
 *
 * 主要功能：
 * 1. 获取当前学期、设置和今日课程数据
 * 2. 根据 Widget 尺寸自动切换布局 (FocusCourseItem, CourseListLayout)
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
    fun resolve(
        id: Int,
        binding: WidgetBinding,
        availableStartupRevision: StartupSnapshotRevision? = null,
    ): WidgetTimelineResolution? = fallback ?: instances[id]?.takeIf { it.first == binding }?.second?.takeIf {
        it.source != WidgetContentSource.STARTUP_SNAPSHOT ||
            startupRevision != null && startupRevision == availableStartupRevision
    }

    val nextUpdateMillis: Long?
        get() = instances.values.mapNotNull { it.second.timeline.nextUpdateMillis }.minOrNull()

    val usedStartupSnapshot: Boolean
        get() = instances.values.any { it.second.source == WidgetContentSource.STARTUP_SNAPSHOT }

    val awaitingTrustedData: Boolean
        get() = usedStartupSnapshot || fallback?.source == WidgetContentSource.STARTING_RETRY ||
            instances.values.any { it.second.source == WidgetContentSource.STARTING_RETRY }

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

class DawnWidget : GlanceAppWidget() {

    companion object {
        private const val TAG = "DawnWidget"
        private const val SNAPSHOT_WAIT_MILLIS = 250L
        private const val DATABASE_WAIT_MILLIS = 1_500L
        private val SMALL_SQUARE = DpSize(100.dp, 100.dp)       // 1x1
        private val HORIZONTAL_RECTANGLE = DpSize(240.dp, 70.dp) // 4x1, 3x1 (Height < 100dp)
        private val VERTICAL_RECTANGLE = DpSize(140.dp, 200.dp) // 2x3, 2x4 (Width ~140-160, Height > 200)
        private val BIG_SQUARE = DpSize(250.dp, 250.dp)         // 3x3, 4x4
    }

    override val sizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val startupRuntime = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
            .startupSnapshotRuntime()
        try {
            refreshTimeline(context)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Log.w(TAG, "Widget 初始刷新边界提交失败", failure)
            WidgetSyncManager.scheduleStartupRetry(context)
        }
        provideContent {
            // Glance 1.1.x 的活跃 session 不会在 updateAll 时重跑 provideGlance 外层；
            // 共享 StateFlow 让新 snapshot/live 结果进入现有 composition。
            val latestContent by WidgetSyncManager.widgetTimelineState.collectAsState()
            val startupState by startupRuntime.state.collectAsState()
            val startupRevision = (startupState as? StartupSnapshotRuntimeState.Available)?.snapshot?.revision
            val binding = WidgetBinding.readFrom(currentState<Preferences>())
            // 新绑定等待下一次刷新时，即使旧实例仍在活跃也不能显示错误课表。
            val resolved = latestContent?.resolve(appWidgetId, binding, startupRevision)
            GlanceTheme {
                InstanceContent(appWidgetId, binding, resolved)
            }
        }
    }

    /** 重新解析并发布内容；供活跃 Glance session、Worker 与 Receiver 共享。 */
    internal suspend fun refreshTimeline(
        context: Context,
        preferLive: Boolean = false,
        beforeScheduling: suspend (WidgetContentBatch) -> Unit = {},
    ): WidgetContentBatch {
        val appContext = context.applicationContext
        // 在任何快照/Room 解析前登记代际，较晚开始的 live 更新必须压过较早的旧快照。
        val nextUpdateRequest = WidgetSyncManager.registerNextCourseUpdateRequest()
        val resolution = try {
            val entryPoint = EntryPointAccessors.fromApplication(
                appContext,
                WidgetEntryPoint::class.java,
            )
            resolveTimelines(appContext, entryPoint, preferLive)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            Log.w(TAG, "resolve Widget content failed", failure)
            WidgetSyncManager.scheduleStartupRetry(appContext)
            WidgetContentBatch(
                fallback = WidgetTimelineResolution(
                    timeline = safeTimeline(R.string.widget_empty_unavailable),
                    source = WidgetContentSource.STARTING_RETRY,
                ),
            )
        }
        if (!WidgetSyncManager.publishWidgetTimeline(nextUpdateRequest, resolution)) return resolution
        beforeScheduling(resolution)
        if (!resolution.awaitingTrustedData) {
            WidgetSyncManager.scheduleNextCourseUpdate(
                context = appContext,
                request = nextUpdateRequest,
                triggerAtMillis = resolution.nextUpdateMillis,
            )
        }
        return resolution
    }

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
        preferLive: Boolean,
    ): WidgetContentBatch {
        val operationalDataGate = entryPoint.operationalDataGate()
        if (operationalDataGate.readiness() == OperationalDataReadiness.RECOVERY_REQUIRED) {
            Log.w(TAG, "operational data gate is closed; rendering recovery-safe Widget")
            return recoverySafeTimeline()
        }

        val startupRuntime = entryPoint.startupSnapshotRuntime()
        val firstReadiness = if (preferLive) {
            operationalDataGate.awaitReadiness(DATABASE_WAIT_MILLIS)
        } else {
            operationalDataGate.readiness()
        }
        val snapshotState = if (firstReadiness == OperationalDataReadiness.STARTING) {
            startupRuntime.start()
            startupRuntime.awaitSettledSnapshot()
        } else {
            startupRuntime.state.value
        }
        val snapshot = (snapshotState as? StartupSnapshotRuntimeState.Available)?.snapshot
        val afterSnapshotReadiness = operationalDataGate.readiness()
        val readiness = when {
            afterSnapshotReadiness != OperationalDataReadiness.STARTING -> afterSnapshotReadiness
            preferLive -> afterSnapshotReadiness
            snapshot != null -> operationalDataGate.awaitReadiness(1L)
            else -> operationalDataGate.awaitReadiness(DATABASE_WAIT_MILLIS)
        }
        val decision = WidgetContentSourcePolicy.decide(snapshot, readiness)
        if (decision.requiresStartupRetry) {
            // 快照首帧和准备态都需要有限次重试，数据库/Recovery 分支不应额外调度。
            WidgetSyncManager.scheduleStartupRetry(context)
        }
        if (decision == WidgetContentDecision.RecoverySafeUi) return recoverySafeTimeline()

        val platform = AppWidgetManager.getInstance(context)
        val manager = GlanceAppWidgetManager(context)
        val component = ComponentName(context, DawnWidgetReceiver::class.java)
        val bindings = mutableMapOf<Int, WidgetBinding>()
        for (id in platform.getAppWidgetIds(component)) {
            if (platform.getAppWidgetInfo(id)?.provider != component) continue
            val glanceId = try {
                manager.getGlanceIdBy(id)
            } catch (_: IllegalArgumentException) {
                // 启动器可能在枚举后移除一个实例，其余组件仍需正常刷新。
                continue
            }
            val preferences = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            bindings[id] = WidgetBinding.readFrom(preferences)
        }
        val starting = WidgetTimelineResolution(
            safeTimeline(R.string.widget_empty_preparing),
            WidgetContentSource.STARTING_RETRY,
        )
        if (bindings.isEmpty()) {
            WidgetSyncManager.scheduleStartupRetry(context)
            return WidgetContentBatch(fallback = starting)
        }
        val nowMillis = System.currentTimeMillis()
        val now = java.time.Instant.ofEpochMilli(nowMillis)
        val zone = ZoneId.systemDefault()
        // 相同用途和绑定只解析一次，保持同类型桌面实例对同一刷新时刻的观察一致。
        val contentByBinding = bindings.values.distinct().associateWith { binding ->
            when (decision) {
                is WidgetContentDecision.StartupSnapshotContent -> {
                    if (binding.purpose == WidgetPurpose.REMAINING &&
                        binding.acceptsSnapshot(decision.snapshot.profile.id)
                    ) {
                        WidgetTimelineResolution(
                            StartupSnapshotWidgetTimelineMapper().map(decision.snapshot, nowMillis).let { cached ->
                                // DataStore 仅附加显示简称，保持快照首帧路径独立于 Room。
                                val shortNames = runSuspendCatching {
                                    withTimeoutOrNull(80L) {
                                        entryPoint.settingsRepository().settings.first().courseShortNames
                                    }
                                }.getOrNull().orEmpty()
                                cached.copy(rows = cached.rows.map { row ->
                                    row.copy(displayName = shortNames[row.course.id]?.takeIf(String::isNotBlank) ?: row.course.name)
                                })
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
        val visibleStartupRevision = (startupRuntime.state.value as? StartupSnapshotRuntimeState.Available)?.snapshot?.revision
        val verified = if (decision == WidgetContentDecision.Database) {
            contentByBinding.mapValues { (binding, result) ->
                val stillBound = entryPoint.widgetTimelineBuilder().matchesBinding(binding, result.timeline)
                val nowAtPublication = System.currentTimeMillis()
                if (stillBound && ZoneId.systemDefault() == zone &&
                    result.timeline.nextUpdateMillis?.let { it <= nowAtPublication } != true
                ) {
                    val midnight = result.timeline.today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    if (midnight <= nowAtPublication) {
                        WidgetSyncManager.scheduleStartupRetry(context)
                        starting
                    } else {
                        result.copy(timeline = result.timeline.copy(
                            nextUpdateMillis = minOf(midnight, result.timeline.nextUpdateMillis ?: midnight),
                        ))
                    }
                } else {
                    WidgetSyncManager.scheduleStartupRetry(context)
                    starting
                }
            }
        } else if (startupRevision != null && startupRevision != visibleStartupRevision) {
            contentByBinding.mapValues { starting }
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

    /** Glance 紧凑卡片与可滚动列表共用实例范围、课次身份和桌面刷新动作。 */
    /** 宿主图标直接使用 RemoteViews 支持的资源和动作，图标本身带读屏说明。 */
    @Composable
    private fun InstanceActionIcon(
        @DrawableRes icon: Int,
        description: String,
        action: Action,
        compact: Boolean,
    ) {
        val colors = GlanceTheme.colors
        Image(
            provider = ImageProvider(icon),
            contentDescription = description,
            colorFilter = ColorFilter.tint(colors.onSecondaryContainer),
            modifier = GlanceModifier
                .size(if (compact) 34.dp else 44.dp)
                .background(colors.secondaryContainer)
                .cornerRadius(if (compact) 8.dp else 12.dp)
                .clickable(action)
                .padding(if (compact) 8.dp else 11.dp),
        )
    }

    /** 按实例保留刷新和齿轮，紧凑窗口也能直接操作。 */
    @Composable
    private fun InstanceActions(id: Int, compact: Boolean) {
        val context = LocalContext.current
        InstanceActionIcon(
            icon = R.drawable.ic_widget_refresh,
            description = context.getString(R.string.widget_action_refresh_description),
            action = actionRunCallback<RefreshWidgetAction>(),
            compact = compact,
        )
        Spacer(GlanceModifier.width(if (compact) 6.dp else 8.dp))
        InstanceActionIcon(
            icon = R.drawable.ic_widget_settings,
            description = context.getString(R.string.widget_action_settings_description),
            action = actionStartIntent(WidgetConfigurationActivity.intentFor(context, id)),
            compact = compact,
        )
    }

    @Composable
    private fun InstanceContent(id: Int, binding: WidgetBinding, resolved: WidgetTimelineResolution?) {
        val context = LocalContext.current
        val colors = GlanceTheme.colors
        val timeline = resolved?.timeline
        val rows = timeline?.rows.orEmpty()
        val compact = LocalSize.current.height < 110.dp
        val title = listOfNotNull(
            timeline?.profileName?.takeIf { binding.profileId != null },
            context.getString(binding.purpose.labelRes),
        ).joinToString(" · ")
        val emptyMessage = when (val message = timeline?.emptyMessage) {
            is WidgetEmptyMessage.Label -> context.getString(message.resId)
            is WidgetEmptyMessage.DaysUntilSemesterStart -> context.resources.getQuantityString(
                R.plurals.widget_empty_days_until_semester,
                message.days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                message.days,
            )
            null -> context.getString(R.string.widget_empty_preparing)
        }
        val openTimetable = actionStartActivity(ComponentName(context.packageName, MAIN_ACTIVITY))
        val now = System.currentTimeMillis()
        val status = when {
            resolved?.source == WidgetContentSource.STARTUP_SNAPSHOT -> context.getString(R.string.widget_status_syncing)
            timeline?.nextUpdateMillis?.let { it <= now } == true ->
                context.getString(R.string.widget_status_stale)
            !compact && timeline?.resolvedAtMillis != null -> {
                val time = java.time.Instant.ofEpochMilli(timeline.resolvedAtMillis)
                    .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
                context.getString(R.string.widget_status_updated_at, time)
            }
            else -> null
        }
        val widgetModifier = GlanceModifier.fillMaxSize().background(colors.widgetBackground)
            .appWidgetBackground().cornerRadius(16.dp)
            .padding(horizontal = 10.dp, vertical = if (compact) 4.dp else 8.dp)
        if (compact) {
            // 两行内容与 34dp 操作并列，4×1 不再为操作区或状态另占一行。
            Row(modifier = widgetModifier, verticalAlignment = Alignment.CenterVertically) {
                Box(GlanceModifier.defaultWeight().padding(end = 6.dp)) {
                    val first = rows.firstOrNull()
                    if (first == null) {
                        Column(GlanceModifier.fillMaxWidth().clickable(openTimetable)) {
                            Text(
                                text = emptyMessage,
                                maxLines = 1,
                                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colors.onSurface),
                            )
                            Text(
                                text = listOfNotNull(status, title).joinToString(" · "),
                                maxLines = 1,
                                style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant),
                            )
                        }
                    } else {
                        InstanceCourseRow(
                            id, first, timeline, binding.purpose, highlight = true,
                            compactTitle = title,
                            compactStatus = status,
                        )
                    }
                }
                InstanceActions(id, compact = true)
            }
            return
        }

        Column(modifier = widgetModifier) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = GlanceModifier.defaultWeight().padding(end = 8.dp),
                    maxLines = 1,
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurface),
                )
                InstanceActions(id, compact = false)
            }
            Spacer(GlanceModifier.height(6.dp))
            if (rows.isEmpty()) {
                Text(
                    text = emptyMessage,
                    modifier = GlanceModifier.fillMaxWidth().defaultWeight().padding(top = 3.dp)
                        .clickable(openTimetable),
                    maxLines = 3,
                    style = TextStyle(fontSize = 14.sp, color = colors.onSurfaceVariant),
                )
            } else {
                LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                    itemsIndexed(rows) { index, row ->
                        // 列表留白在行点击区域外，紧凑组件仍只显示首行。
                        Box(GlanceModifier.fillMaxWidth().padding(top = if (index == 0) 0.dp else 6.dp)) {
                            InstanceCourseRow(id, row, timeline, binding.purpose, highlight = index == 0)
                        }
                    }
                }
            }
            if (status != null) {
                Text(
                    text = status,
                    modifier = GlanceModifier.padding(top = 4.dp),
                    style = TextStyle(fontSize = 10.sp, color = colors.onSurfaceVariant),
                    maxLines = 1,
                )
            }
        }
    }

    /** 保存真实课次范围并区分 PendingIntent，避免多行的点击参数串用。 */
    @Composable
    private fun InstanceCourseRow(
        widgetId: Int,
        row: WidgetCourseRow,
        timeline: WidgetTimeline?,
        purpose: WidgetPurpose,
        highlight: Boolean,
        compactTitle: String? = null,
        compactStatus: String? = null,
    ) {
        val context = LocalContext.current
        val colors = GlanceTheme.colors
        val profileId = timeline?.profileId
        val rowAction = if (profileId != null) {
            actionStartIntent(WidgetCourseLink.intentFor(context, widgetId, profileId, row))
        } else {
            actionStartActivity(ComponentName(context.packageName, MAIN_ACTIVITY))
        }
        val showDate = purpose in listOf(WidgetPurpose.TWO_DAYS, WidgetPurpose.WEEK, WidgetPurpose.NEXT) ||
            row.date != timeline?.today
        val time = row.startAt?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofPattern("HH:mm"))
            ?: context.getString(R.string.widget_course_period, row.course.startSection)
        val compact = compactTitle != null
        val detail = listOfNotNull(
            compactStatus,
            "${row.date.monthValue}/${row.date.dayOfMonth}".takeIf { showDate },
            time,
            row.course.location.takeIf(String::isNotBlank),
            compactTitle,
        ).joinToString(" · ")
        val titleColor = if (highlight) colors.onPrimaryContainer else colors.onSurface
        val detailColor = if (highlight) colors.onPrimaryContainer else colors.onSurfaceVariant
        Row(
            modifier = GlanceModifier.fillMaxWidth()
                .background(if (highlight) colors.primaryContainer else colors.surfaceVariant)
                .cornerRadius(10.dp).clickable(rowAction)
                .padding(horizontal = 8.dp, vertical = if (compact) 1.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 竖条的圆角由矢量几何提供，兼容不支持 RemoteViews 描边圆角的旧宿主。
            Image(
                provider = ImageProvider(R.drawable.widget_course_accent),
                contentDescription = null,
                modifier = GlanceModifier.width(3.5.dp).height(if (compact) 18.dp else 28.dp),
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(if (highlight) colors.primary else colors.secondary),
            )
            Spacer(GlanceModifier.width(8.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = row.displayName,
                    maxLines = if (compact) 1 else 2,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = titleColor),
                )
                Text(
                    text = detail,
                    maxLines = if (compact) 1 else 2,
                    style = TextStyle(fontSize = 11.sp, color = detailColor),
                )
            }
        }
    }

    @Composable
    fun TimetableWidgetContent(
        courses: List<Course>,
        today: LocalDate,
        currentWeek: Int,
        sectionTimes: List<SectionTime>,
        emptyMessage: String,
        isBeforeSemesterStart: Boolean
    ) {
        val size = LocalSize.current
        val height = size.height

        // List Mode Threshold:
        // 1x4 (height ~50-90dp) -> Focus Mode
        // 2x4 (height ~110-150dp) -> List Mode (User requested multiple courses)
        // 3x4 (height ~200dp+) -> List Mode
        val isListMode = height >= 110.dp

        if (isListMode) {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(WidgetColors.Background)
                    .appWidgetBackground()
                    .cornerRadius(24.dp)
                    .padding(12.dp)
                    .clickable(actionStartActivity(getMainActivityClassName())),
                verticalAlignment = Alignment.Top // 强制置顶！
            ) {
                val isVeryCompact = height < 160.dp

                // Header
                if (isVeryCompact) {
                     Row(
                        verticalAlignment = Alignment.Bottom,
                        modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                         Text(
                            text = if (isBeforeSemesterStart) "假期中" else "周${getDayOfWeekText(today.dayOfWeek.value)}",
                            style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = WidgetColors.TextPrimary)
                        )
                        Spacer(GlanceModifier.width(8.dp))
                        Text(
                            text = "${today.monthValue}月${today.dayOfMonth}日",
                            style = TextStyle(fontSize = 12.sp, color = WidgetColors.TextSecondary)
                        )
                    }
                } else {
                    val weekTitle = if (isBeforeSemesterStart) "假期中" else "第${currentWeek}周"
                    WidgetHeader(weekTitle, "${today.monthValue}月${today.dayOfMonth}日")
                }

                if (courses.isEmpty()) {
                    EmptyCourseView(emptyMessage)
                } else {
                    // 关键：LazyColumn 必须设置 weight(1f)，否则可能撑不开
                    ScheduleList(courses, sectionTimes)
                }
            }
        } else {
             // 1x4 & 2x4 -> Focus Mode (Horizontal)
             // 直接渲染，不包裹在 Column 中，以便 FocusCourseItem 控制背景和圆角
             FocusCourseItem(courses, sectionTimes, today = today, emptyMessage = emptyMessage, isBeforeSemesterStart = isBeforeSemesterStart)
        }
    }

    @Composable
    fun FocusCourseItem(
        courses: List<Course>,
        sectionTimes: List<SectionTime>,
        today: LocalDate,
        emptyMessage: String,
        isBeforeSemesterStart: Boolean
    ) {
        val now = LocalTime.now()
        val nextCourse = courses.firstOrNull { course ->
             isCourseCurrentOrFuture(course, sectionTimes, now)
        }
        
        // 1x4 极简高级感方案 (Linear Horizontal Flow)
        // [日期] | [课程] | [图标]
        
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Background) // 使用统一背景，视觉上更清爽
                .appWidgetBackground()
                .cornerRadius(16.dp)
                .clickable(actionStartActivity(getMainActivityClassName()))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. 左侧日期/状态指示 (小而美)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = GlanceModifier.width(40.dp) // 稍微加宽一点以容纳更大的字体
            ) {
                Text(
                    text = if (isBeforeSemesterStart) "假期中" else "周${getDayOfWeekText(today.dayOfWeek.value)}",
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = WidgetColors.Primary)
                )
                Text(
                    text = "${today.monthValue}.${today.dayOfMonth}",
                    style = TextStyle(fontSize = 12.sp, color = WidgetColors.TextSecondary)
                )
            }

            // 分割线
            Box(
                modifier = GlanceModifier
                    .width(1.dp)
                    .height(26.dp)
                    .background(WidgetColors.Divider)
                    .padding(horizontal = 8.dp)
            ) {}

            Spacer(GlanceModifier.width(8.dp))

            // 2. 中间核心内容
            if (nextCourse != null) {
                val isCurrent = isCourseActive(nextCourse, sectionTimes, now)
                val startTime = getSectionStartTime(nextCourse.startSection, sectionTimes) ?: ""
                
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = nextCourse.name,
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = WidgetColors.TextPrimary),
                        maxLines = 1
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "$startTime ",
                            style = TextStyle(fontSize = 13.sp, color = if (isCurrent) WidgetColors.Primary else WidgetColors.TextSecondary, fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal)
                        )
                        Text(
                            text = "· ${nextCourse.location}",
                            style = TextStyle(fontSize = 13.sp, color = WidgetColors.TextSecondary),
                            maxLines = 1
                        )
                    }
                }
                
                // 3. 右侧状态图标 (例如：距离上课还有多久，或者单纯的装饰)
                 if (isCurrent) {
                     // 上课中：显示呼吸点
                     Box(modifier = GlanceModifier.size(8.dp).background(WidgetColors.Primary).cornerRadius(4.dp)) {}
                 } else {
                      // 未开始：显示箭头 (如果没有箭头图标，暂时用 Text ">")
                      Text(
                        text = ">",
                        style = TextStyle(fontSize = 18.sp, color = WidgetColors.TextSecondary, fontWeight = FontWeight.Bold)
                    )
                  }
             } else {
                // 无课状态
                val displayMessage = if (emptyMessage.isNotEmpty()) emptyMessage else "今日课程已结束 🌙"
                Column(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                     Text(displayMessage, style = TextStyle(fontSize = 16.sp, color = WidgetColors.TextSecondary))
                }
            }
        }
    }

    @Composable
    fun WidgetHeader(weekInfo: String, dateInfo: String) {
        val today = LocalDate.now()
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = weekInfo,
                style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = WidgetColors.TextPrimary)
            )
            
            Spacer(GlanceModifier.width(8.dp))
            
            Text(
                text = "周${getDayOfWeekText(today.dayOfWeek.value)}",
                style = TextStyle(fontSize = 13.sp, color = WidgetColors.TextSecondary, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.padding(bottom = 2.dp)
            )
            
            Spacer(GlanceModifier.defaultWeight())
            
            Box(
                modifier = GlanceModifier
                    .background(WidgetColors.DateBadgeBackground)
                    .cornerRadius(10.dp)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = dateInfo,
                    style = TextStyle(fontSize = 11.sp, color = WidgetColors.ActiveTextSecondary, fontWeight = FontWeight.Medium)
                )
            }
        }
    }
    
    @Composable
    fun EmptyCourseView(message: String) {
        Box(
            modifier = GlanceModifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = message,
                style = TextStyle(color = WidgetColors.TextSecondary, fontSize = 16.sp)
            )
        }
    }

    @Composable
    fun ColumnScope.ScheduleList(courses: List<Course>, sectionTimes: List<SectionTime>) {
        val now = LocalTime.now()
        val sortedCourses = courses.sortedBy { it.startSection }
        val focusIndex = sortedCourses.indexOfFirst { course ->
            isCourseCurrentOrFuture(course, sectionTimes, now)
        }.takeIf { it != -1 } ?: 0
        val displayCourses = sortedCourses.drop(focusIndex).take(4)

        Box(modifier = GlanceModifier.defaultWeight()) {
            LazyColumn(
                modifier = GlanceModifier.fillMaxSize().padding(vertical = 8.dp)
            ) {
                itemsIndexed(displayCourses) { index, course ->
                    if (index == 0) {
                        ExpandedCourseItem(course, sectionTimes)
                    } else {
                        CompactCourseItem(course, sectionTimes)
                    }
                    
                    if (index < displayCourses.lastIndex) {
                        Spacer(GlanceModifier.height(8.dp))
                    }
                }
            }

            Column(
                modifier = GlanceModifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(WidgetColors.EdgeFadeStrong)
                    ) {}
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(WidgetColors.EdgeFadeMedium)
                    ) {}
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(WidgetColors.EdgeFadeLight)
                    ) {}
                }

                Spacer(modifier = GlanceModifier.defaultWeight())

                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(WidgetColors.EdgeFadeLight)
                    ) {}
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(WidgetColors.EdgeFadeMedium)
                    ) {}
                    Box(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(WidgetColors.EdgeFadeStrong)
                    ) {}
                }
            }
        }
    }

    @Composable
    fun ExpandedCourseItem(course: Course, sectionTimes: List<SectionTime>) {
        val timePrimaryColor = WidgetColors.UpcomingText
        val timeSecondaryColor = WidgetColors.UpcomingSubText
        val activeBackground = WidgetColors.ActiveBackground
        val activeTextPrimary = WidgetColors.ActiveTextPrimary
        val activeTextSecondary = WidgetColors.ActiveTextSecondary
        
        val startTime = getSectionStartTime(course.startSection, sectionTimes) ?: "${course.startSection}"
        val endTimeStr = getSectionEndTime(course, sectionTimes)

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = GlanceModifier.width(46.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = startTime,
                    style = TextStyle(
                        color = timePrimaryColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    ),
                    maxLines = 1
                )
                if (endTimeStr != null) {
                    Spacer(GlanceModifier.height(1.dp))
                    Text(
                        text = endTimeStr,
                        style = TextStyle(color = timeSecondaryColor, fontSize = 10.sp, fontWeight = FontWeight.Normal, textAlign = TextAlign.Center),
                        maxLines = 1
                    )
                }
            }

            Spacer(GlanceModifier.width(10.dp))

            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .background(activeBackground)
                    .cornerRadius(14.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Column {
                    Text(
                        text = course.name,
                        style = TextStyle(
                            color = activeTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )

                    Spacer(GlanceModifier.height(4.dp))

                    val detailText = listOf(course.location, course.teacher)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (detailText.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = GlanceModifier.padding(top = 2.dp)
                        ) {
                            Image(
                                provider = ImageProvider(R.drawable.ic_location),
                                contentDescription = "地点",
                                modifier = GlanceModifier.size(12.dp),
                                colorFilter = ColorFilter.tint(activeTextSecondary)
                            )
                            
                            Spacer(modifier = GlanceModifier.width(4.dp))
                            
                            Text(
                                text = detailText,
                                style = TextStyle(color = activeTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                modifier = GlanceModifier.defaultWeight()
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun CompactCourseItem(course: Course, sectionTimes: List<SectionTime>) {
        val textColor = WidgetColors.UpcomingText
        val subTextColor = WidgetColors.UpcomingSubText
        
        val startTime = getSectionStartTime(course.startSection, sectionTimes) ?: "${course.startSection}"

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = startTime,
                style = TextStyle(color = subTextColor, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                modifier = GlanceModifier.width(46.dp)
            )
            
            Spacer(GlanceModifier.width(10.dp))
            
            Box(modifier = GlanceModifier.width(2.dp).height(12.dp).background(WidgetColors.Divider).cornerRadius(1.dp)) {}
            
            Spacer(GlanceModifier.width(10.dp))

            Row(
                modifier = GlanceModifier.defaultWeight(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = course.name,
                    style = TextStyle(color = textColor, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1
                )
                
                val locationText = course.location.takeIf { it.isNotBlank() }
                if (locationText != null) {
                    Spacer(GlanceModifier.width(6.dp))
                    Text(
                        text = "@$locationText",
                        style = TextStyle(color = subTextColor, fontSize = 11.sp),
                        maxLines = 1
                    )
                }
            }
        }
    }
    
    // --- 辅助函数 ---

    private fun getSectionEndTime(course: Course, sectionTimes: List<SectionTime>): String? {
         if (sectionTimes.isEmpty()) return null
         val endSectionNum = course.startSection + course.duration - 1
         val index = endSectionNum - 1
         if (index in sectionTimes.indices) {
             return sectionTimes[index].endTime
         }
         return null
    }

    private fun getSectionStartTime(section: Int, sectionTimes: List<SectionTime>): String? {
        if (sectionTimes.isEmpty()) return null
        val index = section - 1
        if (index in sectionTimes.indices) {
            return sectionTimes[index].startTime
        }
        return null
    }
    
    private fun getCourseTimeString(course: Course, sectionTimes: List<SectionTime>): String {
         if (sectionTimes.isEmpty()) {
             return "${course.startSection}-${course.startSection + course.duration - 1}节"
         }
         
         val startStr = getSectionStartTime(course.startSection, sectionTimes) ?: ""
          val endSectionNum = course.startSection + course.duration - 1
         val endStr = if (endSectionNum - 1 in sectionTimes.indices) {
             sectionTimes[endSectionNum - 1].endTime
         } else ""
         
         if (startStr.isNotEmpty() && endStr.isNotEmpty()) {
             return "$startStr - $endStr"
         }
         return "${course.startSection}-${endSectionNum}节"
    }

    // 兼容不同时间格式（例如 8:00 / 08:00），避免解析失败导致课程一直被视为未结束
    private fun parseSectionTime(value: String): LocalTime? {
        if (value.isBlank()) return null
        val trimmed = value.trim()
        val parts = trimmed.split(":")
        if (parts.size == 2) {
            val hour = parts[0].toIntOrNull()
            val minute = parts[1].toIntOrNull()
            if (hour == 24) {
                return if (minute == 0) LocalTime.MAX else null
            }
        }
        val formatters = listOf(
            DateTimeFormatter.ofPattern("H:mm"),
            DateTimeFormatter.ofPattern("HH:mm")
        )
        for (formatter in formatters) {
            runCatching { return LocalTime.parse(trimmed, formatter) }
        }
        return null
    }

    private fun computeNextCourseEndMillis(
        courses: List<Course>,
        sectionTimes: List<SectionTime>,
        today: LocalDate,
        now: LocalTime
    ): Long? {
        if (courses.isEmpty() || sectionTimes.isEmpty()) return null
        var nextEndTime: LocalTime? = null
        courses.forEach { course ->
            val endSectionNum = course.startSection + course.duration - 1
            val endStr = if (endSectionNum - 1 in sectionTimes.indices) {
                sectionTimes[endSectionNum - 1].endTime
            } else {
                ""
            }
            val endTime = parseSectionTime(endStr) ?: return@forEach
            if (endTime.isAfter(now)) {
                if (nextEndTime == null || endTime.isBefore(nextEndTime)) {
                    nextEndTime = endTime
                }
            }
        }
        val targetTime = nextEndTime ?: return null
        val triggerAt = today.atTime(targetTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nowMillis = java.time.Instant.now().toEpochMilli()
        return if (triggerAt > nowMillis) triggerAt else null
    }

    private fun isCourseActive(course: Course, sectionTimes: List<SectionTime>, now: LocalTime): Boolean {
        if (sectionTimes.isEmpty()) return false
        
        val startStr = getSectionStartTime(course.startSection, sectionTimes) ?: return false
        val endSectionNum = course.startSection + course.duration - 1
        val endStr = if (endSectionNum - 1 in sectionTimes.indices) {
             sectionTimes[endSectionNum - 1].endTime
         } else return false
         
        try {
            val startTime = parseSectionTime(startStr) ?: return false
            val endTime = parseSectionTime(endStr) ?: return false
            
            return !now.isBefore(startTime) && !now.isAfter(endTime)
        } catch (e: Exception) {
            return false
        }
    }
    
    private fun isCourseCurrentOrFuture(course: Course, sectionTimes: List<SectionTime>, now: LocalTime): Boolean {
         if (sectionTimes.isEmpty()) return true
         
         val endSectionNum = course.startSection + course.duration - 1
         val endStr = if (endSectionNum - 1 in sectionTimes.indices) {
             sectionTimes[endSectionNum - 1].endTime
         } else return true
         
         try {
            val endTime = parseSectionTime(endStr) ?: return true
             return now.isBefore(endTime)
         } catch (e: Exception) {
             return true
         }
    }

    private fun getDayOfWeekText(day: Int): String {
        return when (day) {
            1 -> "一"
            2 -> "二"
            3 -> "三"
            4 -> "四"
            5 -> "五"
            6 -> "六"
            7 -> "日"
            else -> ""
        }
    }
    
    private fun getMainActivityClassName(): android.content.ComponentName {
         return android.content.ComponentName("com.dawncourse.app", "com.dawncourse.app.MainActivity")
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
        WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait(context.applicationContext, forceLauncherUpdate = true)
    }
}
