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
import com.dawncourse.feature.timetable.R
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
    suspend fun startTest(mode: FollowedTestMode = FollowedTestMode.AUTOMATIC): FollowedTestResult = withContext(Dispatchers.IO) {
        synchronized(this@FollowedCourseNotification) {
            val now = Instant.now()
            val existing = readSession()?.takeIf { current ->
                current.stage(now) != null && (isAwaitingNotification(current, now) || ownNotification(current.token) != null)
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
    @SuppressLint("MissingPermission") // 已检查通知权限；系统撤销时以平台返回为准。
    private fun startSession(session: FollowedCourseSession, occurrence: CourseOccurrence?): FollowedTestResult {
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
                        notifications.notify(TAG, NOTIFICATION_ID, built.notification)
                        true
                    }
                },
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
    @SuppressLint("MissingPermission") // 已检查通知权限；系统撤销时以平台返回为准。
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
        val capabilities = probe.read(notifications, notifications.getNotificationChannel(CHANNEL_ID)?.importance)
        val built = buildNotification(session, occurrence, capabilities, newSession = false)
        if (built == null || session.stage(Instant.now()) == null) {
            stop(session.token)
            return
        }
        if (!hasSamePresentation(previous, built.notification)) {
            notifications.notify(TAG, NOTIFICATION_ID, built.notification)
        }
    }

    private fun hasSamePresentation(previous: Notification, next: Notification): Boolean {
        val before = previous.extras
        val after = next.extras
        return before.getCharSequence(Notification.EXTRA_TITLE)?.toString() == after.getCharSequence(Notification.EXTRA_TITLE)?.toString() &&
            before.getCharSequence(Notification.EXTRA_TEXT)?.toString() == after.getCharSequence(Notification.EXTRA_TEXT)?.toString() &&
            before.getString(Notification.EXTRA_TEMPLATE) == after.getString(Notification.EXTRA_TEMPLATE) &&
            before.containsKey(XiaomiFocusTemplate.PARAM) == after.containsKey(XiaomiFocusTemplate.PARAM) &&
            before.containsKey(XiaomiFocusTemplate.PICS) == after.containsKey(XiaomiFocusTemplate.PICS) &&
            before.getBoolean(Notification.EXTRA_COLORIZED) == after.getBoolean(Notification.EXTRA_COLORIZED) &&
            before.getBoolean(EXTRA_ANDROID_PROMOTION_REQUEST) == after.getBoolean(EXTRA_ANDROID_PROMOTION_REQUEST)
    }

    private data class BuiltNotification(val notification: Notification, val form: FollowedNotificationForm)

    private fun buildNotification(
        session: FollowedCourseSession,
        occurrence: CourseOccurrence?,
        capabilities: FollowedNotificationCapabilities,
        newSession: Boolean,
    ): BuiltNotification? {
        val now = Instant.now()
        val stage = session.stage(now) ?: return null
        val stageText = context.getString(stage.label)
        val title = occurrence?.course?.name?.trim()?.takeIf { it.isNotEmpty() }?.bounded()
            ?: context.getString(if (session.isTest) R.string.followed_course_test_title else R.string.followed_course_title)
        val location = occurrence?.location?.trim()?.takeIf { it.isNotEmpty() }?.bounded()
        val detail = listOfNotNull(stageText, location).joinToString(" · ")
        val remaining = session.end.toEpochMilli() - now.toEpochMilli()
        val stopLabel = context.getString(if (session.isTest) R.string.diagnostics_end_test else R.string.followed_course_stop)
        val stop = Intent(context, StopFollowingCourseReceiver::class.java)
            .setData(Uri.fromParts("dawncourse-follow", session.token, null))
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val stopIntent = PendingIntent.getBroadcast(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(context, android.R.drawable.ic_dialog_info)
        val action = Notification.Action.Builder(icon, stopLabel, stopIntent).build()
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(detail)
            // 系统计时持续更新卡片，无需用定时任务反复提交通知。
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
        val planned = capabilities.form(session.testMode)
        val endTime = END_TIME.withZone(ZoneId.systemDefault()).format(session.end)
        val extras = Bundle().apply { putString(EXTRA_TOKEN, session.token) }
        val xiaomiPayload = XiaomiFocusTemplate.build(
            capabilities = capabilities,
            mode = session.testMode,
            title = title,
            stage = stageText,
            endTime = endTime,
            details = context.getString(R.string.followed_course_oem_detail, stageText, endTime),
            stopLabel = stopLabel,
            secondsLeft = ((remaining.coerceAtLeast(1L) - 1L) / 1000L + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            newSession = newSession,
        )?.let { JSONObject(it).toString().takeIf(XiaomiFocusTemplate::fits) }
        if (xiaomiPayload != null) {
            extras.putString(XiaomiFocusTemplate.PARAM, xiaomiPayload)
            extras.putBundle(XiaomiFocusTemplate.ACTIONS, Bundle().apply { putParcelable(XiaomiFocusTemplate.STOP, action) })
            if (planned.xiaomi == XiaomiFocusProtocol.OS3) {
                val appIcon = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
                extras.putBundle(XiaomiFocusTemplate.PICS, Bundle().apply {
                    putParcelable(XiaomiFocusTemplate.ICON, Icon.createWithResource(context, appIcon))
                })
            }
        }
        if (Build.VERSION.SDK_INT >= 36 && planned.android) {
            extras.putBoolean(EXTRA_ANDROID_PROMOTION_REQUEST, true)
            val started = (session.target?.start ?: session.posted).epochSecond
            val duration = (session.end.epochSecond - started).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            val elapsed = (now.epochSecond - started).coerceIn(0L, duration.toLong()).toInt()
            builder.setShortCriticalText(endTime)
                .setStyle(Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(duration)))
                    .setProgress(elapsed))
        }
        builder.setExtras(extras)
        var notification = builder.build()
        val nativeValid = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && planned.android &&
            validatesAndroidPromotion(
                isBaseAndroid16 = Build.VERSION.SDK_INT_FULL == Build.VERSION_CODES_FULL.BAKLAVA,
                uncoloredPromotable = notification.hasPromotableCharacteristics(),
            ) {
                // 若 ROM 已使用新版无色规则，前一次检查已通过；仅让 36.0 的旧结构参与复检。
                notification = builder.setColorized(true).build()
                notification.hasPromotableCharacteristics()
            }
        if (planned.android && !nativeValid) {
            notification.extras.remove(EXTRA_ANDROID_PROMOTION_REQUEST)
            notification.extras.remove(Notification.EXTRA_COLORIZED)
        }
        return BuiltNotification(notification, planned.validated(nativeValid, xiaomiPayload != null))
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
            preferences.getString("testMode", null)?.let { runCatching { FollowedTestMode.valueOf(it) }.getOrNull() ?: return null }
                ?: FollowedTestMode.AUTOMATIC,
        )
    }

    private fun store(session: FollowedCourseSession): Boolean {
        val edit = preferences.edit().clear()
            .putString("token", session.token)
            .putString("kind", if (session.isTest) "test" else "course")
            .putLong("posted", session.posted.toEpochMilli())
            .putLong("end", session.end.toEpochMilli())
        if (session.isTest) edit.putString("testMode", session.testMode.name)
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
        // API 36.0 已识别此 extra，同名 Builder 方法及公开常量晚于首个 36.0 SDK。
        const val EXTRA_ANDROID_PROMOTION_REQUEST = "android.requestPromotedOngoing"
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
