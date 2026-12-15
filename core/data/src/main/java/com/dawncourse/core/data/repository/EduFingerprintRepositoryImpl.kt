package com.dawncourse.core.data.repository

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.dawncourse.core.data.BuildConfig
import com.dawncourse.core.data.network.CloudBackendEndpoints
import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.repository.EduFingerprintRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.coroutineContext

/** 读取公开目录。请求只有应用选定的固定地址和已验证快照的 ETag。 */
@Singleton
class EduFingerprintRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : EduFingerprintRepository {
    private val codec = EduFingerprintCodec(ScriptRsaSignature(BuildConfig.SCRIPT_VERIFY_PUBLIC_KEY.trim()))
    private val lock = Mutex()
    private val client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val file = AtomicFile(File(context.noBackupFilesDir, "edu_fingerprints_v1"))
    private val bundled by lazy {
        runCatching {
            val rules = context.assets.open("edu_fingerprints.json").use { it.readCatalogBytes() }
            val domains = runCatching { context.assets.open("edu_school_domains.json").use { it.readCatalogBytes() } }.getOrNull()
            codec.decodeBundled(rules, domains)
        }.getOrNull()
    }
    private var cached: Cached? = null
    private var initialized = false
    private var nextRefreshAt = 0L

    override suspend fun getCatalog(): EduFingerprintCatalog? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!initialized) {
                cached = readCache()
                initialized = true
            }
            if (SystemClock.elapsedRealtime() >= nextRefreshAt) {
                val refreshed = refresh()
                nextRefreshAt = SystemClock.elapsedRealtime() + if (refreshed) 15 * 60_000L else 60_000L
            }
            cached?.verified?.usableOver(bundled, Instant.now()) ?: bundled
        }
    }

    /** ETag、来源和原信封绑定在同一个原子文件中，回读仍验签。 */
    private fun readCache(): Cached? = runCatching {
        DataInputStream(file.openRead()).use { input ->
            val endpoint = input.readUTF()
            val etag = input.readUTF().takeIf(::validEtag)
            val envelope = input.readCatalogBytes()
            Cached(codec.decodeSigned(envelope), endpoint, etag)
        }
    }.getOrNull()

    private fun writeCache(endpoint: String, etag: String?, envelope: ByteArray) {
        val stream = file.startWrite()
        try {
            DataOutputStream(stream).apply {
                writeUTF(endpoint)
                writeUTF(etag.orEmpty())
                write(envelope)
                flush()
            }
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private suspend fun refresh(): Boolean {
        val floor = bundled?.revision ?: 0
        val current = cached
        for (base in CloudBackendEndpoints.sensitiveApiBaseUrls) {
            coroutineContext.ensureActive()
            val now = Instant.now()
            val endpoint = "${base.baseUrl}api/v1/scripts/fingerprints"
            val conditional = current?.takeIf { it.endpoint == endpoint && it.verified.catalog.revision >= floor && it.verified.catalog.expiresAt > now }
                ?.etag
            val request = Request.Builder().url(endpoint).apply {
                conditional?.let { header("If-None-Match", it) }
            }.build()
            val response = runCatching {
                client.newCall(request).execute().use { reply ->
                    if (reply.code == 304 && conditional != null) return true
                    if (!reply.isSuccessful) return@use null
                    val envelope = reply.body?.byteStream()?.readCatalogBytes() ?: return@use null
                    envelope to reply.header("ETag")?.takeIf(::validEtag)
                }
            }.getOrNull() ?: continue
            coroutineContext.ensureActive()
            val (envelope, etag) = response
            val verified = runCatching { codec.decodeSigned(envelope) }.getOrNull() ?: continue
            if (!verified.canReplace(current?.verified, floor, Instant.now())) continue
            if (runCatching { writeCache(endpoint, etag, envelope) }.isFailure) continue
            // Android AtomicFile 的 rename 失败可能只记日志，由实际回读决定是否提升缓存。
            val saved = readCache()?.takeIf {
                it.endpoint == endpoint && it.etag == etag && it.verified.payload.contentEquals(verified.payload)
            } ?: continue
            cached = saved
            return true
        }
        return false
    }

    private fun validEtag(value: String): Boolean = value.length <= 128 && etagPattern.matches(value)

    private data class Cached(val verified: SignedEduFingerprintCatalog, val endpoint: String, val etag: String?)

    private companion object {
        val etagPattern = Regex("(?:W/)?\"[!#-~]*\"")
    }
}
