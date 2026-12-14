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
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.feature.timetable.notification.FollowedCourseNotification
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.CredentialsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.CalculateWeekUseCase
import com.dawncourse.core.domain.usecase.RunTimetableSyncUseCase
import com.dawncourse.core.domain.model.TimetableSyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

import java.time.Instant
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
     * @property currentWeek 当前周次 (1-20)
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
        val now: Instant = Instant.EPOCH,
        val zone: ZoneId = ZoneId.systemDefault(),
        val calendar: CourseCalendarPolicy = CourseCalendarPolicy(),
        val fallbackSectionTimes: List<SectionTime> = emptyList(),
        val semester: Semester? = null,
        val activeProfileUuid: String? = null,
    ) : TimetableUiState
}

/** 根数据源异常时保持可渲染的显式错误态。 */
internal fun timetableFlowFailureState(): TimetableUiState = TimetableUiState.Error

internal fun recoverTimetableUiFlow(upstream: kotlinx.coroutines.flow.Flow<TimetableUiState>): kotlinx.coroutines.flow.Flow<TimetableUiState> =
    upstream.catch { failure ->
        if (failure is CancellationException) throw failure
        if (failure is Exception) emit(timetableFlowFailureState()) else throw failure
    }

/**
 * 课表功能 ViewModel
 *
 * 负责管理课表界面的 UI 状态、处理用户交互（如切换周次、删除课程、撤销操作）以及数据流的聚合。
 *
 * @property repository 课程数据仓库
 * @property timetableProfileRepository 活动课表与学期上下文仓库
 * @property calculateWeekUseCase 计算当前周次的用例
 */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class TimetableViewModel @Inject constructor(
    private val repository: CourseRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val calculateWeekUseCase: CalculateWeekUseCase,
    private val runTimetableSyncUseCase: RunTimetableSyncUseCase,
    private val credentialsRepository: CredentialsRepository,
    private val calendarRepository: CourseCalendarRepository,
    private val settingsRepository: SettingsRepository,
    private val widgetUpdateRepository: WidgetUpdateRepository,
    private val activeTimetableActionGate: ActiveTimetableActionGate,
    private val followedCourseNotification: FollowedCourseNotification,
    private val resolveOccurrences: ResolveCourseOccurrencesUseCase,
    private val singleOccurrenceAdjustments: SingleOccurrenceAdjustments,
) : ViewModel() {

    private var lastActiveScope: CourseAdjustmentScope? = null

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage

    /** 用户操作异常的固定文案，不携带数据库或凭据详情。 */
    private fun reportOperationFailure() {
        _userMessage.value = "操作未完成，请稍后重试"
    }

    /**
     * 标记是否已自动滚动到当前周
     *
     * 默认为 false。当 UI 首次加载并滚动到当前周后置为 true。
     * 由于 ViewModel 在配置变更（如屏幕旋转）时会保留，因此该标志位能防止旋转后重复滚动。
     */
    var hasScrolledToCurrentWeek = false

    /**
     * 当前周次状态
     *
     * 用于在界面层展示当前周次，并支持手动更新周次。
     */
    private val _currentWeek = MutableStateFlow(1)

    /** 课次与其所解释的时间设置一起交给界面，免得标题和网格使用不同作息。 */
    private data class TimetableProjection(
        val courses: List<Course>,
        val occurrences: List<CourseOccurrence>,
        val zone: ZoneId,
        val calendar: CourseCalendarPolicy,
        val fallbackSectionTimes: List<SectionTime>,
    )

    /**
     * 时间跳动流
     *
     * 每分钟发射一次信号，用于驱动周次重新计算。
     * 解决应用长期后台驻留或跨天时，周次不更新的问题。
     */
    private val timeTicker = flow {
        emit(Unit) // 立即发射一次，确保初次加载
        while (true) {
            delay(60_000) // 每分钟检查一次
            emit(Unit)
        }
    }

    /**
     * 当前学期状态流
     *
     * 统一承载对当前学期的订阅，避免重复触发数据库查询。
     * 同时在数据变化时计算当前周次并更新 [_currentWeek]。
     * 结合 timeTicker，确保自然时间流逝也能触发周次更新。
     * 使用 stateIn 转换为热流，SharingStarted.WhileSubscribed(5000) 确保在配置变更时保持活跃。
     */
    private val currentContextFlow: Flow<ActiveTimetableContext?> =
        combine(
            timetableProfileRepository.observeActiveContext(),
            timeTicker
        ) { context, _: Unit ->
            context
        }
            .onEach { context ->
                val scope = context?.semester?.let { CourseAdjustmentScope(it.profileId, it.id, context.profile.uuid) }
                if (scope != lastActiveScope) {
                    lastActiveScope = scope
                    hasScrolledToCurrentWeek = false
                    // 作用域（Profile/学期）切换后，上一课表的删除撤销栈与待显示提示不再适用，
                    // 必须同时失效；否则用户切到另一课表再返回时点“撤销”，会把旧课表的课程
                    // 写回旧学期，而当前看到的是另一张课表。
                    invalidatePendingUndo()
                }
                val semester = context?.semester
                if (semester != null) {
                    // 根据学期开始日期计算当前周次
                    val week = calculateWeekUseCase(semester.startDate)
                    // 允许开学前显示 0 周，避免把“未开学”误判为第 1 周
                    val validWeek = week.coerceAtLeast(0)
                    _currentWeek.value = validWeek
                } else {
                    _currentWeek.value = 0
                }
            }
            .distinctUntilChanged()

    /**
     * UI 状态流
     *
     * 组合活动课表、学期课程和 [_currentWeek] 等数据源。
     * 当任一数据源发生变化时，自动计算并生成最新的 UI 状态。
     * 这种响应式设计确保 UI 始终展示最新数据，无需手动刷新。
     */
    val uiState: StateFlow<TimetableUiState> = recoverTimetableUiFlow(currentContextFlow
        .flatMapLatest { context ->
            val semester = context?.semester
            // 如果学期存在，转换开始日期并获取该学期的课程流
            val totalWeeks = semester?.weekCount ?: 20
            val coursesFlow = semester?.id?.let { repository.getCoursesBySemester(it) } ?: flowOf(emptyList())
            val policyFlow = semester?.id?.let(calendarRepository::observePolicy) ?: flowOf(CourseCalendarPolicy())
            val zoneFlow = timeTicker.map { ZoneId.systemDefault() }.distinctUntilChanged()
            // 课程与日期例外变更时才重算学期课次，时钟更新只推进今日状态。
            val sectionTimesFlow = settingsRepository.settings.map { it.sectionTimes }.distinctUntilChanged()
            val projected = combine(coursesFlow, policyFlow, sectionTimesFlow, zoneFlow) {
                courses, policy, sectionTimes, zone ->
                val occurrences = if (semester == null) {
                    emptyList()
                } else withContext(Dispatchers.Default) {
                    resolveSemesterOccurrences(resolveOccurrences, semester, courses, zone, sectionTimes, policy)
                }
                TimetableProjection(
                    courses,
                    occurrences,
                    zone, policy, sectionTimes,
                )
            }
            // 组合实际课次、原始课程（供编辑与非本周预览）及当前时间。
            combine(projected, _currentWeek, timeTicker) { (courses, occurrences, zone, policy, sectionTimes), currentWeek, _ ->
                val state: TimetableUiState = TimetableUiState.Success(
                    courses = courses,
                    currentWeek = currentWeek,
                    totalWeeks = totalWeeks,
                    semesterStartDate = semester?.startDate?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() },
                    occurrences = occurrences,
                    now = Instant.now(),
                    zone = zone,
                    calendar = policy,
                    fallbackSectionTimes = sectionTimes,
                    semester = semester,
                    activeProfileUuid = context?.profile?.uuid,
                )
                state
            }
        }
        )
        .onEach { if (it is TimetableUiState.Error) reportOperationFailure() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = TimetableUiState.Loading
        )

    val boundProvider: StateFlow<SyncProviderType?> = timetableProfileRepository.observeActiveContext()
        .flatMapLatest { context ->
            context?.profile?.id?.let(credentialsRepository::observeBoundProvider) ?: flowOf(null)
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
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    /**
     * 更新当前展示的周次
     *
     * @param week 目标周次
     */
    fun updateCurrentWeek(week: Int) {
        _currentWeek.update { week }
    }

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
     * 与 currentContextFlow 的收集同在 viewModelScope 主调度器上执行，无需额外同步。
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
