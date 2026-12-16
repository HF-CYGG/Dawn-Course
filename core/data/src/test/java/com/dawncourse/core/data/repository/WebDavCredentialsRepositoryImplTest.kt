package com.dawncourse.core.data.repository

import android.content.SharedPreferences
import com.dawncourse.core.domain.model.WebDavCredentials
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WebDAV 凭据拒绝非法地址，并在提交失败后保护已确认的读取状态。 */
class WebDavCredentialsRepositoryImplTest {
    private val original = WebDavCredentials("https://old.example.invalid/dav/", "test-user", "test-password")

    @Test
    fun failedSaveNeverExposesDirtyPreferencesEvenWhenRollbackThrows() = runBlocking {
        val store = CommitControlledPreferences()
        val next = original.copy(serverUrl = "https://new.example.invalid/dav/", password = "new-test-password")
        WebDavCredentialsRepositoryImpl { store.prefs }.saveCredentials(original)
        val repository = WebDavCredentialsRepositoryImpl { store.prefs }
        store.failNextCommit = true
        store.failRollback = true

        assertTrue(runCatching { repository.saveCredentials(next) }.exceptionOrNull() is IOException)
        assertEquals(next.serverUrl, store.prefs.getString("dc_webdav.server_url", null))
        assertEquals(original, repository.getCredentials())
        assertEquals(original, repository.credentials.first())

        repository.saveCredentials(next)
        assertEquals(next, repository.credentials.first())
    }

    @Test
    fun failedClearRestoresConfirmedAccountAndAllowsRetry() = runBlocking {
        val store = CommitControlledPreferences()
        val repository = WebDavCredentialsRepositoryImpl { store.prefs }
        repository.saveCredentials(original)
        store.failNextCommit = true

        assertTrue(runCatching { repository.clearCredentials() }.exceptionOrNull() is IOException)
        assertEquals(original.serverUrl, store.prefs.getString("dc_webdav.server_url", null))
        assertEquals(original, repository.getCredentials())
        assertEquals(original, repository.credentials.first())

        repository.clearCredentials()
        assertNull(repository.getCredentials())
        assertNull(repository.credentials.first())
    }

    @Test
    fun saveRejectsInvalidAddressesBeforeOpeningStorageAndKeepsBareHostSupport() = runBlocking {
        val beforeOpen = WebDavCredentialsRepositoryImpl { error("非法地址不能打开凭据文件") }
        listOf(
            "ftp://dav.example.invalid/path",
            "https://",
            "https:///path",
            "https://:443/path",
            "https://user:password@dav.example.invalid/path",
            "https://@dav.example.invalid/path",
            "https://dav.example.invalid/path?",
            "https://dav.example.invalid/path#",
            "https://dav.example.invalid:99999/path",
        ).forEach { address ->
            assertTrue(address, runCatching {
                beforeOpen.saveCredentials(original.copy(serverUrl = address))
            }.exceptionOrNull() is IllegalArgumentException)
        }

        val store = CommitControlledPreferences()
        val repository = WebDavCredentialsRepositoryImpl { store.prefs }
        repository.saveCredentials(original.copy(serverUrl = "  dav.local:8443/路径///  "))
        assertEquals("https://dav.local:8443/路径/", repository.getCredentials()?.serverUrl)
        repository.saveCredentials(original.copy(serverUrl = "http://[::1]:8080/dav"))
        assertEquals("http://[::1]:8080/dav/", repository.getCredentials()?.serverUrl)
    }

    /** 模拟 SharedPreferences 可能先改内存再报告失败的提交边界。 */
    private class CommitControlledPreferences {
        private val memory = mutableMapOf<String, String?>()
        var failNextCommit = false
        var failRollback = false
        val prefs = testProxy<SharedPreferences> { _, method, args ->
            when (method) {
                "getString" -> memory[args[0] as String] ?: args[1]
                "edit" -> editor()
                else -> error("未预期的 SharedPreferences 调用：$method")
            }
        }

        private fun editor(): SharedPreferences.Editor {
            val changes = mutableMapOf<String, String?>()
            var clear = false
            return testProxy<SharedPreferences.Editor> { editor, method, args ->
                when (method) {
                    "putString" -> editor.also { changes[args[0] as String] = args[1] as String? }
                    "clear" -> editor.also { clear = true }
                    "commit" -> {
                        if (!failNextCommit && failRollback) {
                            failRollback = false
                            throw SecurityException("模拟回滚失败")
                        }
                        if (clear) memory.clear()
                        memory.putAll(changes)
                        (!failNextCommit).also { failNextCommit = false }
                    }
                    else -> error("未预期的 Editor 调用：$method")
                }
            }
        }
    }

    companion object {
        /** 仅提供仓库实际使用的 Android 接口方法，无需 Android 运行时。 */
        private inline fun <reified T> testProxy(
            crossinline invoke: (Any, String, Array<out Any?>) -> Any?,
        ): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            invoke(proxy, method.name, args.orEmpty())
        } as T
    }
}
