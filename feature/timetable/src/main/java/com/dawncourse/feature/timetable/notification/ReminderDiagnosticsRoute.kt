package com.dawncourse.feature.timetable.notification

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.TriggerPrecision
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.util.runSuspendCatching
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
    val message: String? = null,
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
            TestReminderResult.SUBMITTED -> "已提交测试通知"
            TestReminderResult.PERMISSION_DENIED -> "请先允许破晓发送通知"
            TestReminderResult.CHANNEL_DISABLED -> "请先开启课程提醒通知类别"
            TestReminderResult.FAILED -> "测试通知发送失败"
        }
    }

    fun reconcile() = runAction {
        if (diagnostics.reconcile()) "已请求重排，可刷新查看最新记录" else "重排请求未入队"
    }

    fun startFollowedTest() = runAction {
        when (diagnostics.startFollowedTest()) {
            FollowedTestResult.SUBMITTED -> "已提交实况测试，将在 90 秒内自动结束"
            FollowedTestResult.REAL_SESSION_ACTIVE -> "本节课正在关注中，请先结束关注"
            FollowedTestResult.PERMISSION_DENIED -> "请先允许破晓发送通知"
            FollowedTestResult.CHANNEL_DISABLED -> "请先开启关注课程通知类别"
            FollowedTestResult.FAILED -> "实况测试提交失败"
        }
    }

    fun endFollowedTest() {
        val token = _state.value.snapshot?.followedNotification?.testToken ?: return
        runAction {
            if (diagnostics.endFollowedTest(token)) "已结束实况测试" else "此实况测试已结束"
        }
    }

    fun unableToOpenSettings() {
        _state.update { it.copy(message = "此设备无法打开对应的系统设置") }
    }

    private fun runAction(action: suspend () -> String? = { null }) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val result = runSuspendCatching { action() to diagnostics.read() }
            _state.update { previous ->
                result.fold(
                    onSuccess = { (message, snapshot) -> ReminderDiagnosticsUiState(snapshot, message = message) },
                    onFailure = { previous.copy(busy = false, message = "读取运行状态失败，请刷新重试") },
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
    val state by viewModel.state.collectAsState()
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

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("提醒与运行诊断") },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            },
            actions = { TextButton(onClick = viewModel::refresh, enabled = !state.busy) { Text("刷新") } },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val snapshot = state.snapshot
            if (snapshot != null) {
                DiagnosticsRow("通知", when {
                    !snapshot.notificationsAllowed -> "未授权或已关闭"
                    !snapshot.reminderChannelAllowed -> "课程提醒类别已关闭"
                    else -> "允许发送提醒"
                }) {
                    openSystemSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                DiagnosticsRow(
                    "精确闹钟",
                    if (snapshot.exactAlarmsAllowed) "已允许" else "未授权，使用非精确闹钟",
                    if (snapshot.exactAlarmsAllowed) null else {
                        {
                            openSystemSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                .setData(Uri.fromParts("package", context.packageName, null)))
                        }
                    },
                )
                DiagnosticsRow("勿扰授权", if (snapshot.interruptionPolicyAllowed) "已允许" else "未授权") {
                    openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
                val next = snapshot.nextScheduledReminder
                val nextLabel = when {
                    snapshot.dataReadiness == OperationalDataReadiness.STARTING -> "正在准备课表数据"
                    snapshot.dataReadiness == OperationalDataReadiness.RECOVERY_REQUIRED -> "课表数据需要恢复"
                    next == null -> "暂无已登记的提醒"
                    else -> {
                        val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
                            .format(next.triggerAt)
                        val precision = if (next.precision == TriggerPrecision.EXACT) "精确" else "非精确"
                        "$time · $precision"
                    }
                }
                DiagnosticsRow("下一条提醒", nextLabel)
                val followed = snapshot.followedNotification
                val xiaomiBuild = listOfNotNull(
                    "OS2".takeIf { followed.os2AuthorizedBuild },
                    "OS3".takeIf { followed.os3AuthorizedBuild },
                ).joinToString("、").ifEmpty { "未配置或签名不匹配" }
                val supported = if (followed.islandSupported) "支持系统岛" else "未检测到系统岛"
                val focus = if (followed.focusAllowed) "焦点通知已开启" else "焦点通知未开启或不可用"
                DiagnosticsRow("小米焦点通知", "协议 ${followed.xiaomiProtocol} · $supported · $focus\n构建授权条件 $xiaomiBuild")
                val promotion = when {
                    followed.sdk < 36 -> "需 Android 16 或以上"
                    followed.canPostPromoted -> "系统允许请求提升"
                    else -> "系统未允许请求提升"
                }
                DiagnosticsRow("Android 实况更新", promotion)
                val route = followed.submittedRoute?.let { "已提交 ${followedRouteLabel(it)}" }
                    ?: "可选路线 ${followedRouteLabel(followed.availableRoute)}"
                val status = when (followed.promoted) {
                    true -> "系统已提升"
                    false -> "当前无 Android 提升标记"
                    null -> "当前无可读提升状态"
                }
                DiagnosticsRow("实况选路", "$route · $status\n小米岛显示以设备观察为准")
            }
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::sendTest, enabled = !state.busy) { Text("测试通知") }
                Button(onClick = viewModel::reconcile, enabled = !state.busy) { Text("重新排程") }
            }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::startFollowedTest, enabled = !state.busy && testEndsAt == null) {
                    Text("测试实况")
                }
                OutlinedButton(onClick = viewModel::endFollowedTest, enabled = !state.busy && testEndsAt != null) {
                    Text("结束测试")
                }
            }
            state.message?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun followedRouteLabel(route: FollowedNotificationRoute): String = when (route) {
    FollowedNotificationRoute.HYPER_OS_2 -> "HyperOS 2 焦点通知"
    FollowedNotificationRoute.HYPER_OS_3 -> "HyperOS 3 超级岛"
    FollowedNotificationRoute.ANDROID_LIVE_UPDATE -> "Android 实况更新"
    FollowedNotificationRoute.STANDARD -> "普通通知"
}

/** 展示设备状态，并按需提供系统设置入口。 */
@Composable
private fun DiagnosticsRow(title: String, detail: String, settings: (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = if (settings == null) null else {{ TextButton(onClick = settings) { Text("系统设置") } }},
    )
    HorizontalDivider()
}
