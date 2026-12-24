package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64

class StaticAdapterDistributionTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun `新校只在当前同校同校区同修订下取得网格解析器`() = runBlocking {
        val release = publication(11)
        val requested = mutableListOf<String>()
        val reader = reader { url, _ ->
            requested += url.toString()
            release.response(url)
        }
        val committed = requireNotNull(reader.read(refresh = true).release)
        val catalog = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, committed)
        val adapter = catalog.adapters.single()
        val ref = requireNotNull(adapter.requiredStaticParser)
        assertEquals(SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON, ref.captureKind)
        assertEquals(source, reader.readParser(adapter, emptyCatalog, ref)?.source)
        assertNull(reader.readParser(adapter.copy(campus = "另一校区"), emptyCatalog, ref))
        assertNull(reader.readParser(adapter.copy(schoolId = "another-school"), emptyCatalog, ref))
        assertNull(reader.readParser(adapter, emptyCatalog, ref.copy(revision = 10)))
        assertNull(reader.readParser(adapter, emptyCatalog, ref.copy(captureKind = SchoolCatalogCaptureKind.ZHENGFANG_V9)))
        assertEquals(listOf(
            "${root}index/school_index.sig.json",
            "${root}index/school_index.json",
            "${root}resources/Fixture_1/Schedule.grid-v2.js",
        ), requested)

        val offline = reader { _, _ -> throw IOException("测试设备离线") }
        assertNotNull(offline.read().release)
        assertEquals(source, offline.readParser(adapter, emptyCatalog, ref)?.source)
        assertNull(reader(clock = Clock.fixed(issued.plusSeconds(3600), ZoneOffset.UTC)) { _, _ ->
            throw IOException("测试设备离线")
        }.read().release)
    }

    @Test
    fun `随包附件必须匹配身份和边界且不能为已有学校增开入口`() = runBlocking {
        val row = adapter(host = "local.example.edu").apply {
            addProperty("provider", "qiangzhi")
            addProperty("campus", "甲校区")
            add("loginOrigins", strings("https://local.example.edu", "https://sso.example.edu"))
            add("captureOrigins", strings("https://local.example.edu", "https://schedule.example.edu"))
            add("capturePathPrefixes", strings("/classes", "/timetable"))
        }
        val local = staticDirectoryCodec.decodeBundled(directory(1, row, null).bytes())
        val matching = row.deepCopy().apply {
            addProperty("provider", "QIANGZHI")
            add("loginOrigins", strings("https://sso.example.edu", "https://local.example.edu"))
            add("captureOrigins", strings("https://schedule.example.edu", "https://local.example.edu"))
            add("capturePathPrefixes", strings("/timetable", "/classes"))
        }
        val remote = publication(12, row = matching)
        val reader = reader { url, _ -> remote.response(url) }
        val committed = requireNotNull(reader.read(refresh = true).release)
        val projected = projectStaticAdapterDirectory(local, local, committed)
        assertEquals(local.adapters, projected.adapters)
        val bundled = projected.adapters.single()
        val kind = SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON
        val ref = requireNotNull(committed.authorizedEntry(bundled, local, kind)).reference
        assertEquals(source, reader.readParser(bundled, local, ref)?.source)
        assertNull(reader.readParser(bundled.copy(loginUrl = "https://other.example.edu/login"), local, ref))

        val conflicts: List<JsonObject.() -> Unit> = listOf(
            { addProperty("studentType", "graduate") },
            { addProperty("campus", "乙校区") },
            { addProperty("schoolId", "another-school") },
            { addProperty("loginUrl", "https://local.example.edu/other") },
            { add("loginOrigins", strings("https://local.example.edu", "https://other-sso.example.edu")) },
            { add("captureOrigins", strings("https://local.example.edu", "https://other.example.edu")) },
            { add("capturePathPrefixes", strings("/classes/", "/timetable")) },
        )
        for ((index, mutate) in conflicts.withIndex()) {
            val altered = publication(12, row = matching.deepCopy().apply(mutate))
            val changed = requireNotNull(reader("changed-$index") { url, _ -> altered.response(url) }.read(refresh = true).release)
            assertNull(changed.authorizedEntry(bundled, local, kind))
            assertEquals(local.adapters, projectStaticAdapterDirectory(local, local, changed).adapters)
        }

        val secondEntry = publication(12, row = adapter().apply { addProperty("id", "fixture-other-campus") })
        val second = requireNotNull(reader("same-school") { url, _ -> secondEntry.response(url) }.read(refresh = true).release)
        assertEquals(local.adapters, projectStaticAdapterDirectory(local, local, second).adapters)
        val newSchool = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, second).adapters.single()
        assertNull(second.authorizedEntry(newSchool, local, kind))

        val broad = publication(12, row = adapter().apply {
            add("capturePathPrefixes", strings("/"))
        })
        val wide = requireNotNull(reader("wide") { url, _ -> broad.response(url) }.read(refresh = true).release)
        assertTrue(projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, wide).adapters.isEmpty())
    }

    @Test
    fun `更高签名目录不可读时立即停止旧授权且冷启和旧镜像均无法回退`() = runBlocking {
        val first = publication(21)
        val withdrawal = publication(22, row = null)
        var mirror = first
        var missingDirectory = false
        fun startDevice() = reader { url, _ ->
            if (missingDirectory && url != root.resolve(STATIC_ADAPTERS_MANIFEST)) throw IOException("对象尚未同步")
            mirror.response(url)
        }
        val device = startDevice()
        val start = requireNotNull(device.read(refresh = true).release)
        val adapter = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, start).adapters.single()
        val ref = requireNotNull(adapter.requiredStaticParser)
        assertNotNull(device.readParser(adapter, emptyCatalog, ref))

        mirror = withdrawal
        missingDirectory = true
        assertNull(device.read(refresh = true).release)
        assertNull(device.readParser(adapter, emptyCatalog, ref))
        assertNull(startDevice().read().release)

        missingDirectory = false
        mirror = first
        assertNull(startDevice().read(refresh = true).release)
        mirror = withdrawal
        val committed = requireNotNull(startDevice().read(refresh = true).release)
        assertEquals(22L, committed.manifest.window.revision)
        assertTrue(committed.entries.isEmpty())
        assertNull(startDevice().readParser(adapter, emptyCatalog, ref))
    }

    @Test
    fun `更高签名凭据提交失败仍由刷新证据阻止重启回退`() = runBlocking {
        val first = publication(41)
        val withdrawal = publication(42, row = null)
        var mirror = first
        assertEquals(41L, reader { url, _ -> mirror.response(url) }.read(refresh = true).release?.manifest?.window?.revision)

        mirror = withdrawal
        val failing = reader(failProof = true) { url, _ -> mirror.response(url) }
        val blocked = failing.read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, blocked.issue)
        assertNull(blocked.release)
        assertEquals(41L, proofStore("main").read(codec::decode, { emptyList() }) { manifest, _ -> manifest.window.revision })
        mirror = first
        val rebooted = reader { url, _ -> mirror.response(url) }
        assertNull(rebooted.read().release)
        assertNull(rebooted.read(refresh = true).release)
        mirror = withdrawal
        val recovered = requireNotNull(rebooted.read(refresh = true).release)
        assertEquals(42L, recovered.manifest.window.revision)
        assertTrue(recovered.entries.isEmpty())
    }

    @Test
    fun `刷新标记无法写入时停止网络且刷新中断后旧镜像无法解锁`() = runBlocking {
        var calls = 0
        val unwritable = reader("unwritable-guard") { _, _ ->
            calls++
            throw IOException("不应请求")
        }
        assertNull(unwritable.read().release)
        assertTrue(files.root.resolve("unwritable-guard.refresh").mkdir())
        assertNull(unwritable.read(refresh = true).release)
        assertEquals(0, calls)

        val first = publication(51)
        assertNotNull(reader { url, _ -> first.response(url) }.read(refresh = true).release)
        val interruption = reader { _, _ -> throw CancellationException("合成进程中断") }
        val refresh = launch { interruption.read(refresh = true) }
        refresh.join()
        assertTrue(refresh.isCancelled)
        val restarted = reader { url, _ -> first.response(url) }
        assertNull(restarted.read().release)
        assertNull(restarted.read(refresh = true).release)
        val newer = publication(52)
        assertNotNull(reader { url, _ -> newer.response(url) }.read(refresh = true).release)
    }

    @Test
    fun `刷新标记目录先同步再联网且清除前先同步新凭据目录`() = runBlocking {
        val release = publication(56)
        val events = mutableListOf<String>()
        val guard = StaticAdapterRefreshGuard(files.root.resolve("main.refresh")) {}
        val device = reader(syncParent = { file, parent ->
            assertEquals(files.root.canonicalFile, parent.canonicalFile)
            when (file) {
                "guard" -> events += "guard:${guard.read()?.envelopes?.size ?: "clear"}"
                "proof" -> {
                    assertEquals(1, guard.read()?.envelopes?.size)
                    assertEquals(56L, proofStore("main").read(codec::decode, { emptyList() }) { manifest, _ -> manifest.window.revision })
                    events += "proof"
                }
                "directory" -> {
                    assertTrue(files.root.resolve("main.bundle").isFile)
                    events += "directory"
                }
            }
        }) { url, _ ->
            events += if (url == root.resolve(STATIC_ADAPTERS_MANIFEST)) "manifest" else "object"
            release.response(url)
        }
        assertNotNull(device.read(refresh = true).release)
        assertEquals(listOf("guard:0", "manifest", "guard:1", "proof", "guard:clear", "object", "directory"), events)
    }

    @Test
    fun `目录同步失败停止刷新且凭据同步失败保留待处理证据`() = runBlocking {
        val first = publication(57)
        val newer = publication(58, row = null)
        assertNotNull(reader { url, _ -> first.response(url) }.read(refresh = true).release)

        var calls = 0
        val guardFailure = reader(syncParent = { file, _ ->
            if (file == "guard") throw IOException("合成标记目录同步失败")
        }) { url, _ ->
            calls++
            newer.response(url)
        }
        assertNotNull(guardFailure.read().release)
        val blocked = guardFailure.read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, blocked.issue)
        assertNull(blocked.release)
        assertEquals(0, calls)

        val proofFailure = reader(syncParent = { file, _ ->
            if (file == "proof") throw IOException("合成凭据目录同步失败")
        }) { url, _ -> newer.response(url) }
        val uncommitted = proofFailure.read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, uncommitted.issue)
        assertNull(uncommitted.release)
        assertEquals(1, StaticAdapterRefreshGuard(files.root.resolve("main.refresh")) {}.read()?.envelopes?.size)

        val restarted = reader { url, _ -> first.response(url) }
        assertNull(restarted.read().release)
        assertNull(restarted.read(refresh = true).release)
    }

    @Test
    fun `Raw 同修订与本地凭据分歧跨重启保留且仅更高发布解除`() = runBlocking {
        val first = publication(61)
        val next = publication(62)
        val conflict = publication(62, row = null)
        val recovery = publication(63, row = null)
        var remote = first
        fun device() = reader { url, _ -> remote.response(url) }
        val reader = device()
        assertNotNull(reader.read(refresh = true).release)
        remote = next
        assertNotNull(reader.read(refresh = true).release)
        remote = conflict
        assertNull(reader.read(refresh = true).release)
        assertNull(device().read().release)
        remote = first
        assertNull(device().read(refresh = true).release)
        remote = next
        assertNull(device().read(refresh = true).release)
        remote = recovery
        val recovered = requireNotNull(device().read(refresh = true).release)
        assertEquals(63L, recovered.manifest.window.revision)
        assertTrue(recovered.entries.isEmpty())
    }

    @Test
    fun `签名目录拒绝错绑适配器和采集契约`() = runBlocking {
        val changes: List<JsonObject.() -> Unit> = listOf(
            { addProperty("adapterId", "another-campus") },
            { addProperty("captureKind", "zhengfang_v9") },
            { addProperty("captureKind", "future_contract") },
            { addProperty("parserApiVersion", 2) },
        )
        for ((index, change) in changes.withIndex()) {
            val release = publication(31, changeParser = change)
            assertNull(reader("bad-binding-$index") { url, _ -> release.response(url) }.read(refresh = true).release)
        }
        for (provider in listOf("ZF", "OTHER")) {
            val release = publication(31, row = adapter().apply { addProperty("provider", provider) })
            assertNull(reader("bad-provider-$provider") { url, _ -> release.response(url) }.read(refresh = true).release)
        }
        val legacy = publication(31, row = adapter().apply { add("captureRecipe", JsonObject()) })
        assertNull(reader("bad-directory") { url, _ -> legacy.response(url) }.read(refresh = true).release)

        val unrelatedSigner = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val wrongTrust = StaticAdapterManifestCodec(Base64.getEncoder().encodeToString(unrelatedSigner.public.encoded))
        val signed = publication(31)
        val rejected = reader("wrong-key", codec = wrongTrust) { url, _ -> signed.response(url) }.read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.INVALID_SIGNATURE, rejected.issue)
        assertNull(rejected.release)
    }

    @Test
    fun `签名路径只能指向固定索引及单层资源文件`() = runBlocking {
        val invalidDirectory = publication(31, directoryPath = "index/../index/school_index.json")
        val device = reader { url, _ ->
            assertEquals(root.resolve(STATIC_ADAPTERS_MANIFEST), url)
            invalidDirectory.envelope
        }
        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, device.read(refresh = true).issue)
        val invalidPaths = listOf(
            "/$PARSER_PATH", "resources/../a.js", "resources/f/../a.js", "resources/%66/a.js", "resources/f/a%2ejs",
            "resources/f/a.js?revision=1", "resources/f/a.js#code", "resources/f\\a.js", "resources/.f/a.js",
            "resources/f/-a.js", "resources/f/a.json", "resources/${"a".repeat(81)}/x.js",
            "resources/f/${"a".repeat(129)}.js",
        )
        for ((index, path) in invalidPaths.withIndex()) {
            val release = publication(31, changeParser = { addProperty("path", path) })
            val rejected = reader("bad-path-$index") { url, _ -> release.response(url) }.read(refresh = true)
            assertNull("应拒绝 $path", rejected.release)
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, rejected.issue)
        }
    }

    @Test
    fun `字节即使已签名也必须是严格 UTF8 源文本`() = runBlocking {
        val invalid = listOf(
            byteArrayOf(0xC3.toByte(), 0x28),
            "\uFEFF$source".encodeToByteArray(),
            "$source\u0000".encodeToByteArray(),
            " \t\r\n".encodeToByteArray(),
        )
        for ((index, bytes) in invalid.withIndex()) {
            val release = publication(31, script = bytes)
            val device = reader("bad-source-$index") { url, _ -> release.response(url) }
            val committed = requireNotNull(device.read(refresh = true).release)
            val adapter = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, committed).adapters.single()
            assertNull(device.readParser(adapter, emptyCatalog, requireNotNull(adapter.requiredStaticParser)))
        }
    }

    @Test
    fun `Raw 索引脚本跨修订变化时必须等到同一份签名绑定的字节`() = runBlocking {
        val first = publication(32)
        val next = publication(33, script = source.replace("[1]", "[2]").encodeToByteArray())
        var manifest = first
        var directory = first
        var script = first
        val device = reader { url, _ ->
            when (url) {
                root.resolve(STATIC_ADAPTERS_MANIFEST) -> manifest.envelope
                root.resolve(DIRECTORY_PATH) -> directory.response(url)
                else -> script.response(url)
            }
        }
        assertNotNull(device.read(refresh = true).release)
        manifest = next
        val raced = device.read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, raced.issue)
        assertNull(raced.release)
        directory = next
        val committed = requireNotNull(device.read(refresh = true).release)
        val adapter = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, committed).adapters.single()
        val ref = requireNotNull(adapter.requiredStaticParser)
        assertNull(device.readParser(adapter, emptyCatalog, ref))
        script = next
        assertEquals(source.replace("[1]", "[2]"), device.readParser(adapter, emptyCatalog, ref)?.source)
    }

    @Test
    fun `旧脚本下载期间签名撤回时丢弃已经验证的字节`() = runBlocking {
        val release = publication(34)
        val withdrawal = publication(35, row = null, expiresAt = issued.plusSeconds(1))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var remote = release
        var now = issued
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: ZoneId) = Clock.fixed(now, zone)
            override fun instant() = now
        }
        val device = reader(clock = clock) { url, _ ->
            if (url == root.resolve(PARSER_PATH)) {
                started.complete(Unit)
                finish.await()
                release.response(url)
            } else {
                remote.response(url)
            }
        }
        val committed = requireNotNull(device.read(refresh = true).release)
        val adapter = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, committed).adapters.single()
        val ref = requireNotNull(adapter.requiredStaticParser)
        val pending = async { device.readParser(adapter, emptyCatalog, ref) }
        started.await()
        // 正常目录仍在有效期内，已过期的新签名也会推进撤回高水位。
        now = issued.plusSeconds(1)
        remote = withdrawal
        assertNull(device.read(refresh = true).release)
        finish.complete(Unit)
        assertNull(pending.await())
        assertNull(reader(clock = clock) { url, _ -> release.response(url) }.read(refresh = true).release)
    }

    @Test
    fun `旧可信 proof 只保留修订下限并允许较高 v2 接管`() = runBlocking {
        val legacy = publication(71, legacy = true)
        val oldManifest = codec.decodeStored(legacy.envelope)
        proofStore("main").write(legacy.envelope, emptyList())
        StaticAndroidReleaseStore(files.root.resolve("main.bundle")).write(
            legacy.envelope, listOf(legacy.files.getValue(oldManifest.directory.path)),
        )
        var remote = legacy
        fun device() = reader { url, _ -> remote.response(url) }
        assertNull(device().read().release)
        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, device().read(refresh = true).issue)
        for (revision in listOf(70, 71)) {
            remote = publication(revision)
            assertNull(device().read(refresh = true).release)
        }
        remote = publication(72)
        assertEquals(72L, device().read(refresh = true).release?.directory?.revision)
        assertEquals(72L, device().read().release?.directory?.revision)

        assertTrue(files.root.resolve("main.proof").delete())
        remote = publication(73)
        val missingProof = device().read(refresh = true)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, missingProof.issue)
        assertNull(missingProof.release)
    }

    @Test
    fun `冷启恢复旧刷新记录中的单份更高签名并阻止 v2 回退`() = runBlocking {
        val committed = publication(91, legacy = true)
        val interrupted = publication(93, legacy = true)
        proofStore("main").write(committed.envelope, emptyList())
        writeLegacyRefresh(91, interrupted.envelope)

        // 92 已超过落盘 proof。只有恢复中断时观察到的 93 才能拒绝它。
        for (revision in listOf(92, 93)) {
            val candidate = publication(revision)
            val rejected = reader { url, _ -> candidate.response(url) }.read(refresh = true)
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, rejected.issue)
            assertNull(rejected.release)
        }
        val newer = publication(94)
        assertEquals(94L, reader { url, _ -> newer.response(url) }.read(refresh = true).release?.directory?.revision)
    }

    @Test
    fun `只在旧刷新记录恢复旧协议的签名证据`() = runBlocking {
        val legacy = publication(82, legacy = true)
        val conflict = publication(82, row = null, legacy = true)
        writeLegacyRefresh(81, legacy.envelope, conflict.envelope)
        val same = publication(82)
        assertNull(reader { url, _ -> same.response(url) }.read(refresh = true).release)
        val newer = publication(83)
        assertEquals(83L, reader { url, _ -> newer.response(url) }.read(refresh = true).release?.directory?.revision)

        StaticAdapterRefreshGuard(files.root.resolve("raw.refresh")) {}.write(
            StaticAdapterRefreshGuard.Attempt(0, issued, listOf(legacy.envelope)),
        )
        val first = publication(1)
        assertEquals(1L, reader("raw") { url, _ -> first.response(url) }.read(refresh = true).release?.directory?.revision)
    }

    /** 用生产读取器验证适配仓发布 CLI 生成的原始清单、目录和强智脚本对象。 */
    @Test
    fun `读取适配仓 CLI demo 的脚本签名产物`() = runBlocking {
        val directory = System.getenv("DAWN_STATIC_ADAPTERS_FIXTURE_DIR")
        val publicKeyFile = System.getenv("DAWN_STATIC_ADAPTERS_FIXTURE_PUBLIC_KEY_FILE")
        assumeTrue(directory != null || publicKeyFile != null)
        val output = File(requireNotNull(directory))
        val spki = File(requireNotNull(publicKeyFile)).readText().trim()
        val codec = StaticAdapterManifestCodec(spki)
        val manifest = codec.decode(output.resolve(STATIC_ADAPTERS_MANIFEST).readBytes())
        val device = reader("publisher-demo", codec, Clock.fixed(manifest.window.issuedAt, ZoneOffset.UTC)) { url, limit ->
            val path = url.encodedPath.removePrefix(root.encodedPath)
            output.resolve(path).inputStream().use { it.readCatalogBytes(limit) }
        }
        val release = requireNotNull(device.read(refresh = true).release)
        assertEquals(manifest.window.revision, release.directory.revision)
        val catalog = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, release)
        val adapter = catalog.adapters.single()
        assertEquals("demo-web", adapter.id)
        assertEquals("demo-school", adapter.schoolId)
        val ref = requireNotNull(adapter.requiredStaticParser)
        assertEquals(SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON, ref.captureKind)
        val path = release.entries.getValue(adapter.id).descriptor.path
        assertEquals(
            output.resolve(path).readBytes().decodeToString(throwOnInvalidSequence = true),
            device.readParser(adapter, emptyCatalog, ref)?.source,
        )
    }

    private fun reader(
        label: String = "main",
        codec: StaticAdapterManifestCodec = Companion.codec,
        clock: Clock = Clock.fixed(issued, ZoneOffset.UTC),
        failProof: Boolean = false,
        syncParent: (String, File) -> Unit = { _, _ -> },
        fetch: suspend (HttpUrl, Int) -> ByteArray,
    ): StaticAdapterScriptReader {
        val proof = StaticAndroidReleaseStore(files.root.resolve("$label.proof")) { syncParent("proof", it) }
        val directory = StaticAndroidReleaseStore(files.root.resolve("$label.bundle")) { syncParent("directory", it) }
        val guard = StaticAdapterRefreshGuard(files.root.resolve("$label.refresh")) { syncParent("guard", it) }
        return StaticAdapterScriptReader(
            codec, proof, directory, guard, files.root.resolve("$label-parsers"), fetch, clock,
            writeProof = { envelope ->
                if (failProof) throw IOException("合成写入失败")
                proof.write(envelope, emptyList())
            },
        )
    }

    private fun proofStore(label: String) = StaticAndroidReleaseStore(files.root.resolve("$label.proof"))

    /** 旧格式从拒绝下限开始，随后写入接收时间和从候选镜像取得的原信封。 */
    private fun writeLegacyRefresh(blockedThrough: Long, vararg envelopes: ByteArray) {
        DataOutputStream(files.root.resolve("main.refresh").outputStream()).use { output ->
            output.writeLong(blockedThrough)
            output.writeLong(issued.epochSecond)
            output.writeInt(envelopes.size)
            for (envelope in envelopes) {
                output.writeInt(envelope.size)
                output.write(envelope)
            }
        }
    }

    private fun publication(
        revision: Int,
        row: JsonObject? = adapter(),
        script: ByteArray = source.encodeToByteArray(),
        legacy: Boolean = false,
        directoryPath: String = DIRECTORY_PATH,
        expiresAt: Instant = issued.plusSeconds(3600),
        changeParser: JsonObject.() -> Unit = {},
    ): Publication {
        val scriptBytes = if (legacy) legacyParser().bytes() else script
        val scriptDescriptor = descriptor(scriptBytes, PARSER_PATH.takeUnless { legacy }).apply {
            addProperty("adapterId", row?.staticString("id") ?: "fixture-web")
            addProperty("captureKind", "qiangzhi_grid_json")
            changeParser()
        }
        val directory = directory(revision, row, scriptDescriptor.takeIf { row != null }).bytes()
        val directoryDescriptor = descriptor(directory, directoryPath.takeUnless { legacy })
        val root = JsonObject().apply {
            addProperty("schemaVersion", if (legacy) 1 else 2)
            addProperty("channel", "school-adapters")
            addProperty("revision", revision)
            addProperty("issuedAt", issued.epochSecond)
            addProperty("expiresAt", expiresAt.epochSecond)
            add("resources", JsonObject().apply { add("directory", directoryDescriptor) })
        }
        val payload = root.bytes()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(payload)
            sign()
        }
        val encoder = Base64.getEncoder()
        val envelope = JsonObject().apply {
            addProperty("payload", encoder.encodeToString(payload))
            addProperty("signature", encoder.encodeToString(signature))
        }.bytes()
        return Publication(mapOf(
            STATIC_ADAPTERS_MANIFEST to envelope,
            directoryDescriptor.staticString("path") to directory,
            scriptDescriptor.staticString("path") to scriptBytes,
        ))
    }

    private data class Publication(val files: Map<String, ByteArray>) {
        val envelope: ByteArray get() = files.getValue(STATIC_ADAPTERS_MANIFEST)
        fun response(url: HttpUrl): ByteArray {
            require(url == root.resolve(url.encodedPath.removePrefix(root.encodedPath)) &&
                url.encodedPath.startsWith(root.encodedPath))
            return files[url.encodedPath.removePrefix(root.encodedPath)] ?: throw IOException()
        }
    }

    @Test
    fun `三镜像并发拉取在 GitHub 不可达时由 CNB 和 GitCode 容灾并检测同修订冲突`() = runBlocking {
        val release = publication(21)
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        val multiReader = StaticAdapterScriptReader(
            codec = codec,
            proofStore = StaticAndroidReleaseStore(files.root.resolve("multi.proof")),
            directoryStore = StaticAndroidReleaseStore(files.root.resolve("multi.bundle")),
            refreshGuard = StaticAdapterRefreshGuard(files.root.resolve("multi.refresh")) {},
            parserCache = files.root.resolve("multi-cache"),
            fetch = { url, _ ->
                requested += url.toString()
                when (url.host) {
                    "raw.githubusercontent.com" -> throw IOException("GitHub 不可达")
                    "cnb.cool" -> {
                        if (url.encodedPath.endsWith("/$PARSER_PATH")) throw IOException("CNB 对象暂缺")
                        release.files[url.encodedPath.substringAfter("/-/git/raw/main/")] ?: throw IOException()
                    }
                    "api.gitcode.com" -> {
                        assertEquals("main", url.queryParameter("ref"))
                        val rel = url.encodedPath.substringAfter("/raw/")
                        release.files[rel] ?: throw IOException()
                    }
                    else -> throw IOException()
                }
            },
            clock = Clock.fixed(issued, ZoneOffset.UTC),
            roots = staticAdapterMirrorRoots,
        )
        val initialRead = multiReader.read(refresh = true)
        val committed = requireNotNull(initialRead.release) {
            "issue=${initialRead.issue} requested=$requested"
        }
        val catalog = projectStaticAdapterDirectory(emptyCatalog, emptyCatalog, committed)
        val adapter = catalog.adapters.single()
        val ref = requireNotNull(adapter.requiredStaticParser)
        assertEquals(source, multiReader.readParser(adapter, emptyCatalog, ref)?.source)
        assertTrue(requested.any { it.startsWith("https://cnb.cool/") && it.endsWith(STATIC_ADAPTERS_MANIFEST) })
        assertTrue(requested.any { it.startsWith("https://api.gitcode.com/") && it.contains("?ref=main") })

        // 同修订但不同载荷必须触发冲突拒绝，不能覆盖高水位。
        val conflicting = publication(21, row = adapter(host = "other.example.edu"))
        val conflictReader = StaticAdapterScriptReader(
            codec = codec,
            proofStore = StaticAndroidReleaseStore(files.root.resolve("conflict.proof")),
            directoryStore = StaticAndroidReleaseStore(files.root.resolve("conflict.bundle")),
            refreshGuard = StaticAdapterRefreshGuard(files.root.resolve("conflict.refresh")) {},
            parserCache = files.root.resolve("conflict-cache"),
            fetch = { url, _ ->
                when (url.host) {
                    "cnb.cool" -> release.envelope
                    "api.gitcode.com" -> conflicting.envelope
                    else -> throw IOException()
                }
            },
            clock = Clock.fixed(issued, ZoneOffset.UTC),
            roots = staticAdapterMirrorRoots,
        )
        val conflictResult = conflictReader.read(refresh = true)
        assertNull(conflictResult.release)
        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, conflictResult.issue)
    }

    private companion object {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val codec = StaticAdapterManifestCodec(Base64.getEncoder().encodeToString(keys.public.encoded))
        val root = requireNotNull(parseStaticAndroidUrl(
            "https://raw.githubusercontent.com/HF-CYGG/Dawn-Course-Adapters/refs/heads/main/",
        ))
        val issued = Instant.parse("2030-01-01T00:00:00Z")
        val emptyCatalog = SchoolCatalogSnapshot(
            2, 1, emptyList(), emptyList(), SchoolCatalogSource.BUNDLED,
        )
        const val DIRECTORY_PATH = "index/school_index.json"
        const val PARSER_PATH = "resources/Fixture_1/Schedule.grid-v2.js"
        const val source = "// 课表\r\nfunction scheduleHtmlParser(input) { return JSON.parse(input).data.map(cell => " +
            "({name: cell.text, day: cell.col, weeks: [1], sections: [cell.row]})); }\r\n"

        fun adapter(host: String = "fixture.example.edu") = JsonObject().apply {
            addProperty("id", "fixture-web")
            addProperty("schoolId", "fixture-school")
            addProperty("name", "合成入口")
            addProperty("studentType", "undergraduate")
            addProperty("mode", "web")
            addProperty("status", "trial")
            addProperty("provider", "QIANGZHI")
            addProperty("loginUrl", "https://$host/login")
            add("loginOrigins", strings("https://$host"))
            add("captureOrigins", strings("https://$host"))
            add("capturePathPrefixes", strings("/classes"))
            addProperty("evidenceUrl", "https://$host/help")
            addProperty("entryCheckedOn", "2029-12-31")
        }

        fun directory(revision: Int, adapter: JsonObject?, parserObject: JsonObject?) = JsonObject().apply {
            addProperty("version", 2)
            addProperty("revision", revision)
            add("schools", JsonArray().apply {
                if (adapter != null) add(JsonObject().apply {
                    addProperty("id", adapter.staticString("schoolId"))
                    addProperty("name", "合成学校")
                    add("aliases", JsonArray())
                })
            })
            add("adapters", JsonArray().apply { if (adapter != null) add(adapter) })
            if (parserObject != null || adapter == null) {
                add("parserObjects", JsonArray().apply { if (parserObject != null) add(parserObject) })
            }
        }

        fun legacyParser() = JsonObject().apply {
            addProperty("schemaVersion", 1)
            addProperty("adapterId", "fixture-web")
            addProperty("schoolId", "fixture-school")
            addProperty("provider", "QIANGZHI")
            addProperty("captureKind", "qiangzhi_grid_json")
            addProperty("parserApiVersion", 1)
            addProperty("runnerContractVersion", 1)
            addProperty("source", source)
        }

        fun descriptor(bytes: ByteArray, path: String?) = JsonObject().apply {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            addProperty("path", path ?: "objects/$digest.json")
            addProperty("size", bytes.size)
            addProperty("sha256", digest)
        }

        fun JsonObject.bytes() = toString().toByteArray(Charsets.UTF_8)
        fun strings(vararg values: String) = JsonArray().apply { values.forEach { add(it) } }
    }
}
