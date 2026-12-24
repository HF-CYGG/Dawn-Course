package com.dawncourse.feature.update

import java.io.IOException
import java.net.URI
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 构建 APK 下载的 TLS 连接策略列表。
 *
 * 顺序说明：
 * 1. 优先使用现代 TLS；
 * 2. 兼容仍符合 HTTPS 要求的旧 TLS 服务端。
 */
fun buildUpdateConnectionSpecs(): List<ConnectionSpec> {
    return listOf(
        ConnectionSpec.MODERN_TLS,
        ConnectionSpec.COMPATIBLE_TLS
    )
}

private const val MAX_APK_REDIRECT_HOPS = 3
private val apkRedirectCodes = setOf(301, 302, 303, 307, 308)

/** 解析构建指定的逗号分隔 HTTPS origin。目录、查询、凭据和通配符均无效。 */
internal fun parseApprovedApkRedirectOrigins(config: String): Set<HttpUrl> =
    config.split(',').mapNotNull { entry ->
        val value = entry.trim()
        val url = value.toHttpUrlOrNull()
        url?.takeIf { it.isHttps && it.apkOrigin().toString().removeSuffix("/") == value }
    }.toSet()

/**
 * 在单一 OkHttp Call 内手动跟随 APK 跳转。保留原 Range 供网络层按实际 URL 隔离。
 * CDN 可在安全目标的 Location 提供短期查询参数，调用方不会附加或转发其他凭据。
 */
internal fun OkHttpClient.withApkRedirectPolicy(approvedOrigins: Set<HttpUrl>): OkHttpClient = newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .cookieJar(CookieJar.NO_COOKIES)
    .authenticator(Authenticator.NONE)
    .proxyAuthenticator(Authenticator.NONE)
    .addInterceptor { chain ->
        val original = chain.request()
        var request = original
        for (hop in 0..MAX_APK_REDIRECT_HOPS) {
            val response = chain.proceed(request)
            if (response.code !in apkRedirectCodes) return@addInterceptor response
            val target = response.use {
                if (hop == MAX_APK_REDIRECT_HOPS) throw IOException("安装包重定向超过限制")
                request.url.approvedApkRedirect(it.headers("Location").singleOrNull(), approvedOrigins)
                    ?: throw IOException("安装包重定向目标未获批准")
            }
            request = Request.Builder().url(target).get().apply {
                original.header("Range")?.let { header("Range", it) }
            }.build()
        }
        throw IOException("安装包重定向超过限制")
    }
    .build()

private fun HttpUrl.approvedApkRedirect(location: String?, approvedOrigins: Set<HttpUrl>): HttpUrl? {
    if (location.isNullOrBlank() || location.length > 2_048) return null
    val reference = runCatching { URI(location) }.getOrNull() ?: return null
    if (reference.isOpaque || reference.rawFragment != null ||
        (reference.isAbsolute && !reference.scheme.equals("https", ignoreCase = true)) ||
        ((reference.isAbsolute || location.startsWith("//")) && reference.host == null) ||
        reference.rawUserInfo != null
    ) return null
    val target = resolve(location) ?: return null
    return target.takeIf {
        it.isHttps && it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty() && it.apkOrigin() in approvedOrigins
    }
}

private fun HttpUrl.apkOrigin(): HttpUrl = HttpUrl.Builder().scheme(scheme).host(host).port(port).build()

/**
 * 判断远端元数据提供的下载链接能否安全交给系统浏览器。
 *
 * 不对输入做补全或修正：任何非 HTTPS、缺少主机名或包含 userInfo 的链接都直接拒绝，
 * 以免攻击者借元数据将 Intent 导向本地文件、ContentProvider 或自定义 Scheme。
 */
fun isValidUpdateDownloadUrl(downloadUrl: String): Boolean = runCatching {
    val uri = URI(downloadUrl)
    uri.scheme.equals("https", ignoreCase = true) &&
        !uri.host.isNullOrBlank() &&
        uri.userInfo == null
}.getOrDefault(false)

/** 应用内安装必须有完整的 SHA-256，不能把完整性校验降级为可选。 */
fun isValidUpdateSha256(sha256: String?): Boolean {
    return sha256?.trim()?.matches(Regex("^[0-9a-fA-F]{64}$")) == true
}
