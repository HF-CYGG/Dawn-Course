package com.dawncourse.core.data.repository

import android.content.Context
import com.dawncourse.core.data.BuildConfig
import com.dawncourse.core.data.network.CloudBackendEndpoints
import com.dawncourse.core.domain.model.RemoteScriptDescriptor
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.dawncourse.core.domain.model.ScriptDependency
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.repository.ScriptFetchResult
import com.dawncourse.core.domain.repository.ScriptSyncRepository
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileNotFoundException
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class ScriptSyncRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val schoolCatalogRepository: SchoolCatalogRepository,
) : ScriptSyncRepository {

    /** 签名脚本与 manifest 的只读下载端点，允许兼容旧部署的 HTTP 回退。 */
    private val signedReadOnlyEndpoints = CloudBackendEndpoints.signedReadOnlyBaseUrls

    /** 携带诊断、统计或运行结果的写入端点，必须始终使用 HTTPS。 */
    private val sensitiveApiEndpoints = CloudBackendEndpoints.sensitiveApiBaseUrls
    /** Manifest 查询包含设备桶与学校范围，只能走 HTTPS API。 */
    private val manifestApiEndpoints = sensitiveApiEndpoints
    private val scriptBaseUrls = signedReadOnlyEndpoints.map { it.label to "${it.baseUrl}scripts/" }
    private val feedbackBaseUrls = sensitiveApiEndpoints.map { "${it.baseUrl}scripts/" }
    private val pullStatUrls = sensitiveApiEndpoints.map { "${it.baseUrl}api/v1/script_pull" }
    private val activationEventUrls = sensitiveApiEndpoints.map {
        "${it.baseUrl}api/v1/scripts/activation-events"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /** 有作用域的脚本发布只从 HTTPS 脚本服务读取，拒绝跨来源跳转。 */
    private val scopedScriptClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false)
            .callTimeout(6, TimeUnit.SECONDS).build()
    }

    private data class MemoryCacheEntry(
        val content: String,
        val fetchedAt: Long
    )

    private val memoryCache = mutableMapOf<String, MemoryCacheEntry>()
    private val cacheMutex = Mutex()
    private val memoryTtlMillis = TimeUnit.MINUTES.toMillis(5)
    private val scriptVerifyPublicKey = BuildConfig.SCRIPT_VERIFY_PUBLIC_KEY.trim()
    private val rsaSignature by lazy { ScriptRsaSignature(scriptVerifyPublicKey) }
    private val staticCatalogScripts by lazy {
        StaticCatalogScriptSource(schoolCatalogRepository, sensitiveApiEndpoints.first().baseUrl.toHttpUrl(),
            scopedScriptClient, rsaSignature)
    }
    private val registryInstallBucketIdHash by lazy { hashSha256(getInstallBucketId()) }
    private val releaseCache = ScriptReleaseCache(File(context.filesDir, "scripts/v2"))
    // 新解析器的激活指针只指向保存了完整签名的发布包，与历史无作用域缓存隔开。
    private val systemParserCache = ScriptReleaseCache(File(context.noBackupFilesDir, "verified_system_parsers"))

    private data class ScriptMeta(
        val sha256: String,
        val signature: String,
        val alg: String,
        val version: Int?
    )

    private data class ManifestFetchResult(
        val script: String,
        val metaRaw: String?,
        val source: String
    )

    override suspend fun getScript(scriptName: String, category: String, pullTaskId: String): String = withContext(Dispatchers.IO) {
        if (category !in ASSET_DIRECTORIES || !SCRIPT_FILE_NAME.matches(scriptName)) return@withContext ""
        try {
            context.assets.open("$category/$scriptName").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: FileNotFoundException) {
            ""
        }
    }

    override suspend fun prepareCatalogScriptCandidate(
        adapter: SchoolCatalogAdapter,
        supportedParserApiVersion: Int,
        supportedContractVersion: Int,
    ): ScriptFetchResult? = withContext(Dispatchers.IO) {
        val pin = adapter.scriptPin ?: return@withContext null
        if (getAppVersionCode() <= 0) return@withContext null
        if (adapter.captureRecipe != null) {
            return@withContext staticCatalogScripts.prepare(adapter, supportedParserApiVersion, supportedContractVersion)
        }
        val system = ScriptSchoolContext.normalizeSystemType(adapter.provider)
        val descriptor = listParserCandidatesFromManifest(system, pinnedAdapter = adapter)
            .firstOrNull { candidate ->
                candidate.parserApiVersion in 1..supportedParserApiVersion &&
                    candidate.runnerContractVersion in 1..supportedContractVersion
            } ?: return@withContext null
        val verified = fetchScopedParserBundle(descriptor) ?: return@withContext null
        if (!hashSha256(verified.content).equals(pin.sha256, ignoreCase = true)) return@withContext null
        ScriptFetchResult(
            content = verified.content,
            fromCloud = true,
            source = "catalog_pin",
            releaseId = verified.releaseId,
            scriptKey = verified.scriptKey,
            scopeKind = descriptor.scopeKind,
            scopeId = descriptor.scopeId,
            schoolSystemType = descriptor.schoolSystemType,
            version = descriptor.version,
            dependencyContents = verified.dependencies,
        )
    }

    /** 下载 manifest 指定的不可变候选并写入 staging。 */
    override suspend fun prepareScriptCandidate(
        descriptor: RemoteScriptDescriptor,
        pullTaskId: String
    ): ScriptFetchResult = withContext(Dispatchers.IO) {
        if (descriptor.category.equals("parsers", ignoreCase = true)) {
            return@withContext prepareSystemParserCandidate(descriptor, pullTaskId)
        }
        val scriptKey = descriptor.scriptKey.ifBlank {
            "${descriptor.targetType}/${descriptor.category}/${descriptor.name}/${descriptor.scopeKind}/${descriptor.scopeId}"
        }
        if (releaseCache.matchesActive(scriptKey, descriptor.releaseId, descriptor.sha256)) {
            val active = releaseCache.readActive(scriptKey) ?: return@withContext readReleaseFallback(descriptor, scriptKey)
            reportScriptPullStat(descriptor.name, descriptor.category, "release_active", pullTaskId)
            return@withContext ScriptFetchResult(
                content = active.content,
                fromCloud = false,
                source = "release_active",
                releaseId = active.releaseId,
                scriptKey = active.scriptKey,
                scopeKind = descriptor.scopeKind,
                scopeId = descriptor.scopeId,
                schoolSystemType = descriptor.schoolSystemType,
                version = descriptor.version,
                pendingActivation = false,
                dependencyContents = active.dependencies
            )
        }
        if (descriptor.releaseId.isNotBlank() && releaseCache.isQuarantined(scriptKey, descriptor.releaseId)) {
            return@withContext readReleaseFallback(descriptor, scriptKey)
        }
        val remote = fetchImmutableBundle(descriptor, scriptKey)
        if (remote != null) {
            releaseCache.stage(remote)
            reportActivationEvent(descriptor, "verified", "")
            reportScriptPullStat(descriptor.name, descriptor.category, "release_staging", pullTaskId)
            return@withContext ScriptFetchResult(
                content = remote.content,
                fromCloud = true,
                source = "release_staging",
                releaseId = remote.releaseId,
                scriptKey = remote.scriptKey,
                scopeKind = descriptor.scopeKind,
                scopeId = descriptor.scopeId,
                schoolSystemType = descriptor.schoolSystemType,
                version = descriptor.version,
                pendingActivation = true,
                dependencyContents = remote.dependencies
            )
        }
        readReleaseFallback(descriptor, scriptKey)
    }

    /** 通用解析只执行当前签名描述绑定的系统轨道。 */
    private fun prepareSystemParserCandidate(
        descriptor: RemoteScriptDescriptor,
        pullTaskId: String,
    ): ScriptFetchResult {
        val key = descriptor.scriptKey
        if (!isSystemParserDescriptor(descriptor, descriptor.schoolSystemType) ||
            !isRegistryParserReleaseEligible(descriptor, getAppVersionCode(), registryInstallBucketIdHash)
        ) return parserAssetResult(descriptor.name)
        val active = verifyCachedSystemParser(systemParserCache.readActive(key), key, descriptor)
        if (active != null) {
            reportScriptPullStat(descriptor.name, descriptor.category, "release_active", pullTaskId)
            return active.systemParserResult(descriptor, "release_active")
        }
        if (!systemParserCache.isQuarantined(key, descriptor.releaseId)) {
            val remote = fetchScopedParserBundle(descriptor)
            if (remote != null) {
                systemParserCache.stage(remote)
                reportActivationEvent(descriptor, "verified", "")
                reportScriptPullStat(descriptor.name, descriptor.category, "release_staging", pullTaskId)
                return remote.systemParserResult(descriptor, "release_staging")
            }
        }
        // 回退也要求当前签名描述认可同一版本，否则使用 APK 的已知脚本。
        val previous = verifyCachedSystemParser(systemParserCache.readPreviousStable(key), key, descriptor)
        return previous?.systemParserResult(descriptor, "release_previous_stable") ?: parserAssetResult(descriptor.name)
    }

    private fun CachedScriptRelease.systemParserResult(descriptor: RemoteScriptDescriptor, source: String): ScriptFetchResult =
        ScriptFetchResult(
            content, source == "release_staging", source, releaseId, scriptKey,
            scopeKind = descriptor.scopeKind, scopeId = descriptor.scopeId,
            schoolSystemType = descriptor.schoolSystemType, version = descriptor.version,
            pendingActivation = source == "release_staging", dependencyContents = dependencies,
        )

    /** 解析成功后切换 active 指针并上报聚合激活事件。 */
    override suspend fun activatePreparedScript(result: ScriptFetchResult): Boolean = withContext(Dispatchers.IO) {
        if (!result.pendingActivation || result.scriptKey.isBlank() || result.releaseId.isBlank()) return@withContext false
        val cache = releaseCacheFor(result.scriptKey)
        val activated = cache.activate(result.scriptKey, result.releaseId) { cached ->
            if (cache !== systemParserCache) {
                true
            } else {
                val verified = verifyCachedSystemParser(cached, result.scriptKey)
                verified != null && verified.content == result.content && verified.dependencies == result.dependencyContents
            }
        }
        if (activated) {
            cacheMutex.withLock { memoryCache.remove(result.scriptKey) }
            val keyParts = result.scriptKey.split("/", limit = 5)
            if (keyParts.size >= 3) {
                releaseCache.markLegacySuperseded(keyParts[1], keyParts[2])
            }
            reportActivationEvent(result, "trial_passed", "")
            reportActivationEvent(result, "activated", "")
        }
        activated
    }

    /** 解析失败后隔离 staging，并保留当前 active。 */
    override suspend fun quarantinePreparedScript(result: ScriptFetchResult, reason: String): Boolean = withContext(Dispatchers.IO) {
        if (!result.pendingActivation || result.scriptKey.isBlank() || result.releaseId.isBlank()) return@withContext false
        val quarantined = releaseCacheFor(result.scriptKey).quarantine(result.scriptKey, result.releaseId, reason)
        if (quarantined) {
            reportActivationEvent(result, "failed", reason)
            reportActivationEvent(result, "quarantined", reason)
        }
        quarantined
    }

    /** active release 失败时恢复 previous stable，并上报匿名聚合回滚事件。 */
    override suspend fun rollbackActiveScript(result: ScriptFetchResult, reason: String): Boolean = withContext(Dispatchers.IO) {
        if (result.pendingActivation || result.source != "release_active" ||
            result.scriptKey.isBlank() || result.releaseId.isBlank()
        ) {
            return@withContext false
        }
        val cache = releaseCacheFor(result.scriptKey)
        if (cache === systemParserCache && verifyCachedSystemParser(
                cache.readPreviousStable(result.scriptKey), result.scriptKey,
            ) == null
        ) return@withContext false
        reportActivationEvent(result, "failed", reason)
        val rolledBack = cache.rollbackActive(result.scriptKey, result.releaseId, reason)
        if (rolledBack) {
            cacheMutex.withLock { memoryCache.remove(result.scriptKey) }
            reportActivationEvent(result, "quarantined", reason)
            reportActivationEvent(result, "rolled_back", reason)
        }
        rolledBack
    }

    private fun releaseCacheFor(scriptKey: String): ScriptReleaseCache =
        if (scriptKey.startsWith("parser/parsers/")) systemParserCache else releaseCache

    override suspend fun getScriptWithInfo(
        scriptName: String,
        category: String,
        pullTaskId: String
    ): ScriptFetchResult {
        return withContext(Dispatchers.IO) {
            val safeCategory = normalizePathSegment(category)
                ?: return@withContext ScriptFetchResult("", false, "invalid_category")
            val safeScriptName = normalizePathSegment(scriptName)
                ?: return@withContext ScriptFetchResult("", false, "invalid_script_name")
            val apkCategory = bundledParserComponentCategory(safeCategory, safeScriptName)
            if (apkCategory != null) {
                // 解析器、按名依赖和 QuickJS 宿主都必须从信任边界内读取。
                val result = ScriptFetchResult(readScriptFromAssets(safeScriptName, apkCategory), false, "assets")
                reportScriptPullStat(safeScriptName, apkCategory, result.source, pullTaskId)
                return@withContext result
            }
            val cacheKey = buildCacheKey(safeCategory, safeScriptName)
            if (releaseCache.isLegacySuperseded(safeCategory, safeScriptName)) {
                val assetsScript = readScriptFromAssets(safeScriptName, safeCategory)
                reportScriptPullStat(safeScriptName, safeCategory, "assets", pullTaskId)
                return@withContext ScriptFetchResult(assetsScript, false, "assets")
            }
            val remoteResult = runCatching { fetchScriptFromCloud(safeScriptName, safeCategory) }.getOrNull()
            val remoteScript = remoteResult?.content
            val remoteMeta = remoteResult?.metaRaw
                ?: runCatching { fetchScriptMetaFromCloud(safeScriptName, safeCategory) }.getOrNull()
            if (!remoteScript.isNullOrBlank() && verifyScript(remoteScript, remoteMeta, allowUnsigned = false)) {
                val remoteSource = remoteResult.source
                promoteCurrentScriptToPrevious(safeScriptName, safeCategory)
                saveScriptToScopedCache("current", safeScriptName, safeCategory, remoteScript)
                saveMetaToScopedCache("current", safeScriptName, safeCategory, remoteMeta)
                updateMemoryCache(cacheKey, remoteScript)
                reportScriptPullStat(
                    scriptName = safeScriptName,
                    category = safeCategory,
                    source = remoteSource,
                    pullTaskId = pullTaskId
                )
                return@withContext ScriptFetchResult(
                    content = remoteScript,
                    fromCloud = true,
                    source = remoteSource
                )
            }

            val cachedScript = readScriptFromScopedCache("current", safeScriptName, safeCategory)
                ?: readScriptFromLocalCache(safeScriptName, safeCategory)
            val cachedMeta = readMetaFromScopedCache("current", safeScriptName, safeCategory)
                ?: readMetaFromLocalCache(safeScriptName, safeCategory)
            if (!cachedScript.isNullOrBlank() && verifyScript(cachedScript, cachedMeta, allowUnsigned = false)) {
                updateMemoryCache(cacheKey, cachedScript)
                reportScriptPullStat(
                    scriptName = safeScriptName,
                    category = safeCategory,
                    source = "local_cache",
                    pullTaskId = pullTaskId
                )
                return@withContext ScriptFetchResult(
                    content = cachedScript,
                    fromCloud = false,
                    source = "local_cache"
                )
            }

            val previousScript = readScriptFromScopedCache("previous_stable", safeScriptName, safeCategory)
            val previousMeta = readMetaFromScopedCache("previous_stable", safeScriptName, safeCategory)
            if (!previousScript.isNullOrBlank() && verifyScript(previousScript, previousMeta, allowUnsigned = false)) {
                updateMemoryCache(cacheKey, previousScript)
                reportScriptPullStat(
                    scriptName = safeScriptName,
                    category = safeCategory,
                    source = "previous_stable",
                    pullTaskId = pullTaskId
                )
                return@withContext ScriptFetchResult(
                    content = previousScript,
                    fromCloud = false,
                    source = "previous_stable"
                )
            }

            val assetsScript = readScriptFromAssets(safeScriptName, safeCategory)
            reportScriptPullStat(
                scriptName = safeScriptName,
                category = safeCategory,
                source = "assets",
                pullTaskId = pullTaskId
            )
            ScriptFetchResult(
                content = assetsScript,
                fromCloud = false,
                source = "assets"
            )
        }
    }

    private fun parserAssetResult(name: String): ScriptFetchResult {
        val safeName = normalizePathSegment(name) ?: return ScriptFetchResult("", false, "invalid_script_name")
        return ScriptFetchResult(readScriptFromAssets(safeName, "parsers"), false, "assets")
    }

    override suspend fun fetchAndCacheScript(scriptName: String, category: String, pullTaskId: String): String {
        return withContext(Dispatchers.IO) {
            getScriptWithInfo(scriptName, category, pullTaskId).content
        }
    }

    override suspend fun getScriptVersion(scriptName: String, category: String): Int? {
        return withContext(Dispatchers.IO) {
            val safeCategory = normalizePathSegment(category) ?: return@withContext null
            val safeScriptName = normalizePathSegment(scriptName) ?: return@withContext null
            val apkCategory = bundledParserComponentCategory(safeCategory, safeScriptName)
            if (apkCategory != null) {
                val asset = readScriptFromAssets(safeScriptName, apkCategory).take(4000)
                return@withContext ASSET_VERSION.find(asset)?.groupValues?.get(1)?.toIntOrNull()
            }
            val metaRaw = readMetaFromScopedCache("current", safeScriptName, safeCategory)
                ?: readMetaFromLocalCache(safeScriptName, safeCategory)
                ?: runCatching { fetchScriptMetaFromCloud(safeScriptName, safeCategory) }.getOrNull()
            parseScriptMeta(metaRaw)?.version
        }
    }

    override suspend fun reportScriptParseFeedback(
        scriptName: String,
        category: String,
        success: Boolean,
        errorMessage: String?,
        sourceUrl: String?,
        parseSessionId: String?,
        isSessionFinal: Boolean,
        finalResult: String?,
        failureType: String?,
        schoolSystemType: String?,
        attemptedParsers: List<String>,
        isWebVpn: Boolean?,
    ): Boolean {
        return withContext(Dispatchers.IO) {
            val safeCategory = normalizePathSegment(category) ?: return@withContext false
            val safeScriptName = normalizePathSegment(scriptName) ?: return@withContext false
            val scriptVersion = getScriptVersion(safeScriptName, safeCategory) ?: 0
            val payload = JSONObject()
                .put("scriptName", safeScriptName)
                .put("category", safeCategory)
                .put("scriptVersion", scriptVersion)
                .put("success", success)
                .put("errorMessage", DiagnosticReportMetadataPolicy.safeErrorCode(errorMessage))
                // 教务当前 URL 可能带 SSO ticket / token / 学号（在 userinfo、路径、查询或
                // fragment 里）。服务端只用到 host 与 origin 级关键词，且会原样入库/记日志，
                // 因此这里与解析报告一致，只提交规范化 origin，剥离其余部分。
                .put("sourceUrl", DiagnosticUrlPolicy.originOnly(sourceUrl))
                .put("parseSessionId", parseSessionId ?: "")
                .put("isSessionFinal", isSessionFinal)
                .put("finalResult", finalResult ?: "")
                .put("failureType", DiagnosticReportMetadataPolicy.safeErrorCode(failureType))
                .put("schoolSystemType", schoolSystemType ?: "")
                .put("attemptedParsers", JSONArray(attemptedParsers))
                .apply { isWebVpn?.let { put("isWebVpn", it) } }
                .toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            feedbackBaseUrls.any { baseUrl ->
                runCatching { postFeedback(baseUrl, body) }.getOrDefault(false)
            }
        }
    }

    private data class CloudScriptResult(
        val content: String?,
        val metaRaw: String?,
        val source: String
    )

    private fun fetchScriptFromCloud(scriptName: String, category: String): CloudScriptResult {
        for ((label, baseUrl) in manifestApiEndpoints.map { it.label to it.baseUrl }) {
            fetchScriptFromManifest(scriptName, category, baseUrl, "manifest_$label")?.let { return it }
        }
        for ((label, baseUrl) in scriptBaseUrls) {
            val result = tryFetch(baseUrl + category + "/" + scriptName)
            if (result != null) {
                return CloudScriptResult(result, null, "cloud_$label")
            }
        }
        return CloudScriptResult(null, null, "cloud_failed")
    }

    override suspend fun listParserCandidates(
        schoolSystemType: String,
        schoolId: String
    ): List<RemoteScriptDescriptor> = withContext(Dispatchers.IO) {
        val resolvedSystemType = schoolSystemType.ifBlank { getSavedSchoolSystemType() }
        listParserCandidatesFromManifest(ScriptSchoolContext.normalizeSystemType(resolvedSystemType))
    }

    private fun listParserCandidatesFromManifest(
        resolvedSystemType: String,
        pinnedAdapter: SchoolCatalogAdapter? = null,
    ): List<RemoteScriptDescriptor> {
        val resolvedSchoolId = pinnedAdapter?.let { it.scriptSchoolId ?: it.schoolId }.orEmpty()
        val appVersionCode = getAppVersionCode()
        val bucketIdHash = registryInstallBucketIdHash
        for ((_, baseUrl) in manifestApiEndpoints.map { it.label to it.baseUrl }) {
            val manifestJson = fetchManifestJson(
                baseUrl, resolvedSystemType, resolvedSchoolId, ::tryFetchScopedScript,
                appVersionCode, bucketIdHash,
            )
                ?: continue
            val scripts = manifestJson.optJSONArray("scripts") ?: continue
            if (appVersionCode < manifestJson.optLong("minClientVersionCode")) return emptyList()
            val candidates = mutableListOf<RemoteScriptDescriptor>()
            for (index in 0 until scripts.length()) {
                val item = scripts.optJSONObject(index) ?: continue
                if (item.optString("category") != "parsers") continue
                val descriptor = parseRemoteDescriptor(item)
                val eligible = if (pinnedAdapter == null) {
                    isSystemParserDescriptor(descriptor, resolvedSystemType) &&
                        isRegistryParserReleaseEligible(descriptor, appVersionCode, bucketIdHash)
                } else {
                    isVerifiedManifestPinEligible(pinnedAdapter, descriptor, appVersionCode, bucketIdHash)
                }
                if (eligible) candidates.add(descriptor)
            }
            // 主源返回的已签空列表也是发布决定，备用源只处理不可用或验签失败。
            return candidates.sortedWith(
                compareByDescending<RemoteScriptDescriptor> { it.priority }
                    .thenByDescending { it.version }
            )
        }
        return emptyList()
    }

    /** 拉取并验签 manifest，失败返回 null */
    private fun fetchManifestJson(
        baseUrl: String,
        schoolSystemType: String,
        schoolId: String,
        fetch: (String) -> String? = ::tryFetch,
        appVersionCode: Long = getAppVersionCode(),
        bucketIdHash: String = registryInstallBucketIdHash,
    ): JSONObject? {
        val manifestUrl = buildString {
            append(baseUrl).append("api/v1/scripts/manifest?platform=android")
            append("&appVersionCode=").append(appVersionCode)
            append("&installBucketIdHash=").append(urlEncode(bucketIdHash))
            append("&schoolSystemType=").append(urlEncode(schoolSystemType))
            if (schoolId.isNotBlank()) {
                append("&schoolId=").append(urlEncode(schoolId))
            }
            append("&selectionPolicy=").append(urlEncode(getScriptSelectionPolicy()))
        }
        val raw = fetch(manifestUrl) ?: return null
        val payload = readVerifiedScriptDocument(raw, ScriptSignedDocument.MANIFEST) ?: return null
        return JSONObject(payload.toString())
    }

    /** 读取本地记录的教务系统类型（由导入流程写入） */
    private fun getSavedSchoolSystemType(): String {
        val preferences = context.getSharedPreferences(
            ScriptSchoolContext.PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
        return preferences.getString(ScriptSchoolContext.KEY_SCHOOL_SYSTEM_TYPE, "").orEmpty()
    }

    private fun fetchScriptFromManifest(
        scriptName: String,
        category: String,
        baseUrl: String,
        source: String
    ): CloudScriptResult? {
        val schoolSystemType = systemTypeForScript(scriptName)
        val manifestJson = fetchManifestJson(
            baseUrl = baseUrl,
            schoolSystemType = schoolSystemType,
            schoolId = if (category == "parsers") "" else getSchoolIdForScript(schoolSystemType)
        ) ?: return null
        val descriptor = selectRemoteDescriptor(manifestJson, scriptName, category) ?: return null
        val script = tryFetch(descriptor.url).takeIf { !it.isNullOrBlank() } ?: return null
        if (descriptor.sha256.isNotBlank() && !hashSha256(script).equals(descriptor.sha256, ignoreCase = true)) {
            return null
        }
        val metaRaw = tryFetch(descriptor.metaUrl)
            ?: buildDescriptorMeta(descriptor)
        return CloudScriptResult(script, metaRaw, source)
    }

    private fun fetchScriptMetaFromCloud(scriptName: String, category: String): String? {
        val metaName = buildMetaFileName(scriptName)
        for ((_, baseUrl) in scriptBaseUrls) {
            val result = tryFetch(baseUrl + category + "/" + metaName)
            if (result != null) {
                return result
            }
        }
        return null
    }

    /** 解析器只能从已签 manifest 指定的 HTTPS release 路径获取完整发布包。 */
    private fun fetchScopedParserBundle(descriptor: RemoteScriptDescriptor): CachedScriptRelease? {
        if (!validPinnedBundleUrl(descriptor, manifestApiEndpoints.map { it.baseUrl })) return null
        val raw = tryFetchScopedScript(descriptor.bundleUrl) ?: return null
        return verifyParserBundle(raw) {
            matchesPinnedBundle(it, descriptor)
        }
    }

    /** 回读、激活和回滚只认 bundle 内签过的系统轨道与内容。 */
    private fun verifyCachedSystemParser(
        cached: CachedScriptRelease?,
        expectedKey: String,
        descriptor: RemoteScriptDescriptor? = null,
    ): CachedScriptRelease? {
        if (cached == null || cached.scriptKey != expectedKey) return null
        val raw = cached.metaRaw
        return verifyParserBundle(raw) {
            matchesSystemParserTrack(it, expectedKey) &&
                (descriptor == null || matchesPinnedBundle(it, descriptor))
        }?.takeIf { it.releaseId == cached.releaseId }
    }

    private fun verifyParserBundle(raw: String, acceptScope: (JsonObject) -> Boolean): CachedScriptRelease? =
        verifyScopedParserBundle(
            raw, rsaSignature, { legacyCanonicalDocument(raw, ScriptSignedDocument.BUNDLE) },
            { readScriptFromAssets(COMMON_PARSER_UTILS_NAME, "parsers") }, acceptScope,
        )

    /** 下载、验签并解析一个不可变 release bundle。 */
    private fun fetchImmutableBundle(
        descriptor: RemoteScriptDescriptor,
        expectedScriptKey: String,
    ): CachedScriptRelease? {
        if (descriptor.releaseId.isBlank()) return null
        if (descriptor.bundleUrl.isBlank()) {
            val content = tryFetch(descriptor.url)?.takeIf { it.isNotBlank() } ?: return null
            val metaRaw = tryFetch(descriptor.metaUrl) ?: buildDescriptorMeta(descriptor)
            if (!isWithinByteLimit(content, MAX_SCRIPT_BYTES) || !verifyScript(content, metaRaw, allowUnsigned = false)) return null
            return CachedScriptRelease(expectedScriptKey, descriptor.releaseId, content, metaRaw.orEmpty(), emptyList())
        }
        val raw = tryFetch(descriptor.bundleUrl) ?: return null
        val payload = readVerifiedScriptDocument(raw, ScriptSignedDocument.BUNDLE) ?: return null
        val bundle = JSONObject(payload.toString())
        if (bundle.optString("releaseId") != descriptor.releaseId) return null
        val bundleScriptKey = bundle.optString("scriptKey")
        if (bundleScriptKey.isNotBlank() && bundleScriptKey != expectedScriptKey) return null
        val script = bundle.optJSONObject("script") ?: return null
        val content = script.optString("content")
        val metaRaw = JSONObject()
            .put("sha256", script.optString("sha256"))
            .put("signature", script.optString("signature"))
            .put("alg", script.optString("alg", "rsa-sha256"))
            .put("version", bundle.optInt("version", descriptor.version))
            .put("releaseId", descriptor.releaseId)
            .toString()
        if (!isWithinByteLimit(content, MAX_SCRIPT_BYTES) || !verifyScript(content, metaRaw, allowUnsigned = false)) return null
        val dependencies = mutableListOf<String>()
        val dependencyArray = bundle.optJSONArray("dependencies")
        if (dependencyArray != null) {
            for (index in 0 until dependencyArray.length()) {
                val dependency = dependencyArray.optJSONObject(index) ?: return null
                val dependencyContent = dependency.optString("content")
                val dependencyMeta = JSONObject()
                    .put("sha256", dependency.optString("sha256"))
                    .put("signature", dependency.optString("signature"))
                    .put("alg", dependency.optString("alg", "rsa-sha256"))
                    .put("version", dependency.optInt("version", 0))
                    .put("releaseId", dependency.optString("releaseId"))
                    .toString()
                if (!isWithinByteLimit(dependencyContent, MAX_SCRIPT_BYTES) ||
                    !verifyScript(dependencyContent, dependencyMeta, allowUnsigned = false)
                ) {
                    return null
                }
                dependencies.add(dependencyContent)
            }
        }
        val totalBytes = content.toByteArray(Charsets.UTF_8).size +
            dependencies.sumOf { dependency -> dependency.toByteArray(Charsets.UTF_8).size }
        if (totalBytes > MAX_BUNDLE_BYTES) return null
        return CachedScriptRelease(expectedScriptKey, descriptor.releaseId, content, metaRaw, dependencies)
    }

    private fun tryFetchScopedScript(url: String): String? = runCatching {
        val request = Request.Builder().url(url).build()
        scopedScriptClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.byteStream()?.readCatalogBytes(SCRIPT_BUNDLE_DOCUMENT_BYTES)?.decodeToString(
                throwOnInvalidSequence = true
            )
        }
    }.getOrNull()

    /** 远端不可用或候选已隔离时，依次回落 active、previous stable 与 assets。 */
    private fun readReleaseFallback(descriptor: RemoteScriptDescriptor, scriptKey: String): ScriptFetchResult {
        val active = releaseCache.readActive(scriptKey)
        if (active != null) {
            return ScriptFetchResult(
                content = active.content,
                fromCloud = false,
                source = "release_active",
                releaseId = active.releaseId,
                scriptKey = active.scriptKey,
                scopeKind = descriptor.scopeKind,
                scopeId = descriptor.scopeId,
                schoolSystemType = descriptor.schoolSystemType,
                version = descriptor.version,
                dependencyContents = active.dependencies
            )
        }
        val previous = releaseCache.readPreviousStable(scriptKey)
        if (previous != null) {
            return ScriptFetchResult(
                content = previous.content,
                fromCloud = false,
                source = "release_previous_stable",
                releaseId = previous.releaseId,
                scriptKey = previous.scriptKey,
                scopeKind = descriptor.scopeKind,
                scopeId = descriptor.scopeId,
                schoolSystemType = descriptor.schoolSystemType,
                version = descriptor.version,
                dependencyContents = previous.dependencies
            )
        }
        return ScriptFetchResult(
            content = readScriptFromAssets(descriptor.name, descriptor.category),
            fromCloud = false,
            source = "assets",
            scriptKey = scriptKey,
            scopeKind = descriptor.scopeKind,
            scopeId = descriptor.scopeId,
            schoolSystemType = descriptor.schoolSystemType
        )
    }

    /** 上报 descriptor 对应的匿名聚合激活事件。 */
    private fun reportActivationEvent(descriptor: RemoteScriptDescriptor, eventType: String, errorCode: String) {
        reportActivationEvent(
            ScriptFetchResult(
                content = "",
                fromCloud = true,
                source = "release_staging",
                releaseId = descriptor.releaseId,
                scriptKey = descriptor.scriptKey,
                scopeKind = descriptor.scopeKind,
                scopeId = descriptor.scopeId,
                schoolSystemType = descriptor.schoolSystemType
            ),
            eventType,
            errorCode
        )
    }

    /** 上报 release、学校和结果维度，不包含安装桶或设备标识。 */
    private fun reportActivationEvent(result: ScriptFetchResult, eventType: String, errorCode: String) {
        if (result.releaseId.isBlank()) return
        runCatching {
            val payload = JSONObject()
                .put("releaseId", result.releaseId)
                .put("schoolId", result.scopeId.takeIf { result.scopeKind == "school" }.orEmpty())
                .put("schoolSystemType", result.schoolSystemType)
                .put("eventType", eventType)
                .put("errorCode", DiagnosticReportMetadataPolicy.safeErrorCode(errorCode))
                .toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            activationEventUrls.any { url -> postActivationEvent(url, body) }
        }
    }

    /** 最佳努力提交激活事件。 */
    private fun postActivationEvent(url: String, body: okhttp3.RequestBody): Boolean {
        val request = Request.Builder().url(url).post(body).build()
        client.newCall(request).execute().use { response -> return response.isSuccessful }
    }

    /** 按 UTF-8 字节数限制远端代码。 */
    private fun isWithinByteLimit(content: String, limit: Int): Boolean {
        return content.isNotBlank() && content.toByteArray(Charsets.UTF_8).size <= limit
    }

    private fun tryFetch(url: String): String? {
        return try {
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            if (response.isSuccessful) {
                response.body?.string()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun postFeedback(baseScriptsUrl: String, body: okhttp3.RequestBody): Boolean {
        val baseHostUrl = baseScriptsUrl.removeSuffix("scripts/")
        val request = Request.Builder()
            .url("${baseHostUrl}api/v1/script_feedback")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            return response.isSuccessful
        }
    }

    /**
     * 上报脚本拉取统计（最佳努力，不影响主流程）
     *
     * 每次脚本请求都会触发一次上报，用于服务端统计：
     * - 来自云端（主域名/备用域名）
     * - 降级本地缓存
     * - 降级 assets
     */
    private fun reportScriptPullStat(scriptName: String, category: String, source: String, pullTaskId: String) {
        runCatching {
            val payload = JSONObject()
                .put("scriptName", scriptName)
                .put("category", category)
                .put("source", source)
                .put("pullTaskId", pullTaskId)
                .put("fromCloud", source == "cloud_primary" || source == "cloud_fallback")
                .put("timestamp", System.currentTimeMillis())
                .toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            for (url in pullStatUrls) {
                if (postScriptPull(url, body)) {
                    break
                }
            }
        }
    }

    private fun postScriptPull(url: String, body: okhttp3.RequestBody): Boolean {
        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            return response.isSuccessful
        }
    }

    private fun saveScriptToLocalCache(scriptName: String, category: String, content: String) {
        try {
            val dir = File(context.filesDir, "scripts/$category")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val file = File(dir, scriptName)
            file.writeText(content)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun saveScriptToScopedCache(scope: String, scriptName: String, category: String, content: String) {
        try {
            val dir = File(context.filesDir, "scripts/$scope/$category")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            File(dir, scriptName).writeText(content)
        } catch (_: Exception) {
        }
    }

    private fun saveMetaToLocalCache(scriptName: String, category: String, metaRaw: String?) {
        if (metaRaw.isNullOrBlank()) return
        try {
            val dir = File(context.filesDir, "scripts/$category")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val file = File(dir, buildMetaFileName(scriptName))
            file.writeText(metaRaw)
        } catch (_: Exception) {
        }
    }

    private fun saveMetaToScopedCache(scope: String, scriptName: String, category: String, metaRaw: String?) {
        if (metaRaw.isNullOrBlank()) return
        try {
            val dir = File(context.filesDir, "scripts/$scope/$category")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            File(dir, buildMetaFileName(scriptName)).writeText(metaRaw)
        } catch (_: Exception) {
        }
    }

    private fun promoteCurrentScriptToPrevious(scriptName: String, category: String) {
        val currentScript = readScriptFromScopedCache("current", scriptName, category)
            ?: readScriptFromLocalCache(scriptName, category)
            ?: return
        val currentMeta = readMetaFromScopedCache("current", scriptName, category)
            ?: readMetaFromLocalCache(scriptName, category)
        saveScriptToScopedCache("previous_stable", scriptName, category, currentScript)
        saveMetaToScopedCache("previous_stable", scriptName, category, currentMeta)
    }

    private fun readScriptFromLocalCache(scriptName: String, category: String): String? {
        return try {
            val file = File(context.filesDir, "scripts/$category/$scriptName")
            if (file.exists()) {
                file.readText()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun readScriptFromScopedCache(scope: String, scriptName: String, category: String): String? {
        return try {
            val file = File(context.filesDir, "scripts/$scope/$category/$scriptName")
            if (file.exists()) file.readText() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readMetaFromLocalCache(scriptName: String, category: String): String? {
        return try {
            val file = File(context.filesDir, "scripts/$category/${buildMetaFileName(scriptName)}")
            if (file.exists()) {
                file.readText()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readMetaFromScopedCache(scope: String, scriptName: String, category: String): String? {
        return try {
            val file = File(context.filesDir, "scripts/$scope/$category/${buildMetaFileName(scriptName)}")
            if (file.exists()) file.readText() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readScriptFromAssets(scriptName: String, category: String): String {
        return try {
            val path = if (category.isNotEmpty()) "$category/$scriptName" else scriptName
            context.assets.open(path).bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            ""
        }
    }

    private fun buildCacheKey(category: String, scriptName: String): String {
        return "$category/$scriptName"
    }

    private fun buildMetaFileName(scriptName: String): String {
        val base = scriptName.removeSuffix(".js")
        return "$base.meta.json"
    }

    private suspend fun updateMemoryCache(cacheKey: String, content: String) {
        cacheMutex.withLock {
            memoryCache[cacheKey] = MemoryCacheEntry(content, System.currentTimeMillis())
        }
    }

    private fun isMemoryCacheValid(fetchedAt: Long): Boolean {
        val now = System.currentTimeMillis()
        return now - fetchedAt <= memoryTtlMillis
    }

    private fun normalizePathSegment(value: String): String? {
        if (value.isBlank()) return null
        val trimmed = value.trim()
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) return null
        val isValid = trimmed.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
        return if (isValid) trimmed else null
    }

    private fun verifyScript(content: String, metaRaw: String?, allowUnsigned: Boolean): Boolean {
        val meta = parseScriptMeta(metaRaw) ?: return allowUnsigned
        val sha256 = hashSha256(content)
        if (!sha256.equals(meta.sha256, ignoreCase = true)) return false
        if (scriptVerifyPublicKey.isBlank()) return allowUnsigned
        if (meta.signature.isBlank() || meta.alg != "rsa-sha256") return false
        return verifyRsaSignature(content, meta.signature)
    }

    private fun parseScriptMeta(raw: String?): ScriptMeta? {
        if (raw.isNullOrBlank()) return null
        return try {
            val json = JSONObject(raw)
            ScriptMeta(
                sha256 = json.optString("sha256"),
                signature = json.optString("signature"),
                alg = json.optString("alg"),
                version = json.optInt("version").takeIf { it > 0 }
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun verifyRsaSignature(content: String, signature: String): Boolean {
        return runCatching {
            rsaSignature.verify(content.toByteArray(Charsets.UTF_8), Base64.getDecoder().decode(signature))
        }.getOrDefault(false)
    }

    /** 紧凑服务端协议与历史 Android 序列化共用既有 RSA 公钥。 */
    private fun readVerifiedScriptDocument(raw: String, document: ScriptSignedDocument): JsonObject? {
        if (scriptVerifyPublicKey.isBlank() || !isWithinByteLimit(raw, SCRIPT_BUNDLE_DOCUMENT_BYTES)) return null
        return verifyScriptDocument(raw, document, rsaSignature) {
            legacyCanonicalDocument(raw, document)
        }
    }

    private fun legacyCanonicalDocument(raw: String, document: ScriptSignedDocument): String {
        val legacy = JSONObject(JSONObject(raw).toString()).apply {
            remove(document.signature)
            remove(document.algorithm)
        }
        return canonicalJson(legacy)
    }

    private fun selectRemoteDescriptor(
        manifestJson: JSONObject,
        scriptName: String,
        category: String
    ): RemoteScriptDescriptor? {
        val scripts = manifestJson.optJSONArray("scripts") ?: return null
        val appVersionCode = getAppVersionCode()
        val candidates = mutableListOf<RemoteScriptDescriptor>()
        for (index in 0 until scripts.length()) {
            val item = scripts.optJSONObject(index) ?: continue
            if (item.optString("name") != scriptName || item.optString("category") != category) continue
            val descriptor = parseRemoteDescriptor(item)
            if (descriptor.requiresCatalogPin()) continue
            if (descriptor.killSwitch) continue
            if (appVersionCode < descriptor.minAppVersionCode) continue
            val maxVersion = descriptor.maxAppVersionCode
            if (maxVersion != null && appVersionCode > maxVersion) continue
            if (!isInRollout(descriptor)) continue
            candidates.add(descriptor)
        }
        return candidates.maxWithOrNull(
            compareBy<RemoteScriptDescriptor> { it.priority }.thenBy { it.version }
        )
    }

    private fun RemoteScriptDescriptor.requiresCatalogPin(): Boolean =
        category == "parsers" &&
            (scopeKind == "school" || schoolIds.isNotEmpty() || schoolBindingId != null)

    private fun parseRemoteDescriptor(item: JSONObject): RemoteScriptDescriptor {
        return RemoteScriptDescriptor(
            scriptId = item.optString("scriptId"),
            targetType = item.optString("targetType", "parser"),
            category = item.optString("category"),
            name = item.optString("name"),
            version = item.optInt("version", 0),
            releaseId = item.optString("releaseId"),
            releaseStage = item.optString("releaseStage", item.optString("channel")),
            channel = item.optString("channel"),
            url = item.optString("url"),
            metaUrl = item.optString("metaUrl"),
            sha256 = item.optString("sha256"),
            signature = item.optString("signature"),
            alg = item.optString("alg"),
            priority = item.optInt("priority", 0),
            schoolSystemTypes = item.optJSONArray("schoolSystemTypes").toStringList(),
            schoolIds = item.optJSONArray("schoolIds").toStringList(),
            rolloutPercent = item.optInt("rolloutPercent", 100),
            killSwitch = item.optBoolean("killSwitch", false),
            minAppVersionCode = item.optLong("minAppVersionCode", 0L),
            maxAppVersionCode = item.optLong("maxAppVersionCode", 0L).takeIf { it > 0L },
            parserApiVersion = item.optInt("parserApiVersion", 1),
            runnerContractVersion = item.optInt("runnerContractVersion", 1),
            schoolBindingId = item.optString("schoolBindingId").takeIf { value -> value.isNotBlank() },
            selectionPolicy = item.optString("selectionPolicy", "auto"),
            dependencies = item.optJSONArray("dependencies").toDependencyList(),
            changelog = item.optString("changelog"),
            scriptKey = item.optString("scriptKey"),
            bundleUrl = item.optString("bundleUrl"),
            scopeKind = item.optString("scopeKind", "global"),
            scopeId = item.optString("scopeId"),
            schoolSystemType = item.optString("schoolSystemType", "UNKNOWN")
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    private fun JSONArray?.toDependencyList(): List<ScriptDependency> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val item = optJSONObject(index) ?: continue
                add(
                    ScriptDependency(
                        category = item.optString("category"),
                        name = item.optString("name"),
                        version = item.optInt("version", 0),
                        releaseId = item.optString("releaseId"),
                        url = item.optString("url"),
                        metaUrl = item.optString("metaUrl"),
                        sha256 = item.optString("sha256"),
                        signature = item.optString("signature"),
                        alg = item.optString("alg", "rsa-sha256")
                    )
                )
            }
        }
    }

    private fun buildDescriptorMeta(descriptor: RemoteScriptDescriptor): String? {
        if (descriptor.sha256.isBlank() || descriptor.signature.isBlank()) return null
        return JSONObject()
            .put("sha256", descriptor.sha256)
            .put("signature", descriptor.signature)
            .put("alg", descriptor.alg)
            .put("version", descriptor.version)
            .put("releaseId", descriptor.releaseId)
            .toString()
    }

    private fun isInRollout(descriptor: RemoteScriptDescriptor): Boolean {
        val rollout = descriptor.rolloutPercent.coerceIn(0, 100)
        if (rollout >= 100) return true
        if (rollout <= 0) return false
        val bucketSource = getInstallBucketId() + ":" + descriptor.scriptId + ":" + descriptor.releaseId
        val bucket = hashSha256(bucketSource).take(8).toLong(16) % 100
        return bucket < rollout
    }

    private fun getInstallBucketId(): String {
        val preferences = context.getSharedPreferences("script_runtime", Context.MODE_PRIVATE)
        val existing = preferences.getString("install_bucket_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString()
        preferences.edit().putString("install_bucket_id", created).apply()
        return created
    }

    private fun getScriptSelectionPolicy(): String {
        val preferences = context.getSharedPreferences("script_runtime", Context.MODE_PRIVATE)
        return preferences.getString("selection_policy", "auto") ?: "auto"
    }

    private fun getSchoolIdForScript(schoolSystemType: String): String {
        if (schoolSystemType.isBlank()) return ""
        val preferences = context.getSharedPreferences(
            ScriptSchoolContext.PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
        val savedSystemType = preferences.getString(ScriptSchoolContext.KEY_SCHOOL_SYSTEM_TYPE, "").orEmpty()
        if (savedSystemType.isNotBlank() && savedSystemType != schoolSystemType) return ""
        return preferences.getString(ScriptSchoolContext.KEY_SCHOOL_ID, "").orEmpty()
    }

    private fun systemTypeForScript(scriptName: String): String {
        val lower = scriptName.lowercase()
        return when {
            lower.contains("qiangzhi") -> "QIANGZHI"
            lower.contains("kingosoft") -> "KINGOSOFT"
            lower.contains("qidi") -> "QIDI"
            lower.contains("chaoxing") -> "CHAOXING"
            lower.contains("zhengfang") || lower.startsWith("zf_") -> "ZF"
            else -> ""
        }
    }

    private fun getAppVersionCode(): Long {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
        }.getOrDefault(0L)
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, Charsets.UTF_8.name())
    }

    private fun canonicalJson(value: Any?): String {
        return when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> {
                val keys = value.keys().asSequence().toList().sorted()
                keys.joinToString(prefix = "{", postfix = "}") { key ->
                    JSONObject.quote(key) + ":" + canonicalJson(value.opt(key))
                }
            }
            is JSONArray -> {
                buildString {
                    append("[")
                    for (index in 0 until value.length()) {
                        if (index > 0) append(",")
                        append(canonicalJson(value.opt(index)))
                    }
                    append("]")
                }
            }
            is Number, is Boolean -> value.toString()
            else -> JSONObject.quote(value.toString())
        }
    }

    private companion object {
        val ASSET_DIRECTORIES = setOf("js", "parsers", "runtime")
        val SCRIPT_FILE_NAME = Regex("[A-Za-z0-9_-]+\\.js")
        const val MAX_SCRIPT_BYTES = 512 * 1024
        const val MAX_BUNDLE_BYTES = 512 * 1024
        val ASSET_VERSION = Regex("@version\\s+(\\d{1,9})")
    }
}
