package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.util.Log
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.CourseSurface
import com.dawncourse.core.domain.repository.CourseSurfaceBoundaryScheduler
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.CalculateWeekUseCase
import com.dawncourse.feature.timetable.R
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 课程状态通知独立于七天提醒/DND 对账，只读取展示需要的实际课次。 */
@Singleton
class CourseStatusSurface @Inject constructor(
    @ApplicationContext private val context: Context,
    private val operationalDataGate: OperationalDataGate,
    private val settingsRepository: Lazy<SettingsRepository>,
    private val profiles: Lazy<TimetableProfileRepository>,
    private val activeGate: Lazy<ActiveTimetableActionGate>,
    private val calendar: Lazy<CourseCalendarRepository>,
    private val calculateWeek: CalculateWeekUseCase,
    private val boundaries: CourseSurfaceBoundaryScheduler,
) {
    private val mutex = Mutex()
    private var published: Publication? = null
    private var cancellationRetryAtMillis: Long? = null

    /** 提交内容和下一边界后才确认完成，过时的选择或短暂故障由调用方重试。 */
    suspend fun refresh(): Boolean = mutex.withLock {
        val result = when (operationalDataGate.awaitReadiness(READINESS_WAIT_MILLIS)) {
            OperationalDataReadiness.STARTING -> return@withLock false
            OperationalDataReadiness.RECOVERY_REQUIRED -> clearLocked()
            OperationalDataReadiness.READY -> publishSelectedLocked() ?: return@withLock false
        }
        // 活动课表锁已释放。取消失败时也在此提交补偿期限，供共享 Alarm/Work 接手。
        boundaries.setBoundary(CourseSurface.STATUS_NOTIFICATION, result.nextAtMillis)
        if (result.completed) {
            cancellationRetryAtMillis = null
            PersistentNotificationRefreshScheduler.cancel(context)
        }
        result.completed
    }

    private suspend fun publishSelectedLocked(): NextBoundary? {
        val selected = profiles.get().getActiveContext()
        val semester = selected?.semester
        return if (selected != null && semester != null) {
            activeGate.get().executeIfActive(selected.profile.id, semester.id) { active -> publish(active, false) }
        } else {
            publish(selected, true)
        }
    }

    private fun clearLocked(): NextBoundary {
        if (!NotificationHelper.cancelCourseStatus(context)) {
            // 设置一个近期唤醒；重复失败保留同一期限，由已接手的 Worker 执行退避。
            val retryAt = cancellationRetryAtMillis ?: (System.currentTimeMillis() + CANCELLATION_RETRY_DELAY_MILLIS)
            cancellationRetryAtMillis = retryAt
            return NextBoundary(retryAt, completed = false)
        }
        published = null
        return NextBoundary(null)
    }

    private suspend fun publish(active: ActiveTimetableContext?, confirmSelection: Boolean): NextBoundary? {
        val settings = settingsRepository.get().settings.first()
        if (!settings.enablePersistentNotification || !NotificationHelper.canPostNotifications(context)) {
            return clearLocked()
        }
        val deviceZone = ZoneId.systemDefault()
        val semester = active?.semester
        val policy = semester?.let { calendar.get().observePolicy(it.id).first() }
        val zone = policy?.resolveZone(deviceZone) ?: deviceZone
        val today = Instant.now().atZone(zone).toLocalDate()
        val occurrences = semester?.let {
            calendar.get().readOccurrences(it.id, today.minusDays(1), today, deviceZone, settings.sectionTimes)
                .getOrThrow()
        }.orEmpty()
        if (confirmSelection && profiles.get().getActiveContext() != active) return null
        val now = Instant.now()
        // 查询跨过午夜或时区切换时，交给新一轮真实课次读取。
        if (now.atZone(zone).toLocalDate() != today || ZoneId.systemDefault() != deviceZone) return null
        // Recovery 可能在活跃课表事务期间关闭数据门。
        if (operationalDataGate.readiness() != OperationalDataReadiness.READY) return null
        val week = semester?.let {
            if (policy?.timeZoneId == null) calculateWeek(it.startDate, now.toEpochMilli())
            else {
                val start = Instant.ofEpochMilli(it.startDate).atZone(zone).toLocalDate()
                Math.floorDiv(ChronoUnit.DAYS.between(start, today), 7).toInt() + 1
            }
        } ?: 0
        val plan = PersistentNotificationPlanResolver.resolveActual(now, zone, occurrences)
        val (title, content) = text(semester, week, plan, zone)
        val version = Publication(active?.profile?.id, semester?.id, title, content)
        if (version != published || cancellationRetryAtMillis != null) {
            if (Instant.now() >= plan.nextRefreshAt) return null
            if (!NotificationHelper.showCourseStatus(context, title, content)) {
                // 系统开关可能在检查与提交之间关闭，沿用同一条可重试取消路径。
                return if (NotificationHelper.canPostNotifications(context)) null else clearLocked()
            }
            Log.d(TAG, "课程状态通知已提交给系统")
            published = version
        }
        return NextBoundary(plan.nextRefreshAt.toEpochMilli())
    }

    private fun text(
        semester: Semester?,
        currentWeek: Int,
        plan: PersistentNotificationPlan,
        zoneId: ZoneId,
    ): Pair<String, String> {
        return when {
            semester == null -> {
                context.getString(R.string.course_status_no_semester_title) to
                    context.getString(R.string.course_status_no_semester_content)
            }
            currentWeek !in 1..semester.weekCount && plan.status == PersistentCourseStatus.NO_COURSES -> {
                context.getString(R.string.course_status_out_of_semester_title) to
                    context.getString(R.string.course_status_out_of_semester_content)
            }
            plan.status == PersistentCourseStatus.IN_CLASS -> {
                val current = plan.currentCourses.firstOrNull()
                if (current == null) {
                    noCoursesText()
                } else {
                    val label = formatCourseLabel(plan.currentCourses)
                    val location = current.course.location.ifBlank {
                        context.getString(R.string.course_status_location_unknown)
                    }
                    context.getString(R.string.course_status_in_class_title, label) to
                        context.getString(
                            R.string.course_status_in_class_content,
                            formatTime(current.endAt, zoneId),
                            location
                        )
                }
            }
            plan.status == PersistentCourseStatus.UPCOMING -> {
                val next = plan.nextCourses.firstOrNull()
                if (next == null) {
                    noCoursesText()
                } else {
                    val label = formatCourseLabel(plan.nextCourses)
                    val location = next.course.location.ifBlank {
                        context.getString(R.string.course_status_location_unknown)
                    }
                    context.getString(R.string.course_status_upcoming_title, label) to
                        context.getString(
                            R.string.course_status_upcoming_content,
                            formatTime(next.startAt, zoneId),
                            location
                        )
                }
            }
            plan.status == PersistentCourseStatus.FINISHED -> {
                context.getString(R.string.course_status_finished_title) to
                    context.getString(R.string.course_status_finished_content)
            }
            else -> noCoursesText()
        }
    }

    /**
     * 返回“今天无课”的资源化展示文案。
     */
    private fun noCoursesText(): Pair<String, String> =
        context.getString(R.string.course_status_no_courses_title) to
            context.getString(R.string.course_status_no_courses_content)

    /**
     * 使用领域层稳定顺序选择主课程，并显式展示被折叠的课程数量。
     */
    private fun formatCourseLabel(courses: List<PersistentCourseOccurrence>): String {
        val primaryName = courses.firstOrNull()?.course?.name.orEmpty()
        val hiddenCount = (courses.size - 1).coerceAtLeast(0)
        return if (hiddenCount == 0) {
            primaryName
        } else {
            context.getString(
                R.string.course_status_course_with_more,
                primaryName,
                hiddenCount
            )
        }
    }

    /**
     * 以当前系统时区格式化课程边界。
     */
    private fun formatTime(value: Instant, zoneId: ZoneId): String =
        value.atZone(zoneId).toLocalTime().format(STATUS_TIME_FORMATTER)

    private data class Publication(val profileId: Long?, val semesterId: Long?, val title: String, val content: String)
    private data class NextBoundary(val nextAtMillis: Long?, val completed: Boolean = true)

    private companion object {
        const val TAG = "CourseStatusSurface"
        val STATUS_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val READINESS_WAIT_MILLIS = 10_000L
        const val CANCELLATION_RETRY_DELAY_MILLIS = 30_000L
    }
}
