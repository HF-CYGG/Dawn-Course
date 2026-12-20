package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import kotlinx.coroutines.flow.Flow

/**
 * 课程数据仓库接口 (Repository Interface)
 *
 * 定义了对课程数据的所有操作契约，遵循 Repository 模式。
 * Domain 层只定义接口，具体的实现（如 Room 数据库操作）由 Data 层提供。
 * 这种设计实现了业务逻辑与数据存储的解耦。
 */
interface CourseRepository {
    sealed class AtomicSaveResult {
        data object Success : AtomicSaveResult()
        data class Rejected(val message: String) : AtomicSaveResult()
    }

    /** Room 已提交的编辑回执。简称重试据此核对课表、旧主键和全部实际保存行。 */
    data class SavedCourseEdit(
        val profileId: Long,
        val profileUuid: String,
        val original: Course,
        val persisted: List<Course>,
    )

    sealed interface ScopedEditResult {
        data class Saved(val receipt: SavedCourseEdit) : ScopedEditResult
        data class Rejected(val message: String) : ScopedEditResult

        /** 提交点发现用户尚未确认的重叠，返回当前冲突供重新确认。 */
        data class ConflictsChanged(val conflicts: List<Course>) : ScopedEditResult
    }

    /** 删除事务返回的实际课程与关联课次规则，可用于原子撤销。 */
    data class DeletedCoursesSnapshot(
        val courses: List<Course>,
        val occurrenceOverrides: List<CourseOccurrenceOverride>,
        /** 通过目标课表的稳定身份抵御备份还原后的数值 ID 重用。 */
        val profileUuid: String,
    )
    /**
     * 获取所有课程列表
     *
     * @return 返回一个 [Flow]，当数据库中的课程数据发生变化时，会自动发射最新的列表数据。
     * 使用 Flow 可以实现响应式 UI 更新。
     */
    fun getAllCourses(): Flow<List<Course>>

    fun getCoursesBySemester(semesterId: Long): Flow<List<Course>>

    /**
     * 根据 ID 获取单个课程
     *
     * @param id 课程 ID
     * @return 返回对应的 [Course] 对象，如果未找到则返回 null
     */
    suspend fun getCourseById(id: Long): Course?
    
    /**
     * 插入一门新课程
     *
     * @param course 要插入的课程对象
     * @return 返回新插入课程的 ID
     */
    suspend fun insertCourse(course: Course): Long

    /**
     * 批量插入课程
     *
     * @param courses 课程列表
     * @return 插入的主键列表
     */
    suspend fun insertCourses(courses: List<Course>): List<Long>

    /**
     * 在同一 Room transaction 内复核目标学期并完成更新或拆分替换。
     *
     * 学期不存在或原编辑记录已消失时不写入任何课程。
     */
    suspend fun saveCoursesAtomically(
        courses: List<Course>,
        editingCourseId: Long
    ): AtomicSaveResult

    /**
     * 在活动 Profile 选择锁与同一 Room transaction 中复核目标作用域并保存课程。
     * Profile 或活动学期已变化时不得写入旧课表。
     * [approvedConflicts] 为调用方展示并确认的冲突快照。省略时沿用既有保存语义。
     */
    suspend fun saveCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        courses: List<Course>,
        editingCourseId: Long,
        approvedConflicts: Set<Course>? = null,
    ): AtomicSaveResult

    /**
     * 在 Room 提交点核对原课程与已确认的冲突快照，并返回插入或更新后的真实主键。
     * [approvedConflicts] 为空集合时只接受没有新增冲突的候选课程。
     */
    suspend fun saveCourseEditIfScopeActive(
        profileId: Long,
        profileUuid: String,
        original: Course,
        courses: List<Course>,
        approvedConflicts: Set<Course>,
    ): ScopedEditResult

    /** 在同一业务门禁内验证提交回执并一次性更新简称。写入失败由调用方按回执重试。 */
    suspend fun saveCourseEditShortName(receipt: SavedCourseEdit, shortName: String)

    /** 在活动作用域内核对课表身份后删除课程和所属课次规则，取消继续传播。 */
    suspend fun deleteCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        expectedProfileUuid: String,
        courseIds: Set<Long>,
    ): Result<DeletedCoursesSnapshot>

    /** 在活动作用域内恢复课程并将其课次规则合入当前策略。 */
    suspend fun restoreCoursesIfScopeActive(
        profileId: Long,
        semesterId: Long,
        snapshot: DeletedCoursesSnapshot,
    ): AtomicSaveResult

    /** 只在活动学期内原子撤销一个调课课程族，绝不跨 Profile 查询 originId。 */
    suspend fun undoRescheduleIfScopeActive(
        profileId: Long,
        semesterId: Long,
        originId: Long,
        expectedProfileUuid: String? = null,
        expectedCourse: Course? = null,
    ): AtomicSaveResult
    
    /**
     * 更新已有课程信息
     *
     * @param course 包含更新后信息的课程对象（必须包含有效的 ID）
     */
    suspend fun updateCourse(course: Course)
    
    /**
     * 删除指定课程
     *
     * @param course 要删除的课程对象
     */
    suspend fun deleteCourse(course: Course)
    
    /**
     * 根据 ID 删除课程
     *
     * @param id 要删除的课程 ID
     */
    suspend fun deleteCourseById(id: Long)

    /**
     * 批量更新所有课程的时长
     *
     * @param duration 新的时长（节数）
     */
    suspend fun updateAllCoursesDuration(duration: Int)

    /**
     * 获取指定学期中所有课程的最大周次
     *
     * @param semesterId 学期 ID
     * @return 最大周次，默认为 0
     */
    suspend fun getMaxWeekInSemester(semesterId: Long): Int

    /**
     * 删除指定学期下的全部课程
     *
     * @param semesterId 学期 ID
     */
    suspend fun deleteCoursesBySemester(semesterId: Long)
    /**
     * 删除所有课程
     */
    suspend fun deleteAllCourses()
}
