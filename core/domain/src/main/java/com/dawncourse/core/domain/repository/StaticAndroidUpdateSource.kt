package com.dawncourse.core.domain.repository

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
