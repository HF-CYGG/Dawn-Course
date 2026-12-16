package com.dawncourse.feature.timetable

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.WidgetUpdateRepository
import com.dawncourse.feature.timetable.notification.FollowedCourseNotification
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.CredentialsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.RunTimetableSyncUseCase
import com.dawncourse.core.domain.model.TimetableSyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

import java.time.ZoneId
import java.time.LocalDate
import androidx.compose.runtime.Immutable

/**
 * 课表界面 UI 状态
 */
sealed interface TimetableUiState {
    /**
     * 加载中状态
     */
    @Immutable
    data object Loading : TimetableUiState

    /** 根数据源异常的明确安全错误态，不能伪装成空课表成功。 */
    @Immutable
    data object Error : TimetableUiState

    /**
     * 加载成功状态
     *
     * @property courses 当前学期的所有课程列表
     * @property currentWeek 无学期日期时使用的回退周次
     * @property totalWeeks 学期总周数
     * @property semesterStartDate 学期开始日期
     */
    @Immutable
    data class Success(
        val courses: List<Course>,
        val currentWeek: Int,
        val totalWeeks: Int = 20,
        val semesterStartDate: LocalDate? = null,
        val occurrences: List<CourseOccurrence> = emptyList(),
        val zone: ZoneId = ZoneId.systemDefault(),
        val calendar: CourseCalendarPolicy = CourseCalendarPolicy(),
        val fallbackSectionTimes: List<SectionTime> = emptyList(),
        val semester: Semester? = null,
        val activeProfileUuid: String? = null,
    ) : TimetableUiState
}

/** 根数据源异常时保持可渲染的显式错误态。 */
internal fun timetableFlowFailureState(): TimetableUiState = TimetableUiState.Error

internal fun recoverTimetableUiFlow(upstream: Flow<TimetableUiState>): Flow<TimetableUiState> =
    upstream.catch { failure ->
        if (failure is CancellationException) throw failure
        if (failure is Exception) emit(timetableFlowFailureState()) else throw failure
    }

/**
 * 课表功能 ViewModel
 *
 * 负责课表的账号能力与课程操作，包括课程删除、撤销和调整。
 *
 * @property repository 课程数据仓库
 * @property timetableProfileRepository 活动课表与学期上下文仓库
 */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class TimetableViewModel @Inject constructor(
    private val repository: CourseRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val runTimetableSyncUseCase: RunTimetableSyncUseCase,
    private val credentialsRepository: CredentialsRepository,
    private val calendarRepository: CourseCalendarRepository,
    private val settingsRepository: SettingsRepository,
    private val widgetUpdateRepository: WidgetUpdateRepository,
    private val activeTimetableActionGate: ActiveTimetableActionGate,
    private val followedCourseNotification: FollowedCourseNotification,
    private val singleOccurrenceAdjustments: SingleOccurrenceAdjustments,
) : ViewModel() {

    private var lastActiveScope: CourseAdjustmentScope? = null

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage

    /** 用户操作异常的固定文案，不携带数据库或凭据详情。 */
    private fun reportOperationFailure() {
        _userMessage.value = "操作未完成，请稍后重试"
    }

    private val activeProfileId = MutableStateFlow<Long?>(null)

    /** 根界面已经读取活动课表；沿用相同身份查询账号并清理上一个课表的撤销状态。 */
    fun updateActiveTimetable(context: ActiveTimetableContext?) {
        val scope = context?.semester?.let { CourseAdjustmentScope(it.profileId, it.id, context.profile.uuid) }
        if (scope != lastActiveScope) {
            lastActiveScope = scope
            invalidatePendingUndo()
        }
        activeProfileId.value = context?.profile?.id
    }

    val boundProvider: StateFlow<SyncProviderType?> = activeProfileId
        .flatMapLatest { profileId ->
            profileId?.let(credentialsRepository::observeBoundProvider) ?: flowOf(null)
        }
        .catch { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) {
                reportOperationFailure()
                emit(null)
            } else throw failure
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = null
        )

    /**
     * 添加/更新课程
     *
     * 如果课程 ID 为 0，则执行插入；否则执行更新。
     *
     * @param course 课程对象
     */
    fun saveCourse(course: Course) {
        viewModelScope.launch {
            val result = runSuspendCatching {
                if (course.id == 0L) {
                    repository.insertCourse(course)
                } else {
                    repository.updateCourse(course)
                }
            }
            if (result.isFailure) {
                reportOperationFailure()
            }
        }
    }

    private data class DeletedCoursesUndo(
        val scope: CourseAdjustmentScope,
        val snapshot: CourseRepository.DeletedCoursesSnapshot,
    )

    // 删除操作的撤销栈，连同触发时的 Profile/学期作用域最多保存 5 步。
    private val deletedCoursesStack = ArrayDeque<DeletedCoursesUndo>()

    /**
     * 作用域切换时失效待处理的删除撤销：清空撤销栈并撤下仍在显示的删除提示。
     *
     * 仅在确实存在待撤销记录时才清理提示，避免误清其他无关的用户消息。
     * 根投影的作用域更新与课程操作同在主调度器执行，无需额外同步。
     */
    private fun invalidatePendingUndo() {
        if (deletedCoursesStack.isEmpty()) return
        deletedCoursesStack.clear()
        _userMessage.value = null
    }

    /**
     * 标记用户消息已显示
     */
    fun userMessageShown() {
        _userMessage.value = null
    }

    fun showUserMessage(message: String) {
        _userMessage.value = message
    }

    /** 简称写入显示设置，保留原课程名称和导入匹配所用的数据。 */
    fun saveShortName(course: Course, shortName: String) {
        viewModelScope.launch {
            runSuspendCatching {
                val active = timetableProfileRepository.getActiveContext()
                val stored = repository.getCourseById(course.id)
                if (active?.semester?.id != course.semesterId || stored?.semesterId != course.semesterId) {
                    _userMessage.value = "课程已不可用，请重新打开详情"
                    return@runSuspendCatching
                }
                settingsRepository.setCourseShortName(course.id, shortName)
                widgetUpdateRepository.triggerUpdate()
            }.onFailure { reportOperationFailure() }
        }
    }

    /** 仅接受用户当前关注请求，且在活动课表范围重新读取正在发生的课次。 */
    fun followCourse(occurrence: CourseOccurrence) {
        viewModelScope.launch {
            val followed = runSuspendCatching {
                val selected = timetableProfileRepository.getActiveContext()?.profile ?: return@runSuspendCatching false
                activeTimetableActionGate.executeIfActive(selected.id, occurrence.course.semesterId) { active ->
                    if (active.profile.uuid != selected.uuid) return@executeIfActive false
                    val date = occurrence.actualDate
                    val times = settingsRepository.settings.first().sectionTimes
                    val current = calendarRepository.readOccurrences(
                        occurrence.course.semesterId, date, date, ZoneId.systemDefault(), times,
                    ).getOrThrow().firstOrNull { it.id == occurrence.id }
                    current != null && followedCourseNotification.post(active.profile.uuid, current)
                } == true
            }.getOrDefault(false)
            _userMessage.value = if (followed) "已关注本节课" else "无法关注这节课，请检查该课是否正在进行及通知权限"
        }
    }

    /** 保留表单输入，并始终把写操作限定到打开详情时确认的课表与学期。 */
    internal fun applyCourseAdjustment(
        scope: CourseAdjustmentScope,
        request: CourseAdjustmentRequest,
        onResult: (String?) -> Unit,
    ) = mutateCourseAdjustment(scope, onResult) { semester ->
        val course = repository.getCourseById(request.course.id)
            ?.takeIf { it.semesterId == semester.id }
            ?: throw CourseAdjustmentRejected("课程已从该学期移除，请关闭后重新选择")
        val times = settingsRepository.settings.first().sectionTimes
        val zone = ZoneId.systemDefault()
        val id = newCourseAdjustmentId()
        val transform: (CourseCalendarPolicy) -> CourseCalendarPolicy = { policy ->
            singleOccurrenceAdjustments.apply(policy, semester, course, zone, times, request, id)
        }
        transform
    }

    /** 撤销只删除确认时展示的对应规则，后写的同一规则保持原样。 */
    internal fun undoCourseAdjustment(
        scope: CourseAdjustmentScope,
        expected: CourseOccurrenceOverride,
        onResult: (String?) -> Unit,
    ) = mutateCourseAdjustment(scope, onResult) {
        { policy: CourseCalendarPolicy -> singleOccurrenceAdjustments.undo(policy, expected) }
    }

    private fun mutateCourseAdjustment(
        scope: CourseAdjustmentScope,
        onResult: (String?) -> Unit,
        prepare: suspend (Semester) -> ((CourseCalendarPolicy) -> CourseCalendarPolicy),
    ) {
        viewModelScope.launch {
            val result = runSuspendCatching {
                val active = timetableProfileRepository.getActiveContext()
                val semester = active?.takeIf { it.profile.id == scope.profileId && it.profile.uuid == scope.profileUuid }
                    ?.semester?.takeIf { it.id == scope.semesterId }
                    ?: throw CourseAdjustmentRejected("活动课表已切换，请在目标课表重新操作")
                val transform = prepare(semester)
                calendarRepository.updatePolicyIfScopeActive(
                    profileId = scope.profileId,
                    semesterId = scope.semesterId,
                    expectedProfileUuid = scope.profileUuid,
                    transform = transform,
                ).getOrThrow()
            }
            result.onSuccess {
                // 日期规则观察流负责课表与闹钟对账，桌面刷新沿用已有仓储入口。
                runSuspendCatching { widgetUpdateRepository.triggerUpdate() }
                onResult(null)
            }.onFailure { error ->
                onResult((error as? CourseAdjustmentRejected)?.message ?: "未保存课次调整，请刷新课表后再试")
            }
        }
    }

    /**
     * 删除课程（支持撤销）
     *
     * 将待删除的课程存入撤销栈，然后从数据库中删除。
     *
     * @param courses 要删除的课程列表
     */
    fun deleteCoursesWithUndo(courses: List<Course>) {
        viewModelScope.launch {
            val scope = captureActiveScope(courses)
                ?: return@launch showUserMessage("活动课表已变化，请刷新后重试")
            val (profileId, semesterId, profileUuid) = scope
            val snapshot = runSuspendCatching {
                repository.deleteCoursesIfScopeActive(
                    profileId = profileId,
                    semesterId = semesterId,
                    expectedProfileUuid = profileUuid,
                    courseIds = courses.mapTo(linkedSetOf()) { course -> course.id },
                ).getOrThrow()
            }.getOrElse {
                val active = runSuspendCatching { timetableProfileRepository.getActiveContext() }.getOrNull()
                val disappeared = runSuspendCatching {
                    courses.any { repository.getCourseById(it.id)?.semesterId != semesterId }
                }.getOrDefault(false)
                when {
                    active?.profile?.id != profileId || active.profile.uuid != profileUuid || active.semester?.id != semesterId ->
                        showUserMessage("活动课表已变化，请刷新后重试")
                    disappeared -> showUserMessage("待删除的课程已变化，请刷新后重试")
                    else -> reportOperationFailure()
                }
                return@launch
            }
            if (lastActiveScope == scope) {
                deletedCoursesStack.addFirst(DeletedCoursesUndo(scope, snapshot))
                if (deletedCoursesStack.size > 5) deletedCoursesStack.removeLast()
                _userMessage.value = if (snapshot.courses.size == 1) {
                    "课程已删除"
                } else {
                    "已删除 ${snapshot.courses.size} 个课程时段"
                }
            }
        }
    }

    /**
     * 撤销上一次删除操作
     *
     * 使用原子删除返回的课程和课次规则快照恢复同一次删除。
     */
    fun undoDelete() {
        val undo = deletedCoursesStack.firstOrNull() ?: return
        viewModelScope.launch {
            if (lastActiveScope != undo.scope) return@launch
            val result = runSuspendCatching { repository.restoreCoursesIfScopeActive(
                profileId = undo.scope.profileId,
                semesterId = undo.scope.semesterId,
                snapshot = undo.snapshot,
            ) }.getOrElse {
                reportOperationFailure()
                return@launch
            }
            when (result) {
                CourseRepository.AtomicSaveResult.Success -> {
                    deletedCoursesStack.remove(undo)
                    if (lastActiveScope == undo.scope) {
                        _userMessage.value = "已撤销删除"
                    }
                }
                is CourseRepository.AtomicSaveResult.Rejected -> _userMessage.value = result.message
            }
        }
    }

    /**
     * 删除课程 (旧接口，保留兼容)
     *
     * @param course 要删除的课程对象
     */
    fun deleteCourse(course: Course) {
        deleteCoursesWithUndo(listOf(course))
    }

    /**
     * 自动更新课表
     *
     * 调用用例执行同步流程，并通过用户消息反馈结果。
     */
    fun syncNow() {
        viewModelScope.launch {
            val result = runSuspendCatching { runTimetableSyncUseCase() }.getOrElse {
                reportOperationFailure()
                return@launch
            }
            when (result) {
                is TimetableSyncResult.Success -> {
                    _userMessage.value = "课表更新完成"
                }
                is TimetableSyncResult.Failure -> {
                    _userMessage.value = "更新失败，请稍后重试"
                }
            }
        }
    }

    /**
     * 根据 ID 获取课程
     *
     * @param id 课程 ID
     * @return 课程对象，若不存在返回 null
     */
    suspend fun getCourse(id: Long): Course? {
        return runSuspendCatching { repository.getCourseById(id) }.getOrNull()
    }

    /**
     * 撤销调课
     *
     * 将分裂的课程记录合并回原状态。
     * 逻辑：
     * 1. 找到所有具有相同 originId 的课程记录（兄弟节点）。
     * 2. 收集它们覆盖的所有周次。
     * 3. 重新计算合并后的连续片段。
     * 4. 删除旧记录，插入合并后的新记录。
     *
     * @param course 触发撤销的课程对象
     */
    fun undoReschedule(course: Course) {
        // 如果是新创建且未分裂的课程，originId 可能为 0。
        // 分裂后的课程 originId 必定不为 0（指向原始 ID）。
        // v7 会把孤立旧课程归一化为 0；真实调课家族仍保留非零 token。
        val targetOriginId = if (course.originId == 0L) course.id else course.originId
        
        viewModelScope.launch {
            val (profileId, semesterId) = captureActiveScope(listOf(course))
                ?: return@launch showUserMessage("活动课表已变化，请刷新后重试")
            val result = runSuspendCatching { repository.undoRescheduleIfScopeActive(
                profileId = profileId,
                semesterId = semesterId,
                originId = targetOriginId,
            ) }.getOrElse {
                reportOperationFailure()
                return@launch
            }
            when (result) {
                CourseRepository.AtomicSaveResult.Success -> Unit
                is CourseRepository.AtomicSaveResult.Rejected -> _userMessage.value = result.message
            }
        }
    }

    private fun captureActiveScope(courses: List<Course>): CourseAdjustmentScope? {
        if (courses.isEmpty()) return null
        val scope = lastActiveScope ?: return null
        if (courses.any { course -> course.semesterId != scope.semesterId || course.id <= 0L }) return null
        return scope
    }
}
