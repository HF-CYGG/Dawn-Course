package com.dawncourse.feature.timetable.notification

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.dawncourse.core.domain.model.CourseOccurrence
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 提交成功仅代表系统接受此请求，实际展示由设备决定。 */
enum class FollowedTestResult { SUBMITTED, REAL_SESSION_ACTIVE, PERMISSION_DENIED, CHANNEL_DISABLED, FAILED }

/** 诊断只显示能力和发布状态，不读取课程名称或用户身份。 */
data class FollowedNotificationDiagnostics(
    val sdk: Int,
    val xiaomiProtocol: Int,
    val islandSupported: Boolean,
    val focusAllowed: Boolean,
    val os2AuthorizedBuild: Boolean,
    val os3AuthorizedBuild: Boolean,
    val canPostPromoted: Boolean,
    val availableRoute: FollowedNotificationRoute,
    val submittedRoute: FollowedNotificationRoute?,
    val promoted: Boolean?,
    val testEndsAt: Instant?,
    internal val testToken: String?,
)

/** 真实关注与短时测试独占同一通知槽，发布、刷新与取消按会话令牌串行化。 */
@Singleton
class FollowedCourseNotification @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val preferences = context.getSharedPreferences("followed_course_notification", Context.MODE_PRIVATE)
    private val probe = FollowedNotificationCapabilityProbe(context)
    // 仅当前进程实际提交过的会话可等待系统记录。崩溃后只有持久令牌的半成品可立即对账。
    private var lastSubmittedToken: String? = null

    /** 调用方在活动课表门内重新读取真实课次，再发起这次关注。 */
    suspend fun post(profileUuid: String, occurrence: CourseOccurrence): Boolean = withContext(Dispatchers.IO) {
        val now = Instant.now()
        val start = occurrence.startAt ?: return@withContext false
        val end = occurrence.endAt ?: return@withContext false
        if (!TriggerOccurrencePolicy.isInCourseWindow(occurrence, now)) return@withContext false
        val scope = FollowedOccurrence(profileUuid, occurrence.course.semesterId, occurrence.actualDate, occurrence.id.stableKey, start)
        synchronized(this@FollowedCourseNotification) {
            startSession(FollowedCourseSession(newToken(), now, end, scope), occurrence) == FollowedTestResult.SUBMITTED
        }
    }

    /** 测试无需课程库，重复点击沿用当前测试。真正的关注操作可接替它。 */
    suspend fun startTest(): FollowedTestResult = withContext(Dispatchers.IO) {
        synchronized(this@FollowedCourseNotification) {
            val now = Instant.now()
            val existing = readSession()?.takeIf { current ->
                current.stage(now) != null && (isAwaitingNotification(current, now) || ownNotification(current.token) != null)
            }
            when {
                existing?.allowsTest(now) == false -> FollowedTestResult.REAL_SESSION_ACTIVE
                existing?.isTest == true -> FollowedTestResult.SUBMITTED
                else -> startSession(FollowedCourseSession(newToken(), now, now.plusSeconds(90), null), null)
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

    /** 系统重排与独立阶段 Worker 传入在活动课表门内核实的课次。 */
    @Synchronized
    internal fun reconcile(
        profileUuid: String?,
        occurrences: List<CourseOccurrence>,
        observedAt: Instant,
        expectedToken: String? = null,
    ) {
        val session = readSession()
        if (session == null) {
            // 旧版记录没有 Profile UUID 与实际窗口，不能用于恢复实况。
            if (expectedToken == null) preferences.getString("token", null)?.let(::stop)
            return
        }
        if (session.isTest || session.posted > observedAt ||
            (expectedToken != null && !session.belongsTo(expectedToken))
        ) return
        val current = session.match(profileUuid, occurrences)
        if (current == null) stop(session.token) else refresh(session, current)
    }

    /** 数据恢复时撤下真实关注，合成测试继续由自己的边界结束。 */
    @Synchronized
    internal fun invalidateReal() {
        if (readSession()?.isTest == true) return
        preferences.getString("token", null)?.let(::stop)
    }

    /** 到期或取消后，旧阶段任务和旧通知动作无法覆写当前槽位。 */
    @Synchronized
    internal fun sessionForBoundary(token: String, now: Instant): FollowedCourseSession? {
        val session = readSession()?.takeIf { it.belongsTo(token) } ?: return null
        if (session.stage(now) == null) {
            stop(token)
            return null
        }
        return session
    }

    @Synchronized
    internal fun refreshTest(token: String) {
        val session = readSession()?.takeIf { it.belongsTo(token, testOnly = true) } ?: return
        refresh(session, null)
    }

    @Synchronized
    fun stop(token: String) {
        if (preferences.getString("token", null) != token) return
        manager?.cancel(TAG, NOTIFICATION_ID)
        preferences.edit().clear().apply()
        lastSubmittedToken = null
        FollowedCourseBoundaryWorker.cancel(context, token)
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
                sdk = Build.VERSION.SDK_INT,
                xiaomiProtocol = capabilities.protocol,
                islandSupported = capabilities.islandSupported,
                focusAllowed = capabilities.focusAllowed,
                os2AuthorizedBuild = capabilities.xiaomiIdentityMatches && capabilities.os2.configured,
                os3AuthorizedBuild = capabilities.xiaomiIdentityMatches && capabilities.os3.configured,
                canPostPromoted = capabilities.canPostPromoted,
                availableRoute = capabilities.select(),
                submittedRoute = active?.extras?.getString(EXTRA_ROUTE)?.let { route ->
                    FollowedNotificationRoute.entries.firstOrNull { it.name == route }
                },
                promoted = if (Build.VERSION.SDK_INT >= 36 && active != null) {
                    active.flags and Notification.FLAG_PROMOTED_ONGOING != 0
                } else null,
                testEndsAt = testSession?.end,
                testToken = testSession?.token,
            )
        }
    }

    /** 复用原通知槽。先交给系统撤销旧卡片，再保存和发布新会话。 */
    private fun startSession(session: FollowedCourseSession, occurrence: CourseOccurrence?): FollowedTestResult {
        if (!NotificationHelper.canPostNotifications(context)) return FollowedTestResult.PERMISSION_DENIED
        val notifications = manager ?: return FollowedTestResult.FAILED
        return runCatching {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "关注课程", NotificationManager.IMPORTANCE_LOW),
            )
            if (notifications.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
                return FollowedTestResult.CHANNEL_DISABLED
            }
            val published = replaceFollowedCourseNotification(
                withdrawCurrent = { preferences.getString("token", null)?.let(::stop) },
                persistReplacement = { store(session) },
                publishReplacement = { publish(notifications, session, occurrence) },
                discardReplacement = { stop(session.token) },
            )
            if (!published) return FollowedTestResult.FAILED
            lastSubmittedToken = session.token
            FollowedCourseBoundaryWorker.schedule(context, session)
            FollowedTestResult.SUBMITTED
        }.getOrElse {
            Log.w(LOG_TAG, "关注课程通知提交失败: ${it.javaClass.simpleName}")
            FollowedTestResult.FAILED
        }
    }

    /** 只更新当前仍可见的同一会话。重启或滑除后不会从已有记录重新上岛。 */
    private fun refresh(session: FollowedCourseSession, occurrence: CourseOccurrence?) {
        val notifications = manager ?: return
        val previous = ownNotification(session.token)
        // 首次提交与 SystemUI 记录之间存在异步窗口。
        val now = Instant.now()
        if (previous == null && isAwaitingNotification(session, now)) return
        if (session.stage(now) == null || previous == null || !NotificationHelper.canPostNotifications(context) ||
            notifications.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            stop(session.token)
            return
        }
        if (!publish(notifications, session, occurrence, previous)) stop(session.token)
    }

    @SuppressLint("MissingPermission") // 入口检查通知权限，系统撤销期间的失败由提交或 Worker 处理。
    private fun publish(
        notifications: NotificationManager,
        session: FollowedCourseSession,
        occurrence: CourseOccurrence?,
        previous: Notification? = null,
    ): Boolean {
        val capabilities = probe.read(notifications, notifications.getNotificationChannel(CHANNEL_ID)?.importance)
        val now = Instant.now()
        val stage = session.stage(now) ?: return false
        val title = occurrence?.course?.name?.trim()?.takeIf { it.isNotEmpty() }?.bounded()
            ?: if (session.isTest) "实况测试" else "关注课程"
        val location = occurrence?.location?.trim()?.takeIf { it.isNotEmpty() }?.bounded()
        val detail = listOfNotNull(stage.text, location).joinToString(" · ")
        val remaining = session.end.toEpochMilli() - now.toEpochMilli()
        val stopLabel = if (session.isTest) "结束测试" else "取消关注"
        val stop = Intent(context, StopFollowingCourseReceiver::class.java)
            .setData(Uri.fromParts("dawncourse-follow", session.token, null))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val stopIntent = PendingIntent.getBroadcast(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
        val action = Notification.Action.Builder(null, stopLabel, stopIntent).build()
        val icon = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(detail)
            // 系统在可用界面渲染剩余时间，芯片优先显示倒计时。
            .setWhen(session.end.toEpochMilli())
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(remaining.coerceAtLeast(1L))
            .setDeleteIntent(stopIntent)
            .addAction(action)
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        var route = capabilities.select()
        val extras = Bundle().apply { putString(EXTRA_TOKEN, session.token) }
        val xiaomiPayload = XiaomiFocusTemplate.build(
            capabilities = capabilities,
            title = title,
            stage = stage.text,
            endTime = END_TIME.withZone(ZoneId.systemDefault()).format(session.end),
            stopLabel = stopLabel,
            secondsLeft = ((remaining.coerceAtLeast(1L) - 1L) / 1000L + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            newSession = previous == null,
        )
        if (xiaomiPayload != null) {
            extras.putString(XiaomiFocusTemplate.PARAM, JSONObject(xiaomiPayload).toString())
            extras.putBundle(XiaomiFocusTemplate.ACTIONS, Bundle().apply { putParcelable(XiaomiFocusTemplate.STOP, action) })
            if (route == FollowedNotificationRoute.HYPER_OS_3) {
                extras.putBundle(XiaomiFocusTemplate.PICS, Bundle().apply {
                    putParcelable(XiaomiFocusTemplate.ICON, Icon.createWithResource(context, icon))
                })
            }
        }
        if (Build.VERSION.SDK_INT >= 36 && route == FollowedNotificationRoute.ANDROID_LIVE_UPDATE) {
            extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }
        builder.setExtras(extras)
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= 36 && route == FollowedNotificationRoute.ANDROID_LIVE_UPDATE &&
            !notification.hasPromotableCharacteristics()
        ) {
            notification.extras.remove(Notification.EXTRA_REQUEST_PROMOTED_ONGOING)
            route = FollowedNotificationRoute.STANDARD
        }
        notification.extras.putString(EXTRA_ROUTE, route.name)
        if (previous != null && previous.extras.getString(EXTRA_ROUTE) == route.name &&
            previous.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title &&
            previous.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == detail
        ) return true
        if (session.stage(Instant.now()) == null) return false
        notifications.notify(TAG, NOTIFICATION_ID, notification)
        return true
    }

    private fun ownNotification(token: String): Notification? = manager?.activeNotifications
        ?.firstOrNull { it.tag == TAG && it.id == NOTIFICATION_ID }
        ?.notification?.takeIf { it.extras.getString(EXTRA_TOKEN) == token }

    private fun isAwaitingNotification(session: FollowedCourseSession, now: Instant): Boolean =
        lastSubmittedToken == session.token && now >= session.posted && now < session.end && now < session.posted.plusSeconds(2)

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
            )
            else -> return null
        }
        return FollowedCourseSession(
            token, Instant.ofEpochMilli(preferences.getLong("posted", 0L)),
            Instant.ofEpochMilli(preferences.getLong("end", 0L)), target,
        )
    }

    private fun store(session: FollowedCourseSession): Boolean {
        val edit = preferences.edit().clear()
            .putString("token", session.token)
            .putString("kind", if (session.isTest) "test" else "course")
            .putLong("posted", session.posted.toEpochMilli())
            .putLong("end", session.end.toEpochMilli())
        session.target?.let {
            edit.putString("profileUuid", it.profileUuid)
                .putLong("semester", it.semesterId)
                .putLong("date", it.date.toEpochDay())
                .putString("occurrence", it.key)
                .putLong("start", it.start.toEpochMilli())
        }
        return edit.commit()
    }

    private fun String.bounded(): String = take(offsetByCodePoints(0, codePointCount(0, length).coerceAtMost(120)))

    private fun newToken(): String = UUID.randomUUID().toString()

    private companion object {
        const val CHANNEL_ID = "followed_course"
        const val TAG = "course_follow"
        const val NOTIFICATION_ID = 1
        const val LOG_TAG = "FollowedCourse"
        const val EXTRA_TOKEN = "dawn.followed.token"
        const val EXTRA_ROUTE = "dawn.followed.route"
        val END_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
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
        EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
            .followedCourseNotification().stop(token)
    }
}
