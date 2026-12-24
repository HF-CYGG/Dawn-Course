package com.dawncourse.feature.import_module

import android.app.Application
import android.content.Context
import android.content.Intent
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.repository.ImportCommitRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val LAST_BATCH_ID = "last_batch_id"
private const val PUBLICATION_PENDING = "last_batch_publication_pending"
private const val PERSISTENCE_UNAVAILABLE = "无法保存最近导入状态，请重试"
private const val STALE_SYNC_PREVIEW = "原课表页面或学期已变化，请重新提取"

private val importBatchAccessLock = Any()
private val importBatchAccessScope = CoroutineScope(SupervisorJob())

@Volatile
private var processImportBatchAccess: ImportBatchAccess? = null

/** 同进程的导入页与手动教务同步共用原有的最近批次指针。 */
internal fun importBatchAccess(application: Application): ImportBatchAccess =
    processImportBatchAccess ?: synchronized(importBatchAccessLock) {
        processImportBatchAccess ?: run {
            val preferences by lazy { application.getSharedPreferences("import_review", Context.MODE_PRIVATE) }
            ImportBatchAccess(
                scope = importBatchAccessScope,
                readPersisted = {
                    ImportBatchPointer(
                        batchId = preferences.getString(LAST_BATCH_ID, null),
                        pending = preferences.getBoolean(PUBLICATION_PENDING, false),
                    )
                },
                writePersisted = { pointer ->
                    val edit = preferences.edit().putString(LAST_BATCH_ID, pointer.batchId)
                    if (pointer.pending) edit.putBoolean(PUBLICATION_PENDING, true)
                    else edit.remove(PUBLICATION_PENDING)
                    edit.commit()
                },
            ).also { processImportBatchAccess = it }
        }
    }

/** 与最近批次指针一起持久化的状态。待发布时保存的旧值没有撤销资格。 */
internal data class ImportBatchPointer(val batchId: String?, val pending: Boolean = false)

/** 串行化最近批次指针和会推进或清除它的数据库操作。 */
internal class ImportBatchAccess(
    scope: CoroutineScope,
    readPersisted: () -> ImportBatchPointer,
    private val writePersisted: (ImportBatchPointer) -> Boolean,
) {
    private val mutex = Mutex()
    private val currentBatchId = MutableStateFlow<String?>(null)
    private val restoreJob = scope.launch(Dispatchers.IO) {
        currentBatchId.value = runSuspendCatching { readPersisted() }
            .getOrNull()?.takeUnless { it.pending }?.batchId
    }

    /** 全局最近批次指针；具体撤销资格由 [previewLatestUndo] 查验。 */
    val latestBatchId: StateFlow<String?> = currentBatchId.asStateFlow()

    /** 普通提交产生持久批次后才发布新指针。 */
    suspend fun commit(repository: ImportCommitRepository, request: ImportCommitRequest): ImportCommitResult =
        mutate {
            withPendingPublication(ImportCommitResult.Rejected(PERSISTENCE_UNAVAILABLE)) { previous ->
                repository.commit(request).also { result ->
                    when (result) {
                        is ImportCommitResult.Success -> publishLatest(result.batchId ?: previous)
                        is ImportCommitResult.Rejected -> publishLatest(previous)
                        is ImportCommitResult.Inconsistent -> Unit
                    }
                }
            }
        }

    /** 合并、覆盖及手动同步共用同一个指针发布顺序。 */
    suspend fun commitChanges(
        repository: ImportCommitRepository,
        preview: ImportChangePreview,
        selectedIds: Set<Int>,
        isCurrent: () -> Boolean = { true },
    ): ImportChangeResult = mutate {
        if (selectedIds.isEmpty()) return@mutate ImportChangeResult.NoChanges
        if (!isCurrent()) return@mutate ImportChangeResult.Rejected(STALE_SYNC_PREVIEW)
        withPendingPublication(ImportChangeResult.Rejected(PERSISTENCE_UNAVAILABLE)) { previous ->
            // 等待写入锁和指针标记落盘期间，网页来源仍可能被切换。
            if (!isCurrent()) {
                publishLatest(previous)
                return@withPendingPublication ImportChangeResult.Rejected(STALE_SYNC_PREVIEW)
            }
            repository.commitChanges(preview, selectedIds, isCurrent).also { result ->
                publishLatest((result as? ImportChangeResult.Committed)?.batchId ?: previous)
            }
        }
    }

    /** 在同一锁内读取指针和数据库详情，清除指向缺失批次的旧指针。 */
    suspend fun previewLatestUndo(repository: ImportCommitRepository): Result<ImportUndoPreview?> =
        withBatchLock {
            val batchId = currentBatchId.value ?: return@withBatchLock Result.success(null)
            repository.previewUndo(batchId).also { preview ->
                if (preview.isSuccess && preview.getOrNull() == null) {
                    currentBatchId.value = null
                    publishLatest(null)
                }
            }
        }

    /** 用户确认的批次仍是最近一次时才进入数据库复核与撤销。 */
    suspend fun undoLatest(repository: ImportCommitRepository, expectedBatchId: String): ImportChangeResult =
        mutate {
            if (currentBatchId.value != expectedBatchId) {
                ImportChangeResult.Rejected("最近导入批次已变化，请重新确认")
            } else {
                undoAndPublish(repository, expectedBatchId)
            }
        }

    private suspend fun undoAndPublish(repository: ImportCommitRepository, batchId: String): ImportChangeResult =
        withPendingPublication(ImportChangeResult.Rejected(PERSISTENCE_UNAVAILABLE)) { previous ->
            repository.undo(batchId).also { result ->
                publishLatest(previous.takeIf { result is ImportChangeResult.Rejected })
            }
        }

    private suspend fun <T> withPendingPublication(storageFailure: T, operation: suspend (String?) -> T): T {
        val previous = currentBatchId.value
        // 未确认标记落盘前不能写 Room。中止或结果不一致时，标记继续屏蔽旧批次。
        if (!persist(ImportBatchPointer(previous, pending = true))) return storageFailure
        currentBatchId.value = null
        return operation(previous)
    }

    private suspend fun publishLatest(batchId: String?) {
        // 指针和标记一次提交；后置写失败不影响已取得的 Room 结果。
        if (persist(ImportBatchPointer(batchId))) currentBatchId.value = batchId
    }

    private suspend fun persist(pointer: ImportBatchPointer): Boolean =
        runSuspendCatching { withContext(Dispatchers.IO) { writePersisted(pointer) } }.getOrDefault(false)

    private suspend fun <T> withBatchLock(operation: suspend () -> T): T {
        restoreJob.join()
        return mutex.withLock { operation() }
    }

    private suspend fun <T> mutate(operation: suspend () -> T): T = withBatchLock {
        currentCoroutineContext().ensureActive()
        // 页面退出不能把已开始的写入与指针发布拆开，等候锁期间仍可取消。
        withContext(NonCancellable) { operation() }
    }
}

/** 写入和撤销后刷新现有小组件。 */
internal fun broadcastImportChange(application: Application) {
    val intent = Intent("com.dawncourse.widget.FORCE_UPDATE")
    intent.setPackage(application.packageName)
    application.sendBroadcast(intent)
}
