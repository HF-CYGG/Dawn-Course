package com.dawncourse.core.domain.repository

/** 读取 APK 内置教务脚本。找不到资产时返回空串，由当前导入或同步步骤处理。 */
interface ScriptSyncRepository {
    suspend fun getScript(scriptName: String, category: String = "js"): String
}

/** 旧版发布协议的数据形状，仅供既有离线协议代码读取。 */
data class ScriptFetchResult(
    val content: String,
    val fromCloud: Boolean,
    val source: String,
    val releaseId: String = "",
    val scriptKey: String = "",
    val scopeKind: String = "global",
    val scopeId: String = "",
    val schoolSystemType: String = "UNKNOWN",
    val version: Int = 0,
    val pendingActivation: Boolean = false,
    val dependencyContents: List<String> = emptyList(),
    /** 已验证的实际脚本文本摘要，内置脚本没有远端发布身份。 */
    val sha256: String = "",
    /** 本次选定脚本时的发布周期，续暖或上报时不重新读取。 */
    val publicationId: String? = null,
)
