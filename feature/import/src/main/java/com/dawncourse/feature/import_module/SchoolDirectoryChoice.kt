package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.dawncourse.feature.import_module.catalog.SchoolCapturePolicy
import com.dawncourse.feature.import_module.catalog.PilotCapturePolicy
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider

/** 旧版目录有明确采集源时可继续打开；新版待验证条目只显示证据。 */
internal fun canOpenSchoolAdapter(adapter: SchoolCatalogAdapter, version: Int): Boolean =
    SchoolCapturePolicy.canOpen(adapter) &&
        (version == 1 || adapter.status in setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED)) &&
        adapter.captureOrigins.isNotEmpty()

/** 需要专用发布脚本的旧试点在内置解析器可用前仅展示目录信息。 */
internal fun canOpenSchoolAdapter(adapter: SchoolCatalogAdapter, snapshot: SchoolCatalogSnapshot): Boolean =
    canOpenSchoolAdapter(adapter, snapshot.version) && !PilotCapturePolicy.requiresRecipe(adapter)

/** 以最新目录中的完整适配身份判定签名入口是否仍可用。 */
internal fun SchoolCatalogSnapshot.authorizesSchoolAdapter(adapter: SchoolCatalogAdapter): Boolean =
    adapters.firstOrNull { it.id == adapter.id } == adapter && canOpenSchoolAdapter(adapter, this)

/** 刷新后的撤回或替换只结束当前依赖静态脚本的网页会话。 */
internal fun ImportUiState.withRefreshedSchoolDirectory(
    catalog: Result<SchoolCatalogSnapshot>,
    recentIds: List<String>,
): ImportUiState {
    val latest = catalog.getOrNull()
    val refresh = copy(
        schoolCatalog = latest ?: schoolCatalog,
        recentSchoolIds = recentIds,
        schoolDirectoryUnavailable = catalog.isFailure,
        schoolDirectoryLoading = false,
    )
    val adapter = webSchoolAdapter ?: return refresh
    return refresh.closeRevokedSchoolSession(adapter, latest, ownsSession = true)
}

/** 复用选校动作，旧浏览器的迟到回执不能关闭后来打开的会话。 */
internal fun ImportUiState.closeRevokedSchoolSession(
    adapter: SchoolCatalogAdapter,
    latest: SchoolCatalogSnapshot?,
    ownsSession: Boolean,
): ImportUiState {
    if (!ownsSession || step != ImportStep.WebView || webSchoolAdapter != adapter || adapter.requiredStaticParser == null ||
        latest?.authorizesSchoolAdapter(adapter) == true
    ) return this
    return copy(
        step = ImportStep.Input,
        webUrl = "",
        webSchoolAdapter = null,
        schoolCatalog = latest,
        reopenSchoolDirectory = true,
        isLoading = false,
        resultText = "学校入口已变更，请重新选择学校",
    )
}

/** 目录文件选项固定到当前应用已有的离线提供方。 */
internal fun canImportSchoolFile(adapter: SchoolCatalogAdapter): Boolean =
    adapter.mode == SchoolCatalogMode.FILE &&
        adapter.status in setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED) &&
        timetableProvider(adapter.provider) != null

internal fun timetableProvider(provider: String): TimetableHtmlProvider? =
    when (ScriptSchoolContext.normalizeSystemType(provider)) {
        "ZF" -> TimetableHtmlProvider.ZHENGFANG
        "QIANGZHI" -> TimetableHtmlProvider.QIANGZHI
        "KINGOSOFT" -> TimetableHtmlProvider.KINGOSOFT
        else -> null
    }
