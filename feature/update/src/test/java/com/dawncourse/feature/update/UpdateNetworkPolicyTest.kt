/**
 * 文件说明：验证 APK 下载网络连接策略。
 * 固定 TLS 连接规格和直链入口约束。
 */
package com.dawncourse.feature.update

import okhttp3.ConnectionSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateNetworkPolicyTest {

    @Test
    fun `更新连接策略只允许 TLS`() {
        val specs = buildUpdateConnectionSpecs()

        assertEquals(ConnectionSpec.MODERN_TLS, specs[0])
        assertTrue(specs.contains(ConnectionSpec.COMPATIBLE_TLS))
        assertFalse(specs.contains(ConnectionSpec.CLEARTEXT))
    }

    @Test
    fun `下载链接仅接受不含用户信息的 HTTPS 地址`() {
        assertTrue(isValidUpdateDownloadUrl("https://downloads.example.com/Dawn%20Course.apk"))
        assertTrue(isValidUpdateDownloadUrl("HTTPS://downloads.example.com/update.apk"))

        assertFalse(isValidUpdateDownloadUrl("http://downloads.example.com/update.apk"))
        assertFalse(isValidUpdateDownloadUrl("https:/missing-host.apk"))
        assertFalse(isValidUpdateDownloadUrl("https://user@downloads.example.com/update.apk"))
        assertFalse(isValidUpdateDownloadUrl("file:///sdcard/update.apk"))
        assertFalse(isValidUpdateDownloadUrl("content://downloads.example.com/update.apk"))
        assertFalse(isValidUpdateDownloadUrl("dawncourse://downloads.example.com/update.apk"))
    }

    @Test
    fun `不可信下载链接不能形成可用更新信息`() {
        val invalidInfo = UpdateInfo(
            versionCode = 1,
            versionName = "1.0.0",
            title = null,
            content = null,
            downloadUrl = "http://downloads.example.com/update.apk",
            releaseDate = null
        )

        assertNull(invalidInfo.toApkDownloadRequest())
    }

    @Test
    fun `应用内安装要求元数据提供合法 sha256`() {
        val missingHash = UpdateInfo(
            versionCode = 139,
            versionName = "1.0.6.0",
            title = null,
            content = null,
            downloadUrl = "https://downloads.example.com/update.apk",
            releaseDate = null,
            sha256 = null
        )
        val validHash = missingHash.copy(sha256 = "a".repeat(64))

        assertNull(missingHash.toApkDownloadRequest())
        assertEquals(validHash.sha256, validHash.toApkDownloadRequest()?.expectedSha256)
    }
}
