package com.dawncourse.core.data.local

import androidx.sqlite.db.SupportSQLiteDatabase

// NETWORK_FAILED 还可能被 Worker 安排重试，所以解绑时也须关闭。
private const val OPEN_STATES = "('QUEUED', 'FETCHING', 'PARSING', 'VALIDATING', 'DIFFING', 'COMMITTING', " +
    "'NOTIFYING', 'CONFLICT_PENDING', 'NEEDS_AUTHENTICATION', 'NEEDS_CAMPUS_NETWORK', 'NETWORK_FAILED', 'RETRY_SCHEDULED')"

/** 保留历史统计，只清除用户授权相关的引用、课程审阅和执行权。 */
internal const val INVALIDATE_EDU_SYNC_AUTHORIZATION =
    "UPDATE edu_sync_runs SET " +
        "invalidation = CASE WHEN state IN $OPEN_STATES THEN 'AUTHORIZATION_CHANGED' ELSE invalidation END, " +
        "updatedAt = CASE WHEN state IN $OPEN_STATES THEN MAX(updatedAt, CAST(strftime('%s', 'now') AS INTEGER) * 1000) " +
        "ELSE updatedAt END, state = CASE WHEN state IN $OPEN_STATES THEN 'VALIDATION_FAILED' ELSE state END, " +
        "credentialGeneration = NULL, remoteTermKey = NULL, reviewJson = NULL"

/** 显式解绑、级联删除和备份替换共用同一个 Room 事务内的清理路径。 */
internal fun installEduSyncBindingCleanup(db: SupportSQLiteDatabase) {
    db.execSQL("""
        CREATE TRIGGER edu_sync_binding_cleanup AFTER DELETE ON sync_source_bindings
        BEGIN
            $INVALIDATE_EDU_SYNC_AUTHORIZATION WHERE sourceBindingId = OLD.sourceBindingId;
        END
    """.trimIndent())
}
