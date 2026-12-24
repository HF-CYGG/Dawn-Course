package com.dawncourse.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DatabaseRecoverySurfaceTransitionTest {
    @Test
    fun `快照删除阻塞前已同步发布安全系统表面`() = runBlocking {
        val calls = mutableListOf<String>()
        val invalidationEntered = CompletableDeferred<Unit>()
        val releaseInvalidation = CompletableDeferred<Unit>()

        val transition = launch {
            DatabaseRecoverySurfaceTransition.execute(
                publishSafeSystemSurface = { calls += "Widget" },
                clearCourseStatus = { calls += "课程状态" },
                invalidateSnapshot = {
                    invalidationEntered.complete(Unit)
                    releaseInvalidation.await()
                },
            )
        }

        invalidationEntered.await()
        assertEquals(listOf("Widget", "课程状态"), calls)
        releaseInvalidation.complete(Unit)
        transition.join()
    }

    @Test
    fun `任一系统表面失败后仍会尝试其余步骤`() = runBlocking {
        for (failingSurface in listOf("Widget", "课程状态")) {
            val calls = mutableListOf<String>()
            val failure = IllegalStateException(failingSurface)
            fun publish(surface: String) {
                calls += surface
                if (surface == failingSurface) throw failure
            }

            val result = runCatching {
                DatabaseRecoverySurfaceTransition.execute(
                    publishSafeSystemSurface = { publish("Widget") },
                    clearCourseStatus = { publish("课程状态") },
                    invalidateSnapshot = { calls += "快照" },
                )
            }

            assertSame(failure, result.exceptionOrNull())
            assertEquals(listOf("Widget", "课程状态", "快照"), calls)
        }
    }
}
