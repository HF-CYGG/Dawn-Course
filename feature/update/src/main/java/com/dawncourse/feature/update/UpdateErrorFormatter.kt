/**
 * 文件说明：统一整理更新检查失败时的复制错误信息。
 * 目标是在保留用户可理解摘要的同时，补充主备地址、底层异常类型、
 * HTTP/TLS/JSON 等诊断线索，方便定位独立更新服务器的兼容问题。
 */
package com.dawncourse.feature.update

/**
 * 单个更新检查节点的失败明细。
 *
 * @property endpointLabel 节点名称，例如主地址/备用地址
 * @property endpointUrl 实际访问的版本文件地址
 * @property stage 失败阶段，例如 request/http/json
 * @property detail 面向开发者的简短失败描述
 */
data class UpdateEndpointRequestException(
    val endpointLabel: String,
    val endpointUrl: String,
    val stage: String,
    val detail: String,
    override val cause: Throwable? = null,
    val httpStatus: Int? = null,
) : Exception(detail, cause)

/** 受控的静态更新节点与原因白名单，避免任意字符串进入诊断展示。 */
private val trustedStaticNodes = setOf("CNB 镜像", "GitCode 镜像", "GitHub 镜像", "静态镜像")
private val trustedStaticReasons = setOf(
    "连接或读取超时", "域名解析", "TLS 连接", "网络读写", "响应为空", "响应超限",
    "签名或格式校验", "清单已过期", "版本不一致或回退", "本地缓存不可用", "未知异常",
)

/** 供用户复制的诊断只使用固定节点名、阶段和结构化 HTTP 状态。 */
internal fun safeUpdateCheckDiagnostic(failure: Throwable): String {
    val details = (failure as? UpdateRepository.UpdateCheckException)?.debugDetails.orEmpty()
    if (details.isEmpty()) return "检查更新 · ${safeUpdateFailureCategory(failure.cause ?: failure)}"
    val lines = details.map { detail ->
        val node = when (detail.endpointLabel) {
            "Dawn Server Dynamic", "Dawn Server", "GitHub Raw", "GitHub API", "jsDelivr CDN" ->
                detail.endpointLabel
            in trustedStaticNodes -> detail.endpointLabel
            else -> "更新节点"
        }
        val safeReason = detail.detail.takeIf { it in trustedStaticReasons } ?: "未知异常"
        val httpCode = detail.httpStatus?.takeIf { it in 100..599 }
        val category = when (detail.stage) {
            "http" -> httpCode?.let { "HTTP $it" } ?: "HTTP 响应"
            "redirect" -> "来源校验"
            "validation" -> "元数据校验"
            "static_manifest_http" -> httpCode?.let { "清单请求 HTTP $it" } ?: "清单请求 HTTP 响应"
            "static_object_http" -> httpCode?.let { "资源对象 HTTP $it" } ?: "资源对象 HTTP 响应"
            "static_manifest_fetch" -> "清单请求 · $safeReason"
            "static_manifest_verify" -> "清单校验 · $safeReason"
            "static_manifest_expired" -> "清单已过期"
            "static_object_fetch" -> "资源对象 · $safeReason"
            "static_release_verify" -> "发布校验 · $safeReason"
            "static_cache" -> "本地缓存不可用"
            else -> safeUpdateFailureCategory(detail.cause ?: detail)
        }
        "$node · $category"
    }
    val summary = buildStaticSummaryLine(details)
    return if (summary != null) (lines + summary).joinToString("\n") else lines.joinToString("\n")
}

/** 仅对静态更新源诊断追加一条受控中文结论，帮助用户快速判断根因。 */
private fun buildStaticSummaryLine(details: List<UpdateEndpointRequestException>): String? {
    val staticDetails = details.filter { it.stage.startsWith("static_") }
    if (staticDetails.isEmpty()) return null
    return when {
        staticDetails.all { it.stage == "static_manifest_http" && it.httpStatus == 404 } ->
            "结论：更新源尚未发布可用清单（HTTP 404）"
        staticDetails.any { it.stage == "static_cache" } ->
            "结论：本地更新缓存异常，可清理应用缓存后重试"
        staticDetails.all { it.detail == "TLS 连接" } ->
            "结论：HTTPS/TLS 握手异常，请检查系统时间或网络环境"
        staticDetails.all { it.detail in setOf("连接或读取超时", "域名解析", "网络读写") } ->
            "结论：网络连接异常，请检查网络或代理设置"
        staticDetails.any {
            it.stage in setOf("static_manifest_verify", "static_manifest_expired", "static_release_verify")
        } -> "结论：签名或清单校验未通过，请稍后重试或检查系统时间"
        else -> "结论：当前所有更新镜像均暂不可用，请稍后重试"
    }
}

/** 仅映射可信异常类型与下载器内部生成的状态。 */
internal fun safeUpdateFailureCategory(failure: Throwable): String = when (failure) {
    is UpdatePackageException -> failure.diagnosticLog ?: "下载或校验"
    is javax.net.ssl.SSLException -> "TLS 连接"
    is java.net.SocketTimeoutException -> "连接或读取超时"
    is java.net.UnknownHostException -> "域名解析"
    is com.google.gson.JsonParseException -> "元数据解析"
    is java.io.IOException -> "网络或文件读写"
    else -> "更新请求"
}

/**
 * 格式化更新检查错误信息，用于弹窗展示与一键复制。
 */
fun formatUpdateErrorMessage(throwable: Throwable): String {
    val updateException = throwable as? UpdateRepository.UpdateCheckException
    val userMessage = updateException?.userMessage?.ifBlank { throwable.message.orEmpty() }
        ?: throwable.message.orEmpty()
    val details = buildList<UpdateEndpointRequestException> {
        addAll(updateException?.debugDetails.orEmpty())
        val cause = throwable.cause
        if (cause is UpdateEndpointRequestException && !any { existing ->
                existing.endpointLabel == cause.endpointLabel && existing.detail == cause.detail
            }
        ) {
            add(cause)
        }
        throwable.suppressed.forEach { suppressed ->
            if (suppressed is UpdateEndpointRequestException && !any { existing ->
                    existing.endpointLabel == suppressed.endpointLabel && existing.detail == suppressed.detail
                }
            ) {
                add(suppressed)
            }
        }
    }
    val lines = mutableListOf<String>()
    lines += "检查更新失败：${userMessage.ifBlank { "未知错误" }}"
    if (details.isNotEmpty()) {
        lines += ""
        lines += "【节点诊断】"
        details.forEach { detail ->
            val exceptionName = detail.cause?.javaClass?.simpleName ?: detail.javaClass.simpleName
            lines += "- ${detail.endpointLabel}：${detail.endpointUrl}"
            lines += "  阶段：${detail.stage}"
            lines += "  异常：$exceptionName"
            lines += "  详情：${detail.detail}"
        }
    }
    val hint = buildUpdateErrorHint(details, throwable)
    if (hint.isNotBlank()) {
        lines += ""
        lines += "【诊断提示】"
        lines += hint
    }
    return lines.joinToString("\n")
}

/**
 * 生成更贴近真实根因的诊断提示。
 */
private fun buildUpdateErrorHint(
    details: List<UpdateEndpointRequestException>,
    throwable: Throwable
): String {
    val haystack = buildString {
        append(throwable.message.orEmpty())
        append('\n')
        append(throwable.cause?.message.orEmpty())
        details.forEach { detail ->
            append('\n')
            append(detail.detail)
            append('\n')
            append(detail.cause?.message.orEmpty())
        }
    }.lowercase()
    return when {
        haystack.contains("ssl") || haystack.contains("tls") || haystack.contains("handshake") -> {
            "检测到 TLS/SSL 握手异常，请优先检查服务器证书链、TLS 配置，或是否把 HTTPS 请求发到了纯 HTTP 端口。"
        }
        haystack.contains("json") || haystack.contains("expected") || haystack.contains("malformed") -> {
            "检测到版本文件解析异常，请检查 version.json 字段名、字段类型或返回内容是否为合法 JSON。"
        }
        haystack.contains("http") -> {
            "检测到 HTTP 响应异常，请检查版本文件地址、反向代理状态与服务端返回码。"
        }
        else -> {
            "请结合上方节点诊断信息，分别核对主备地址的网络连通性、协议配置与返回内容。"
        }
    }
}
