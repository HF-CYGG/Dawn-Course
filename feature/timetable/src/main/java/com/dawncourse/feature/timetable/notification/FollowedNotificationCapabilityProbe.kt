package com.dawncourse.feature.timetable.notification

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale

/** 仅读取官方公开的本包名能力，参数缺失和探测失败都关闭对应路线。 */
internal class FollowedNotificationCapabilityProbe(private val context: Context) {
    val xiaomiDevice = Build.MANUFACTURER.lowercase(Locale.ROOT) in BRANDS || Build.BRAND.lowercase(Locale.ROOT) in BRANDS

    fun read(manager: NotificationManager, channelImportance: Int?): FollowedNotificationCapabilities {
        val protocol = if (xiaomiDevice) runCatching {
            Settings.System.getInt(context.contentResolver, "notification_focus_protocol", 0)
        }.getOrDefault(0) else 0
        val app = if (xiaomiDevice) runCatching {
            context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        }.getOrNull() else null
        val meta = app?.metaData
        val os2 = approval(meta, "os2")
        val os3 = approval(meta, "os3")
        return FollowedNotificationCapabilities(
            xiaomiDevice = xiaomiDevice,
            protocol = protocol,
            islandSupported = xiaomiDevice && supportsIsland(),
            focusAllowed = if (protocol > 0) focusAllowed() else null,
            xiaomiIdentityMatches = app != null && (os2.configured || os3.configured) && matchesIdentity(app),
            os2 = os2,
            os3 = os3,
            canPostPromoted = Build.VERSION.SDK_INT >= 36 &&
                runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false),
            channelPromotable = channelImportance == null || channelImportance > NotificationManager.IMPORTANCE_MIN,
        )
    }

    private fun approval(meta: Bundle?, os: String) = XiaomiFocusApproval(
        enabled = meta?.getBoolean("dawn.followed.xiaomi.${os}Enabled") == true,
        business = meta?.getString("dawn.followed.xiaomi.${os}Business").orEmpty(),
    )

    private fun matchesIdentity(app: ApplicationInfo): Boolean {
        val meta = app.metaData ?: return false
        val debugKey = "com.xiaomi.xms.BUILD_TYPE_DEBUG"
        return XiaomiFocusIdentity(
            packageName = context.packageName,
            appId = meta.getString("com.xiaomi.xms.APP_ID").orEmpty(),
            configuredDebug = meta.takeIf { it.containsKey(debugKey) }?.getBoolean(debugKey),
            actualDebug = app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            expectedSignature = meta.getString("dawn.followed.xiaomi.signingSha256").orEmpty(),
        ).matches(::signingSha256)
    }

    /** 只核对当前安装包的签名证书，签名轮换历史不替当前签名满足授权。 */
    @Suppress("DEPRECATION")
    private fun signingSha256(): String? = runCatching {
        val pm = context.packageManager
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        signers?.singleOrNull()?.let { signer ->
            MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }.getOrNull()

    /** 小米文档公开的只读能力探测，受隐藏 API 限制时返回不支持。 */
    @SuppressLint("PrivateApi")
    private fun supportsIsland(): Boolean = runCatching {
        Class.forName("android.os.SystemProperties")
            .getDeclaredMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, "persist.sys.feature.island", false) as? Boolean
    }.getOrNull() == true

    private fun focusAllowed(): Boolean? = runCatching {
        val packageArgument = Bundle().apply { putString("package", context.packageName) }
        context.contentResolver.call(
            Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null, packageArgument,
        )?.takeIf { it.containsKey("canShowFocus") }?.getBoolean("canShowFocus")
    }.getOrNull()

    private companion object {
        val BRANDS = setOf("xiaomi", "redmi", "poco")
    }
}
