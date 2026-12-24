package com.dawncourse.core.domain.repository

/** 静态更新镜像的受控站点标识，避免向界面或诊断日志泄露完整地址。 */
enum class StaticUpdateMirrorId {
    /** CNB 匿名镜像。 */
    CNB,

    /** GitCode / AtomGit 匿名镜像。 */
    GITCODE,

    /** GitHub Raw 匿名镜像。 */
    GITHUB,

    /** 其他已配置的静态镜像或本地状态。 */
    OTHER,
}

/** 静态更新拉取与校验的受控阶段。 */
enum class StaticUpdateFailureStage {
    /** 拉取签名清单。 */
    MANIFEST_FETCH,

    /** 解码、验签或核对清单一致性。 */
    MANIFEST_VERIFY,

    /** 检查清单有效期。 */
    MANIFEST_EXPIRED,

    /** 下载签名引用的资源对象。 */
    OBJECT_FETCH,

    /** 校验资源包内容、兼容性或修订下限。 */
    RELEASE_VERIFY,

    /** 读写本地无备份缓存。 */
    CACHE_UNAVAILABLE,
}

/** 静态更新失败的受控原因分类。 */
enum class StaticUpdateFailureReason {
    /** 远端返回非 200 HTTP 状态码。 */
    HTTP_ERROR,

    /** 连接或读取超时。 */
    TIMEOUT,

    /** 域名解析失败。 */
    DNS_ERROR,

    /** HTTPS/TLS 握手或证书校验失败。 */
    TLS_ERROR,

    /** 其他网络或读写 IO 异常。 */
    NETWORK_IO,

    /** 远端响应体为空。 */
    RESPONSE_EMPTY,

    /** 远端响应体超出安全大小上限。 */
    RESPONSE_TOO_LARGE,

    /** 签名、JSON 格式或字段校验失败。 */
    SIGNATURE_OR_FORMAT,

    /** 清单已过期或尚未生效。 */
    EXPIRED,

    /** 多镜像内容不一致或修订号回退。 */
    ROLLBACK_OR_INCONSISTENT,

    /** 本地缓存不可读或写入失败。 */
    CACHE_UNAVAILABLE,

    /** 未归类的受控失败。 */
    UNKNOWN,
}

/** 单次静态更新尝试的结构化脱敏诊断，仅保留受控枚举与 HTTP 状态码。 */
data class StaticUpdateAttemptDiagnostic(
    val mirror: StaticUpdateMirrorId,
    val stage: StaticUpdateFailureStage,
    val reason: StaticUpdateFailureReason,
    val httpStatus: Int? = null,
)

/** 已配置静态更新源但无法获取可用签名清单时抛出的受控异常。 */
class StaticAndroidUpdateUnavailableException(
    val attempts: List<StaticUpdateAttemptDiagnostic>,
    val cacheUnavailable: Boolean = false,
    message: String = "暂无可用的签名更新清单",
) : IllegalStateException(message)

/** 读取已验签并与目录、指纹、适配器规则一并持久化的 Android 更新信息。 */
interface StaticAndroidUpdateSource {
    /**
     * 返回有效清单中的更新 JSON。未配置发布源或清单不含 APK 时成功返回 `null`。
     * 已配置但没有可用清单时返回失败。协程取消继续向上传播。
     *
     * @param refresh 是否尝试匿名刷新，下载前传 `false` 检查当前缓存的授权。
     */
    suspend fun readUpdate(refresh: Boolean): Result<String?>
}
