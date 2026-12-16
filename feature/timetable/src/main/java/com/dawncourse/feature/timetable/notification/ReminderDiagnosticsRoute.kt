package com.dawncourse.feature.timetable.notification

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.core.domain.model.TriggerPrecision
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.timetable.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/** 一次诊断读取的状态及用户主动操作的结果。 */
data class ReminderDiagnosticsUiState(
    val snapshot: ReminderDiagnosticsSnapshot? = null,
    val busy: Boolean = false,
    @StringRes val messageRes: Int? = null,
)

/** 诊断页只通过 ViewModel 访问权限、通知和 WorkManager 对账能力。 */
@HiltViewModel
class ReminderDiagnosticsViewModel @Inject constructor(
    private val diagnostics: ReminderDiagnostics,
) : ViewModel() {
    private val _state = MutableStateFlow(ReminderDiagnosticsUiState())
    val state = _state.asStateFlow()

    fun refresh() = runAction()

    fun sendTest() = runAction {
        when (diagnostics.sendTestNotification()) {
            TestReminderResult.SUBMITTED -> R.string.diagnostics_test_submitted
            TestReminderResult.PERMISSION_DENIED -> R.string.diagnostics_allow_notifications
            TestReminderResult.CHANNEL_DISABLED -> R.string.diagnostics_allow_reminder_channel
            TestReminderResult.FAILED -> R.string.diagnostics_test_failed
        }
    }

    fun reconcile() = runAction {
        if (diagnostics.reconcile()) R.string.diagnostics_reconcile_requested else R.string.diagnostics_reconcile_failed
    }

    fun startFollowedTest() = runAction {
        when (diagnostics.startFollowedTest()) {
            FollowedTestResult.SUBMITTED -> R.string.diagnostics_live_test_submitted
            FollowedTestResult.REAL_SESSION_ACTIVE -> R.string.diagnostics_real_session_active
            FollowedTestResult.PERMISSION_DENIED -> R.string.diagnostics_allow_notifications
            FollowedTestResult.CHANNEL_DISABLED -> R.string.diagnostics_allow_follow_channel
            FollowedTestResult.FAILED -> R.string.diagnostics_live_test_failed
        }
    }

    fun endFollowedTest() {
        val token = _state.value.snapshot?.followedNotification?.testToken ?: return
        runAction {
            if (diagnostics.endFollowedTest(token)) R.string.diagnostics_live_test_ended else R.string.diagnostics_live_test_already_ended
        }
    }

    fun unableToOpenSettings() {
        _state.update { it.copy(messageRes = R.string.diagnostics_settings_unavailable) }
    }

    private fun runAction(action: suspend () -> Int? = { null }) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, messageRes = null) }
        viewModelScope.launch {
            val result = runSuspendCatching { action() to diagnostics.read() }
            _state.update { previous ->
                result.fold(
                    onSuccess = { (message, snapshot) -> ReminderDiagnosticsUiState(snapshot, messageRes = message) },
                    onFailure = { previous.copy(busy = false, messageRes = R.string.diagnostics_load_failed) },
                )
            }
        }
    }
}

/** app 导航可直接调用的 Material3 诊断页。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderDiagnosticsRoute(
    onBack: () -> Unit,
    viewModel: ReminderDiagnosticsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val testEndsAt = state.snapshot?.followedNotification?.testEndsAt
    LaunchedEffect(testEndsAt) {
        if (testEndsAt != null) {
            delay(Duration.between(Instant.now(), testEndsAt).toMillis().coerceAtLeast(1L) + 1L)
            viewModel.refresh()
        }
    }
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        if (lifecycle == null) viewModel.refresh() else lifecycle.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val openSystemSettings: (Intent) -> Unit = { intent ->
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            viewModel.unableToOpenSettings()
        } catch (_: SecurityException) {
            viewModel.unableToOpenSettings()
        }
    }

    val surfaces = rememberDawnSurfacePalette()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = surfaces.pageBackground,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.timetable_back))
                    }
                },
                actions = {
                    TextButton(onClick = viewModel::refresh, enabled = !state.busy) {
                        Text(stringResource(R.string.diagnostics_refresh))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.pageBackground,
                    scrolledContainerColor = surfaces.pageBackground,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 用扣除系统边距前的窗口宽度判定断点，内容居中时仍避让系统栏。
            val contentWidth = if (maxWidth >= 840.dp) Modifier.widthIn(max = 600.dp) else Modifier
            Column(
                Modifier.align(Alignment.TopCenter).padding(padding).then(contentWidth).fillMaxWidth().fillMaxHeight(),
            ) {
                DiagnosticsMessage(state.messageRes)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.snapshot?.let { snapshot ->
                        DawnSectionCard(title = stringResource(R.string.diagnostics_permissions)) {
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_notifications),
                                stringResource(when {
                                    !snapshot.notificationsAllowed -> R.string.diagnostics_notifications_disabled
                                    !snapshot.reminderChannelAllowed -> R.string.diagnostics_reminder_channel_disabled
                                    else -> R.string.diagnostics_reminders_allowed
                                }),
                                status = snapshot.notificationsAllowed && snapshot.reminderChannelAllowed,
                                icon = Icons.Filled.Notifications,
                            ) {
                                openSystemSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                            }
                            HorizontalDivider(color = surfaces.divider)
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_exact_alarm),
                                stringResource(if (snapshot.exactAlarmsAllowed) R.string.diagnostics_permission_granted
                                    else R.string.diagnostics_exact_alarm_fallback),
                                status = snapshot.exactAlarmsAllowed,
                                icon = Icons.Filled.Alarm,
                                settings = if (snapshot.exactAlarmsAllowed) null else {
                                    {
                                        openSystemSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                            .setData(Uri.fromParts("package", context.packageName, null)))
                                    }
                                },
                            )
                            HorizontalDivider(color = surfaces.divider)
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_dnd_permission),
                                stringResource(if (snapshot.interruptionPolicyAllowed) R.string.diagnostics_permission_granted
                                    else R.string.diagnostics_permission_denied),
                                status = snapshot.interruptionPolicyAllowed,
                                icon = Icons.Filled.DoNotDisturb,
                            ) {
                                openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                            }
                        }
                        val next = snapshot.nextScheduledReminder
                        val unavailable = when {
                            snapshot.dataReadiness == OperationalDataReadiness.STARTING -> R.string.diagnostics_preparing
                            snapshot.dataReadiness == OperationalDataReadiness.RECOVERY_REQUIRED -> R.string.diagnostics_recovery_required
                            next == null -> R.string.diagnostics_no_reminder
                            else -> null
                        }
                        DawnSectionCard(title = stringResource(R.string.diagnostics_next_reminder)) {
                            if (unavailable != null) {
                                Text(stringResource(unavailable), style = MaterialTheme.typography.titleMedium)
                            } else if (next != null) {
                                val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
                                    .format(next.triggerAt)
                                val precision = if (next.precision == TriggerPrecision.EXACT) R.string.diagnostics_exact
                                    else R.string.diagnostics_inexact
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(time, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.tabularNumbers())
                                    DawnStatusPill(
                                        stringResource(precision),
                                        MaterialTheme.colorScheme.secondaryContainer,
                                        MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                        val followed = snapshot.followedNotification
                        val xiaomiBuild = listOfNotNull(
                            "OS2".takeIf { followed.os2AuthorizedBuild },
                            "OS3".takeIf { followed.os3AuthorizedBuild },
                        ).joinToString(" / ").ifEmpty { stringResource(R.string.diagnostics_xiaomi_build_unavailable) }
                        val supported = stringResource(if (followed.islandSupported) R.string.diagnostics_island_supported
                            else R.string.diagnostics_island_unavailable)
                        val focus = if (followed.focusAllowed) R.string.diagnostics_focus_enabled else R.string.diagnostics_focus_unavailable
                        DawnSectionCard(title = stringResource(R.string.diagnostics_live_capabilities)) {
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_xiaomi_focus),
                                stringResource(R.string.diagnostics_xiaomi_detail, followed.xiaomiProtocol, supported, xiaomiBuild),
                                badge = stringResource(focus),
                            )
                            HorizontalDivider(color = surfaces.divider)
                            val promotion = when {
                                followed.sdk < 36 -> R.string.diagnostics_android_unavailable
                                followed.canPostPromoted -> R.string.diagnostics_android_request_allowed
                                else -> R.string.diagnostics_android_request_denied
                            }
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_android_live),
                                stringResource(R.string.diagnostics_android_requirement),
                                badge = stringResource(promotion),
                            )
                            HorizontalDivider(color = surfaces.divider)
                            val submitted = followed.submittedRoute
                            val route = stringResource(followedRouteResource(submitted ?: followed.availableRoute))
                            val status = when (followed.promoted) {
                                true -> R.string.diagnostics_promoted
                                false -> R.string.diagnostics_not_promoted
                                null -> R.string.diagnostics_promotion_unknown
                            }
                            DiagnosticsRow(
                                stringResource(R.string.diagnostics_live_route),
                                stringResource(
                                    if (submitted != null) R.string.diagnostics_submitted_route else R.string.diagnostics_available_route,
                                    route,
                                ),
                                badge = stringResource(status),
                            )
                        }
                    }
                    DiagnosticsTools(viewModel, state.busy, testEndsAt != null)
                }
            }
        }
    }
}

@StringRes
private fun followedRouteResource(route: FollowedNotificationRoute): Int = when (route) {
    FollowedNotificationRoute.HYPER_OS_2 -> R.string.diagnostics_hyper_os_2
    FollowedNotificationRoute.HYPER_OS_3 -> R.string.diagnostics_hyper_os_3
    FollowedNotificationRoute.ANDROID_LIVE_UPDATE -> R.string.diagnostics_android_live
    FollowedNotificationRoute.STANDARD -> R.string.diagnostics_standard_notification
}

/** 顶部是唯一的操作反馈，保留文字直到退场结束，并只播报当前结果。 */
@Composable
private fun DiagnosticsMessage(@StringRes message: Int?) {
    var lastMessage by remember { mutableStateOf<Int?>(null) }
    SideEffect { if (message != null) lastMessage = message }
    val reduced = LocalReducedMotion.current
    val fadeDuration = if (reduced) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_QUICK_MS
    AnimatedVisibility(
        visible = message != null,
        enter = if (reduced) fadeIn(tween(fadeDuration))
            else fadeIn(tween(fadeDuration)) + expandVertically(DawnMotionTokens.smoothSpring()),
        exit = if (reduced) fadeOut(tween(fadeDuration))
            else fadeOut(tween(fadeDuration)) + shrinkVertically(DawnMotionTokens.snappySpring()),
    ) {
        val displayed = message ?: lastMessage
        if (displayed != null) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { if (message != null) liveRegion = LiveRegionMode.Polite else hideFromAccessibility() },
            ) {
                Text(stringResource(displayed), Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** 四个自检入口沿用原有运行条件，同排的按钮随最长标签等高。 */
@Composable
private fun DiagnosticsTools(viewModel: ReminderDiagnosticsViewModel, busy: Boolean, hasTest: Boolean) {
    val send = remember { MutableInteractionSource() }
    val reconcile = remember { MutableInteractionSource() }
    val start = remember { MutableInteractionSource() }
    val end = remember { MutableInteractionSource() }
    DawnSectionCard(title = stringResource(R.string.diagnostics_tools)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = viewModel::sendTest, enabled = !busy, interactionSource = send,
                modifier = Modifier.weight(1f).fillMaxHeight().pressScale(send, !busy),
            ) { Text(stringResource(R.string.diagnostics_test_notification)) }
            Button(
                onClick = viewModel::reconcile, enabled = !busy, interactionSource = reconcile,
                modifier = Modifier.weight(1f).fillMaxHeight().pressScale(reconcile, !busy),
            ) { Text(stringResource(R.string.diagnostics_reschedule)) }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = viewModel::startFollowedTest, enabled = !busy && !hasTest, interactionSource = start,
                modifier = Modifier.weight(1f).fillMaxHeight().pressScale(start, !busy && !hasTest),
            ) { Text(stringResource(R.string.diagnostics_test_live)) }
            OutlinedButton(
                onClick = viewModel::endFollowedTest, enabled = !busy && hasTest, interactionSource = end,
                modifier = Modifier.weight(1f).fillMaxHeight().pressScale(end, !busy && hasTest),
            ) { Text(stringResource(R.string.diagnostics_end_test)) }
        }
    }
}

/** 展示设备状态，并保留原有系统设置入口与门禁。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticsRow(title: String, detail: String, status: Boolean? = null, icon: ImageVector? = null, badge: String? = null, settings: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (status != null || badge != null || settings != null) {
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (status != null) DawnStatusPill(
                    text = stringResource(if (status) R.string.diagnostics_enabled else R.string.diagnostics_attention),
                    containerColor = if (status) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                    contentColor = if (status) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                )
                if (badge != null) DawnStatusPill(
                    text = badge,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (settings != null) TextButton(onClick = settings) { Text(stringResource(R.string.diagnostics_settings)) }
            }
        }
    }
}
