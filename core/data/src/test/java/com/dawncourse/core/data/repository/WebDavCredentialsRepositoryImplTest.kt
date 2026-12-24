package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.WebDavCredentials
import java.io.IOException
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
        val store = CommitControlledStore()
        val next = original.copy(serverUrl = "https://new.example.invalid/dav/", password = "new-test-password")
        WebDavCredentialsRepositoryImpl { store }.saveCredentials(original)
        val repository = WebDavCredentialsRepositoryImpl { store }
        store.failNextCommit = true
        store.failRollback = true

        assertTrue(runCatching { repository.saveCredentials(next) }.exceptionOrNull() is IOException)
        assertEquals(next, store.read())
        assertEquals(original, repository.getCredentials())
        assertEquals(original, repository.credentials.first())

        repository.saveCredentials(next)
        assertEquals(next, repository.credentials.first())
    }

    @Test
    fun failedClearRestoresConfirmedAccountAndAllowsRetry() = runBlocking {
        val store = CommitControlledStore()
        val repository = WebDavCredentialsRepositoryImpl { store }
        repository.saveCredentials(original)
        store.failNextCommit = true

        assertTrue(runCatching { repository.clearCredentials() }.exceptionOrNull() is IOException)
        assertEquals(original, store.read())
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

        val store = CommitControlledStore()
        val repository = WebDavCredentialsRepositoryImpl { store }
        repository.saveCredentials(original.copy(serverUrl = "  dav.local:8443/路径///  "))
        assertEquals("https://dav.local:8443/路径/", repository.getCredentials()?.serverUrl)
        repository.saveCredentials(original.copy(serverUrl = "http://[::1]:8080/dav"))
        assertEquals("http://[::1]:8080/dav/", repository.getCredentials()?.serverUrl)
    }

    /** 模拟加密存储可能先改内存再报告失败的提交边界。 */
    private class CommitControlledStore : WebDavCredentialsStore {
        private var current: WebDavCredentials? = null
        var failNextCommit = false
        var failRollback = false

        override fun read(): WebDavCredentials? = current

        override fun write(value: WebDavCredentials?): Boolean {
            if (!failNextCommit && failRollback) {
                failRollback = false
                throw SecurityException("模拟回滚失败")
            }
            current = value
            return (!failNextCommit).also { failNextCommit = false }
        }
    }
}
