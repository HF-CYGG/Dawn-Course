package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureRecipe
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRecipeRequest
import com.dawncourse.core.domain.model.SchoolCatalogSchool
import com.dawncourse.core.domain.model.SchoolCatalogScriptPin
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.google.gson.Strictness
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.Locale

internal const val SCHOOL_CATALOG_MAX_BYTES = 512 * 1024
internal const val SCHOOL_CATALOG_STATIC_PATH = "scripts/school-directory/"
private const val MAX_SCHOOLS = 500
private const val MAX_ADAPTERS = 2_000
private const val MAX_SAFE_REVISION = 9_007_199_254_740_991L
internal val schoolCatalogStableId = Regex("[a-z0-9][a-z0-9_-]{0,79}")
private val sha256 = Regex("[0-9a-f]{64}")
private val integer = Regex("0|[1-9][0-9]{0,15}")
private val utcTimestamp = Regex(
    """[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt](?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](?:\.[0-9]{1,9})?(?:[Zz]|\+00:00)"""
)

/** 可验证的目录原始信封与已通过结构校验的更新。 */
internal data class SchoolCatalogUpdate(val snapshot: SchoolCatalogSnapshot, val baseRevision: Long?)
internal class InvalidCatalogSignature : IllegalArgumentException("目录签名无效")

internal class SchoolCatalogCodec(pem: String) {
    private val rsa = ScriptRsaSignature(pem)

    /** 加载 APK 资产，老版学校入口低置信映射为 v2 导入适配语义。 */
    fun decodeBundled(bytes: ByteArray): SchoolCatalogSnapshot {
        val root = readCatalogObject(bytes)
        return when (root.revisionNumber("version")) {
            1L -> parseLegacy(root)
            2L -> parseDirectory(root, SchoolCatalogSource.BUNDLED, 2).also { require(it.baseRevision == null) }.snapshot
            else -> error("目录版本不受支持")
        }
    }

    /** 对原始载荷验签成功后才解析业务字段。 */
    fun decodeSigned(bytes: ByteArray, version: Int = 2): SchoolCatalogUpdate {
        val payload = try {
            verifyRawCatalogPayload(bytes, rsa)
        } catch (_: Exception) {
            throw InvalidCatalogSignature()
        }
        return parseDirectory(readCatalogObject(payload), SchoolCatalogSource.SIGNED_CACHE, version)
    }

    /** 静态发布使用清单绑定的 v2 全量目录，调用前必须核验对象长度和摘要。 */
    fun decodeStaticDirectory(bytes: ByteArray): SchoolCatalogSnapshot =
        decodeStaticDirectory(readCatalogObject(bytes))

    /** 接受已由调用方严格读取的静态目录 JSON。 */
    fun decodeStaticDirectory(root: JsonObject): SchoolCatalogSnapshot =
        parseDirectory(root, SchoolCatalogSource.SIGNED_CACHE, 2, allowDisplayOnly = true)
            .also { require(it.baseRevision == null) }.snapshot

    private fun parseDirectory(
        root: JsonObject,
        source: SchoolCatalogSource,
        version: Int,
        allowDisplayOnly: Boolean = version == 3,
    ): SchoolCatalogUpdate {
        require(version in 2..3 && root.revisionNumber("version") == version.toLong())
        val revision = root.revisionNumber("revision")
        require(revision > 0)
        val base = root.takeIf { it.has("baseRevision") }?.revisionNumber("baseRevision")
        require(base == null || base < revision)
        val schools = root.objects("schools", MAX_SCHOOLS).map(::parseSchool)
        val adapters = root.objects("adapters", MAX_ADAPTERS).map { parseAdapter(it, version, allowDisplayOnly) }
        require(schools.distinctBy { it.id }.size == schools.size)
        require(adapters.distinctBy { it.id }.size == adapters.size)
        val snapshot = SchoolCatalogSnapshot(
            version, revision, schools, adapters, source,
            expiresAt = root.takeIf { it.has("expiresAt") }?.text("expiresAt", 40)?.let { text ->
                require(utcTimestamp.matches(text))
                Instant.parse(text)
            },
        )
        requireRecipeExpiry(snapshot)
        if (base == null) validateCatalogReferences(snapshot)
        return SchoolCatalogUpdate(snapshot, base)
    }

    private fun parseSchool(row: JsonObject): SchoolCatalogSchool =
        SchoolCatalogSchool(row.id("id"), row.text("name"), row.strings("aliases", 40, 120))

    private fun parseAdapter(row: JsonObject, version: Int, allowDisplayOnly: Boolean): SchoolCatalogAdapter {
        val mode = when (row.text("mode")) {
            "web" -> SchoolCatalogMode.WEB
            "file" -> SchoolCatalogMode.FILE
            else -> error("导入方式无效")
        }
        val status = SchoolCatalogStatus.valueOf(row.text("status").uppercase(Locale.ROOT))
        val loginUrl = row.optionalText("loginUrl", 2048)
        val loginOrigins = row.catalogOrigins("loginOrigins")
        val captureOrigins = row.catalogOrigins("captureOrigins")
        val capturePaths = row.strings("capturePathPrefixes", 32, 512)
        require(capturePaths.all(SchoolCatalogUrls::isPathPrefix))
        if (loginUrl != null) require(SchoolCatalogUrls.isEntryUrl(loginUrl, mode == SchoolCatalogMode.FILE))
        val parsedPin = row.scriptPin()
        if (mode == SchoolCatalogMode.FILE) {
            require(loginOrigins.isEmpty() && captureOrigins.isEmpty() && capturePaths.isEmpty() && parsedPin == null)
        } else if (status != SchoolCatalogStatus.UNAVAILABLE) {
            // 静态 v2 和上游 v3 的待审条目可使用无入口的展示记录。
            val displayOnly = allowDisplayOnly && status == SchoolCatalogStatus.PENDING && loginUrl == null &&
                loginOrigins.isEmpty() && captureOrigins.isEmpty() && capturePaths.isEmpty() && parsedPin == null
            if (!displayOnly) {
                require(loginUrl != null && SchoolCatalogUrls.httpsOrigin(loginUrl) in loginOrigins)
                if (status != SchoolCatalogStatus.PENDING || parsedPin != null) require(captureOrigins.isNotEmpty())
            }
        }
        val adapter = SchoolCatalogAdapter(
            id = row.id("id"),
            schoolId = row.id("schoolId"),
            name = row.text("name"),
            studentType = row.text("studentType"),
            campus = row.optionalText("campus"),
            provider = row.text("provider", 80),
            loginUrl = loginUrl,
            loginOrigins = loginOrigins,
            captureOrigins = captureOrigins,
            capturePathPrefixes = capturePaths,
            mode = mode,
            status = status,
            evidenceUrl = row.optionalText("evidenceUrl", 2048)?.also {
                require(SchoolCatalogUrls.isEntryUrl(it, allowHttp = false))
            },
            entryCheckedOn = row.optionalText("entryCheckedOn", 10)?.let(LocalDate::parse),
            parserCheckedOn = row.optionalText("parserCheckedOn", 10)?.let(LocalDate::parse),
            parserScope = row.optionalText("parserScope", 512),
            supports = row.strings("supports", 24, 120),
            scriptPin = parsedPin,
            scriptSchoolId = row.optionalText("scriptSchoolId", 160),
            supportNote = row.optionalText("supportNote", 512),
            sourceRepository = row.optionalText("sourceRepository", 120),
            sourceRevision = row.optionalText("sourceRevision", 40),
            sourceMaintainer = row.optionalText("sourceMaintainer", 240),
            sourceRepositories = (row.strings("sourceRepositories", 2, 120) +
                listOfNotNull(row.optionalText("sourceRepository", 120))).distinct().filter {
                it in setOf("ShiGuangSchedule/shiguang_warehouse", "Mutx163/qingyu_warehouse")
            },
        )
        if (version != 3) return adapter
        val recipe = row.get("captureRecipe")?.takeUnless { it.isJsonNull }?.asJsonObject ?: return adapter
        return adapter.copy(captureRecipe = parseRecipe(recipe).also { validateCaptureRecipe(adapter, it) })
    }

    /** Recipe 仅允许精确端点，不接收参数、请求头、脚本或运行配置。 */
    private fun parseRecipe(row: JsonObject): SchoolCatalogCaptureRecipe {
        require(row.keySet() == setOf("kind", "origin", "termEvidence", "requests"))
        val kind = row.text("kind", 32)
        return SchoolCatalogCaptureRecipe(
            kind = SchoolCatalogRecipeKind.entries.single { it.wire == kind },
            origin = row.text("origin", 300),
            termEvidence = row.text("termEvidence", 40),
            requests = row.objects("requests", 4).map { request ->
                require(request.keySet() == setOf("id", "method", "path"))
                SchoolCatalogRecipeRequest(request.id("id"), request.text("method", 4), request.text("path", 512))
            },
        )
    }

    private fun parseLegacy(root: JsonObject): SchoolCatalogSnapshot {
        val rows = root.objects("schools", MAX_SCHOOLS)
        val schools = rows.map(::parseSchool)
        val adapters = rows.zip(schools).map { (row, school) ->
            val loginUrl = row.text("loginUrl", 2048)
            val evidence = row.text("evidenceUrl", 2048)
            require(SchoolCatalogUrls.isEntryUrl(loginUrl, false) && SchoolCatalogUrls.isEntryUrl(evidence, false))
            val origin = requireNotNull(SchoolCatalogUrls.httpsOrigin(loginUrl))
            val status = when (row.text("parserStatus")) {
                "pending" -> SchoolCatalogStatus.PENDING
                "replayed" -> SchoolCatalogStatus.TRIAL
                else -> error("旧版解析状态无效")
            }
            SchoolCatalogAdapter(
                school.id, school.id, school.name, "unspecified", null,
                ScriptSchoolContext.normalizeSystemType(row.text("system")),
                loginUrl, listOf(origin), listOf(origin), emptyList(), SchoolCatalogMode.WEB, status,
                evidence, LocalDate.parse(row.text("entryCheckedOn", 10)),
                row.optionalText("parserCheckedOn", 10)?.let(LocalDate::parse),
                parserScope = row.optionalText("parserScope", 512),
            )
        }
        return SchoolCatalogSnapshot(1, 0, schools, adapters, SchoolCatalogSource.BUNDLED)
            .also(::validateCatalogReferences)
    }
}

/** 两个目录采用同一原字节信封，载荷解释留给各自的版本化 codec。 */
internal fun verifyRawCatalogPayload(bytes: ByteArray, rsa: ScriptRsaSignature): ByteArray {
    val envelope = readCatalogObject(bytes)
    require(envelope.keySet() == setOf("alg", "payload", "signature"))
    require(envelope.text("alg") == "rsa-sha256")
    val payload = strictBase64(envelope.text("payload", SCHOOL_CATALOG_MAX_BYTES))
    val signature = strictBase64(envelope.text("signature", 4096))
    require(rsa.verify(payload, signature))
    return payload
}

/** 对增量作按 ID 合并，基线和引用完整性在提交前校验。 */
internal fun applyCatalogUpdate(
    current: SchoolCatalogSnapshot,
    update: SchoolCatalogUpdate,
): SchoolCatalogSnapshot {
    require(update.snapshot.revision > current.revision)
    if (update.baseRevision == null) return update.snapshot
    require(update.baseRevision == current.revision && update.snapshot.version == current.version)
    return update.snapshot.copy(
        schools = (current.schools + update.snapshot.schools).associateBy { it.id }.values.toList(),
        adapters = (current.adapters + update.snapshot.adapters).associateBy { it.id }.values.toList(),
    ).also {
        validateCatalogReferences(it)
        requireRecipeExpiry(it)
    }
}

/** 增量合并后也要验证有效期，避免省略字段后留下无期限的旧 recipe。 */
private fun requireRecipeExpiry(snapshot: SchoolCatalogSnapshot) {
    if (snapshot.version == 3 && snapshot.adapters.any { it.captureRecipe != null }) {
        requireNotNull(snapshot.expiresAt) { "试点目录需要有效期" }
    }
}

private fun validateCatalogReferences(snapshot: SchoolCatalogSnapshot) {
    val ids = snapshot.schools.map { it.id }.toSet()
    require(ids.size == snapshot.schools.size && ids.size <= MAX_SCHOOLS && snapshot.adapters.size <= MAX_ADAPTERS)
    require(snapshot.adapters.all { it.schoolId in ids })
}

/** 拒绝一部分 pin 或空 pin，避免远端脚本悄然变成宽松回退。 */
private fun JsonObject.scriptPin(): SchoolCatalogScriptPin? {
    val fields = listOf("scriptKey", "releaseId", "sha256")
    if (fields.none(::has)) return null
    val hash = text("sha256", 64)
    require(sha256.matches(hash))
    return SchoolCatalogScriptPin(text("scriptKey", 512), text("releaseId", 128), hash)
}

private fun JsonObject.catalogOrigins(key: String): List<String> = strings(key, 20, 300).map {
    requireNotNull(SchoolCatalogUrls.exactHttpsOrigin(it))
}.distinct()

private fun JsonObject.objects(key: String, size: Int): List<JsonObject> =
    get(key).asJsonArray.also { require(it.size() <= size) }.map { it.asJsonObject }

private fun JsonObject.strings(key: String, size: Int, length: Int): List<String> {
    if (!has(key)) return emptyList()
    return get(key).asJsonArray.also { require(it.size() <= size) }.map { it.checkedText(length) }
}

private fun JsonObject.text(key: String, length: Int = 160): String = get(key).checkedText(length)

private fun JsonObject.optionalText(key: String, length: Int = 160): String? =
    get(key)?.takeUnless { it.isJsonNull }?.checkedText(length)

private fun JsonElement?.checkedText(length: Int): String {
    require(this is JsonPrimitive && isString)
    return asString.also { require(it.isNotBlank() && it.length <= length && it.none(Char::isISOControl)) }
}

private fun JsonObject.id(key: String): String = text(key).also { require(schoolCatalogStableId.matches(it)) }

private fun JsonObject.revisionNumber(key: String): Long {
    val number = get(key)
    require(number is JsonPrimitive && number.isNumber && integer.matches(number.asString))
    return number.asLong.also { require(it <= MAX_SAFE_REVISION) }
}

private fun strictBase64(encoded: String): ByteArray {
    val bytes = Base64.getDecoder().decode(encoded)
    require(Base64.getEncoder().encodeToString(bytes) == encoded)
    return bytes
}

/** 严格 UTF-8 和 JSON，限制嵌套并拒绝重复键，避免签名后字段解释发生歧义。 */
internal fun readCatalogObject(
    bytes: ByteArray,
    limit: Int = SCHOOL_CATALOG_MAX_BYTES,
    integerFields: Set<String> = emptySet(),
): JsonObject {
    require(bytes.size <= limit)
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    return readStrictJsonObject(text, integerFields)
}

/** 对验签文档拒绝宽松语法和重复字段。 */
internal fun readStrictJsonObject(text: String, integerFields: Set<String> = emptySet()): JsonObject =
    JsonReader(StringReader(text)).apply { strictness = Strictness.STRICT }.use { reader ->
        val result = readValue(reader, 0, integerFields).asJsonObject
        require(reader.peek() == JsonToken.END_DOCUMENT)
        result
    }

private val jsonIntegerToken = Regex("-?(?:0|[1-9][0-9]*)")

private fun readValue(
    reader: JsonReader,
    depth: Int,
    integerFields: Set<String>,
    field: String? = null,
): JsonElement {
    require(depth <= 16)
    return when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> JsonObject().apply {
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(!has(name))
                add(name, readValue(reader, depth + 1, integerFields, name))
            }
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JsonArray().apply {
            reader.beginArray()
            while (reader.hasNext()) add(readValue(reader, depth + 1, integerFields))
            reader.endArray()
        }
        JsonToken.STRING -> JsonPrimitive(reader.nextString())
        JsonToken.NUMBER -> {
            val token = reader.nextString()
            // 版本字段须先检查原始词法，避免 BigDecimal 把指数写法折叠成整数。
            if (field != null && field in integerFields) require(jsonIntegerToken.matches(token))
            JsonPrimitive(token.toBigDecimal())
        }
        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
        JsonToken.NULL -> JsonNull.INSTANCE.also { reader.nextNull() }
        else -> error("签名文档 JSON 无效")
    }
}

/** 分块限长读取，兼容无 Content-Length 的响应和压缩解码后的响应。 */
internal fun InputStream.readCatalogBytes(limit: Int = SCHOOL_CATALOG_MAX_BYTES): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
        if (count == -1) return output.toByteArray()
        require(count + output.size() <= limit)
        output.write(buffer, 0, count)
    }
}
