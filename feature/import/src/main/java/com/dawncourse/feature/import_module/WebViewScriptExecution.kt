package com.dawncourse.feature.import_module

import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import com.dawncourse.core.domain.model.MAX_COURSES
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.ZhengfangReviewKind
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.PilotCapturePolicy
import com.dawncourse.feature.import_module.catalog.allowsTaishanZhengfangCapture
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
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume

private const val WEBVIEW_SCRIPT_TIMEOUT_MS = 5_000L
private const val ZHENGFANG_QUERY_TIMEOUT_MS = 9_000L
private const val ZHENGFANG_CAPTURE_ASSET = "zhengfang_v9_capture.js"

/** 通用网页提取只向界面返回本地解析输入或固定提示。 */
internal sealed interface ZhengfangMobilePageCapture {
    data object NotApplicable : ZhengfangMobilePageCapture
    data class NeedsAttention(val code: String, val message: Int) : ZhengfangMobilePageCapture
    data class Ready internal constructor(
        val input: String,
        val contentTerm: String,
        val revision: String,
        /** 兼容回执只在用户确认后进入本地预览。 */
        val reviewKind: ZhengfangReviewKind?,
        val queriedModern: Boolean = false,
    ) : ZhengfangMobilePageCapture
}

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

/** 旧页加载结束后，只识别没有可见内容的主文档，回执不包含页面内容。 */
internal suspend fun isZhengfangLegacyDocumentBlank(webView: WebView): Boolean {
    if (taishanZhengfangPage(webView.url.orEmpty()) != TAISHAN_ZHENGFANG_MOBILE_TERM) return false
    return evaluateWebViewHintScript(webView, """
        (() => {
          if (window.top !== window || location.origin + location.pathname !== ${JSONObject.quote(TAISHAN_ZHENGFANG_MOBILE_TERM)} ||
              document.readyState !== 'complete' || !document.body || document.body.innerText.trim()) return false;
          return !Array.from(document.querySelectorAll('img, svg, canvas, video, iframe, input, select, button, table'))
            .some(node => node.getClientRects().length && getComputedStyle(node).visibility === 'visible');
        })()
    """.trimIndent()) == "true"
}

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

/** 从主帧可见课表提取字段，地址只用于校验来源和导航存活。 */
internal suspend fun captureZhengfangMobilePage(
    webView: WebView,
    sameOrigin: Boolean = true,
    desktopReviewAllowed: Boolean = false,
    mobileReviewAllowed: Boolean = false,
    modernQueryAllowed: Boolean = false,
    isCurrent: () -> Boolean,
): ZhengfangMobilePageCapture = withContext(Dispatchers.Main.immediate) {
    val startUrl = webView.url.orEmpty()
    val target = zhengfangTarget(startUrl) ?: return@withContext ZhengfangMobilePageCapture.NotApplicable
    fun current() = isCurrent() && webView.url == startUrl
    if (!current()) return@withContext zhengfangAttention("entry_mismatch")
    val allowMobileReview = mobileReviewAllowed && sameOrigin && ZHENGFANG_LEGACY_MOBILE_PATH.matches(URI(target).rawPath)
    val (result, queriedModern) = evaluateZhengfangCapture(
        webView, target, desktopAllowed = true, sameOrigin = sameOrigin,
        desktopReviewAllowed = desktopReviewAllowed, mobileReviewAllowed = allowMobileReview, current = ::current,
        modernQueryTerm = "".takeIf { modernQueryAllowed && sameOrigin && target == TAISHAN_ZHENGFANG_MOBILE_OVERVIEW },
    )
    if (!current()) return@withContext zhengfangAttention("entry_mismatch")
    val envelope = result?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?: return@withContext zhengfangAttention("capture_failed")
    when (val error = envelope.optString("error")) {
        "not_applicable" -> ZhengfangMobilePageCapture.NotApplicable
        "" -> try {
            decodeZhengfangResult(envelope, target, desktopReviewAllowed, allowMobileReview, queriedModern)
        } catch (failure: SchoolCatalogImportException) {
            zhengfangAttention(failure.errorCode)
        }
        "mobile_details_required" -> zhengfangAttention(
            if (sameOrigin && target == TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) error else "entry_mismatch",
        )
        else -> zhengfangAttention(error)
    }
}

/** 手输入口和从同源移动页切到电脑版共用校验。已知正方路由不会落入普通脚本或智能上传分支。 */
internal suspend fun captureGenericZhengfangPage(
    webView: WebView,
    entryKey: String?,
    acceptsZhengfang: Boolean,
    isCurrent: () -> Boolean,
    queryModern: Boolean = false,
): ZhengfangMobilePageCapture {
    val url = webView.url.orEmpty()
    val path = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
    val desktop = ZHENGFANG_DESKTOP_PATH.matches(path)
    val knownRoute = desktop || ZHENGFANG_MOBILE_PATH.matches(path)
    if (!knownRoute && !acceptsZhengfang) return ZhengfangMobilePageCapture.NotApplicable
    val sameOrigin = allowsZhengfangV9Entry(null, entryKey, url)
    if (knownRoute && !sameOrigin) return zhengfangAttention("entry_mismatch")
    if (!acceptsZhengfang) return zhengfangAttention("provider_required")
    val result = captureZhengfangMobilePage(
        webView, sameOrigin, desktopReviewAllowed = desktop,
        // 用户主动打开的同源旧版个人课表可以复用移动复核。新版查询仍单独校验泰山权限。
        mobileReviewAllowed = sameOrigin && ZHENGFANG_LEGACY_MOBILE_PATH.matches(path), isCurrent = isCurrent,
        modernQueryAllowed = queryModern && allowsTaishanZhengfangModernQuery(null, entryKey, url),
    )
    // 路由识别比采集白名单宽。已识别的 V9 路由即使校验失败也要消费此次提取。
    return if (knownRoute && result == ZhengfangMobilePageCapture.NotApplicable) zhengfangAttention("entry_mismatch")
    else result
}

/** 由提取按钮调用。识别出正方页面后，提示、兼容确认与本地解析均消费该次提取。 */
internal suspend fun handleZhengfangWebExtract(
    read: suspend () -> ZhengfangMobilePageCapture,
    isCurrent: () -> Boolean,
    onBlocked: (ZhengfangMobilePageCapture.NeedsAttention) -> Unit,
    onReview: suspend (ZhengfangMobilePageCapture.Ready) -> Unit,
    onLocalPreview: suspend (ZhengfangMobilePageCapture.Ready) -> Unit,
): Boolean {
    val result = read()
    if (!isCurrent()) return true
    when (result) {
        ZhengfangMobilePageCapture.NotApplicable -> return false
        is ZhengfangMobilePageCapture.NeedsAttention -> onBlocked(result)
        is ZhengfangMobilePageCapture.Ready -> {
            if (result.reviewKind != null) onReview(result) else onLocalPreview(result)
        }
    }
    return true
}

/** 仅允许真实 HTTPS 路由。查询和片段不进入脚本或回执。 */
private fun zhengfangTarget(url: String): String? {
    val origin = SchoolCatalogUrls.httpsOrigin(url) ?: return null
    val path = URI(url).rawPath.orEmpty()
    if (!SchoolCatalogUrls.isPathPrefix(path) ||
        !path.startsWith("/jwglxt/kbcx/") && !path.startsWith("/kbcx/")) return null
    return origin + path
}

private suspend fun zhengfangCaptureSource(webView: WebView): String? = withContext(Dispatchers.IO) {
    try {
        webView.context.assets.open(ZHENGFANG_CAPTURE_ASSET).bufferedReader().use { it.readText() }
    } catch (_: IOException) {
        null
    }
}

private suspend fun evaluateZhengfangCapture(
    webView: WebView,
    target: String,
    desktopAllowed: Boolean,
    sameOrigin: Boolean = true,
    desktopReviewAllowed: Boolean = false,
    mobileReviewAllowed: Boolean = false,
    current: () -> Boolean,
    modernQueryTerm: String? = null,
): Pair<String?, Boolean> {
    val extractor = zhengfangCaptureSource(webView) ?: return null to false
    if (!current()) return null to false
    val nonce = JSONObject.quote(UUID.randomUUID().toString())
    val args = "${JSONObject.quote(target)}, $desktopAllowed, $MAX_CAPTURE_CHARS, $nonce, $sameOrigin, $desktopReviewAllowed"
    // 先沿用同步读取，只有精简网格明确要求明细时才消费显式的查询授权。
    val result = withTimeoutOrNull(WEBVIEW_SCRIPT_TIMEOUT_MS) {
        awaitWebViewJavascript(webView, "($extractor)($args, $mobileReviewAllowed)")
    }
        ?.takeIf { it.length <= MAX_CAPTURE_CHARS * 6 }
    if (modernQueryTerm == null || !current() || result == null ||
        runCatching { JSONObject(result).optString("error") }.getOrNull() != "mobile_details_required"
    ) return result to false
    return queryZhengfangModern(webView, extractor, args, modernQueryTerm, current) to true
}

/** 仅轮询本次查询的对象回执。取消导航时清理一次性句柄，旧文档还有自己的硬超时。 */
private suspend fun queryZhengfangModern(
    webView: WebView,
    extractor: String,
    args: String,
    term: String,
    current: () -> Boolean,
): String {
    val key = "__dawnZf_${UUID.randomUUID()}"
    val quotedKey = JSONObject.quote(key)
    val action = JSONObject().put("action", "query").put("key", key).put("term", term)
    val documentUrl = webView.url
    val failure = """{"error":"mobile_query_failed"}"""
    val lookupAttempt = """
        if (window.top !== window || location.origin + location.pathname !== ${JSONObject.quote(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW)}) return null;
        const attempt = document[Symbol.for('dawn.zhengfang.v9.resultRevision')]?.mobileAttempt;
        if (!attempt || window[$quotedKey] !== attempt) return null;
    """.trimIndent()
    return try {
        withTimeoutOrNull(ZHENGFANG_QUERY_TIMEOUT_MS) {
            if (!current()) return@withTimeoutOrNull null
            val ack = awaitWebViewJavascript(webView, "($extractor)($args, true, $action)")
            if (ack != "true") {
                // 同步回执只允许短错误码。课程必须来自已启动查询的一次性异步句柄。
                val error = ack.takeIf { it.length <= 1_024 }
                    ?.let { runCatching { JSONObject(it).optString("error") }.getOrNull() }
                    ?.takeIf { it in ZHENGFANG_ERRORS }
                return@withTimeoutOrNull error?.let { JSONObject().put("error", it).toString() }
            }
            var reply: String? = null
            while (current() && reply == null) {
                val value = awaitWebViewJavascript(webView, """
                    (() => {
                      $lookupAttempt
                      if (!attempt.isCurrent()) {
                        attempt.dispose();
                        return {error: 'entry_mismatch'};
                      }
                      return attempt.result;
                    })()
                """.trimIndent())
                if (value != "null") reply = value else delay(150)
            }
            reply?.takeIf { it.length <= MAX_CAPTURE_CHARS * 6 }
        } ?: failure
    } finally {
        // 片段跳转不更换文档。先排除无关地址，再由页面校验当前文档拥有本次随机句柄。
        if (documentUrl != null && webView.url?.substringBefore('#') == documentUrl.substringBefore('#')) runCatching {
            webView.evaluateJavascript("(() => { $lookupAttempt\n attempt.dispose(); })()", null)
        }
    }
}

/** 复核只读取查询时绑定的学期和页面版本。这个回执不经过课程解码。 */
internal suspend fun matchesZhengfangModernSnapshot(
    webView: WebView,
    term: String,
    revision: String,
    isCurrent: () -> Boolean,
): Boolean = withContext(Dispatchers.Main.immediate) {
    val url = webView.url.orEmpty()
    fun current() = isCurrent() && webView.url == url
    if (zhengfangTarget(url) != TAISHAN_ZHENGFANG_MOBILE_OVERVIEW || !current()) return@withContext false
    val source = zhengfangCaptureSource(webView) ?: return@withContext false
    if (!current()) return@withContext false
    val target = JSONObject.quote(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW)
    val nonce = JSONObject.quote(UUID.randomUUID().toString())
    val reply = withTimeoutOrNull(WEBVIEW_SCRIPT_TIMEOUT_MS) {
        awaitWebViewJavascript(
            webView, """($source)($target, true, $MAX_CAPTURE_CHARS, $nonce, true, false, true, {"action":"check"})""",
        )
    } ?: return@withContext false
    current() && matchesZhengfangSnapshot(reply, term, revision)
}

internal fun matchesZhengfangSnapshot(reply: String, term: String, revision: String): Boolean =
    reply.length <= 1_024 && runCatching {
        val result = JSONObject(reply)
        result.length() == 5 && result.opt("target") == TAISHAN_ZHENGFANG_MOBILE_OVERVIEW &&
            result.opt("mainFrame") == true && result.opt("kind") == "zhengfang_v9_mobile_snapshot" &&
            result.opt("contentTerm") == term && result.opt("revision") == revision
    }.getOrDefault(false)

private fun decodeZhengfangResult(
    envelope: JSONObject,
    target: String,
    desktopReviewAllowed: Boolean,
    mobileReviewAllowed: Boolean,
    queriedModern: Boolean = false,
): ZhengfangMobilePageCapture.Ready {
    if (envelope.opt("target") != target || envelope.opt("mainFrame") != true) {
        throw schoolCaptureError("entry_mismatch")
    }
    val kind = envelope.opt("kind")
    if (queriedModern && kind != "zhengfang_v9_mobile_review") throw schoolCaptureError("entry_mismatch")
    val reviewKind = when (kind) {
        "zhengfang_v9" -> null
        "zhengfang_v9_desktop_review" -> {
            if (!desktopReviewAllowed || !ZHENGFANG_DESKTOP_PATH.matches(URI(target).rawPath)) {
                throw schoolCaptureError("entry_mismatch")
            }
            ZhengfangReviewKind.DESKTOP
        }
        "zhengfang_v9_mobile_review" -> {
            val allowed = if (queriedModern) target == TAISHAN_ZHENGFANG_MOBILE_OVERVIEW
                else mobileReviewAllowed && ZHENGFANG_LEGACY_MOBILE_PATH.matches(URI(target).rawPath)
            if (!allowed) throw schoolCaptureError("entry_mismatch")
            ZhengfangReviewKind.MOBILE
        }
        else -> throw schoolCaptureError("unrecognized_page")
    }
    val term = envelope.opt("contentTerm") as? String ?: throw schoolCaptureError("semester_unverified")
    if (findTimetableTerms(term).singleOrNull() != term) throw schoolCaptureError("semester_unverified")
    val revision = envelope.opt("revision") as? String ?: throw schoolCaptureError("capture_failed")
    if (!ZHENGFANG_REVISION.matches(revision)) throw schoolCaptureError("capture_failed")
    val input = envelope.opt("input") as? String ?: throw schoolCaptureError("unrecognized_page")
    if (input.length > MAX_CAPTURE_CHARS || input.toByteArray(Charsets.UTF_8).size > MAX_CAPTURE_CHARS) {
        throw schoolCaptureError("capture_too_large")
    }
    val rows = runCatching { JSONObject(input).takeIf { it.length() == 1 }?.optJSONArray("kbList") }.getOrNull()
    if (rows == null || rows.length() !in 1..MAX_COURSES) throw schoolCaptureError("unrecognized_page")
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: throw schoolCaptureError("unrecognized_page")
        val day = row.opt("xqj") as? Int
        if (row.length() != 6 || day == null || day !in 1..7 || (row.opt("kcmc") as? String).isNullOrBlank() ||
            !hasStrictNumberList(row.opt("zcd"), MAX_WEEKS) || !hasStrictNumberList(row.opt("jcs"), MAX_SECTIONS) ||
            listOf("kcmc", "xm", "cdmc").any { key ->
                val value = row.opt(key) as? String
                value == null || value.length > 512 || value.any(Char::isISOControl)
            }
        ) throw schoolCaptureError("unrecognized_page")
    }
    return ZhengfangMobilePageCapture.Ready(input, term, revision, reviewKind, queriedModern)
}

/** 限制渲染进程传回的节次和周次，禁止解析器因非法单项而静默略过。 */
private fun hasStrictNumberList(value: Any?, maximum: Int): Boolean {
    if (value !is String || value.length !in 1..(maximum * 3)) return false
    var previous = 0
    for (item in value.split(',')) {
        val next = item.toIntOrNull() ?: return false
        if (next <= previous || next > maximum || item != next.toString()) return false
        previous = next
    }
    return true
}

private fun zhengfangAttention(code: String): ZhengfangMobilePageCapture.NeedsAttention {
    val accepted = code.takeIf { it in ZHENGFANG_ERRORS } ?: "capture_failed"
    val message = when (accepted) {
        "login_required" -> R.string.import_zhengfang_v9_login
        "week_scope_unverified" -> R.string.import_zhengfang_v9_scope
        "course_filter_active" -> R.string.import_zhengfang_v9_filter
        "incomplete_schedule" -> R.string.import_zhengfang_v9_incomplete
        "mobile_details_required" -> R.string.import_zhengfang_v9_mobile_details_required
        "mobile_query_failed" -> R.string.import_zhengfang_v9_mobile_query_failed
        "mobile_grid_mismatch" -> R.string.import_zhengfang_v9_mobile_grid_mismatch
        "desktop_unverified" -> R.string.import_zhengfang_v9_desktop_unverified
        "entry_mismatch" -> R.string.import_zhengfang_v9_origin
        "provider_required" -> R.string.import_zhengfang_v9_provider
        "schedule_pending" -> R.string.import_zhengfang_v9_pending
        "other_schedule" -> R.string.import_zhengfang_v9_other_schedule
        "no_courses" -> R.string.import_zhengfang_v9_empty
        "semester_unverified", "semester_mismatch" -> R.string.import_zhengfang_v9_semester
        else -> R.string.import_zhengfang_v9_unavailable
    }
    return ZhengfangMobilePageCapture.NeedsAttention(accepted, message)
}

/** 同次在主帧内验证目标并采集数据，导航在执行期间变动则丢弃结果。 */
internal suspend fun captureSchoolSchedule(
    webView: WebView,
    adapter: SchoolCatalogAdapter,
    semesterConfirmed: Boolean,
    confirmedTerm: String,
    queryModern: Boolean = false,
    sameNavigation: () -> Boolean = { true },
    staticParser: SchoolCatalogParserRef? = null,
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
    if (adapter.allowsTaishanZhengfangCapture() && zhengfangTarget(startUrl) == target) {
        val (result, queriedModern) = evaluateZhengfangCapture(
            webView, target, desktopAllowed = true,
            desktopReviewAllowed = allowsSchoolZhengfangDesktopReview(adapter, target),
            mobileReviewAllowed = allowsTaishanZhengfangMobileReview(adapter, null, target), current = ::current,
            modernQueryTerm = if (
                queryModern &&
                allowsTaishanZhengfangModernQuery(adapter, null, target) &&
                (confirmedTerm.isEmpty() || findTimetableTerms(confirmedTerm).singleOrNull() == confirmedTerm)
            ) confirmedTerm else null,
        )
        if (!current()) return@withContext Result.failure(schoolCaptureError("entry_mismatch"))
        return@withContext decodeSchoolScheduleCapture(
            adapter, startUrl, startUrl, result.orEmpty(), confirmedTerm, queriedModern, staticParser,
        )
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
    decodeSchoolScheduleCapture(adapter, startUrl, webView.url.orEmpty(), result, confirmedTerm, staticParser = staticParser)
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
    queriedModern: Boolean = false,
    staticParser: SchoolCatalogParserRef? = null,
): Result<SchoolScheduleCapture> = runCatching {
    val target = SchoolCatalogUrls.captureTarget(adapter, startUrl)
        ?: throw schoolCaptureError("entry_mismatch")
    if (startUrl != endUrl) throw schoolCaptureError("entry_mismatch")
    if (result.length > MAX_CAPTURE_CHARS * 6) throw schoolCaptureError("capture_too_large")
    val envelope = runCatching { JSONObject(result) }.getOrElse { throw schoolCaptureError("capture_failed") }
    val error = envelope.optString("error")
    val zhengfang = adapter.allowsTaishanZhengfangCapture() && zhengfangTarget(startUrl) == target
    if (error.isNotEmpty()) {
        if (error == "mobile_details_required" && (!zhengfang || target != TAISHAN_ZHENGFANG_MOBILE_OVERVIEW)) {
            throw schoolCaptureError("entry_mismatch")
        }
        if (zhengfang && error == "not_applicable") throw zhengfangSchoolError("unrecognized_page")
        if (zhengfang && error in ZHENGFANG_ERRORS) throw zhengfangSchoolError(error)
        throw schoolCaptureError(if (error in CAPTURE_ERRORS) error else "capture_failed")
    }
    val captureKind = envelope.opt("kind")
    if (zhengfang || captureKind in ZHENGFANG_CAPTURE_KINDS) {
        if (!zhengfang || captureKind !in ZHENGFANG_CAPTURE_KINDS) {
            throw schoolCaptureError("entry_mismatch")
        }
        val ready = try {
            decodeZhengfangResult(
                envelope, target, allowsSchoolZhengfangDesktopReview(adapter, target),
                allowsTaishanZhengfangMobileReview(adapter, null, target),
                queriedModern && allowsTaishanZhengfangModernQuery(adapter, null, startUrl),
            )
        } catch (failure: SchoolCatalogImportException) {
            throw zhengfangSchoolError(failure.errorCode)
        }
        if (confirmedTerm.isNotEmpty() && ready.contentTerm != confirmedTerm) throw zhengfangSchoolError("semester_mismatch")
        return@runCatching SchoolScheduleCapture(
            adapter, target, ready.input, SchoolScheduleCapture.Kind.ZHENGFANG_V9, ready.contentTerm, ready.revision,
            reviewKind = ready.reviewKind,
            queriedModern = ready.queriedModern,
            staticParser = staticParser?.takeIf { it.captureKind == SchoolCatalogCaptureKind.ZHENGFANG_V9 },
        )
    }
    if (envelope.optString("target") != target || envelope.opt("mainFrame") != true) {
        throw schoolCaptureError("entry_mismatch")
    }
    val contentTerm = envelope.opt("contentTerm") as? String ?: throw schoolCaptureError("semester_unverified")
    if (findTimetableTerms(contentTerm).singleOrNull() != contentTerm) throw schoolCaptureError("semester_unverified")
    if (confirmedTerm.isNotEmpty() && contentTerm != confirmedTerm) throw schoolCaptureError("semester_mismatch")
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
    val parser = staticParser?.takeIf {
        kind == SchoolScheduleCapture.Kind.QIANGZHI_GRID_JSON && it.captureKind == SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON
    }
    if (adapter.requiredStaticParser?.let { it != parser } == true) throw schoolCaptureError("script_untrusted")
    val input = envelope.opt("input") as? String ?: throw schoolCaptureError("unrecognized_page")
    if (input.isBlank()) throw schoolCaptureError("no_courses")
    if (input.length > MAX_CAPTURE_CHARS) throw schoolCaptureError("capture_too_large")
    if (kind == SchoolScheduleCapture.Kind.PILOT_JSON) {
        val projected = runCatching { JSONObject(input) }.getOrElse { throw schoolCaptureError("unrecognized_page") }
        if (projected.opt("term") != contentTerm) throw schoolCaptureError("semester_mismatch")
    }
    SchoolScheduleCapture(adapter, target, input, kind, contentTerm, staticParser = parser)
}

private const val MAX_CAPTURE_CHARS = 250_000
/** 在目录已核准的目标上，仅为泰山官网的精确电脑版路由启用网格复核。 */
private fun allowsSchoolZhengfangDesktopReview(adapter: SchoolCatalogAdapter, target: String): Boolean =
    adapter.allowsTaishanZhengfangCapture() && SchoolCatalogUrls.httpsOrigin(target) == TAISHAN_ZHENGFANG_ORIGIN &&
        ZHENGFANG_DESKTOP_PATH.matches(URI(target).rawPath)

private val ZHENGFANG_CAPTURE_KINDS = setOf("zhengfang_v9", "zhengfang_v9_desktop_review", "zhengfang_v9_mobile_review")
private val ZHENGFANG_LEGACY_MOBILE_PATH = Regex("/(?:jwglxt/)?kbcx/xskbcxMobile_cxXskbcxIndex\\.html", RegexOption.IGNORE_CASE)
private val ZHENGFANG_REVISION = Regex("[0-9a-f-]{36}:[0-9]{1,16}")
private val CAPTURE_ERRORS = setOf(
    "entry_mismatch", "semester_unverified", "semester_mismatch", "unrecognized_page", "capture_too_large", "no_courses",
)
private val ZHENGFANG_ERRORS = CAPTURE_ERRORS + setOf(
    "schedule_pending", "week_scope_unverified", "login_required", "course_filter_active", "desktop_unverified",
    "other_schedule", "incomplete_schedule", "provider_required", "mobile_details_required",
    "mobile_query_failed", "mobile_grid_mismatch",
)

private fun zhengfangSchoolError(code: String) = schoolCaptureError(when (code) {
    "semester_unverified", "semester_mismatch", "unrecognized_page", "capture_failed" -> "zhengfang_$code"
    else -> code
})
