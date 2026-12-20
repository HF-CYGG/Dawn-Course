package com.dawncourse.core.data.organization

import android.content.Context
import com.dawncourse.core.data.local.startup.AndroidAtomicByteStore
import com.dawncourse.core.data.local.startup.AndroidKeystoreAesGcmKeyProvider
import com.dawncourse.core.data.local.startup.KeyEncryptionKeyResult
import com.dawncourse.core.domain.organization.OrganizationDevice
import com.dawncourse.core.domain.organization.OrganizationException
import com.dawncourse.core.domain.organization.OrganizationFailure
import com.dawncourse.core.domain.organization.OrganizationId
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

internal enum class IdentityAction { BOOTSTRAP, RECOVER }

internal class OrganizationSecrets(
    val device: OrganizationDevice? = null,
    val token: String? = null,
    val recovery: String? = null,
    val pending: IdentityMaterials? = null,
)

internal class IdentityMaterials(
    val action: IdentityAction,
    val token: String,
    val nextRecovery: String,
    val usedRecovery: String? = null,
)

internal fun generateOrganizationSecret(): String {
    val bytes = ByteArray(32)
    return try {
        SecureRandom().nextBytes(bytes)
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    } finally {
        bytes.fill(0)
    }
}

/** 原子保存 Keystore 信封；目录排除于应用备份、系统迁移和所有普通偏好。 */
internal class OrganizationIdentityStore(context: Context, origin: String) {
    private val context = context.applicationContext
    private val originBytes = origin.toByteArray(Charsets.UTF_8)
    private val suffix = MessageDigest.getInstance("SHA-256").digest(originBytes).joinToString("") { "%02x".format(it) }
    private val keyAlias = "dc.organization.identity.v1.$suffix"
    private val store by lazy { AndroidAtomicByteStore(File(this.context.noBackupFilesDir, "organization/$suffix.bin")) }
    private val keys = AndroidKeystoreAesGcmKeyProvider()

    fun read(): OrganizationSecrets = secure {
        store.withExclusiveLock {
            val envelope = store.readOrNull() ?: return@withExclusiveLock OrganizationSecrets()
            check(envelope.size in 30..MAX_BYTES && envelope[0] == VERSION)
            val existing = keys.getExisting(keyAlias) as? KeyEncryptionKeyResult.Available
                ?: throw OrganizationException(OrganizationFailure.STORAGE)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, existing.key, GCMParameterSpec(128, envelope.copyOfRange(1, 13)))
            cipher.updateAAD(originBytes)
            val clear = cipher.doFinal(envelope, 13, envelope.size - 13)
            try {
                decode(parseJson(clear.toString(Charsets.UTF_8)).asJsonObject)
            } finally {
                clear.fill(0)
            }
        }
    }

    fun write(value: OrganizationSecrets) = secure {
        val clear = encode(value).toString().toByteArray(Charsets.UTF_8)
        try {
            store.withExclusiveLock {
                val key = keys.getOrCreate(keyAlias) as? KeyEncryptionKeyResult.Available
                    ?: throw OrganizationException(OrganizationFailure.STORAGE)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key.key)
                cipher.updateAAD(originBytes)
                check(cipher.iv.size == 12)
                val envelope = byteArrayOf(VERSION) + cipher.iv + cipher.doFinal(clear)
                check(envelope.size <= MAX_BYTES)
                store.writeAtomically(envelope)
                check(store.readOrNull()?.contentEquals(envelope) == true)
            }
        } finally {
            clear.fill(0)
        }
    }

    private fun decode(obj: JsonObject): OrganizationSecrets {
        val active = obj.get("active")?.takeIf { it.isJsonObject }?.asJsonObject
        val pending = obj.get("pending")?.takeIf { it.isJsonObject }?.asJsonObject
        return OrganizationSecrets(
            device = active?.let { OrganizationDevice(OrganizationId(it.get("id").asString), Instant.parse(it.get("expiresAt").asString)) },
            token = obj.text("token"),
            recovery = obj.text("recovery"),
            pending = pending?.let {
                IdentityMaterials(IdentityAction.valueOf(it.get("action").asString), it.get("token").asString,
                    it.get("nextRecovery").asString, it.text("usedRecovery"))
            },
        )
    }

    private fun encode(value: OrganizationSecrets) = JsonObject().apply {
        value.device?.let { device ->
            add("active", JsonObject().apply {
                addProperty("id", device.id.value)
                addProperty("expiresAt", device.expiresAt.toString())
            })
        }
        value.token?.let { addProperty("token", it) }
        value.recovery?.let { addProperty("recovery", it) }
        value.pending?.let { pending ->
            add("pending", JsonObject().apply {
                addProperty("action", pending.action.name)
                addProperty("token", pending.token)
                addProperty("nextRecovery", pending.nextRecovery)
                pending.usedRecovery?.let { addProperty("usedRecovery", it) }
            })
        }
    }

    private fun JsonObject.text(key: String): String? = get(key)?.asString

    private inline fun <T> secure(operation: () -> T): T = try {
        operation()
    } catch (failure: Exception) {
        if (failure is OrganizationException && failure.failure == OrganizationFailure.STORAGE) throw failure
        throw OrganizationException(OrganizationFailure.STORAGE)
    }

    private companion object {
        const val VERSION: Byte = 1
        const val MAX_BYTES = 8192
    }
}
