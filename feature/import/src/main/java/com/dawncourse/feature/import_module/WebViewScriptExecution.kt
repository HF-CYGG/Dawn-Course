package com.dawncourse.feature.import_module

import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.PilotCapturePolicy
import com.dawncourse.feature.import_module.catalog.catalogProvider
import com.dawncourse.feature.import_module.catalog.schoolCaptureError
import com.dawncourse.feature.import_module.model.findTimetableTerms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume

private const val WEBVIEW_SCRIPT_TIMEOUT_MS = 5_000L

/** 在主线程发起求值并接收回执。调用方只有提供当前文档所有权，才可在超时后重建浏览器。 */
internal suspend fun evaluateWebViewScript(
    webView: WebView,
    script: String,
    timeoutMillis: Long = WEBVIEW_SCRIPT_TIMEOUT_MS,
    isCurrent: (() -> Boolean)? = null,
): String = withContext(Dispatchers.Main.immediate) {
    if (isCurrent?.invoke() == false) return@withContext ""
    val result = withTimeoutOrNull(timeoutMillis.coerceAtMost(WEBVIEW_SCRIPT_TIMEOUT_MS)) {
        awaitWebViewJavascript(webView, script)
    }
    currentCoroutineContext().ensureActive()
    if (isCurrent?.invoke() == false) return@withContext ""
    if (result != null) return@withContext result
    // SAFETY: 超时仅有资格丢弃回执。主线程上的当前文档确认才允许终止进程和重建视图。
    if (isCurrent?.invoke() == true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webView.webViewRenderProcess?.terminate()
        }
        resetWebViewAfterRendererLoss(webView)
    }
    ""
}

/** 提示超时只放弃本次回执，保留浏览器和提取功能。 */
internal suspend fun evaluateWebViewHintScript(webView: WebView, script: String): String? =
    withTimeoutOrNull(450L) { awaitWebViewJavascript(webView, script) }

private suspend fun awaitWebViewJavascript(webView: WebView, script: String): String =
    suspendCancellableCoroutine { continuation ->
        webView.evaluateJavascript(script) { value ->
            if (continuation.isActive) continuation.resume(value ?: "null")
        }
    }

internal fun resetWebViewAfterRendererLoss(webView: WebView): Boolean {
    @Suppress("UNCHECKED_CAST")
    val recreate = webView.tag as? (() -> Unit)
    webView.tag = null
    webView.destroy()
    recreate?.invoke()
    return true
}

/** 同次在主帧内验证目标并采集数据，导航在执行期间变动则丢弃结果。 */
internal suspend fun captureSchoolSchedule(
    webView: WebView,
    adapter: SchoolCatalogAdapter,
    semesterConfirmed: Boolean,
    confirmedTerm: String,
    sameNavigation: () -> Boolean = { true },
): Result<SchoolScheduleCapture> = withContext(Dispatchers.Main.immediate) {
    val startUrl = webView.url.orEmpty()
    val target = SchoolCatalogUrls.captureTarget(adapter, startUrl)
        ?: return@withContext Result.failure(schoolCaptureError("entry_mismatch"))
    if (!semesterConfirmed) return@withContext Result.failure(schoolCaptureError("semester_not_confirmed"))
    fun current() = sameNavigation() && webView.url == startUrl
    if (!current()) return@withContext Result.failure(schoolCaptureError("entry_mismatch"))
    if (PilotCapturePolicy.requiresRecipe(adapter)) {
        return@withContext capturePilotSchedule(webView, adapter, startUrl, target, confirmedTerm, sameNavigation)
    }
    val extractor = try {
        webView.context.assets.open("school-catalog/capture.js").bufferedReader().use { it.readText() }
    } catch (_: java.io.IOException) {
        return@withContext Result.failure(schoolCaptureError("capture_failed"))
    }
    val call = "($extractor)(${JSONObject.quote(target)}, ${JSONObject.quote(adapter.catalogProvider())}, $MAX_CAPTURE_CHARS)"
    val result = evaluateWebViewScript(webView, call, isCurrent = ::current)
    if (!current()) return@withContext Result.failure(schoolCaptureError("entry_mismatch"))
    if (result.isBlank()) return@withContext Result.failure(schoolCaptureError("capture_failed"))
    decodeSchoolScheduleCapture(adapter, startUrl, webView.url.orEmpty(), result, confirmedTerm)
}

/** Android 轮询一次性回执。导航代数变化时立即作废，包括重载同一 URL。 */
private suspend fun capturePilotSchedule(
    webView: WebView,
    adapter: SchoolCatalogAdapter,
    startUrl: String,
    target: String,
    term: String,
    sameNavigation: () -> Boolean,
): Result<SchoolScheduleCapture> {
    val plan = PilotCapturePolicy.plan(adapter, term)
        ?: return Result.failure(schoolCaptureError("script_untrusted"))
    fun current() = sameNavigation() && webView.url == startUrl &&
        SchoolCatalogUrls.httpsOrigin(startUrl) == plan.getString("origin")
    if (!current()) return Result.failure(schoolCaptureError("entry_mismatch"))
    val source = try {
        webView.context.assets.open("school-catalog/pilot-capture.js").bufferedReader().use { it.readText() }
    } catch (_: java.io.IOException) {
        return Result.failure(schoolCaptureError("capture_failed"))
    }
    val key = JSONObject.quote("__dawnPilot_${UUID.randomUUID()}")
    val start = "($source)($plan, ${JSONObject.quote(target)}, $key, $MAX_CAPTURE_CHARS)"
    val deadline = SystemClock.elapsedRealtime() + 9_000
    try {
        if (evaluateWebViewScript(webView, start, isCurrent = ::current) != "true") {
            return Result.failure(schoolCaptureError("capture_failed"))
        }
        while (current() && SystemClock.elapsedRealtime() < deadline) {
            val reply = evaluateWebViewScript(
                webView, "window[$key] ? window[$key].result : null", isCurrent = ::current,
            )
            if (!current()) break
            if (reply.isBlank()) break
            if (reply != "null") return decodeSchoolScheduleCapture(adapter, startUrl, startUrl, reply, term)
            delay(150)
        }
        return Result.failure(schoolCaptureError(if (current()) "capture_failed" else "entry_mismatch"))
    } finally {
        // 不在新页面注入清理脚本，旧文档中的请求另有 AbortController 硬时限。
        if (current()) runCatching {
            webView.evaluateJavascript("if (window[$key]) { window[$key].cancel(); delete window[$key]; }", null)
        }
    }
}

/** 只接受受限捕获信封，避免手动 URL、上下文切换或完整网页落入目录解析链。 */
internal fun decodeSchoolScheduleCapture(
    adapter: SchoolCatalogAdapter,
    startUrl: String,
    endUrl: String,
    result: String,
    confirmedTerm: String,
): Result<SchoolScheduleCapture> = runCatching {
    val target = SchoolCatalogUrls.captureTarget(adapter, startUrl)
        ?: throw schoolCaptureError("entry_mismatch")
    if (startUrl != endUrl) throw schoolCaptureError("entry_mismatch")
    if (result.length > MAX_CAPTURE_CHARS * 6) throw schoolCaptureError("capture_too_large")
    val envelope = runCatching { JSONObject(result) }.getOrElse { throw schoolCaptureError("capture_failed") }
    val error = envelope.optString("error")
    if (error.isNotEmpty()) throw schoolCaptureError(if (error in CAPTURE_ERRORS) error else "capture_failed")
    if (envelope.optString("target") != target || envelope.opt("mainFrame") != true) {
        throw schoolCaptureError("entry_mismatch")
    }
    val contentTerm = envelope.opt("contentTerm") as? String ?: throw schoolCaptureError("semester_unverified")
    if (findTimetableTerms(contentTerm).singleOrNull() != contentTerm) throw schoolCaptureError("semester_unverified")
    if (contentTerm != confirmedTerm) throw schoolCaptureError("semester_mismatch")
    val kind = when (envelope.optString("kind")) {
        "pilot_json" -> {
            if (!PilotCapturePolicy.isSupported(adapter) ||
                SchoolCatalogUrls.httpsOrigin(startUrl) != adapter.captureRecipe?.origin
            ) throw schoolCaptureError("entry_mismatch")
            SchoolScheduleCapture.Kind.PILOT_JSON
        }
        "html" -> SchoolScheduleCapture.Kind.HTML
        "qiangzhi_grid_json" -> {
            if (adapter.catalogProvider() != "QIANGZHI") throw schoolCaptureError("unrecognized_page")
            SchoolScheduleCapture.Kind.QIANGZHI_GRID_JSON
        }
        else -> throw schoolCaptureError("unrecognized_page")
    }
    if (PilotCapturePolicy.requiresRecipe(adapter) != (kind == SchoolScheduleCapture.Kind.PILOT_JSON)) {
        throw schoolCaptureError("entry_mismatch")
    }
    val input = envelope.opt("input") as? String ?: throw schoolCaptureError("unrecognized_page")
    if (input.isBlank()) throw schoolCaptureError("no_courses")
    if (input.length > MAX_CAPTURE_CHARS) throw schoolCaptureError("capture_too_large")
    if (kind == SchoolScheduleCapture.Kind.PILOT_JSON) {
        val projected = runCatching { JSONObject(input) }.getOrElse { throw schoolCaptureError("unrecognized_page") }
        if (projected.opt("term") != contentTerm) throw schoolCaptureError("semester_mismatch")
    }
    SchoolScheduleCapture(adapter, target, input, kind)
}

private const val MAX_CAPTURE_CHARS = 250_000
private val CAPTURE_ERRORS = setOf(
    "entry_mismatch", "semester_unverified", "semester_mismatch", "unrecognized_page", "capture_too_large", "no_courses",
)
