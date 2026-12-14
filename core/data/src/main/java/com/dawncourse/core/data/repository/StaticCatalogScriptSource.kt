package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.repository.ScriptFetchResult
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

/** V3 试点只接受当前签名目录精确 pin 到官方静态路径的纯解析包。 */
internal class StaticCatalogScriptSource(
    private val catalogs: SchoolCatalogRepository,
    backend: HttpUrl,
    private val client: OkHttpClient,
    private val rsa: ScriptRsaSignature,
) {
    private val backendOrigin = backend.catalogOrigin()
    private val releases = requireNotNull(backend.resolve("/${SCHOOL_CATALOG_STATIC_PATH}releases/"))
    private val cugClient by lazy { client.forCatalogLoopback() }

    init {
        require(backend.isHttps && backend.username.isEmpty() && backend.password.isEmpty() &&
            !client.followRedirects && !client.followSslRedirects)
    }

    suspend fun prepare(
        adapter: SchoolCatalogAdapter,
        supportedParserApiVersion: Int,
        supportedContractVersion: Int,
    ): ScriptFetchResult? {
        val recipe = adapter.captureRecipe ?: return null
        if (!authorized(adapter)) return null
        val isCugFixture = recipe.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD
        val releaseId = adapter.scriptPin?.releaseId?.takeIf(::isCatalogReleaseId) ?: return null
        val url = releases.newBuilder().addPathSegment(releaseId).addPathSegment("bundle.json").build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val raw = runCatching {
            val transport = if (isCugFixture) cugClient else client
            transport.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                if (isCugFixture && !response.isCatalogLoopbackResponse(url)) return null
                response.body?.byteStream()?.readCatalogBytes(SCRIPT_BUNDLE_DOCUMENT_BYTES)
                    ?.decodeToString(throwOnInvalidSequence = true)
            }
        }.getOrNull() ?: return null
        val result = verifyStaticCatalogBundle(raw, rsa, adapter, supportedParserApiVersion, supportedContractVersion)
            ?: return null
        // 下载期间目录可能已换 pin、撤回或到期。
        return if (authorized(adapter)) result else null
    }

    private suspend fun authorized(adapter: SchoolCatalogAdapter): Boolean {
        if (adapter.captureRecipe?.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD) {
            // 生产仓库没有夹具授权入口。内置目录、冷启缓存和签名本身都不授予该能力。
            return backendOrigin.isCatalogLoopbackHttps() &&
                (catalogs as? SchoolCatalogFeeds)?.authorizesCugFixture(adapter, backendOrigin) == true
        }
        val snapshot = catalogs.getCatalog().getOrNull() ?: return false
        return snapshot.version == 3 && snapshot.source == SchoolCatalogSource.SIGNED_CACHE && !snapshot.isStale &&
            snapshot.expiresAt != null && snapshot.adapters.firstOrNull { it.id == adapter.id } == adapter
    }
}

internal fun HttpUrl.catalogOrigin(): HttpUrl = newBuilder().encodedPath("/").query(null).fragment(null).build()

internal fun HttpUrl.isCatalogLoopbackHttps(): Boolean =
    isHttps && username.isEmpty() && password.isEmpty() && host in setOf("localhost", "127.0.0.1", "::1")

/** 夹具目录与脚本均直连固定回环地址，并验证连接对端和 TLS 响应。 */
internal fun OkHttpClient.forCatalogLoopback(): OkHttpClient = newBuilder()
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false)
    .followSslRedirects(false)
    .cache(null)
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val ipv4 = byteArrayOf(127, 0, 0, 1)
            val ipv6 = ByteArray(16).apply { this[15] = 1 }
            return when (hostname) {
                "localhost" -> listOf(InetAddress.getByAddress(ipv4), InetAddress.getByAddress(ipv6))
                "127.0.0.1" -> listOf(InetAddress.getByAddress(ipv4))
                "::1" -> listOf(InetAddress.getByAddress(ipv6))
                else -> throw UnknownHostException("夹具只允许回环主机")
            }
        }
    })
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        val connection = chain.connection()
        if (!request.url.isCatalogLoopbackHttps() || connection?.socket()?.inetAddress?.isLoopbackAddress != true ||
            connection.handshake() == null
        ) throw IOException("夹具请求的 TLS 对端不是回环地址")
        chain.proceed(request)
    }
    .build()

internal fun Response.isCatalogLoopbackResponse(expected: HttpUrl): Boolean =
    expected.isCatalogLoopbackHttps() && request.url == expected && networkResponse?.request?.url == expected && handshake != null
