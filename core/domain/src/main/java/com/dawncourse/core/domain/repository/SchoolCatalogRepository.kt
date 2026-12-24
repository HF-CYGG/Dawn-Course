package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser

/** 校验并读取校方入口目录。先读本地，界面可独立发起可取消的显式刷新。 */
interface SchoolCatalogRepository {
    suspend fun getCatalog(refresh: Boolean = false): Result<SchoolCatalogSnapshot>

    /** 获取当前入口的脚本引用，无需请求脚本对象。 */
    suspend fun staticParserReference(adapter: SchoolCatalogAdapter, kind: SchoolCatalogCaptureKind): SchoolCatalogParserRef? = null

    /** 仅为当前目录中的确切入口读取已绑定的脚本对象，缺失或失效返回 `null`。 */
    suspend fun readStaticParser(adapter: SchoolCatalogAdapter, reference: SchoolCatalogParserRef): SchoolCatalogStaticParser? = null

    /** 从当前已提交目录复核脚本的修订、适配器和对象引用，避免旧结果进入预览。 */
    suspend fun isStaticParserCurrent(adapter: SchoolCatalogAdapter, reference: SchoolCatalogParserRef): Boolean =
        staticParserReference(adapter, reference.captureKind) == reference
}
