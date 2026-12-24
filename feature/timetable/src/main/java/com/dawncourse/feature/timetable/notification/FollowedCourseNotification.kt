package com.dawncourse.feature.timetable.notification

import android.annotation.SuppressLint
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.timetable.R
import dagger.Lazy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** 提交成功仅代表系统接受此请求，实际展示由设备决定。 */
enum class FollowedTestResult {
    /** 系统提交完成，或同模式测试仍活跃。 */
    SUBMITTED,
    /** 真实关注占用唯一通知槽。 */
    REAL_SESSION_ACTIVE,
    /** 切换测试模式前须结束原测试。 */
    OTHER_TEST_ACTIVE,
    /** 应用不可发布普通通知。 */
    PERMISSION_DENIED,
    /** 关注课程通知频道已被关闭。 */
    CHANNEL_DISABLED,
    /** 系统或频道无法请求 Android 提升。 */
    ANDROID_UNAVAILABLE,
    /** 设备无可用的小米协议模板。 */
    XIAOMI_UNSUPPORTED,
    /** 本机身份与当前协议的授权配置预检未通过。 */
    XIAOMI_BUILD_UNVERIFIED,
    /** 小米焦点通知开关已关闭，或公开查询未返回可用结果。 */
    XIAOMI_PERMISSION_UNAVAILABLE,
    /** 真实通知结构或负载大小未满足测试请求。 */
    FORM_UNAVAILABLE,
    /** 系统提交失败或会话窗口已结束。 */
    FAILED,
}

/** 诊断只显示能力和发布状态，不读取课程名称或用户身份。 */
data class FollowedNotificationDiagnostics(
    /** 系统报告的焦点通知协议，`0` 表示没有读到版本。 */
    val xiaomiProtocol: Int,
    val supportsXiaomiFocus: Boolean,
    val supportsXiaomiIsland: Boolean,
    val canShowXiaomiFocus: Boolean?,
    /** 对本机协议的本地预检，厂商审核和设备白名单由小米系统执行。 */
    val xiaomiBuildAuthorized: Boolean,
    /** 当前活动通知实际携带的参数，未观察到活动通知时为 `null`。 */
    val hasXiaomiFocusPayload: Boolean?,
    val canPostPromotedNotifications: Boolean?,
    val hasPromotableCharacteristics: Boolean?,
    /** 由 Android 系统设置的标记，API 不适用或找不到活动通知时为 `null`。 */
    val isPromotedOngoing: Boolean?,
    val testEndsAt: Instant?,
    internal val testToken: String?,
) {
    /** 应用无公开接口观测小米岛是否可见，系统提升标记仅描述 Android。 */
    val islandVisibility: XiaomiIslandVisibility get() = XiaomiIslandVisibility.UNKNOWN
}

enum class XiaomiIslandVisibility {
    /** 需要由操作者在设备上观察。 */
    UNKNOWN,
}

/** 真实关注与短时测试独占同一通知槽，发布、刷新与取消按会话令牌串行化。 */
@Singleton
class FollowedCourseNotification @Inject constructor(
    @ApplicationContext private val context: Context,
    private val readiness: Lazy<OperationalDataGate>,
    private val profiles: Lazy<TimetableProfileRepository>,
    private val gate: Lazy<ActiveTimetableActionGate>,
    private val settings: Lazy<SettingsRepository>,
    private val calendar: Lazy<CourseCalendarRepository>,
) {
    private val manager by lazy { context.getSystemService(NotificationManager::class.java) }
    private val preferences by lazy { context.getSharedPreferences("followed_course_notification", Context.MODE_PRIVATE) }
    private val probe = FollowedNotificationCapabilityProbe(context)
    private var submittedAtElapsedMs: Long = 0L
    private val boundaryEnqueues = mutableSetOf<FollowedBoundaryOwner>()
    private val pendingStops = ConcurrentHashMap.newKeySet<String>()
    private val backgroundRefresh = FollowedBackgroundRefresh()
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 复用主进程 Application 初始化入口，仅监听解锁这一补刷新边界。 */
    @MainThread
    fun observeActivityVisibility(application: Application) {
        ContextCompat.registerReceiver(
            application,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != Intent.ACTION_USER_PRESENT) return
                    val ticket = backgroundRefresh.request()
                    val pending = goAsync()
                    refreshScope.launch {
                        try {
                            refreshAfterUnlock(ticket)
                        } catch (failure: Exception) {
                            Log.w(LOG_TAG, "解锁实况刷新失败: ${failure.javaClass.simpleName}")
                        } finally {
                            pending.finish()
                        }
                    }
                }
            },
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private suspend fun refreshAfterUnlock(ticket: FollowedBackgroundRefresh.Ticket) {
        val session = synchronized(this) {
            readSession()?.takeIf { backgroundRefresh.isPending(ticket) && ticket.matches(it, Instant.now()) }
        } ?: return
        if (session.isTest) {
            synchronized(this) {
                if (readSession() == session && backgroundRefresh.tryCommit(ticket)) refresh(session, null, refreshProgress = true)
            }
        } else {
            when (readiness.get().readiness()) {
                OperationalDataReadiness.READY -> recheckReal(session, ticket)
                OperationalDataReadiness.RECOVERY_REQUIRED -> stop(session.token)
                OperationalDataReadiness.STARTING -> Unit
            }
        }
    }

    /** 独立边界在门内重新读取课次，锁顺序始终为活动课表门先于通知锁。 */
    internal suspend fun recheckReal(
        session: FollowedCourseSession,
        ticket: FollowedBackgroundRefresh.Ticket? = null,
    ): FollowedReconcileResult {
        val target = session.target ?: return FollowedReconcileResult.DONE
        val active = profiles.get().getActiveContext()
        if (active != null && active.profile.uuid == target.profileUuid && active.semester?.id == target.semesterId) {
            val result = gate.get().executeIfActive(active.profile.id, target.semesterId) {
                if (it.profile.uuid != target.profileUuid) return@executeIfActive null
                val deviceZone = ZoneId.systemDefault()
                val times = settings.get().settings.first().sectionTimes
                val policy = calendar.get().observePolicy(target.semesterId).first()
                val current = findScheduledOccurrence(session, policy, deviceZone, times)
                reconcileCurrent(session, current, policy, deviceZone, times, ticket)
            }
            if (result != null) return result
        }
        synchronized(this) {
            if (readSession()?.boundaryOwner == session.boundaryOwner &&
                (ticket == null || backgroundRefresh.tryCommit(ticket))
            ) stop(session.token)
        }
        return FollowedReconcileResult.DONE
    }

    /** 调整可移出普通提醒的查询范围，仅查询日历证实的候选实际日期。 */
    private suspend fun findScheduledOccurrence(
        session: FollowedCourseSession,
        policy: CourseCalendarPolicy,
        zone: ZoneId,
        times: List<SectionTime>,
    ): CourseOccurrence? {
        val target = session.target ?: return null
        return target.candidateDates(policy).flatMap { day ->
            calendar.get().readOccurrences(target.semesterId, day, day, zone, times).getOrThrow()
        }.let { session.match(target.profileUuid, it) }
    }

    /** 调用方在活动课表门内重新读取真实课次及实际生效的作息。 */
    internal suspend fun post(
        profileUuid: String,
        occurrence: CourseOccurrence,
        policy: CourseCalendarPolicy,
        deviceZone: ZoneId,
        times: List<SectionTime>,
    ): Boolean = withContext(Dispatchers.IO) {
        val now = Instant.now()
        val start = occurrence.startAt ?: return@withContext false
        val end = occurrence.endAt ?: return@withContext false
        val timeline = FollowedCourseTimeline.resolve(occurrence, policy, deviceZone, times)
        if (!occurrence.canStartFollowing(now) || timeline.lunch?.contains(now) == true) return@withContext false
        val target = FollowedOccurrence(
            profileUuid, occurrence.course.semesterId, occurrence.actualDate, occurrence.id.stableKey, start,
            occurrence.location.trim(),
        )
        synchronized(this@FollowedCourseNotification) {
            val session = FollowedCourseSession(newToken(), now, end, target, timeline = timeline, revision = newToken())
            startSession(session, occurrence) == FollowedTestResult.SUBMITTED
        }
    }

    /** 测试无需课程库，重复点击沿用当前测试。真正的关注操作可接替它。 */
    suspend fun startTest(mode: FollowedTestMode = FollowedTestMode.AUTOMATIC): FollowedTestResult = withContext(Dispatchers.IO) {
        synchronized(this@FollowedCourseNotification) {
            val now = Instant.now()
            val existing = readSession()?.takeIf { current ->
                now >= current.posted && now < current.expires &&
                    (current.pausedForLunch || isAwaitingNotification(current, now) || ownNotification(current.token) != null)
            }
            when {
                existing?.allowsTest(now) == false -> FollowedTestResult.REAL_SESSION_ACTIVE
                existing?.isTest == true -> {
                    if (mode == FollowedTestMode.AUTOMATIC || existing.testMode == mode) FollowedTestResult.SUBMITTED
                    else FollowedTestResult.OTHER_TEST_ACTIVE
                }
                else -> startSession(FollowedCourseSession(newToken(), now, now.plusSeconds(90), null, mode), null)
            }
        }
    }

    /** 诊断页的结束按钮只匹配它所看到的测试会话。 */
    suspend fun endTest(token: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(this@FollowedCourseNotification) {
            val session = readSession()?.takeIf { it.belongsTo(token, testOnly = true) } ?: return@synchronized false
            stop(session.token)
            true
        }
    }

    /** 在读计划快照之前捕获所有权，墙钟回拨时仍能拒绝替换后的会话。 */
    @Synchronized
    internal fun ownerForScheduleSnapshot(): FollowedBoundaryOwner? = readSession()?.boundaryOwner

    /** 日常重排已持有活动课表门，沿用同次快照和作息。 */
    internal suspend fun reconcile(
        profileUuid: String?,
        semesterId: Long?,
        occurrences: List<CourseOccurrence>,
        observedAt: Instant,
        policy: CourseCalendarPolicy?,
        deviceZone: ZoneId,
        times: List<SectionTime>,
        owner: FollowedBoundaryOwner?,
        correctClock: Boolean,
    ): FollowedReconcileResult {
        val session = synchronized(this) {
            val current = readSession()
            if (current == null && owner == null) preferences.getString("token", null)?.let(::stop)
            current?.takeIf {
                !it.isTest && it.boundaryOwner == owner && (correctClock || it.posted <= observedAt)
            }
        } ?: return FollowedReconcileResult.DONE
        val target = session.target ?: return FollowedReconcileResult.DONE
        if (target.profileUuid != profileUuid || target.semesterId != semesterId || policy == null) {
            synchronized(this) { if (readSession()?.boundaryOwner == owner) stop(session.token) }
            return FollowedReconcileResult.DONE
        }
        val actual = session.match(profileUuid, occurrences) ?: findScheduledOccurrence(session, policy, deviceZone, times)
        return reconcileCurrent(session, actual, policy, deviceZone, times, correctClock = correctClock)
    }

    @Synchronized
    private fun reconcileCurrent(
        expected: FollowedCourseSession,
        occurrence: CourseOccurrence?,
        policy: CourseCalendarPolicy,
        deviceZone: ZoneId,
        times: List<SectionTime>,
        ticket: FollowedBackgroundRefresh.Ticket? = null,
        correctClock: Boolean = false,
    ): FollowedReconcileResult {
        val done = FollowedReconcileResult.DONE
        val now = Instant.now()
        val session = readSession()?.takeIf { it == expected.copy(boundariesPending = it.boundariesPending) } ?: return done
        if (session.token in pendingStops || (ticket != null && !backgroundRefresh.tryCommit(ticket))) return done
        val target = session.target ?: return done
        val start = occurrence?.startAt
        val end = occurrence?.endAt
        if (occurrence == null || start == null || end == null || now >= session.expires || !hasRefreshPermission()) {
            stop(session.token)
            return done
        }
        val previous = ownNotification(session.token)
        if (previous == null && isAwaitingNotification(session, now)) return FollowedReconcileResult.AWAITING_SUBMISSION
        if (previous == null && !session.pausedForLunch) {
            stop(session.token)
            return done
        }
        val timeline = FollowedCourseTimeline.resolve(occurrence, policy, deviceZone, times)
        val stageChange = session.changeStage(occurrence, now)
        val lunch = timeline.lunch
        val next = session.copy(
            end = end,
            target = target.copy(start = start, date = occurrence.actualDate, location = occurrence.location.trim()),
            timeline = timeline,
            change = when (stageChange) {
                FollowedCourseStage.CHANGED_SOON -> FollowedCourseChange(
                    Instant.ofEpochMilli(now.toEpochMilli()), target.location?.takeIf { it != occurrence.location.trim() },
                )
                FollowedCourseStage.CHANGED_LATER -> null
                else -> session.change
            },
            // 时钟回拨到午休之前时沿用已确认的暂停，仍只在真实下午窗口恢复。
            pausedForLunch = lunch?.let { now < it.end && (now >= it.start || session.pausedForLunch) } == true,
        )
        if (stageChange == FollowedCourseStage.CHANGED_LATER) {
            if (session.token in pendingStops || (previous != null && ownNotification(session.token) == null)) return done
            postStaticChange(occurrence, timeline.zone, target.location)
            // 已开课且仍是同一实际日期时，可继续展示这个已关注课次的真实窗口。
            if (target.date != occurrence.actualDate || now < start || now >= end) {
                stop(session.token)
                return done
            }
        }
        val corrected = if (correctClock) next.correctClock(now) else next
        if (corrected == null) {
            stop(session.token)
            return done
        }
        val scheduleChanged = correctClock || session.start != corrected.start || session.end != corrected.end ||
            session.timeline != corrected.timeline
        val updated = if (scheduleChanged) corrected.copy(revision = newToken(), boundariesPending = true) else corrected
        if (updated.pausedForLunch && !session.pausedForLunch) {
            // 先确认卡片仍属于该会话并撤下，再记录续接资格。进程中断时宁可不重发。
            if (session.token in pendingStops || ownNotification(session.token) == null) {
                stop(session.token)
                return done
            }
            manager?.cancel(TAG, NOTIFICATION_ID)
            backgroundRefresh.recordSubmission(null)
        }
        if (updated != session && !store(updated)) {
            stop(session.token)
            return done
        }
        ensureBoundaries(updated, now)
        if (!updated.pausedForLunch) {
            refresh(
                updated, occurrence,
                resumeAfterLunch = session.canResumeAfterLunch(updated, now),
                refreshProgress = ticket != null,
                forceClockRefresh = correctClock,
            )
        }
        return done
    }

    /** 标记先持久化，异步入队确认后才清理旧边界。未确认的版本可由下次对账或旧边界补齐。 */
    private fun ensureBoundaries(session: FollowedCourseSession, after: Instant) {
        val owner = session.boundaryOwner
        if (!session.boundariesPending || session.token in pendingStops || !boundaryEnqueues.add(owner)) return
        refreshScope.launch {
            try {
                val enqueued = enqueueFollowedBoundaryWithRetry {
                    runSuspendCatching {
                        val operation = synchronized(this@FollowedCourseNotification) {
                            val current = readSession()?.takeIf { it.hasPendingBoundaries(owner, owner.token in pendingStops) }
                                ?: return@runSuspendCatching null
                            FollowedCourseBoundaryWorker.enqueue(context, current, after)
                        }
                        // 超时不能确定是否已落盘，保留持久待办；只有明确失败才就地再试一次。
                        if (operation == null) true else withTimeoutOrNull(BOUNDARY_ENQUEUE_WAIT_MS) {
                            awaitWorkManagerOperation(operation)
                        }
                    }.getOrElse { failure ->
                        Log.w(LOG_TAG, "关注边界入队失败: ${failure.javaClass.simpleName}")
                        false
                    }
                }
                if (!enqueued) return@launch
                val obsolete = withTimeoutOrNull(BOUNDARY_ENQUEUE_WAIT_MS) {
                    FollowedCourseBoundaryWorker.obsoleteWork(context, owner)
                } ?: return@launch
                synchronized(this@FollowedCourseNotification) {
                    val current = readSession()?.acknowledgeBoundaries(owner, owner.token in pendingStops)
                        ?: return@synchronized
                    if (preferences.edit().putBoolean("boundariesPending", current.boundariesPending).commit()) {
                        FollowedCourseBoundaryWorker.cancelObsolete(context, obsolete)
                    } else {
                        // commit 失败也会先更新内存。恢复待办，等待同一版本再对账。
                        preferences.edit().putBoolean("boundariesPending", true).apply()
                    }
                }
            } catch (failure: Exception) {
                Log.w(LOG_TAG, "关注边界入队确认失败: ${failure.javaClass.simpleName}")
            } finally {
                synchronized(this@FollowedCourseNotification) { boundaryEnqueues.remove(owner) }
            }
        }
    }

    /** 数据恢复时撤下真实关注，合成测试继续由自己的边界结束。 */
    @Synchronized
    internal fun invalidateReal() {
        if (readSession()?.isTest == true) return
        preferences.getString("token", null)?.let(::stop)
    }

    /** 已提交新版本时拒绝旧边界，只在仍有本令牌的未完成重排时借旧任务恢复。 */
    @Synchronized
    internal fun sessionForBoundary(
        owner: FollowedBoundaryOwner,
        now: Instant,
        recoverPending: Boolean = true,
    ): FollowedCourseSession? {
        val session = readSession()?.takeIf {
            it.acceptsBoundary(owner, recoverPending) && it.token !in pendingStops
        } ?: return null
        if (now >= session.expires) {
            stop(session.token)
            return null
        }
        return session
    }

    @Synchronized
    internal fun stopForBoundary(owner: FollowedBoundaryOwner) {
        if (readSession()?.boundaryOwner == owner) stop(owner.token)
    }

    @Synchronized
    internal fun refreshTest(token: String) {
        val session = readSession()?.takeIf { it.belongsTo(token, testOnly = true) } ?: return
        ensureBoundaries(session, Instant.now())
        refresh(session, null)
    }

    @Synchronized
    fun stop(token: String) {
        if (preferences.getString("token", null) != token) return
        manager?.cancel(TAG, NOTIFICATION_ID)
        preferences.edit().clear().apply()
        backgroundRefresh.recordSubmission(null)
        FollowedCourseBoundaryWorker.cancel(context, token)
    }

    /** 广播线程只安排撤销，避免等待正在查询厂商能力的发布锁。 */
    internal fun stopFromNotificationAction(token: String, finish: () -> Unit) {
        if (!pendingStops.add(token)) {
            finish()
            return
        }
        refreshScope.launch {
            try {
                runSuspendCatching { stop(token) }.onFailure {
                    Log.w(LOG_TAG, "关注课程撤销失败: ${it.javaClass.simpleName}")
                }
            } finally {
                pendingStops.remove(token)
                finish()
            }
        }
    }

    /** 读取设备、配置及系统返回的提升标记；提交后未观察到记录时留空。 */
    suspend fun diagnostics(): FollowedNotificationDiagnostics = withContext(Dispatchers.IO) {
        synchronized(this@FollowedCourseNotification) {
            val notifications = manager
            val capabilities = notifications?.let { probe.read(it, it.getNotificationChannel(CHANNEL_ID)?.importance) }
                ?: FollowedNotificationCapabilities()
            val now = Instant.now()
            val session = readSession()?.takeIf { it.stage(now) != null }
            val active = session?.let { ownNotification(it.token) }
            val testSession = session?.takeIf { it.isTest && (active != null || isAwaitingNotification(it, now)) }
            FollowedNotificationDiagnostics(
                xiaomiProtocol = capabilities.protocol,
                supportsXiaomiFocus = capabilities.supportsFocus,
                supportsXiaomiIsland = capabilities.islandSupported,
                canShowXiaomiFocus = capabilities.focusAllowed,
                xiaomiBuildAuthorized = capabilities.buildAuthorized,
                hasXiaomiFocusPayload = active?.let { !it.extras.getString(XiaomiFocusTemplate.PARAM).isNullOrEmpty() },
                canPostPromotedNotifications = capabilities.canPostPromoted.takeIf { Build.VERSION.SDK_INT >= 36 },
                hasPromotableCharacteristics = if (Build.VERSION.SDK_INT >= 36) active?.hasPromotableCharacteristics() else null,
                isPromotedOngoing = if (Build.VERSION.SDK_INT >= 36 && active != null) {
                    active.flags and Notification.FLAG_PROMOTED_ONGOING != 0
                } else null,
                testEndsAt = testSession?.end,
                testToken = testSession?.token,
            )
        }
    }

    /** 复用原通知槽。先交给系统撤销旧卡片，再保存和发布新会话。 */
    private fun startSession(requested: FollowedCourseSession, occurrence: CourseOccurrence?): FollowedTestResult {
        val session = requested.copy(boundariesPending = true)
        if (!NotificationHelper.canPostNotifications(context)) return FollowedTestResult.PERMISSION_DENIED
        val notifications = manager ?: return FollowedTestResult.FAILED
        return runCatching {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.followed_course_title), NotificationManager.IMPORTANCE_LOW),
            )
            val importance = notifications.getNotificationChannel(CHANNEL_ID)?.importance
            if (importance == NotificationManager.IMPORTANCE_NONE) {
                return FollowedTestResult.CHANNEL_DISABLED
            }
            val capabilities = probe.read(notifications, importance)
            val mode = session.testMode
            val planned = capabilities.form(mode)
            if (!planned.satisfies(mode)) {
                return when {
                    mode != FollowedTestMode.ANDROID && !capabilities.supportsTemplate -> FollowedTestResult.XIAOMI_UNSUPPORTED
                    mode != FollowedTestMode.ANDROID && !capabilities.buildAuthorized -> FollowedTestResult.XIAOMI_BUILD_UNVERIFIED
                    mode != FollowedTestMode.ANDROID && capabilities.focusAllowed != true -> FollowedTestResult.XIAOMI_PERMISSION_UNAVAILABLE
                    else -> FollowedTestResult.ANDROID_UNAVAILABLE
                }
            }
            val built = buildNotification(session, occurrence, capabilities, newSession = true) ?: return FollowedTestResult.FAILED
            if (!built.form.satisfies(mode)) return FollowedTestResult.FORM_UNAVAILABLE
            val published = replaceFollowedCourseNotification(
                withdrawCurrent = { preferences.getString("token", null)?.let(::stop) },
                persistReplacement = { store(session) },
                publishReplacement = {
                    if (session.stage(Instant.now()) == null) false else {
                        submitNotification(notifications, session, built.notification)
                        true
                    }
                },
                discardReplacement = { stop(session.token) },
            )
            if (!published) return FollowedTestResult.FAILED
            ensureBoundaries(session, session.posted)
            FollowedTestResult.SUBMITTED
        }.getOrElse {
            Log.w(LOG_TAG, "关注课程通知提交失败: ${it.javaClass.simpleName}")
            FollowedTestResult.FAILED
        }
    }

    private fun hasRefreshPermission(): Boolean = NotificationHelper.canPostNotifications(context) &&
        manager?.getNotificationChannel(CHANNEL_ID)?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true

    /** 已由应用确认的午休暂停可恢复。其它刷新必须持续持有系统卡片。 */
    private fun refresh(
        session: FollowedCourseSession,
        occurrence: CourseOccurrence?,
        resumeAfterLunch: Boolean = false,
        refreshProgress: Boolean = false,
        forceClockRefresh: Boolean = false,
    ) {
        if (session.token in pendingStops) return
        val notifications = manager ?: return
        val previous = ownNotification(session.token)
        val now = Instant.now()
        if (previous == null && isAwaitingNotification(session, now)) return
        if (session.stage(now) == null || !hasRefreshPermission() || (previous == null && !resumeAfterLunch)) {
            stop(session.token)
            return
        }
        val capabilities = probe.read(notifications, notifications.getNotificationChannel(CHANNEL_ID)?.importance)
        val built = buildNotification(session, occurrence, capabilities, newSession = resumeAfterLunch, now = now)
            ?: return
        if (!forceClockRefresh && previous != null && hasSamePresentation(previous, built.notification) &&
            (!refreshProgress || previous.extras.getInt(EXTRA_PROGRESS_MINUTE) == built.notification.extras.getInt(EXTRA_PROGRESS_MINUTE))
        ) return
        if ((previous != null && ownNotification(session.token) == null) || !canRefreshCurrentSession(session) ||
            session.stage(Instant.now()) != session.stage(now)
        ) return
        submitNotification(notifications, session, built.notification)
    }

    private fun canRefreshCurrentSession(session: FollowedCourseSession): Boolean = session.canRefresh(
        current = readSession(),
        now = Instant.now(),
        stopRequested = session.token in pendingStops,
    )

    @SuppressLint("MissingPermission") // 调用者在通知锁内检查权限，平台仍拦截并发撤权后的提交。
    private fun submitNotification(manager: NotificationManager, session: FollowedCourseSession, notification: Notification) {
        manager.notify(TAG, NOTIFICATION_ID, notification)
        submittedAtElapsedMs = SystemClock.elapsedRealtime()
        backgroundRefresh.recordSubmission(session.token)
    }

    /** 只比较阶段、真实边界和文案。单纯因时间流逝变化的进度与剩余秒数不触发重复投递。 */
    private fun hasSamePresentation(previous: Notification, next: Notification): Boolean {
        val before = previous.extras
        val after = next.extras
        return before.getString(EXTRA_PRESENTATION) == after.getString(EXTRA_PRESENTATION) &&
            before.getCharSequence(Notification.EXTRA_TITLE)?.toString() == after.getCharSequence(Notification.EXTRA_TITLE)?.toString() &&
            before.getCharSequence(Notification.EXTRA_TEXT)?.toString() == after.getCharSequence(Notification.EXTRA_TEXT)?.toString() &&
            before.getString(Notification.EXTRA_TEMPLATE) == after.getString(Notification.EXTRA_TEMPLATE) &&
            before.containsKey(XiaomiFocusTemplate.PARAM) == after.containsKey(XiaomiFocusTemplate.PARAM) &&
            before.getBoolean(EXTRA_ANDROID_PROMOTION_REQUEST) == after.getBoolean(EXTRA_ANDROID_PROMOTION_REQUEST)
    }

    private data class BuiltNotification(val notification: Notification, val form: FollowedNotificationForm)

    /** 由真实阶段推导文案、状态栏短文本与小米右翼，平台只负责展示。 */
    private fun buildNotification(
        session: FollowedCourseSession,
        occurrence: CourseOccurrence?,
        capabilities: FollowedNotificationCapabilities,
        newSession: Boolean,
        now: Instant = Instant.now(),
    ): BuiltNotification? {
        val stage = session.stage(now) ?: return null
        val title = occurrence?.course?.name?.trim()?.takeIf { it.isNotEmpty() }?.limitCodePoints(120)
            ?: context.getString(if (session.isTest) R.string.followed_course_test_title else R.string.followed_course_title)
        val location = occurrence?.location?.trim()?.takeIf { it.isNotEmpty() }?.limitCodePoints(120)
        val startTime = clockTime(session.start, session.timeline.zone)
        val endTime = clockTime(session.end, session.timeline.zone)
        val anchorTime = clockTime(session.anchor(now), session.timeline.zone)
        val period = context.getString(R.string.followed_course_period, startTime, endTime)
        val stageText = context.getString(stage.label)
        val placeChanged = session.change?.previousLocation
        val changedLabel = if (placeChanged != null) stageText else context.getString(R.string.followed_course_rescheduled)
        val currentBreak = session.timeline.gaps.firstOrNull { now in it }
        val inMultiBlock = session.timeline.gaps.isNotEmpty() || session.timeline.lunch != null
        val countdown = stage.usesCountdown
        val contentTitle = when (stage) {
            FollowedCourseStage.ENDED -> context.getString(R.string.followed_course_finished_title, title)
            FollowedCourseStage.CHANGED_SOON -> context.getString(R.string.followed_course_change_title, title, changedLabel)
            else -> title
        }
        val locationChange = if (placeChanged != null) {
            context.getString(R.string.followed_course_change_place,
                placeChanged.ifBlank { unknownLocation() }.limitCodePoints(120), location ?: unknownLocation())
        } else location
        val content = when (stage) {
            FollowedCourseStage.ENDED -> detail(endTime, location)
            FollowedCourseStage.CHANGED_SOON -> detail(locationChange, context.getString(R.string.followed_course_change_start, startTime))
            else -> detail(location, if (inMultiBlock) period else occurrence?.let(::sectionLabel) ?: stageText)
        }
        val breakLabel = currentBreak?.let {
            context.getString(R.string.followed_course_break, Duration.between(it.start, it.end).toMinutes())
        }
        val expanded = when {
            stage == FollowedCourseStage.ENDED -> context.getString(R.string.followed_course_finished_detail, endTime)
            stage == FollowedCourseStage.UPCOMING -> detail(content, detail(stageText, period))
            stage == FollowedCourseStage.CHANGED_SOON -> content
            breakLabel != null -> detail(content, breakLabel)
            else -> detail(content, context.getString(R.string.followed_course_oem_detail, stageText, anchorTime))
        }
        val changeShort = if (placeChanged != null && location != null) {
            context.getString(R.string.followed_course_change_short, classroomShortCode(location))
        } else context.getString(R.string.followed_course_change_time_short)
        val shortText = stage.shortCriticalText(startTime, anchorTime, changeShort)
        val stopLabel = context.getString(R.string.followed_course_end_action)
        val stop = Intent(context, StopFollowingCourseReceiver::class.java)
            .setData(Uri.fromParts("dawncourse-follow", session.token, null))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val stopIntent = PendingIntent.getBroadcast(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
        val action = Notification.Action.Builder(courseIcon(), stopLabel, stopIntent).build()
        val colors = notificationColors()
        val color = when (stage) {
            FollowedCourseStage.ENDED -> colors.ended
            FollowedCourseStage.CHANGED_SOON -> colors.changed
            else -> colors.course
        }
        val remaining = session.timeoutMillis(now)
        val builder = baseNotification(contentTitle, detail(content, breakLabel))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setColor(color)
            .setTimeoutAfter(remaining)
            .setDeleteIntent(stopIntent)
            .addAction(action)
        if (countdown) {
            builder.setWhen(session.end.toEpochMilli()).setShowWhen(true)
                .setUsesChronometer(true).setChronometerCountDown(true)
        }
        val planned = capabilities.form(session.testMode)
        val progress = session.progress(stage, now)
        val extras = Bundle().apply {
            putString(EXTRA_TOKEN, session.token)
            putInt(EXTRA_PROGRESS_MINUTE, (progress?.elapsed ?: 0) / 60)
            putString(EXTRA_PRESENTATION, listOf(stage, session.start, session.end, session.revision, anchorTime,
                shortText, currentBreak, session.change?.observedAt, color, planned.xiaomi).joinToString("|"))
        }
        val (aux, primary) = when (stage) {
            FollowedCourseStage.UPCOMING -> location.orEmpty() to startTime
            FollowedCourseStage.CHANGED_SOON ->
                context.getString(R.string.followed_course_minutes_to_start, minutesUntil(now, session.start)) to changeShort
            FollowedCourseStage.MULTI_BLOCK -> context.getString(R.string.followed_course_blocks, session.timeline.gaps.size + 1) to anchorTime
            FollowedCourseStage.ALL_DAY -> context.getString(
                if (session.timeline.lunch?.start == session.anchor(now)) R.string.followed_course_am else R.string.followed_course_pm,
            ) to anchorTime
            FollowedCourseStage.ENDED -> "" to stageText
            FollowedCourseStage.ENDING -> context.getString(R.string.followed_course_time_left) to endTime
            else -> context.getString(R.string.followed_course_end_time) to anchorTime
        }
        val xiaomiPayload = XiaomiFocusTemplate.build(
            capabilities = capabilities,
            mode = session.testMode,
            title = contentTitle,
            stage = if (stage == FollowedCourseStage.CHANGED_SOON) changedLabel else stageText,
            details = expanded,
            stopLabel = stopLabel,
            secondsLeft = roundedSeconds(remaining),
            islandSecondsLeft = roundedSeconds(session.islandTimeoutMillis(now)),
            newSession = newSession,
            summary = XiaomiIslandSummary(title, aux, primary,
                if (countdown) XiaomiIslandCountdown(session.ending, session.end, now) else null),
        )?.let { JSONObject(it).toString().takeIf(XiaomiFocusTemplate::fits) }
        if (xiaomiPayload != null) {
            extras.putString(XiaomiFocusTemplate.PARAM, xiaomiPayload)
            extras.putBundle(XiaomiFocusTemplate.ACTIONS, Bundle().apply { putParcelable(XiaomiFocusTemplate.STOP, action) })
            if (planned.xiaomi == XiaomiFocusProtocol.OS3) {
                extras.putBundle(XiaomiFocusTemplate.PICS, Bundle().apply { putParcelable(XiaomiFocusTemplate.ICON, courseIcon()) })
            }
        }
        builder.setExtras(extras)
        val bigText = Notification.BigTextStyle().bigText(expanded)
        builder.setStyle(bigText)
        if (Build.VERSION.SDK_INT >= 36) {
            if (planned.android && shortText != null) builder.setShortCriticalText(shortText)
            progress?.let {
                builder.setStyle(Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgressSegments(progress.segments.map {
                        Notification.ProgressStyle.Segment(it.seconds).setColor(if (it.neutral) colors.breakTime else color)
                    })
                    .setProgressPoints(progress.points.map { Notification.ProgressStyle.Point(it).setColor(colors.breakTime) })
                    .setProgressTrackerIcon(Icon.createWithResource(context, R.drawable.ic_dawn_progress_tracker))
                    .setProgress(progress.elapsed))
            }
        }
        val candidate = builder.build()
        val nativeValid = if (Build.VERSION.SDK_INT >= 36) {
            // 新版系统的结构检查会读取请求位，基础 API 36 仍可据真实结构拒绝提升。
            validatePromotionCandidate(
                planned = planned.android,
                setRequest = { requested ->
                    if (requested) candidate.extras.putBoolean(EXTRA_ANDROID_PROMOTION_REQUEST, true)
                    else candidate.extras.remove(EXTRA_ANDROID_PROMOTION_REQUEST)
                },
                checkPlatform = { candidate.hasPromotableCharacteristics() },
            )
        } else false
        return BuiltNotification(candidate, planned.validated(nativeValid, xiaomiPayload != null))
    }

    @SuppressLint("MissingPermission") // 实况对账已检查普通通知权限。
    private fun postStaticChange(occurrence: CourseOccurrence, zone: ZoneId, previousLocation: String?) {
        val start = occurrence.startAt ?: return
        val title = context.getString(R.string.followed_course_change_title,
            occurrence.course.name.limitCodePoints(120), context.getString(R.string.followed_course_rescheduled))
        val date = CHANGE_DATE.withZone(zone).format(start)
        val location = occurrence.location.trim().ifBlank { unknownLocation() }.limitCodePoints(120)
        val actual = "$location ${clockTime(start, zone)}"
        val changed = if (previousLocation != null && previousLocation != occurrence.location.trim()) {
            context.getString(R.string.followed_course_change_later, actual)
        } else actual
        val text = detail("$date ${sectionLabel(occurrence)}", changed)
        manager?.notify(TAG, CHANGE_NOTIFICATION_ID, baseNotification(title, text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build())
    }

    private fun baseNotification(title: String, content: String): Notification.Builder =
        Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_dawn_active_cell)
            .setContentTitle(title)
            .setContentText(content)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .apply {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                    setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
                }
            }

    private fun courseIcon(): Icon = Icon.createWithResource(context, R.drawable.ic_stat_dawn_active_cell)
    private fun unknownLocation(): String = context.getString(R.string.followed_course_place_pending)
    private fun detail(first: String?, second: String?): String = listOfNotNull(first, second).joinToString(" · ")

    private fun sectionLabel(occurrence: CourseOccurrence): String = with(occurrence.course) {
        if (duration <= 1) context.getString(R.string.followed_course_section, startSection)
        else context.getString(R.string.followed_course_section_range, startSection, startSection + duration - 1)
    }

    private fun roundedSeconds(millis: Long): Int =
        ((millis - 1L) / 1000L + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private fun clockTime(instant: Instant, zone: ZoneId): String = END_TIME.withZone(zone).format(instant)

    private data class NotificationColors(val course: Int, val breakTime: Int, val changed: Int, val ended: Int)

    private fun notificationColors(): NotificationColors =
        if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
            NotificationColors(0xFF7FA6FF.toInt(), 0xFF636B7A.toInt(), 0xFFE5A946.toInt(), 0xFF52C48A.toInt())
        } else {
            NotificationColors(0xFF2E5BFF.toInt(), 0xFF9AA2B1.toInt(), 0xFFC87D12.toInt(), 0xFF17945B.toInt())
        }

    private fun ownNotification(token: String): Notification? = manager?.activeNotifications
        ?.firstOrNull { it.tag == TAG && it.id == NOTIFICATION_ID }
        ?.notification?.takeIf { it.extras.getString(EXTRA_TOKEN) == token }

    private fun isAwaitingNotification(session: FollowedCourseSession, now: Instant): Boolean =
        now < session.expires && awaitingFollowedSubmission(
            owner = backgroundRefresh.submittedToken,
            token = session.token,
            elapsedSinceSubmissionMs = SystemClock.elapsedRealtime() - submittedAtElapsedMs,
            stopRequested = session.token in pendingStops,
        )

    private fun readSession(): FollowedCourseSession? {
        val token = preferences.getString("token", null) ?: return null
        val target = when (preferences.getString("kind", null)) {
            "test" -> null
            "course" -> FollowedOccurrence(
                profileUuid = preferences.getString("profileUuid", null) ?: return null,
                semesterId = preferences.getLong("semester", 0L),
                date = LocalDate.ofEpochDay(preferences.getLong("date", 0L)),
                key = preferences.getString("occurrence", null) ?: return null,
                start = Instant.ofEpochMilli(preferences.getLong("start", 0L)),
                location = preferences.getString("location", null),
            )
            else -> return null
        }
        return FollowedCourseSession(
            token, Instant.ofEpochMilli(preferences.getLong("posted", 0L)),
            Instant.ofEpochMilli(preferences.getLong("end", 0L)), target,
            preferences.getString("testMode", null)?.let { runCatching { FollowedTestMode.valueOf(it) }.getOrNull() ?: return null }
                ?: FollowedTestMode.AUTOMATIC,
            timeline = FollowedCourseTimeline(
                zone = preferences.getString("zone", null)?.let(ZoneId::of) ?: ZoneId.systemDefault(),
                gaps = preferences.getString("gaps", null)?.split(',')?.mapNotNull(::decodeBreak).orEmpty(),
                lunch = preferences.getString("lunch", null)?.let(::decodeBreak),
            ),
            change = if (preferences.contains("changedAt")) FollowedCourseChange(
                Instant.ofEpochMilli(preferences.getLong("changedAt", 0L)), preferences.getString("previousLocation", null),
            ) else null,
            revision = preferences.getString("revision", null),
            pausedForLunch = preferences.getBoolean("pausedForLunch", false),
            boundariesPending = preferences.getBoolean("boundariesPending", false),
        )
    }

    private fun store(session: FollowedCourseSession): Boolean {
        val edit = preferences.edit().clear()
            .putString("token", session.token)
            .putString("kind", if (session.isTest) "test" else "course")
            .putLong("posted", session.posted.toEpochMilli())
            .putLong("end", session.end.toEpochMilli())
        if (session.isTest) edit.putString("testMode", session.testMode.name)
        edit.putString("zone", session.timeline.zone.id)
            .putString("gaps", session.timeline.gaps.joinToString(",") { encodeBreak(it) })
            .putString("lunch", session.timeline.lunch?.let(::encodeBreak))
            .putString("revision", session.revision)
            .putBoolean("pausedForLunch", session.pausedForLunch)
            .putBoolean("boundariesPending", session.boundariesPending)
        session.change?.let {
            edit.putLong("changedAt", it.observedAt.toEpochMilli()).putString("previousLocation", it.previousLocation)
        }
        session.target?.let {
            edit.putString("profileUuid", it.profileUuid)
                .putLong("semester", it.semesterId)
                .putLong("date", it.date.toEpochDay())
                .putString("occurrence", it.key)
                .putLong("start", it.start.toEpochMilli())
                .putString("location", it.location)
        }
        return edit.commit()
    }

    /** 老记录没有间隔字段，恢复后以日历实际课次补齐。 */
    private fun encodeBreak(gap: FollowedCourseBreak): String = "${gap.start.toEpochMilli()}/${gap.end.toEpochMilli()}"

    private fun decodeBreak(encoded: String): FollowedCourseBreak? {
        val a = encoded.substringBefore('/').toLongOrNull() ?: return null
        val b = encoded.substringAfter('/').toLongOrNull() ?: return null
        return if (a < b) FollowedCourseBreak(Instant.ofEpochMilli(a), Instant.ofEpochMilli(b)) else null
    }

    private fun newToken(): String = UUID.randomUUID().toString()

    private companion object {
        const val CHANNEL_ID = "followed_course"
        const val TAG = "course_follow"
        const val BOUNDARY_ENQUEUE_WAIT_MS = 8_000L
        const val NOTIFICATION_ID = 1
        const val CHANGE_NOTIFICATION_ID = 2
        const val LOG_TAG = "FollowedCourse"
        const val EXTRA_TOKEN = "dawn.followed.token"
        const val EXTRA_PRESENTATION = "dawn.followed.presentation"
        const val EXTRA_PROGRESS_MINUTE = "dawn.followed.progressMinute"
        // API 36.0 已识别此 extra，同名 Builder 方法及公开常量晚于首个 36.0 SDK。
        const val EXTRA_ANDROID_PROMOTION_REQUEST = "android.requestPromotedOngoing"
        val END_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val CHANGE_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE M/d", java.util.Locale.SIMPLIFIED_CHINESE)
    }
}

/** 不可变 PendingIntent 绑定具体会话，Receiver 仅由应用内部调用。 */
class StopFollowingCourseReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun followedCourseNotification(): FollowedCourseNotification
    }

    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.data?.takeIf { it.scheme == "dawncourse-follow" }?.schemeSpecificPart ?: return
        val followed = EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
            .followedCourseNotification()
        val pending = goAsync()
        followed.stopFromNotificationAction(token, pending::finish)
    }
}
