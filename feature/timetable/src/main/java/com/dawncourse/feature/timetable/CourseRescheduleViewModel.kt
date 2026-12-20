package com.dawncourse.feature.timetable

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.WidgetUpdateRepository
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 调课功能 ViewModel
 *
 * 负责处理调课逻辑，包括：
 * 1. 加载课程信息
 * 2. 管理选择的调整周次
 * 3. 冲突检测
 * 4. 执行调课（课程分裂与新记录插入）
 */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class CourseRescheduleViewModel @Inject constructor(
    private val repository: CourseRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val widgetUpdateRepository: WidgetUpdateRepository,
    private val detectConflict: DetectConflictUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RescheduleUiState())
    val uiState: StateFlow<RescheduleUiState> = _uiState.asStateFlow()

    private var allCourses: List<Course> = emptyList()
    private var loadGeneration = 0L

    init {
        viewModelScope.launch {
            timetableProfileRepository.observeActiveContext()
                .catch { failure ->
                    if (failure is CancellationException) throw failure
                    if (failure is Exception) recordOperationFailure() else throw failure
                }
                .collect { context ->
                    _uiState.update { state ->
                        val semester = context?.semester
                        val inScope = state.capturedProfileId == null ||
                            (context != null && context.profile.id == state.capturedProfileId &&
                                context.profile.uuid == state.capturedProfileUuid &&
                                semester?.id == state.capturedSemesterId)
                        val course = state.originalCourse
                        when {
                            !inScope -> state.copy(scopeInvalidated = true)
                            course != null && semester != null && semester.weekCount != state.semesterWeekCount ->
                                state.withSemesterWeeks(course, semester).copy(scopeInvalidated = false).withCurrentConflicts()
                            else -> state.copy(
                                semesterWeekCount = semester?.weekCount ?: DEFAULT_SEMESTER_WEEK_COUNT,
                                scopeInvalidated = false,
                            )
                        }
                    }
                }
        }
        viewModelScope.launch {
            timetableProfileRepository.observeActiveContext().flatMapLatest { context ->
                context?.semester?.let { semester ->
                    repository.getCoursesBySemester(semester.id)
                } ?: flowOf(emptyList())
            }
                .catch { failure ->
                    if (failure is CancellationException) throw failure
                    if (failure is Exception) {
                        recordOperationFailure()
                        _uiState.update { state -> state.copy(conflictDataReady = false) }
                    } else {
                        throw failure
                    }
                }
                .collect { courses ->
                allCourses = courses
                _uiState.update { state -> state.copy(conflictDataReady = true) }
                recalculateConflicts()
            }
        }
    }

    internal suspend fun loadCourse(expected: Course, scope: CourseAdjustmentScope) {
        loadGeneration++
        _uiState.update { RescheduleUiState(conflictDataReady = it.conflictDataReady) }
        val loaded = runSuspendCatching {
            val active = timetableProfileRepository.getActiveContext()
            val course = repository.getCourseById(expected.id)
            if (active == null || active.profile.id != scope.profileId || active.profile.uuid != scope.profileUuid ||
                active.semester?.id != scope.semesterId || course != expected || expected.semesterId != scope.semesterId
            ) null else active.semester
        }.getOrElse {
            recordOperationFailure()
            return
        }
        if (loaded == null) {
            recordOperationFailure(PROFILE_SCOPE_CHANGED_MESSAGE)
            return
        }
        _uiState.update {
            it.withSemesterWeeks(expected, loaded).copy(
                originalCourse = expected,
                newDay = expected.dayOfWeek,
                newStartNode = expected.startSection,
                newLocation = expected.location,
                capturedProfileId = scope.profileId,
                capturedProfileUuid = scope.profileUuid,
                capturedSemesterId = scope.semesterId,
            )
        }
    }

    /**
     * 重新计算冲突
     *
     * 检查当前选择的目标周次和时间，是否与现有的其他课程冲突。
     */
    private fun recalculateConflicts() {
        _uiState.update { it.withCurrentConflicts() }
    }

    /** 目标草稿失效时清除冲突及其待确认提示。 */
    private fun RescheduleUiState.withCurrentConflicts(): RescheduleUiState = copy(
        conflictInfo = conflictInfoFor(findRescheduleConflicts(this, allCourses, detectConflict)),
        conflictsChanged = conflictsChanged && hasValidRescheduleTarget(),
    )

    private fun conflictInfoFor(conflictingCourses: List<Course>): ConflictInfo {
        val conflictSlots = buildSet {
            conflictingCourses.forEach { course ->
                // 记录冲突课程的时间槽位，用于网格高亮。
                repeat(course.duration.coerceAtLeast(0)) { offset ->
                    add(course.dayOfWeek to (course.startSection + offset))
                }
            }
        }
        val hasConflict = conflictingCourses.isNotEmpty()
        val message = if (hasConflict) {
            val distinctCourses = conflictingCourses.distinctBy { it.name }
            val names = distinctCourses.joinToString("、") { course ->
                if (course.location.isNotBlank()) "《${course.name}》(${course.location})" else "《${course.name}》"
            }
            "与 $names 等 ${distinctCourses.size} 门课冲突"
        } else ""

        return ConflictInfo(
            hasConflict = hasConflict,
            message = message,
            conflictCourses = conflictingCourses,
            conflictSlots = conflictSlots,
        )
    }

    /**
     * 切换周次选择状态 (Step 1)
     *
     * 用户点击周次选择器时调用，用于选中或取消选中要调整的周次。
     *
     * @param week 点击的周次
     */
    fun toggleWeekSelection(week: Int) {
        _uiState.update { state ->
            if (state.availableWeeks.contains(week)) {
                val newSelection = state.selectedWeeks.toMutableSet()
                if (newSelection.contains(week)) {
                    newSelection.remove(week)
                } else {
                    newSelection.add(week)
                }
                state.copy(selectedWeeks = newSelection)
            } else {
                state
            }
        }
        recalculateConflicts()
    }

    /**
     * 初始化目标周次 (Step 2)
     *
     * 当进入第二步（选择时间地点）时调用。
     * 默认预填学期配置范围内的源周次，超出配置的历史源周次需要另选目标。
     * 同时也初始化新时间为原课程时间。
     */
    fun initTargetWeeks() {
        _uiState.update { it.withInitialRescheduleTarget() }
        recalculateConflicts()
    }

    /**
     * 切换目标周次选择状态
     *
     * 允许用户在第二步微调目标周次（例如：把第1周的课调到第2周）。
     */
    fun toggleTargetWeek(week: Int) {
        _uiState.update { state ->
            if (week !in 1..state.semesterWeekCount) return@update state
            val newTarget = state.targetWeeks.toMutableSet()
            if (newTarget.contains(week)) {
                newTarget.remove(week)
            } else {
                newTarget.add(week)
            }
            state.copy(targetWeeks = newTarget)
        }
        recalculateConflicts()
    }

    /**
     * 批量更新目标周次
     *
     * 用于周次选择弹窗确认后，一次性更新所有目标周次。
     */
    fun updateTargetWeeks(weeks: Set<Int>) {
        _uiState.update { it.copy(targetWeeks = rescheduleWeeksWithin(weeks, it.semesterWeekCount)) }
        recalculateConflicts()
    }

    /**
     * 切换全选状态
     * 如果已全选，则取消全选；否则全选。
     */
    fun toggleSelectAllWeeks() {
        _uiState.update { state ->
            if (state.selectedWeeks.containsAll(state.availableWeeks)) {
                state.copy(selectedWeeks = emptySet())
            } else {
                state.copy(selectedWeeks = state.availableWeeks)
            }
        }
        recalculateConflicts()
    }
    
    /**
     * 切换单周选择状态
     * 如果已选中所有单周且无其他周次，则取消选择；否则选中所有单周。
     */
    fun toggleSelectOddWeeks() {
         _uiState.update { state ->
             val odd = state.availableWeeks.filter { it % 2 != 0 }.toSet()
             if (state.selectedWeeks == odd) {
                 state.copy(selectedWeeks = emptySet())
             } else {
                 state.copy(selectedWeeks = odd)
             }
         }
         recalculateConflicts()
    }

    /**
     * 切换双周选择状态
     * 如果已选中所有双周且无其他周次，则取消选择；否则选中所有双周。
     */
    fun toggleSelectEvenWeeks() {
        _uiState.update { state ->
            val even = state.availableWeeks.filter { it % 2 == 0 }.toSet()
            if (state.selectedWeeks == even) {
                state.copy(selectedWeeks = emptySet())
            } else {
                state.copy(selectedWeeks = even)
            }
        }
        recalculateConflicts()
    }

    /**
     * 更新新的上课时间
     *
     * @param day 星期几 (1-7)
     * @param startNode 开始节次
     */
    fun updateNewTime(day: Int, startNode: Int) {
        _uiState.update {
            it.copy(newDay = day, newStartNode = startNode)
        }
        recalculateConflicts()
    }

    /**
     * 更新新的上课地点
     */
    fun updateNewLocation(location: String) {
        _uiState.update {
            it.copy(newLocation = location)
        }
    }

    /**
     * 更新调课备注
     */
    fun updateNote(note: String) {
        _uiState.update {
            it.copy(note = note)
        }
    }

    /**
     * 确认调课操作
     *
     * 核心逻辑：课程分裂 (Course Splitting)
     * 1. 将原课程的周次中，被选中的周次扣除，剩余的周次重新组合成若干条 [Course] 记录。
     * 2. 将被选中的周次映射到新的时间/地点，生成新的 [Course] 记录。
     * 3. 所有的记录（包括保留的旧周次和新生成的调课记录）都共享同一个 [originId]。
     *    - [originId] 用于后续的“撤销”操作，能将它们重新合并。
     *
     * @param approvedConflicts 确认按钮渲染时展示的冲突，存储层复核后才允许提交
     * @param onComplete 完成回调
     */
    internal fun confirmReschedule(approvedConflicts: Set<Course>, onComplete: () -> Unit) {
        val state = _uiState.value
        val original = state.originalCourse ?: return
        if (!state.hasValidRescheduleTarget() || state.saving) return
        if (!canConfirmReschedule(state)) {
            recordOperationFailure(CONFLICT_CHECK_UNAVAILABLE_MESSAGE)
            return
        }
        
        val generation = loadGeneration
        _uiState.update { it.copy(saving = true, operationError = null, conflictsChanged = false) }
        viewModelScope.launch {
            try {
                submitReschedule(state, original, generation, approvedConflicts, onComplete)
            } finally {
                if (loadGeneration == generation) _uiState.update { it.copy(saving = false) }
            }
        }
    }

    private suspend fun submitReschedule(
        state: RescheduleUiState,
        original: Course,
        generation: Long,
        approvedConflicts: Set<Course>,
        onComplete: () -> Unit,
    ) {
        fun fail(message: String = OPERATION_FAILED_MESSAGE) {
            if (loadGeneration == generation) recordOperationFailure(message)
        }
        val initialScope = runSuspendCatching { isCapturedScopeStillActive(state) }.getOrElse {
            fail(); return
        }
        if (state.scopeInvalidated || !initialScope) {
            // 保持面板，让用户明确看到旧作用域已经失效，而不是误以为已保存。
            fail(PROFILE_SCOPE_CHANGED_MESSAGE)
            return
        }
        val candidates = buildRescheduleCandidates(state, original)
        val capturedProfileId = state.capturedProfileId ?: run {
            fail(PROFILE_SCOPE_CHANGED_MESSAGE)
            return
        }
        val capturedUuid = state.capturedProfileUuid ?: run {
            fail(PROFILE_SCOPE_CHANGED_MESSAGE)
            return
        }
        if (loadGeneration != generation) return
        val saveResult = runSuspendCatching {
            repository.saveCourseEditIfScopeActive(
                profileId = capturedProfileId,
                profileUuid = capturedUuid,
                original = original,
                courses = candidates,
                approvedConflicts = approvedConflicts,
            )
        }.getOrElse { fail(); return }
        if (shouldCloseReschedulePanel(saveResult)) {
            runSuspendCatching { widgetUpdateRepository.triggerUpdate() }
            if (loadGeneration == generation) onComplete()
        } else if (saveResult is CourseRepository.ScopedEditResult.Rejected) {
            fail(saveResult.message)
        } else if (saveResult is CourseRepository.ScopedEditResult.ConflictsChanged && loadGeneration == generation) {
            _uiState.update { it.copy(conflictInfo = conflictInfoFor(saveResult.conflicts), conflictsChanged = true) }
        }
    }

    /** 所有未知异常统一映射为固定文案，避免把路径、凭据或底层信息写入 UI。 */
    private fun recordOperationFailure(message: String = OPERATION_FAILED_MESSAGE) {
        _uiState.update { state -> state.copy(operationError = message) }
    }

    /** 调课会话只能提交到打开面板时捕获的活动 Profile 与 Semester。 */
    private suspend fun isCapturedScopeStillActive(state: RescheduleUiState): Boolean {
        val profileId = state.capturedProfileId ?: return false
        val semesterId = state.capturedSemesterId ?: return false
        val activeContext = timetableProfileRepository.getActiveContext() ?: return false
        return activeContext.profile.id == profileId && activeContext.profile.uuid == state.capturedProfileUuid &&
            activeContext.semester?.id == semesterId
    }
    companion object {
        /** 当前学期尚未加载时的安全展示周数。 */
        private const val DEFAULT_SEMESTER_WEEK_COUNT = 20
        private const val OPERATION_FAILED_MESSAGE = "调课未能完成，请稍后重试"
        private const val CONFLICT_CHECK_UNAVAILABLE_MESSAGE = "课程冲突校验未完成，请稍后重试"
        private const val PROFILE_SCOPE_CHANGED_MESSAGE = "活动课表已变化，请返回后重试"
    }
}

/** 冲突预览与提交使用同一目标校验，源周次可能超出目标学期范围。 */
private fun RescheduleUiState.hasValidRescheduleTarget(): Boolean =
    selectedWeeks.isNotEmpty() && targetWeeks.size == selectedWeeks.size &&
        targetWeeks.all { it in 1..semesterWeekCount }

/** 仅对有完整目标的方案复用保存所用的课程候选。 */
internal fun findRescheduleConflicts(
    state: RescheduleUiState,
    courses: List<Course>,
    detectConflict: DetectConflictUseCase,
): List<Course> {
    val original = state.originalCourse ?: return emptyList()
    if (!state.hasValidRescheduleTarget()) return emptyList()
    val existing = courses.filter { it.id != original.id }
    return buildRescheduleCandidates(state, original).flatMap { detectConflict(it, existing) }.distinct()
}

/** 为目标已通过校验的调课方案生成保留片段及调课片段。 */
private fun buildRescheduleCandidates(state: RescheduleUiState, original: Course): List<Course> {
    val originId = original.originId.takeIf { it != 0L } ?: original.id
    // 可选网格采用课表上限，原课程中超出显示口径的旧周次仍作为未选周次保留。
    val remaining = convertToSegments(courseRescheduleWeeks(original) - state.selectedWeeks).map { (start, end, type) ->
        original.copy(id = 0L, startWeek = start, endWeek = end, weekType = type, originId = originId)
    }
    val moved = convertToSegments(state.targetWeeks).map { (start, end, type) ->
        original.copy(
            id = 0L,
            location = state.newLocation,
            dayOfWeek = state.newDay,
            startSection = state.newStartNode,
            startWeek = start,
            endWeek = end,
            weekType = type,
            isModified = true,
            note = state.note,
            originId = originId,
        )
    }
    return remaining + moved
}

/**
 * 将周次集合转换为最小的连续片段列表
 *
 * 算法目标：
 * 将离散的周次（如 {1, 2, 3, 5, 7}）合并为更紧凑的 [Course] 记录表示。
 * 优先合并为“全周”，其次尝试合并为“单周”或“双周”。
 *
 * @param weeks 周次集合
 * @return 包含 (开始周, 结束周, 周类型) 的三元组列表
 */
private fun convertToSegments(weeks: Set<Int>): List<Triple<Int, Int, Int>> {
    if (weeks.isEmpty()) return emptyList()
    val sorted = weeks.sorted()
    val segments = mutableListOf<Triple<Int, Int, Int>>()

    val pending = sorted.toMutableSet()
    while (pending.isNotEmpty()) {
        // pending 非空时 minOrNull 理论上不会为 null，这里仍做兜底避免异常状态下崩溃。
        val first = pending.minOrNull() ?: break

        // 尝试合并为全周 (1, 2, 3...)
        var endAll = first
        while (pending.contains(endAll + 1)) {
            endAll++
        }
        val countAll = endAll - first + 1

        // 尝试合并为单/双周 (1, 3, 5...)
        var endParity = first
        val step = 2
        while (pending.contains(endParity + step)) {
            endParity += step
        }
        val countParity = (endParity - first) / 2 + 1

        // 贪心策略：谁覆盖的周数更多选谁
        // 如果全周和单双周覆盖数量相同（例如只有1周），优先选全周
        if (countAll >= countParity) {
            // 使用全周
            segments.add(Triple(first, endAll, Course.WEEK_TYPE_ALL))
            for (i in first..endAll) pending.remove(i)
        } else {
            // 使用单/双周
            val type = if (first % 2 != 0) Course.WEEK_TYPE_ODD else Course.WEEK_TYPE_EVEN
            segments.add(Triple(first, endParity, type))
            var k = first
            while (k <= endParity) {
                pending.remove(k)
                k += 2
            }
        }
    }
    return segments.sortedBy { it.first }
}

/** 按课表原始周次规则计算可选周次，预览与已核验状态共用此规则。 */
private fun courseRescheduleWeeks(course: Course, bounds: IntRange = course.startWeek..course.endWeek): Set<Int> =
    (maxOf(course.startWeek, bounds.first)..minOf(course.endWeek, bounds.last)).filterTo(mutableSetOf()) { week ->
        when (course.weekType) {
            Course.WEEK_TYPE_ODD -> week % 2 != 0
            Course.WEEK_TYPE_EVEN -> week % 2 == 0
            else -> true
        }
    }

/** 预热及已校验状态使用相同的源周数和可选范围，目标仍受学期配置周数限制。 */
internal fun RescheduleUiState.withSemesterWeeks(course: Course, semester: Semester): RescheduleUiState {
    val sourceLimit = semester.effectiveTeachingWeekCount(listOf(course))
    val eligible = courseRescheduleWeeks(course, 1..sourceLimit)
    return copy(
        semesterWeekCount = semester.weekCount,
        sourceWeekCount = sourceLimit,
        availableWeeks = eligible,
        selectedWeeks = selectedWeeks.intersect(eligible),
        targetWeeks = rescheduleWeeksWithin(targetWeeks, semester.weekCount),
    )
}

/** 用活动学期快照首帧绘制选周网格，由真实加载授予编辑所需的课程及课表范围。 */
internal fun courseReschedulePreview(course: Course, semester: Semester): RescheduleUiState =
    RescheduleUiState().withSemesterWeeks(course, semester)

/** 默认保留源周次中合法的目标，以及原课程的星期和起始节次。 */
internal fun RescheduleUiState.withInitialRescheduleTarget(): RescheduleUiState = copy(
    targetWeeks = rescheduleWeeksWithin(selectedWeeks, semesterWeekCount),
    newDay = originalCourse?.dayOfWeek ?: 1,
    newStartNode = originalCourse?.startSection ?: 1,
)

/** 只保留目标网格能够选择的周次。 */
private fun rescheduleWeeksWithin(weeks: Set<Int>, weekCount: Int): Set<Int> =
    weeks.filterTo(mutableSetOf()) { it in 1..weekCount }

/** 调课面板只能在原子保存明确成功后关闭。 */
internal fun shouldCloseReschedulePanel(result: CourseRepository.ScopedEditResult): Boolean =
    result is CourseRepository.ScopedEditResult.Saved

/** 课程列表加载失败或尚未完成时禁止提交，避免绕过冲突校验。 */
internal fun canConfirmReschedule(state: RescheduleUiState): Boolean =
    state.conflictDataReady && !state.scopeInvalidated && !state.saving

/**
 * 调课界面 UI 状态
 *
 * @property originalCourse 原始课程对象（被调整的课程）
 * @property availableWeeks 该课程所有可用的周次集合
 * @property selectedWeeks 当前选中的要移除（调走）的周次集合
 * @property targetWeeks 调课后的目标周次集合（默认等于 selectedWeeks，除非用户单独修改）
 * @property newDay 新的星期几 (1-7)
 * @property newStartNode 新的开始节次
 * @property newLocation 新的上课地点
 * @property note 备注信息
 * @property conflictWeeks 与其他课程存在时间冲突的周次集合
 */
data class RescheduleUiState(
    /** 学期配置的周数，用于目标网格及目标范围校验。 */
    val semesterWeekCount: Int = 20,
    val originalCourse: Course? = null,
    val availableWeeks: Set<Int> = emptySet(),
    val selectedWeeks: Set<Int> = emptySet(),
    val targetWeeks: Set<Int> = emptySet(),
    val newDay: Int = 1,
    val newStartNode: Int = 1,
    val newLocation: String = "",
    val note: String = "",
    /** 打开调课面板时冻结的作用域，切换课表后本次编辑必须失效。 */
    val capturedProfileId: Long? = null,
    val capturedProfileUuid: String? = null,
    val capturedSemesterId: Long? = null,
    val scopeInvalidated: Boolean = false,
    /** 当前活动学期课程已完整加载，可安全执行冲突校验。 */
    val conflictDataReady: Boolean = false,
    /** 保存或加载失败时留在当前面板展示的脱敏提示。 */
    val operationError: String? = null,
    /** 提交前发现其它冲突课程发生变化，先展示更新后的确认内容。 */
    val conflictsChanged: Boolean = false,
    val saving: Boolean = false,
    val conflictInfo: ConflictInfo = ConflictInfo(),
    /** 源课程的有效教学周数，用于第一步网格，覆盖仍受支持的历史周次。 */
    val sourceWeekCount: Int = semesterWeekCount,
)

data class ConflictInfo(
    val hasConflict: Boolean = false,
    val message: String = "",
    val conflictCourses: List<Course> = emptyList(),
    val conflictSlots: Set<Pair<Int, Int>> = emptySet() // (Day, Node)
)
