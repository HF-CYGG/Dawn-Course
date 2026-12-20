package com.dawncourse.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.feedback.DawnFeedbackController
import com.dawncourse.core.ui.feedback.DawnFeedbackHost
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnTheme
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 启动器创建或重新配置一个已绑定的 Glance 组件。 */
class WidgetConfigurationActivity : ComponentActivity() {
    private val feedback = DawnFeedbackController()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        val appContext = applicationContext
        if (!belongsToWidgetProvider(appContext, id)) {
            finish()
            return
        }

        val factory = viewModelFactory { initializer { WidgetConfigurationViewModel() } }
        val configuration = ViewModelProvider(this, factory)[WidgetConfigurationViewModel::class.java]
        fun dismissConfiguration() {
            if (configuration.canDismiss) finish()
        }
        fun refreshExistingWidget() {
            if (isFinishing) return
            configuration.refresh {
                // 刷新前重新校验实例，用户可能已在桌面移除它。
                if (!belongsToWidgetProvider(appContext, id)) return@refresh false
                WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait(appContext)
                true
            }
        }
        val onRefresh = if (intent.action == ACTION_RECONFIGURE) ::refreshExistingWidget else null
        onBackPressedDispatcher.addCallback(this) { dismissConfiguration() }
        configuration.load { readWidgetConfiguration(appContext, id) }

        // 主题独立读取偏好，首帧仍可用默认主题显示配置进度。
        val themeSettings = flow {
            val entryPoint = EntryPointAccessors.fromApplication(appContext, DawnWidget.WidgetEntryPoint::class.java)
            emitAll(entryPoint.settingsRepository().settings)
        }.flowWithLifecycle(lifecycle)
        setContent {
            val settings by themeSettings.collectAsState(initial = AppSettings())
            val darkTheme = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            DawnTheme(appSettings = settings, darkTheme = darkTheme) {
                DawnFeedbackHost(feedback) {
                    // 旋转后由当前宿主交付结果。失败提示只在 Activity 已可见时开始计时。
                    LaunchedEffect(configuration) {
                        repeatOnLifecycle(Lifecycle.State.STARTED) {
                            val outcome = configuration.state.filterIsInstance<WidgetConfigurationState.Finished>().first()
                            if (isFinishing) return@repeatOnLifecycle
                            when (outcome) {
                                WidgetConfigurationState.Finished.SAVED -> setResult(RESULT_OK, result)
                                WidgetConfigurationState.Finished.INVALID_WIDGET -> Unit
                                WidgetConfigurationState.Finished.FAILED -> {
                                    feedback.showToast(getString(R.string.widget_config_failed), FeedbackKind.ERROR)
                                        .awaitDismissed()
                                }
                            }
                            // 退到后台也会清除提示。此时等下次前台重新显示，再完成取消结果。
                            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isFinishing) finish()
                        }
                    }
                    val state by configuration.state.collectAsState()
                    if (state is WidgetConfigurationState.Finished) {
                        Box(Modifier.fillMaxSize())
                    } else {
                        WidgetConfigurationDialog(
                            form = state as? WidgetConfigurationState.Editing,
                            onProfileSelect = configuration::selectProfile,
                            onPurposeSelect = configuration::selectPurpose,
                            onCancel = ::dismissConfiguration,
                            onRefresh = onRefresh,
                            onSave = {
                                if (!isFinishing) {
                                    configuration.save { glanceId, draft ->
                                        saveWidgetConfiguration(appContext, id, glanceId, draft)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val ACTION_RECONFIGURE = "com.dawncourse.widget.RECONFIGURE"

        /** 齿轮按组件实例启动独立任务，宿主首次添加仍使用系统配送的配置 Intent。 */
        fun intentFor(context: Context, id: Int): Intent = Intent(context, WidgetConfigurationActivity::class.java)
            .setAction(ACTION_RECONFIGURE)
            .setData(Uri.parse("dawncourse://widget-config/$id"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_TASK_ON_HOME)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
    }
}

/** 使用精确组件身份核对宿主提供的实例 ID，保存写入前再核对一次。 */
private fun belongsToWidgetProvider(context: Context, id: Int): Boolean {
    val provider = ComponentName(context, DawnWidgetReceiver::class.java)
    return id != AppWidgetManager.INVALID_APPWIDGET_ID &&
        AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider == provider
}

/** 先读取原绑定；课表来源未就绪或超时后，原绑定仍是默认草稿。 */
private suspend fun readWidgetConfiguration(context: Context, id: Int): WidgetConfigurationState.Editing {
    val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(id)
    val previous = WidgetBinding.readFrom(getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId))
    val entryPoint = EntryPointAccessors.fromApplication(context, DawnWidget.WidgetEntryPoint::class.java)
    val profiles = withTimeoutOrNull(1_500L) {
        if (entryPoint.operationalDataGate().awaitReadiness(1_400L) == OperationalDataReadiness.READY) {
            entryPoint.timetableProfileRepository().observeProfiles().first().map { it.id to it.name }
        } else {
            null
        }
    }
    return WidgetConfigurationState.Editing(glanceId, previous.profileId, profiles, draft = previous)
}

/** 保持原提交顺序，先使旧解析失去发布资格，再安排可在 Activity 关闭后继续的桌面更新。 */
private suspend fun saveWidgetConfiguration(
    context: Context,
    id: Int,
    glanceId: GlanceId,
    binding: WidgetBinding,
): Boolean {
    if (!belongsToWidgetProvider(context, id)) return false
    updateAppWidgetState(context, glanceId) { binding.writeTo(it) }
    WidgetSyncManager.invalidateRefreshes()
    DawnWidget().update(context, glanceId)
    WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait(context)
    return true
}

/** 保存与手动刷新共用互斥状态，分别显示任务进度。 */
private enum class WidgetConfigurationOperation(@StringRes val progressLabel: Int) {
    SAVE(R.string.widget_config_saving),
    REFRESH(R.string.widget_config_refreshing),
}

/** 配置结果和草稿在同一个 Activity 的配置变更之间保留。 */
private sealed interface WidgetConfigurationState {
    data object Loading : WidgetConfigurationState

    data class Editing(
        val glanceId: GlanceId,
        val previousProfileId: Long?,
        val profiles: List<Pair<Long, String>>?,
        val draft: WidgetBinding,
        val operation: WidgetConfigurationOperation? = null,
        @StringRes val refreshMessage: Int? = null,
    ) : WidgetConfigurationState

    enum class Finished : WidgetConfigurationState { SAVED, INVALID_WIDGET, FAILED }
}

/** 操作锁在启动协程前生效，旋转与重复点击共用同一状态。 */
private class WidgetConfigurationViewModel : ViewModel() {
    private val mutableState = MutableStateFlow<WidgetConfigurationState>(WidgetConfigurationState.Loading)
    val state = mutableState.asStateFlow()
    private var loadStarted = false

    val canDismiss: Boolean
        get() = when (val current = mutableState.value) {
            WidgetConfigurationState.Loading -> true
            is WidgetConfigurationState.Editing -> current.operation == null
            is WidgetConfigurationState.Finished -> false
        }

    fun load(read: suspend () -> WidgetConfigurationState.Editing) {
        if (loadStarted) return
        loadStarted = true
        launchOperation(block = read)
    }

    fun selectProfile(profileId: Long?) = editDraft { copy(profileId = profileId) }

    fun selectPurpose(purpose: WidgetPurpose) = editDraft { copy(purpose = purpose) }

    private fun editDraft(edit: WidgetBinding.() -> WidgetBinding) {
        val form = mutableState.value as? WidgetConfigurationState.Editing ?: return
        if (form.operation == null) mutableState.value = form.copy(draft = form.draft.edit())
    }

    fun save(persist: suspend (GlanceId, WidgetBinding) -> Boolean) {
        val form = mutableState.value as? WidgetConfigurationState.Editing ?: return
        if (form.operation != null) return
        mutableState.value = form.copy(operation = WidgetConfigurationOperation.SAVE)
        launchOperation {
            if (persist(form.glanceId, form.draft)) {
                WidgetConfigurationState.Finished.SAVED
            } else {
                WidgetConfigurationState.Finished.INVALID_WIDGET
            }
        }
    }

    /** 手动刷新只请求重投，成功或失败都保留当前草稿。 */
    fun refresh(enqueue: suspend () -> Boolean) {
        val form = mutableState.value as? WidgetConfigurationState.Editing ?: return
        if (form.operation != null) return
        mutableState.value = form.copy(operation = WidgetConfigurationOperation.REFRESH, refreshMessage = null)
        launchOperation(failureState = form.copy(refreshMessage = R.string.widget_config_failed)) {
            if (enqueue()) {
                form.copy(refreshMessage = R.string.widget_config_refresh_requested)
            } else {
                WidgetConfigurationState.Finished.INVALID_WIDGET
            }
        }
    }

    /** 操作失败返回调用方定义的状态，销毁作用域引发的取消继续传播。 */
    private fun launchOperation(
        failureState: WidgetConfigurationState = WidgetConfigurationState.Finished.FAILED,
        block: suspend () -> WidgetConfigurationState,
    ) {
        viewModelScope.launch {
            mutableState.value = try {
                block()
            } catch (cancellation: CancellationException) {
                if (isActive) mutableState.value = failureState
                throw cancellation
            } catch (_: Exception) {
                failureState
            }
        }
    }
}

/** 复用项目弹窗骨架，保留固定操作栏和可滚动的单选区。 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun WidgetConfigurationDialog(
    form: WidgetConfigurationState.Editing?,
    onProfileSelect: (Long?) -> Unit,
    onPurposeSelect: (WidgetPurpose) -> Unit,
    onCancel: () -> Unit,
    onRefresh: (() -> Unit)?,
    onSave: () -> Unit,
) {
    val progressLabel = form?.operation?.progressLabel
    val refreshMessage = form?.refreshMessage
    val formEnabled = form != null && progressLabel == null
    val reducedMotion = LocalReducedMotion.current
    val saveInteraction = remember { MutableInteractionSource() }
    DawnActionDialog(
        onDismissRequest = onCancel,
        title = stringResource(R.string.widget_config_title),
        isSaving = progressLabel != null,
        footer = when {
            progressLabel != null -> { _ -> WidgetConfigurationProgress(progressLabel) }
            refreshMessage != null -> { _ ->
                Text(
                    text = stringResource(refreshMessage),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            else -> null
        },
        actions = { actionsEnabled ->
            if (onRefresh != null) {
                TextButton(
                    onClick = onRefresh,
                    enabled = actionsEnabled && formEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.widget_action_refresh)) }
            }
            TextButton(
                onClick = onCancel,
                enabled = actionsEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(android.R.string.cancel)) }
            Button(
                onClick = onSave,
                enabled = actionsEnabled && formEnabled,
                interactionSource = saveInteraction,
                modifier = Modifier.heightIn(min = 48.dp).pressScale(saveInteraction, enabled = actionsEnabled && formEnabled),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            ) { Text(stringResource(R.string.widget_config_save)) }
        },
    ) {
        AnimatedContent(
            targetState = form != null,
            transitionSpec = {
                val enter = if (reducedMotion) {
                    fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS))
                } else {
                    fadeIn(tween(DawnMotionTokens.DURATION_QUICK_MS, delayMillis = 40, easing = DawnMotionTokens.EaseOutStrong))
                }
                val exitDuration = if (reducedMotion) {
                    DawnMotionTokens.DURATION_REDUCED_MS
                } else {
                    DawnMotionTokens.DURATION_PRESS_MS
                }
                (enter togetherWith fadeOut(tween(exitDuration))).using(
                    SizeTransform { _, _ ->
                        if (reducedMotion) snap() else DawnMotionTokens.smoothSpring()
                    },
                )
            },
            label = "widgetConfigurationContent",
        ) { ready ->
            if (ready && form != null) {
                WidgetConfigurationChoices(form, onProfileSelect, onPurposeSelect)
            } else {
                WidgetConfigurationProgress(R.string.widget_config_loading)
            }
        }
    }
}

/** 加载与保存进度均可读屏，系统减弱动效时保留文字提示。 */
@Composable
private fun WidgetConfigurationProgress(@StringRes label: Int) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (!LocalReducedMotion.current) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 课表不可读时继续提供原固定绑定，只有保存才将草稿写入当前实例。 */
@Composable
private fun WidgetConfigurationChoices(
    form: WidgetConfigurationState.Editing,
    onProfileSelect: (Long?) -> Unit,
    onPurposeSelect: (WidgetPurpose) -> Unit,
) {
    val options = form.profiles.orEmpty()
    val enabled = form.operation == null
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        WidgetConfigurationGroup(
            title = R.string.widget_config_profile,
            note = if (form.profiles == null) R.string.widget_config_profiles_unavailable else null,
        ) {
            WidgetConfigurationChoice(
                label = stringResource(R.string.widget_config_follow_active),
                selected = form.draft.profileId == null,
                enabled = enabled,
                onClick = { onProfileSelect(null) },
            )
            for ((id, name) in options) {
                WidgetConfigurationChoice(
                    label = name,
                    selected = form.draft.profileId == id,
                    enabled = enabled,
                    onClick = { onProfileSelect(id) },
                )
            }
            val previousId = form.previousProfileId
            if (previousId != null && options.none { it.first == previousId }) {
                val label = if (form.profiles == null) R.string.widget_config_keep_binding
                    else R.string.widget_config_binding_unavailable
                WidgetConfigurationChoice(
                    label = stringResource(label),
                    selected = form.draft.profileId == previousId,
                    enabled = enabled,
                    onClick = { onProfileSelect(previousId) },
                )
            }
        }
        WidgetConfigurationGroup(title = R.string.widget_config_purpose) {
            for (purpose in WidgetPurpose.entries) {
                WidgetConfigurationChoice(
                    label = stringResource(purpose.labelRes),
                    selected = form.draft.purpose == purpose,
                    enabled = enabled,
                    onClick = { onPurposeSelect(purpose) },
                )
            }
        }
    }
}

/** 课表与显示内容各自形成独立的无障碍单选组。 */
@Composable
private fun WidgetConfigurationGroup(
    @StringRes title: Int,
    @StringRes note: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaces = rememberDawnSurfacePalette()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        if (note != null) {
            Text(
                text = stringResource(note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
            color = surfaces.cardBackground,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = dawnCardBorder(),
        ) {
            Column(
                modifier = Modifier.selectableGroup().padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = content,
            )
        }
    }
}

/** 整行处理点击，单选图标与文本组成一个可访问的触达区域。 */
@Composable
private fun WidgetConfigurationChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val background by animateColorAsState(
        targetValue = if (selected) colors.primaryContainer else surfaces.cardBackground,
        animationSpec = if (reducedMotion) snap()
            else tween(DawnMotionTokens.DURATION_PRESS_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "widgetConfigurationChoice",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(DawnDesignTokens.RadiusMedium))
            .background(background)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}
