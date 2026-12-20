package com.dawncourse.feature.timetable.notification

import androidx.annotation.StringRes
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.feature.timetable.R
import java.time.Instant
import java.time.LocalDate

/** 调整保留原课次标识，实际日期或起止时间变化时结束原关注。 */
internal data class FollowedOccurrence(
    val profileUuid: String,
    val semesterId: Long,
    val date: LocalDate,
    val key: String,
    val start: Instant,
) {
    fun matches(activeUuid: String?, occurrence: CourseOccurrence, end: Instant): Boolean =
        profileUuid == activeUuid && semesterId == occurrence.course.semesterId && date == occurrence.actualDate &&
            key == occurrence.id.stableKey && start == occurrence.startAt && end == occurrence.endAt
}

internal enum class FollowedCourseStage(@StringRes val label: Int) {
    /** 课次仍在进行，未到结束提醒窗口。 */
    RUNNING(R.string.followed_course_running),
    /** 课次已进入结束提醒窗口，仍允许刷新。 */
    ENDING(R.string.followed_course_ending),
}

/** 单槽跟踪的状态。合成测试不存任何课表身份，长短会话共享发布及停止流程。 */
internal data class FollowedCourseSession(
    val token: String,
    val posted: Instant,
    val end: Instant,
    val target: FollowedOccurrence?,
    val testMode: FollowedTestMode = FollowedTestMode.AUTOMATIC,
) {
    val isTest: Boolean get() = target == null
    val ending: Instant get() = end.minusSeconds(if (isTest) 60L else 300L)

    fun stage(now: Instant): FollowedCourseStage? = when {
        now < posted || now >= end -> null
        now >= ending -> FollowedCourseStage.ENDING
        else -> FollowedCourseStage.RUNNING
    }

    fun allowsTest(now: Instant): Boolean = isTest || now >= end

    fun belongsTo(expectedToken: String, testOnly: Boolean = false): Boolean =
        token == expectedToken && (!testOnly || isTest)

    fun match(activeUuid: String?, occurrences: List<CourseOccurrence>): CourseOccurrence? =
        target?.let { scope -> occurrences.firstOrNull { scope.matches(activeUuid, it, end) } }
}

/** 撤下旧卡片后才交接持久令牌。新会话写入或发布失败时清理新会话。 */
internal inline fun replaceFollowedCourseNotification(
    withdrawCurrent: () -> Unit,
    persistReplacement: () -> Boolean,
    publishReplacement: () -> Boolean,
    discardReplacement: () -> Unit,
): Boolean {
    withdrawCurrent()
    val published = try {
        persistReplacement() && publishReplacement()
    } catch (failure: Exception) {
        discardReplacement()
        throw failure
    }
    if (!published) discardReplacement()
    return published
}
