package com.dawncourse.core.data.repository

import com.dawncourse.core.data.network.CloudBackendEndpoints
import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.PageFingerprint
import com.dawncourse.core.domain.model.ParseReportPayload
import com.dawncourse.core.domain.model.ParserAttemptReport
import com.dawncourse.core.domain.model.SanitizedSample
import com.dawncourse.core.domain.repository.ParseReportRepository
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class ParseReportRepositoryImpl @Inject constructor() : ParseReportRepository {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    override suspend fun reportParseResult(payload: ParseReportPayload): Result<Unit> = withContext(Dispatchers.IO) {
        val body = payload.toJson()
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val errors = mutableListOf<Throwable>()
        for (endpoint in CloudBackendEndpoints.sensitiveApiBaseUrls) {
            val attempt = runCatching { post("${endpoint.baseUrl}api/v1/parse/report", body) }
            if (attempt.isSuccess) {
                return@withContext Result.success(Unit)
            }
            errors += attempt.exceptionOrNull() ?: IllegalStateException("parse report failed")
        }
        Result.failure(errors.lastOrNull() ?: IllegalStateException("parse report failed"))
    }

    private fun post(url: String, body: okhttp3.RequestBody) {
        val request = Request.Builder().url(url).post(body).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("parse report http ${response.code}")
            }
        }
    }

    private fun ParseReportPayload.toJson(): JSONObject {
        val authorizedSample = DiagnosticReportMetadataPolicy.consentedSample(sanitizedSample)
        return JSONObject()
            .put(
                "session",
                JSONObject()
                    .put("importSessionId", session.importSessionId)
                    .put("appVersionCode", session.appVersionCode)
                    .put("appVersionName", session.appVersionName)
                    .put("importSource", session.importSource.name)
                    .put("schoolId", session.schoolId ?: "")
                    .put("schoolName", session.schoolName ?: "")
                    .put("schoolSystemType", session.schoolSystemType?.name ?: "")
                    .put("sourceUrlHost", session.sourceUrlHost ?: "")
                    .put("startedAt", session.startedAt)
            )
            .put("pageFingerprint", pageFingerprint?.toJson())
            .put("attempts", JSONArray(attempts.map { it.toJson() }))
            .put("finalSuccess", finalSuccess)
            .put("finalFailureType", finalFailureType?.name ?: "")
            .put("failureStage", failureStage ?: "")
            .put("repairDomain", repairDomain ?: "")
            .put("targetType", targetType ?: "")
            .put("sourceUrl", DiagnosticUrlPolicy.originOnly(sourceUrl))
            .put("classificationHint", JSONObject(DiagnosticReportMetadataPolicy.filterClassificationHints(classificationHint)))
            .put("consentAt", consentAt?.takeIf { authorizedSample != null } ?: JSONObject.NULL)
            .put("sanitizedSample", authorizedSample?.toJson())
    }

    private fun ParserAttemptReport.toJson(): JSONObject {
        return JSONObject()
            .put("parserName", parserName)
            .put("category", category)
            .put("parserVersion", parserVersion)
            .put("releaseId", releaseId ?: "")
            .put("scriptSource", scriptSource)
            .put("scriptSha256", scriptSha256 ?: "")
            .put("durationMs", durationMs)
            .put("success", success)
            .put("resultCount", resultCount)
            .put("failureType", failureType?.name ?: "")
            .put("safeErrorCode", DiagnosticReportMetadataPolicy.safeErrorCode(safeErrorCode))
            .put("schemaValid", schemaValid)
            .put("confidence", confidence?.toDouble() ?: JSONObject.NULL)
    }

    private fun PageFingerprint.toJson(): JSONObject {
        return JSONObject()
            .put("host", host ?: "")
            .put("pathPattern", pathPattern ?: "")
            .put("titleHash", titleHash ?: "")
            .put("bodyTextHash", bodyTextHash ?: "")
            .put("htmlStructureHash", htmlStructureHash ?: "")
            .put("tableShape", tableShape ?: "")
            .put("formActionHash", formActionHash ?: "")
            .put("hasCaptcha", hasCaptcha)
            .put("hasLoginKeyword", hasLoginKeyword)
            .put("hasCourseKeyword", hasCourseKeyword)
            .apply {
                if (signalSchemaVersion == EduFingerprintV1.SCHEMA_VERSION && (catalogRevision ?: 0) > 0) {
                    put("signalSchemaVersion", signalSchemaVersion)
                    put("catalogRevision", catalogRevision)
                    signals?.let { put("signals", JSONArray(EduFingerprintV1.reportSignals(it))) }
                }
                isWebVpn?.let { put("isWebVpn", it) }
            }
    }

    private fun SanitizedSample.toJson(): JSONObject {
        return JSONObject()
            .put("hasUserConsent", hasUserConsent)
            .put("sanitizerVersion", sanitizerVersion)
            .put("contentSha256", contentSha256)
            .put("content", content ?: "")
    }
}

/** 诊断报告元数据白名单；禁止任意 map 键把原文或本地身份夹带出应用。 */
object DiagnosticReportMetadataPolicy {
    /** 只保留解析器分类所需的有限字段与无控制字符的短值。 */
    fun filterClassificationHints(input: Map<String, String>): Map<String, String> {
        return input.asSequence()
            .filter { (key, _) -> key in ALLOWED_CLASSIFICATION_KEYS }
            .mapNotNull { (key, value) ->
                when (key) {
                    "failureType" -> key to safeErrorCode(value)
                    else -> value.takeIf {
                        it.length <= MAX_CLASSIFICATION_VALUE_LENGTH && SAFE_VALUE_PATTERN.matches(it)
                    }?.let { key to it }
                }
            }
            .toMap(linkedMapOf())
    }

    /** 仅发送已知分类。异常、脚本正文与动态原因归到固定的未知错误。 */
    internal fun safeErrorCode(value: String?): String = when {
        value.isNullOrBlank() -> ""
        value in SAFE_ERROR_CODES -> value
        else -> "unknown"
    }

    /** 报告序列化边界校验用户授权及正文摘要，禁止未授权或完整性不符的正文离开客户端。 */
    internal fun consentedSample(sample: SanitizedSample?): SanitizedSample? {
        if (sample == null || !sample.hasUserConsent) return null
        val content = sample.content?.takeIf { it.isNotBlank() } ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return sample.takeIf { it.contentSha256 == hash }
    }

    private val SAFE_ERROR_CODES = setOf(
        "no_entry", "script_exception", "timeout", "empty_result", "schema_invalid",
        "duplicate_ratio_high", "do_not_continue", "harness_missing", "result_too_large",
        "parser_crash", "parser_empty", "extractor_empty", "unsupported_format", "cloud_failed", "unknown"
    )
    private val ALLOWED_CLASSIFICATION_KEYS = setOf("scriptName", "schoolSystemType", "failureType")
    private val SAFE_VALUE_PATTERN = Regex("[A-Za-z0-9._-]*")
    private const val MAX_CLASSIFICATION_VALUE_LENGTH = 128
}
