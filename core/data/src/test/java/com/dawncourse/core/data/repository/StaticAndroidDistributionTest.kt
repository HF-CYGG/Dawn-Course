package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.repository.StaticUpdateAttemptDiagnostic
import com.dawncourse.core.domain.repository.StaticUpdateFailureReason
import com.dawncourse.core.domain.repository.StaticUpdateFailureStage
import com.dawncourse.core.domain.repository.StaticUpdateMirrorId
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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

class StaticAndroidDistributionTest {
    @get:Rule val files = TemporaryFolder()

    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val codec = StaticAndroidManifestCodec(Base64.getEncoder().encodeToString(keys.public.encoded))
    private val activeTime = Instant.parse("2030-01-01T00:00:00Z")
    private val clock = MutableClock(activeTime)
    private val roots = listOf("https://older.example/releases/", "https://newer.example/mirror/").map {
        requireNotNull(parseStaticAndroidUrl(it))
    }

    @Test
    fun `GitCode 官方根仅在清单和对象请求中附加固定分支`() = runBlocking {
        val candidate = release(39)
        val cases = listOf(
            "https://raw.gitcode.com/yyh163/Dawn-Course-Adapters/raw/candidate-static/" to
                "https://api.gitcode.com/api/v5/repos/yyh163/Dawn-Course-Adapters/raw/",
            "https://api.gitcode.com/api/v5/repos/yyh163/Dawn-Course-Adapters/raw/" to
                "https://api.gitcode.com/api/v5/repos/yyh163/Dawn-Course-Adapters/raw/",
            "https://cnb.cool/example/repo/-/git/raw/main/" to "https://cnb.cool/example/repo/-/git/raw/main/",
            "https://raw.githubusercontent.com/example/repo/main/" to "https://raw.githubusercontent.com/example/repo/main/",
            "https://raw.atomgit.com/example/repo/main/" to "https://raw.atomgit.com/example/repo/main/",
            "https://mirror.example/releases/" to "https://mirror.example/releases/",
            "https://api.gitcode.com:8443/api/v5/repos/owner/repo/raw/" to
                "https://api.gitcode.com:8443/api/v5/repos/owner/repo/raw/",
        )
        cases.forEachIndexed { index, (configured, expectedRoot) ->
            val requested = mutableListOf<String>()
            val reader = StaticAndroidReleaseReader(
                codec, staticMirrorRoots(configured), StaticAndroidReleaseStore(files.root.resolve("gitcode-$index")),
                fetch = { url, _ -> requested.add(url.toString()); candidate.get(url) }, clock = clock,
            )
            assertEquals(39L, reader.read(refresh = true).release?.manifest?.revision)
            val query = if (expectedRoot.startsWith("https://api.gitcode.com/api/v5/repos/")) "?ref=candidate-static" else ""
            assertEquals((listOf(STATIC_MANIFEST_NAME) + candidate.paths).map { "$expectedRoot$it$query" }, requested)
        }
    }

    @Test
    fun `GitCode 根不得通过 URL 规范化绕过配置限制`() {
        val roots = listOf(
            "https://api.gitcode.com/api/v5/repos/owner/repo/raw/?ref=other",
            "https://user@api.gitcode.com/api/v5/repos/owner/repo/raw/",
            "https://api.gitcode.com/api/v5/repos/owner/repo/raw/#fragment",
            "https://api.gitcode.com/extra/../api/v5/repos/owner/repo/raw/",
            "https://api.gitcode.com/extra/%2e%2e/api/v5/repos/owner/repo/raw/",
            "https://raw.gitcode.com/extra/../owner/repo/raw/candidate-static/",
        )
        assertTrue(roots.all { staticMirrorRoots(it).isEmpty() })
        val unchanged = staticMirrorRoots("https://api.gitcode.com/api/v5/repos/owner/repo/raw/other/").single()
        assertNull(staticAndroidRequestUrl(unchanged, STATIC_MANIFEST_NAME).query)
    }

    @Test
    fun `GitCode 对象不可用时按原顺序回退到其他镜像`() = runBlocking {
        val configured = staticMirrorRoots(
            "https://raw.gitcode.com/owner/repo/raw/candidate-static/,https://mirror.example/releases/",
        )
        val candidate = release(38)
        val objectRequests = mutableListOf<String>()
        val reader = StaticAndroidReleaseReader(
            codec, configured, StaticAndroidReleaseStore(files.root.resolve("gitcode-fallback")),
            fetch = { url, _ ->
                if (url.encodedPath.contains("/objects/")) {
                    objectRequests.add(url.toString())
                    if (url.host == "api.gitcode.com") throw IOException("测试对象返回 404")
                }
                candidate.get(url)
            }, clock = clock,
        )
        assertEquals(38L, reader.read(refresh = true).release?.manifest?.revision)
        assertEquals(candidate.paths.flatMap { path ->
            listOf(
                "https://api.gitcode.com/api/v5/repos/owner/repo/raw/$path?ref=candidate-static",
                "https://mirror.example/releases/$path",
            )
        }, objectRequests)
    }

    @Test
    fun `更新刷新按站点顺序逐一询问并在首站失败后选择最高修订`() = runBlocking {
        val configured = staticMirrorRoots(
            "https://unknown.example/release/,https://github.com/release/,https://gitcode.com/release/," +
                "https://cnb.cool/release/,https://other.example/release/",
        )
        val older = release(40)
        val newer = release(41)
        val requested = mutableListOf<String>()
        val events = mutableListOf<String>()
        val reader = StaticAndroidReleaseReader(codec, configured, StaticAndroidReleaseStore(files.root.resolve("priority")),
            fetch = { url, _ ->
                if (url.encodedPath.endsWith(STATIC_MANIFEST_NAME)) {
                    requested.add(url.host)
                    events.add("start:${url.host}")
                    yield()
                    events.add("end:${url.host}")
                    if (url.host == "cnb.cool") throw IOException("测试站点不可用")
                }
                (if (url.host == "gitcode.com") older else newer).get(url)
            }, clock = clock)

        assertEquals(41L, reader.read(refresh = true, prioritizeUpdateMirrors = true).release?.manifest?.revision)
        assertEquals(listOf("cnb.cool", "gitcode.com", "github.com", "unknown.example", "other.example"), requested)
        assertEquals(requested.flatMap { listOf("start:$it", "end:$it") }, events)
    }

    @Test
    fun `更新刷新保留同组配置顺序并在优先站点滞后时选择更高修订`() = runBlocking {
        val configured = staticMirrorRoots(
            "https://api.github.com/r/,https://raw.atomgit.com/r/,https://raw.gitcode.com/r/," +
                "https://cnb.cool/r/,https://github.com/r/,https://atomgit.com/r/,https://api.gitcode.com/r/," +
                "https://gitcode.com/r/,https://api.atomgit.com/r/,https://raw.githubusercontent.com/r/," +
                "https://fake-cnb.cool/r/,http://invalid.example/r/",
        )
        val older = release(42)
        val newer = release(43)
        val requested = mutableListOf<String>()
        val reader = StaticAndroidReleaseReader(codec, configured, StaticAndroidReleaseStore(files.root.resolve("lagging")),
            fetch = { url, _ ->
                if (url.encodedPath.endsWith(STATIC_MANIFEST_NAME)) requested.add(url.host)
                (if (url.host == "cnb.cool") older else newer).get(url)
            }, clock = clock)

        assertEquals(43L, reader.read(refresh = true, prioritizeUpdateMirrors = true).release?.manifest?.revision)
        assertEquals(listOf(
            "cnb.cool", "raw.atomgit.com", "raw.gitcode.com", "atomgit.com", "api.gitcode.com",
            "gitcode.com", "api.atomgit.com", "api.github.com", "github.com", "raw.githubusercontent.com", "fake-cnb.cool",
        ), requested)
    }

    @Test
    fun `同修订对象按更新站点顺序回退`() = runBlocking {
        val configured = staticMirrorRoots("https://github.com/r/,https://gitcode.com/r/,https://cnb.cool/r/")
        val candidate = release(44)
        val objectRequests = mutableListOf<String>()
        val reader = StaticAndroidReleaseReader(codec, configured, StaticAndroidReleaseStore(files.root.resolve("objects")),
            fetch = { url, _ ->
                if (url.encodedPath.contains("/objects/")) {
                    objectRequests.add(url.host)
                    if (url.host == "cnb.cool") throw IOException("测试对象不可用")
                }
                candidate.get(url)
            }, clock = clock)

        assertEquals(44L, reader.read(refresh = true, prioritizeUpdateMirrors = true).release?.manifest?.revision)
        assertEquals(List(candidate.paths.size) { listOf("cnb.cool", "gitcode.com") }.flatten(), objectRequests)
    }

    @Test
    fun `目录刷新继续并发请求并按配置顺序选择同修订来源`() = runBlocking {
        val configured = staticMirrorRoots("https://github.com/r/,https://gitcode.com/r/,https://cnb.cool/r/")
        val candidate = release(45)
        val allStarted = CompletableDeferred<Unit>()
        val releaseRequests = CompletableDeferred<Unit>()
        val requested = mutableListOf<String>()
        val objectRequests = mutableListOf<String>()
        val reader = StaticAndroidReleaseReader(codec, configured, StaticAndroidReleaseStore(files.root.resolve("directory")),
            fetch = { url, _ ->
                if (url.encodedPath.endsWith(STATIC_MANIFEST_NAME)) {
                    requested.add(url.host)
                    if (requested.size == configured.size) allStarted.complete(Unit)
                    releaseRequests.await()
                } else {
                    objectRequests.add(url.host)
                }
                candidate.get(url)
            }, clock = clock)

        withTimeout(5_000) {
            val pending = async { reader.read(refresh = true) }
            allStarted.await()
            assertEquals(configured.map { it.host }, requested)
            releaseRequests.complete(Unit)
            assertEquals(45L, pending.await().release?.manifest?.revision)
        }
        assertEquals(List(candidate.paths.size) { "github.com" }, objectRequests)
    }

    @Test
    fun `较旧镜像排在前面时仍选择更高修订且重启后拒绝回退`() = runBlocking {
        val older = release(41)
        val newer = release(42)
        val cache = files.root.resolve("snapshot")
        var mirror = newer
        fun reader() = reader(cache) { url, _ ->
            (if (url.host == roots[0].host) older else mirror).get(url)
        }

        assertEquals(42L, reader().read(refresh = true).release?.manifest?.revision)
        mirror = older
        val restored = reader().read(refresh = true)
        assertEquals(42L, restored.release?.manifest?.revision)
        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, restored.issue)
        assertEquals(41L, reader(files.root.resolve("first-install")) { url, _ ->
            older.get(url)
        }.read(refresh = true).release?.manifest?.revision)

        clock.now = activeTime.plusSeconds(60)
        assertNull(reader().read(refresh = true).release)
        assertEquals(42L, StaticAndroidReleaseStore(cache).read(codec)?.manifest?.revision)
    }

    @Test
    fun `同修订异载荷和非完整更新不能替换缓存`() = runBlocking {
        val revision = release(51)
        val conflicting = release(51, rules = """{"schemaVersion":1,"rules":[]}""")
        val incomplete = release(52)
        val cache = files.root.resolve("snapshot")
        var mirror = revision
        var corrupt = false
        val reader = reader(cache) { url, _ ->
            if (corrupt && url.encodedPath.endsWith(incomplete.paths.last())) ByteArray(1) else mirror.get(url)
        }
        assertEquals(setOf("synthetic-demo"), reader.read(refresh = true).release?.swapAdapterIds)
        mirror = conflicting
        assertEquals(setOf("synthetic-demo"), reader.read(refresh = true).release?.swapAdapterIds)
        mirror = incomplete
        corrupt = true
        assertEquals(51L, reader.read(refresh = true).release?.manifest?.revision)
        assertEquals(51L, StaticAndroidReleaseStore(cache).read(codec)?.manifest?.revision)
    }

    @Test
    fun `单源损坏对象可按签名摘要切换其他镜像`() = runBlocking {
        val candidate = release(61)
        val reader = reader(files.root.resolve("snapshot")) { url, _ ->
            if (url.host == roots[0].host && url.encodedPath.contains("/objects/")) {
                candidate.get(url).copyOf().also { it[0] = 0 }
            } else candidate.get(url)
        }
        assertEquals(61L, reader.read(refresh = true).release?.manifest?.revision)
    }

    @Test
    fun `缺少构建公钥时完全不读取远程镜像`() = runBlocking {
        val reader = StaticAndroidReleaseReader(
            StaticAndroidManifestCodec(""), roots, StaticAndroidReleaseStore(files.root.resolve("snapshot")),
            fetch = { _, _ -> error("未授权时发起了请求") },
        )
        assertFalse(reader.enabled)
        assertNull(reader.read(refresh = true).release)
    }

    @Test
    fun `缓存损坏与原子写失败都不会激活新快照`() = runBlocking {
        val candidate = release(62)
        val damaged = files.root.resolve("damaged").apply { writeBytes(byteArrayOf(0)) }
        val damagedReader = reader(damaged) { _, _ -> error("缓存高水位未知时不得接受镜像回退") }
        val blocked = damagedReader.read(refresh = true)
        assertNull(blocked.release)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, blocked.issue)

        val missingParent = files.root.resolve("missing/subdir/snapshot")
        val unwritableReader = reader(missingParent) { url, _ -> candidate.get(url) }
        val unsaved = unwritableReader.read(refresh = true)
        assertNull(unsaved.release)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, unsaved.issue)
        assertFalse(missingParent.exists())
    }

    @Test
    fun `显式 APK 下限格式严格且必须与同份更新身份一致`() {
        val hash = "a".repeat(64)
        val update = apkUpdate(150, hash)
        val floor = apkFloor(150, hash)
        val identity = StaticAndroidApkFloor(150, hash)
        assertEquals(identity, codec.decode(release(100, update = update).envelope).apkFloor)
        assertEquals(identity, codec.decode(release(100, update = update + floor).envelope).apkFloor)
        assertEquals(identity, codec.decode(release(100, update = floor).envelope).apkFloor)
        assertNull(codec.decode(release(100, update = floor).envelope).updateJson)
        assertNull(codec.decode(release(100).envelope).apkFloor)
        assertEquals(Int.MAX_VALUE, codec.decode(release(100, update = apkFloor(Int.MAX_VALUE, hash)).envelope)
            .apkFloor?.versionCode)
        for (invalid in listOf(
            floor.replace("150", "\"150\""),
            floor.replace("150", "0"),
            floor.replace("150", "150.5"),
            floor.replace("150", "150.0"),
            floor.replace("150", "150e0"),
            floor.replace("150", "2147483648"),
            floor.replace(hash, hash.uppercase()),
            floor.replace(hash, hash.dropLast(1)),
            floor.replace("\"versionCode\":150", "\"versionCode\":150,\"other\":1"),
            ""","apkFloor":null""",
            apkUpdate(150, hash.uppercase()),
            update + apkFloor(151, hash),
            update + apkFloor(150, "b".repeat(64)),
        )) {
            assertThrows(IllegalArgumentException::class.java) { codec.decode(release(100, update = invalid).envelope) }
        }
    }

    @Test
    fun `错过 APK 发布也接受更高撤下下限且仍拒绝回退与换包`() = runBlocking {
        val oldHash = "a".repeat(64)
        val withdrawnHash = "b".repeat(64)
        val differentHash = "c".repeat(64)
        val cache = files.root.resolve("apk-floor")
        var mirror = release(101, update = apkUpdate(141, oldHash))
        fun reader() = reader(cache) { url, _ -> mirror.get(url) }

        val previous = requireNotNull(reader().read(refresh = true).release)
        assertEquals(StaticAndroidApkFloor(141, oldHash), previous.manifest.apkFloor)
        assertTrue(previous.manifest.updateJson != null)
        // 设备离线跳过包含 142 APK 的修订 102，只收到修订 103 的撤下清单。
        mirror = release(103, update = apkFloor(142, withdrawnHash))
        val withdrawn = requireNotNull(reader().read(refresh = true).release)
        assertEquals(103L, withdrawn.manifest.revision)
        assertEquals(StaticAndroidApkFloor(142, withdrawnHash), withdrawn.manifest.apkFloor)
        assertNull(withdrawn.manifest.updateJson)
        assertNull(requireNotNull(reader().read().release).manifest.updateJson)

        clock.now = activeTime.plusSeconds(60)
        for (forbidden in listOf(
            "",
            apkFloor(141, oldHash),
            apkFloor(142, differentHash),
            apkUpdate(141, oldHash),
            apkUpdate(142, differentHash),
        )) {
            mirror = release(104, validity = 120, update = forbidden)
            val rejected = reader().read(refresh = true)
            assertNull(rejected.release)
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, rejected.issue)
            val retained = requireNotNull(StaticAndroidReleaseStore(cache).read(codec))
            assertEquals(103L, retained.manifest.revision)
            assertEquals(withdrawn.manifest.apkFloor, retained.manifest.apkFloor)
            assertNull(retained.manifest.updateJson)
        }

        mirror = release(105, validity = 120, update = apkUpdate(142, withdrawnHash))
        assertEquals(105L, reader().read(refresh = true).release?.manifest?.revision)
        mirror = release(106, validity = 120, update = apkUpdate(143, differentHash) + apkFloor(143, differentHash))
        assertEquals(StaticAndroidApkFloor(143, differentHash), reader().read(refresh = true).release?.manifest?.apkFloor)
    }

    @Test
    fun `仅规则的旧首版可续订且首次看到已撤下 APK 时只记录下限`() = runBlocking {
        val first = release(106)
        val renewed = release(107)
        val next = release(108, update = apkFloor(150, "a".repeat(64)))
        val cache = files.root.resolve("no-apk-floor")
        var mirror = first
        val existing = reader(cache) { url, _ -> mirror.get(url) }
        assertEquals(106L, existing.read(refresh = true).release?.manifest?.revision)
        mirror = renewed
        assertEquals(107L, existing.read(refresh = true).release?.manifest?.revision)
        mirror = next
        val skipped = requireNotNull(existing.read(refresh = true).release)
        assertEquals(108L, skipped.manifest.revision)
        assertEquals(StaticAndroidApkFloor(150, "a".repeat(64)), skipped.manifest.apkFloor)
        assertNull(skipped.manifest.updateJson)
        val fresh = reader(files.root.resolve("first-observation")) { url, _ -> next.get(url) }
        val latest = requireNotNull(fresh.read(refresh = true).release)
        assertEquals(108L, latest.manifest.revision)
        assertNull(latest.manifest.updateJson)
    }

    @Test
    fun `仅完整的 HTTPS APK 和 ABI 元数据可以进入静态快照`() {
        val metadata = ""","update":{"versionCode":150,"versionName":"2.0","forceUpdate":false,"fileSize":2000,
            "sha256":"${"a".repeat(64)}","mirrors":[{"url":"https://apk.example/full.apk","priority":1}],
            "abiPackages":{"arm64-v8a":{"fileSize":1000,"sha256":"${"b".repeat(64)}",
            "mirrors":[{"url":"https://apk.example/arm64.apk"}]}}}"""
        val accepted = codec.decode(release(70, update = metadata).envelope)
        val update = readCatalogObject(requireNotNull(accepted.updateJson).toByteArray())
        assertEquals("https://apk.example/full.apk", update.staticString("downloadUrl"))
        assertEquals("standard", update.staticString("type"))
        for (invalid in listOf(
            metadata.replace("https://apk.example/arm64.apk", "http://apk.example/arm64.apk"),
            metadata.replace("https://apk.example/arm64.apk", "https://user:pass@apk.example/arm64.apk"),
            metadata.replace("https://apk.example/arm64.apk", "https://apk.example/arm64.apk?token=abc"),
            metadata.replace("\"fileSize\":1000", "\"fileSize\":0"),
            metadata.replace("\"forceUpdate\":false", "\"forceUpdate\":false,\"minSupportedVersionCode\":140"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { codec.decode(release(70, update = invalid).envelope) }
        }
    }

    @Test
    fun `拒绝不可信签名超长有效期不安全更新和宽松 Base64`() {
        val candidate = release(71)
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val incorrect = StaticAndroidManifestCodec(Base64.getEncoder().encodeToString(other.public.encoded))
        assertThrows(IllegalArgumentException::class.java) { incorrect.decode(candidate.envelope) }
        val overlong = release(71, validity = 30 * 24 * 60 * 60L + 1)
        assertThrows(IllegalArgumentException::class.java) { codec.decode(overlong.envelope) }
        val invalidUpdate = release(71, update = ""","update":{"versionCode":150,"versionName":"2","forceUpdate":true}""")
        assertThrows(IllegalArgumentException::class.java) { codec.decode(invalidUpdate.envelope) }
        val wrapper = readCatalogObject(candidate.envelope)
        wrapper.addProperty("signature", wrapper.staticString("signature").trimEnd('='))
        assertThrows(IllegalArgumentException::class.java) { codec.decode(wrapper.toString().toByteArray()) }
        assertTrue(codec.decode(candidate.envelope).isCurrent(activeTime.minusSeconds(300)))
        assertFalse(codec.decode(candidate.envelope).isCurrent(activeTime.minusSeconds(301)))
    }

    @Test
    fun `目录合并同校名称和别名且既有适配器完整继承 APK 边界`() {
        val local = staticDirectoryCodec.decodeStaticDirectory(
            directory(1, adapter("local", "https://school.example/login")).toByteArray(),
        ).let { snapshot ->
            snapshot.copy(
                schools = snapshot.schools.map { it.copy(name = "原校名", aliases = listOf("本地简称", "共享简称")) },
                adapters = snapshot.adapters.map { it.copy(scriptSchoolId = "local-scope", capturePathPrefixes = listOf("/kb")) },
            )
        }
        val remote = staticDirectoryCodec.decodeStaticDirectory(
            directory(2, adapter("local", "https://other.example/login") + "," +
                adapter("new", "https://other.example/login")).toByteArray(),
        ).let { snapshot ->
            snapshot.copy(
                schools = snapshot.schools.map { it.copy(name = "新校名", aliases = listOf("共享简称", "新简称")) },
                adapters = snapshot.adapters.map { it.copy(scriptSchoolId = "remote-scope", capturePathPrefixes = listOf("/new")) },
            )
        }
        val view = projectStaticDirectory(local, remote, null)
        assertEquals("新校名", view.schools.single().name)
        assertEquals(listOf("本地简称", "共享简称", "新简称", "原校名"), view.schools.single().aliases)
        assertEquals(local.schools, projectStaticDirectory(local, null, null).schools)
        assertEquals(local.adapters.single(), view.adapters.first())
        assertNull(view.adapters.last().scriptSchoolId)
        assertNull(view.adapters.last().loginUrl)
        assertTrue(view.adapters.last().loginOrigins.isEmpty())
        assertTrue(view.adapters.last().captureOrigins.isEmpty())
        assertNull(view.adapters.last().scriptPin)
    }

    @Test
    fun `合法的未知适配器规则可随清单激活但不会修改课程`() = runBlocking {
        val candidate = release(72, rules = """{"schemaVersion":1,"rules":[
            {"adapterId":"school-v2_undergrad","kind":"swap-teacher-location"},
            {"adapterId":"synthetic-unknown","kind":"swap-teacher-location"}]}""")
        val reader = reader(files.root.resolve("snapshot")) { url, _ -> candidate.get(url) }
        val active = requireNotNull(reader.read(refresh = true).release)
        val trusted = setOf("school-v2_undergrad", "school-without-rule")
        assertTrue(active.shouldSwap("school-v2_undergrad", trusted))
        assertFalse(active.shouldSwap("synthetic-unknown", trusted))
        assertFalse(active.shouldSwap("school-without-rule", trusted))

        val invalid = release(73, rules = """{"schemaVersion":1,"rules":[
            {"adapterId":"${"a".repeat(81)}","kind":"swap-teacher-location"}]}""")
        val invalidReader = reader(files.root.resolve("invalid-snapshot")) { url, _ -> invalid.get(url) }
        assertNull(invalidReader.read(refresh = true).release)
    }

    /** 读取发布 CLI 的真实输出目录和临时公钥，原信封和各对象均通过生产解码器。 */
    @Test
    fun `读取 Node 发布端生成的原始签名对象`() = runBlocking {
        val directory = System.getenv("DAWN_STATIC_ANDROID_FIXTURE_DIR")
        val publicKeyFile = System.getenv("DAWN_STATIC_ANDROID_FIXTURE_PUBLIC_KEY_FILE")
        assumeTrue(directory != null || publicKeyFile != null)
        val output = File(requireNotNull(directory))
        val spki = File(requireNotNull(publicKeyFile)).readText().trim()
        val publisherCodec = StaticAndroidManifestCodec(spki)
        val envelope = output.resolve(STATIC_MANIFEST_NAME).readBytes()
        val manifest = publisherCodec.decode(envelope)
        val cache = files.root.resolve("publisher-snapshot")
        val publisherReader = StaticAndroidReleaseReader(
            publisherCodec, roots.take(1), StaticAndroidReleaseStore(cache),
            fetch = { url, limit ->
                val path = url.encodedPath.removePrefix(roots.first().encodedPath)
                output.resolve(path).inputStream().use { it.readCatalogBytes(limit) }
            },
            clock = Clock.fixed(manifest.issuedAt, ZoneOffset.UTC),
        )
        val release = requireNotNull(publisherReader.read(refresh = true).release)
        assertEquals(manifest.revision, release.manifest.revision)
        assertEquals(2, release.directory.version)
        assertEquals(manifest.revision, StaticAndroidReleaseStore(cache).read(publisherCodec)?.manifest?.revision)
    }

    private fun reader(file: File, fetch: suspend (HttpUrl, Int) -> ByteArray) =
        StaticAndroidReleaseReader(codec, roots, StaticAndroidReleaseStore(file), fetch, clock = clock)

    private fun apkUpdate(versionCode: Int, sha256: String): String =
        ""","update":{"versionCode":$versionCode,"versionName":"2.0","sha256":"$sha256","fileSize":1024,
            "downloadUrl":"https://mirror.example/course.apk"}"""

    private fun apkFloor(versionCode: Int, sha256: String): String =
        ""","apkFloor":{"versionCode":$versionCode,"sha256":"$sha256"}"""

    private fun release(
        revision: Long,
        validity: Long = 60,
        rules: String = """{"schemaVersion":1,"rules":[{"adapterId":"synthetic-demo","kind":"swap-teacher-location"}]}""",
        update: String = "",
    ): Fixture {
        val blobs = listOf(directory(1), """{"kind":"dawn-edu-fingerprints","schemaVersion":1,"revision":1,
            "expiresAt":"2030-02-01T00:00:00Z","systems":[],"schools":[]}""", rules).map(String::toByteArray)
        val names = listOf("directory", "fingerprints", "rules")
        val paths = blobs.map { bytes ->
            val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            "objects/$sha256.json"
        }
        val descriptors = names.indices.joinToString(",") { i ->
            val sha256 = paths[i].removePrefix("objects/").removeSuffix(".json")
            """"${names[i]}":{"path":"${paths[i]}","sha256":"$sha256","size":${blobs[i].size}}"""
        }
        val payload = """{
            "schemaVersion":1,"channel":"candidate","revision":$revision,"issuedAt":${activeTime.epochSecond},
            "expiresAt":${activeTime.epochSecond + validity},"resources":{$descriptors}$update
        }""".trimIndent().toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(payload)
            sign()
        }
        val base64 = Base64.getEncoder()
        val envelope = """{"payload":"${base64.encodeToString(payload)}","signature":"${base64.encodeToString(signature)}"}"""
            .toByteArray()
        return Fixture(envelope, paths, paths.zip(blobs).toMap() + (STATIC_MANIFEST_NAME to envelope))
    }

    private fun directory(revision: Int, adapters: String = "") =
        """{"version":2,"revision":$revision,"schools":[{"id":"school","name":"测试学校","aliases":[]}],"adapters":[$adapters]}"""

    private fun adapter(id: String, login: String) =
        """{"id":"$id","schoolId":"school","name":"测试入口","studentType":"本科","provider":"ZF","mode":"web","status":"verified",
            "loginUrl":"$login","loginOrigins":["${login.removeSuffix("/login")}"],"captureOrigins":["${login.removeSuffix("/login")}"],
            "capturePathPrefixes":[],"supports":[]}"""

    @Test
    fun `多镜像失败时保留逐站 HTTP 状态超时与验签诊断`() = runBlocking {
        val configured = staticMirrorRoots(
            "https://cnb.cool/example/repo/-/git/raw/candidate-static/," +
                "https://raw.gitcode.com/example/repo/raw/candidate-static/," +
                "https://raw.githubusercontent.com/example/repo/refs/heads/candidate-static/",
        )
        val reader = StaticAndroidReleaseReader(
            codec,
            configured,
            StaticAndroidReleaseStore(files.root.resolve("diagnostics")),
            fetch = { url, _ ->
                when (url.host) {
                    "cnb.cool" -> throw StaticHttpStatusException(404)
                    "api.gitcode.com" -> throw SocketTimeoutException("read timeout")
                    else -> """{"payload":"bad","signature":"bad"}""".toByteArray()
                }
            },
            clock = clock,
        )
        val read = reader.read(refresh = true, prioritizeUpdateMirrors = true)
        assertNull(read.release)
        assertEquals(
            listOf(
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.CNB,
                    StaticUpdateFailureStage.MANIFEST_FETCH,
                    StaticUpdateFailureReason.HTTP_ERROR,
                    httpStatus = 404,
                ),
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.GITCODE,
                    StaticUpdateFailureStage.MANIFEST_FETCH,
                    StaticUpdateFailureReason.TIMEOUT,
                ),
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.GITHUB,
                    StaticUpdateFailureStage.MANIFEST_VERIFY,
                    StaticUpdateFailureReason.SIGNATURE_OR_FORMAT,
                ),
            ),
            read.diagnostics,
        )
    }

    private data class Fixture(val envelope: ByteArray, val paths: List<String>, val objects: Map<String, ByteArray>) {
        fun get(url: HttpUrl): ByteArray = objects.entries.firstOrNull { url.encodedPath.endsWith("/${it.key}") }?.value
            ?: throw IOException("测试镜像缺少对象")
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
        override fun instant(): Instant = now
    }
}
