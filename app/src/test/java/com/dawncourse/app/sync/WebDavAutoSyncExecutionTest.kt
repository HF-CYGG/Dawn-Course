package com.dawncourse.app.sync

import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** WebDAV Worker 最外层策略的纯 JVM 行为测试。 */
class WebDavAutoSyncExecutionTest {

    @Test
    fun `准备态异常被转换为 retry`() = runBlocking {
        val outcome = WebDavAutoSyncExecution.execute(
            readiness = { error("database unavailable") },
            availability = { error("settings must not run") },
        )

        assertEquals(WebDavAutoSyncOutcome.RETRY, outcome)
    }

    @Test
    fun `设置读取异常被转换为 retry`() = runBlocking {
        val outcome = WebDavAutoSyncExecution.execute(
            readiness = { OperationalDataReadiness.READY },
            availability = { error("settings unavailable") },
        )

        assertEquals(WebDavAutoSyncOutcome.RETRY, outcome)
    }

    @Test
    fun `上传临时异常被转换为 retry`() = runBlocking {
        val outcome = WebDavAutoSyncExecution.execute(
            readiness = { OperationalDataReadiness.READY },
            availability = { WebDavAutoSyncAvailability.Ready { error("temporary network failure") } },
        )

        assertEquals(WebDavAutoSyncOutcome.RETRY, outcome)
    }

    @Test
    fun `任一外层阶段取消时继续传播取消`() {
        listOf<suspend () -> WebDavAutoSyncOutcome>(
            {
                WebDavAutoSyncExecution.execute(
                    readiness = { throw CancellationException("readiness cancelled") },
                    availability = { WebDavAutoSyncAvailability.Ready { successfulUpload() } },
                )
            },
            {
                WebDavAutoSyncExecution.execute(
                    readiness = { OperationalDataReadiness.READY },
                    availability = { throw CancellationException("settings cancelled") },
                )
            },
            {
                WebDavAutoSyncExecution.execute(
                    readiness = { OperationalDataReadiness.READY },
                    availability = {
                        WebDavAutoSyncAvailability.Ready { throw CancellationException("upload cancelled") }
                    },
                )
            },
        ).forEach { execution ->
            assertThrows(CancellationException::class.java) {
                runBlocking { execution() }
            }
        }
    }

    @Test
    fun `缺少凭据与认证失败均不重试`() = runBlocking {
        listOf(SyncErrorCode.NO_CREDENTIALS, SyncErrorCode.AUTH_FAILED).forEach { code ->
            val outcome = WebDavAutoSyncExecution.execute(
                readiness = { OperationalDataReadiness.READY },
                availability = { WebDavAutoSyncAvailability.Ready { failedUpload(code) } },
            )

            assertEquals(WebDavAutoSyncOutcome.FAILURE, outcome)
        }
    }

    @Test
    fun `恢复态终止未执行的上传而关闭开关主动跳过`() = runBlocking {
        assertEquals(
            WebDavAutoSyncOutcome.FAILURE,
            WebDavAutoSyncExecution.execute(
                readiness = { OperationalDataReadiness.RECOVERY_REQUIRED },
                availability = { error("settings must not be read") },
            ),
        )
        assertEquals(
            WebDavAutoSyncOutcome.SUCCESS,
            WebDavAutoSyncExecution.execute(
                readiness = { OperationalDataReadiness.READY },
                availability = { WebDavAutoSyncAvailability.Disabled },
            ),
        )
    }

    @Test
    fun `固定日期工作经过多次启动超时仍能在就绪后完成一次上传`() = runBlocking {
        var readiness = OperationalDataReadiness.STARTING
        var settingsReads = 0
        var uploads = 0
        suspend fun executeAttempt() = WebDavAutoSyncExecution.execute(
            readiness = { readiness },
            availability = {
                settingsReads++
                WebDavAutoSyncAvailability.Ready {
                    uploads++
                    successfulUpload()
                }
            },
        )

        repeat(5) { assertEquals(WebDavAutoSyncOutcome.RETRY, executeAttempt()) }
        assertEquals(0, settingsReads)
        assertEquals(0, uploads)

        readiness = OperationalDataReadiness.READY
        assertEquals(WebDavAutoSyncOutcome.SUCCESS, executeAttempt())
        assertEquals(1, settingsReads)
        assertEquals(1, uploads)
    }

    @Test
    fun `未处于 Wi-Fi 时重试且不上传，网络恢复后上传一次`() = runBlocking {
        var availability: WebDavAutoSyncAvailability = WebDavAutoSyncAvailability.AwaitingWifi
        var uploads = 0
        suspend fun attempt() = WebDavAutoSyncExecution.execute(
            readiness = { OperationalDataReadiness.READY },
            availability = { availability },
        )

        assertEquals(WebDavAutoSyncOutcome.RETRY, attempt())
        assertEquals(0, uploads)
        availability = WebDavAutoSyncAvailability.Ready {
            uploads++
            successfulUpload()
        }
        assertEquals(WebDavAutoSyncOutcome.SUCCESS, attempt())
        assertEquals(1, uploads)
    }

    @Test
    fun `成功上传为 success 而非认证失败结果为 retry`() = runBlocking {
        assertEquals(
            WebDavAutoSyncOutcome.SUCCESS,
            WebDavAutoSyncExecution.execute(
                readiness = { OperationalDataReadiness.READY },
                availability = { WebDavAutoSyncAvailability.Ready { successfulUpload() } },
            ),
        )
        assertEquals(
            WebDavAutoSyncOutcome.RETRY,
            WebDavAutoSyncExecution.execute(
                readiness = { OperationalDataReadiness.READY },
                availability = { WebDavAutoSyncAvailability.Ready { failedUpload(SyncErrorCode.NETWORK_ERROR) } },
            ),
        )
    }

    /** 构造成功上传结果。 */
    private fun successfulUpload(): WebDavSyncResult = WebDavSyncResult(
        success = true,
        message = "ok",
    )

    /** 构造失败上传结果。 */
    private fun failedUpload(code: SyncErrorCode): WebDavSyncResult = WebDavSyncResult(
        success = false,
        message = "failed",
        code = code,
    )
}
