package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/** 学期日期规则的持久化与观察入口。 */
interface CourseCalendarRepository {
    /** 读取指定学期的规则，旧学期使用空规则及现有全局作息。 */
    fun observePolicy(semesterId: Long): Flow<CourseCalendarPolicy>

    /** 保存指定学期的规则，拒绝不存在的学期与跨学期课次。 */
    suspend fun savePolicy(semesterId: Long, policy: CourseCalendarPolicy): Result<Unit>

    /**
     * 原子地读取最新规则并保存变更。目标学期存在且成功读取规则后，同步调用 [transform] 一次。
     * 转换须为纯函数，并保留本次操作之外的规则。读写或验证异常以失败返回，协程取消继续传播。
     */
    suspend fun updatePolicy(semesterId: Long, transform: (CourseCalendarPolicy) -> CourseCalendarPolicy): Result<Unit>

    /** 在活动课表选择和 Room 写入的同一门禁内复核课表 UUID、学期和规则。 */
    suspend fun updatePolicyIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        transform: (CourseCalendarPolicy) -> CourseCalendarPolicy,
    ): Result<Unit>

    /** 一次读取学期、课程及规则的同一 Room 快照。 */
    suspend fun readOccurrences(
        semesterId: Long,
        firstDate: LocalDate,
        lastDate: LocalDate,
        zoneId: ZoneId,
        sectionTimes: List<SectionTime>,
        protectedCourseIds: Set<Long> = emptySet(),
    ): Result<List<CourseOccurrence>>
}
