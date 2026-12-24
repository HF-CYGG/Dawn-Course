package com.dawncourse.core.data.repository

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant

/** 刷新中断或同修订分歧的恢复证据，与签名目录共用免备份目录及原子写入。 */
internal class StaticAdapterRefreshGuard(
    private val file: File,
    private val syncParent: (File) -> Unit,
) {
    fun read(): Attempt? {
        if (Files.notExists(file.toPath())) return null
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val marker = input.readLong()
            if (marker == CLEARED) {
                require(input.read() == -1)
                return@use null
            }
            val legacy = marker != RAW_SOURCE
            val floor = if (legacy) marker else input.readLong()
            require(floor >= 0)
            val receivedAt = Instant.ofEpochSecond(input.readLong())
            val count = input.readInt()
            require(count in 0..(if (legacy) MAX_LEGACY_ENVELOPES else MAX_MIRROR_ENVELOPES))
            val envelopes = List(count) {
                val size = input.readInt()
                require(size in 1..STATIC_MANIFEST_LIMIT)
                ByteArray(size).also(input::readFully)
            }
            require(input.read() == -1)
            Attempt(floor, receivedAt, envelopes, legacy)
        }
    }

    fun write(attempt: Attempt?) = writeStaticCacheFile(file, syncParent) { stream ->
        DataOutputStream(stream.buffered()).apply {
            writeLong(if (attempt == null) CLEARED else RAW_SOURCE)
            if (attempt != null) {
                require(!attempt.legacy && attempt.envelopes.size <= MAX_MIRROR_ENVELOPES)
                writeLong(attempt.blockedThrough)
                writeLong(attempt.receivedAt.epochSecond)
                writeInt(attempt.envelopes.size)
                for (envelope in attempt.envelopes) {
                    writeInt(envelope.size)
                    write(envelope)
                }
            }
            flush()
        }
    }

    /**
     * 刷新前封锁旧修订，取回的原始信封先持久化再验签，以便重启复核观察到的最高修订与分歧。
     *
     * @property blockedThrough 此修订及以下不得因中断而重新授权。
     * @property receivedAt 复核清单签发时间的设备时间基准。
     * @property envelopes 从发布来源取得、仍须逐份验签的原信封。
     * @property legacy 旧 APK 的镜像请求记录，可复核 v1 签名。新记录只复核 v2。
     */
    data class Attempt(
        val blockedThrough: Long,
        val receivedAt: Instant,
        val envelopes: List<ByteArray> = emptyList(),
        val legacy: Boolean = false,
    )

    private companion object {
        const val CLEARED = -1L
        const val RAW_SOURCE = -2L
        // 旧配置来自一个 BuildConfig 字符串常量，即使使用最短 HTTPS 根也达不到此数量。
        const val MAX_LEGACY_ENVELOPES = 8192
        // 多镜像并发刷新时保留各站原始信封，供中断重启后复核同修订分歧。
        const val MAX_MIRROR_ENVELOPES = 16
    }
}
