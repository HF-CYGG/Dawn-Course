package com.dawncourse.feature.transfer.transport.ble

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val BLE_BLOCK_BYTES = 16 * 1024
internal const val BLE_DIGEST_BYTES = 32
internal const val BLE_FRAME_MAX = BLE_BLOCK_BYTES + 32

internal class BleProtocolException : Exception()

internal fun bleRequire(valid: Boolean) {
    if (!valid) throw BleProtocolException()
}

internal fun bleHash(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
internal fun bleEqual(first: ByteArray, second: ByteArray): Boolean = MessageDigest.isEqual(first, second)
internal fun bleInt(value: Int): ByteArray = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(value).array()

private val random = SecureRandom()
private val base64 = Base64.getUrlEncoder().withoutPadding()

internal fun bleKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
    initialize(ECGenParameterSpec("secp256r1"))
}.generateKeyPair()

private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

/** 票据含 128 位随机密钥与 128 位发送公钥指纹。广播仅使用指纹的发现前缀。 */
internal class BleTicket private constructor(
    private val fingerprint: ByteArray,
    internal val secret: ByteArray,
) {
    val discovery: ByteArray get() = fingerprint.copyOf(8)
    fun matches(publicKey: ByteArray): Boolean = bleEqual(bleHash(publicKey).copyOf(16), fingerprint)
    fun text(): String = base64.encodeToString(fingerprint + secret)

    fun clear() = secret.fill(0)

    companion object {
        const val QR_PREFIX = "dawnble1:"
        private const val TEXT_LENGTH = 43

        fun create(key: KeyPair): BleTicket = BleTicket(bleHash(key.public.encoded).copyOf(16), randomBytes(16))

        fun parse(input: String): BleTicket? {
            if (input.length > 100) return null
            val text = input.filterNot(Char::isWhitespace).removePrefix(QR_PREFIX)
            if (text.length != TEXT_LENGTH) return null
            val decoded = try {
                Base64.getUrlDecoder().decode(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return try {
                if (decoded.size != 32 || base64.encodeToString(decoded) != text) return null
                BleTicket(decoded.copyOfRange(0, 16), decoded.copyOfRange(16, 32))
            } finally {
                decoded.fill(0)
            }
        }
    }
}

internal class BleHello private constructor(val bytes: ByteArray, val publicKey: ByteArray) {
    companion object {
        private const val NONCE_BYTES = 16
        private const val VERSION: Byte = 1

        fun create(key: KeyPair): BleHello = parse(byteArrayOf(VERSION) + randomBytes(NONCE_BYTES) + key.public.encoded)

        fun parse(bytes: ByteArray): BleHello {
            bleRequire(bytes.size in 80..145 && bytes[0] == VERSION)
            return BleHello(bytes, bytes.copyOfRange(1 + NONCE_BYTES, bytes.size))
        }
    }
}

private fun hmac(key: ByteArray, bytes: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(bytes)
    }

/** P-256 ECDH 与票据密钥经 HKDF-SHA256 绑定有序握手。每个连接独立派生双向密钥。 */
internal class BleKeys private constructor(
    private val transcript: ByteArray,
    private val clientKey: ByteArray,
    private val serverKey: ByteArray,
    val proof: ByteArray,
    private val receiving: Boolean,
) {
    private var outgoing = 0L
    private var incoming = 0L

    fun seal(bytes: ByteArray, packageDigest: ByteArray? = null): ByteArray =
        crypt(Cipher.ENCRYPT_MODE, if (receiving) clientKey else serverKey, outgoing, bytes, packageDigest)
            .also { outgoing++ }

    fun open(bytes: ByteArray, packageDigest: ByteArray? = null): ByteArray =
        crypt(Cipher.DECRYPT_MODE, if (receiving) serverKey else clientKey, incoming, bytes, packageDigest)
            .also { incoming++ }

    fun close() {
        clientKey.fill(0)
        serverKey.fill(0)
        proof.fill(0)
    }

    private fun crypt(mode: Int, key: ByteArray, sequence: Long, bytes: ByteArray, digest: ByteArray?): ByteArray {
        bleRequire(sequence >= 0)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                val nonce = ByteBuffer.allocate(12).putInt(0).putLong(sequence).array()
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(transcript)
                if (digest != null) updateAAD(digest)
                doFinal(bytes)
            }
        } catch (_: GeneralSecurityException) {
            throw BleProtocolException()
        }
    }

    companion object {
        fun derive(
            ticket: BleTicket,
            own: KeyPair,
            client: BleHello,
            server: BleHello,
            receiving: Boolean,
        ): BleKeys {
            bleRequire(ticket.matches(server.publicKey))
            val encoded = if (receiving) server.publicKey else client.publicKey
            val shared = try {
                val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded)) as? ECPublicKey
                    ?: throw BleProtocolException()
                val expected = (own.public as ECPublicKey).params
                val actual = peer.params
                bleRequire(actual.curve == expected.curve && actual.generator == expected.generator &&
                    actual.order == expected.order && actual.cofactor == expected.cofactor)
                KeyAgreement.getInstance("ECDH").run {
                    init(own.private)
                    doPhase(peer, true)
                    generateSecret()
                }
            } catch (_: GeneralSecurityException) {
                throw BleProtocolException()
            }
            val transcript = bleHash("DawnTransfer/BLE/1".encodeToByteArray() +
                bleInt(client.bytes.size) + client.bytes + bleInt(server.bytes.size) + server.bytes)
            val prk = try {
                hmac(ticket.secret, shared)
            } finally {
                shared.fill(0)
            }
            try {
                // RFC 5869 的单块 Expand。用途标签与完整握手摘要作为 info。
                fun expand(label: String) = hmac(prk, label.encodeToByteArray() + transcript + byteArrayOf(1))
                val proofKey = expand("client authentication")
                val proof = try {
                    hmac(proofKey, transcript)
                } finally {
                    proofKey.fill(0)
                }
                return BleKeys(transcript, expand("to sender"), expand("to receiver"), proof, receiving)
            } finally {
                prk.fill(0)
            }
        }
    }
}

/** 单个 ATT 操作内可携带部分帧。每帧有尺寸上限，拒绝空片和越界尾部。 */
internal class BleFrameReader(private val limit: Int) {
    private val header = ByteArray(Int.SIZE_BYTES)
    private var headerBytes = 0
    private var body: ByteArray? = null
    private var bodyBytes = 0

    fun append(chunk: ByteArray): ByteArray? {
        bleRequire(chunk.isNotEmpty())
        var offset = 0
        if (headerBytes < header.size) {
            offset = minOf(header.size - headerBytes, chunk.size)
            chunk.copyInto(header, headerBytes, 0, offset)
            headerBytes += offset
            if (headerBytes < header.size) return null
            val length = ByteBuffer.wrap(header).int
            bleRequire(length in 1..limit)
            body = ByteArray(length)
        }
        val target = body ?: throw BleProtocolException()
        val count = chunk.size - offset
        bleRequire(count <= target.size - bodyBytes)
        chunk.copyInto(target, bodyBytes, offset)
        bodyBytes += count
        if (bodyBytes < target.size) return null
        headerBytes = 0
        body = null
        bodyBytes = 0
        return target
    }
}

internal fun bleFrame(payload: ByteArray): ByteArray = bleInt(payload.size) + payload

internal object BleWire {
    const val WAIT: Byte = 1
    const val MANIFEST: Byte = 2
    const val UNAVAILABLE: Byte = 3

    fun writeLimit(mtu: Int): Int = (mtu - 3).coerceIn(20, 512)

    // 小于 ATT 长读阈值，防止系统自动发出 Read Blob。
    fun readLimit(mtu: Int): Int = (mtu - 2).coerceIn(21, 511)

    fun block(packageBytes: ByteArray, offset: Int): ByteArray {
        bleRequire(offset in packageBytes.indices)
        return ByteBuffer.allocate(Int.SIZE_BYTES + minOf(BLE_BLOCK_BYTES, packageBytes.size - offset))
            .putInt(offset)
            .put(packageBytes, offset, minOf(BLE_BLOCK_BYTES, packageBytes.size - offset))
            .array()
    }
}

/** 断线时只保留已完整认证的块。换包、乱序和最终摘要不符都中止交付。 */
internal class BleDownload(private val maxSize: Int) {
    var digest: ByteArray? = null
        private set
    private var bytes: ByteArray? = null
    var offset: Int = 0
        private set
    val size: Int get() = bytes?.size ?: 0

    fun manifest(size: Int, digest: ByteArray) {
        bleRequire(size in 1..maxSize && digest.size == BLE_DIGEST_BYTES)
        val current = this.digest
        if (current != null) {
            bleRequire(this.size == size && bleEqual(current, digest))
        } else {
            this.digest = digest.copyOf()
            bytes = ByteArray(size)
        }
    }

    fun append(block: ByteArray) {
        val target = bytes ?: throw BleProtocolException()
        val count = minOf(BLE_BLOCK_BYTES, target.size - offset)
        bleRequire(count > 0 && block.size == Int.SIZE_BYTES + count && ByteBuffer.wrap(block).int == offset)
        block.copyInto(target, offset, Int.SIZE_BYTES)
        offset += count
    }

    fun verifiedBytes(): ByteArray {
        val result = bytes ?: throw BleProtocolException()
        val expected = digest ?: throw BleProtocolException()
        bleRequire(offset == result.size && bleEqual(bleHash(result), expected))
        return result
    }

    fun clear() {
        bytes?.fill(0)
        bytes = null
        offset = 0
        digest?.fill(0)
        digest = null
    }
}

internal enum class BleReceipt(val wire: Byte) {
    /** 导入路由已接管收齐的包。 */
    RECEIVED(1),
    /** 包等待密码解锁。 */
    LOCKED(2),
    /** 导入路由已完成包验证。 */
    VERIFIED(3),
    /** 导入路由已取得成功回执。 */
    IMPORTED(4),
    /** 导入路由拒绝了包。 */
    REJECTED(5);

    fun follows(previous: BleReceipt?): Boolean = when (this) {
        RECEIVED -> previous == null
        LOCKED -> previous == RECEIVED
        VERIFIED -> previous == RECEIVED || previous == LOCKED
        IMPORTED -> previous == VERIFIED
        REJECTED -> previous == RECEIVED || previous == LOCKED
    }

    val terminal: Boolean get() = this == IMPORTED || this == REJECTED
}

/** 准入使用已验证的临时公钥身份。队列按认证次序晋升，交付后释放下载槽。 */
internal class BleAdmissions(private val capacity: Int = 2, private val queueCapacity: Int = 4) {
    private class Delivery(val number: Int, var sent: Int = 0, var received: Boolean = false)

    private val active = linkedSetOf<String>()
    private val waiting = linkedSetOf<String>()
    private val deliveries = mutableMapOf<String, Delivery>()

    fun join(identity: String): Int? {
        val prior = deliveries[identity]
        if (prior?.received == true || identity in active || identity in waiting) return null
        if (prior == null && deliveries.size >= 32) return null
        if (active.size < capacity) active.add(identity)
        else if (waiting.size < queueCapacity) waiting.add(identity)
        else return null
        return deliveries.getOrPut(identity) { Delivery(deliveries.size + 1) }.number
    }

    fun position(identity: String): Int {
        if (identity in active) return 0
        val index = waiting.indexOf(identity)
        return if (index < 0) -1 else index + 1
    }

    fun canResume(identity: String, offset: Int): Boolean =
        identity in active && offset in 0..(deliveries[identity]?.sent ?: -1)

    fun sent(identity: String, offset: Int) {
        val delivery = deliveries[identity] ?: return
        if (identity in active) delivery.sent = maxOf(delivery.sent, offset)
    }

    fun received(identity: String) {
        deliveries[identity]?.received = true
        leave(identity)
    }

    fun leave(identity: String) {
        waiting.remove(identity)
        if (active.remove(identity)) waiting.firstOrNull()?.let {
            waiting.remove(it)
            active.add(it)
        }
    }
}
