package com.dawncourse.core.data.repository

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant

/** 刷新中断或镜像分歧的恢复证据，与签名目录共用免备份目录及原子写入。 */
internal class StaticAdapterRefreshGuard(
    private val file: File,
    private val maxEnvelopes: Int,
    private val syncParent: (File) -> Unit,
) {
    fun read(): Attempt? {
        if (Files.notExists(file.toPath())) return null
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val floor = input.readLong()
            if (floor == CLEARED) {
                require(input.read() == -1)
                return@use null
            }
            require(floor >= 0)
            val receivedAt = Instant.ofEpochSecond(input.readLong())
            val count = input.readInt()
            require(count in 0..maxEnvelopes)
            val envelopes = List(count) {
                val size = input.readInt()
                require(size in 1..STATIC_MANIFEST_LIMIT)
                ByteArray(size).also(input::readFully)
            }
            require(input.read() == -1)
            Attempt(floor, receivedAt, envelopes)
        }
    }

    fun write(attempt: Attempt?) = writeStaticCacheFile(file, syncParent) { stream ->
        DataOutputStream(stream.buffered()).apply {
            writeLong(attempt?.blockedThrough ?: CLEARED)
            if (attempt != null) {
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
     * @property receivedAt 复核镜像清单的设备时间上界。
     * @property envelopes 从镜像取得、仍须逐份验签的原信封。
     */
    data class Attempt(val blockedThrough: Long, val receivedAt: Instant, val envelopes: List<ByteArray> = emptyList())

    private companion object {
        const val CLEARED = -1L
    }
}
