package com.dawncourse.feature.timetable.notification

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

/** 无色结构优先，仅基础 API 36 在结构检查失败后可尝试着色，并以系统复检为准。 */
internal inline fun validatesAndroidPromotion(
    isBaseAndroid16: Boolean,
    uncoloredPromotable: Boolean,
    validateColorized: () -> Boolean,
): Boolean = uncoloredPromotable || (isBaseAndroid16 && validateColorized())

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
        endTime: String,
        details: String,
        stopLabel: String,
        secondsLeft: Int,
        newSession: Boolean,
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
                "islandTimeout" to secondsLeft,
                "bigIslandArea" to mapOf(
                    "imageTextInfoLeft" to mapOf(
                        "type" to 1,
                        "picInfo" to icon,
                        "textInfo" to mapOf("title" to endTime),
                    ),
                    "picInfo" to icon,
                ),
                "smallIslandArea" to mapOf("picInfo" to icon),
            )
        }
        return mapOf("param_v2" to params)
    }
}
