package com.dawncourse.app

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class SharedTimetableRequests(
    private val application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    data class Request(
        val id: Long,
        val intent: Intent,
        val ownsReadGrant: Boolean = false,
        val applied: Boolean = false,
    )

    private val resolver get() = application.contentResolver
    var pending by mutableStateOf(savedState.get<ArrayList<Bundle>>(PENDING).orEmpty().mapNotNull(::restore))
        private set

    /** 返回新请求 ID，重复的分享文件仍由既有请求处理。 */
    fun enqueue(intent: Intent, originalFlags: Int): Long? {
        if (intent.type == DawnShareCodec.MIME_TYPE && pending.any { it.intent.data == intent.data }) return null
        val id = (savedState.get<Long>(NEXT_ID) ?: 0L) + 1L
        val owned = intent.data?.takeIf { intent.type == DawnShareCodec.MIME_TYPE }
            ?.let { retainReadGrant(it, originalFlags) } ?: false
        savedState[NEXT_ID] = id
        update(pending + Request(id, intent, owned))
        return id
    }

    fun replaceFile(requestId: Long, uri: Uri) {
        val old = pending.find { it.id == requestId } ?: return
        if (old.applied || !isExternalContent(uri, application.packageName)) return
        if (pending.any { it.id != requestId && it.intent.data == uri }) return
        val previous = old.intent.data
        val owned = (previous == uri && old.ownsReadGrant) || retainReadGrant(uri, READ or PERSISTABLE)
        val chosen = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DawnShareCodec.MIME_TYPE)
        update(pending.map { if (it.id == requestId) Request(requestId, chosen, owned) else it })
        if (previous != uri) releaseReadGrant(old)
    }

    fun markApplied(requestId: Long) {
        val applied = pending.firstOrNull { it.id == requestId && !it.applied } ?: return
        update(pending.map { if (it.id == requestId) it.copy(applied = true, ownsReadGrant = false) else it })
        releaseReadGrant(applied)
    }

    fun consume(id: Long) {
        val request = pending.firstOrNull { it.id == id } ?: return
        update(pending.filterNot { it.id == id })
        releaseReadGrant(request)
    }

    suspend fun canRead(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (application.checkUriPermission(uri, Process.myPid(), Process.myUid(), READ) == PackageManager.PERMISSION_GRANTED) {
            return@withContext true
        }
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: SecurityException) {
            false
        } catch (_: FileNotFoundException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun onCleared() {
        pending.forEach(::releaseReadGrant)
    }

    private fun update(next: List<Request>) {
        savedState[PENDING] = ArrayList(next.mapNotNull { request ->
            val uri = request.intent.data?.takeIf { request.intent.type == DawnShareCodec.MIME_TYPE } ?: return@mapNotNull null
            Bundle().apply {
                putLong(ID, request.id)
                putString(URI, uri.toString())
                putBoolean(OWNS_GRANT, request.ownsReadGrant)
                putBoolean(APPLIED, request.applied)
            }
        })
        pending = next
    }

    private fun restore(bundle: Bundle): Request? {
        val id = bundle.getLong(ID).takeIf { it > 0 } ?: return null
        val uri = bundle.getString(URI)?.let(Uri::parse)?.takeIf { isExternalContent(it, application.packageName) }
            ?: return null
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DawnShareCodec.MIME_TYPE)
        return Request(id, intent, bundle.getBoolean(OWNS_GRANT), bundle.getBoolean(APPLIED))
    }

    private fun retainReadGrant(uri: Uri, flags: Int): Boolean {
        if ((flags and (READ or PERSISTABLE)) != (READ or PERSISTABLE)) return false
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) return false
        return try {
            resolver.takePersistableUriPermission(uri, READ)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun releaseReadGrant(request: Request) {
        if (!request.ownsReadGrant) return
        val uri = request.intent.data ?: return
        try {
            resolver.releasePersistableUriPermission(uri, READ)
        } catch (_: SecurityException) {
            // Provider 或用户已经撤销。
        }
    }

    private companion object {
        const val NEXT_ID = "timetable-share-next-id"
        const val PENDING = "timetable-share-file-requests"
        const val ID = "id"
        const val URI = "uri"
        const val OWNS_GRANT = "owns_read_grant"
        const val APPLIED = "applied"
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
        const val PERSISTABLE = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    }
}
