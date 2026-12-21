package com.dawncourse.feature.settings

import android.content.Context

/** 本地独立偏好文件名，不纳入 WebDAV 或本地云备份同步范围。 */
private const val ABOUT_UPDATE_ARRIVAL_PREFS = "dawn_about_update_arrival_v1"
private const val KEY_LAST_SEEN_VERSION_CODE = "last_seen_version_code"
private const val KEY_LAST_SEEN_VERSION_NAME = "last_seen_version_name"

/** 无本地记录时判定为覆盖升级的最小时间差（毫秒），用于过滤安装流程内的微秒级抖动。 */
internal const val ABOUT_UPGRADE_INSTALL_TIME_TOLERANCE_MS = 60_000L

/**
 * 关于页版本升级庆祝判定结果。
 *
 * @property shouldCelebrateUpgrade 是否应在本次首次进入关于页时播放新版本庆祝动效。
 * @property previousVersionName 上一次在本机记录的版本名；无可靠旧记录或与当前版本名相同时为 `null`。
 */
internal data class AboutArrivalDecision(
    val shouldCelebrateUpgrade: Boolean,
    val previousVersionName: String?,
)

/**
 * 根据当前包信息与本机历史记录计算是否触发升级庆祝动效。
 *
 * 本函数为纯函数，不读写持久化状态；需自动落盘并保证单版本仅触发一次时，
 * 请改用 [consumeAboutUpgradeArrival]。
 *
 * @param currentVersionCode 当前应用长版本号；非正数视为非法并抑制庆祝。
 * @param currentVersionName 当前应用展示版本名。
 * @param storedVersionCode 本机已记录的长版本号；`null` 表示尚未写入过记录。
 * @param storedVersionName 本机已记录的展示版本名。
 * @param firstInstallTimeMillis 首次安装时间戳（毫秒）。
 * @param lastUpdateTimeMillis 最近一次更新时间戳（毫秒）。
 */
internal fun evaluateAboutArrival(
    currentVersionCode: Long,
    currentVersionName: String,
    storedVersionCode: Long?,
    storedVersionName: String?,
    firstInstallTimeMillis: Long,
    lastUpdateTimeMillis: Long,
): AboutArrivalDecision {
    if (currentVersionCode <= 0L) {
        return AboutArrivalDecision(shouldCelebrateUpgrade = false, previousVersionName = null)
    }
    if (storedVersionCode != null && storedVersionCode > 0L) {
        if (currentVersionCode > storedVersionCode) {
            val previousName = storedVersionName?.takeIf {
                it.isNotBlank() && it != currentVersionName
            }
            return AboutArrivalDecision(
                shouldCelebrateUpgrade = true,
                previousVersionName = previousName,
            )
        }
        return AboutArrivalDecision(shouldCelebrateUpgrade = false, previousVersionName = null)
    }
    // 已有键但值为非正数时按异常记录处理，避免误播庆祝动效。
    if (storedVersionCode != null) {
        return AboutArrivalDecision(shouldCelebrateUpgrade = false, previousVersionName = null)
    }
    val upgradedBeforeTracker = firstInstallTimeMillis > 0L &&
        lastUpdateTimeMillis > firstInstallTimeMillis + ABOUT_UPGRADE_INSTALL_TIME_TOLERANCE_MS
    return AboutArrivalDecision(
        shouldCelebrateUpgrade = upgradedBeforeTracker,
        previousVersionName = null,
    )
}

/**
 * 读取并消费当前版本的升级到达状态，确保每个新版本仅首次进入关于页时庆祝。
 *
 * **存储边界**：状态保存在设备本地 `SharedPreferences`（`"dawn_about_update_arrival_v1"`），
 * 绝不写入会随 WebDAV 云备份同步的 `AppSettings`。
 * **线程上下文**：可安全在主线程调用，落盘使用异步 `apply()`，且内存态立即对后续读取可见。
 *
 * @param context Android 上下文，内部仅取 `applicationContext` 访问偏好设置，不持有引用。
 * @param currentVersionCode 当前应用长版本号。
 * @param currentVersionName 当前应用展示版本名。
 * @param firstInstallTimeMillis 首次安装时间戳（毫秒）。
 * @param lastUpdateTimeMillis 最近一次更新时间戳（毫秒）。
 */
internal fun consumeAboutUpgradeArrival(
    context: Context,
    currentVersionCode: Long,
    currentVersionName: String,
    firstInstallTimeMillis: Long,
    lastUpdateTimeMillis: Long,
): AboutArrivalDecision {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(ABOUT_UPDATE_ARRIVAL_PREFS, Context.MODE_PRIVATE)
    val storedVersionCode = if (prefs.contains(KEY_LAST_SEEN_VERSION_CODE)) {
        prefs.getLong(KEY_LAST_SEEN_VERSION_CODE, -1L)
    } else {
        null
    }
    val storedVersionName = prefs.getString(KEY_LAST_SEEN_VERSION_NAME, null)
    val decision = evaluateAboutArrival(
        currentVersionCode = currentVersionCode,
        currentVersionName = currentVersionName,
        storedVersionCode = storedVersionCode,
        storedVersionName = storedVersionName,
        firstInstallTimeMillis = firstInstallTimeMillis,
        lastUpdateTimeMillis = lastUpdateTimeMillis,
    )
    // NOTE: 必须在判定后立刻落盘新版本，保证同一版本再次进入关于页不再重复播放庆祝动效。
    if (currentVersionCode > 0L && storedVersionCode != currentVersionCode) {
        prefs.edit()
            .putLong(KEY_LAST_SEEN_VERSION_CODE, currentVersionCode)
            .putString(KEY_LAST_SEEN_VERSION_NAME, currentVersionName)
            .apply()
    }
    return decision
}
