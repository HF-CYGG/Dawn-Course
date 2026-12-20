package com.dawncourse.feature.alarm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnGlyphPlate
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthCheckRow
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.DawnRollingNumberText
import com.dawncourse.core.ui.components.DawnRollingText
import com.dawncourse.core.ui.components.DawnSwitchRow
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.WheelTimePicker
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val alarmClockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val alarmLeadPresets = listOf(30, 45, 60, 90)

/** 重算期间保留此前的计划和规则区布局；选中态与编辑守卫读取实时账本。 */
private data class AlarmPlanDisplay(
    val rule: SmartAlarmRule,
    val days: List<AlarmDay>,
    val next: AlarmDay?,
    val zone: ZoneId,
    val today: LocalDate,
)

/** 宿主交付已经选定的课表作用域、设备时区和全局作息快照。 */
@Composable
fun SmartAlarmRoute(
    controller: SmartAlarmController,
    scope: ScheduleScope,
    deviceZoneId: ZoneId,
    fallbackSectionTimes: List<SectionTime>,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val tasks = rememberCoroutineScope()
    var runtime by remember(controller) { mutableStateOf<AlarmRuntime?>(null) }
    var permissions by remember(context) { mutableStateOf(readAlarmPermissions(context)) }
    var ledger by remember(controller, scope) { mutableStateOf<AlarmLedger?>(null) }
    var pendingPlan by remember(controller, scope) { mutableStateOf<AlarmPlanDisplay?>(null) }
    var failure by remember(controller, scope) { mutableStateOf(false) }
    var refreshing by remember(controller, scope) { mutableStateOf(true) }
    // 一次加载完成后，没有已存规则也是可显示的状态。
    var initialized by remember(controller, scope) { mutableStateOf(false) }
    var refreshRequest by remember(scope) { mutableStateOf(0) }

    val owner = view.findViewTreeLifecycleOwner()
    DisposableEffect(owner, scope) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshRequest++
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(controller, scope, deviceZoneId, fallbackSectionTimes, refreshRequest) {
        refreshing = true
        try {
            val session = withContext(Dispatchers.IO) { controller.runtime }
            runtime = session
            ledger = session.state.value
            failure = controller.reconcile(scope, deviceZoneId, fallbackSectionTimes).isFailure
            permissions = readAlarmPermissions(context)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            failure = true
        } finally {
            runtime?.let { ledger = it.state.value }
            refreshing = false
        }
        initialized = true
    }
    LaunchedEffect(runtime, scope) {
        val source = runtime?.state ?: return@LaunchedEffect
        // 每次通知都读取当前值，避免晚到的通知盖回操作结束时采样的账本。
        source.collect { ledger = source.value }
    }

    val profile = ledger?.profiles?.get(scope.profileUuid)?.takeIf { it.scope == scope }
    val rule = profile?.rule ?: SmartAlarmRule()
    val zone = profile?.zone ?: deviceZoneId
    val today = LocalDate.now(zone)
    val days = profile?.days.orEmpty().ifEmpty {
        if (rule.enabled) emptyList()
        else List(ALARM_PLAN_DAYS) { AlarmDay(today.plusDays(it.toLong()), AlarmPhase.DISABLED) }
    }
    val now = Instant.now()
    val next = days.asSequence().mapNotNull { day ->
        day.dueAt?.takeIf { day.phase.isScheduled && it.isAfter(now) }?.let { it to day }
    }.minByOrNull { it.first }?.second
    val plan = AlarmPlanDisplay(rule, days, next, zone, today)
    val pending = pendingPlan
    val displayedPlan = pending ?: plan
    // 点击时取当前展示的计划，避免规则或计划控件重用回调时沿用旧账本布局。
    val latestDisplayedPlan by key(controller, scope) { rememberUpdatedState(displayedPlan) }

    fun perform(update: suspend () -> Result<Unit>): Boolean {
        val session = runtime ?: return false
        if (pendingPlan != null || refreshing) return false
        pendingPlan = latestDisplayedPlan
        tasks.launch {
            try {
                failure = update().isFailure
                permissions = readAlarmPermissions(context)
            } finally {
                // 控制器返回后先同步账本，再撤销占位，即使收集协程仍未收到最后一帧。
                ledger = session.state.value
                pendingPlan = null
            }
        }
        return true
    }

    fun currentProfile(): AlarmProfile? =
        runtime?.readProfile(scope.profileUuid)?.takeIf { it.scope == scope }

    fun changeRule(expected: SmartAlarmRule, next: SmartAlarmRule): Boolean {
        // 落盘状态可能先于 Compose 更新，拒绝基于旧快照拼出的整条规则。
        if (expected != (currentProfile()?.rule ?: SmartAlarmRule())) return false
        return perform { controller.updateRule(scope, deviceZoneId, fallbackSectionTimes, next) }
    }
    fun launchSetting(intent: Intent) {
        if (!openAlarmSetting(context, intent)) failure = true
    }
    SmartAlarmScreen(
        rule = rule,
        plan = displayedPlan,
        today = today,
        permissions = permissions,
        loaded = ledger != null && (profile != null || initialized),
        busy = pending != null || refreshing || runtime == null,
        recalculating = pending != null,
        failed = failure,
        onBack = onBack,
        onRule = { next -> changeRule(rule, next) },
        onSkip = { day ->
            val current = currentProfile()
            val currentDay = current?.days?.firstOrNull { it.date == day.date }
            if (current?.rule?.enabled == true && currentDay == day) {
                perform {
                    controller.setSkipped(scope, deviceZoneId, fallbackSectionTimes, day.date, day.phase != AlarmPhase.SKIPPED)
                }
            }
        },
        onRefresh = { refreshRequest++ },
        onExact = {
            if (Build.VERSION.SDK_INT >= 31) launchSetting(Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null),
            ))
        },
        onNotifications = {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val settings = if (manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL_ID) != null) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }
            launchSetting(settings.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        },
        onFullScreen = {
            if (Build.VERSION.SDK_INT >= 34) launchSetting(Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null),
            ))
        },
    )
}

private fun openAlarmSetting(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/** 编辑项只影响当前弹出的表单，确认后仍通过原规则保存入口提交。 */
private enum class AlarmTimeField { EARLY_CUTOFF, FIXED_TIME }

/** 退场中的时间编辑入口只保留动画，提交仍要求对应模式有效。 */
private fun SmartAlarmRule.showsTimeField(field: AlarmTimeField): Boolean = when (field) {
    AlarmTimeField.EARLY_CUTOFF -> courseMode == SmartAlarmCourseMode.EARLY_CLASS
    AlarmTimeField.FIXED_TIME -> timeMode == SmartAlarmTimeMode.FIXED_TIME
}

@Composable
private fun SmartAlarmScreen(
    rule: SmartAlarmRule,
    plan: AlarmPlanDisplay,
    today: LocalDate,
    permissions: AlarmPermissions,
    loaded: Boolean,
    busy: Boolean,
    recalculating: Boolean,
    failed: Boolean,
    onBack: () -> Unit,
    onRule: (SmartAlarmRule) -> Boolean,
    onSkip: (AlarmDay) -> Unit,
    onRefresh: () -> Unit,
    onExact: () -> Unit,
    onNotifications: () -> Unit,
    onFullScreen: () -> Unit,
) {
    var timeField by remember { mutableStateOf<AlarmTimeField?>(null) }
    val latestRule by rememberUpdatedState(rule)
    val latestBusy by rememberUpdatedState(busy)
    val latestOnRule by rememberUpdatedState(onRule)
    val reducedMotion = LocalReducedMotion.current
    DawnTopBarScaffold(title = stringResource(R.string.smart_alarm_title), onBack = onBack) {
        Box(Modifier.fillMaxWidth()) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (failed) item(key = "failure") {
                    DawnInlineBanner(
                        DawnHealthTone.BLOCKED,
                        stringResource(R.string.smart_alarm_failed),
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                        actionLabel = stringResource(R.string.smart_alarm_try_again),
                        onAction = onRefresh,
                    )
                }
                item(key = "status") {
                    Box(if (reducedMotion) Modifier else Modifier.animateItem()) {
                        AlarmStatusCard(
                            rule = rule,
                            plan = plan,
                            permissions = permissions,
                            loaded = loaded,
                            busy = busy,
                            recalculating = recalculating,
                            onRule = onRule,
                        )
                    }
                }
                item(key = "rule") {
                    Box(if (reducedMotion) Modifier else Modifier.animateItem()) {
                        AlarmRuleCard(
                            rule = rule,
                            layoutRule = plan.rule,
                            displayedUntil = plan.rule.pausedThrough?.takeIf { it >= plan.today },
                            today = today,
                            busy = busy,
                            onRule = onRule,
                            onTimeField = { field ->
                                if (!latestBusy && latestRule.showsTimeField(field)) timeField = field
                            },
                        )
                    }
                }
                item(key = "permissions") {
                    Box(if (reducedMotion) Modifier else Modifier.animateItem()) {
                        AlarmPermissionsCard(permissions, onExact, onNotifications, onFullScreen)
                    }
                }
                if (loaded && plan.days.isNotEmpty()) item(key = "days") {
                    val divider = rememberDawnSettingsSurfacePalette().divider
                    DawnGroupCard(
                        title = stringResource(R.string.smart_alarm_next_days),
                        modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                    ) {
                        plan.days.forEachIndexed { index, day ->
                            if (index > 0) HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                thickness = DawnDesignTokens.ListHairline,
                                color = divider,
                            )
                            key(day.date) {
                                AlarmDayRow(
                                    day, plan.zone, plan.today,
                                    canSkip = plan.rule.enabled,
                                    busy = busy,
                                    recalculating = recalculating,
                                    onSkip = { onSkip(day) },
                                )
                            }
                        }
                    }
                }
            }
            // 加载条叠在列表顶边淡入淡出，避免加载完成移除条目导致整页卡片跳动。
            AnimatedVisibility(
                visible = !loaded && !failed,
                enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
                exit = fadeOut(DawnMotionTokens.quickFloatTween(reducedMotion)),
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            ) {
                val label = stringResource(R.string.smart_alarm_loading)
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = label })
            }
        }
    }
    timeField?.let { field ->
        key(field) {
            AlarmTimeSheet(
                field = field,
                initial = if (field == AlarmTimeField.EARLY_CUTOFF) rule.earlyBefore else rule.fixedTime,
                busy = busy || !rule.showsTimeField(field),
                onClose = { timeField = null },
                onConfirm = { chosen ->
                    val current = latestRule
                    if (timeField == field && !latestBusy && current.showsTimeField(field)) {
                        val next = if (field == AlarmTimeField.EARLY_CUTOFF) current.copy(earlyBefore = chosen)
                        else current.copy(fixedTime = chosen)
                        if (latestOnRule(next)) timeField = null
                    }
                },
            )
        }
    }
}

/** 保留测量尺寸，同时隐藏旧计划的画面与读屏内容。 */
private fun Modifier.hidePlanDuringRecalculation(recalculating: Boolean): Modifier =
    if (recalculating) alpha(0f).clearAndSetSemantics { hideFromAccessibility() } else this

/** 英雄区只展示一个互斥状态，异步保存由已锚定的计划维持原有高度。 */
private sealed interface AlarmHero {
    data class Scheduled(val day: AlarmDay, val due: Instant) : AlarmHero
    data class Paused(val until: LocalDate) : AlarmHero
    data object Blocked : AlarmHero
    data object Unscheduled : AlarmHero
}

@Composable
private fun AlarmStatusCard(
    rule: SmartAlarmRule,
    plan: AlarmPlanDisplay,
    permissions: AlarmPermissions,
    loaded: Boolean,
    busy: Boolean,
    recalculating: Boolean,
    onRule: (SmartAlarmRule) -> Boolean,
) {
    val until = plan.rule.pausedThrough?.takeIf { it >= plan.today }
    val next = plan.next
    val due = next?.dueAt
    val hero = when {
        until != null -> AlarmHero.Paused(until)
        !permissions.exact || !permissions.notifications -> AlarmHero.Blocked
        next != null && due != null -> AlarmHero.Scheduled(next, due)
        else -> AlarmHero.Unscheduled
    }
    val expanded = loaded && plan.rule.enabled
    val canResume by rememberUpdatedState(expanded && rule.enabled && !busy && !recalculating)
    val currentHero by rememberUpdatedState(hero)
    val reducedMotion = LocalReducedMotion.current
    val divider = rememberDawnSettingsSurfacePalette().divider

    DawnGroupCard {
        DawnSwitchRow(
            title = stringResource(R.string.smart_alarm_enable),
            subtitle = stringResource(R.string.smart_alarm_off_detail).takeUnless { plan.rule.enabled },
            checked = rule.enabled,
            onCheckedChange = { onRule(rule.copy(enabled = it)) },
            icon = Icons.Rounded.Alarm,
            iconTone = if (rule.enabled) DawnGlyphTone.Amber else DawnGlyphTone.Neutral,
            enabled = !busy,
        )
        DawnUnfold(expanded = expanded) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = DawnDesignTokens.ListHairline, color = divider)
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    AnimatedContent(
                        targetState = hero,
                        contentKey = { it::class },
                        modifier = Modifier.fillMaxWidth(),
                        transitionSpec = {
                            DawnMotionTokens.cardMicroFadeTransform(reducedMotion)
                        },
                        label = "alarmHero",
                    ) { shown ->
                        // 保留退场内容的尺寸，过期时间和按钮立即从画面及读屏树移除。
                        val active = expanded && shown == hero && !recalculating
                        Box(Modifier.fillMaxWidth().hidePlanDuringRecalculation(!active)) {
                            when (shown) {
                                is AlarmHero.Scheduled -> {
                                    // 新规则或重算结束时重新建立滚轮，避免把旧 due 作为退出文本。
                                    key(plan.rule, shown.day.date, recalculating) {
                                        AlarmScheduledHero(shown, plan.zone, plan.today)
                                    }
                                }
                                is AlarmHero.Paused -> {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        DawnGlyphPlate(Icons.Rounded.DarkMode, DawnGlyphTone.Amber, size = 32.dp)
                                        Text(
                                            stringResource(R.string.smart_alarm_paused_until, shown.until.toString()),
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                                        )
                                        AlarmPillAction(
                                            stringResource(R.string.smart_alarm_resume),
                                            enabled = active && canResume,
                                            tone = DawnGlyphTone.Amber,
                                        ) {
                                            if (canResume && shown == currentHero) onRule(rule.copy(pausedThrough = null))
                                        }
                                    }
                                }
                                AlarmHero.Blocked -> DawnInlineBanner(
                                    DawnHealthTone.BLOCKED, stringResource(R.string.smart_alarm_permissions_blocked),
                                )
                                AlarmHero.Unscheduled -> Text(
                                    stringResource(R.string.smart_alarm_none_planned),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    if (recalculating && expanded) {
                        Text(
                            stringResource(R.string.smart_alarm_replanning),
                            modifier = Modifier.matchParentSize(),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 下次响铃的视觉焦点保留等宽时间以及同一行的课程摘要。 */
@Composable
private fun AlarmScheduledHero(hero: AlarmHero.Scheduled, zone: ZoneId, today: LocalDate) {
    val relativeDay = alarmRelativeDay(hero.day.date, today)
    val title = hero.day.target?.title?.takeIf(String::isNotBlank)
    val summary = if (title == null) relativeDay else stringResource(R.string.smart_alarm_day_summary, relativeDay, title)
    val amber = dawnGlyphColors(DawnGlyphTone.Amber)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val time = alarmClockFormat.format(hero.due.atZone(zone))
            Box(Modifier.weight(1f)) {
                DawnRollingText(
                    text = time,
                    style = MaterialTheme.typography.displaySmall.tabularNumbers().copy(fontWeight = FontWeight.SemiBold),
                )
            }
            AlarmStatusPill(stringResource(R.string.smart_alarm_next_label), DawnGlyphTone.Teal)
        }
        Text(
            summary,
            modifier = Modifier.fillMaxWidth().background(
                Brush.horizontalGradient(listOf(amber.contentColor.copy(alpha = 0.12f), Color.Transparent)),
                RoundedCornerShape(8.dp),
            ).padding(horizontal = 8.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 模式、时间、提前量和暂停分别操作同一条规则。 */
@Composable
private fun AlarmRuleCard(
    rule: SmartAlarmRule,
    layoutRule: SmartAlarmRule,
    displayedUntil: LocalDate?,
    today: LocalDate,
    busy: Boolean,
    onRule: (SmartAlarmRule) -> Boolean,
    onTimeField: (AlarmTimeField) -> Unit,
) {
    val early = stringResource(R.string.smart_alarm_early)
    val first = stringResource(R.string.smart_alarm_first)
    val before = stringResource(R.string.smart_alarm_before)
    val fixed = stringResource(R.string.smart_alarm_fixed)
    val reducedMotion = LocalReducedMotion.current
    val latestRule by rememberUpdatedState(rule)
    val latestBusy by rememberUpdatedState(busy)
    val latestOnRule by rememberUpdatedState(onRule)
    val until = rule.pausedThrough?.takeIf { it >= today }
    val divider = rememberDawnSettingsSurfacePalette().divider

    DawnGroupCard(
        title = stringResource(R.string.smart_alarm_rule),
        trailing = if (layoutRule.enabled) null else {
            { AlarmStatusPill(stringResource(R.string.smart_alarm_applies_when_enabled), DawnGlyphTone.Neutral) }
        },
    ) {
        Column(
            Modifier.padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                AlarmModeSelector(
                    title = stringResource(R.string.smart_alarm_course_modes),
                    options = SmartAlarmCourseMode.entries,
                    selected = rule.courseMode,
                    enabled = !busy,
                    label = { if (it == SmartAlarmCourseMode.EARLY_CLASS) early else first },
                    onSelect = { onRule(rule.copy(courseMode = it)) },
                )
                val showCutoff = layoutRule.showsTimeField(AlarmTimeField.EARLY_CUTOFF)
                val cutoffIsCurrent = rule.showsTimeField(AlarmTimeField.EARLY_CUTOFF)
                DawnUnfold(expanded = showCutoff) {
                    DawnListRow(
                        title = stringResource(R.string.smart_alarm_cutoff_label),
                        trailingValue = alarmClockFormat.format(rule.earlyBefore),
                        showArrow = true,
                        enabled = !busy && showCutoff && cutoffIsCurrent,
                        onClick = { onTimeField(AlarmTimeField.EARLY_CUTOFF) },
                        modifier = Modifier.semantics { if (!cutoffIsCurrent) hideFromAccessibility() },
                    )
                }
            }
            Column {
                AlarmModeSelector(
                    title = stringResource(R.string.smart_alarm_wake_modes),
                    options = listOf(SmartAlarmTimeMode.BEFORE_CLASS, SmartAlarmTimeMode.FIXED_TIME),
                    selected = rule.timeMode,
                    enabled = !busy,
                    label = { if (it == SmartAlarmTimeMode.BEFORE_CLASS) before else fixed },
                    onSelect = { onRule(rule.copy(timeMode = it)) },
                )
                AnimatedContent(
                    targetState = layoutRule.timeMode,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    transitionSpec = {
                        DawnMotionTokens.cardTabTransform(reducedMotion)
                            .using(if (reducedMotion) null else SizeTransform(clip = false) { _, _ ->
                                DawnMotionTokens.cardSizeSpec(reducedMotion)
                            })
                    },
                    label = "alarmWakeModeContent",
                ) { mode ->
                    val active = mode == layoutRule.timeMode && mode == rule.timeMode
                    val enabled = active && !busy
                    Box(Modifier.fillMaxWidth().semantics { if (!active) hideFromAccessibility() }) {
                        when (mode) {
                            SmartAlarmTimeMode.FIXED_TIME -> DawnListRow(
                                title = stringResource(R.string.smart_alarm_fixed_label),
                                trailingValue = alarmClockFormat.format(rule.fixedTime),
                                showArrow = true,
                                enabled = enabled,
                                onClick = {
                                    if (!latestBusy && latestRule.timeMode == mode) onTimeField(AlarmTimeField.FIXED_TIME)
                                },
                            )
                            SmartAlarmTimeMode.BEFORE_CLASS -> AlarmLeadTime(
                                minutes = rule.minutesBefore,
                                enabled = enabled,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) { minutes ->
                                val current = latestRule
                                if (!latestBusy && current.timeMode == mode && current.minutesBefore == rule.minutesBefore) {
                                    latestOnRule(current.copy(minutesBefore = minutes))
                                }
                            }
                        }
                    }
                }
            }
        }
        DawnUnfold(expanded = layoutRule.enabled) {
            val pauseIsCurrent = rule.enabled && displayedUntil == until
            Column(Modifier.semantics { if (!pauseIsCurrent) hideFromAccessibility() }) {
                HorizontalDivider(thickness = DawnDesignTokens.ListHairline, color = divider)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tone = if (displayedUntil == null) DawnGlyphTone.Tertiary else DawnGlyphTone.Amber
                    DawnGlyphPlate(Icons.Rounded.DarkMode, tone, size = 32.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.smart_alarm_pause_label), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (displayedUntil == null) stringResource(R.string.smart_alarm_pause_detail)
                            else stringResource(R.string.smart_alarm_paused_until, displayedUntil.toString()),
                            style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AlarmPillAction(
                        stringResource(if (displayedUntil == null) R.string.smart_alarm_pause else R.string.smart_alarm_resume),
                        enabled = !busy && layoutRule.enabled && pauseIsCurrent,
                        tone = tone,
                    ) {
                        if (!latestBusy && latestRule.enabled && latestRule.pausedThrough == rule.pausedThrough) {
                            onRule(rule.copy(pausedThrough = if (until == null) today.plusDays(1) else null))
                        }
                    }
                }
            }
        }
    }
}

/** 两段选择只随规则改变选中项，加载、保存和刷新期间维持同一段数。 */
@Composable
private fun <T> AlarmModeSelector(
    title: String,
    options: List<T>,
    selected: T,
    enabled: Boolean,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DawnSegmentedControl(
            options = options,
            selectedIndex = options.indexOf(selected),
            labelOf = label,
            onSelect = { _, option -> if (option != selected) onSelect(option) },
            enabled = enabled,
        )
    }
}

/** 提前量沿用 0 到 180 的边界与 5 分钟步进；预设与步进走同一保存入口。 */
@Composable
private fun AlarmLeadTime(minutes: Int, enabled: Boolean, modifier: Modifier, onChange: (Int) -> Unit) {
    val resources = LocalContext.current.resources
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.smart_alarm_lead_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DawnRollingNumberText(
                    value = minutes,
                    format = { resources.getString(R.string.smart_alarm_lead_value, it) },
                    style = MaterialTheme.typography.titleLarge.tabularNumbers().copy(fontWeight = FontWeight.SemiBold),
                )
            }
            AlarmLeadStepper(minutes, enabled, onChange)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 260.dp && LocalDensity.current.fontScale < 1.3f) 4 else 2
            Column(Modifier.selectableGroup()) {
                alarmLeadPresets.chunked(columns).forEach { presets ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        presets.forEach { preset ->
                            AlarmLeadPreset(
                                minutes = preset,
                                selected = minutes == preset,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onClick = { if (minutes != preset) onChange(preset) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 40dp 胶囊内的两个步进动作各自拥有完整 48dp 热区。 */
@Composable
private fun AlarmLeadStepper(minutes: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Box {
        Box(Modifier.matchParentSize().padding(vertical = 4.dp).background(surfaces.block, CircleShape))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AlarmStepButton(
                Icons.Rounded.Remove, stringResource(R.string.smart_alarm_less), enabled && minutes >= 5,
            ) { onChange(minutes - 5) }
            Box(Modifier.size(width = 0.5.dp, height = 18.dp).background(surfaces.divider))
            AlarmStepButton(
                Icons.Rounded.Add, stringResource(R.string.smart_alarm_more), enabled && minutes <= 175,
            ) { onChange(minutes + 5) }
        }
    }
}

@Composable
private fun AlarmStepButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .dawnSettingsClickable(onClick, enabled = enabled, interactionSource = source, role = Role.Button)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, contentDescription = null,
            modifier = Modifier.size(18.dp).pressScale(source, enabled, pressedScale = 0.92f),
            tint = color.copy(alpha = if (enabled) 1f else 0.48f),
        )
    }
}

@Composable
private fun AlarmLeadPreset(minutes: Int, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feedback = LocalHapticFeedback.current
    val shape = RoundedCornerShape(12.dp)
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val container by animateColorAsState(
        if (selected) scheme.primaryContainer else rememberDawnSettingsSurfacePalette().block,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "alarmPresetContainer",
    )
    val outline by animateColorAsState(
        if (selected) scheme.primary.copy(alpha = 0.65f) else Color.Transparent,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "alarmPresetOutline",
    )
    val spoken = stringResource(R.string.smart_alarm_minutes, minutes)
    Box(
        modifier.heightIn(min = 48.dp).clip(shape).selectable(
            selected = selected, enabled = enabled, interactionSource = source,
            indication = rememberDawnPressIndication(), role = Role.RadioButton,
        ) {
            if (!selected) {
                feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
        }.semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 38.dp)
                .background(container, shape).border(1.dp, outline, shape).padding(horizontal = 4.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.smart_alarm_minute_preset, minutes),
                modifier = Modifier.clearAndSetSemantics {},
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 视觉胶囊保持紧凑，外层提供 48dp 点击热区。 */
@Composable
private fun AlarmPillAction(
    label: String,
    enabled: Boolean,
    tone: DawnGlyphTone = DawnGlyphTone.Neutral,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val colors = dawnGlyphColors(tone)
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(CircleShape)
            .dawnSettingsClickable(onClick, enabled = enabled, interactionSource = source, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = 34.dp).pressScale(source, enabled, pressedScale = 0.95f)
                .background(colors.containerColor, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = colors.contentColor.copy(alpha = if (enabled) 1f else 0.48f),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun AlarmTimeSheet(
    field: AlarmTimeField,
    initial: LocalTime,
    busy: Boolean,
    onClose: () -> Unit,
    onConfirm: (LocalTime) -> Unit,
) {
    var chosen by remember(initial) { mutableStateOf(initial) }
    val source = remember { MutableInteractionSource() }
    DawnFormSheet(
        title = stringResource(if (field == AlarmTimeField.EARLY_CUTOFF)
            R.string.smart_alarm_cutoff_label else R.string.smart_alarm_fixed_label),
        onDismissRequest = onClose,
        actions = { enabled ->
            Button(
                onClick = { onConfirm(chosen) },
                enabled = enabled && !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(source, enabled && !busy),
                interactionSource = source,
            ) {
                Text(stringResource(R.string.smart_alarm_confirm_time))
            }
        },
    ) {
        key(initial) {
            WheelTimePicker(initialTime = initial, onTimeChanged = { chosen = it }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 全部就绪时允许折叠，有缺项时直接展开对应系统设置入口。 */
@Composable
private fun AlarmPermissionsCard(
    permissions: AlarmPermissions,
    onExact: () -> Unit,
    onNotifications: () -> Unit,
    onFullScreen: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val readyCount = listOf(permissions.exact, permissions.notifications, permissions.fullScreen).count { it }
    val allReady = readyCount == 3
    val reducedMotion = LocalReducedMotion.current
    val summaryTone = when {
        allReady -> DawnGlyphTone.Teal
        !permissions.exact || !permissions.notifications -> DawnGlyphTone.Danger
        else -> DawnGlyphTone.Amber
    }
    DawnGroupCard(
        title = stringResource(R.string.smart_alarm_permissions),
        trailing = {
            AlarmStatusPill(
                label = if (allReady) stringResource(R.string.smart_alarm_permissions_ready_summary)
                else stringResource(R.string.smart_alarm_permissions_partial, readyCount, 3),
                tone = summaryTone,
            )
        },
    ) {
        if (allReady) {
            val action = stringResource(if (expanded) R.string.smart_alarm_collapse else R.string.smart_alarm_expand)
            val degrees by animateFloatAsState(
                if (expanded) 180f else 0f,
                animationSpec = if (reducedMotion) snap() else DawnMotionTokens.unfoldSpring(),
                label = "alarmPermissionsExpand",
            )
            DawnListRow(
                title = stringResource(R.string.smart_alarm_all_ready),
                icon = Icons.Rounded.VerifiedUser,
                iconTone = DawnGlyphTone.Teal,
                showDivider = expanded,
                trailing = {
                    Icon(
                        Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = degrees },
                    )
                },
                onClick = { expanded = !expanded },
                modifier = Modifier.semantics { onClick(label = action, action = null) },
            )
        }
        DawnUnfold(expanded = expanded || !allReady) {
            Column {
                AlarmPermission(
                    stringResource(R.string.smart_alarm_exact_label),
                    permissions.exact,
                    stringResource(R.string.smart_alarm_exact_missing),
                    DawnHealthTone.BLOCKED,
                    showDivider = true,
                    onSettings = onExact,
                )
                AlarmPermission(
                    stringResource(R.string.smart_alarm_notification_label),
                    permissions.notifications,
                    stringResource(R.string.smart_alarm_notice_missing),
                    DawnHealthTone.BLOCKED,
                    showDivider = true,
                    onSettings = onNotifications,
                )
                AlarmPermission(
                    stringResource(R.string.smart_alarm_fsi_label),
                    permissions.fullScreen,
                    stringResource(R.string.smart_alarm_fsi_missing),
                    DawnHealthTone.ATTENTION,
                    showDivider = false,
                    onSettings = onFullScreen.takeIf { Build.VERSION.SDK_INT >= 34 },
                )
            }
        }
    }
}

@Composable
private fun AlarmPermission(
    title: String,
    ready: Boolean,
    missing: String,
    missingTone: DawnHealthTone,
    showDivider: Boolean,
    onSettings: (() -> Unit)?,
) {
    DawnHealthCheckRow(
        title = title,
        status = stringResource(if (ready) R.string.smart_alarm_permission_ready else R.string.smart_alarm_permission_missing),
        tone = if (ready) DawnHealthTone.READY else missingTone,
        detail = missing.takeUnless { ready },
        actionLabel = if (ready) null else stringResource(R.string.smart_alarm_permission_settings),
        onAction = onSettings.takeUnless { ready },
        grouped = true,
        showDivider = showDivider,
    )
}

/** 日期单独固定对齐，重算期间其余两列只占位。 */
@Composable
private fun AlarmDayRow(
    day: AlarmDay,
    zone: ZoneId,
    today: LocalDate,
    canSkip: Boolean,
    busy: Boolean,
    recalculating: Boolean,
    onSkip: () -> Unit,
) {
    val time = day.dueAt?.atZone(zone)?.let(alarmClockFormat::format)
    val title = day.target?.title?.takeIf(String::isNotBlank)
    val hasDetails = time != null || title != null
    val actionVisible = canSkip && (day.phase.isScheduled || day.phase == AlarmPhase.SKIPPED)
    val actionEnabled = actionVisible && !busy && !recalculating
    val latestDay by rememberUpdatedState(day)
    val latestActionEnabled by rememberUpdatedState(actionEnabled)
    val isToday = day.date == today
    val colors = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(day.date, locale) { DateTimeFormatter.ofPattern("MM/dd", locale).format(day.date) }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 3.dp)) {
        val largeText = LocalDensity.current.fontScale >= 1.3f
        val compact = maxWidth < 290.dp || largeText
        val details: @Composable (Modifier) -> Unit = { modifier ->
            AlarmDayDetails(time, title, day.phase, modifier.hidePlanDuringRecalculation(recalculating))
        }
        val actions: @Composable (Modifier) -> Unit = { modifier ->
            Row(
                modifier.hidePlanDuringRecalculation(recalculating),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlarmDayStatus(day.phase, Modifier.weight(1f, fill = false))
                if (actionVisible) {
                    AlarmPillAction(
                        stringResource(if (day.phase == AlarmPhase.SKIPPED) R.string.smart_alarm_restore_day else R.string.smart_alarm_skip),
                        enabled = actionEnabled,
                        tone = if (day.phase == AlarmPhase.SKIPPED) DawnGlyphTone.Amber else DawnGlyphTone.Neutral,
                    ) {
                        if (latestActionEnabled && latestDay == day) onSkip()
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(if (largeText) Modifier.widthIn(min = 56.dp) else Modifier.width(80.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (isToday) Box(Modifier.size(5.dp).background(colors.primary, CircleShape))
                    Text(
                        alarmRelativeDay(day.date, today),
                        color = if (isToday) colors.primary else surfaces.onSurface,
                        fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(date, style = MaterialTheme.typography.labelSmall.tabularNumbers(), color = colors.onSurfaceVariant)
            }
            if (compact) {
                Column(Modifier.weight(1f)) {
                    if (hasDetails) details(Modifier.fillMaxWidth())
                    actions(Modifier.fillMaxWidth())
                }
            } else {
                if (hasDetails) details(Modifier.weight(1f))
                actions(if (hasDetails) Modifier.widthIn(max = 168.dp) else Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AlarmDayDetails(time: String?, title: String?, phase: AlarmPhase, modifier: Modifier) {
    val muted = phase == AlarmPhase.SKIPPED || phase == AlarmPhase.PAUSED
    val detailsColor = MaterialTheme.colorScheme.onSurfaceVariant
    val reducedMotion = LocalReducedMotion.current
    val timeColor by animateColorAsState(
        if (muted) detailsColor else rememberDawnSettingsSurfacePalette().onSurface,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "alarmDayTimeColor",
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (time != null) Text(
            time,
            color = timeColor,
            style = MaterialTheme.typography.titleMedium.tabularNumbers(),
            textDecoration = if (muted) TextDecoration.LineThrough else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (title != null) Text(
            title,
            style = MaterialTheme.typography.bodySmall,
            color = detailsColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 只切换被动状态胶囊，跳过与恢复按钮始终绑定当前日期状态。 */
@Composable
private fun AlarmDayStatus(phase: AlarmPhase, modifier: Modifier) {
    val reducedMotion = LocalReducedMotion.current
    AnimatedContent(
        targetState = phase,
        modifier = modifier,
        transitionSpec = {
            DawnMotionTokens.cardMicroFadeTransform(reducedMotion)
        },
        label = "alarmDayPhase",
    ) { shown ->
        val label = when (shown) {
            AlarmPhase.DISABLED -> R.string.smart_alarm_day_disabled
            AlarmPhase.NO_CLASS -> R.string.smart_alarm_day_no_class
            AlarmPhase.SKIPPED -> R.string.smart_alarm_day_skipped
            else -> phaseLabel(shown)
        }
        Box(Modifier.semantics { if (shown != phase) hideFromAccessibility() }) {
            AlarmStatusPill(stringResource(label), phaseTone(shown))
        }
    }
}

@Composable
private fun alarmRelativeDay(date: LocalDate, today: LocalDate): String = when (date) {
    today -> stringResource(R.string.smart_alarm_today)
    today.plusDays(1) -> stringResource(R.string.smart_alarm_tomorrow)
    else -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, LocalConfiguration.current.locales[0])
}

@Composable
internal fun AlarmStatusPill(label: String, tone: DawnGlyphTone) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    if (tone == DawnGlyphTone.Neutral) {
        DawnStatusPill(label, surfaces.block, scheme.onSurfaceVariant)
    } else {
        val colors = dawnGlyphColors(tone)
        DawnStatusPill(label, colors.containerColor, colors.contentColor)
    }
}

internal fun phaseTone(phase: AlarmPhase): DawnGlyphTone = when (phase) {
    AlarmPhase.READY, AlarmPhase.RINGING -> DawnGlyphTone.Teal
    AlarmPhase.SKIPPED, AlarmPhase.PAUSED, AlarmPhase.SNOOZED, AlarmPhase.NEEDS_TIMES -> DawnGlyphTone.Amber
    AlarmPhase.MISSED, AlarmPhase.DELIVERY_FAILED, AlarmPhase.UNVERIFIED -> DawnGlyphTone.Danger
    else -> DawnGlyphTone.Neutral
}

internal fun phaseLabel(phase: AlarmPhase): Int = when (phase) {
    AlarmPhase.DISABLED -> R.string.smart_alarm_state_disabled
    AlarmPhase.SKIPPED -> R.string.smart_alarm_state_skipped
    AlarmPhase.PAUSED -> R.string.smart_alarm_state_paused
    AlarmPhase.NO_CLASS -> R.string.smart_alarm_state_no_class
    AlarmPhase.CANCELED -> R.string.smart_alarm_state_canceled
    AlarmPhase.NEEDS_TIMES -> R.string.smart_alarm_state_needs_times
    AlarmPhase.OUTSIDE_RULE -> R.string.smart_alarm_state_outside
    AlarmPhase.PAST -> R.string.smart_alarm_state_past
    AlarmPhase.READY -> R.string.smart_alarm_state_planned
    AlarmPhase.SNOOZED -> R.string.smart_alarm_state_snoozed
    AlarmPhase.RINGING -> R.string.smart_alarm_ringing
    AlarmPhase.FINISHED -> R.string.smart_alarm_state_finished
    AlarmPhase.MISSED -> R.string.smart_alarm_state_missed
    AlarmPhase.DELIVERY_FAILED -> R.string.smart_alarm_delivery_failed_label
    AlarmPhase.UNVERIFIED -> R.string.smart_alarm_unverified_label
}
