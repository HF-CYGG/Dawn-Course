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
 * WebDAV 凭据加密存储抽象，隔离 Android Keystore 加密实现与纯 JVM 单元测试。
 */
internal interface WebDavCredentialsStore {
    fun read(): WebDavCredentials?
    fun write(value: WebDavCredentials?): Boolean
}

/**
 * WebDAV 账号仓库实现
 *
 * 使用 EncryptedSharedPreferences 将 WebDAV 的服务器地址、账号与密码加密存储，
 * 同时通过 Flow 对外暴露当前账号状态。
 */
@Singleton
class WebDavCredentialsRepositoryImpl internal constructor(
    openStore: () -> WebDavCredentialsStore,
) : WebDavCredentialsRepository {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        openStore = { EncryptedWebDavCredentialsStore(context) },
    )

    /** 读取、保存和清除共用一把锁。加密存储只在持锁的 IO 路径打开。 */
    private val mutex = Mutex()
    private val store by lazy(LazyThreadSafetyMode.NONE, openStore)
    private var credentialsLoaded = false

    /** 仅发布从存储首次读到或已同步提交的账号。 */
    private val _credentials = MutableStateFlow<WebDavCredentials?>(null)
    /** 对外只读 Flow，首次订阅先加载旧账号。 */
    override val credentials: Flow<WebDavCredentials?> = _credentials.onStart { getCredentials() }

    /** 只在第一次成功读取后固定进程内基准，初始化失败仍允许后续读取重试。 */
    private fun loadCredentialsLocked() {
        if (!credentialsLoaded) {
            _credentials.value = store.read()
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
            val committed = runSuspendCatching {
                loadCredentialsLocked()
                store.write(value)
            }.getOrElse { throw IOException("WebDAV 凭据存储不可用") }

            if (!committed) {
                // commit 可能已经改变进程内缓存。尽力恢复旧值，硬故障时仍以已确认快照对外提供读取。
                runSuspendCatching { store.write(_credentials.value) }
                throw IOException("WebDAV 凭据写盘未确认")
            }
            _credentials.value = value
        }
    }

    /** 基于 EncryptedSharedPreferences 的生产实现，密钥托管于 Android Keystore。 */
    private class EncryptedWebDavCredentialsStore(
        context: Context,
    ) : WebDavCredentialsStore {
        private val preferences: EncryptedSharedPreferences by lazy(LazyThreadSafetyMode.NONE) {
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            ) as EncryptedSharedPreferences
        }

        override fun read(): WebDavCredentials? {
            val url = preferences.getString(KEY_SERVER_URL, null) ?: return null
            val username = preferences.getString(KEY_USERNAME, null) ?: return null
            val password = preferences.getString(KEY_PASSWORD, null) ?: return null
            return WebDavCredentials(serverUrl = url, username = username, password = password)
        }

        override fun write(value: WebDavCredentials?): Boolean {
            val editor = preferences.edit()
            return if (value == null) {
                editor.clear().commit()
            } else {
                editor.putString(KEY_SERVER_URL, value.serverUrl)
                    .putString(KEY_USERNAME, value.username)
                    .putString(KEY_PASSWORD, value.password)
                    .commit()
            }
        }
    }

    private companion object {
        /** SharedPreferences 文件名 */
        const val PREFS_NAME = "dc_webdav_credentials"
        /** 服务器地址键 */
        const val KEY_SERVER_URL = "dc_webdav.server_url"
        /** 账号键 */
        const val KEY_USERNAME = "dc_webdav.username"
        /** 密码键 */
        const val KEY_PASSWORD = "dc_webdav.password"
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
