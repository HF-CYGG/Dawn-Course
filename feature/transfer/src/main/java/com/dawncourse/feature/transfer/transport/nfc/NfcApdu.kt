package com.dawncourse.feature.transfer.transport.nfc

import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Dawn Transfer 的 ISO-DEP 短 APDU 协议。应用标识也声明在 HCE 资源中。 */
internal object NfcApdu {
    const val AID = "F04441574E5452414E5346455201"
    private val aid = byteArrayOf(
        0xF0.toByte(), 0x44, 0x41, 0x57, 0x4E, 0x54, 0x52, 0x41, 0x4E, 0x53, 0x46, 0x45, 0x52, 0x01,
    )
    private const val VERSION = 1
    const val SESSION_SIZE = 16
    private const val DIGEST_SIZE = 32
    private const val IDENTITY_SIZE = 1 + SESSION_SIZE + DIGEST_SIZE + Int.SIZE_BYTES
    private const val SHORT_RESPONSE_MAX = 256
    private const val STATUS_SIZE = 2
    private const val CHUNK_HEADER = 2 * Int.SIZE_BYTES
    private const val CHUNK_MAX = SHORT_RESPONSE_MAX - CHUNK_HEADER
    private const val READ_SIZE = IDENTITY_SIZE + CHUNK_HEADER + 1
    private const val ACK_SIZE = IDENTITY_SIZE + Int.SIZE_BYTES
    private const val CLA = 0x80
    const val READ = 0x01
    const val ACK = 0x02
    const val OK = 0x9000
    const val BAD_LENGTH = 0x6700
    const val UNAVAILABLE = 0x6985
    const val BAD_DATA = 0x6A80
    const val BAD_AID = 0x6A82
    const val BAD_SEQUENCE = 0x6A86
    const val BAD_COMMAND = 0x6D00

    /** 会话标识随每次发送授权更新，摘要绑定这一份原始包。 */
    class Identity(val session: ByteArray, val digest: ByteArray, val total: Int) {
        fun matches(other: Identity): Boolean =
            total == other.total && session.contentEquals(other.session) && digest.contentEquals(other.digest)
    }

    /** 序号与字节偏移同时绑定短块，重试须匹配原请求。 */
    data class Window(val sequence: Int, val offset: Int, val count: Int)

    fun select(): ByteArray = byteArrayOf(0, 0xA4.toByte(), 4, 0, aid.size.toByte()) + aid + IDENTITY_SIZE.toByte()

    fun isSelect(command: ByteArray): Boolean = command.size >= 2 && command[0] == 0.toByte() &&
        command[1] == 0xA4.toByte()

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun identityBytes(identity: Identity): ByteArray = ByteBuffer.allocate(IDENTITY_SIZE)
        .put(VERSION.toByte()).put(identity.session).put(identity.digest).putInt(identity.total).array()

    fun readIdentity(body: ByteBuffer, maxBytes: Int): Identity {
        requireFrame(body.remaining() >= IDENTITY_SIZE)
        requireFrame(body.get().toInt() == VERSION)
        val session = ByteArray(SESSION_SIZE).also { body.get(it) }
        val digest = ByteArray(DIGEST_SIZE).also { body.get(it) }
        val total = body.int
        requireFrame(total in 1..maxBytes)
        return Identity(session, digest, total)
    }

    fun readIdentity(response: ByteArray, maxBytes: Int): Identity =
        readIdentity(responseBody(response, IDENTITY_SIZE), maxBytes)

    /** 命令与响应均受设备预算约束，优先采用设备可承担的最大短块。 */
    fun chunkLimit(deviceLimit: Int): Int {
        requireFrame(deviceLimit >= 6 + READ_SIZE)
        return minOf(CHUNK_MAX, deviceLimit - STATUS_SIZE - CHUNK_HEADER)
    }

    fun read(identity: Identity, window: Window): ByteArray = ByteBuffer.allocate(6 + READ_SIZE)
        .putHeader(READ, READ_SIZE).put(identityBytes(identity))
        .putInt(window.sequence).putInt(window.offset).put(window.count.toByte())
        .put((CHUNK_HEADER + window.count).toByte()).array()

    fun ack(identity: Identity, nextSequence: Int): ByteArray = ByteBuffer.allocate(5 + ACK_SIZE)
        .putHeader(ACK, ACK_SIZE).put(identityBytes(identity)).putInt(nextSequence).array()

    fun commandBody(command: ByteArray, instruction: Int): ByteBuffer {
        val reading = instruction == READ
        val size = if (reading) READ_SIZE else ACK_SIZE
        requireFrame(command.size == 5 + size + (if (reading) 1 else 0), BAD_LENGTH)
        requireFrame(
            command[0].toInt() and 0xFF == CLA && command[1].toInt() == instruction &&
                command[2] == 0.toByte() && command[3] == 0.toByte(),
            BAD_COMMAND,
        )
        requireFrame(command[4].toInt() and 0xFF == size, BAD_LENGTH)
        return ByteBuffer.wrap(command, 5, size)
    }

    fun readWindow(body: ByteBuffer, command: ByteArray, total: Int): Window {
        val window = Window(body.int, body.int, body.get().toInt() and 0xFF)
        requireFrame(window.sequence >= 0 && window.offset in 0 until total, BAD_SEQUENCE)
        requireFrame(window.count in 1..minOf(CHUNK_MAX, total - window.offset))
        val expectedLe = (CHUNK_HEADER + window.count) and 0xFF
        requireFrame(command.last().toInt() and 0xFF == expectedLe, BAD_LENGTH)
        return window
    }

    fun chunk(bytes: ByteArray, window: Window): ByteArray =
        ByteBuffer.allocate(CHUNK_HEADER + window.count + STATUS_SIZE)
            .putInt(window.sequence).putInt(window.offset).put(bytes, window.offset, window.count)
            .putShort(OK.toShort()).array()

    fun appendChunk(response: ByteArray, window: Window, target: ByteArray) {
        val body = responseBody(response, CHUNK_HEADER + window.count)
        requireFrame(body.int == window.sequence && body.int == window.offset, BAD_SEQUENCE)
        body.get(target, window.offset, window.count)
    }

    fun confirmAck(response: ByteArray) {
        responseBody(response, 0)
    }

    fun status(value: Int): ByteArray = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun responseBody(response: ByteArray, expected: Int): ByteBuffer {
        requireFrame(response.size >= STATUS_SIZE, BAD_LENGTH)
        val status = ((response[response.size - 2].toInt() and 0xFF) shl 8) or (response.last().toInt() and 0xFF)
        requireFrame(status == OK, status)
        requireFrame(response.size == expected + STATUS_SIZE, BAD_LENGTH)
        return ByteBuffer.wrap(response, 0, expected)
    }

    private fun ByteBuffer.putHeader(instruction: Int, size: Int): ByteBuffer =
        put(CLA.toByte()).put(instruction.toByte()).putShort(0).put(size.toByte())
}

/** 远端数据或状态与当前协议约定不符。 */
internal class NfcFrameException(val status: Int) : Exception()

internal fun requireFrame(condition: Boolean, status: Int = NfcApdu.BAD_DATA) {
    if (!condition) throw NfcFrameException(status)
}

/** 前台发送权持有此副本。仅保留最后一个已发送块以应对射频回复丢失。 */
internal class NfcOffer(
    bytes: ByteArray,
    session: ByteArray,
    private val expiresAt: Long,
    private val onReceived: () -> Unit,
) {
    private val identity = NfcApdu.Identity(session, NfcApdu.sha256(bytes), bytes.size)
    private var data: ByteArray? = bytes
    private var selected = false
    private var type4: NfcType4? = null
    private var type4Selected = false
    private var previous: NfcApdu.Window? = null
    private var nextSequence = 0
    private var nextOffset = 0
    private var acknowledged = false
    private var closed = false

    fun enableDiscovery() {
        if (!closed && !acknowledged) type4 = NfcType4(identity.session)
    }

    fun process(command: ByteArray, now: Long): ByteArray {
        if (now >= expiresAt) close()
        if (closed) return NfcApdu.status(NfcApdu.UNAVAILABLE)
        return try {
            if (NfcApdu.isSelect(command) && (!type4Selected || command.getOrNull(2) == 4.toByte())) {
                deselect()
                when {
                    command.contentEquals(NfcApdu.select()) -> {
                        selected = true
                        NfcApdu.identityBytes(identity) + NfcApdu.status(NfcApdu.OK)
                    }
                    type4 != null && NfcType4.selectsApplication(command) -> {
                        type4Selected = true
                        NfcApdu.status(NfcApdu.OK)
                    }
                    else -> throw NfcFrameException(NfcApdu.BAD_AID)
                }
            } else if (type4Selected) {
                checkNotNull(type4).process(command)
            } else {
                requireFrame(selected, NfcApdu.UNAVAILABLE)
                when (command.getOrNull(1)?.toInt()) {
                    NfcApdu.READ -> read(command)
                    NfcApdu.ACK -> acknowledge(command)
                    else -> throw NfcFrameException(NfcApdu.BAD_COMMAND)
                }
            }
        } catch (invalid: NfcFrameException) {
            NfcApdu.status(invalid.status)
        }
    }

    private fun read(command: ByteArray): ByteArray {
        val payload = data ?: throw NfcFrameException(NfcApdu.UNAVAILABLE)
        val body = checkedIdentity(command, NfcApdu.READ)
        val window = NfcApdu.readWindow(body, command, identity.total)
        if (window != previous) {
            requireFrame(window.sequence == nextSequence && window.offset == nextOffset, NfcApdu.BAD_SEQUENCE)
            previous = window
            nextSequence++
            nextOffset += window.count
        }
        return NfcApdu.chunk(payload, window)
    }

    private fun acknowledge(command: ByteArray): ByteArray {
        val body = checkedIdentity(command, NfcApdu.ACK)
        requireFrame(nextOffset == identity.total && body.int == nextSequence, NfcApdu.BAD_SEQUENCE)
        if (!acknowledged) {
            acknowledged = true
            type4 = null
            releaseData()
            onReceived()
        }
        return NfcApdu.status(NfcApdu.OK)
    }

    private fun checkedIdentity(command: ByteArray, instruction: Int): ByteBuffer {
        val body = NfcApdu.commandBody(command, instruction)
        requireFrame(identity.matches(NfcApdu.readIdentity(body, identity.total)), NfcApdu.UNAVAILABLE)
        return body
    }

    fun deselect() {
        // 射频断开只清除选中态，同一发送会话仍可从最后一个短块继续。
        selected = false
        type4Selected = false
        type4?.deselect()
    }

    fun close() {
        closed = true
        deselect()
        type4 = null
        releaseData()
        identity.session.fill(0)
        identity.digest.fill(0)
    }

    private fun releaseData() {
        data?.fill(0)
        data = null
    }
}

/** 单一接收工作协程持有的重组状态。普通链路中断保留已验过序号的短块。 */
internal class NfcDownload(private val maxBytes: Int) {
    private var identity: NfcApdu.Identity? = null
    private var bytes: ByteArray? = null
    private var sequence = 0
    var offset = 0
        private set
    val total: Int get() = identity?.total ?: 0

    fun read(
        deviceLimit: Int,
        transceive: (ByteArray) -> ByteArray,
        expectedSession: ByteArray? = null,
        onProgress: (received: Int, total: Int) -> Unit = { _, _ -> },
    ): ByteArray {
        val limit = NfcApdu.chunkLimit(deviceLimit)
        val existing = identity
        val offered = NfcApdu.readIdentity(transceive(NfcApdu.select()), maxBytes)
        // 桌面交接只续接 NDEF 标记对应的同一包。前台手动收件仍能切换发送端。
        if (expectedSession != null) {
            requireFrame(expectedSession.contentEquals(offered.session), NfcApdu.BAD_AID)
            requireFrame(existing == null || existing.matches(offered), NfcApdu.BAD_DATA)
        }
        val current = if (existing != null && existing.matches(offered)) {
            existing
        } else {
            clear()
            bytes = ByteArray(offered.total)
            identity = offered
            offered
        }
        val target = checkNotNull(bytes)
        onProgress(offset, current.total)
        while (offset < current.total) {
            val window = NfcApdu.Window(sequence, offset, minOf(limit, current.total - offset))
            val response = transceive(NfcApdu.read(current, window))
            try {
                NfcApdu.appendChunk(response, window, target)
            } finally {
                response.fill(0)
            }
            offset += window.count
            sequence++
            onProgress(offset, current.total)
        }
        if (offset != target.size || !MessageDigest.isEqual(NfcApdu.sha256(target), current.digest)) {
            clear()
            throw NfcFrameException(NfcApdu.BAD_DATA)
        }
        try {
            // 回执仅确认字节。射频在此时移开也不影响本地已完整验证的副本。
            NfcApdu.confirmAck(transceive(NfcApdu.ack(current, sequence)))
        } catch (_: IOException) {
            // 接收者仍可进入预览，发送者继续显示尚未确认。
        } catch (_: NfcFrameException) {
            // 发送端可能在摘要计算期间结束了会话。
        }
        bytes = null
        clear()
        return target
    }

    fun clear() {
        bytes?.fill(0)
        bytes = null
        identity?.session?.fill(0)
        identity?.digest?.fill(0)
        identity = null
        offset = 0
        sequence = 0
    }
}
