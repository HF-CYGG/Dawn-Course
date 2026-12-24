package com.dawncourse.core.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 在闭区间内使用指定作息，空作息表示该日期待配置。 */
data class DatedSectionTimes(
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    val sectionTimes: List<SectionTime>,
)

/**
 * 教学日例外。实际日期按闭区间匹配，源日期决定课次和单双周。
 *
 * @property firstDate 生效区间首日。
 * @property lastDate 生效区间末日，套用或移动教学日时与首日相同。
 * @property teachingDate 原教学日期，`null` 表示停课。
 * @property moveOriginal 是否从源日期移走原课次，`false` 表示保留原课次。
 * @property note 用户私有备注，`null` 表示未填写。本地与 WebDAV 备份包含此字段，课表交换协议省略此字段。
 */
data class TeachingDayOverride(
    val firstDate: LocalDate,
    val lastDate: LocalDate = firstDate,
    val teachingDate: LocalDate? = null,
    val moveOriginal: Boolean = false,
    val note: String? = null,
)

/** 对一个课次取消、移动或覆盖地点与起止时间，保留原课次身份。 */
data class CourseOccurrenceOverride(
    val id: String,
    val courseId: Long,
    val originalDate: LocalDate,
    val actualDate: LocalDate = originalDate,
    val cancelled: Boolean = false,
    val additional: Boolean = false,
    val location: String? = null,
    val startTime: LocalTime? = null,
    val endTime: LocalTime? = null,
    /** 整日套用生成的源副本标识；普通课次、整日移动和独立补课使用空值。 */
    val sourceVariant: String? = null,
)

/** 学期独立规则。默认作息为空引用时沿用现有全局设置，空列表表示待配置。 */
data class CourseCalendarPolicy(
    val defaultSectionTimes: List<SectionTime>? = null,
    val datedSectionTimes: List<DatedSectionTimes> = emptyList(),
    val teachingDayOverrides: List<TeachingDayOverride> = emptyList(),
    val occurrenceOverrides: List<CourseOccurrenceOverride> = emptyList(),
    /** IANA 时区 ID。旧规则与未指定的学期继承调用者的设备时区。 */
    val timeZoneId: String? = null,
) {
    /** 教学日期和开课时间使用同一时区解释。 */
    fun resolveZone(deviceZoneId: ZoneId): ZoneId = timeZoneId?.let { id ->
        require(id in ZoneId.getAvailableZoneIds()) { "学期时区必须为有效的 IANA 时区" }
        ZoneId.of(id)
    } ?: deviceZoneId
}

/** 日期规则在备份里的目标学期。 */
data class SemesterCalendarPolicy(val semesterId: Long, val policy: CourseCalendarPolicy)

/** 编辑入口从同一快照读取学期、规则和作用域世代。 */
data class ScopedCourseCalendarPolicy(
    val semester: Semester,
    val policy: CourseCalendarPolicy,
    /** 删除并重建学期会更换世代，普通规则编辑沿用当前世代。 */
    val generation: String,
)

/** 课次身份证明。移动和取消不改变原日期，补课与复制教学日具有独立身份。 */
data class CourseOccurrenceId(
    val courseId: Long,
    val originalDate: LocalDate,
    val variant: String? = null,
) {
    val stableKey: String get() = "$courseId/$originalDate/${variant.orEmpty()}"
}

/** UI 可以显示待配置课次，调度与导出只消费已确定的起止时间。 */
enum class CourseOccurrenceTimeStatus { CONFIGURED, NEEDS_CONFIGURATION }

/** 给课表、提醒、静音、冲突检测和导出的统一课次。 */
data class CourseOccurrence(
    val id: CourseOccurrenceId,
    val course: Course,
    val actualDate: LocalDate,
    val teachingDate: LocalDate,
    val teachingWeek: Int,
    val location: String,
    val startAt: Instant?,
    val endAt: Instant?,
) {
    val timeStatus: CourseOccurrenceTimeStatus
        get() = if (startAt != null && endAt != null) {
            CourseOccurrenceTimeStatus.CONFIGURED
        } else {
            CourseOccurrenceTimeStatus.NEEDS_CONFIGURATION
        }
}
