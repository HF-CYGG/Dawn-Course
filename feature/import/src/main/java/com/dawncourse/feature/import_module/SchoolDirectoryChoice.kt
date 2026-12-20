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
