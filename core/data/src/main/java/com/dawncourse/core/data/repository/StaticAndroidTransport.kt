package com.dawncourse.core.data.repository

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** 远端返回非 200 HTTP 状态码时保留受控状态值，避免向上传递完整地址或响应正文。 */
internal class StaticHttpStatusException(val statusCode: Int) : IOException("静态对象 HTTP 响应异常")

/** 远端响应体为空。 */
internal class StaticResponseEmptyException : IOException("静态对象响应为空")

/** 远端响应体超出安全字节上限。 */
internal class StaticResponseTooLargeException : IOException("静态对象超过大小上限")

/** 公开 GET 传输，禁止重定向、认证重试和 Cookie。 */
internal class StaticAndroidTransport {
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    suspend fun get(url: HttpUrl, limit: Int): ByteArray = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val bytes = runCatching {
                    response.use {
                        if (it.code != 200) throw StaticHttpStatusException(it.code)
                        val body = it.body ?: throw StaticResponseEmptyException()
                        if (body.contentLength() > limit) throw StaticResponseTooLargeException()
                        body.byteStream().readCatalogBytes(limit)
                    }
                }
                continuation.resumeWith(bytes)
            }
        })
    }
}
