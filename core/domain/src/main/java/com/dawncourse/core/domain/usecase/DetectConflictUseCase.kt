package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import javax.inject.Inject

/**
 * 课程冲突检测用例
 */
class DetectConflictUseCase @Inject constructor() {

    /**
     * 检测目标课程是否与现有课程列表冲突
     *
     * @param targetCourse 待检测的课程
     * @param existingCourses 现有的课程列表
     * @return 冲突的课程列表，无冲突则为空列表
     */
    operator fun invoke(targetCourse: Course, existingCourses: List<Course>): List<Course> {
        return existingCourses.filter { course ->
            if (course.semesterId != targetCourse.semesterId) return@filter false
            // 1. 忽略自身（如果是更新操作，ID 相同则忽略）
            if (course.id != 0L && course.id == targetCourse.id) return@filter false
            
            // 2. 检查星期是否相同
            if (course.dayOfWeek != targetCourse.dayOfWeek) return@filter false
            
            // 3. 检查周次是否有交集
            val weekOverlap = isWeekOverlap(course, targetCourse)
            if (!weekOverlap) return@filter false
            
            // 4. 检查节次是否有重叠
            val sectionOverlap = isSectionOverlap(course, targetCourse)
            sectionOverlap
        }
    }

    /**
     * 判断周次是否有重叠
     *
     * 单双周的模式每两周重复，最多检查交集内的两个候选周。
     */
    private fun isWeekOverlap(c1: Course, c2: Course): Boolean {
        val startMax = maxOf(c1.startWeek, c2.startWeek)
        val endMin = minOf(c1.endWeek, c2.endWeek)
        if (startMax > endMin) return false
        return (c1.occursInWeek(startMax) && c2.occursInWeek(startMax)) ||
            (startMax < endMin && c1.occursInWeek(startMax + 1) && c2.occursInWeek(startMax + 1))
    }

    /**
     * 判断节次是否有重叠
     *
     * 逻辑：
     * 计算两个时间段 [start, end] 是否有交集。
     * 交集条件：max(start1, start2) <= min(end1, end2)
     */
    private fun isSectionOverlap(c1: Course, c2: Course): Boolean {
        val s1Start = c1.startSection
        val s1End = c1.startSection.toLong() + c1.duration - 1
        val s2Start = c2.startSection
        val s2End = c2.startSection.toLong() + c2.duration - 1
        
        return maxOf(s1Start, s2Start) <= minOf(s1End, s2End)
    }

    /** 比较已经解析的实际课次，跨午夜同样按绝对区间检测。 */
    operator fun invoke(target: CourseOccurrence, existing: List<CourseOccurrence>): List<CourseOccurrence> {
        val start = target.startAt ?: return emptyList()
        val end = target.endAt ?: return emptyList()
        return existing.filter { other ->
            val otherStart = other.startAt
            val otherEnd = other.endAt
            target.course.semesterId == other.course.semesterId &&
                target.id != other.id && otherStart != null && otherEnd != null &&
                start < otherEnd && otherStart < end
        }
    }
}
