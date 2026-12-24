package com.dawncourse.feature.timetable.notification

import android.app.NotificationManager
import android.os.Build

/** 仅公开应用隐式勿扰规则的两个过滤状态。 */
internal enum class AppDndFilter { PRIORITY, ALL }

/** Android API 的可替换边界，JVM 测试不依赖 framework stub 行为。 */
internal interface AppDndPlatform {
    val sdkInt: Int
    val targetSdkInt: Int
    val hasPolicyAccess: Boolean
    fun setInterruptionFilter(filter: AppDndFilter)
}

/** 在 Android 与 target SDK 均为 35+ 时管理本应用的隐式 AutomaticZenRule。 */
internal class AppOwnedDndController(
    private val platform: AppDndPlatform,
) {
    val isSupported: Boolean
        get() = platform.sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            platform.targetSdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    fun activate(): Boolean = applyIfAllowed(AppDndFilter.PRIORITY)

    fun deactivate(): Boolean = applyIfAllowed(AppDndFilter.ALL)

    private fun applyIfAllowed(filter: AppDndFilter): Boolean {
        if (!isSupported || !platform.hasPolicyAccess) return false
        platform.setInterruptionFilter(filter)
        return true
    }
}

internal class AndroidAppDndPlatform(
    private val notificationManager: NotificationManager,
    override val targetSdkInt: Int,
) : AppDndPlatform {
    override val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    override val hasPolicyAccess: Boolean
        get() = notificationManager.isNotificationPolicyAccessGranted

    override fun setInterruptionFilter(filter: AppDndFilter) {
        val frameworkFilter = when (filter) {
            AppDndFilter.PRIORITY -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            AppDndFilter.ALL -> NotificationManager.INTERRUPTION_FILTER_ALL
        }
        notificationManager.setInterruptionFilter(frameworkFilter)
    }
}
