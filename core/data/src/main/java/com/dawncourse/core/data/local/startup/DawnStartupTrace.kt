package com.dawncourse.core.data.local.startup

import android.os.Trace
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** Dawn 冷启动关键路径的系统 Trace；任何业务异常都必须闭合对应 section。 */
object DawnStartupTrace {
    internal const val SNAPSHOT_READ = "Dawn#StartupSnapshotRead"
    internal const val DATABASE_READY = "Dawn#StartupDatabaseReady"
    const val SNAPSHOT_PROJECTION = "Dawn#StartupSnapshotProjection"
    const val LIVE_AGGREGATE = "Dawn#StartupLiveAggregate"
    const val LIVE_PROJECTION = "Dawn#StartupLiveProjection"
    internal const val COURSES_QUERY = "Dawn#StartupCoursesQuery"
    internal const val COURSES_QUERY_FIRST_RESULT = "Dawn#StartupCoursesQueryFirstResult"
    const val FILE_LOCK = "Dawn#FileLock"
    const val RECOVERY_CHECK = "Dawn#RecoveryCheck"
    const val KEYSTORE_UNSEAL = "Dawn#KeystoreUnseal"
    const val LOAD_LIBRARY = "Dawn#LoadLibrary"
    const val ROOM_BUILD = "Dawn#RoomBuild"
    const val KDF_AND_FIRST_OPEN = "Dawn#KdfAndFirstOpen"
    const val INTEGRITY_CHECK = "Dawn#IntegrityCheck"
    const val CIPHER_INTEGRITY_CHECK = "Dawn#CipherIntegrityCheck"
    const val GET_FIRST_PROFILE = "Dawn#GetFirstProfile"
    const val RESOLVE_PROFILE_SELECTION = "Dawn#ResolveProfileSelection"

    private val nextAsyncCookie = AtomicInteger(1)
    private val coursesQueryEndLock = Any()

    /** 使用 finally 保证 beginSection/endSection 在所有异常路径配对。 */
    inline fun <T> section(label: String, block: () -> T): T = section(
        label = label,
        beginSection = Trace::beginSection,
        endSection = Trace::endSection,
        block = block,
    )

    /** 供 JVM 测试替换平台 Trace 回调，验证标签与异常路径配对。 */
    @PublishedApi
    internal inline fun <T> section(
        label: String,
        beginSection: (String) -> Unit,
        endSection: () -> Unit,
        block: () -> T,
    ): T {
        val started = runCatching {
            beginSection(label)
        }.isSuccess
        return try {
            block()
        } finally {
            // Trace 平台不可用不能影响启动决策；只有成功 begin 的 section 才允许结束。
            if (started) runCatching { endSection() }
        }
    }

    /**
     * 协程路径使用异步 Trace，允许 begin/end 分别发生在不同线程。
     * API 26-28 不存在异步 Trace API，保留业务块执行且不产生追踪调用。
     */
    suspend fun <T> asyncSection(label: String, block: suspend () -> T): T {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return block()
        return asyncSection(
            label = label,
            cookie = nextAsyncCookie.getAndIncrement(),
            sdkInt = android.os.Build.VERSION.SDK_INT,
            beginAsyncSection = Api29Trace::beginAsyncSection,
            endAsyncSection = Api29Trace::endAsyncSection,
            block = block,
        )
    }

    /** 供 JVM 测试验证 cookie 配对、低版本降级和异常隔离。 */
    @PublishedApi
    internal suspend fun <T> asyncSection(
        label: String,
        cookie: Int,
        sdkInt: Int,
        beginAsyncSection: (String, Int) -> Unit,
        endAsyncSection: (String, Int) -> Unit,
        block: suspend () -> T,
    ): T {
        if (sdkInt < android.os.Build.VERSION_CODES.Q) return block()
        val started = runCatching {
            beginAsyncSection(label, cookie)
        }.isSuccess
        return try {
            block()
        } finally {
            if (started) runCatching { endAsyncSection(label, cookie) }
        }
    }

    /**
     * 从订阅活动学期的课程 Flow 开始，量到同一订阅的第一个结果。后续变更继续走原订阅。
     * 有效区段的异步结束时间必须落在同进程的 [COURSES_QUERY_FIRST_RESULT] 同步区段内。
     */
    fun <T> coursesQuery(query: () -> Flow<T>): Flow<T> = flow {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
            !runCatching { Trace.isEnabled() }.getOrDefault(false)
        ) {
            emitAll(query())
        } else {
            emitAll(coursesQuery(
                query = query,
                cookie = nextAsyncCookie.getAndIncrement(),
                beginAsyncSection = Api29Trace::beginAsyncSection,
                endAsyncSection = Api29Trace::endAsyncSection,
                firstResultSection = { end -> section(COURSES_QUERY_FIRST_RESULT, block = end) },
            ))
        }
    }

    /** 供 JVM 测试替换 Trace 事件，验证首条结果、失败和取消的收口。 */
    internal fun <T> coursesQuery(
        query: () -> Flow<T>,
        cookie: Int,
        beginAsyncSection: (String, Int) -> Unit,
        endAsyncSection: (String, Int) -> Unit,
        firstResultSection: (() -> Unit) -> Unit,
    ): Flow<T> = flow {
        var tracing = runCatching { beginAsyncSection(COURSES_QUERY, cookie) }.isSuccess
        fun finish(firstResult: Boolean) {
            if (!tracing) return
            tracing = false
            // 只串行化 Trace 结束事件，确保一个首结果标记不会包含另一订阅的取消或失败。
            synchronized(coursesQueryEndLock) {
                val end: () -> Unit = {
                    runCatching { endAsyncSection(COURSES_QUERY, cookie) }
                }
                if (firstResult) firstResultSection(end) else end()
            }
        }

        try {
            query().collect { courses ->
                if (tracing) {
                    currentCoroutineContext().ensureActive()
                    finish(firstResult = true)
                }
                emit(courses)
            }
        } finally {
            finish(firstResult = false)
        }
    }

    /** 独立 API 29 调用点，避免 API 26-28 触达异步 Trace 方法。 */
    @RequiresApi(android.os.Build.VERSION_CODES.Q)
    private object Api29Trace {
        fun beginAsyncSection(label: String, cookie: Int) {
            Trace.beginAsyncSection(label, cookie)
        }

        fun endAsyncSection(label: String, cookie: Int) {
            Trace.endAsyncSection(label, cookie)
        }
    }
}
