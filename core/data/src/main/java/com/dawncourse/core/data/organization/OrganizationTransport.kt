package com.dawncourse.core.data.organization

import com.dawncourse.core.domain.organization.OrganizationException
import com.dawncourse.core.domain.organization.OrganizationFailure
import com.dawncourse.core.domain.organization.OrganizationId
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import java.io.IOException
import java.io.StringReader
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** App 在构建时选定受信 HTTPS origin，运行时没有可编辑的服务地址。 */
class OrganizationEndpoint(candidate: String?) {
    internal val origin: HttpUrl? = candidate?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.encodedPath == "/" && it.query == null && it.fragment == null
    }

    val configured: Boolean get() = origin != null
}

/** 身份、授权和写入意图统一通过固定的 HTTPS 端点。保留系统 TLS 信任链与主机校验。 */
internal class OrganizationTransport(
    private val endpoint: OrganizationEndpoint,
    builder: OkHttpClient.Builder = OkHttpClient.Builder(),
) {
    private val client = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(okhttp3.Authenticator.NONE)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun request(
        method: String,
        path: List<String> = emptyList(),
        body: JsonObject? = null,
        token: String? = null,
        intent: OrganizationId? = null,
        inviteCursor: String? = null,
    ): JsonElement {
        val origin = endpoint.origin ?: throw OrganizationException(OrganizationFailure.ENDPOINT_UNCONFIGURED)
        val url = origin.newBuilder().addPathSegments("api/v1/organizations").apply {
            path.forEach { addPathSegment(it) }
            if (inviteCursor != null) {
                require(method == "GET" && path.size == 2 && path.last() == "invites")
                addQueryParameter("cursor", inviteCursor)
            }
        }.build()
        val encoded = body?.toString()?.toRequestBody(JSON)
        val request = Request.Builder().url(url).method(method, encoded).apply {
            header("Accept", "application/json")
            if (token != null) header("Authorization", "Bearer $token")
            if (intent != null) header("Idempotency-Key", intent.value)
        }.build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(OrganizationException(OrganizationFailure.NETWORK))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(::readResponse) }.recoverCatching { failure ->
                        throw when (failure) {
                            is OrganizationException -> failure
                            is IOException -> OrganizationException(OrganizationFailure.NETWORK)
                            else -> OrganizationException(OrganizationFailure.PROTOCOL)
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
    }

    private fun readResponse(response: Response): JsonElement {
        if (response.code == 204) return com.google.gson.JsonNull.INSTANCE
        if (response.code == 429) {
            throw OrganizationException(OrganizationFailure.RATE_LIMITED, retryDeadline(response.header("Retry-After")))
        }
        val statusFailure = when (response.code) {
            400 -> OrganizationFailure.INVALID_INPUT
            401 -> OrganizationFailure.UNAUTHENTICATED
            403 -> OrganizationFailure.FORBIDDEN
            404 -> OrganizationFailure.NOT_FOUND
            413 -> OrganizationFailure.PAYLOAD_TOO_LARGE
            in 500..599 -> OrganizationFailure.NETWORK
            else -> null
        }
        if (statusFailure != null) throw OrganizationException(statusFailure)
        val body = response.body
        val json = if (body != null && body.contentLength() <= MAX_RESPONSE) {
            val source = body.source()
            if (source.request(MAX_RESPONSE + 1L)) throw OrganizationException(OrganizationFailure.PAYLOAD_TOO_LARGE)
            parseJson(source.readUtf8()).takeIf(JsonElement::isJsonObject)?.asJsonObject
        } else if (body == null) null else throw OrganizationException(OrganizationFailure.PAYLOAD_TOO_LARGE)
        if (response.isSuccessful) {
            if (json == null || json.keySet() != setOf("data")) throw OrganizationException(OrganizationFailure.PROTOCOL)
            return json.get("data")
        }
        val stableCode = json?.get("error")?.takeIf(JsonElement::isJsonObject)?.asJsonObject
            ?.get("code")?.takeIf(JsonElement::isJsonPrimitive)?.asString
        val error = when (response.code) {
            409 -> when (stableCode) {
                "VERSION_CONFLICT" -> OrganizationFailure.VERSION_CONFLICT
                "IDEMPOTENCY_CONFLICT" -> OrganizationFailure.IDEMPOTENCY_CONFLICT
                "INVITE_UNAVAILABLE" -> OrganizationFailure.INVITE_UNAVAILABLE
                "INVALID_STATE" -> OrganizationFailure.INVALID_STATE
                "SCHEDULE_CONFLICT" -> OrganizationFailure.SCHEDULE_CONFLICT
                "LIMIT_REACHED" -> OrganizationFailure.LIMIT_REACHED
                else -> OrganizationFailure.PROTOCOL
            }
            else -> OrganizationFailure.PROTOCOL
        }
        throw OrganizationException(error)
    }

    private fun retryDeadline(header: String?): Instant? {
        val value = header ?: return null
        val now = Instant.now()
        val seconds = value.toLongOrNull()
        if (seconds != null && seconds >= 0) return runCatching { now.plusSeconds(seconds) }.getOrNull()
        return runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val MAX_RESPONSE = 2_097_152L
    }
}

internal fun parseJson(raw: String): JsonElement =
    JsonReader(StringReader(raw)).use { reader ->
        reader.strictness = Strictness.STRICT
        val result = JsonParser.parseReader(reader)
        if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
            throw OrganizationException(OrganizationFailure.PROTOCOL)
        }
        result
    }
