package com.dawncourse.feature.update

import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证更新入口使用签名来源，并保留启动惰性与既有下载状态契约。 */
class UpdateRepositoryStartupCostTest {
    @Test
    fun constructingRepositoryDoesNotCreateHttpClient() {
        var clientCreations = 0
        var downloaderCreations = 0

        val updates = Lazy<StaticAndroidUpdateSource> {
            clientCreations += 1
            error("构造仓库时不得解析清单仓库")
        }
        val packageDownloader = dagger.Lazy<UpdatePackageDownloader> {
            downloaderCreations += 1
            error("构造仓库时不得解析下载器")
        }

        UpdateRepository(updates, packageDownloader)

        assertEquals(0, clientCreations)
        assertEquals(0, downloaderCreations)
    }

    @Test
    fun `目录规则试点没有 APK 时进入无更新路径`() = runBlocking {
        val refreshes = mutableListOf<Boolean>()
        val repository = repository { refresh ->
            refreshes += refresh
            Result.success(null)
        }
        assertEquals(0, repository.checkUpdate(141, "stable").getOrThrow().versionCode)
        assertEquals(listOf(true), refreshes)
    }

    @Test
    fun `清单撤回 APK 后不用旧检查结果下载`() = runBlocking {
        val update = """{"versionCode":142,"versionName":"2.0","downloadUrl":"https://mirror.example/android.apk",
            "sha256":"${"a".repeat(64)}","fileSize":1024,"forceUpdate":false,"type":"standard"}"""
        val repository = repository { refresh -> Result.success(update.takeIf { refresh }) }
        val seen = repository.checkUpdate(141).getOrThrow()
        assertEquals(142, seen.versionCode)
        assertTrue(repository.downloadUpdate(seen) {}.exceptionOrNull() is UpdatePackageException)
    }

    @Test
    fun `安装前只读当前签名快照并核对通用包和 ABI 包的真实身份`() = runBlocking {
        val universalSha256 = "a".repeat(64)
        val abiSha256 = "b".repeat(64)
        var reads = 0
        var signed: Result<String?> = Result.success(
            """{"versionCode":142,"versionName":"2.0","downloadUrl":"https://mirror.example/android.apk",
                "sha256":"$universalSha256","abiPackages":{"arm64-v8a":{"sha256":"$abiSha256"}}}""",
        )
        val repository = repository { refresh ->
            assertFalse(refresh)
            reads++
            signed
        }
        val universal = DownloadedUpdatePackage("/cache/verified.apk", "verified.apk", universalSha256, 142)
        val split = universal.copy(expectedSha256 = abiSha256)
        assertTrue(repository.isInstallAuthorized(universal))
        assertTrue(repository.isInstallAuthorized(split))
        assertFalse(repository.isInstallAuthorized(universal.copy(expectedVersionCode = 141)))
        assertFalse(repository.isInstallAuthorized(split.copy(expectedSha256 = "c".repeat(64))))

        signed = Result.success(signed.getOrThrow()?.replace(abiSha256, "d".repeat(64)))
        assertTrue(repository.isInstallAuthorized(universal))
        assertFalse(repository.isInstallAuthorized(split))
        signed = Result.success(null)
        assertFalse(repository.isInstallAuthorized(universal))
        signed = Result.failure(IllegalStateException("静态快照已过期"))
        assertFalse(repository.isInstallAuthorized(universal))
        assertEquals(8, reads)
    }

    @Test
    fun `安装授权检查保留协程取消`() = runBlocking {
        val cancellation = CancellationException("取消安装")
        val repository = repository { throw cancellation }
        val downloaded = DownloadedUpdatePackage("/cache/dawn.apk", "dawn.apk", "a".repeat(64), 142)
        val failure = runCatching { repository.isInstallAuthorized(downloaded) }.exceptionOrNull()
        assertSame(cancellation, failure)
    }

    private fun repository(read: suspend (Boolean) -> Result<String?>): UpdateRepository {
        val updates = object : StaticAndroidUpdateSource {
            override suspend fun readUpdate(refresh: Boolean): Result<String?> = read(refresh)
        }
        return UpdateRepository(Lazy { updates }, Lazy { error("不应解析下载器") })
    }
}
