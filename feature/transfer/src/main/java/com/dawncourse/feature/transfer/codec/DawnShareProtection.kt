package com.dawncourse.feature.transfer.codec

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 字节渠道的入站副本，只有读取与释放操作，不持有导入目标或仓库。 */
internal class ReceivedDawnShare(bytes: ByteArray) {
    private val owned = bytes.also {
        if (it.size > DawnShareProtection.MAX_ENVELOPE_BYTES) fail(DawnShareError.TOO_LARGE)
    }.copyOf()

    fun read(): DawnShareRead = DawnShareProtection.read(owned.inputStream())

    fun release() = owned.fill(0)
}

internal sealed interface DawnShareRead {
    data class Ready(val verified: VerifiedDawnShare) : DawnShareRead
    class Locked internal constructor(internal val envelope: ByteArray) : DawnShareRead
}

/** 文件信封 v1。调用端在 IO dispatcher 执行读、加密和解密。 */
internal object DawnShareProtection {
    const val MIN_PASSWORD_LENGTH = 8
    const val MAX_PASSWORD_LENGTH = 128
    private val magic = "DAWNSHRE".toByteArray(Charsets.US_ASCII)
    private const val VERSION: Byte = 1
    private const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val KEY_BITS = 256
    private const val HEADER_BYTES = 8 + 1 + Int.SIZE_BYTES + SALT_BYTES + NONCE_BYTES
    internal const val MAX_ENVELOPE_BYTES = DawnShareCodec.MAX_FILE_BYTES + HEADER_BYTES + TAG_BYTES

    fun read(input: InputStream): DawnShareRead {
        val bytes = try {
            boundedRead(input, MAX_ENVELOPE_BYTES)
        } catch (error: DawnShareException) {
            throw error
        } catch (error: IOException) {
            throw DawnShareException(DawnShareError.FILE_IO, error)
        }
        if (!hasMagic(bytes)) return DawnShareRead.Ready(DawnShareCodec.decode(bytes.inputStream()))
        parseHeader(bytes)
        return DawnShareRead.Locked(bytes)
    }

    fun protect(packageBytes: ByteArray, password: CharArray): ByteArray {
        if (packageBytes.size > DawnShareCodec.MAX_FILE_BYTES) fail(DawnShareError.TOO_LARGE)
        valid(packageBytes.isNotEmpty() && password.size in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH)
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES).put(magic).put(VERSION).putInt(ITERATIONS).put(salt).put(nonce).array()
        return try {
            header + cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, header).doFinal(packageBytes)
        } catch (error: GeneralSecurityException) {
            throw DawnShareException(DawnShareError.PROTECTION_UNAVAILABLE, error)
        }
    }

    fun unlock(file: DawnShareRead.Locked, password: CharArray): VerifiedDawnShare {
        if (password.isEmpty() || password.size > MAX_PASSWORD_LENGTH) fail(DawnShareError.PROTECTION_AUTH)
        val (header, salt, nonce) = parseHeader(file.envelope)
        val plaintext = try {
            val payloadSize = file.envelope.size - HEADER_BYTES
            cipher(Cipher.DECRYPT_MODE, password, salt, nonce, header).doFinal(file.envelope, HEADER_BYTES, payloadSize)
        } catch (error: BadPaddingException) {
            // 口令错误和信封认证失败共用同一种可重试结果。
            throw DawnShareException(DawnShareError.PROTECTION_AUTH)
        } catch (error: GeneralSecurityException) {
            throw DawnShareException(DawnShareError.PROTECTION_UNAVAILABLE, error)
        }
        return try {
            DawnShareCodec.decode(plaintext.inputStream())
        } finally {
            plaintext.fill(0)
        }
    }

    private fun hasMagic(bytes: ByteArray): Boolean = bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }

    private fun parseHeader(bytes: ByteArray): Header {
        if (bytes.size > MAX_ENVELOPE_BYTES) fail(DawnShareError.TOO_LARGE)
        valid(bytes.size > HEADER_BYTES + TAG_BYTES && hasMagic(bytes))
        val header = bytes.copyOf(HEADER_BYTES)
        val fields = ByteBuffer.wrap(header, magic.size, header.size - magic.size)
        if (fields.get() != VERSION) fail(DawnShareError.UNSUPPORTED_VERSION)
        // v1 只接受固定派生成本，避免不可信信封触发更耗时的派生。
        valid(fields.int == ITERATIONS)
        val salt = ByteArray(SALT_BYTES).also { fields.get(it) }
        val nonce = ByteArray(NONCE_BYTES).also { fields.get(it) }
        return Header(header, salt, nonce)
    }

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray, header: ByteArray): Cipher {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        val material = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(material, "AES"), GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, nonce))
                updateAAD(header)
            }
        } finally {
            material.fill(0)
        }
    }

    private data class Header(val bytes: ByteArray, val salt: ByteArray, val nonce: ByteArray)
}
