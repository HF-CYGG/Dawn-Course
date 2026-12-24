package com.dawncourse.core.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Upsert
import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import com.dawncourse.core.data.local.entity.SemesterEntity
import kotlinx.coroutines.flow.Flow

/** 一次查询得到的学期元数据、世代和可缺省的日期规则。 */
data class ScopedCourseCalendarRow(
    @Embedded val semester: SemesterEntity,
    val generation: String,
    val payload: String?,
)

/** 日期规则按学期读取、观察及覆盖。 */
@Dao
interface CourseCalendarDao {
    @Query("SELECT * FROM course_calendar_policies WHERE semesterId = :semesterId")
    fun observe(semesterId: Long): Flow<CourseCalendarEntity?>

    /** 用一次读取绑定世代与规则，避免补偿还原时混用前后两份快照。 */
    @Query("""
        SELECT semester.*, tracked.generation, calendar.payload
        FROM semesters AS semester
        JOIN timetable_profiles AS profile ON profile.id = semester.profileId
        JOIN schedule_changes AS tracked ON tracked.profileUuid = profile.uuid AND tracked.semesterId = semester.id
        LEFT JOIN course_calendar_policies AS calendar ON calendar.semesterId = semester.id
        WHERE semester.id = :semesterId AND profile.uuid = :profileUuid AND tracked.deleted = 0
    """)
    fun observeScoped(profileUuid: String, semesterId: Long): Flow<ScopedCourseCalendarRow?>

    @Query("SELECT * FROM course_calendar_policies WHERE semesterId = :semesterId")
    suspend fun get(semesterId: Long): CourseCalendarEntity?

    @Query("SELECT * FROM course_calendar_policies ORDER BY semesterId")
    suspend fun getAll(): List<CourseCalendarEntity>

    @Upsert
    suspend fun save(policy: CourseCalendarEntity)

    @Query("DELETE FROM course_calendar_policies WHERE semesterId = :semesterId")
    suspend fun delete(semesterId: Long)
}
