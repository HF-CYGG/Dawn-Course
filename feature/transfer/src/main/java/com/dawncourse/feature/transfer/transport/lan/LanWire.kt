package com.dawncourse.feature.transfer.transport.lan

import com.dawncourse.feature.transfer.TransferReceiptStage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

internal enum class LanFailure {
    PERMISSION, NO_LINK, INVALID_PAIRING, WRONG_NETWORK, CONNECTION, IDENTITY, EXPIRED, INVALID_PACKAGE, BUSY,
}

internal class LanException(val failure: LanFailure) : IOException()

/** 截止与通过认证的连接争用同一个状态，只允许一条连接接管当次配对。 */
internal class LanAdmission {
    private enum class State { OPEN, CLAIMED, EXPIRED }
    private val state = AtomicReference(State.OPEN)
    val isOpen: Boolean get() = state.get() == State.OPEN
    val isExpired: Boolean get() = state.get() == State.EXPIRED
    fun claim(): Boolean = state.compareAndSet(State.OPEN, State.CLAIMED)
    fun expire(): Boolean = state.compareAndSet(State.OPEN, State.EXPIRED)
}

/** 配对串包含固定长度的 v1 字段。服务标识与令牌分别生成，只有前者可以公布。 */
internal class LanPairing private constructor(
    val serviceId: ByteArray,
    val address: Inet4Address,
    val port: Int,
    val pin: ByteArray,
    val token: ByteArray,
) {
    val serviceName: String get() = "Dawn-${encoder.encodeToString(serviceId)}"

    fun encode(): String {
        val fields = ByteBuffer.allocate(SIZE).put(VERSION.toByte()).put(serviceId)
            .put(address.address).putShort(port.toShort()).put(pin).put(token).array()
        return try {
            PREFIX + encoder.encodeToString(fields)
        } finally {
            fields.fill(0)
        }
    }

    fun erase() = token.fill(0)

    companion object {
        private const val PREFIX = "dawn-lan:"
        private const val VERSION = 1
        private const val ID_BYTES = 12
        const val TOKEN_BYTES = 24
        const val DIGEST_BYTES = 32
        private const val SIZE = 1 + ID_BYTES + 4 + 2 + DIGEST_BYTES + TOKEN_BYTES
        val TEXT_LENGTH = PREFIX.length + (SIZE * 8 + 5) / 6
        private val encoder = Base64.getUrlEncoder().withoutPadding()
        private val decoder = Base64.getUrlDecoder()
        private val alphabet = Regex("[A-Za-z0-9_-]+")

        fun create(address: Inet4Address, port: Int, pin: ByteArray, random: SecureRandom): LanPairing {
            require(address.isLanAddress() && port in 1..65535 && pin.size == DIGEST_BYTES)
            return LanPairing(ByteArray(ID_BYTES).also(random::nextBytes), address, port, pin,
                ByteArray(TOKEN_BYTES).also(random::nextBytes))
        }

        fun parse(text: String): LanPairing {
            if (text.length != TEXT_LENGTH || !text.startsWith(PREFIX)) invalidPairing()
            val encoded = text.drop(PREFIX.length)
            if (!alphabet.matches(encoded)) invalidPairing()
            val bytes = decoder.decode(encoded)
            try {
                if (bytes.size != SIZE || encoder.encodeToString(bytes) != encoded) invalidPairing()
                val fields = ByteBuffer.wrap(bytes)
                if (fields.get().toInt() != VERSION) invalidPairing()
                val id = ByteArray(ID_BYTES).also { fields.get(it) }
                val address = InetAddress.getByAddress(ByteArray(4).also { fields.get(it) }) as Inet4Address
                val port = fields.short.toInt() and 0xffff
                if (!address.isLanAddress() || port == 0) invalidPairing()
                val pin = ByteArray(DIGEST_BYTES).also { fields.get(it) }
                val token = ByteArray(TOKEN_BYTES).also { fields.get(it) }
                return LanPairing(id, address, port, pin, token)
            } finally {
                bytes.fill(0)
            }
        }

        private fun invalidPairing(): Nothing = throw LanException(LanFailure.INVALID_PAIRING)
    }
}

/** 只允许 RFC 1918 或 IPv4 链路本地地址，随后还要核对选定接口的子网。 */
internal fun Inet4Address.isLanAddress(): Boolean = isSiteLocalAddress || isLinkLocalAddress

internal fun isLanPeer(local: Inet4Address, prefix: Int, peer: InetAddress): Boolean {
    if (peer !is Inet4Address || !peer.isLanAddress() || peer == local || prefix !in 1..30) return false
    val localBits = ByteBuffer.wrap(local.address).int
    val peerBits = ByteBuffer.wrap(peer.address).int
    val mask = -1 shl (32 - prefix)
    val host = peerBits and mask.inv()
    return (localBits and mask) == (peerBits and mask) && host != 0 && host != mask.inv()
}

/** TLS 内的 v1 顺序为配对请求、认证确认、长度、SHA-256、载荷、独立阶段回执。 */
internal object LanWire {
    private const val MAGIC = 0x444C4E31 // DLN1
    private const val AUTHENTICATED = 0x41
    private const val CHUNK_BYTES = 64 * 1024

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun request(out: DataOutputStream, token: ByteArray) {
        require(token.size == LanPairing.TOKEN_BYTES)
        out.writeInt(MAGIC)
        out.write(token)
        out.flush()
    }

    fun isAuthorized(input: DataInputStream, token: ByteArray): Boolean {
        if (input.readInt() != MAGIC) return false
        val offered = ByteArray(LanPairing.TOKEN_BYTES)
        return try {
            input.readFully(offered)
            MessageDigest.isEqual(offered, token)
        } finally {
            offered.fill(0)
        }
    }

    fun acknowledge(out: DataOutputStream) {
        out.writeByte(AUTHENTICATED)
        out.flush()
    }

    fun requireAcknowledgement(input: DataInputStream) {
        if (input.read() != AUTHENTICATED) throw LanException(LanFailure.EXPIRED)
    }

    fun send(out: DataOutputStream, bytes: ByteArray, digest: ByteArray, progress: (Float) -> Unit) {
        out.writeInt(bytes.size)
        out.write(digest)
        transferChunks(bytes.size, progress) { offset, count -> out.write(bytes, offset, count) }
        out.flush()
    }

    fun receive(input: DataInputStream, maxBytes: Int, progress: (Float) -> Unit): ByteArray {
        val length = input.readInt()
        if (length !in 1..maxBytes) throw LanException(LanFailure.INVALID_PACKAGE)
        val expected = ByteArray(LanPairing.DIGEST_BYTES).also { input.readFully(it) }
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(length)
        try {
            transferChunks(length, progress) { offset, count ->
                input.readFully(bytes, offset, count)
                digest.update(bytes, offset, count)
            }
            if (!MessageDigest.isEqual(expected, digest.digest())) throw LanException(LanFailure.INVALID_PACKAGE)
            return bytes
        } catch (failure: Exception) {
            bytes.fill(0)
            throw failure
        }
    }

    fun writeStage(out: DataOutputStream, stage: TransferReceiptStage) {
        out.writeByte(when (stage) {
            TransferReceiptStage.RECEIVED -> 1
            TransferReceiptStage.LOCKED -> 2
            TransferReceiptStage.VERIFIED -> 3
            TransferReceiptStage.IMPORTED -> 4
            TransferReceiptStage.REJECTED -> 5
        })
        out.flush()
    }

    fun readStage(input: DataInputStream, previous: TransferReceiptStage?): TransferReceiptStage? {
        val stage = when (input.read()) {
            -1 -> return null
            1 -> TransferReceiptStage.RECEIVED
            2 -> TransferReceiptStage.LOCKED
            3 -> TransferReceiptStage.VERIFIED
            4 -> TransferReceiptStage.IMPORTED
            5 -> TransferReceiptStage.REJECTED
            else -> throw LanException(LanFailure.INVALID_PACKAGE)
        }
        val valid = when (previous) {
            null -> stage == TransferReceiptStage.RECEIVED
            TransferReceiptStage.RECEIVED -> stage == TransferReceiptStage.LOCKED ||
                stage == TransferReceiptStage.VERIFIED || stage == TransferReceiptStage.REJECTED
            TransferReceiptStage.LOCKED -> stage == TransferReceiptStage.VERIFIED
            TransferReceiptStage.VERIFIED -> stage == TransferReceiptStage.IMPORTED
            TransferReceiptStage.IMPORTED, TransferReceiptStage.REJECTED -> false
        }
        if (!valid) throw LanException(LanFailure.INVALID_PACKAGE)
        return stage
    }

    fun terminal(stage: TransferReceiptStage): Boolean =
        stage == TransferReceiptStage.IMPORTED || stage == TransferReceiptStage.REJECTED

    private inline fun transferChunks(size: Int, progress: (Float) -> Unit, transfer: (Int, Int) -> Unit) {
        var offset = 0
        while (offset < size) {
            val count = minOf(CHUNK_BYTES, size - offset)
            transfer(offset, count)
            offset += count
            progress(offset.toFloat() / size)
        }
    }
}
