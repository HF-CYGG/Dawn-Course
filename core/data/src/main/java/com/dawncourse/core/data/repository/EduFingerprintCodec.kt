package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.model.EduFingerprintSignal
import com.dawncourse.core.domain.model.EduFingerprintSystem
import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduFingerprintVariant
import com.dawncourse.core.domain.model.EduProbeSignal
import com.dawncourse.core.domain.model.EduSchoolDomain
import com.dawncourse.core.domain.model.EduSignalKind
import com.dawncourse.core.domain.model.SchoolSystemType
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.net.URI
import java.time.Instant

/** 只解释签名通过后的 v1 载荷。可执行标志由 APK 再次校验。 */
internal class EduFingerprintCodec(private val rsa: ScriptRsaSignature) {
    fun decodeBundled(rules: ByteArray, domains: ByteArray?): EduFingerprintCatalog {
        val catalog = parse(readCatalogObject(rules))
        val localSchools = domains?.let {
            runCatching {
                val root = readCatalogObject(it)
                require(root.number("schemaVersion") == EduFingerprintV1.SCHEMA_VERSION)
                root.schools()
            }.getOrNull()
        }.orEmpty()
        return catalog.copy(schools = (catalog.schools + localSchools).distinct())
    }

    fun decodeSigned(envelope: ByteArray): SignedEduFingerprintCatalog {
        val payload = verifyRawCatalogPayload(envelope, rsa)
        return SignedEduFingerprintCatalog(parse(readCatalogObject(payload)), payload)
    }

    /** 静态发布的指纹正文由外层清单签名覆盖，探针仍通过 APK 白名单过滤。 */
    fun decodeStaticCatalog(bytes: ByteArray): EduFingerprintCatalog =
        parse(readCatalogObject(bytes, STATIC_RESOURCE_LIMIT))

    private fun parse(root: JsonObject): EduFingerprintCatalog {
        require(root.string("kind") == "dawn-edu-fingerprints")
        require(root.number("schemaVersion") == EduFingerprintV1.SCHEMA_VERSION)
        val revision = root.number("revision").also { require(it > 0) }
        val systems = root.array("systems", 32).mapNotNull { element ->
            val row = element.asJsonObject
            val type = row.string("systemType")?.let { name -> SchoolSystemType.entries.firstOrNull { it.name == name } }
                ?.takeUnless { it == SchoolSystemType.UNKNOWN } ?: return@mapNotNull null
            val variants = row.array("variants", 32).map { variantElement ->
                val variant = variantElement.asJsonObject
                val signals = variant.array("signals", 64).mapNotNull signalRow@{ signalElement ->
                    val signal = signalElement.asJsonObject
                    val kind = EduSignalKind.entries.firstOrNull { it.name.lowercase() == signal.string("kind") }
                        ?: return@signalRow null
                    val probe = EduProbeSignal(type.name, signal.requiredString("id"), kind, signal.requiredString("value"))
                    if (!EduFingerprintV1.supports(probe)) return@signalRow null
                    val weight = signal.number("weight").also { require(it in 0..100) }
                    EduFingerprintSignal(probe, weight, signal.boolean("strong"))
                }
                EduFingerprintVariant(variant.requiredString("id"), variant.boolean("isModified"), signals)
            }
            require(variants.distinctBy { it.id }.size == variants.size)
            EduFingerprintSystem(type, row.requiredString("displayName"), row.boolean("isThreeMajor"), row.string("defaultParser"), variants)
        }
        require(systems.distinctBy { it.systemType }.size == systems.size)
        return EduFingerprintCatalog(revision, Instant.parse(root.requiredString("expiresAt")), systems, root.schools())
    }

    private fun JsonObject.schools(): List<EduSchoolDomain> = array("schools", 4_096).map { entry ->
        val row = entry.asJsonObject
        val source = URI(row.requiredString("sourceUrl"))
        require(source.scheme in setOf("https", "http") && !source.host.isNullOrBlank() && source.rawUserInfo == null)
        EduSchoolDomain(
            rootDomain = row.requiredString("rootDomain").validatedDomain(),
            schoolId = row.requiredString("schoolId"),
            name = row.requiredString("name"),
            aliases = row.array("aliases", 32).map {
                require(it is JsonPrimitive && it.isString)
                it.asString.validatedDomain()
            },
            sourceUrl = source.toString(),
        )
    }

    private fun String.validatedDomain(): String {
        require(length <= 253 && matches(domainPattern))
        return this
    }

    private fun JsonObject.requiredString(key: String): String =
        requireNotNull(string(key)?.takeIf { it.isNotBlank() && it.length <= 2_048 && it.none(Char::isISOControl) })

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString

    private fun JsonObject.number(key: String): Int =
        requireNotNull((get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull())

    private fun JsonObject.boolean(key: String): Boolean =
        requireNotNull((get(key) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean)

    private fun JsonObject.array(key: String, limit: Int): List<JsonElement> =
        getAsJsonArray(key).also { require(it.size() <= limit) }.toList()

    private companion object {
        val domainPattern = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
    }
}

internal data class SignedEduFingerprintCatalog(val catalog: EduFingerprintCatalog, val payload: ByteArray) {
    fun usableOver(bundled: EduFingerprintCatalog?, now: Instant): EduFingerprintCatalog? =
        catalog.takeIf { it.revision >= (bundled?.revision ?: 0) && it.expiresAt > now } ?: bundled

    /** 过期签名仍提供 revision 下限。相同 revision 只接受相同原字节。 */
    fun canReplace(current: SignedEduFingerprintCatalog?, bundledRevision: Int, now: Instant): Boolean =
        catalog.expiresAt > now && catalog.revision >= bundledRevision &&
            (current == null || catalog.revision > current.catalog.revision ||
                catalog.revision == current.catalog.revision && payload.contentEquals(current.payload))
}
