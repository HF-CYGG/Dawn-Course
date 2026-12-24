package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduSignalKind
import com.dawncourse.feature.import_module.engine.WebViewEduFingerprintProbe
import kotlinx.coroutines.delay
import org.json.JSONArray
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.time.TimeSource

/** 地址栏下的浏览提示，与导入模式和采集授权独立。 */
internal enum class WebImportPageHint(val message: Int) {
    LOGIN(R.string.import_web_page_hint_login),
    HOME(R.string.import_web_page_hint_home),
    GRADES(R.string.import_web_page_hint_grades),
    EXAMS(R.string.import_web_page_hint_exams),
    EMPTY(R.string.import_web_page_hint_empty),
    ZHENGFANG_PENDING(R.string.import_zhengfang_v9_pending),
    UNKNOWN(R.string.import_web_page_hint_unknown),
}

/** 只允许地址栏提交启动会话，出错后必须等下一次真正导航。 */
internal class WebImportHintSession {
    private enum class Document { AWAITING_START, LOADING, VISIBLE, FAILED }

    private var enabled = false
    private var document = Document.AWAITING_START
    private var documentAddress: String? = null
    private var finished = false
    private var currentRequest: Any? = null

    val hasFailed: Boolean get() = document == Document.FAILED

    fun submitAddress(url: String, sameDocument: Boolean = false) {
        enabled = true
        if (sameDocument) cancel() else awaitNavigation(url)
    }

    fun awaitNavigation(url: String? = null) = trackNavigation(url, Document.AWAITING_START)

    /** 只在 WebView 接受了主帧重定向时换成新的目标。响应可能先于后续开始回调。 */
    fun redirectNavigation(url: String) = trackNavigation(url, Document.LOADING)

    fun startNavigation(url: String?) {
        // 部分 WebView 先回报 HTTP 错误，随后才为错误文档发出开始回调。
        if (hasFailed && !finished && matchesMainDocument(url)) return
        trackNavigation(url, Document.LOADING)
    }

    private fun trackNavigation(url: String?, phase: Document) {
        documentAddress = mainDocumentAddress(url)
        document = phase
        finished = false
        cancel()
    }

    fun failNavigation(url: String): Boolean {
        if (!matchesMainDocument(url)) return false
        document = Document.FAILED
        cancel()
        return true
    }

    /** 重复的可见回调不重启探针。 */
    fun commitVisible(url: String): Boolean {
        if (document != Document.LOADING || !matchesMainDocument(url)) return false
        document = Document.VISIBLE
        return true
    }

    /** 一次主文档加载只接受一个匹配的结束回调。 */
    fun finishNavigation(url: String): Boolean {
        if (document == Document.AWAITING_START || finished || !matchesMainDocument(url)) return false
        finished = true
        return true
    }

    private fun matchesMainDocument(url: String?): Boolean =
        documentAddress != null && documentAddress == mainDocumentAddress(url)

    /** fragment 不进入网络请求。保留路径和查询，统一浏览器可能补上的根路径及默认端口。 */
    private fun mainDocumentAddress(url: String?): String? {
        val address = url?.substringBefore('#')?.takeIf(String::isNotBlank) ?: return null
        val uri = try {
            URI(address)
        } catch (_: URISyntaxException) {
            return address
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return address
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return address
        if ((scheme != "http" && scheme != "https") || uri.rawUserInfo != null) return address
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port == -1 || uri.port == defaultPort) "" else ":${uri.port}"
        val path = uri.rawPath.ifEmpty { "/" }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "$scheme://$host$port$path$query"
    }

    fun newRequest(): Any? {
        if (!enabled || document != Document.VISIBLE) return null
        return Any().also { currentRequest = it }
    }

    fun isCurrent(request: Any): Boolean = currentRequest === request

    fun cancel() {
        currentRequest = null
    }
}

/** DOM 脚本回执是单个十进制位掩码，每一位对应 APK 中的固定证据。 */
internal object WebImportHintProbe {
    const val ASSET = "web-import-page-hint.js"
    // 同一触发窗口先去抖，后续按固定偏移覆盖 3 秒 AJAX，不累加上轮求值时间。
    private val sampleOffsetsMillis = longArrayOf(250L, 1_250L, 3_750L, 6_250L)

    private const val TIMETABLE = 1
    private const val LOGIN = 2
    private const val HOME = 4
    private const val GRADES = 8
    private const val EXAMS = 16
    private const val EMPTY = 32
    private const val INCOMPLETE = 64
    private const val ZHENGFANG_PENDING = 128
    private val allEvidence = TIMETABLE or LOGIN or HOME or GRADES or EXAMS or EMPTY or INCOMPLETE or ZHENGFANG_PENDING

    // 只借用随包的路由和表格标志，分类结果不会参与系统指纹。
    private val gridIds = setOf("zf.kbgrid", "zf.table1", "zf.kblist", "qiangzhi.kbtable", "kingosoft.pagerept")
    private val courseIds = setOf("zf.timetable_con", "qiangzhi.kbcontent", "qiangzhi.kbcontent1")
    private val routeIds = setOf(
        "zf.xskbcx_index", "zf.xskbcx_aspx", "zf.cx_xskb", "qiangzhi.xskb_list_do",
        "qiangzhi.kbcx_azc", "kingosoft.kbfb_classsel",
    )

    fun script(source: String): String {
        fun values(kind: EduSignalKind, ids: Set<String>) =
            JSONArray(EduFingerprintV1.probes.filter { it.kind == kind && it.id in ids }.map { it.value })
        val grids = values(EduSignalKind.SELECTOR, gridIds)
        val routes = values(EduSignalKind.ROUTE, routeIds)
        val courseBlocks = values(EduSignalKind.SELECTOR, courseIds)
        return "(function () { ${WebViewEduFingerprintProbe.inspectRoute}\n" +
            "return ($source)(inspectRoute, $grids, $routes, $courseBlocks); })()"
    }

    /** null 表示已看见课程。缺失、超时或意外回执统一归入不确定。 */
    fun classify(raw: String?): WebImportPageHint? {
        val evidence = raw?.takeIf { it.length in 1..3 && it.all { char -> char in '0'..'9' } }
            ?.toIntOrNull()?.takeIf { it in 0..allEvidence } ?: return WebImportPageHint.UNKNOWN
        if (evidence and TIMETABLE != 0) return null
        if (evidence and LOGIN != 0) return WebImportPageHint.LOGIN
        if (evidence and ZHENGFANG_PENDING != 0) return WebImportPageHint.ZHENGFANG_PENDING
        return when (evidence) {
            HOME -> WebImportPageHint.HOME
            GRADES -> WebImportPageHint.GRADES
            EXAMS -> WebImportPageHint.EXAMS
            EMPTY -> WebImportPageHint.EMPTY
            else -> WebImportPageHint.UNKNOWN
        }
    }

    /** 每个触发窗口最多四次观察。同址切换可能先显示旧课程，仍按时复检。 */
    suspend fun check(
        current: () -> Boolean,
        sample: suspend () -> String?,
        show: (WebImportPageHint?) -> Unit,
    ) {
        val started = TimeSource.Monotonic.markNow()
        var hasDisplayed = false
        var displayed: WebImportPageHint? = null
        for ((index, offset) in sampleOffsetsMillis.withIndex()) {
            delay((offset - started.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L))
            if (!current()) return
            val raw = sample()
            if (!current()) return
            val hint = classify(raw)
            if (hasDisplayed && hint == displayed) continue
            if (hint == WebImportPageHint.UNKNOWN && index == 0) continue
            // 软超时没有提供新证据，保留本轮已经显示的提示。
            if (raw == null && hasDisplayed) continue
            show(hint)
            displayed = hint
            hasDisplayed = true
        }
    }
}
