package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.GenerateIcsUseCase
import java.time.ZoneId

/** 设置页导出沿用提醒调度的设备时区，包含普通课次与日期例外。 */
internal fun GenerateIcsUseCase.exportForDeviceCalendar(
    courses: List<Course>,
    semester: Semester,
    sectionTimes: List<SectionTime>,
    policy: CourseCalendarPolicy,
): String = invoke(courses, semester, sectionTimes, policy, zoneId = ZoneId.systemDefault())
