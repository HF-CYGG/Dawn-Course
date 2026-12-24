package com.dawncourse.feature.transfer

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.codec.DawnShareError
import com.dawncourse.feature.transfer.codec.DawnShareException
import com.dawncourse.feature.transfer.codec.DawnShareProtection
import com.dawncourse.feature.transfer.codec.DawnShareRead
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

class DawnShareFileProvider : FileProvider()

class DawnShareFiles @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val outbox get() = File(context.cacheDir, "dawnshare-outbox")

    internal fun read(uri: Uri): DawnShareRead = access(uri) {
        context.contentResolver.openInputStream(uri)?.use(DawnShareProtection::read)
            ?: throw DawnShareException(DawnShareError.FILE_IO)
    }

    fun write(uri: Uri, bytes: ByteArray) = access(uri) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
            ?: throw DawnShareException(DawnShareError.FILE_IO)
    }

    fun shareIntent(bytes: ByteArray): Intent {
        val directory = outbox
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException()
        val file = File.createTempFile("DawnCourse-", DawnShareCodec.EXTENSION, directory)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.dawnshare.files", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = DawnShareCodec.MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private inline fun <T> access(uri: Uri, action: () -> T): T {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw DawnShareException(DawnShareError.INVALID)
        return try {
            action()
        } catch (error: DawnShareException) {
            throw error
        } catch (error: IOException) {
            throw DawnShareException(DawnShareError.FILE_IO, error)
        } catch (error: SecurityException) {
            throw DawnShareException(DawnShareError.FILE_IO, error)
        }
    }
}
