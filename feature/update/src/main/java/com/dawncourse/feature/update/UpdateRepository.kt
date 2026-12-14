package com.dawncourse.feature.update

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import retrofit2.Retrofit
import retrofit2.Callback
import retrofit2.Response
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Url
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import retrofit2.Call
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 更新检查 API 接口定义
 * 通过 Retrofit 调用服务端接口获取版本信息
 */
interface UpdateApi {
    /**
     * 获取最新版本信息
     * 请求 version.json 文件
     */
    @Headers(
        "Accept: application/vnd.github.raw+json",
        "X-GitHub-Api-Version: 2022-11-28"
    )
    @GET
    fun getUpdateInfo(@Url endpointUrl: String): Call<UpdateInfo>
}

/** 更新检查专用客户端工厂；仅在首次真正检查更新时创建底层客户端。 */
@Singleton
open class UpdateHttpClientFactory @Inject constructor() {
    /** 创建更新检查专用客户端，允许旧 TLS 服务端在 HTTPS 前提下保持兼容。 */
    open fun create(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .connectionSpecs(buildUpdateConnectionSpecs())
        .build()
}

/**
 * 更新仓库
 * 负责从可信节点获取版本信息，并在应用私有目录下载、验证更新包。
 */
@Singleton
class UpdateRepository @Inject constructor(
    private val clientFactory: UpdateHttpClientFactory,
    private val packageDownloader: Lazy<UpdatePackageDownloader>,
) {
    /**
     * 检查更新失败异常（可恢复）
     *
     * 设计目标：
     * - 对外返回 Result.failure 时提供“用户可理解”的 message
     * - 保留底层 cause（网络异常/HTTP 异常等）用于定位问题，但不打印堆栈
     */
    class UpdateCheckException(
        val userMessage: String,
        val debugDetails: List<UpdateEndpointRequestException> = emptyList(),
        cause: Throwable? = null
    ) : Exception(userMessage, cause)

    /** 首次更新检查时才创建基础客户端，避免 Hilt 图构造阻塞冷启动。 */
    private val baseClient: OkHttpClient by lazy(clientFactory::create)

    /**
     * 创建 Retrofit API 实例
     * @param endpoint 节点地址与总请求超时
     */
    private fun createApi(endpoint: UpdateEndpointConfig): UpdateApi {
        val endpointClient = baseClient.newBuilder()
            .callTimeout(endpoint.requestTimeoutSeconds, TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder()
            .baseUrl(endpoint.baseUrl)
            .client(endpointClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(UpdateApi::class.java)
    }

    private val endpointConfigs = buildUpdateEndpointConfigs()

    /**
     * 检查更新
     * 优先请求自建动态灰度与热切线路接口，失败时按顺序回退静态与 GitHub/CDN 节点；
     * 请求成功也必须通过下载链接和哈希校验。
     *
     * @param currentVersionCode 当前客户端版本号（用于精准强更判断，可选）
     * @param channel 更新通道（stable / beta）
     * @return Result<UpdateInfo> 更新信息结果封装
     */
    suspend fun checkUpdate(
        currentVersionCode: Long = 0L,
        channel: String = "stable"
    ): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        val activeEndpoints = if (currentVersionCode > 0L || channel != "stable") {
            buildDynamicUpdateEndpointConfigs(
                currentVersionCode = currentVersionCode,
                channel = channel,
                abi = android.os.Build.SUPPORTED_ABIS?.firstOrNull()
            )
        } else {
            buildDynamicUpdateEndpointConfigs()
        }
        try {
            val body = resolveUpdateInfoFromEndpoints(activeEndpoints) { endpoint ->
                requestUpdateInfo(
                    api = createApi(endpoint),
                    endpointLabel = endpoint.label,
                    endpointUrl = endpoint.versionInfoUrl
                )
            }
            return@withContext Result.success(body)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: UpdateEndpointsExhaustedException) {
            val exception = UpdateCheckException(
                userMessage = "检查更新失败，请稍后重试",
                debugDetails = failure.failures,
                cause = failure.failures.lastOrNull() ?: failure
            )
            return@withContext Result.failure(exception)
        } catch (failure: Exception) {
            val endpoint = activeEndpoints.first()
            val endpointFailure = UpdateEndpointRequestException(
                endpointLabel = endpoint.label,
                endpointUrl = endpoint.versionInfoUrl,
                stage = "request",
                detail = failure.message ?: "unknown_error",
                cause = failure
            )
            val exception = UpdateCheckException(
                userMessage = "检查更新失败，请检查网络或稍后重试",
                debugDetails = listOf(endpointFailure),
                cause = endpointFailure
            )
            return@withContext Result.failure(exception)
        }
    }

    /**
     * 在应用私有目录下载并验证更新 APK。
     *
     * 下载取消必须继续向上传播，避免用户关闭弹窗后仍在后台写文件。
     */
    suspend fun downloadUpdate(
        updateInfo: UpdateInfo,
        onProgress: (Int?) -> Unit
    ): Result<DownloadedUpdatePackage> {
        return try {
            Result.success(packageDownloader.get().download(updateInfo, onProgress))
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    /**
     * 执行一次更新信息请求，并在失败时返回带节点上下文的异常。
     */
    private suspend fun requestUpdateInfo(
        api: UpdateApi,
        endpointLabel: String,
        endpointUrl: String
    ): UpdateInfo = suspendCancellableCoroutine { continuation ->
        val call = try {
            api.getUpdateInfo(endpointUrl)
        } catch (failure: Exception) {
            continuation.resumeWithException(
                UpdateEndpointRequestException(
                    endpointLabel = endpointLabel,
                    endpointUrl = endpointUrl,
                    stage = "request",
                    detail = failure.message ?: "unknown_error",
                    cause = failure
                )
            )
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback<UpdateInfo> {
            override fun onResponse(call: Call<UpdateInfo>, response: Response<UpdateInfo>) {
                if (!continuation.isActive) return
                val body = response.body()
                val actualResponseUrl = response.raw().request.url.toString()
                val result = when {
                    !isExpectedUpdateMetadataResponseUrl(endpointUrl, actualResponseUrl) -> Result.failure(
                        UpdateEndpointRequestException(
                            endpointLabel = endpointLabel,
                            endpointUrl = endpointUrl,
                            stage = "redirect",
                            detail = "更新元数据响应离开了预期来源或协议"
                        )
                    )
                    !response.isSuccessful || body == null -> Result.failure(
                        UpdateEndpointRequestException(
                            endpointLabel = endpointLabel,
                            endpointUrl = endpointUrl,
                            stage = "http",
                            detail = "HTTP ${response.code()}（响应为空或状态异常）"
                        )
                    )
                    else -> validateUpdateInfo(body)?.let(Result.Companion::success) ?: Result.failure(
                        UpdateEndpointRequestException(
                            endpointLabel = endpointLabel,
                            endpointUrl = endpointUrl,
                            stage = "validation",
                            detail = "更新元数据中的下载链接或 SHA-256 未通过安全校验"
                        )
                    )
                }
                result.fold(
                    onSuccess = continuation::resume,
                    onFailure = continuation::resumeWithException
                )
            }

            override fun onFailure(call: Call<UpdateInfo>, failure: Throwable) {
                if (!continuation.isActive) return
                continuation.resumeWithException(
                    UpdateEndpointRequestException(
                        endpointLabel = endpointLabel,
                        endpointUrl = endpointUrl,
                        stage = "request",
                        detail = failure.message ?: "unknown_error",
                        cause = failure
                    )
                )
            }
        })
    }
}
