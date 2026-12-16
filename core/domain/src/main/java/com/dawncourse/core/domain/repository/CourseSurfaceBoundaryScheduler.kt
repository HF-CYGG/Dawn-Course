package com.dawncourse.core.domain.repository

/** 共享唤醒下的两个独立展示用途。 */
enum class CourseSurface { WIDGET, STATUS_NOTIFICATION }

/** 展示面提交自身下一次刷新时间；传 null 只撤销该用途。 */
interface CourseSurfaceBoundaryScheduler {
    suspend fun setBoundary(surface: CourseSurface, nextAtMillis: Long?)
}
