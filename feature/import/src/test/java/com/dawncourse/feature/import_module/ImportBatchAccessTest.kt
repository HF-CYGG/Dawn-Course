package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportCommitImpact
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportCourseChange
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.repository.ImportCommitRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportBatchAccessTest {
    private val course = Course(name = "合成课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 4)
    private val oldRequest = ImportCommitRequest(
        destination = ImportDestination.NewSemester(profileId = 1),
        semester = NewSemesterSpec("秋季", 0),
        courses = listOf(course),
    )
    private val otherPreview = ImportChangePreview(
        request = oldRequest.copy(
            destination = ImportDestination.OverwriteSemester(profileId = 2, semesterId = 31),
            semester = NewSemesterSpec("春季", 1),
        ),
        mode = ImportApplyMode.REPLACE,
        revision = "目标修订",
        changes = listOf(ImportCourseChange(0, null, course)),
    )
    private val olderBatch = ImportUndoPreview("批次 A", "课表 A", "秋季", canUndo = true)
    private val newerBatch = ImportUndoPreview("批次 B", "课表 B", "春季", canUndo = true)

    @Test
    fun oldConfirmationWaitsForOtherSemesterCommitAndCannotUndoOlderBatch() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val committed = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val repository = BatchRepository {
            committed.complete(Unit)
            publish.await()
        }
        access.commit(repository, oldRequest)
        val expected = requireNotNull(access.previewLatestUndo(repository).getOrThrow())
        assertEquals(olderBatch, expected)

        withTimeout(5_000L) {
            val sharedFileCommit = async { access.commitChanges(repository, otherPreview, setOf(0)) }
            val stale = try {
                committed.await()
                assertEquals(ImportBatchPointer(expected.batchId, pending = true), store.persisted)
                assertNull(access.latestBatchId.value)
                async(start = CoroutineStart.UNDISPATCHED) {
                    access.undoLatest(repository, expected.batchId)
                }.also { assertFalse(it.isCompleted) }
            } finally {
                publish.complete(Unit)
            }
            assertEquals(ImportChangeResult.Committed(newerBatch.batchId, 1), sharedFileCommit.await())
            assertTrue(stale.await() is ImportChangeResult.Rejected)
        }

        assertTrue(repository.undoCalls.isEmpty())
        assertEquals(newerBatch, access.previewLatestUndo(repository).getOrThrow())
        assertEquals(ImportChangeResult.Committed(newerBatch.batchId, 1), access.undoLatest(repository, newerBatch.batchId))
        assertEquals(listOf(newerBatch.batchId), repository.undoCalls)
        assertEquals(olderBatch, repository.previewUndo(olderBatch.batchId).getOrThrow())
        assertEquals(
            listOf(olderBatch.batchId, newerBatch.batchId, null),
            store.writes.filterNot { it.pending }.map { it.batchId },
        )
        assertNull(access.latestBatchId.value)
    }

    @Test
    fun committedBatchIsPublishedWhenInitiatingScreenIsCanceled() = runBlocking {
        val access = BatchStore().open(this)
        val committed = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val repository = BatchRepository {
            committed.complete(Unit)
            publish.await()
        }
        val owner = QidiExtractionOwner()
        withTimeout(5_000L) {
            val importJob = launch { access.commitChanges(repository, otherPreview, setOf(0)) { owner.isActive } }
            try {
                committed.await()
                owner.invalidate()
                importJob.cancel()
            } finally {
                publish.complete(Unit)
            }
            importJob.join()
        }
        assertEquals(newerBatch.batchId, access.latestBatchId.value)
        assertEquals(newerBatch, access.previewLatestUndo(repository).getOrThrow())
    }

    @Test
    fun unfinishedPublicationHidesOlderBatchAfterReinitializationAndPreservesDatabaseSuccess() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val repository = BatchRepository {}
        access.commit(repository, oldRequest)
        store.rejectWrite = { !it.pending }

        val result = access.commitChanges(repository, otherPreview, setOf(0))
        assertEquals(ImportChangeResult.Committed(newerBatch.batchId, 1), result)
        assertEquals(ImportBatchPointer(olderBatch.batchId, pending = true), store.persisted)
        assertNull(access.latestBatchId.value)

        // 只从持久状态重建访问对象，模拟 Room 已提交而指针发布未落盘的进程重启。
        val reopened = store.open(this)
        assertNull(reopened.previewLatestUndo(repository).getOrThrow())
        assertNull(reopened.latestBatchId.value)
        assertTrue(reopened.undoLatest(repository, olderBatch.batchId) is ImportChangeResult.Rejected)
        assertTrue(repository.undoCalls.isEmpty())
        assertEquals(olderBatch, repository.previewUndo(olderBatch.batchId).getOrThrow())
        assertEquals(newerBatch, repository.previewUndo(newerBatch.batchId).getOrThrow())
    }

    @Test
    fun pendingWriteFailurePreventsCommitAndUndoBeforeDatabaseChanges() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val repository = BatchRepository {}
        access.commit(repository, oldRequest)
        store.rejectWrite = { it.pending }

        assertTrue(access.commitChanges(repository, otherPreview, setOf(0)) is ImportChangeResult.Rejected)
        assertTrue(access.undoLatest(repository, olderBatch.batchId) is ImportChangeResult.Rejected)
        assertNull(repository.previewUndo(newerBatch.batchId).getOrThrow())
        assertTrue(repository.undoCalls.isEmpty())
        assertEquals(ImportBatchPointer(olderBatch.batchId), store.persisted)
        assertEquals(olderBatch, access.previewLatestUndo(repository).getOrThrow())
    }

    @Test
    fun invalidatedSyncOwnerCannotCommitAfterPendingPointerIsWritten() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val repository = BatchRepository {}
        access.commit(repository, oldRequest)
        val owner = QidiExtractionOwner()
        store.rejectWrite = { pointer ->
            if (pointer.pending) owner.invalidate()
            false
        }

        val result = access.commitChanges(repository, otherPreview, setOf(0)) { owner.isActive }

        assertTrue(result is ImportChangeResult.Rejected)
        assertNull(repository.previewUndo(newerBatch.batchId).getOrThrow())
        assertEquals(ImportBatchPointer(olderBatch.batchId), store.persisted)
        assertEquals(olderBatch.batchId, access.latestBatchId.value)
    }

    @Test
    fun expiredAtRepositoryWriteRestoresPriorPublishedBatch() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val owner = QidiExtractionOwner()
        val repository = BatchRepository(beforeChangesWrite = {
            assertEquals(ImportBatchPointer(olderBatch.batchId, pending = true), store.persisted)
            assertNull(access.latestBatchId.value)
            owner.invalidate()
        }) {}
        access.commit(repository, oldRequest)

        val result = access.commitChanges(repository, otherPreview, setOf(0)) { owner.isActive }

        assertTrue(result is ImportChangeResult.Rejected)
        assertEquals(ImportBatchPointer(olderBatch.batchId), store.persisted)
        assertEquals(olderBatch, access.previewLatestUndo(repository).getOrThrow())
        assertNull(repository.previewUndo(newerBatch.batchId).getOrThrow())
    }

    @Test
    fun rejectedUndoRestoresTheSameEligibleBatchAfterTemporaryPointerRemoval() = runBlocking {
        val store = BatchStore()
        val access = store.open(this)
        val repository = BatchRepository {}
        access.commit(repository, oldRequest)
        val rejectingRepository = object : ImportCommitRepository by repository {
            override suspend fun undo(batchId: String): ImportChangeResult {
                assertEquals(olderBatch.batchId, batchId)
                assertNull(access.latestBatchId.value)
                assertEquals(ImportBatchPointer(olderBatch.batchId, pending = true), store.persisted)
                return ImportChangeResult.Rejected("测试：旧批次暂不能撤销")
            }
        }

        assertTrue(access.undoLatest(rejectingRepository, olderBatch.batchId) is ImportChangeResult.Rejected)
        assertEquals(olderBatch, access.previewLatestUndo(repository).getOrThrow())
        assertEquals(ImportBatchPointer(olderBatch.batchId), store.persisted)
    }

    /** 只将确认落盘的状态保留给后续访问实例。 */
    private class BatchStore {
        val writes = mutableListOf<ImportBatchPointer>()
        var persisted = ImportBatchPointer(null)
            private set
        var rejectWrite: (ImportBatchPointer) -> Boolean = { false }

        fun open(scope: CoroutineScope): ImportBatchAccess = ImportBatchAccess(scope, { persisted }) { pointer ->
            if (rejectWrite(pointer)) {
                false
            } else {
                persisted = pointer
                writes.add(pointer)
                true
            }
        }
    }

    private inner class BatchRepository(
        private val beforeChangesWrite: suspend () -> Unit = {},
        private val beforeReturningChanges: suspend () -> Unit,
    ) : ImportCommitRepository {
        private val batches = mutableMapOf<String, ImportUndoPreview>()
        val undoCalls = mutableListOf<String>()

        override suspend fun preview(request: ImportCommitRequest): Result<ImportCommitImpact> =
            error("用例从已确认的导入请求开始")

        override suspend fun previewChanges(request: ImportCommitRequest, mode: ImportApplyMode): Result<ImportChangePreview> =
            error("用例从已确认的差异开始")

        override suspend fun commit(request: ImportCommitRequest): ImportCommitResult {
            assertEquals(oldRequest, request)
            batches[olderBatch.batchId] = olderBatch
            return ImportCommitResult.Success(
                activeContext = ActiveTimetableContext(TimetableProfile(id = 1, uuid = "fixture-a", name = olderBatch.profileName)),
                committedCourseCount = 1,
                batchId = olderBatch.batchId,
            )
        }

        override suspend fun commitChanges(
            preview: ImportChangePreview,
            selectedChangeIds: Set<Int>,
            isCurrent: () -> Boolean,
        ): ImportChangeResult {
            assertEquals(otherPreview, preview)
            assertEquals(setOf(0), selectedChangeIds)
            beforeChangesWrite()
            if (!isCurrent()) return ImportChangeResult.Rejected("原课表页面或学期已变化，请重新提取")
            batches[newerBatch.batchId] = newerBatch
            beforeReturningChanges()
            return ImportChangeResult.Committed(newerBatch.batchId, 1)
        }

        override suspend fun previewUndo(batchId: String): Result<ImportUndoPreview?> =
            Result.success(batches[batchId])

        override suspend fun undo(batchId: String): ImportChangeResult {
            undoCalls.add(batchId)
            return if (batches.remove(batchId) == null) ImportChangeResult.NoChanges
            else ImportChangeResult.Committed(batchId, 1)
        }
    }
}
