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
     * 同步保存账号，成功才更新 Flow。
     */
    override suspend fun saveCredentials(credentials: WebDavCredentials) {
        replaceCredentials(credentials)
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
