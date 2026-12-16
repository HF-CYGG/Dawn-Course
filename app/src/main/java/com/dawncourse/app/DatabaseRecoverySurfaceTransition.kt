package com.dawncourse.app

/** Recovery/Blocked 先尝试撤下两处系统表面，再等待可能阻塞的快照物理删除。 */
internal object DatabaseRecoverySurfaceTransition {
    suspend fun execute(
        publishSafeSystemSurface: () -> Unit,
        clearCourseStatus: suspend () -> Unit,
        invalidateSnapshot: suspend () -> Unit,
    ) {
        try {
            publishSafeSystemSurface()
        } finally {
            try {
                clearCourseStatus()
            } finally {
                invalidateSnapshot()
            }
        }
    }
}
