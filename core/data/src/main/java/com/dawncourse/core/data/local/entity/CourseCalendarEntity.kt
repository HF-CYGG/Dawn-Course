package com.dawncourse.core.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** 学期专属日期规则与作息，以一个原子文档保存。 */
@Entity(
    tableName = "course_calendar_policies",
    foreignKeys = [ForeignKey(
        entity = SemesterEntity::class,
        parentColumns = ["id"],
        childColumns = ["semesterId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class CourseCalendarEntity(@PrimaryKey val semesterId: Long, val payload: String)
