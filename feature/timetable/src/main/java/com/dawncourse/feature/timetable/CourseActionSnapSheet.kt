package com.dawncourse.feature.timetable

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.feedback.DawnCourseSheet
import com.dawncourse.core.ui.theme.DawnCourseSheetSegmentedControl
import com.dawncourse.core.ui.theme.DawnCourseSheetTokens
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCourseSheetActionPress
import com.dawncourse.core.ui.theme.rememberDawnCourseSheetPalette
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import java.time.LocalDate
import java.time.ZoneId

/** 由课表入口提供已捕获的操作范围和原有写入回执。 */
internal class CourseAdjustmentAccess(
    val scope: CourseAdjustmentScope,
    val occurrences: List<CourseOccurrence>,
    val policy: CourseCalendarPolicy,
    val today: LocalDate,
    val entryWeek: Int,
    /** 当前活动学期快照，给预热网格提供与真实加载一致的周次口径。 */
    val semester: Semester,
    val submit: (CourseAdjustmentRequest, (String?) -> Unit) -> Unit,
    val undoOccurrence: (CourseOccurrenceOverride, (String?) -> Unit) -> Unit,
    val undoWeeks: ((String?) -> Unit) -> Unit,
)

/** 页面保存退出动画需要的快照，周次步骤与选择器共用原周次会话。 */
internal sealed interface CourseActionPage {
    data object Detail : CourseActionPage
    data object Occurrences : CourseActionPage
    class OccurrenceForm(val draft: AdjustmentDraft) : CourseActionPage
    /** 每次打开创建独立选择器状态，返回时复用原表单及未提交草稿。 */
    class OccurrencePicker(val form: OccurrenceForm, val field: AdjustmentPicker) : CourseActionPage
    class OccurrenceUndo(val draft: OccurrenceUndoDraft) : CourseActionPage
    data class Weeks(val step: RescheduleStep, val picker: ReschedulePicker? = null) : CourseActionPage
}

private enum class CourseAdjustmentRange(val label: Int) {
    OCCURRENCE(R.string.course_v2_adjust_range_occurrence),
    WEEKS(R.string.course_v2_adjust_range_weeks),
}

internal fun initialCourseAdjustmentPage(hasOccurrence: Boolean): CourseActionPage =
    if (hasOccurrence) CourseActionPage.Occurrences else CourseActionPage.Weeks(RescheduleStep.SELECT_WEEKS)

/** 系统返回到上一步，周次入口的首步继续由窗口处理关闭。 */
internal fun CourseActionPage.parent(): CourseActionPage? = when (this) {
    CourseActionPage.Detail -> null
    CourseActionPage.Occurrences -> CourseActionPage.Detail
    is CourseActionPage.OccurrenceForm, is CourseActionPage.OccurrenceUndo -> CourseActionPage.Occurrences
    is CourseActionPage.OccurrencePicker -> form
    is CourseActionPage.Weeks -> when {
        picker != null -> copy(picker = null)
        step == RescheduleStep.CONFIRM -> copy(step = RescheduleStep.SET_TIME_LOCATION)
        step == RescheduleStep.SET_TIME_LOCATION -> copy(step = RescheduleStep.SELECT_WEEKS)
        else -> null
    }
}

/** 顶栏箭头在两个调课入口均回详情，表单与选择器仍回各自父页。 */
internal fun CourseActionPage.headerParent(): CourseActionPage? = when (this) {
    CourseActionPage.Weeks(RescheduleStep.SELECT_WEEKS) -> CourseActionPage.Detail
    else -> parent()
}

/** 规定路由的导航深度与调课分段次序，用于计算 RTL 下仍连续的逻辑方向。 */
private fun CourseActionPage.transitionOrder(): Int = when (this) {
    CourseActionPage.Detail -> 0
    CourseActionPage.Occurrences -> 1
    is CourseActionPage.OccurrenceForm, is CourseActionPage.OccurrenceUndo -> 2
    is CourseActionPage.OccurrencePicker -> 3
    is CourseActionPage.Weeks -> 3 + step.ordinal * 2 + if (picker == null) 0 else 1
}

/** 减弱动效用共享 150ms 时长，常规模式只移动内层画面。 */
internal data class CourseActionMotion(
    val fadeInMs: Int,
    val fadeInDelayMs: Int,
    val fadeOutMs: Int,
    val enterOffsetDp: Int,
    val exitOffsetDp: Int,
)

internal fun courseActionMotion(reduced: Boolean): CourseActionMotion =
    if (reduced) {
        val duration = DawnMotionTokens.DURATION_REDUCED_MS
        CourseActionMotion(duration, 0, duration, 0, 0)
    } else CourseActionMotion(180, 20, 85, 12, 8)

/** 普通课表、今日与冲突选课进入同一个原生抽屉，路由只改变窗内内容。 */
@Composable
internal fun CourseActionSnapSheet(
    course: Course,
    occurrence: CourseOccurrence?,
    zone: ZoneId,
    adjustment: CourseAdjustmentAccess?,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onFollow: (() -> Unit)?,
) {
    val defaultAdjustmentPage = initialCourseAdjustmentPage(occurrence != null)
    var page by remember { mutableStateOf<CourseActionPage>(CourseActionPage.Detail) }
    val occurrenceSession = remember { OccurrenceAdjustmentSession(occurrence) }
    val weeksSession = remember { CourseRescheduleSession() }
    val viewModel = if (adjustment != null) hiltViewModel<CourseRescheduleViewModel>() else null
    val liveWeeksState = viewModel?.uiState?.collectAsState()
    val preview = remember(course, adjustment?.semester) {
        adjustment?.let { courseReschedulePreview(course, it.semester) }
    }
    var weeksLoadFinished by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    var open by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { open = false } }

    LaunchedEffect(viewModel, course, adjustment?.scope) {
        if (viewModel != null && adjustment != null) {
            viewModel.loadCourse(course, adjustment.scope)
            val loaded = viewModel.uiState.value
            weeksSession.ready = loaded.originalCourse == course &&
                loaded.capturedProfileId == adjustment.scope.profileId &&
                loaded.capturedProfileUuid == adjustment.scope.profileUuid &&
                loaded.capturedSemesterId == adjustment.scope.semesterId
            weeksLoadFinished = true
        }
    }

    fun isBusyNow(): Boolean = when (val current = page) {
        is CourseActionPage.OccurrenceForm -> current.draft.saving
        is CourseActionPage.OccurrencePicker -> current.form.draft.saving
        is CourseActionPage.OccurrenceUndo -> current.draft.saving
        is CourseActionPage.Weeks -> weeksSession.undoing ||
            (weeksSession.ready && viewModel?.uiState?.value?.saving == true)
        else -> false
    }
    // 收集的状态驱动窗口可用性，点击与提交处理仍同步读取 VM。
    val busy = if (page is CourseActionPage.Weeks) {
        weeksSession.undoing || (weeksSession.ready && liveWeeksState?.value?.saving == true)
    } else isBusyNow()
    fun finish() {
        if (open) {
            open = false
            dismiss()
        }
    }
    fun moveTo(next: CourseActionPage) {
        if (!open || isBusyNow() || page == next) return
        if (next is CourseActionPage.Weeks) {
            weeksSession.step = next.step
        }
        page = next
    }
    fun goBack(fromHeader: Boolean = false): Boolean {
        if (!open || isBusyNow()) return true
        val parent = (if (fromHeader) page.headerParent() else page.parent()) ?: return false
        moveTo(parent)
        return true
    }

    val current = page
    val palette = rememberDawnCourseSheetPalette()
    val displayedCourse = occurrence?.course ?: course
    val detailSummary = if (current == CourseActionPage.Detail) courseDetailSummary(displayedCourse, occurrence, zone) else null
    val title = when (current) {
        CourseActionPage.Detail -> displayedCourse.name
        CourseActionPage.Occurrences -> stringResource(R.string.course_v2_adjust_course)
        is CourseActionPage.OccurrenceForm -> stringResource(current.draft.operation.titleResource())
        is CourseActionPage.OccurrencePicker -> stringResource(current.field.title)
        is CourseActionPage.OccurrenceUndo -> stringResource(current.draft.title)
        is CourseActionPage.Weeks -> stringResource(when (current.picker) {
            ReschedulePicker.Time -> R.string.course_v2_choose_time
            is ReschedulePicker.TargetWeeks -> R.string.course_v2_change_weeks
            null -> R.string.course_v2_adjust_course
        })
    }
    val showTabs = current == CourseActionPage.Occurrences || current is CourseActionPage.Weeks && current.picker == null
    val backVisible = current.headerParent() != null
    DawnCourseSheet(
        title = title,
        onDismissRequest = ::finish,
        isBusy = busy,
        onBackRequest = { goBack() },
        scrollKey = current,
        leading = when {
            current == CourseActionPage.Detail -> { { CourseDetailColorMark(displayedCourse) } }
            backVisible -> {
                {
                    IconButton(onClick = { goBack(fromHeader = true) }, modifier = Modifier.size(48.dp), enabled = !busy) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            stringResource(R.string.timetable_back),
                            tint = palette.secondaryText,
                        )
                    }
                }
            }
            else -> null
        },
        subtitle = if (current == CourseActionPage.Detail) null else {
            {
                Text(
                    course.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = palette.secondaryText,
                )
            }
        },
        header = {
            if (current == CourseActionPage.Detail) Spacer(Modifier.height(8.dp))
            if (showTabs) {
                val ranges = CourseAdjustmentRange.entries
                val labels = ranges.associateWith { stringResource(it.label) }
                DawnCourseSheetSegmentedControl(
                    options = ranges,
                    selectedIndex = if (current is CourseActionPage.Weeks) 1 else 0,
                    labelOf = { labels.getValue(it) },
                    onSelect = { _, next ->
                        moveTo(when (next) {
                            CourseAdjustmentRange.OCCURRENCE -> CourseActionPage.Occurrences
                            CourseAdjustmentRange.WEEKS -> CourseActionPage.Weeks(weeksSession.step)
                        })
                    },
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                    enabled = !busy,
                )
            }
        },
    ) {
        CourseActionContent(current) { shown, visible ->
            val active = visible && !busy
            val weeksState = if (shown is CourseActionPage.Weeks) {
                val editState = liveWeeksState?.value
                // 只在周次页读取结果，详情绘制不订阅预热状态。失败时保留同一网格。
                when {
                    weeksSession.ready -> editState
                    weeksLoadFinished -> preview?.copy(operationError = editState?.operationError)
                    else -> preview
                }
            } else null
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (shown) {
                    CourseActionPage.Detail -> CourseDetailContent(
                        course, displayedCourse, occurrence,
                        detailSummary ?: courseDetailSummary(displayedCourse, occurrence, zone),
                        onFollow?.let { follow -> { if (open && page == shown) follow() } }, active,
                    )
                    CourseActionPage.Occurrences -> if (adjustment != null) {
                        CourseOccurrenceActions(
                            course, occurrenceSession, adjustment.occurrences, adjustment.policy, adjustment.today, zone, active,
                            onOpen = { if (page == shown) moveTo(CourseActionPage.OccurrenceForm(it)) },
                            onUndo = { if (page == shown) moveTo(CourseActionPage.OccurrenceUndo(OccurrenceUndoDraft(it))) },
                        )
                    }
                    is CourseActionPage.OccurrenceForm -> CourseAdjustmentForm(shown.draft, active) { field ->
                        if (page === shown) moveTo(CourseActionPage.OccurrencePicker(shown, field))
                    }
                    is CourseActionPage.OccurrencePicker -> key(shown) {
                        CourseOccurrencePickerContent(
                            draft = shown.form.draft,
                            picker = shown.field,
                            onCancel = { if (page === shown) goBack() },
                            onConfirm = { value ->
                                // 退场动画若留下已排队的点击，只允许当前选择器写入自己的字段。
                                if (open && page === shown && !isBusyNow()) {
                                    shown.field.applyTo(shown.form.draft, value)
                                    moveTo(shown.form)
                                }
                            },
                        )
                    }
                    is CourseActionPage.OccurrenceUndo -> CourseOccurrenceUndoContent(shown.draft, course)
                    is CourseActionPage.Weeks -> if (adjustment != null && viewModel != null && weeksState != null) {
                        if (shown.picker == null) {
                            RescheduleBreadcrumb(
                                shown.step,
                                enabled = active && weeksSession.editableState(course.id, viewModel) != null,
                                onStepClick = { step ->
                                    if (open && page == shown && weeksSession.editableState(course.id, viewModel) != null) {
                                        moveTo(shown.copy(step = step))
                                    }
                                },
                            )
                        }
                        CourseRescheduleContent(
                            course, shown, adjustment.entryWeek, weeksState, weeksSession, viewModel,
                            isCurrent = { open && page == shown },
                            onOpenPicker = { if (page == shown) moveTo(shown.copy(picker = it)) },
                        )
                    }
                }
            }
            when (shown) {
                CourseActionPage.Detail -> CourseDetailActions(
                    onEdit = { if (open && page == shown) onEdit() },
                    onReschedule = { if (adjustment != null && page == shown) moveTo(defaultAdjustmentPage) },
                    onDelete = { if (open && page == shown) onDelete() },
                    canReschedule = adjustment != null,
                )
                CourseActionPage.Occurrences, is CourseActionPage.OccurrencePicker -> Unit
                is CourseActionPage.OccurrenceForm -> if (adjustment != null) {
                    val stop = shown.draft.operation == CourseAdjustmentKind.STOP
                    AdjustmentSubmitButton(
                        label = if (stop) R.string.course_v2_confirm_stop else R.string.course_v2_save,
                        enabled = active, saving = shown.draft.saving, destructive = stop,
                        onClick = { if (open && page === shown) shown.draft.submit(adjustment.submit, ::finish) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is CourseActionPage.OccurrenceUndo -> if (adjustment != null) {
                    AdjustmentSubmitButton(
                        label = shown.draft.confirmLabel,
                        enabled = active, saving = shown.draft.saving, destructive = true,
                        onClick = { if (open && page === shown) shown.draft.submit(adjustment.undoOccurrence, ::finish) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is CourseActionPage.Weeks -> if (adjustment != null && viewModel != null && weeksState != null) {
                    CourseRescheduleFooter(
                        course, shown, weeksState, weeksSession, viewModel,
                        isCurrent = { open && page == shown },
                        onPageChange = ::moveTo,
                        onUndoReschedule = adjustment.undoWeeks,
                        finish = ::finish,
                    )
                }
            }
        }
    }
}

/** 唯一过渡边界只渲染路由，正在离场的内容不再接收触摸、按键或读屏焦点。 */
@Composable
private fun CourseActionContent(
    page: CourseActionPage,
    content: @Composable ColumnScope.(CourseActionPage, Boolean) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val motion = courseActionMotion(reduced)
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val enterOffset = with(LocalDensity.current) { motion.enterOffsetDp.dp.roundToPx() }
    val exitOffset = with(LocalDensity.current) { motion.exitOffsetDp.dp.roundToPx() }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val direction = if ((targetState.transitionOrder() > initialState.transitionOrder()) == leftToRight) 1 else -1
            val enter = fadeIn(tween(motion.fadeInMs, motion.fadeInDelayMs, easing = DawnMotionTokens.EaseOutStrong))
            val exit = fadeOut(tween(motion.fadeOutMs, easing = DawnMotionTokens.EaseOutStrong))
            val transform = if (motion.enterOffsetDp == 0) {
                enter togetherWith exit
            } else {
                val enterSpec = tween<IntOffset>(220, easing = DawnMotionTokens.EaseOutStrong)
                val exitSpec = tween<IntOffset>(120, easing = DawnMotionTokens.EaseOutStrong)
                val incoming = enter + slideInHorizontally(enterSpec) { direction * enterOffset } +
                    scaleIn(tween(220, easing = DawnMotionTokens.EaseOutStrong), initialScale = 0.985f)
                val outgoing = exit + slideOutHorizontally(exitSpec) { -direction * exitOffset }
                incoming togetherWith outgoing
            }
            // 正文和底栏共同确定尺寸，底对齐让壳随这一条补间自然抬升或降下。
            transform.using(SizeTransform(clip = true) { _, _ -> DawnMotionTokens.courseSheetSizeSpec(reduced) })
        },
        label = "courseActionPage",
    ) { shown ->
        val visible = shown == page
        val exitGuard = if (visible) Modifier else Modifier
            .semantics { hideFromAccessibility() }
            .focusProperties { canFocus = false }
            .onPreviewKeyEvent { true }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Column(
            Modifier.fillMaxWidth().then(exitGuard),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content(shown, visible) }
    }
}

/** 同壳的内嵌表单与动作列表共用主题表面。 */
@Composable
internal fun CourseActionGroup(
    radius: Dp = DawnDesignTokens.RadiusCard,
    useCoursePalette: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val background = if (useCoursePalette) rememberDawnCourseSheetPalette().card else rememberDawnSettingsSurfacePalette().block
    Surface(color = background, shape = RoundedCornerShape(radius)) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** 组内唯一的分隔线使用主题规定的细线色与厚度。 */
@Composable
internal fun CourseActionHairline(modifier: Modifier = Modifier, useCoursePalette: Boolean = true) {
    val color = if (useCoursePalette) rememberDawnCourseSheetPalette().hairline else rememberDawnSettingsSurfacePalette().divider
    HorizontalDivider(modifier, DawnDesignTokens.ListHairline, color)
}

/** 三态抽屉内共用的冷色主操作按钮，外层保留 48dp 触控热区，内层按压仅缩放视觉层。 */
@Composable
internal fun CourseSheetPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    minVisualHeight: Dp = 46.dp,
    horizontalPadding: Dp = 16.dp,
    fillWidth: Boolean = true,
    content: @Composable RowScope.(contentColor: Color) -> Unit,
) {
    val palette = rememberDawnCourseSheetPalette()
    val shape = RoundedCornerShape(DawnCourseSheetTokens.ActionRadius)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val activeColor = if (destructive) palette.danger else palette.accent
    val containerColor = if (enabled) activeColor else palette.control
    val contentColor = if (enabled) palette.onAccent else palette.secondaryText
    val verticalInset = ((48.dp - minVisualHeight) / 2).coerceAtLeast(0.dp)
    val widthModifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = verticalInset),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = widthModifier
                .heightIn(min = minVisualHeight)
                .dawnCourseSheetActionPress(source, enabled)
                .clip(shape)
                .background(containerColor)
                .indication(source, rememberDawnPressIndication()),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                content(contentColor)
            }
            if (focused) {
                Box(
                    Modifier.matchParentSize()
                        .border(2.dp, if (enabled) contentColor else palette.accent, shape),
                )
            }
        }
    }
}

/** 纯文本便捷重载，统一三态抽屉内主操作文案排版。 */
@Composable
internal fun CourseSheetPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    minVisualHeight: Dp = 46.dp,
    horizontalPadding: Dp = 16.dp,
    fillWidth: Boolean = true,
) {
    CourseSheetPrimaryButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        destructive = destructive,
        minVisualHeight = minVisualHeight,
        horizontalPadding = horizontalPadding,
        fillWidth = fillWidth,
    ) { contentColor ->
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            textAlign = TextAlign.Center,
        )
    }
}
