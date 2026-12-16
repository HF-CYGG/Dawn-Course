package com.dawncourse.feature.widget

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WidgetLauncherPresenceTest {
    @Test
    fun `只有已确认的平台状态变化才更新设置入口`() = runBlocking {
        var platformPresence: Boolean? = false
        val queries = Channel<Unit>(Channel.UNLIMITED)
        val changes = Channel<Boolean>(Channel.UNLIMITED)
        val collector = launch {
            WidgetLauncher.observePresence {
                queries.trySend(Unit)
                platformPresence
            }.collect { changes.send(it) }
        }
        try {
            withTimeout(5_000) {
                suspend fun expectQuery(result: Boolean?, expectedChange: Boolean?) {
                    platformPresence = result
                    WidgetLauncher.notifyInstancesChanged()
                    queries.receive()
                    if (expectedChange != null) {
                        assertEquals(expectedChange, changes.receive())
                    } else {
                        assertFalse(changes.tryReceive().isSuccess)
                    }
                }

                queries.receive()
                assertEquals(false, changes.receive())
                expectQuery(result = false, expectedChange = null) // 提示后仍无实例，入口可重试。
                expectQuery(result = true, expectedChange = true)
                expectQuery(result = true, expectedChange = null) // 删除其中一个实例，仍然有实例。
                expectQuery(result = null, expectedChange = null) // 查询异常保留已确认状态。
                expectQuery(result = false, expectedChange = false)
            }
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `再次收集时读取最新平台状态 即使离开期间没有接到通知`() = runBlocking {
        withTimeout(5_000) {
            var platformPresence = true
            val presence = WidgetLauncher.observePresence { platformPresence }

            assertEquals(true, presence.first())
            platformPresence = false
            assertEquals(false, presence.first())
        }
    }
}
