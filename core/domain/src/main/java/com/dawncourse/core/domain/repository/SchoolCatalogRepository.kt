package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.SchoolCatalogSnapshot

/** 校验并读取校方入口目录。先读本地，界面可独立发起可取消的显式刷新。 */
interface SchoolCatalogRepository {
    suspend fun getCatalog(refresh: Boolean = false): Result<SchoolCatalogSnapshot>
}
