package com.dawncourse.feature.transfer

import android.content.Intent
import android.net.Uri
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportTargetException
import com.dawncourse.core.domain.model.SharedImportTargetIssue
import com.dawncourse.core.domain.model.SharedScheduleImportPreview
import com.dawncourse.core.domain.model.SharedScheduleImportResult
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import com.dawncourse.core.domain.repository.SharedScheduleImportRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.codec.DawnShareError
import com.dawncourse.feature.transfer.codec.DawnShareException
import com.dawncourse.feature.transfer.codec.DawnSharePayloads
import com.dawncourse.feature.transfer.codec.DawnShareProtection
import com.dawncourse.feature.transfer.codec.DawnShareRead
import com.dawncourse.feature.transfer.codec.DawnShareType
import com.dawncourse.feature.transfer.codec.ReceivedDawnShare
import com.dawncourse.feature.transfer.codec.VerifiedDawnShare
import com.dawncourse.feature.transfer.codec.importRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TransferSource(
    val scope: ScheduleScope,
    val referenceDate: LocalDate,
    val deviceZone: ZoneId,
    val fallbackSectionTimes: List<SectionTime>,
    val schoolName: String = "",
)

data class TransferState(
    val snapshot: ScheduleSnapshot? = null,
    val readingSource: Boolean = false,
    val sourceFailed: Boolean = false,
    val working: Boolean = false,
    val preparingExport: Boolean = false,
    val awaitingDocument: Boolean = false,
    val preview: VerifiedDawnShare? = null,
    val needsPassword: Boolean = false,
    val profiles: List<TimetableProfile> = emptyList(),
    val targetSemesters: List<Semester> = emptyList(),
    val sourceSemesters: List<Semester> = emptyList(),
    val sourceSemestersProfileId: Long? = null,
    val sourceSemestersFailed: Boolean = false,
    val importPreview: SharedScheduleImportPreview? = null,
    val receipt: SharedScheduleImportResult.Applied? = null,
    val importError: ImportFailure? = null,
    val importErrorDate: LocalDate? = null,
    val committing: Boolean = false,
    val undone: Boolean = false,
    val error: DawnShareError? = null,
    val saved: Boolean = false,
)

enum class ImportFailure { PREVIEW, COMMIT, UNDO, CALENDAR_OUTSIDE_TERM, CALENDAR_CONFLICT, RECEIPT_EXPIRED }

internal data class IncomingTransfer(val uri: Uri, val requestId: String?)

/** 预览只在接收仍可继续时持有回执。终态交给通道写完再关闭。 */
@MainThread
internal class IncomingTransferReceipt(private val scope: CoroutineScope) {
    private var sink: TransferReceiptSink? = null
    private var timeout: Job? = null

    fun attach(receipt: TransferReceiptSink?) {
        close()
        if (receipt == null) return
        sink = receipt
        timeout = scope.launch {
            delay(TransferTransportSession.RECEIPT_TIMEOUT_MILLIS)
            if (sink === receipt) close()
        }
        report(TransferReceiptStage.RECEIVED)
    }

    fun report(stage: TransferReceiptStage) {
        val receipt = sink ?: return
        if (stage == TransferReceiptStage.IMPORTED || stage == TransferReceiptStage.REJECTED) detach()
        // 通道断连不影响本地校验、预览或已提交的数据。
        if (runCatching { receipt.onStage(stage) }.isFailure) {
            if (sink === receipt) detach()
            runCatching { receipt.close() }
        }
    }

    fun close() {
        detach()?.let { receipt -> runCatching { receipt.close() } }
    }

    private fun detach(): TransferReceiptSink? {
        val receipt = sink
        sink = null
        timeout?.cancel()
        timeout = null
        return receipt
    }
}

@HiltViewModel
class TransferViewModel @Inject constructor(
    private val repository: ScheduleSnapshotRepository,
    private val files: DawnShareFiles,
    private val profiles: TimetableProfileRepository,
    private val imports: SharedScheduleImportRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(TransferState())
    val state = mutableState.asStateFlow()
    private val mutableIncomingApplied = MutableStateFlow<IncomingTransfer?>(null)
    internal val incomingApplied = mutableIncomingApplied.asStateFlow()
    private var lastOpenedIncoming: IncomingTransfer? = null
    private var documentIncoming: IncomingTransfer? = null
    private var sourceRequest: Job? = null
    private var exportSource: TransferSource? = null
    private var semesterRequest: Job? = null
    private var sourceSemestersRequest: Job? = null
    private var pendingDocument: TransferPayload? = null
    private var lockedInput: DawnShareRead.Locked? = null
    private val incomingReceipt = IncomingTransferReceipt(viewModelScope)

    init {
        viewModelScope.launch {
            profiles.observeProfiles().catch {
                mutableState.update { state -> state.copy(importError = ImportFailure.PREVIEW) }
            }.collect { rows -> mutableState.update { it.copy(profiles = rows) } }
        }
    }

    fun loadSource(source: TransferSource?) {
        sourceRequest?.cancel()
        exportSource = source
        mutableState.update { it.copy(snapshot = null, readingSource = source != null, sourceFailed = false) }
        if (source == null) return
        sourceRequest = viewModelScope.launch {
            try {
                val snapshot = repository.readSnapshot(source.scope, source.referenceDate, source.referenceDate,
                    source.deviceZone, source.fallbackSectionTimes).getOrThrow()
                mutableState.update { it.copy(snapshot = snapshot, readingSource = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.update { it.copy(readingSource = false, sourceFailed = true) }
            }
        }
    }

    fun observeSourceSemesters(profileId: Long?) {
        sourceSemestersRequest?.cancel()
        mutableState.update { it.copy(sourceSemesters = emptyList(), sourceSemestersProfileId = null, sourceSemestersFailed = false) }
        if (profileId == null) return
        sourceSemestersRequest = viewModelScope.launch {
            profiles.observeSemesters(profileId).catch {
                mutableState.update { state -> state.copy(sourceSemestersProfileId = profileId, sourceSemestersFailed = true) }
            }.collect { rows ->
                mutableState.update { it.copy(sourceSemesters = rows, sourceSemestersProfileId = profileId) }
            }
        }
    }

    fun read(source: Uri) = readDocument(source, null)

    internal fun readIncoming(incoming: IncomingTransfer) {
        if (lastOpenedIncoming != incoming) readDocument(incoming.uri, incoming)
    }

    internal fun consumeIncomingApplied(incoming: IncomingTransfer): Boolean =
        mutableIncomingApplied.compareAndSet(incoming, null)

    private fun readDocument(source: Uri, incoming: IncomingTransfer?) {
        acceptIncoming(incoming) { files.read(source) }
    }

    /** 同步接管有界字节，后台只校验或锁定，入库仍需用户确认预检。 */
    @MainThread
    fun submitReceivedPackage(bytes: ByteArray, receipt: TransferReceiptSink? = null): Boolean {
        val current = mutableState.value
        if (current.working || current.committing || current.awaitingDocument ||
            current.preview != null || current.needsPassword
        ) return false
        val received = try {
            ReceivedDawnShare(bytes)
        } catch (error: DawnShareException) {
            mutableState.update { it.copy(error = error.reason) }
            return false
        }
        val operation = acceptIncoming(null, receipt, received::read)
        if (operation == null) received.release() else operation.invokeOnCompletion { received.release() }
        return operation != null
    }

    private fun acceptIncoming(
        incoming: IncomingTransfer?,
        receipt: TransferReceiptSink? = null,
        read: () -> DawnShareRead,
    ): Job? = perform {
        if (incoming != null) lastOpenedIncoming = incoming
        documentIncoming = incoming
        clearLockedInput()
        incomingReceipt.attach(receipt)
        mutableState.update { it.copy(preview = null, needsPassword = false, importPreview = null,
            receipt = null, importError = null, importErrorDate = null, undone = false) }
        val document = try {
            withContext(Dispatchers.IO) { read() }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            incomingReceipt.report(TransferReceiptStage.REJECTED)
            throw error
        }
        when (document) {
            is DawnShareRead.Ready -> {
                mutableState.update { it.copy(preview = document.verified) }
                incomingReceipt.report(TransferReceiptStage.VERIFIED)
            }
            is DawnShareRead.Locked -> {
                lockedInput = document
                mutableState.update { it.copy(needsPassword = true) }
                incomingReceipt.report(TransferReceiptStage.LOCKED)
            }
        }
    }

    @MainThread
    internal fun releaseIncomingReceipt() = incomingReceipt.close()

    private fun clearLockedInput() {
        lockedInput?.envelope?.fill(0)
        lockedInput = null
    }

    fun unlock(password: CharArray) {
        val operation = perform {
            val encrypted = lockedInput ?: throw DawnShareException(DawnShareError.INVALID)
            val verified = withContext(Dispatchers.IO) { DawnShareProtection.unlock(encrypted, password) }
            clearLockedInput()
            mutableState.update { it.copy(preview = verified, needsPassword = false) }
            incomingReceipt.report(TransferReceiptStage.VERIFIED)
        }
        clearPasswordWhenDone(password, operation)
    }

    fun closePasswordPrompt() {
        if (mutableState.value.working) return
        releaseIncomingReceipt()
        documentIncoming = null
        clearLockedInput()
        mutableState.update { it.copy(needsPassword = false, error = null) }
    }

    fun closePreview() {
        releaseIncomingReceipt()
        documentIncoming = null
        mutableState.update { it.copy(preview = null, importPreview = null, importError = null) }
    }

    /** 顶栏返回先退出收件内容，外部打开的互传路由仍可继续发送和接收。 */
    fun closeReceivedContent(): Boolean {
        val current = mutableState.value
        if (current.preview == null && !current.needsPassword) return false
        if (!current.working && !current.committing) {
            if (current.needsPassword) closePasswordPrompt() else closePreview()
        }
        return true
    }

    fun selectProfile(profileId: Long?) {
        semesterRequest?.cancel()
        mutableState.update { it.copy(targetSemesters = emptyList(), importPreview = null, importError = null) }
        if (profileId == null) return
        semesterRequest = viewModelScope.launch {
            profiles.observeSemesters(profileId).catch {
                mutableState.update { state -> state.copy(importError = ImportFailure.PREVIEW) }
            }.collect { rows -> mutableState.update { it.copy(targetSemesters = rows) } }
        }
    }

    fun clearImportPreview() = mutableState.update { it.copy(importPreview = null, importError = null) }

    fun prepareImport(destination: SharedImportDestination, selectedKeys: Set<String>) = performImport(ImportFailure.PREVIEW) {
        val share = mutableState.value.preview ?: error("A verified share is required")
        val request = share.importRequest(destination, selectedKeys)
        val prepared = imports.preview(request).getOrThrow()
        mutableState.update { it.copy(importPreview = prepared) }
    }

    fun commitImport(token: String, confirmOverwrite: Boolean) = performImport(ImportFailure.COMMIT) {
        val prepared = mutableState.value.importPreview ?: error("A fresh import preview is required")
        require(prepared.token == token)
        require(prepared.priorImport != null || !prepared.requiresOverwriteConfirmation || confirmOverwrite)
        val result = imports.commit(prepared, confirmOverwrite).getOrThrow()
        check(result is SharedScheduleImportResult.Applied)
        mutableState.update { it.copy(importPreview = null, preview = null, receipt = result, undone = false) }
        incomingReceipt.report(TransferReceiptStage.IMPORTED)
        documentIncoming?.let { mutableIncomingApplied.value = it }
        documentIncoming = null
        reloadExportSource(result.scope)
    }

    override fun onCleared() {
        releaseIncomingReceipt()
        super.onCleared()
    }

    fun undoImport(batchId: String) = performImport(ImportFailure.UNDO) {
        val receipt = requireNotNull(mutableState.value.receipt)
        require(receipt.batchId == batchId)
        when (imports.undo(batchId)) {
            is ImportChangeResult.Committed -> {
                mutableState.update { it.copy(receipt = null, undone = true) }
                reloadExportSource(receipt.scope)
            }
            ImportChangeResult.NoChanges,
            is ImportChangeResult.Rejected -> mutableState.update { it.copy(importError = ImportFailure.UNDO) }
        }
    }

    private fun reloadExportSource(scope: ScheduleScope) {
        exportSource?.takeIf { it.scope == scope }?.let(::loadSource)
    }

    internal fun prepareExport(
        type: DawnShareType,
        schoolName: String,
        selection: Set<Long>,
        availability: AvailabilityProfile?,
        expectedScope: ScheduleScope?,
        hideTeacher: Boolean,
        hideLocation: Boolean,
        password: CharArray?,
        onPrepared: (TransferPayload) -> Unit,
    ) {
        val snapshot = mutableState.value.snapshot?.takeIf { it.scope == expectedScope }
        val operation = perform(preparingExport = true) {
            if (type != DawnShareType.AVAILABILITY) {
                val source = requireNotNull(snapshot)
                // 在授权时核对正在展示的快照，耗时封包在写入门禁之外执行。
                val claim = repository.claimAtRevision(source.scope, source.revision, source.fallbackSectionTimes) {}.getOrThrow()
                if (claim == ScheduleRevisionClaim.Stale) {
                    if (mutableState.value.snapshot === source) {
                        mutableState.update { it.copy(snapshot = null, sourceFailed = true) }
                    }
                    return@perform
                }
            }
            val payload = withContext(Dispatchers.IO) {
                val coursesOnly = type == DawnShareType.SELECTED_COURSES
                val data = when (type) {
                    DawnShareType.AVAILABILITY -> DawnSharePayloads.availability(requireNotNull(availability))
                    DawnShareType.SELECTED_COURSES -> DawnSharePayloads.coursesOnly(
                        requireNotNull(snapshot), selection, hideTeacher, hideLocation,
                    )
                    else -> DawnSharePayloads.timetable(
                        type, requireNotNull(snapshot), schoolName,
                        hideTeacher = hideTeacher, hideLocation = hideLocation,
                    )
                }
                val version = if (coursesOnly) DawnShareCodec.COURSES_ONLY_VERSION else DawnShareCodec.LEGACY_VERSION
                val normal = DawnShareCodec.encode(type, data, schemaVersion = version)
                try {
                    if (password == null) TransferPayload(normal)
                    else useExportBytes(DawnShareProtection.protect(normal, password), ::TransferPayload)
                } finally {
                    normal.fill(0)
                }
            }
            onPrepared(payload)
        }
        if (password != null) clearPasswordWhenDone(password, operation)
    }

    internal fun shareFile(payload: TransferPayload, onShare: (Intent) -> Unit) {
        perform {
            val intent = withContext(Dispatchers.IO) { useExportBytes(payload.copyBytes(), files::shareIntent) }
            onShare(intent)
        }
    }

    internal fun requestSave(payload: TransferPayload, createDocument: () -> Unit) {
        if (pendingDocument != null) return
        pendingDocument = payload
        mutableState.update { it.copy(awaitingDocument = true, error = null, saved = false) }
        try {
            createDocument()
        } catch (error: Exception) {
            pendingDocument = null
            mutableState.update { it.copy(awaitingDocument = false, error = DawnShareError.FILE_IO) }
        }
    }

    fun saveDocument(uri: Uri?) {
        val bytes = pendingDocument
        pendingDocument = null
        mutableState.update { it.copy(awaitingDocument = false) }
        if (uri == null) return
        perform {
            if (bytes == null) throw DawnShareException(DawnShareError.FILE_IO)
            withContext(Dispatchers.IO) { useExportBytes(bytes.copyBytes()) { files.write(uri, it) } }
            mutableState.update { it.copy(saved = true) }
        }
    }

    private inline fun <T> useExportBytes(bytes: ByteArray, use: (ByteArray) -> T): T = try {
        use(bytes)
    } finally {
        bytes.fill(0)
    }

    private fun perform(preparingExport: Boolean = false, block: suspend () -> Unit): Job? {
        val current = mutableState.value
        if (current.working || current.committing || current.awaitingDocument) return null
        mutableState.update { it.copy(working = true, preparingExport = preparingExport, error = null, saved = false) }
        return viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: DawnShareException) {
                mutableState.update { it.copy(error = error.reason) }
            } catch (_: java.time.DateTimeException) {
                mutableState.update { it.copy(error = DawnShareError.INVALID) }
            } catch (_: IllegalArgumentException) {
                mutableState.update { it.copy(error = DawnShareError.INVALID) }
            } catch (_: Exception) {
                mutableState.update { it.copy(error = DawnShareError.FILE_IO) }
            } finally {
                mutableState.update { it.copy(working = false, preparingExport = false) }
            }
        }
    }

    private fun clearPasswordWhenDone(password: CharArray, operation: Job?) {
        if (operation == null) password.fill('\u0000')
        else operation.invokeOnCompletion { password.fill('\u0000') }
    }

    private fun performImport(failure: ImportFailure, block: suspend () -> Unit) {
        if (mutableState.value.working || mutableState.value.committing) return
        mutableState.update { it.copy(committing = true, importError = null, importErrorDate = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: SharedImportTargetException) {
                val reason = when (error.issue) {
                    SharedImportTargetIssue.CALENDAR_OUTSIDE_TERM -> ImportFailure.CALENDAR_OUTSIDE_TERM
                    SharedImportTargetIssue.CALENDAR_CONFLICT -> ImportFailure.CALENDAR_CONFLICT
                    SharedImportTargetIssue.RECEIPT_EXPIRED -> ImportFailure.RECEIPT_EXPIRED
                }
                mutableState.update { it.copy(importPreview = null, importError = reason, importErrorDate = error.date,
                    receipt = it.receipt.takeUnless { reason == ImportFailure.RECEIPT_EXPIRED }) }
            } catch (_: Exception) {
                mutableState.update { it.copy(importPreview = null, importError = failure) }
            } finally {
                mutableState.update { it.copy(committing = false) }
            }
        }
    }
}
