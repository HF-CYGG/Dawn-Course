package com.dawncourse.feature.timetable.notification

/** 旧版无 URI 广播无法证明它对应的课次或铃声所有权。 */
object LegacyUnmuteUpgradePolicy {
    fun isUnownedBroadcast(action: String?, dataUri: String?): Boolean =
        action == SilenceReceiver.ACTION_UNMUTE && dataUri == null
}
