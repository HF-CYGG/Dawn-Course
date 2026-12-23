package com.dawncourse.feature.timetable.notification

import java.time.Duration
import java.time.Instant
import java.util.Locale

/** 诊断测试请求的协议。真实关注与旧测试入口按设备能力自动决定。 */
enum class FollowedTestMode {
    /** 沿用正式关注的能力决策。 */
    AUTOMATIC,
    /** 仅请求 Android 平台提升。 */
    ANDROID,
    /** 仅附加符合本机及本构建授权条件的小米模板。 */
    XIAOMI,
    /** 初次投递须同时具备两套协议。 */
    BOTH,
}

internal enum class XiaomiFocusProtocol {
    /** HyperOS 2 焦点通知。 */
    OS2,
    /** HyperOS 3 超级岛。 */
    OS3,
}

/** 独立表达提交给系统的协议，SystemUI 仍决定展示形态。 */
internal data class FollowedNotificationForm(val android: Boolean, val xiaomi: XiaomiFocusProtocol?) {
    /** 任一路径的结构或大小校验失败时，只撤下该路径。 */
    fun validated(nativeStructureOk: Boolean, xiaomiPayloadOk: Boolean): FollowedNotificationForm =
        FollowedNotificationForm(android && nativeStructureOk, xiaomi.takeIf { xiaomiPayloadOk })

    fun satisfies(mode: FollowedTestMode): Boolean = when (mode) {
        FollowedTestMode.AUTOMATIC -> true
        FollowedTestMode.ANDROID -> android && xiaomi == null
        FollowedTestMode.XIAOMI -> !android && xiaomi != null
        FollowedTestMode.BOTH -> android && xiaomi != null
    }
}

/** 在同一候选上先写入请求并执行平台检查，失败才撤销请求。 */
internal inline fun validatePromotionCandidate(
    planned: Boolean,
    setRequest: (Boolean) -> Unit,
    checkPlatform: () -> Boolean,
): Boolean {
    if (!planned) return false
    setRequest(true)
    if (checkPlatform()) return true
    setRequest(false)
    return false
}

/** 应用身份取自本 APK 和显式授权配置，两者必须完全匹配。 */
internal data class XiaomiFocusIdentity(
    val packageName: String,
    val appId: String,
    val configuredDebug: Boolean?,
    val actualDebug: Boolean,
    val expectedSignature: String,
) {
    fun matches(currentSignature: () -> String?): Boolean =
        packageName == "com.dawncourse.app" && appId.matches(APP_ID) && configuredDebug == actualDebug &&
            expectedSignature.matches(SHA256) && expectedSignature.equals(currentSignature(), ignoreCase = true)

    private companion object {
        val APP_ID = Regex("[1-9][0-9]{0,19}")
        val SHA256 = Regex("[0-9a-fA-F]{64}")
    }
}

internal data class XiaomiFocusApproval(val enabled: Boolean = false, val business: String = "") {
    val configured: Boolean get() = enabled && business.isNotBlank() && !business.equals("taxi", ignoreCase = true)
}

internal data class FollowedNotificationCapabilities(
    val xiaomiDevice: Boolean = false,
    val protocol: Int = 0,
    val islandSupported: Boolean = false,
    val focusAllowed: Boolean? = null,
    val xiaomiIdentityMatches: Boolean = false,
    val os2: XiaomiFocusApproval = XiaomiFocusApproval(),
    val os3: XiaomiFocusApproval = XiaomiFocusApproval(),
    val canPostPromoted: Boolean = false,
    val channelPromotable: Boolean = true,
) {
    val supportsFocus: Boolean get() = xiaomiDevice && protocol > 0
    val supportsTemplate: Boolean get() = supportsFocus && (protocol == 2 || protocol == 3 && islandSupported)
    val buildAuthorized: Boolean get() = xiaomiIdentityMatches && when (protocol) {
        2 -> os2.configured
        3 -> os3.configured
        else -> false
    }

    /** OS2 状态栏不要求岛硬件。OS3 需要明确支持对应模板及岛。 */
    fun form(mode: FollowedTestMode): FollowedNotificationForm = FollowedNotificationForm(
        android = mode != FollowedTestMode.XIAOMI && canPostPromoted && channelPromotable,
        xiaomi = if (mode != FollowedTestMode.ANDROID && supportsTemplate && buildAuthorized && focusAllowed == true) {
            if (protocol == 3) XiaomiFocusProtocol.OS3 else XiaomiFocusProtocol.OS2
        } else null,
    )
}

/** 摘要按 Unicode 码点裁剪，避免截断补充平面的字符。 */
internal fun String.limitCodePoints(max: Int): String =
    take(offsetByCodePoints(0, codePointCount(0, length).coerceAtMost(max)))

/** 倒计时独占 Android 摘要，结束阶段显式保留图标。 */
internal val FollowedCourseStage.usesCountdown: Boolean get() = this == FollowedCourseStage.ENDING

internal fun FollowedCourseStage.shortCriticalText(start: String, anchor: String, change: String): String? =
    when (this) {
        FollowedCourseStage.UPCOMING -> start.limitCodePoints(7)
        FollowedCourseStage.CHANGED_SOON -> change.limitCodePoints(4)
        FollowedCourseStage.ENDED -> ""
        FollowedCourseStage.ENDING, FollowedCourseStage.CHANGED_LATER -> null
        else -> anchor.limitCodePoints(7)
    }

/** 教室数字后缀前的楼栋代码优先，例如 J2-304 显示 J2。 */
internal fun classroomShortCode(location: String): String =
    location.trim().substringBefore('-').substringBefore('–').limitCodePoints(3)

internal fun minutesUntil(now: Instant, deadline: Instant): Long =
    (Duration.between(now, deadline).toMillis().coerceAtLeast(1L) - 1L) / 60_000L + 1L

internal data class XiaomiIslandSummary(
    val course: String,
    val auxiliary: String,
    val primary: String,
    val countdown: XiaomiIslandCountdown? = null,
)

internal data class XiaomiIslandCountdown(val start: Instant, val end: Instant, val now: Instant) {
    fun fields(label: String): Map<String, Any> {
        val remaining = Duration.between(now, end).seconds.coerceAtLeast(0L)
        return mapOf(
            "digit" to String.format(Locale.ROOT, "%02d:%02d", remaining / 60L, remaining % 60L),
            "content" to label,
            "timerInfo" to mapOf(
                "timerType" to -1,
                "timerWhen" to end.toEpochMilli(),
                "timerTotal" to Duration.between(start, end).toMillis(),
                "timerSystemCurrent" to now.toEpochMilli(),
            ),
        )
    }
}

/** JSON 数据使用普通集合构造，平台层只负责序列化和添加本地 Icon / Action。 */
internal object XiaomiFocusTemplate {
    const val PARAM = "miui.focus.param"
    const val PICS = "miui.focus.pics"
    const val ACTIONS = "miui.focus.actions"
    const val ICON = "miui.focus.pic_course"
    const val STOP = "miui.focus.action_stop"
    private const val MAX_PARAM_BYTES = 3072

    /** 限制实际序列化后的字节数，包含转义与 UTF-8 多字节字符。 */
    fun fits(serialized: String): Boolean = serialized.toByteArray(Charsets.UTF_8).size <= MAX_PARAM_BYTES

    fun build(
        capabilities: FollowedNotificationCapabilities,
        mode: FollowedTestMode,
        title: String,
        stage: String,
        details: String,
        stopLabel: String,
        secondsLeft: Int,
        newSession: Boolean,
        summary: XiaomiIslandSummary,
        islandSecondsLeft: Int = secondsLeft,
    ): Map<String, Any>? {
        val protocol = capabilities.form(mode).xiaomi ?: return null
        val approval = when (protocol) {
            XiaomiFocusProtocol.OS2 -> capabilities.os2
            XiaomiFocusProtocol.OS3 -> capabilities.os3
        }
        if (secondsLeft <= 0) return null
        val params = mutableMapOf<String, Any>(
            "protocol" to 1,
            "business" to approval.business,
            "ticker" to stage,
            "aodTitle" to stage,
            "islandFirstFloat" to false,
            "enableFloat" to false,
            "updatable" to true,
            "reopen" to if (newSession) "reopen" else "close",
            "filterWhenNoPermission" to false,
            "timeout" to ((secondsLeft - 1) / 60 + 1),
            "baseInfo" to mapOf("type" to 2, "title" to title, "content" to details),
            "hintInfo" to mapOf("type" to 1, "title" to stopLabel, "actionInfo" to mapOf("action" to STOP)),
        )
        if (protocol == XiaomiFocusProtocol.OS3) {
            val icon = mapOf("type" to 1, "pic" to ICON)
            params["param_island"] = mapOf(
                "islandProperty" to 1,
                "islandOrder" to false,
                "islandTimeout" to islandSecondsLeft,
                "bigIslandArea" to buildMap<String, Any> {
                    put("imageTextInfoLeft", mapOf(
                        "type" to 1,
                        "picInfo" to icon,
                        "textInfo" to mapOf("title" to summary.course.trim().substringBefore(" · ").limitCodePoints(4)),
                    ))
                    val countdown = summary.countdown
                    if (countdown == null) {
                        put("textInfo", buildMap {
                            if (summary.auxiliary.isNotBlank()) put("frontTitle", summary.auxiliary)
                            put("title", summary.primary)
                        })
                    } else {
                        put("sameWidthDigitInfo", countdown.fields(summary.auxiliary))
                    }
                },
                "smallIslandArea" to mapOf("picInfo" to icon),
            )
        }
        return mapOf("param_v2" to params)
    }
}
