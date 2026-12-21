package com.dawncourse.feature.transfer.transport.qr

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * 定义无网二维码的独立外层帧。包格式与导入校验交给 .dawnshare 编解码器，
 * BLE / LAN 的配对文本直接使用 [QrSymbols]。
 *
 * v1 帧由 `DCQR:` 和无填充的 Base64 URL 字符串组成。二进制头按大端序排列：
 * 版本（1 字节）、会话 UUID（16）、包字节数（4）、总帧数（1）、0-based 帧索引（1）、
 * 整包 SHA-256（32），最后跟随该帧的原始数据。
 */
internal object QrTransferFrames {
    private const val PREFIX = "DCQR:"
    private const val VERSION = 1
    private const val DIGEST_BYTES = 32
    private const val HEADER_BYTES = 1 + 16 + 4 + 1 + 1 + DIGEST_BYTES
    private const val CHUNK_BYTES = 384
    private const val MAX_FRAMES = 32
    const val MAX_BYTES = CHUNK_BYTES * MAX_FRAMES
    private val maxFrameChars = PREFIX.length + ((HEADER_BYTES + CHUNK_BYTES) * 4 + 2) / 3

    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(bytes: ByteArray): List<String> {
        require(bytes.size in 1..MAX_BYTES)
        val session = UUID.randomUUID()
        val digest = sha256(bytes)
        val count = frameCount(bytes.size)
        return List(count) { index ->
            val packed = ByteBuffer.allocate(HEADER_BYTES + chunkSize(bytes.size, index))
                .put(VERSION.toByte())
                .putLong(session.mostSignificantBits)
                .putLong(session.leastSignificantBits)
                .putInt(bytes.size)
                .put(count.toByte())
                .put(index.toByte())
                .put(digest)
                .put(bytes, index * CHUNK_BYTES, chunkSize(bytes.size, index))
            PREFIX + encoder.encodeToString(packed.array())
        }
    }

    private fun parse(text: String, maxBytes: Int): Frame? {
        if (text.length > maxFrameChars || !text.startsWith(PREFIX)) return null
        val raw = try {
            decoder.decode(text.substring(PREFIX.length))
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (raw.size <= HEADER_BYTES) return null
        val input = ByteBuffer.wrap(raw)
        if (input.get().toInt() != VERSION) return null
        val session = UUID(input.long, input.long)
        val size = input.int
        val count = input.get().toInt()
        val index = input.get().toInt()
        if (size !in 1..minOf(maxBytes, MAX_BYTES) || count !in 1..MAX_FRAMES || count != frameCount(size) ||
            index !in 0 until count || raw.size != HEADER_BYTES + chunkSize(size, index)
        ) return null
        val digest = ByteArray(DIGEST_BYTES).also { input.get(it) }
        val chunk = ByteArray(input.remaining()).also { input.get(it) }
        return Frame(session, size, count, index, digest, chunk)
    }

    private fun frameCount(size: Int) = (size + CHUNK_BYTES - 1) / CHUNK_BYTES

    private fun chunkSize(size: Int, index: Int) = minOf(CHUNK_BYTES, size - index * CHUNK_BYTES)

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class Frame(
        /** 一次发送的临时标识。 */
        val session: UUID,
        /** 所有帧声明的完整数据长度，单位为字节。 */
        val size: Int,
        /** 完整包所需帧数。 */
        val count: Int,
        /** 帧在包中的 0-based 索引。 */
        val index: Int,
        /** 全部包字节拼合后的 SHA-256。 */
        val digest: ByteArray,
        /** 当前帧对应的连续数据区间。 */
        val chunk: ByteArray,
    )

    sealed interface Scan {
        /** 输入不属于活动包、无法识别或已扫描。保留当前进度。 */
        data object Ignored : Scan
        /** 接受一帧，等待其余帧。 */
        data class Progress(val received: Int, val total: Int) : Scan
        /** 收齐且摘要匹配的包，字节所有权转交给调用方。 */
        data class Complete(val bytes: ByteArray) : Scan
        /** 收齐后完整性校验失败，需要用户重新开始。 */
        data object Corrupt : Scan
    }

    /**
     * 仅在同一线程拼装一个会话。首个合法帧锁定会话与元数据，已接收索引不会被重复帧覆盖。
     * SHA-256 校验传输完整性。包结构与信任判断由已有导入流程负责。
     */
    class Assembler(private val maxBytes: Int = MAX_BYTES) {
        private var active: Pending? = null
        private var finished = false
        private var lastIndex: Int? = null

        fun add(text: String): Scan {
            if (finished) return Scan.Ignored
            val frame = parse(text, maxBytes) ?: return Scan.Ignored
            val pending = active ?: Pending(frame).also { active = it }
            if (!pending.matches(frame) || pending.seen[frame.index]) return Scan.Ignored
            frame.chunk.copyInto(pending.bytes, destinationOffset = frame.index * CHUNK_BYTES)
            pending.seen[frame.index] = true
            pending.received += 1
            lastIndex = frame.index
            if (pending.received < frame.count) return Scan.Progress(pending.received, frame.count)

            finished = true
            active = null
            if (MessageDigest.isEqual(pending.digest, sha256(pending.bytes))) return Scan.Complete(pending.bytes)
            pending.bytes.fill(0)
            return Scan.Corrupt
        }

        /** 返回当前未完成会话已接受的 0-based 帧索引集合；空闲或结束后返回空集。 */
        fun receivedFrameIndices(): Set<Int> {
            val seen = active?.seen ?: return emptySet()
            return buildSet {
                for (index in seen.indices) {
                    if (seen[index]) add(index)
                }
            }
        }

        /** 返回最近一次被接受帧的 0-based 索引；尚未接受或已重置时返回 `null`。 */
        fun lastReceivedFrameIndex(): Int? = lastIndex

        fun reset() {
            active?.bytes?.fill(0)
            active = null
            finished = false
            lastIndex = null
        }

        private class Pending(first: Frame) {
            private val session = first.session
            val digest = first.digest
            val bytes = ByteArray(first.size)
            val seen = BooleanArray(first.count)
            var received = 0

            fun matches(frame: Frame): Boolean =
                session == frame.session && frame.size == bytes.size && frame.count == seen.size &&
                    digest.contentEquals(frame.digest)
        }
    }
}
