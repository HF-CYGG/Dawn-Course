package com.dawncourse.feature.transfer.codec

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class DawnShareType { TIMETABLE, SELECTED_COURSES, SCHOOL_CONFIG, AVAILABILITY }

enum class DawnShareError { INVALID, UNSUPPORTED_VERSION, INTEGRITY, TOO_LARGE, FILE_IO, PROTECTION_AUTH, PROTECTION_UNAVAILABLE }

class DawnShareException(val reason: DawnShareError, cause: Throwable? = null) : IOException(reason.name, cause)

class VerifiedDawnShare internal constructor(
    val packageId: UUID,
    val type: DawnShareType,
    val createdAt: Instant,
    val digest: String,
    private val data: JsonObject,
    val schemaVersion: Int,
) {
    val coursesOnly: Boolean get() = schemaVersion == DawnShareCodec.COURSES_ONLY_VERSION

    fun payload(): JsonObject = data.deepCopy()
}

object DawnShareCodec {
    const val MIME_TYPE = "application/vnd.dawncourse.dawnshare"
    const val EXTENSION = ".dawnshare"
    private const val PROTOCOL = "dawn.exchange"
    internal const val LEGACY_VERSION = 1
    internal const val COURSES_ONLY_VERSION = 2
    internal const val MAX_FILE_BYTES = 1024 * 1024
    private const val MAX_JSON = 4 * MAX_FILE_BYTES
    private const val MAX_DEPTH = 12
    private const val MAX_TOKENS = 300_000

    fun encode(
        type: DawnShareType,
        payload: JsonObject,
        createdAt: Instant = Instant.now(),
        packageId: UUID = UUID.randomUUID(),
        schemaVersion: Int = LEGACY_VERSION,
    ): ByteArray {
        requireSupportedVersion(schemaVersion.toLong(), type)
        validatePayload(type, payload, schemaVersion)
        val unsigned = JsonObject().apply {
            addProperty("protocol", PROTOCOL)
            addProperty("schemaVersion", schemaVersion)
            addProperty("packageId", packageId.toString())
            addProperty("packageType", type.name)
            addProperty("createdAt", createdAt.toString())
            add("payload", payload.deepCopy())
        }
        unsigned.instant("createdAt")
        unsigned.addProperty("sha256", digest(unsigned))
        val json = canonical(unsigned).toString().toByteArray(Charsets.UTF_8)
        if (json.size > MAX_JSON) fail(DawnShareError.TOO_LARGE)
        return ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { it.write(json) }
            output.toByteArray().also { if (it.size > MAX_FILE_BYTES) fail(DawnShareError.TOO_LARGE) }
        }
    }

    /** 文件流由调用者关闭，所有通道应复用此入口，再使用同一份已验证包生成预览。 */
    fun decode(input: InputStream): VerifiedDawnShare {
        val stored = try {
            boundedRead(input, MAX_FILE_BYTES)
        } catch (error: DawnShareException) {
            throw error
        } catch (error: IOException) {
            throw DawnShareException(DawnShareError.FILE_IO, error)
        }
        try {
            val gzip = stored.size >= 2 && stored[0] == 0x1f.toByte() && stored[1] == 0x8b.toByte()
            val bytes = if (gzip) GZIPInputStream(ByteArrayInputStream(stored)).use { boundedRead(it, MAX_JSON) } else stored
            val json = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val reader = JsonReader(StringReader(json)).apply {
                strictness = Strictness.STRICT
                nestingLimit = MAX_DEPTH + 1
            }
            val envelope = reader.use {
                val root = StrictTree().read(reader, 0)
                valid(root.isJsonObject && reader.peek() == JsonToken.END_DOCUMENT)
                root.asJsonObject
            }
            valid(envelope.text("protocol", 24) == PROTOCOL)
            val version = envelope.number("schemaVersion")
            if (version !in LEGACY_VERSION.toLong()..COURSES_ONLY_VERSION.toLong()) fail(DawnShareError.UNSUPPORTED_VERSION)
            envelope.keys("protocol", "schemaVersion", "packageId", "packageType", "createdAt", "payload", "sha256")
            val rawId = envelope.text("packageId", 36)
            val id = UUID.fromString(rawId)
            valid(id.toString() == rawId)
            val type = DawnShareType.valueOf(envelope.text("packageType", 24))
            requireSupportedVersion(version, type)
            val createdAt = envelope.instant("createdAt")
            val declared = envelope.text("sha256", 64)
            valid(declared.matches(Regex("[0-9a-f]{64}")))
            val payload = envelope.obj("payload")
            envelope.remove("sha256")
            if (!MessageDigest.isEqual(declared.toByteArray(Charsets.US_ASCII), digest(envelope).toByteArray(Charsets.US_ASCII))) {
                fail(DawnShareError.INTEGRITY)
            }
            validatePayload(type, payload, version.toInt())
            return VerifiedDawnShare(id, type, createdAt, declared, payload, version.toInt())
        } catch (error: DawnShareException) {
            throw error
        } catch (error: CharacterCodingException) {
            throw DawnShareException(DawnShareError.INVALID, error)
        } catch (error: IOException) {
            throw DawnShareException(DawnShareError.INVALID, error)
        } catch (error: IllegalArgumentException) {
            throw DawnShareException(DawnShareError.INVALID, error)
        } catch (error: java.time.DateTimeException) {
            throw DawnShareException(DawnShareError.INVALID, error)
        }
    }

    private fun requireSupportedVersion(version: Long, type: DawnShareType) {
        if (version != LEGACY_VERSION.toLong() &&
            (version != COURSES_ONLY_VERSION.toLong() || type != DawnShareType.SELECTED_COURSES)
        ) fail(DawnShareError.UNSUPPORTED_VERSION)
    }

    private fun digest(json: JsonObject): String = MessageDigest.getInstance("SHA-256")
        .digest(canonical(json).toString().toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }

    private fun canonical(value: JsonElement): JsonElement = when {
        value.isJsonObject -> JsonObject().apply {
            value.asJsonObject.entrySet().sortedBy { it.key }.forEach { (key, child) -> add(key, canonical(child)) }
        }
        value.isJsonArray -> JsonArray().apply { value.asJsonArray.forEach { add(canonical(it)) } }
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> JsonPrimitive(value.asLong)
        else -> value
    }

    private class StrictTree {
        private var tokens = 0

        fun read(reader: JsonReader, depth: Int): JsonElement {
            if (depth > MAX_DEPTH || ++tokens > MAX_TOKENS) fail(DawnShareError.TOO_LARGE)
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        valid(name.length <= 64 && !has(name))
                        add(name, read(reader, depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while (reader.hasNext()) add(read(reader, depth + 1))
                    reader.endArray()
                }
                JsonToken.STRING -> JsonPrimitive(reader.nextString().also { valid(it.length <= 1024) })
                JsonToken.NUMBER -> JsonPrimitive(reader.nextString().toLongOrNull() ?: fail(DawnShareError.INVALID))
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                else -> fail(DawnShareError.INVALID)
            }
        }
    }
}

internal fun fail(reason: DawnShareError): Nothing = throw DawnShareException(reason)
internal fun valid(value: Boolean) { if (!value) fail(DawnShareError.INVALID) }

internal fun boundedRead(input: InputStream, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return output.toByteArray()
        if (output.size() + read > limit) fail(DawnShareError.TOO_LARGE)
        output.write(buffer, 0, read)
    }
}
