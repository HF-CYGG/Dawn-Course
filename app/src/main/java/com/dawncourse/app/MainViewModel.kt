package com.dawncourse.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.core.data.local.startup.DawnStartupTrace
import com.dawncourse.core.data.repository.StartupSnapshotRefresh
import com.dawncourse.core.data.repository.StartupSnapshotRuntime
import com.dawncourse.core.domain.model.createStartupSnapshot
import com.dawncourse.core.domain.model.supportsRecurringStartupSnapshot
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.timetable.notification.MuteRecoveryUserActionController
import com.dawncourse.feature.timetable.notification.MuteSessionRecord
import com.dawncourse.feature.timetable.TimetableUiState
import com.dawncourse.feature.timetable.projectTimetable
import com.dawncourse.core.domain.model.TriggerKey
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import java.time.Instant
import java.time.ZoneId

/**
 * 主界面 UI 状态
 */
sealed interface MainUiState {
    data object Loading : MainUiState
    /** 根数据流的可恢复异常，禁止把底层异常文本暴露到界面。 */
    data object Error : MainUiState
    data class Success(
        val settings: AppSettings,
        val scheduleRevision: ScheduleRevision,
        /** Ready 后构建整包启动快照所需的稳定实时聚合。 */
        val activeTimetableContext: ActiveTimetableContext? = null,
        val activeCourses: List<Course> = emptyList(),
        /** 日历无法读取时不提供可用规则，导航和设置仍由根状态提供。 */
        val calendarPolicy: CourseCalendarPolicy? = null,
        val timetable: TimetableUiState? = null,
    ) : MainUiState
}

/** MainActivity 消费的全局、脱敏的一次性操作失败事件。 */
sealed interface MainUiEvent {
    /** 启动或用户触发的静音恢复操作未完成。 */
    data object MuteRecoveryOperationFailed : MainUiEvent
}

/** 一次性主界面事件使用单消费者缓冲队列，订阅晚于发送时仍不会遗失。 */
internal fun mainUiEventFlow(channel: Channel<MainUiEvent>): Flow<MainUiEvent> = channel.receiveAsFlow()

/** 静音恢复提示流失败不应终止 ViewModel 根作用域；失败同时产生固定语义事件。 */
internal fun recoverMuteRecoveryFlow(
    upstream: Flow<List<MuteSessionRecord>>,
    onFailure: suspend () -> Unit,
): Flow<List<MuteSessionRecord>> = upstream.catch { failure ->
    if (failure is CancellationException) throw failure
    if (failure is Exception) {
        onFailure()
        emit(emptyList())
    } else {
        throw failure
    }
}

/**
 * 仅包含会影响提醒、静音或课程状态通知的设置快照。
 */
data class ScheduleSettingsRevision(
    val enableClassReminder: Boolean,
    val reminderMinutes: Int,
    val enablePersistentNotification: Boolean,
    val enableAutoMute: Boolean,
    val sectionTimes: List<SectionTime>
)

/**
 * 当前学期中会影响系统调度的字段快照。
 */
data class ScheduleSemesterRevision(
    val id: Long,
    val startDate: Long,
    val weekCount: Int
)

/**
 * 单门课程中会影响提醒内容或状态边界的字段快照。
 */
data class ScheduleCourseRevision(
    val id: Long,
    val semesterId: Long,
    val name: String,
    val teacher: String,
    val location: String,
    val color: String,
    val dayOfWeek: Int,
    val startSection: Int,
    val duration: Int,
    val startWeek: Int,
    val endWeek: Int,
    val weekType: Int
)

/**
 * MainActivity 监听的稳定课程调度版本。
 *
 * 视觉、同步等无关设置不会改变该对象；课程输入顺序也会被稳定排序消除。
 */
data class ScheduleRevision(
    /** 真实活动课表身份，保证两个空课表之间的切换也会触发系统 Surface 对账。 */
    val profileId: Long?,
    val settings: ScheduleSettingsRevision,
    val semester: ScheduleSemesterRevision?,
    val courses: List<ScheduleCourseRevision>,
    /** 恢复可复用数字 ID，仍须按真实活动 UUID 撤下旧关注。 */
    val profileUuid: String? = null,
) {
    /** 任一系统课程功能是否开启。 */
    val hasEnabledSystemSchedule: Boolean
        get() = settings.enableClassReminder ||
            settings.enablePersistentNotification ||
            settings.enableAutoMute

    companion object {
        /**
         * 从完整领域对象收敛出稳定且最小的调度版本。
         */
        fun create(
            settings: AppSettings,
            semester: Semester?,
            courses: List<Course>,
            profileId: Long? = semester?.profileId,
            profileUuid: String? = null,
        ): ScheduleRevision = ScheduleRevision(
            profileId = profileId,
            profileUuid = profileUuid,
            settings = ScheduleSettingsRevision(
                enableClassReminder = settings.enableClassReminder,
                reminderMinutes = settings.reminderMinutes,
                enablePersistentNotification = settings.enablePersistentNotification,
                enableAutoMute = settings.enableAutoMute,
                sectionTimes = settings.sectionTimes
            ),
            semester = semester?.let { value ->
                ScheduleSemesterRevision(
                    id = value.id,
                    startDate = value.startDate,
                    weekCount = value.weekCount
                )
            },
            courses = courses.map { course ->
                ScheduleCourseRevision(
                    id = course.id,
                    semesterId = course.semesterId,
                    name = course.name,
                    teacher = course.teacher,
                    location = course.location,
                    color = course.color,
                    dayOfWeek = course.dayOfWeek,
                    startSection = course.startSection,
                    duration = course.duration,
                    startWeek = course.startWeek,
                    endWeek = course.endWeek,
                    weekType = course.weekType
                )
            }.sortedWith(
                compareBy<ScheduleCourseRevision>(
                    { course -> course.id },
                    { course -> course.dayOfWeek },
                    { course -> course.startSection }
                )
            )
        )
    }
}

/**
 * 同一次 Flow 发射中原子配对的当前学期与其课程。
 */
data class ActiveSemesterSchedule(
    val profileId: Long?,
    val semester: Semester?,
    val courses: List<Course>,
    val activeTimetableContext: ActiveTimetableContext? = null,
    val calendarPolicy: CourseCalendarPolicy? = CourseCalendarPolicy(),
)

/**
 * 使用单次当前学期收集切换课程 Flow，避免 `combine` 发射“新学期 + 旧课程”的瞬时组合。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun pairActiveSemesterSchedule(
    activeContext: Flow<ActiveTimetableContext?>,
    calendarBySemester: (Long) -> Flow<CourseCalendarPolicy>,
    calendarMutationRevision: StateFlow<Long>,
    coursesBySemester: (Long) -> Flow<List<Course>>
): Flow<ActiveSemesterSchedule> = activeContext.flatMapLatest { context ->
    val semester = context?.semester
    if (context == null || semester == null) {
        flowOf(
            ActiveSemesterSchedule(
                profileId = context?.profile?.id,
                semester = null,
                courses = emptyList(),
                activeTimetableContext = context,
            )
        )
    } else {
        val calendar = flow {
            var observedRevision = calendarMutationRevision.value
            val policy = flow { emitAll(calendarBySemester(semester.id)) }
                .map<CourseCalendarPolicy, CourseCalendarPolicy?> { it }
                .retryWhen { failure, _ ->
                    if (failure is CancellationException || failure !is Exception) throw failure
                    // 只撤下当前课表的实际课次。原地恢复或修改日历后重读，换表由外层取消此等待。
                    emit(null)
                    observedRevision = calendarMutationRevision.first { it != observedRevision }
                    true
                }
            emitAll(policy)
        }
        val coursesQuery = DawnStartupTrace.coursesQuery { coursesBySemester(semester.id) }
        combine(coursesQuery, calendar) { courses, policy ->
            ActiveSemesterSchedule(
                profileId = context.profile.id,
                semester = semester,
                courses = courses,
                activeTimetableContext = context,
                calendarPolicy = policy,
            )
        }
    }
}

/** 将课程映射和稳定排序放到默认计算调度器，避免首次订阅占用主线程。 */
internal fun scheduleRevisionFlow(
    settings: Flow<AppSettings>,
    activeSemesterSchedule: Flow<ActiveSemesterSchedule>,
    computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
): Flow<MainUiState> = combine(settings, activeSemesterSchedule) { currentSettings, activeSchedule ->
    // 量出两个数据源齐备后的聚合开销。课次投影另有独立异步区段。
    DawnStartupTrace.section<MainUiState>(DawnStartupTrace.LIVE_AGGREGATE) {
        MainUiState.Success(
            settings = currentSettings,
            scheduleRevision = ScheduleRevision.create(
                settings = currentSettings,
                semester = activeSchedule.semester,
                courses = activeSchedule.courses,
                profileId = activeSchedule.profileId,
                profileUuid = activeSchedule.activeTimetableContext?.profile?.uuid,
            ),
            activeTimetableContext = activeSchedule.activeTimetableContext,
            activeCourses = activeSchedule.courses,
            calendarPolicy = activeSchedule.calendarPolicy,
            timetable = if (activeSchedule.calendarPolicy == null) TimetableUiState.Error else null,
        )
    }
}.flowOn(computationDispatcher)
    .catch { failure ->
        // Flow 的取消属于结构化并发控制信号，不能被映射成“加载失败”。
        if (failure is CancellationException) throw failure
        // 只把可恢复的 Exception 收敛到显式 UI 状态；Error 仍按致命错误处理。
        if (failure is Exception) emit(MainUiState.Error) else throw failure
    }

/**
 * 主 Activity 的 ViewModel
 *
 * 负责为 MainActivity 提供应用级别的状态，例如全局主题设置。
 *
 * @property settingsRepository 设置仓库，用于获取应用设置
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val profileRepository: TimetableProfileRepository,
    private val courseRepository: CourseRepository,
    private val calendarRepository: CourseCalendarRepository,
    private val activeTimetableActionGate: ActiveTimetableActionGate,
    private val muteRecoveryController: MuteRecoveryUserActionController,
    private val startupSnapshotRuntime: StartupSnapshotRuntime,
    private val resolveOccurrences: ResolveCourseOccurrencesUseCase,
) : ViewModel() {
    /* Channel keeps a startup failure until the Activity starts collecting it. */
    private val eventChannel = Channel<MainUiEvent>(Channel.BUFFERED)

    /** 不影响根数据状态的用户操作异常以脱敏事件通知 Activity。 */
    val eventFlow: Flow<MainUiEvent> = mainUiEventFlow(eventChannel)

    init {
        // 进程重建时从持久状态补齐专用恢复 Work；不依赖通知权限或触发器注册表。
        viewModelScope.launch(Dispatchers.IO) {
            val result = runSuspendCatching {
                muteRecoveryController.reconcilePersistedState()
            }
            if (result.isFailure) {
                eventChannel.send(MainUiEvent.MuteRecoveryOperationFailed)
            }
        }
    }

    /**
     * 全局应用设置状态流
     *
     * 用于在应用启动时应用用户偏好的主题（如动态取色、字体等）。
     * 使用 MainUiState 包装，以便在数据加载完成前保持启动画面。
     */
    private val activeSemesterSchedule = pairActiveSemesterSchedule(
        activeContext = profileRepository.observeActiveContext(),
        calendarBySemester = calendarRepository::observePolicy,
        calendarMutationRevision = startupSnapshotRuntime.scheduleMutationRevision,
        coursesBySemester = courseRepository::getCoursesBySemester
    )

    /** 同一个前台时钟驱动今日状态、当前时间线与时区变化，普通分钟不会触发课表投影。 */
    val timetableClock = flow {
        while (true) {
            val now = Instant.now()
            emit(now)
            delay(60_000L - Math.floorMod(now.toEpochMilli(), 60_000L))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Instant.now())

    private val scheduleState = scheduleRevisionFlow(
        settings = settingsRepository.settings,
        activeSemesterSchedule = activeSemesterSchedule,
    )

    /** 只有 uiState 的单一共享上游访问此缓存。停止订阅后保留结果，等新上游输入重新验证。 */
    private val projectionCache = TimetableProjectionCache()
    private val projectionZones = timetableClock.map { ZoneId.systemDefault() }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<MainUiState> = startupSnapshotRuntime.scheduleMutationRevision
        .flatMapLatest { mutationRevision ->
            // 恢复完成后重订阅真实输入。不能给旧聚合换上新代际后再写入缓存。
            combine(scheduleState, projectionZones) { state, zone -> state to zone }.mapLatest { (state, zone) ->
                val calendar = (state as? MainUiState.Success)?.calendarPolicy
                if (state !is MainUiState.Success || calendar == null) {
                    projectionCache.clear()
                    return@mapLatest state
                }
                val input = TimetableProjectionInput(
                    state.activeTimetableContext?.semester,
                    state.scheduleRevision.profileId,
                    state.activeTimetableContext?.profile?.uuid,
                    state.activeCourses,
                    calendar,
                    state.settings.sectionTimes,
                    calendar.resolveZone(zone),
                    mutationRevision,
                    protectedCourseIds = state.settings.courseIdsWithShortNames(),
                )
                val projection = projectionCache.project(input) {
                    DawnStartupTrace.asyncSection(DawnStartupTrace.LIVE_PROJECTION) {
                        projectTimetable(
                            resolveOccurrences, input.semester, input.profileUuid, input.courses,
                            input.calendar, input.sectionTimes, input.zone, input.protectedCourseIds,
                        )
                    }
                }
                state.copy(timetable = projection)
            }
        }
        .flowOn(Dispatchers.Default)
        .catch { failure ->
            if (failure is CancellationException) throw failure
            projectionCache.clear()
            if (failure is Exception) emit(MainUiState.Error) else throw failure
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), MainUiState.Loading)

    /** 即使通知权限被拒绝，应用前台仍持续观察需要用户处理的静音责任。 */
    val exhaustedMuteRecoveries: StateFlow<List<MuteSessionRecord>> =
        recoverMuteRecoveryFlow(muteRecoveryController.observeExhaustedRecords()) {
            eventChannel.send(MainUiEvent.MuteRecoveryOperationFailed)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = emptyList()
        )

    /** DND 权限已由 UI 检查后，重置有限次数并提交一次立即恢复。 */
    fun retryMuteRecovery(key: TriggerKey) {
        viewModelScope.launch {
            val result = runSuspendCatching { muteRecoveryController.retry(key) }
            if (result.getOrNull() != true) {
                eventChannel.send(MainUiEvent.MuteRecoveryOperationFailed)
            }
        }
    }

    /** 用户确认已手动恢复或放弃应用责任。 */
    fun releaseMuteRecovery(key: TriggerKey) {
        viewModelScope.launch {
            val result = runSuspendCatching { muteRecoveryController.release(key) }
            if (result.getOrNull() != true) {
                eventChannel.send(MainUiEvent.MuteRecoveryOperationFailed)
            }
        }
    }

    /**
     * 实时 Root 已取得完整且同一次发射的 Profile、学期、课程、视觉设置后，异步原子替换
     * 冷启动文件。失败仅放弃下一次加速，绝不影响当前 UI 或数据库状态。
     */
    suspend fun refreshStartupSnapshot(successState: MainUiState.Success) {
        val expected = successState.activeTimetableContext ?: return
        runSuspendCatching {
            // 旧聚合可以证明已有缓存无需续写，不能授权写入。正式写入仍重新读活动范围、规则和课程。
            val hint = runSuspendCatching {
                withContext(Dispatchers.Default) {
                    val calendar = successState.calendarPolicy
                    when {
                        calendar == null || successState.timetable !is TimetableUiState.Success -> StartupSnapshotRefresh.Skip
                        // 旧首帧协议只验证设备时区，固定学期读取真实投影，避免回放错误日期。
                        calendar.timeZoneId != null || !calendar.supportsRecurringStartupSnapshot() -> StartupSnapshotRefresh.Discard
                        else -> StartupSnapshotRefresh.Replace(
                            createStartupSnapshot(
                                activeContext = expected,
                                courses = successState.activeCourses,
                                settings = successState.settings,
                                createdAtEpochMillis = System.currentTimeMillis(),
                                zoneId = ZoneId.systemDefault().id,
                            )
                        )
                    }
                }
            }.getOrDefault(StartupSnapshotRefresh.Skip)
            // 先领取缓存代际，再读取当前选择和规则。恢复或日期写入之后不能用旧 Flow replay 回填。
            startupSnapshotRuntime.refreshLatest(hint) snapshot@{
                val current = profileRepository.getActiveContext()?.takeIf {
                    it.profile.id == expected.profile.id && it.profile.uuid == expected.profile.uuid &&
                        it.semester?.id == expected.semester?.id
                } ?: return@snapshot StartupSnapshotRefresh.Skip
                val semester = current.semester
                val input = if (semester == null) {
                    current to emptyList()
                } else {
                    activeTimetableActionGate.executeIfActive(current.profile.id, semester.id) currentScope@{ active ->
                        if (active.profile.uuid != current.profile.uuid) return@currentScope null
                        val supportsSnapshot = runSuspendCatching {
                            val currentPolicy = calendarRepository.observePolicy(semester.id).first()
                            currentPolicy.timeZoneId == null && currentPolicy.supportsRecurringStartupSnapshot()
                        }.getOrDefault(false)
                        val courses = if (supportsSnapshot && successState.timetable is TimetableUiState.Success) {
                            courseRepository.getCoursesBySemester(semester.id).first()
                        } else {
                            null
                        }
                        active to courses
                    } ?: return@snapshot StartupSnapshotRefresh.Skip
                }
                val courses = input.second ?: return@snapshot StartupSnapshotRefresh.Discard
                val currentSettings = settingsRepository.settings.first()
                withContext(Dispatchers.Default) {
                    StartupSnapshotRefresh.Replace(
                        createStartupSnapshot(
                            activeContext = input.first,
                            courses = courses,
                            settings = currentSettings,
                            createdAtEpochMillis = System.currentTimeMillis(),
                            zoneId = ZoneId.systemDefault().id,
                        )
                    )
                }
            }
        }
    }
}

/** 投影只依赖这些完整输入。恢复或原地重建即使复用了 ID 也跨代失效。 */
internal data class TimetableProjectionInput(
    val semester: Semester?,
    val profileId: Long?,
    val profileUuid: String?,
    val courses: List<Course>,
    val calendar: CourseCalendarPolicy,
    val sectionTimes: List<SectionTime>,
    val zone: ZoneId,
    val mutationRevision: Long,
    val protectedCourseIds: Set<Long> = emptySet(),
)

/** 单个 mapLatest 收集者顺序读写。取消、失败或部分聚合都不能写入复用项。 */
internal class TimetableProjectionCache {
    private var last: Pair<TimetableProjectionInput, TimetableUiState.Success>? = null

    fun clear() {
        last = null
    }

    suspend fun project(input: TimetableProjectionInput, build: suspend () -> TimetableUiState): TimetableUiState {
        currentCoroutineContext().ensureActive()
        last?.let { (cachedInput, cachedProjection) -> if (input == cachedInput) return cachedProjection }
        val projection = build()
        currentCoroutineContext().ensureActive()
        last = (projection as? TimetableUiState.Success)?.let { input to it }
        return projection
    }
}
