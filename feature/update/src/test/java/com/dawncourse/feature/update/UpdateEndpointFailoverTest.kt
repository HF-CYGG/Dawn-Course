package com.dawncourse.feature.update

import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 镜像切换归签名源；更新仓库直接处理其结果，避免重新访问旧端点。 */
class UpdateEndpointFailoverTest {
    @Test
    fun `签名源失败时保留可恢复错误并仅读取一次`() = runBlocking {
        val cause = IOException("测试镜像离线")
        var reads = 0
        val repository = repository {
            reads += 1
            Result.failure(cause)
        }
        val result = repository.checkUpdate(141, "beta")
        val failure = result.exceptionOrNull() as UpdateRepository.UpdateCheckException
        assertSame(cause, failure.cause)
        assertEquals(1, reads)
        assertTrue(failure.debugDetails.isEmpty())
    }

    @Test
    fun `签名源取消不会转换为更新失败`() = runBlocking {
        val cancelled = CancellationException("用户取消")
        val repository = repository { throw cancelled }
        val failure = runCatching { repository.checkUpdate(141) }.exceptionOrNull()
        assertTrue("检查更新必须直接抛出取消异常", failure is CancellationException)
        assertEquals(cancelled.message, failure?.message)
    }

    private fun repository(read: suspend () -> Result<String?>): UpdateRepository {
        val updates = object : StaticAndroidUpdateSource {
            override suspend fun readUpdate(refresh: Boolean): Result<String?> = read()
        }
        return UpdateRepository(Lazy { updates }, Lazy { error("检查更新不得解析下载器") })
    }
}
