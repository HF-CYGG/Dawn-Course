package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import kotlinx.coroutines.flow.Flow

/** 日期规则按学期读取、观察及覆盖。 */
@Dao
interface CourseCalendarDao {
    @Query("SELECT * FROM course_calendar_policies WHERE semesterId = :semesterId")
    fun observe(semesterId: Long): Flow<CourseCalendarEntity?>

    @Query("SELECT * FROM course_calendar_policies WHERE semesterId = :semesterId")
    suspend fun get(semesterId: Long): CourseCalendarEntity?

    @Query("SELECT * FROM course_calendar_policies ORDER BY semesterId")
    suspend fun getAll(): List<CourseCalendarEntity>

    @Upsert
    suspend fun save(policy: CourseCalendarEntity)
}
