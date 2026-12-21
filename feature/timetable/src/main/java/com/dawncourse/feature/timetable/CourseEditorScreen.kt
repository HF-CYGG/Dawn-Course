package com.dawncourse.feature.timetable

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.components.DawnWeekMatrixSelector
import com.dawncourse.core.ui.components.dawnModalDismissGesture
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.ui.util.CourseColorUtils
import kotlin.math.floor

/** 课程或简称加载失败后，保留同一个编辑入口与同色顶栏供用户重试。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseEditorLoading(loadFailed: Boolean, onRetry: () -> Unit, onBack: () -> Unit) {
    val surfaces = rememberDawnSurfacePalette()
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.timetable_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.pageBackground,
                ),
            )
        },
        containerColor = surfaces.pageBackground,
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentAlignment = Alignment.Center,
        ) {
            if (loadFailed) {
                Column(
                    Modifier.padding(DawnDesignTokens.ScreenHorizontalPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.course_v2_editor_load_failed), textAlign = TextAlign.Center)
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.course_v2_editor_retry_load)) }
                    TextButton(onClick = onBack) { Text(stringResource(R.string.timetable_back)) }
                }
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

/**
 * 课程编辑/添加界面
 *
 * 提供课程信息的输入表单，包括基本信息、上课时间、周次和颜色。
 *
 * @param course 要编辑的课程对象，若为 null 则表示添加新课程
 * @param onBackClick 返回按钮点击回调
 * @param onSaveClick 保存按钮点击回调，传入编辑后的 Course 对象
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseEditorScreen(
    course: Course? = null,
    currentSemesterId: Long = 0L,
    currentSemesterWeekCount: Int = 20,
    hasValidSemester: Boolean = false,
    onBackClick: () -> Unit,
    onSaveClick: (List<Course>, String?) -> Unit,
    quickAdd: TimetableQuickAdd? = null,
    conflictPrompt: String? = null,
    onConflictAccepted: () -> Unit = {},
    onConflictDismissed: () -> Unit = {},
    initialShortName: String = "",
    saving: Boolean = false,
    shortNameRetryRequired: Boolean = false,
    onRetryShortName: () -> Unit = {},
) {
    var name by remember(course) { mutableStateOf(course?.name ?: "") }
    var location by remember(course) { mutableStateOf(course?.location ?: "") }
    var teacher by remember(course) { mutableStateOf(course?.teacher ?: "") }
    var shortName by rememberSaveable(course?.id, initialShortName) { mutableStateOf(initialShortName) }
    BackHandler(enabled = saving) {}

    val settings = LocalAppSettings.current
    val defaultDuration = settings.defaultCourseDuration
    val totalWeeks = currentSemesterWeekCount.coerceAtLeast(1)
    val targetSemesterId = course?.semesterId ?: currentSemesterId

    // 初始状态：如果是在编辑现有课程，则加载其时间段；如果是新建，则创建默认时间段
    val initialSlot = remember(course, defaultDuration, totalWeeks, quickAdd) {
        val startWeek = course?.startWeek ?: 1
        val endWeek = course?.endWeek ?: totalWeeks
        val weekType = course?.weekType ?: Course.WEEK_TYPE_ALL
        TimeSlotState(
            id = 0L,
            dayOfWeek = course?.dayOfWeek ?: quickAdd?.date?.dayOfWeek?.value ?: 1,
            startSection = course?.startSection ?: quickAdd?.section ?: 1,
            duration = course?.duration ?: quickAdd?.let { 1 } ?: defaultDuration,
            selectedWeeks = if (course == null && quickAdd != null && quickAdd.week in 1..totalWeeks) {
                setOf(quickAdd.week)
            } else buildWeeksFromRange(startWeek, endWeek, weekType)
        )
    }
    // 本次草稿的时段 ID 单调分配，删除后不复用正在被手势引用的 ID。
    var timeSlots by remember(initialSlot) { mutableStateOf(listOf(initialSlot)) }
    var nextSlotId by remember(initialSlot) { mutableLongStateOf(1L) }

    val initialColor = remember(course) {
        course?.color?.takeIf { it.isNotBlank() } ?: CourseColorUtils.generateColor(course?.name ?: "", course?.teacher)
    }
    var selectedColor by remember(course) { mutableStateOf(initialColor) }
    var isColorLocked by remember(course) { mutableStateOf(course?.color?.isNotBlank() == true) }

    val focusManager = LocalFocusManager.current
    val surfaces = rememberDawnSurfacePalette()
    val hasNonEmptyWeeks = timeSlots.isNotEmpty() && timeSlots.all { it.selectedWeeks.isNotEmpty() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val windowInfo = LocalWindowInfo.current
    val hostView = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    if (conflictPrompt != null) {
        DawnConfirmDialog(
            onDismissRequest = onConflictDismissed,
            title = stringResource(R.string.course_editor_time_conflict),
            message = conflictPrompt,
            onConfirm = onConflictAccepted,
            confirmText = stringResource(R.string.course_editor_save_anyway),
            cancelText = stringResource(R.string.course_editor_return_to_edit),
            // 保存移交给 ViewModel 后，配置切换期间仍可完成。
            closeOnAction = false,
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .dawnModalDismissGesture(enabled = !saving && conflictPrompt == null) {
                                if (!windowInfo.isWindowFocused || saving || conflictPrompt != null) {
                                    return@dawnModalDismissGesture
                                }
                                // 与系统返回一致，键盘可见时本次松手只收键盘并保留草稿。
                                val imeVisible = ViewCompat.getRootWindowInsets(hostView)
                                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                                if (imeVisible) keyboard?.hide() else onBackClick()
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            stringResource(if (course == null) R.string.timetable_add_course else R.string.course_editor_edit_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick, enabled = !saving) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.timetable_back))
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            if (shortNameRetryRequired) {
                                onRetryShortName()
                                return@Button
                            }
                            val coursesToSave = timeSlots.flatMapIndexed { slotIndex, slot ->
                                val segments = convertWeeksToSegments(slot.selectedWeeks)
                                segments.mapIndexed { segmentIndex, segment ->
                                    Course(
                                        id = if (course != null && slotIndex == 0 && segmentIndex == 0) course.id else 0L,
                                        semesterId = targetSemesterId,
                                        name = name.trim(),
                                        location = location.trim(),
                                        teacher = teacher.trim(),
                                        dayOfWeek = slot.dayOfWeek,
                                        startSection = slot.startSection,
                                        duration = slot.duration,
                                        startWeek = segment.startWeek,
                                        endWeek = segment.endWeek,
                                        weekType = segment.weekType,
                                        color = selectedColor
                                    )
                                }
                            }
                            if (coursesToSave.isEmpty()) return@Button
                            onSaveClick(coursesToSave, shortName.takeIf { course != null })
                        },
                        enabled = canSubmitCourseEditor(
                            name,
                            hasValidSemester,
                            saving,
                            shortNameRetryRequired,
                            hasNonEmptyWeeks = hasNonEmptyWeeks,
                        ),
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        if (saving) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(stringResource(
                            if (shortNameRetryRequired) R.string.course_v2_retry_short_name else R.string.course_v2_save,
                        ))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.pageBackground,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = surfaces.pageBackground,
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                if (shortNameRetryRequired) {
                    Text(
                        text = stringResource(R.string.course_v2_short_name_partial_save),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    return@Column
                }
                if (!hasValidSemester) {
                    Text(
                        text = stringResource(R.string.course_editor_choose_semester_first),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                BasicInfoSection(
                    name = name,
                    onNameChange = { newName ->
                        name = newName
                        if (!isColorLocked) {
                            selectedColor = CourseColorUtils.generateColor(newName, teacher)
                        }
                    },
                    location = location,
                    onLocationChange = { location = it },
                    teacher = teacher,
                    onTeacherChange = { teacher = it },
                    shortName = shortName.takeIf { course != null },
                    onShortNameChange = { shortName = it },
                    shortNameEnabled = !saving,
                    onDone = { focusManager.clearFocus() },
                )
                ColorSection(
                    selectedColor = selectedColor,
                    isColorLocked = isColorLocked,
                    onColorSelected = {
                        selectedColor = it
                        isColorLocked = true
                    },
                    onAutoColor = {
                        isColorLocked = false
                        selectedColor = CourseColorUtils.generateColor(name, teacher)
                    },
                )

                // 草稿重建时销毁旧手势。草稿内按 ID 修改最新状态，增删不会改写回调指向。
                key(initialSlot) {
                    TimeSlotSection(
                        timeSlots = timeSlots,
                        totalWeeks = totalWeeks,
                        allowMultiple = course == null,
                        readSlot = { id -> timeSlots.firstOrNull { it.id == id } },
                        onEditSlot = { id, edit ->
                            timeSlots = timeSlots.map { if (it.id == id) edit(it) else it }
                        },
                        onRemoveSlot = { id ->
                            if (timeSlots.size > 1) timeSlots = timeSlots.filterNot { it.id == id }
                        },
                        onAddSlot = {
                            val slot = TimeSlotState(nextSlotId, 1, 1, defaultDuration, (1..totalWeeks).toSet())
                            nextSlotId++
                            timeSlots = timeSlots + slot
                        },
                    )
                }
            }
        }
    }
}

/** 普通课程提交需要有效学期及非空周次时段。简称重试由仓储按 Room 回执独立复核。 */
internal fun canSubmitCourseEditor(
    name: String,
    hasValidSemester: Boolean,
    saving: Boolean,
    shortNameRetryRequired: Boolean,
    hasNonEmptyWeeks: Boolean = true,
): Boolean = !saving && (shortNameRetryRequired || name.isNotBlank() && hasValidSemester && hasNonEmptyWeeks)

/** ID 仅用于编辑草稿，在列表增删时跟随时段本身。 */
private data class TimeSlotState(
    val id: Long,
    val dayOfWeek: Int,
    val startSection: Int,
    val duration: Int,
    val selectedWeeks: Set<Int>
)

/** 记录时段卡片的退场快照与可见性状态，避免删除瞬间留下空白慢缩。 */
private class SlotTransitionEntry(
    val id: Long,
    snapshot: TimeSlotState,
    index: Int,
    val visibility: MutableTransitionState<Boolean>,
) {
    var snapshot by mutableStateOf(snapshot)
    var lastIndex by mutableStateOf(index)
}

/** 单层时段卡，内部以细分割线区分周次和节次。 */
@Composable
private fun TimeSlotSection(
    timeSlots: List<TimeSlotState>,
    totalWeeks: Int,
    allowMultiple: Boolean,
    readSlot: (Long) -> TimeSlotState?,
    onEditSlot: (Long, (TimeSlotState) -> TimeSlotState) -> Unit,
    onRemoveSlot: (Long) -> Unit,
    onAddSlot: () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val activeById = remember(timeSlots) { timeSlots.associateBy { it.id } }
    val activeIndexById = remember(timeSlots) { timeSlots.mapIndexed { index, slot -> slot.id to index }.toMap() }
    val entries = remember {
        mutableStateListOf<SlotTransitionEntry>().apply {
            timeSlots.forEachIndexed { index, slot ->
                add(SlotTransitionEntry(slot.id, slot, index, MutableTransitionState(true)))
            }
        }
    }
    LaunchedEffect(timeSlots) {
        val currentIds = activeById.keys
        timeSlots.forEachIndexed { index, slot ->
            val existing = entries.firstOrNull { it.id == slot.id }
            if (existing != null) {
                existing.snapshot = slot
                existing.lastIndex = index
                existing.visibility.targetState = true
            } else {
                entries.add(
                    SlotTransitionEntry(
                        id = slot.id,
                        snapshot = slot,
                        index = index,
                        visibility = MutableTransitionState(false).apply { targetState = true },
                    ),
                )
            }
        }
        entries.forEach { entry ->
            if (entry.id !in currentIds) {
                entry.visibility.targetState = false
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        entries.forEach { entry ->
            key(entry.id) {
                val liveSlot = activeById[entry.id]
                val isActive = liveSlot != null
                val displaySlot = liveSlot ?: entry.snapshot
                val displayIndex = activeIndexById[entry.id] ?: entry.lastIndex
                if (liveSlot != null) {
                    SideEffect {
                        entry.snapshot = liveSlot
                        entry.lastIndex = displayIndex
                    }
                }
                LaunchedEffect(entry.visibility.isIdle, entry.visibility.currentState, isActive) {
                    if (!isActive && entry.visibility.isIdle && !entry.visibility.currentState) {
                        entries.remove(entry)
                    }
                }
                val enterTransition = if (reducedMotion) {
                    DawnMotionTokens.cardExpandEnter(true)
                } else {
                    DawnMotionTokens.cardExpandEnter(false) + fadeIn(DawnMotionTokens.quickFloatTween(false))
                }
                val exitTransition = if (reducedMotion) {
                    DawnMotionTokens.cardExpandExit(true)
                } else {
                    DawnMotionTokens.cardExpandExit(false) + fadeOut(DawnMotionTokens.quickFloatTween(false))
                }
                AnimatedVisibility(
                    visibleState = entry.visibility,
                    enter = enterTransition,
                    exit = exitTransition,
                ) {
                    // 将卡片间距放入展开容器内，收起时连同留白一起平滑归零。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 20.dp)
                            .then(if (isActive) Modifier else Modifier.semantics { hideFromAccessibility() }),
                    ) {
                        DawnSectionCard(
                            title = if (allowMultiple) stringResource(R.string.course_editor_slot_number, displayIndex + 1)
                            else stringResource(R.string.course_editor_slot),
                            trailing = if (allowMultiple && (timeSlots.size > 1 || !isActive)) {
                                {
                                    IconButton(
                                        enabled = isActive && timeSlots.size > 1,
                                        onClick = { if (isActive) onRemoveSlot(entry.id) },
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = stringResource(R.string.course_editor_remove_slot),
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            } else null,
                        ) {
                            WeekSection(
                                selectedWeeks = displaySlot.selectedWeeks,
                                totalWeeks = totalWeeks,
                                onWeeksChange = { weeks ->
                                    if (isActive) onEditSlot(entry.id) { it.copy(selectedWeeks = weeks) }
                                },
                            )
                            HorizontalDivider(color = rememberDawnSettingsSurfacePalette().divider)
                            TimeSection(
                                slot = displaySlot,
                                readSlot = { if (isActive) readSlot(entry.id) else null },
                                onSelectionChange = { day, start, duration ->
                                    if (isActive) {
                                        onEditSlot(entry.id) { it.copy(dayOfWeek = day, startSection = start, duration = duration) }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (allowMultiple) {
            FilledTonalButton(onClick = onAddSlot, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.course_editor_add_slot))
            }
        }
    }
}

/** 基本信息按整行展示，保留编辑入口已有的简称写入范围。 */
@Composable
private fun BasicInfoSection(
    name: String,
    onNameChange: (String) -> Unit,
    location: String,
    onLocationChange: (String) -> Unit,
    teacher: String,
    onTeacherChange: (String) -> Unit,
    shortName: String?,
    onShortNameChange: (String) -> Unit,
    shortNameEnabled: Boolean,
    onDone: () -> Unit,
) {
    val shortNameFocus = remember { FocusRequester() }
    val locationFocus = remember { FocusRequester() }
    val teacherFocus = remember { FocusRequester() }
    DawnSectionCard(title = stringResource(R.string.course_editor_basic_info), icon = Icons.Default.Edit) {
        Column {
            EditorTextRow(name, onNameChange, stringResource(R.string.course_editor_name),
                stringResource(R.string.course_editor_name_example), clearable = true,
                capitalization = KeyboardCapitalization.Sentences,
                nextFocus = if (shortName != null && shortNameEnabled) shortNameFocus else locationFocus)
            HorizontalDivider(thickness = DawnDesignTokens.ListHairline, color = rememberDawnSettingsSurfacePalette().divider)
            if (shortName != null) {
                EditorTextRow(shortName, onShortNameChange, stringResource(R.string.course_v2_short_name_optional),
                    stringResource(R.string.course_v2_short_help), enabled = shortNameEnabled,
                    focusRequester = shortNameFocus, nextFocus = locationFocus)
                HorizontalDivider(thickness = DawnDesignTokens.ListHairline, color = rememberDawnSettingsSurfacePalette().divider)
            }
            EditorTextRow(location, onLocationChange, stringResource(R.string.course_editor_location),
                stringResource(R.string.course_editor_location_example), singleLine = false,
                focusRequester = locationFocus, nextFocus = teacherFocus)
            HorizontalDivider(thickness = DawnDesignTokens.ListHairline, color = rememberDawnSettingsSurfacePalette().divider)
            EditorTextRow(teacher, onTeacherChange, stringResource(R.string.course_editor_teacher),
                stringResource(R.string.course_editor_optional), focusRequester = teacherFocus,
                imeAction = ImeAction.Done, onDone = onDone)
        }
    }
}

@Composable
private fun EditorTextRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    enabled: Boolean = true,
    clearable: Boolean = false,
    singleLine: Boolean = true,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    focusRequester: FocusRequester? = null,
    nextFocus: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .semantics { contentDescription = label },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 3,
                keyboardOptions = KeyboardOptions(imeAction = imeAction, capitalization = capitalization),
                keyboardActions = KeyboardActions(
                    onNext = { nextFocus?.requestFocus() },
                    onDone = { onDone() },
                ),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                },
            )
        }
        if (clearable && value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }) {
                Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.timetable_clear))
            }
        }
    }
}

/** 节次摘要和网格共用同一边界。 */
@Composable
private fun TimeSection(
    slot: TimeSlotState,
    readSlot: () -> TimeSlotState?,
    onSelectionChange: (day: Int, start: Int, duration: Int) -> Unit,
) {
    val maxDailySections = LocalAppSettings.current.maxDailySections.coerceAtLeast(1)
    val selection = resolveGridSelection(slot.dayOfWeek, slot.startSection, slot.duration, maxDailySections)
    val weekdays = stringArrayResource(R.array.timetable_weekdays)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.course_editor_time),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val weekday = weekdays.getOrNull(selection.day - 1).orEmpty()
            val timeLabel = if (selection.duration == 1) {
                stringResource(R.string.course_editor_grid_cell, weekday, selection.start)
            } else {
                stringResource(R.string.course_editor_grid_range, weekday, selection.start, selection.end)
            }
            Text(
                text = timeLabel,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            )
            DawnStatusPill(
                text = stringResource(R.string.course_editor_grid_duration, selection.duration),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        CourseTimeGrid(
            selectedDay = slot.dayOfWeek,
            startNode = slot.startSection,
            duration = slot.duration,
            maxDailySections = maxDailySections,
            conflictSlots = emptySet(),
            onSelectionChange = onSelectionChange,
            originalDay = -1,
            originalStartNode = -1,
            readSlot = readSlot,
        )
    }
}

/** 周次摘要沿用原归并算法，单格与快捷操作复用共享矩阵。 */
@Composable
private fun WeekSection(selectedWeeks: Set<Int>, totalWeeks: Int, onWeeksChange: (Set<Int>) -> Unit) {
    val summary = formatWeekSummary(selectedWeeks)
    val scheme = MaterialTheme.colorScheme
    val needsWeeks = selectedWeeks.isEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.course_editor_weeks),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = summary,
            style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            color = if (needsWeeks) scheme.onErrorContainer else scheme.onPrimaryContainer,
            modifier = Modifier
                .semantics { if (needsWeeks) liveRegion = LiveRegionMode.Polite }
                .background(
                    if (needsWeeks) scheme.errorContainer else scheme.primaryContainer,
                    RoundedCornerShape(DawnDesignTokens.RadiusSmall),
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        DawnWeekMatrixSelector(totalWeeks, selectedWeeks, onWeeksChange)
    }
}

/** 预设色按当前主题派生预览，保存继续使用原颜色值。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSection(selectedColor: String, isColorLocked: Boolean, onColorSelected: (String) -> Unit, onAutoColor: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.background.luminance() < 0.5f
    DawnSectionCard(title = stringResource(R.string.course_editor_color)) {
        TextButton(onClick = onAutoColor, enabled = isColorLocked) {
            Text(stringResource(R.string.course_editor_auto_color))
        }
        // 自定义色占用第十二位置，避免改变共享预设和自动配色散列。
        val presets = CourseColorUtils.getPresetColors()
        val extra = if (presets.none { it.equals(selectedColor, ignoreCase = true) } && isColorLocked) selectedColor else "#D5DFE8"
        val colors = presets + extra
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val scrollState = rememberScrollState()
            val density = LocalDensity.current
            val gridWidth = maxWidth.coerceAtLeast(288.dp).coerceAtMost(480.dp)
            val selectedIndex = colors.indexOfFirst { it.equals(selectedColor, ignoreCase = true) }
            LaunchedEffect(selectedIndex, maxWidth, gridWidth) {
                if (selectedIndex >= 0) {
                    val cellWidth = with(density) { 48.dp.toPx() }
                    val availableWidth = with(density) { maxWidth.toPx() }
                    val contentWidth = with(density) { gridWidth.toPx() }
                    val gap = (contentWidth - cellWidth * 6) / 7
                    val start = gap + (selectedIndex % 6) * (cellWidth + gap)
                    val end = start + cellWidth
                    val current = scrollState.value.toFloat()
                    val target = when {
                        start < current -> start
                        end > current + availableWidth -> end - availableWidth
                        else -> current
                    }
                    scrollState.scrollTo(target.toInt().coerceIn(0, scrollState.maxValue))
                }
            }
            Column(Modifier.horizontalScroll(scrollState)) {
                Column(Modifier.width(gridWidth)) {
                    colors.chunked(6).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            row.forEach { colorHex ->
                                key(colorHex) {
                                    val isSelected = selectedColor.equals(colorHex, ignoreCase = true)
                                    val interaction = remember { MutableInteractionSource() }
                                    val palette = remember(colorHex, darkTheme) {
                                        CourseColorUtils.resolveCardPalette(CourseColorUtils.parseColor(colorHex), darkTheme)
                                    }
                                    Box(
                                        modifier = Modifier.size(48.dp)
                                            .clip(CircleShape)
                                            .selectable(
                                                selected = isSelected,
                                                interactionSource = interaction,
                                                indication = ripple(),
                                                role = Role.RadioButton,
                                                onClick = { onColorSelected(colorHex) },
                                            )
                                            .semantics { contentDescription = colorHex },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isSelected) {
                                            Box(Modifier.size(44.dp).border(2.dp, palette.accent, CircleShape))
                                        }
                                        Box(
                                            modifier = Modifier.size(36.dp).background(palette.container, CircleShape)
                                                .border(0.75.dp, palette.border, CircleShape),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CourseColorSelectionMark(
                                                selected = isSelected,
                                                color = palette.content,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 色位勾选动画独立于网格布局作用域，保持原有主题色与显隐行为。 */
@Composable
private fun CourseColorSelectionMark(selected: Boolean, color: Color) {
    val controlMotion = DawnMotionTokens.cardMicroFadeTransform(LocalReducedMotion.current)
    AnimatedVisibility(
        visible = selected,
        enter = controlMotion.targetContentEnter,
        exit = controlMotion.initialContentExit,
    ) {
        Icon(
            imageVector = Icons.Default.Check,
            contentDescription = stringResource(R.string.timetable_selected),
            tint = color,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 保持调课入口的参数和原时间、冲突标记契约。 */
@Composable
fun TimeGridSelector(
    selectedDay: Int,
    startNode: Int,
    duration: Int,
    maxDailySections: Int,
    conflictSlots: Set<Pair<Int, Int>> = emptySet(),
    onSelectionChange: (day: Int, start: Int, duration: Int) -> Unit,
    originalDay: Int = -1,
    originalStartNode: Int = -1
) {
    CourseTimeGrid(
        selectedDay, startNode, duration, maxDailySections, conflictSlots,
        onSelectionChange, originalDay, originalStartNode,
    )
}

/** 网格的单个连续选区。 */
private data class GridSelection(val day: Int, val start: Int, val duration: Int) {
    /** 连堂最后一节。 */
    val end: Int get() = start + duration - 1
}

/** 节次和连堂长度约束在当前网格内。 */
private fun resolveGridSelection(day: Int, start: Int, duration: Int, maxSections: Int): GridSelection {
    val resolvedStart = start.coerceIn(1, maxSections)
    return GridSelection(day, resolvedStart, duration.coerceIn(1, maxSections - resolvedStart + 1))
}

/** 换列重选，点选末尾之外时扩选，点回范围内时重选为一节。 */
private fun GridSelection.tap(day: Int, node: Int): GridSelection =
    if (day == this.day && node > end) {
        GridSelection(day, start, node - start + 1)
    } else {
        GridSelection(day, node, 1)
    }

/** 调课的上游状态经 Flow 回传，保留同一帧已经发出的最新定位。 */
private class GridGestureDraft {
    var submitted: GridSelection? = null
}

/** 编辑器同步读取当前草稿，调课同步使用已提交的星期与起始节。 */
@Composable
private fun CourseTimeGrid(
    selectedDay: Int,
    startNode: Int,
    duration: Int,
    maxDailySections: Int,
    conflictSlots: Set<Pair<Int, Int>>,
    onSelectionChange: (day: Int, start: Int, duration: Int) -> Unit,
    originalDay: Int,
    originalStartNode: Int,
    readSlot: (() -> TimeSlotState?)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val haptic = LocalHapticFeedback.current
    val feedback = LocalDawnFeedback.current
    val blockedMessage = stringResource(R.string.course_editor_original_time_blocked)
    val safeMaxSections = maxDailySections.coerceAtLeast(1)
    val rowHeight = 36.dp
    val rowHeightPx = with(LocalDensity.current) { rowHeight.toPx() }
    val weekdays = stringArrayResource(R.array.timetable_weekdays)
    val selection = resolveGridSelection(selectedDay, startNode, duration, safeMaxSections)
    val resolvedStartNode = selection.start
    val resolvedDuration = selection.duration
    // 调课提交沿用原课程的连堂长度，候选起始节须为整段留出空间。
    val originalDuration = duration.coerceAtLeast(1).takeIf { originalDay in 1..7 && originalStartNode > 0 }
    val lastSelectableStart = safeMaxSections - (originalDuration ?: 1) + 1

    fun isOriginalCell(day: Int, node: Int): Boolean =
        originalDuration != null && day == originalDay &&
            node >= originalStartNode && node - originalStartNode < originalDuration

    fun canSelectStart(day: Int, node: Int): Boolean =
        day in 1..7 && node in 1..lastSelectableStart && !isOriginalCell(day, node)

    // 状态重组不重启手势协程。下一事件读到最新选区、回调与草稿读取入口。
    val latestDay by rememberUpdatedState(selectedDay)
    val latestStart by rememberUpdatedState(resolvedStartNode)
    val latestDuration by rememberUpdatedState(resolvedDuration)
    val latestCallback by rememberUpdatedState(onSelectionChange)
    val latestReadSlot by rememberUpdatedState(readSlot)
    val draft = remember(selection, safeMaxSections, originalDay, originalStartNode) { GridGestureDraft() }

    LaunchedEffect(safeMaxSections, selectedDay, startNode, duration) {
        val reader = latestReadSlot
        val raw = if (reader == null) GridSelection(selectedDay, startNode, duration) else {
            val slot = reader() ?: return@LaunchedEffect
            GridSelection(slot.dayOfWeek, slot.startSection, slot.duration)
        }
        val bounded = resolveGridSelection(raw.day, raw.start, raw.duration, safeMaxSections)
        if (bounded != raw && canSelectStart(bounded.day, bounded.start)) {
            latestCallback(bounded.day, bounded.start, bounded.duration)
        }
    }

    /** 快速输入发生于重组前时，编辑器也可用时段 ID 同步读到更新。 */
    fun currentSelection(): GridSelection? {
        val reader = latestReadSlot
        if (reader != null) {
            val slot = reader() ?: return null
            return resolveGridSelection(slot.dayOfWeek, slot.startSection, slot.duration, safeMaxSections)
        }
        return draft.submitted ?: GridSelection(latestDay, latestStart, latestDuration)
    }

    /** 调课调用方拥有固定连堂长度；仍透传选择器原有的起止节回调。 */
    fun updateSelection(current: GridSelection, next: GridSelection) {
        if (next == current || !canSelectStart(next.day, next.start)) return
        if (latestReadSlot == null) {
            draft.submitted = resolveGridSelection(next.day, next.start, duration, safeMaxSections)
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        latestCallback(next.day, next.start, next.duration)
    }

    Column(
        modifier = Modifier.fillMaxWidth()
            .focusGroup()
            .background(surfaces.cardMutedBackground, RoundedCornerShape(DawnDesignTokens.RadiusMedium))
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Row {
            Spacer(Modifier.width(28.dp))
            weekdays.forEachIndexed { index, weekday ->
                Text(
                    text = weekday,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    fontWeight = if (index + 1 == selectedDay) FontWeight.Bold else FontWeight.Normal,
                    color = if (index + 1 == selectedDay) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        for (node in 1..safeMaxSections) {
            Row(modifier = Modifier.height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = node.toString(),
                    modifier = Modifier.width(28.dp),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    textAlign = TextAlign.Center,
                    color = scheme.onSurfaceVariant,
                )
                for (day in 1..7) {
                    val isOriginalSlot = isOriginalCell(day, node)
                    GridCell(
                        selection = selection,
                        day = day,
                        node = node,
                        weekday = weekdays[day - 1],
                        isOriginalSlot = isOriginalSlot,
                        isSelectable = canSelectStart(day, node),
                        canDrag = originalDuration == null && canSelectStart(day, node),
                        isConflict = (day to node) in conflictSlots,
                        rowHeightPx = rowHeightPx,
                        maxSections = safeMaxSections,
                        modifier = Modifier.weight(1f),
                        divider = surfaces.divider,
                        onTap = {
                            if (isOriginalSlot) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                feedback?.showToast(blockedMessage, FeedbackKind.WARNING)
                            } else {
                                currentSelection()?.let { current ->
                                    // 当前在原时段时，点击合法格直接重选，避免从原起点扩选。
                                    val next = if (originalDuration != null) GridSelection(day, node, originalDuration)
                                        else current.tap(day, node)
                                    updateSelection(current, next)
                                }
                            }
                        },
                        onDragTo = { targetNode ->
                            currentSelection()?.let { current ->
                                val start = minOf(node, targetNode)
                                val next = GridSelection(day, start, maxOf(node, targetNode) - start + 1)
                                updateSelection(current, next)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 格子自身即为拖动锚点，手势取消后无需清理跨格共享状态。 */
@Composable
private fun GridCell(
    selection: GridSelection,
    day: Int,
    node: Int,
    weekday: String,
    isOriginalSlot: Boolean,
    isSelectable: Boolean,
    canDrag: Boolean,
    isConflict: Boolean,
    rowHeightPx: Float,
    maxSections: Int,
    modifier: Modifier,
    divider: Color,
    onTap: () -> Unit,
    onDragTo: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isSelected = day == selection.day && node in selection.start..selection.end
    val isHead = isSelected && node == selection.start
    val isTail = isSelected && node == selection.end
    val shape = when {
        isHead && isTail -> RoundedCornerShape(8.dp)
        isHead -> RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 2.dp, bottomEnd = 2.dp)
        isTail -> RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp, bottomStart = 8.dp, bottomEnd = 8.dp)
        isSelected -> RoundedCornerShape(2.dp)
        else -> RoundedCornerShape(4.dp)
    }
    val background = when {
        isSelected -> scheme.primary
        isOriginalSlot -> scheme.surfaceContainerHighest
        isConflict -> scheme.errorContainer.copy(alpha = 0.6f)
        !isSelectable -> scheme.surfaceContainerHighest
        else -> Color.Transparent
    }
    val label = stringResource(R.string.course_editor_grid_cell, weekday, node)
    val latestTap by rememberUpdatedState(onTap)
    val latestDrag by rememberUpdatedState(onDragTo)
    var focused by remember { mutableStateOf(false) }
    val focusBorder = if (isSelectable && focused) {
        Modifier.border(2.dp, if (isSelected) scheme.onPrimary else scheme.onSurface, shape)
    } else Modifier
    // 标准点击节点把触摸、读屏和确认键接到相同入口，由焦点系统处理 Tab 和方向键。
    val activation = when {
        isSelectable -> Modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = { latestTap() },
            )
        isOriginalSlot -> Modifier.pointerInput(day, node) { detectTapGestures { latestTap() } }
        else -> Modifier
    }
    // 先让父级处理普通滚动，长按确认后才由可编辑格接管拖选。
    val dragSelection = if (canDrag) {
        Modifier.pointerInput(day, node, rowHeightPx, maxSections) {
            detectDragGesturesAfterLongPress { change, _ ->
                // 位置相对命中格，不依赖上一手势的位移、选区或取消回调。
                val deltaRows = floor(change.position.y / rowHeightPx).toInt()
                latestDrag((node + deltaRows).coerceIn(1, maxSections))
                change.consume()
            }
        }
    } else Modifier
    Box(
        modifier = modifier.padding(horizontal = 1.dp).fillMaxSize()
            .clip(shape).background(background).then(focusBorder)
            .then(activation)
            .semantics(mergeDescendants = !isSelectable) {
                contentDescription = label
                selected = isSelected
                if (!isSelectable) disabled()
            }
            .then(dragSelection),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isOriginalSlot -> Icon(
                Icons.Default.Block,
                contentDescription = stringResource(R.string.timetable_original_time),
                tint = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            isConflict -> Icon(
                Icons.Rounded.Warning,
                contentDescription = stringResource(R.string.course_editor_time_conflict),
                tint = if (isSelected) scheme.onPrimary else scheme.onErrorContainer,
                modifier = Modifier.size(16.dp),
            )
            !isSelected -> Box(
                Modifier.size(4.dp).background(divider, CircleShape),
            )
            else -> Unit
        }
    }
}

private data class WeekSegment(
    val startWeek: Int,
    val endWeek: Int,
    val weekType: Int
)

private fun buildWeeksFromRange(startWeek: Int, endWeek: Int, weekType: Int): Set<Int> {
    val weeks = mutableSetOf<Int>()
    for (week in startWeek..endWeek) {
        if (weekType == Course.WEEK_TYPE_ODD && week % 2 == 0) continue
        if (weekType == Course.WEEK_TYPE_EVEN && week % 2 != 0) continue
        weeks.add(week)
    }
    return weeks
}

private fun convertWeeksToSegments(weeks: Set<Int>): List<WeekSegment> {
    if (weeks.isEmpty()) return emptyList()
    val pending = weeks.sorted().toMutableSet()
    val segments = mutableListOf<WeekSegment>()
    while (pending.isNotEmpty()) {
        val first = pending.minOrNull() ?: break
        var endAll = first
        while (pending.contains(endAll + 1)) {
            endAll++
        }
        val countAll = endAll - first + 1

        var endParity = first
        while (pending.contains(endParity + 2)) {
            endParity += 2
        }
        val countParity = (endParity - first) / 2 + 1

        if (countAll >= countParity) {
            segments.add(WeekSegment(first, endAll, Course.WEEK_TYPE_ALL))
            for (week in first..endAll) {
                pending.remove(week)
            }
        } else {
            val type = if (first % 2 != 0) Course.WEEK_TYPE_ODD else Course.WEEK_TYPE_EVEN
            segments.add(WeekSegment(first, endParity, type))
            var current = first
            while (current <= endParity) {
                pending.remove(current)
                current += 2
            }
        }
    }
    return segments.sortedBy { it.startWeek }
}

/**
 * 格式化周次摘要
 *
 * 将离散的周次集合格式化为易读的字符串。
 * 例如：{1, 2, 3, 5, 7} -> "1-3周(全)、5周(单)、7周(单)"
 */
@Composable
private fun formatWeekSummary(weeks: Set<Int>): String {
    if (weeks.isEmpty()) return stringResource(R.string.course_editor_no_weeks)
    val segments = remember(weeks) { convertWeeksToSegments(weeks) }
    return segments.map { segment ->
        val type = when (segment.weekType) {
            Course.WEEK_TYPE_ODD -> R.string.course_v2_odd
            Course.WEEK_TYPE_EVEN -> R.string.course_v2_even
            else -> R.string.course_v2_all_weeks
        }
        val range = if (segment.startWeek == segment.endWeek) {
            stringResource(R.string.timetable_week_number, segment.startWeek)
        } else {
            stringResource(R.string.course_v2_week_range, segment.startWeek, segment.endWeek)
        }
        stringResource(R.string.course_v2_week_pattern, range, stringResource(type))
    }.joinToString(stringResource(R.string.course_editor_week_summary_separator))
}
