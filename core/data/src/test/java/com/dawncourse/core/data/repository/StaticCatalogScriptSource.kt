package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.repository.ScriptFetchResult
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 旧目录回放夹具使用的脚本来源。该路径仅供 JVM 测试编译。 */
internal class StaticCatalogScriptSource(
    private val catalogs: SchoolCatalogRepository,
    backend: HttpUrl,
    private val client: OkHttpClient,
    private val rsa: ScriptRsaSignature,
    private val cache: ScriptReleaseCache? = null,
) {
    private val backendOrigin = backend.catalogOrigin()
    private val releases = requireNotNull(backend.resolve("/${SCHOOL_CATALOG_STATIC_PATH}releases/"))
    private val cugClient by lazy { client.forCatalogLoopback() }

    init {
        require(backend.isHttps && backend.username.isEmpty() && backend.password.isEmpty() &&
            !client.followRedirects && !client.followSslRedirects)
    }

    suspend fun prepare(
        adapter: SchoolCatalogAdapter,
        supportedParserApiVersion: Int,
        supportedContractVersion: Int,
        cachedOnly: Boolean = false,
    ): ScriptFetchResult? {
        val recipe = adapter.captureRecipe ?: return null
        if (!authorized(adapter)) return null
        val isCugFixture = recipe.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD
        val pin = adapter.scriptPin ?: return null
        val releaseId = pin.releaseId.takeIf(::isCatalogReleaseId) ?: return null
        if (cache?.isQuarantined(pin.scriptKey, releaseId) == true) return null

        fun verify(raw: String): ScriptFetchResult? =
            verifyStaticCatalogBundle(raw, rsa, adapter, supportedParserApiVersion, supportedContractVersion)

        if (cache != null) {
            cache.readActive(pin.scriptKey)?.metaRaw?.let(::verify)?.let {
                if (stillAuthorized(adapter, it)) return it
            }
            cache.readStaging(pin.scriptKey, releaseId)?.metaRaw?.let(::verify)?.let {
                if (stillAuthorized(adapter, it)) return it.copy(pendingActivation = true)
            }
            val previous = cache.readPreviousStable(pin.scriptKey)
            if (previous != null) {
                val verified = verify(previous.metaRaw)
                if (verified != null && stillAuthorized(adapter, verified) && cache.stageIfUsable(previous)) {
                    return verified.copy(pendingActivation = true)
                }
            }
        }
        if (cachedOnly) return null

        val url = releases.newBuilder().addPathSegment(releaseId).addPathSegment("bundle.json").build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val raw = runCatching {
            val transport = if (isCugFixture) cugClient else client
            transport.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                if (isCugFixture && !response.isCatalogLoopbackResponse(url)) return null
                response.body?.byteStream()?.readCatalogBytes(SCRIPT_BUNDLE_DOCUMENT_BYTES)
                    ?.decodeToString(throwOnInvalidSequence = true)
            }
        }.getOrNull() ?: return null
        val result = verify(raw) ?: return null
        // 下载期间目录可能已换 pin、撤回或到期。
        if (!stillAuthorized(adapter, result)) return null
        val store = cache ?: return result
        val release = CachedScriptRelease(pin.scriptKey, releaseId, result.content, raw, emptyList())
        return result.copy(pendingActivation = true).takeIf { store.stageIfUsable(release) }
    }

    suspend fun finishTrial(adapter: SchoolCatalogAdapter, result: ScriptFetchResult, successful: Boolean) {
        val store = cache ?: return
        val pin = adapter.scriptPin ?: return
        if (!stillAuthorized(adapter, result)) return
        if (successful) {
            if (result.pendingActivation) {
                store.activate(pin.scriptKey, pin.releaseId) { cached ->
                    val verified = verifyStaticCatalogBundle(cached.metaRaw, rsa, adapter, Int.MAX_VALUE, Int.MAX_VALUE)
                    verified != null && verified.content == result.content && verified.version == result.version
                }
            }
        } else if (result.pendingActivation) {
            store.quarantine(pin.scriptKey, pin.releaseId, "parser_quality")
        } else if (!store.rollbackActive(pin.scriptKey, pin.releaseId, "parser_quality")) {
            store.disqualifyActive(pin.scriptKey, pin.releaseId, "parser_quality")
        }
    }

    suspend fun stillAuthorized(adapter: SchoolCatalogAdapter, result: ScriptFetchResult): Boolean {
        val pin = adapter.scriptPin ?: return false
        return pin.releaseId == result.releaseId && pin.scriptKey == result.scriptKey &&
            pin.sha256 == result.sha256 && authorized(adapter) &&
            cache?.isQuarantined(pin.scriptKey, pin.releaseId) != true
    }

    private suspend fun authorized(adapter: SchoolCatalogAdapter): Boolean {
        if (adapter.captureRecipe?.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD) {
            // 生产仓库没有夹具授权入口。内置目录、冷启缓存和签名本身都不授予该能力。
            return backendOrigin.isCatalogLoopbackHttps() &&
                (catalogs as? SchoolCatalogFeeds)?.authorizesCugFixture(adapter, backendOrigin) == true
        }
        val snapshot = catalogs.getCatalog().getOrNull() ?: return false
        return snapshot.version == 3 && snapshot.source == SchoolCatalogSource.SIGNED_CACHE && !snapshot.isStale &&
            snapshot.expiresAt != null && snapshot.adapters.firstOrNull { it.id == adapter.id } == adapter
    }
}
