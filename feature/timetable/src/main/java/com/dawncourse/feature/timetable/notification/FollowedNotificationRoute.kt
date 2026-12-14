package com.dawncourse.feature.timetable.notification

/** 选路结果可由诊断读取，厂商展示仍取决于 SystemUI。 */
enum class FollowedNotificationRoute { HYPER_OS_2, HYPER_OS_3, ANDROID_LIVE_UPDATE, STANDARD }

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
    val focusAllowed: Boolean = false,
    val xiaomiIdentityMatches: Boolean = false,
    val os2: XiaomiFocusApproval = XiaomiFocusApproval(),
    val os3: XiaomiFocusApproval = XiaomiFocusApproval(),
    val canPostPromoted: Boolean = false,
    val channelPromotable: Boolean = true,
) {
    /** OS2 状态栏不要求岛硬件。OS3 仅在明确支持对应模板及岛时启用。 */
    fun select(): FollowedNotificationRoute = when {
        xiaomiDevice && xiaomiIdentityMatches && focusAllowed && protocol == 3 && islandSupported &&
            os3.configured -> FollowedNotificationRoute.HYPER_OS_3
        xiaomiDevice && xiaomiIdentityMatches && focusAllowed && protocol == 2 &&
            os2.configured -> FollowedNotificationRoute.HYPER_OS_2
        canPostPromoted && channelPromotable -> FollowedNotificationRoute.ANDROID_LIVE_UPDATE
        else -> FollowedNotificationRoute.STANDARD
    }
}

/** JSON 数据使用普通集合构造，平台层只负责序列化和添加本地 Icon / Action。 */
internal object XiaomiFocusTemplate {
    const val PARAM = "miui.focus.param"
    const val PICS = "miui.focus.pics"
    const val ACTIONS = "miui.focus.actions"
    const val ICON = "miui.focus.pic_course"
    const val STOP = "miui.focus.action_stop"

    fun build(
        capabilities: FollowedNotificationCapabilities,
        title: String,
        stage: String,
        endTime: String,
        stopLabel: String,
        secondsLeft: Int,
        newSession: Boolean,
    ): Map<String, Any>? {
        val route = capabilities.select()
        val approval = when (route) {
            FollowedNotificationRoute.HYPER_OS_2 -> capabilities.os2
            FollowedNotificationRoute.HYPER_OS_3 -> capabilities.os3
            else -> return null
        }
        if (secondsLeft <= 0) return null
        val details = "$stage · $endTime 下课"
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
        if (route == FollowedNotificationRoute.HYPER_OS_3) {
            val icon = mapOf("type" to 1, "pic" to ICON)
            params["param_island"] = mapOf(
                "islandProperty" to 1,
                "islandOrder" to false,
                "islandTimeout" to secondsLeft,
                "bigIslandArea" to mapOf(
                    "imageTextInfoLeft" to mapOf(
                        "type" to 1,
                        "picInfo" to icon,
                        "textInfo" to mapOf("title" to stage, "content" to endTime),
                    ),
                    "picInfo" to icon,
                ),
                "smallIslandArea" to mapOf("picInfo" to icon),
            )
        }
        return mapOf("param_v2" to params)
    }
}
