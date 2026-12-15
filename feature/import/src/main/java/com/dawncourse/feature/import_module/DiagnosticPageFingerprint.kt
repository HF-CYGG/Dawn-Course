package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.PageFingerprint
import java.net.URI
import org.jsoup.Jsoup

/** 只保留解析分类所需的固定路由片段。未知段统一匿名，矩阵参数、查询与片段均不参与。 */
internal fun diagnosticPathPattern(sourceUrl: String): String? {
    val uri = runCatching { URI(sourceUrl) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("https", "http") || uri.host.isNullOrBlank()) return null
    val path = uri.rawPath?.takeIf { it.startsWith("/") } ?: return null
    return path.split('/').drop(1).take(12).joinToString("/", prefix = "/") { segment ->
        val route = segment.substringBefore(';').lowercase()
        when {
            route.isEmpty() -> ""
            route in fixedRoutes -> route
            else -> "*"
        }
    }
}

/** 即使没有正文授权，也可按固定标签序列、表格形状和关键词布尔值归类。 */
internal fun buildDiagnosticPageFingerprint(raw: String, origin: String?, pathPattern: String?): PageFingerprint {
    val document = Jsoup.parse(raw.take(64_000))
    val body = document.body()
    val tables = body.select("table").take(4)
    val shape = tables.takeIf { it.isNotEmpty() }?.joinToString(";") { table ->
        "rows=${table.select("tr").size},cells=${table.select("td,th").size}"
    }
    val structure = body.getAllElements().asSequence().map { it.normalName() }
        .filter { it in structureTags }.take(300).joinToString(">")
    val signals = "${pathPattern.orEmpty()}\n${body.html()}".lowercase()
    return PageFingerprint(
        host = origin?.let { URI(it).host },
        pathPattern = pathPattern,
        titleHash = null,
        bodyTextHash = null,
        htmlStructureHash = structure.takeIf { it.isNotBlank() }?.let(::diagnosticSha256),
        tableShape = shape,
        formActionHash = null,
        hasCaptcha = listOf("captcha", "checkcode", "verifycode").any(signals::contains),
        hasLoginKeyword = listOf("login", "password", "signin").any(signals::contains),
        hasCourseKeyword = listOf("schedule", "timetable", "kbtable", "课表").any(signals::contains)
    )
}

private val fixedRoutes = setOf(
    "jsxsd", "jwglxt", "eams", "eams5-student", "eams-ui", "jwweb", "authserver", "cas",
    "student", "courseselect", "timetable", "schedule", "kb", "kbdy", "xskb", "kbcx",
    "xskbcx_cxxskbcxindex.html", "index_initmenu.html", "kbxx_jsxsd", "xskb_list.do",
    "logintoxk", "verifycode.servlet", "homeext.action", "logon.action", "loginaction.do",
    "j_spring_security_check", "login", "signin"
)
private val structureTags = setOf(
    "form", "input", "select", "textarea", "button", "iframe", "div", "p", "label",
    "table", "thead", "tbody", "tfoot", "tr", "td", "th"
)
