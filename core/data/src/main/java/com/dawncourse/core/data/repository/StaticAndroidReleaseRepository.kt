package com.dawncourse.core.data.repository

import android.content.Context
import com.dawncourse.core.data.BuildConfig
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.repository.SchoolAdapterRuleRepository
import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import com.dawncourse.core.domain.repository.StaticAndroidUpdateUnavailableException
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import java.io.File
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/** Android 静态分发的共同信任和缓存入口。公开数据消费者共享同一份已提交清单。 */
@Singleton
class StaticAndroidReleaseRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : StaticAndroidUpdateSource, SchoolAdapterRuleRepository {
    internal val bundledDirectory by lazy {
        staticDirectoryCodec.decodeBundled(context.assetBytes("school-directory/directory.json"))
    }
    internal val previewDirectory by lazy {
        runCatching {
            staticDirectoryCodec.decodeBundled(context.assetBytes("school-directory/upstream-preview.json"))
        }.getOrNull()
    }
    internal val bundledFingerprints by lazy {
        runCatching {
            val domains = runCatching { context.assetBytes("edu_school_domains.json") }.getOrNull()
            staticFingerprintCodec.decodeBundled(context.assetBytes("edu_fingerprints.json"), domains)
        }.getOrNull()
    }
    private val trustedRuleAdapters by lazy {
        bundledDirectory.withInactiveCugFixtures().adapters.filter {
            it.mode == SchoolCatalogMode.WEB && it.status in setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED)
        }.mapTo(hashSetOf()) { it.id }
    }
    private val reader by lazy {
        StaticAndroidReleaseReader(
            codec = StaticAndroidManifestCodec(BuildConfig.STATIC_ANDROID_MANIFEST_PUBLIC_KEY.trim()),
            roots = staticMirrorRoots(BuildConfig.STATIC_ANDROID_MIRROR_ROOTS),
            // 将修订下限排除在 Android 备份之外，避免还原旧备份时重放旧候选。
            store = StaticAndroidReleaseStore(File(context.noBackupFilesDir, "static-android-v1.bundle")),
            fetch = StaticAndroidTransport()::get,
            verifyRelease = { release ->
                require(release.directory.revision >= bundledDirectory.revision)
                require(release.fingerprints.revision >= (bundledFingerprints?.revision ?: 0))
            },
        )
    }

    internal suspend fun read(refresh: Boolean = false, automatic: Boolean = false): StaticAndroidRead =
        withContext(Dispatchers.IO) { reader.read(refresh, automatic) }

    /** 实现静态更新契约。故障文案不包含镜像地址或内部诊断数据。 */
    override suspend fun readUpdate(refresh: Boolean): Result<String?> = withContext(Dispatchers.IO) {
        val current = reader.read(refresh = refresh, prioritizeUpdateMirrors = true)
        if (reader.enabled && current.release == null) {
            Result.failure(
                StaticAndroidUpdateUnavailableException(
                    attempts = current.diagnostics,
                    cacheUnavailable = current.issue == SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE,
                ),
            )
        } else {
            Result.success(current.release?.manifest?.updateJson)
        }
    }

    /** 仅应用当前快照对本地已审核入口的字段调整规则。 */
    override suspend fun shouldSwapTeacherAndLocation(adapterId: String): Boolean = withContext(Dispatchers.IO) {
        reader.read().release?.shouldSwap(adapterId, trustedRuleAdapters) == true
    }

    private fun Context.assetBytes(path: String): ByteArray = assets.open(path).use { it.readCatalogBytes() }
}

/** 逗号分隔的镜像根独立校验，规范化尾部斜线供固定对象路径解析。 */
internal fun staticMirrorRoots(config: String): List<HttpUrl> =
    config.split(',').mapNotNull { item ->
        val value = item.trim().trimEnd('/') + "/"
        val root = parseStaticAndroidUrl(value) ?: return@mapNotNull null
        val legacy = root.host == "raw.gitcode.com" && root.port == 443 &&
            gitCodeLegacyRoot.matches(root.encodedPath)
        val api = root.host == "api.gitcode.com" && root.port == 443 &&
            gitCodeApiRoot.matches(root.encodedPath)
        // 对平台根先核对原始路径，避免点段或编码被 URL 解析器规范化后冒充严格路径。
        if ((legacy || api) && URI(value).rawPath != root.encodedPath) return@mapNotNull null
        if (legacy) {
            val match = requireNotNull(gitCodeLegacyRoot.matchEntire(root.encodedPath))
            root.newBuilder().host("api.gitcode.com")
                .encodedPath("/api/v5/repos/${match.groupValues[1]}/${match.groupValues[2]}/raw/")
                .build()
        } else root
    }.distinct()

private val gitCodeLegacyRoot = Regex("/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)/raw/candidate-static/")
private val gitCodeApiRoot = Regex("/api/v5/repos/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)/raw/")

/** 只有官方 Raw API 的固定根可在请求时附加候选分支，配置根始终不带查询参数。 */
internal fun staticAndroidRequestUrl(root: HttpUrl, path: String): HttpUrl {
    val url = requireNotNull(root.resolve(path))
    return if (root.host == "api.gitcode.com" && root.port == 443 && gitCodeApiRoot.matches(root.encodedPath)) {
        url.newBuilder().addQueryParameter("ref", "candidate-static").build()
    } else url
}

/** 目录、规则和 APK 检查通过 Hilt 共享同一个缓存实例。 */
@Module
@InstallIn(SingletonComponent::class)
internal interface StaticAndroidReleaseModule {
    @Binds
    fun bindStaticUpdateSource(impl: StaticAndroidReleaseRepository): StaticAndroidUpdateSource

    @Binds
    fun bindStaticAdapterRules(impl: StaticAndroidReleaseRepository): SchoolAdapterRuleRepository
}
