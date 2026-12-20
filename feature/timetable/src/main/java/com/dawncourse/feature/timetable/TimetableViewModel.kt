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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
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

/** 删除事件携带一次性批次，普通提示与可撤销动作分别消费。 */
internal sealed interface TimetableFeedbackEvent {
    data class Notice(val notice: TimetableNotice) : TimetableFeedbackEvent
    data class Deleted(val batch: TimetableDeleteUndo.Batch) : TimetableFeedbackEvent
}

/** 课表操作反馈使用本地化资源，仓库异常不直接进入轻提示。 */
internal enum class TimetableNotice(val messageRes: Int) {
    OPERATION_FAILED(R.string.timetable_feedback_operation_failed),
    SCOPE_CHANGED(R.string.timetable_feedback_scope_changed),
    DELETE_TARGET_CHANGED(R.string.timetable_feedback_delete_target_changed),
    UNDO_REJECTED(R.string.timetable_feedback_undo_rejected),
    UNDO_COMPLETED(R.string.timetable_feedback_undo_completed),
    FOLLOWED(R.string.timetable_feedback_followed),
    FOLLOW_FAILED(R.string.timetable_feedback_follow_failed),
    SYNC_COMPLETED(R.string.timetable_feedback_sync_completed),
    SYNC_FAILED(R.string.timetable_feedback_sync_failed),
    SYNC_WAKEUP_UNAVAILABLE(R.string.timetable_feedback_sync_wakeup_unavailable),
    SYNC_WEBDAV_SETTINGS(R.string.timetable_feedback_sync_webdav_settings),
    SYNC_ACCOUNT_MISSING(R.string.timetable_feedback_sync_account_missing),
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

    private val deleteUndo = TimetableDeleteUndo()
    internal val pendingDeleteBatches = deleteUndo.batches
    private val feedback = Channel<TimetableFeedbackEvent>(Channel.UNLIMITED)
    internal val feedbackEvents = feedback.receiveAsFlow()

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage

    /** 用户操作异常的固定文案，不携带数据库或凭据详情。 */
    private fun reportOperationFailure() {
        showNotice(TimetableNotice.OPERATION_FAILED)
    }

    private val activeProfileId = MutableStateFlow<Long?>(null)

    /** 根界面已经读取活动课表；沿用相同身份查询账号并清理上一个课表的撤销状态。 */
    fun updateActiveTimetable(context: ActiveTimetableContext?) {
        val scope = context?.semester?.let { CourseAdjustmentScope(it.profileId, it.id, context.profile.uuid) }
        deleteUndo.updateScope(scope)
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

    internal fun showNotice(notice: TimetableNotice) {
        feedback.trySend(TimetableFeedbackEvent.Notice(notice))
    }

    internal fun discardDeleteUndo(batch: TimetableDeleteUndo.Batch) = deleteUndo.discard(batch)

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
            showNotice(if (followed) TimetableNotice.FOLLOWED else TimetableNotice.FOLLOW_FAILED)
        }
    }

    /** 保留表单输入，并始终把写操作限定到打开详情时确认的课表与学期。 */
    internal fun applyCourseAdjustment(
        scope: CourseAdjustmentScope,
        request: CourseAdjustmentRequest,
        onResult: (String?) -> Unit,
    ) = mutateCourseAdjustment(onResult) {
        val id = newCourseAdjustmentId()
        calendarRepository.updateCoursePolicyIfScopeActive(
            profileId = scope.profileId,
            semesterId = scope.semesterId,
            expectedProfileUuid = scope.profileUuid,
            expectedCourse = request.course,
        ) { semester, policy, fallbackTimes ->
            singleOccurrenceAdjustments.apply(policy, semester, ZoneId.systemDefault(), fallbackTimes, request, id)
        }.getOrThrow()
    }

    /** 撤销只删除确认时展示的对应规则，后写的同一规则保持原样。 */
    internal fun undoCourseAdjustment(
        scope: CourseAdjustmentScope,
        expected: CourseOccurrenceOverride,
        onResult: (String?) -> Unit,
    ) = mutateCourseAdjustment(onResult) {
        val course = repository.getCourseById(expected.courseId)?.takeIf { it.semesterId == scope.semesterId }
            ?: throw CourseAdjustmentRejected("课程已从该学期移除，请关闭后重新选择")
        calendarRepository.updatePolicyIfScopeActive(
            profileId = scope.profileId,
            semesterId = scope.semesterId,
            expectedProfileUuid = scope.profileUuid,
            expectedCourse = course,
        ) { singleOccurrenceAdjustments.undo(it, expected) }.getOrThrow()
    }

    private fun mutateCourseAdjustment(
        onResult: (String?) -> Unit,
        commit: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            val result = runSuspendCatching { commit() }
            result.onSuccess {
                // 日期规则观察流负责课表与闹钟对账，桌面刷新沿用已有仓储入口。
                runSuspendCatching { widgetUpdateRepository.triggerUpdate() }
                onResult(null)
            }.onFailure { error ->
                val message = when (error) {
                    is CourseAdjustmentRejected, is CourseCalendarRepository.UpdateRejected -> error.message
                    else -> null
                }
                onResult(message ?: "未保存课次调整，请刷新课表后再试")
            }
        }
    }

    /**
     * 删除课程（支持撤销）
     *
     * 事务成功后才发布具体删除批次，并绑定事务返回的原始快照。
     *
     * @param courses 要删除的课程列表
     */
    fun deleteCoursesWithUndo(courses: List<Course>) = deleteCoursesWithUndo(courses, expectedScope = null)

    /** 确认窗口传回展示该课程时的作用域，防止备份恢复后同一数值 ID 误指新课表。 */
    internal fun deleteCoursesWithUndo(courses: List<Course>, expectedScope: CourseAdjustmentScope?) {
        val origin = captureActiveScope(courses)
        if (origin == null || (expectedScope != null && expectedScope != origin.scope)) {
            showNotice(TimetableNotice.SCOPE_CHANGED)
            return
        }
        viewModelScope.launch {
            if (origin !== deleteUndo.activeScope) return@launch showNotice(TimetableNotice.SCOPE_CHANGED)
            val (profileId, semesterId, profileUuid) = origin.scope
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
                        showNotice(TimetableNotice.SCOPE_CHANGED)
                    disappeared -> showNotice(TimetableNotice.DELETE_TARGET_CHANGED)
                    else -> reportOperationFailure()
                }
                return@launch
            }
            deleteUndo.record(origin, snapshot)?.let { batch ->
                feedback.trySend(TimetableFeedbackEvent.Deleted(batch))
            }
        }
    }

    /** 只恢复提示所属的这一批课程和课次规则。 */
    internal fun undoDelete(batch: TimetableDeleteUndo.Batch) {
        val snapshot = deleteUndo.take(batch) ?: return
        val scope = batch.activeScope.scope
        viewModelScope.launch {
            if (deleteUndo.activeScope !== batch.activeScope) return@launch
            val result = runSuspendCatching {
                repository.restoreCoursesIfScopeActive(scope.profileId, scope.semesterId, snapshot)
            }
            if (deleteUndo.activeScope !== batch.activeScope) return@launch
            when (result.getOrNull()) {
                CourseRepository.AtomicSaveResult.Success -> showNotice(TimetableNotice.UNDO_COMPLETED)
                is CourseRepository.AtomicSaveResult.Rejected -> showNotice(TimetableNotice.UNDO_REJECTED)
                null -> reportOperationFailure()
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
                    showNotice(TimetableNotice.SYNC_COMPLETED)
                }
                is TimetableSyncResult.Failure -> {
                    showNotice(TimetableNotice.SYNC_FAILED)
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
    internal fun undoReschedule(scope: CourseAdjustmentScope, course: Course, onResult: (String?) -> Unit) {
        // 如果是新创建且未分裂的课程，originId 可能为 0。
        // 分裂后的课程 originId 必定不为 0（指向原始 ID）。
        // v7 会把孤立旧课程归一化为 0；真实调课家族仍保留非零 token。
        val targetOriginId = if (course.originId == 0L) course.id else course.originId
        
        viewModelScope.launch {
            val result = runSuspendCatching { repository.undoRescheduleIfScopeActive(
                profileId = scope.profileId,
                semesterId = scope.semesterId,
                originId = targetOriginId,
                expectedProfileUuid = scope.profileUuid,
                expectedCourse = course,
            ) }.getOrElse {
                onResult("未能撤销调课，请刷新课表后再试")
                return@launch
            }
            when (result) {
                CourseRepository.AtomicSaveResult.Success -> {
                    runSuspendCatching { widgetUpdateRepository.triggerUpdate() }
                    onResult(null)
                }
                is CourseRepository.AtomicSaveResult.Rejected -> onResult(result.message)
            }
        }
    }

    private fun captureActiveScope(courses: List<Course>): TimetableDeleteUndo.ActiveScope? {
        if (courses.isEmpty()) return null
        val origin = deleteUndo.activeScope ?: return null
        if (courses.any { course -> course.semesterId != origin.scope.semesterId || course.id <= 0L }) return null
        return origin
    }
}
