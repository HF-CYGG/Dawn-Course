package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopedCourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/** 学期日期规则的持久化与观察入口。 */
interface CourseCalendarRepository {
    /** 课表选择、学期或课程已变化，消息可直接提示用户重新打开操作。 */
    class UpdateRejected(message: String) : IllegalStateException(message)

    /** 读取指定学期的规则，旧学期使用空规则及现有全局作息。 */
    fun observePolicy(semesterId: Long): Flow<CourseCalendarPolicy>

    /** 观察指定作用域的规则、学期和世代。作用域不存在或已失效时发射 `null`。 */
    fun observeScopedPolicy(scope: ScheduleScope): Flow<ScopedCourseCalendarPolicy?>

    /** 保存指定学期的规则，拒绝不存在的学期与跨学期课次。 */
    suspend fun savePolicy(semesterId: Long, policy: CourseCalendarPolicy): Result<Unit>

    /**
     * 原子地读取最新规则并保存变更。目标学期存在且成功读取规则后，同步调用 [transform] 一次。
     * 转换须为纯函数，并保留本次操作之外的规则。读写或验证异常以失败返回，协程取消继续传播。
     */
    suspend fun updatePolicy(semesterId: Long, transform: (CourseCalendarPolicy) -> CourseCalendarPolicy): Result<Unit>

    /**
     * 在同一写入事务内复核活动课表和可选快照，再用最新规则执行 [transform]。
     * 复核失败时返回 [UpdateRejected]，规则保持原值。[transform] 须为纯函数，
     * 可复核计算源日期时使用的时区。转换抛错时规则不落盘，协程取消继续传播。
     *
     * @param expectedSemester 发起操作时读取的持久学期元数据快照，`null` 表示跳过此项复核。
     * @param expectedGeneration 原学期世代，`null` 表示跳过此项复核。同世代的其他规则可并行更新。
     */
    suspend fun updatePolicyIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        expectedCourse: Course? = null,
        expectedSemester: Semester? = null,
        expectedGeneration: String? = null,
        transform: (CourseCalendarPolicy) -> CourseCalendarPolicy,
    ): Result<Unit>

    /**
     * 核对原课程快照后，使用同次提交中的学期、规则和已提交的全局作息计算课次变更。
     * [transform] 在 Room 事务内同步执行一次。复核失败或转换抛错时不提交日期规则。
     */
    suspend fun updateCoursePolicyIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        expectedCourse: Course,
        transform: (Semester, CourseCalendarPolicy, List<SectionTime>) -> CourseCalendarPolicy,
    ): Result<Unit>

    /** 一次读取学期、课程及规则的同一 Room 快照。额外保护 ID 由已有设置的调用方提供。 */
    suspend fun readOccurrences(
        semesterId: Long,
        firstDate: LocalDate,
        lastDate: LocalDate,
        zoneId: ZoneId,
        sectionTimes: List<SectionTime>,
        protectedCourseIds: Set<Long> = emptySet(),
    ): Result<List<CourseOccurrence>>
}
