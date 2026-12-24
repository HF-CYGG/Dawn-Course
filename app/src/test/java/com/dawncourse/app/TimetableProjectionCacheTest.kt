package com.dawncourse.app

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.feature.timetable.TimetableUiState
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertSame
import org.junit.Test

class TimetableProjectionCacheTest {
    private val input = TimetableProjectionInput(
        semester = null,
        profileId = 1,
        profileUuid = "profile-one",
        courses = emptyList(),
        calendar = CourseCalendarPolicy(),
        sectionTimes = emptyList(),
        zone = ZoneId.of("UTC"),
        mutationRevision = 0,
    )
    private val projection = TimetableUiState.Success(emptyList(), currentWeek = 1)

    @Test
    fun `同一完整输入可复用而恢复时区作息和空课表身份变化必须重算`() = runBlocking {
        val cache = TimetableProjectionCache()
        val variants = listOf(
            input.copy(profileId = 2, profileUuid = "profile-two"),
            input.copy(zone = ZoneId.of("Asia/Shanghai")),
            input.copy(sectionTimes = listOf(SectionTime("08:00", "09:00"))),
            input.copy(calendar = CourseCalendarPolicy(defaultSectionTimes = emptyList())),
            input.copy(mutationRevision = 1),
            input.copy(protectedCourseIds = setOf(42L)),
        )

        for (changed in variants) {
            assertSame(projection, cache.project(input) { projection })
            assertSame(projection, cache.project(input.copy()) { error("完整相同输入应复用") })
            val replacement = projection.copy()
            assertSame(replacement, cache.project(changed) { replacement })
        }
    }

    @Test
    fun `计算取消后的晚到结果和错误态不进入缓存`() = runBlocking {
        val cache = TimetableProjectionCache()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.project(input) {
                withContext(NonCancellable) {
                    started.complete(Unit)
                    finish.await()
                    projection
                }
            }
        }
        started.await()
        job.cancel()
        finish.complete(Unit)
        job.cancelAndJoin()

        assertSame(TimetableUiState.Error, cache.project(input) { TimetableUiState.Error })
        assertSame(projection, cache.project(input) { projection })
    }
}
