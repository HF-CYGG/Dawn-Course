package com.dawncourse.core.domain.model

import java.net.URI
import java.util.Locale

/** 目录与 WebView 共用的 HTTPS 来源和路径规则。 */
object SchoolCatalogUrls {
    private val unsafePathEncoding = Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|25|2e|2f|5c|7f)")

    /** 浏览器 origin 格式，省略默认端口。 */
    fun httpsOrigin(value: String): String? {
        val uri = webUri(value) ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host.lowercase(Locale.ROOT)
        return "https://$host" + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    }

    /** 仅接受精确来源，不允许附带路径、凭据、查询或通配。 */
    fun exactHttpsOrigin(value: String): String? {
        val uri = webUri(value) ?: return null
        if (uri.rawPath !in listOf("", "/") || uri.rawQuery != null || uri.rawFragment != null) return null
        return httpsOrigin(value)
    }

    /** 登录入口携带静态查询时保留它，拒绝凭据、片段或不支持的协议。 */
    fun isEntryUrl(value: String, allowHttp: Boolean): Boolean {
        val uri = webUri(value) ?: return false
        return uri.rawFragment == null && safePath(uri.rawPath.ifEmpty { "/" }) &&
            (uri.scheme.equals("https", ignoreCase = true) ||
                (allowHttp && uri.scheme.equals("http", ignoreCase = true)))
    }

    /** 前缀按段匹配，杜绝伪装为前缀的兄弟路径及编码路径边界。 */
    fun isPathPrefix(value: String): Boolean = safePath(value) &&
        value.none { it == '?' || it == '#' || it.isWhitespace() }

    /** 返回去掉查询和片段的捕获目标。查询串不进入解析输入。 */
    fun captureTarget(adapter: SchoolCatalogAdapter, value: String): String? {
        if (adapter.mode != SchoolCatalogMode.WEB || adapter.status == SchoolCatalogStatus.UNAVAILABLE) return null
        val origin = httpsOrigin(value) ?: return null
        if (origin !in adapter.captureOrigins) return null
        val path = webUri(value)?.rawPath?.ifEmpty { "/" } ?: return null
        if (!safePath(path)) return null
        if (adapter.capturePathPrefixes.isNotEmpty() && adapter.capturePathPrefixes.none { prefix ->
                if (prefix.endsWith('/')) path.startsWith(prefix) else path == prefix || path.startsWith("$prefix/")
            }
        ) return null
        return origin + path
    }

    private fun webUri(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
        !it.host.isNullOrBlank() && it.userInfo == null && (it.port == -1 || it.port in 1..65535) &&
            value.none { character -> character == '\\' || character.isWhitespace() || character.isISOControl() }
    }

    private fun safePath(path: String): Boolean = path.startsWith('/') && !path.contains("//") &&
        path.none { it == '\\' || it.isISOControl() } &&
        path.split('/').none { it == "." || it == ".." } && !unsafePathEncoding.containsMatchIn(path)
}
