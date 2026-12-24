package com.dawncourse.core.data.repository

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

/** 旧目录夹具需要对齐当前请求的回环来源。 */
internal fun HttpUrl.catalogOrigin(): HttpUrl = newBuilder().encodedPath("/").query(null).fragment(null).build()

internal fun HttpUrl.isCatalogLoopbackHttps(): Boolean =
    isHttps && username.isEmpty() && password.isEmpty() && host in setOf("localhost", "127.0.0.1", "::1")

/** 目录夹具直连固定回环地址，并验证连接对端和 TLS 响应。 */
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
