package com.dawncourse.core.data.repository

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.repository.WebDavCredentialsRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * WebDAV 账号仓库实现
 *
 * 使用 EncryptedSharedPreferences 将 WebDAV 的服务器地址、账号与密码加密存储，
 * 同时通过 Flow 对外暴露当前账号状态。
 */
@Singleton
class WebDavCredentialsRepositoryImpl internal constructor(
    openPreferences: () -> SharedPreferences,
) : WebDavCredentialsRepository {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        openPreferences = { openEncryptedPreferences(context) },
    )

    /** 服务器地址键 */
    private val keyServerUrl = "dc_webdav.server_url"
    /** 账号键 */
    private val keyUsername = "dc_webdav.username"
    /** 密码键 */
    private val keyPassword = "dc_webdav.password"

    /** 读取、保存和清除共用一把锁。加密存储只在持锁的 IO 路径打开。 */
    private val mutex = Mutex()
    private val preferences by lazy(LazyThreadSafetyMode.NONE, openPreferences)
    private var credentialsLoaded = false

    /** 仅发布从存储首次读到或已同步提交的账号。 */
    private val _credentials = MutableStateFlow<WebDavCredentials?>(null)
    /** 对外只读 Flow，首次订阅先加载旧账号。 */
    override val credentials: Flow<WebDavCredentials?> = _credentials.onStart { getCredentials() }

    /**
     * 从加密存储中读取账号信息
     */
    private fun readCredentials(): WebDavCredentials? {
        val url = preferences.getString(keyServerUrl, null) ?: return null
        val username = preferences.getString(keyUsername, null) ?: return null
        val password = preferences.getString(keyPassword, null) ?: return null
        return WebDavCredentials(serverUrl = url, username = username, password = password)
    }

    /** 只在第一次成功读取后固定进程内基准，初始化失败仍允许后续读取重试。 */
    private fun loadCredentialsLocked() {
        if (!credentialsLoaded) {
            _credentials.value = readCredentials()
            credentialsLoaded = true
        }
    }

    /**
     * 返回最后确认的账号，避免从 SharedPreferences 读回失败提交写入的缓存。
     */
    override suspend fun getCredentials(): WebDavCredentials? = withContext(Dispatchers.IO) {
        mutex.withLock {
            runSuspendCatching { loadCredentialsLocked() }
            _credentials.value
        }
    }

    /**
     * 校验地址后同步保存账号，成功才更新 Flow。
     */
    override suspend fun saveCredentials(credentials: WebDavCredentials) {
        val serverUrl = normalizeWebDavServerUrl(credentials.serverUrl)
        replaceCredentials(credentials.copy(serverUrl = serverUrl))
    }

    /**
     * 同步清空账号，失败时保留最后确认的账号。
     */
    override suspend fun clearCredentials() {
        replaceCredentials(null)
    }

    /** 同一临界区内提交并更新读流，任何未确认写入都不能改变仓库对外状态。 */
    private suspend fun replaceCredentials(value: WebDavCredentials?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val editor = runSuspendCatching {
                loadCredentialsLocked()
                editCredentials(value)
            }.getOrElse { throw IOException("WebDAV 凭据存储不可用") }

            if (runSuspendCatching { editor.commit() }.getOrNull() != true) {
                // commit 可能已经改变进程内缓存。尽力恢复旧值，硬故障时仍以已确认快照对外提供读取。
                runSuspendCatching { editCredentials(_credentials.value).commit() }
                throw IOException("WebDAV 凭据写盘未确认")
            }
            _credentials.value = value
        }
    }

    /** 三个字段始终一起写入或清除。 */
    private fun editCredentials(value: WebDavCredentials?): SharedPreferences.Editor {
        val editor = preferences.edit()
        return if (value == null) {
            editor.clear()
        } else {
            editor.putString(keyServerUrl, value.serverUrl)
                .putString(keyUsername, value.username)
                .putString(keyPassword, value.password)
        }
    }

    private companion object {
        /** SharedPreferences 文件名 */
        const val PREFS_NAME = "dc_webdav_credentials"

        /** 获取原加密文件的 SharedPreferences 实例。 */
        fun openEncryptedPreferences(context: Context): SharedPreferences = EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
}

/** 账号保存与同步请求共用原有 HttpUrl 校验，错误不包含用户输入。 */
internal fun requireWebDavBaseUrl(serverUrl: String): HttpUrl {
    val base = requireNotNull(serverUrl.toHttpUrlOrNull()) { "WebDAV 地址无效" }
    require(
        base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null,
    ) { "WebDAV 地址须使用独立的凭据配置" }
    return base
}

/** 区分显式协议与兼容的裸主机端口，避免给非 HTTP(S) 地址再套一层 HTTPS。 */
private val webDavSchemePrefix = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

private fun normalizeWebDavServerUrl(raw: String): String {
    val input = raw.trim()
    val port = input.substringAfter(':', "").takeWhile { it !in "/\\?#" }
    val hostWithPort = port.isNotEmpty() && port.all { it in '0'..'9' }
    val address = if (webDavSchemePrefix.containsMatchIn(input) && !hostWithPort) input else "https://$input"
    require(address.startsWith("http://", ignoreCase = true) || address.startsWith("https://", ignoreCase = true)) {
        "WebDAV 地址无效"
    }
    // HttpUrl 会容忍缺失的 authority 分隔或空 userinfo，新配置写入前拒绝这两种输入。
    val authority = address.substringAfter("://").takeWhile { it !in "/\\?#" }
    require(authority.isNotBlank() && '@' !in authority) { "WebDAV 地址无效" }
    requireWebDavBaseUrl(address)
    return address.trimEnd('/') + "/"
}
