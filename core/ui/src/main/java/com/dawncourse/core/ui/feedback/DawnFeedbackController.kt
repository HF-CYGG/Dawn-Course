package com.dawncourse.core.ui.feedback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 应用内反馈的语义色。标题和正文使用可读的主题内容色。 */
enum class FeedbackKind {
    /** 一般状态或操作提示。 */
    INFO,

    /** 已成功完成的操作。 */
    SUCCESS,

    /** 需要注意或可自行恢复的状态。 */
    WARNING,

    /** 操作失败或需要排查的状态。 */
    ERROR,
}

/** 轻提示在当前前窗内的落位。 */
enum class DawnToastPlacement {
    /** 默认显示在顶部安全区下方。 */
    Top,
    /** 显示在底部安全区上方。 */
    Bottom,
}

/**
 * 绑定到单条提示的操作与完成信号。
 * [dismiss] 仅限主线程。等待方被取消时，提示的生命周期仍由宿主控制。
 */
class DawnToastHandle internal constructor(
    private val completion: CompletableDeferred<Unit>,
    private val dismissRequest: () -> Unit,
) {
    /** 等待超时、滑走、关闭、操作、淘汰或宿主停止。 */
    suspend fun awaitDismissed() = completion.await()

    /** 业务目标失效时立即禁用动作并关闭该条提示。 */
    @MainThread
    fun dismiss() = dismissRequest()
}

/**
 * 诊断抽屉中的业务入口。
 * @property label 已本地化的可见操作文案。
 * @property onClick 调用方负责业务结果与导航，回调在主线程执行。
 */
@Immutable
data class DawnFeedbackAction(val label: String, val onClick: () -> Unit)

/**
 * 管理单个 Activity 内的临时应用反馈。Activity 持有实例并传入 [DawnFeedbackHost]。
 *
 * **线程与上下文**：所有发起与取消操作均在主线程。确认随调用协程取消，
 * 当前窗口停止时清除待处理反馈。持久化页面状态使用对应的声明式组件。
 */
@Stable
class DawnFeedbackController internal constructor(private val scheduler: FeedbackScheduler) {
    constructor() : this(AndroidFeedbackScheduler())

    private val toastState = MutableStateFlow<List<ToastEntry>>(emptyList())
    internal val toasts = toastState.asStateFlow()
    private val modalState = MutableStateFlow<ModalRequest?>(null)
    internal val modal = modalState.asStateFlow()
    private val windowsState = MutableStateFlow<List<FeedbackWindow>>(emptyList())
    internal val windows = windowsState.asStateFlow()

    private var nextId = 0L
    private var stopped = false
    private var timeoutPolicy: (Int) -> Long = Int::toLong
    private val ordinaryMessages = mutableMapOf<Pair<String, DawnToastPlacement>, ToastEntry>()

    /**
     * 显示轻提示，超出两条时立即淘汰最早一条。带动作时按活动条目的 [actionKey] 去重，
     * 无键动作各自独立。相同普通文案在 1500 ms 内返回原提示的完成信号。
     * 前窗遮住提示期间，只为带动作的条目保留剩余操作时间。
     *
     * @param durationMs 基础显示时间（毫秒）。系统无障碍推荐时长可以延长该值。
     * @param actionKey 同一业务动作的稳定身份，目标变更时使用新键或关闭原句柄。
     * @param placement 当前提示的位置，两个位置共享可见条数上限。
     */
    @MainThread
    fun showToast(
        message: String,
        kind: FeedbackKind = FeedbackKind.INFO,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        durationMs: Long = if (actionLabel != null && onAction != null) 4500L else 2400L,
        actionKey: Any? = null,
        placement: DawnToastPlacement = DawnToastPlacement.Top,
    ): DawnToastHandle {
        val completion = CompletableDeferred<Unit>()
        val id = ++nextId
        val handle = DawnToastHandle(completion) { finishToast(id) }
        if (stopped) {
            completion.complete(Unit)
            return handle
        }
        val now = scheduler.now()
        val hasAction = actionLabel != null && onAction != null
        val ordinaryKey = message to placement
        ordinaryMessages.entries.removeAll { now - it.value.createdAt >= TOAST_DEDUP_MS }
        val duplicate = when {
            !hasAction -> ordinaryMessages[ordinaryKey]
            actionKey != null -> toasts.value.firstOrNull { it.actionKey == actionKey }
            else -> null
        }
        if (duplicate != null) return duplicate.handle
        val entry = ToastEntry(
            id, message, kind, actionLabel.takeIf { hasAction }, onAction.takeIf { hasAction },
            actionKey.takeIf { hasAction }, now, durationMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt(),
            completion, handle, placement,
        )
        if (hasAction && windows.value.lastOrNull()?.suppressToasts == true) {
            entry.suppressedByWindow = true
            entry.pausedAtMs = now
        }
        // 先替换可见列表，再唤醒被淘汰提示的等待方，避免回调重入破坏两条上限。
        val previous = toasts.value
        toastState.value = (previous + entry).takeLast(2)
        if (!hasAction) ordinaryMessages[ordinaryKey] = entry
        armTimeout(entry)
        if (previous.size == 2) completeToast(previous.first())
        return handle
    }

    /** 等待当前决策。已有模态反馈、窗口停止或用户取消时返回 `false`。 */
    @MainThread
    suspend fun confirm(
        title: String,
        message: String,
        confirmText: String? = null,
        cancelText: String? = null,
        destructive: Boolean = false,
    ): Boolean = awaitDecision(ModalRequest.Confirm(title, message, confirmText, cancelText, destructive))

    /** 等待高危操作授权，松手或退场不会复用旧手势。 */
    @MainThread
    suspend fun confirmHold(title: String, message: String, holdLabel: String? = null): Boolean =
        awaitDecision(ModalRequest.Hold(title, message, holdLabel))

    /**
     * 展示已清理的诊断摘要。已有模态反馈时保留当前内容。
     * [diagnosticLog] 只接收经调用方脱敏的可显示文字。复制只调用 [onCopy]。
     */
    @MainThread
    fun showErrorDetail(
        title: String,
        summary: String,
        diagnosticLog: String? = null,
        onCopy: (() -> Unit)? = null,
        onRetry: (() -> Unit)? = null,
        extraActions: List<DawnFeedbackAction> = emptyList(),
    ) {
        if (!stopped && modal.value == null) {
            modalState.value = ModalRequest.Error(title, summary, diagnosticLog, onCopy, onRetry, extraActions.toList())
        }
    }

    private suspend fun awaitDecision(request: ModalRequest.Decision): Boolean {
        if (stopped || modal.value != null) return false
        modalState.value = request
        return try {
            request.result.await()
        } finally {
            if (modal.value === request) modalState.value = null
        }
    }

    internal fun finishModal(request: ModalRequest, accepted: Boolean = false): Boolean {
        if (modal.value !== request) return false
        modalState.value = null
        if (request is ModalRequest.Decision) request.result.complete(accepted)
        return true
    }

    internal fun finishToast(id: Long, runAction: Boolean = false) {
        val entry = toasts.value.firstOrNull { it.id == id } ?: return
        if (runAction && entry.suppressedByWindow) return
        toastState.value = toasts.value.filterNot { it.id == id }
        try {
            if (runAction && !stopped && entry.elapsedVisibleMs(scheduler.now()) < entry.effectiveDurationMs) {
                entry.onAction?.invoke()
            }
        } finally {
            completeToast(entry)
        }
    }

    private fun completeToast(entry: ToastEntry) {
        entry.cancelTimeout?.invoke()
        entry.completion.complete(Unit)
    }

    private fun armTimeout(entry: ToastEntry) {
        entry.cancelTimeout?.invoke()
        entry.cancelTimeout = null
        entry.effectiveDurationMs = timeoutPolicy(entry.durationMs).coerceAtLeast(entry.durationMs.toLong())
        if (entry.pausedAtMs != null) return
        val remaining = (entry.effectiveDurationMs - entry.elapsedVisibleMs(scheduler.now())).coerceAtLeast(0)
        entry.cancelTimeout = scheduler.schedule(remaining) {
            // 暂停前已入队的回调可能仍会到达，按当前可见时长复核到期。
            if (entry.pausedAtMs == null && entry.elapsedVisibleMs(scheduler.now()) >= entry.effectiveDurationMs) {
                finishToast(entry.id)
            }
        }
    }

    internal fun updateTimeoutPolicy(policy: (Int) -> Long) {
        timeoutPolicy = policy
        toasts.value.forEach(::armTimeout)
    }

    internal fun start() { stopped = false }

    internal fun stop() {
        stopped = true
        modal.value?.let { finishModal(it) }
        val active = toasts.value
        toastState.value = emptyList()
        ordinaryMessages.clear()
        active.forEach(::completeToast)
    }

    internal fun addWindow(window: FeedbackWindow) {
        updateWindows(windows.value + window)
    }

    internal fun removeWindow(window: FeedbackWindow) {
        updateWindows(windows.value.filterNot { it === window })
    }

    internal fun promoteWindow(window: FeedbackWindow) {
        val registered = windows.value
        if (registered.lastOrNull() !== window && registered.any { it === window }) {
            updateWindows(registered.filterNot { it === window } + window)
        }
    }

    internal fun pauseToastInteraction(id: Long) {
        val entry = toasts.value.firstOrNull { it.id == id } ?: return
        if (entry.pausedByInteraction) return
        entry.pausedByInteraction = true
        syncToastPauseState(entry, scheduler.now())
    }

    internal fun resumeToastInteraction(id: Long) {
        val entry = toasts.value.firstOrNull { it.id == id } ?: return
        if (!entry.pausedByInteraction) return
        entry.pausedByInteraction = false
        syncToastPauseState(entry, scheduler.now())
    }

    private fun syncToastPauseState(entry: ToastEntry, now: Long) {
        val shouldPause = entry.suppressedByWindow || entry.pausedByInteraction
        if (shouldPause && entry.pausedAtMs == null) {
            entry.pausedAtMs = now
            armTimeout(entry)
        } else if (!shouldPause && entry.pausedAtMs != null) {
            entry.pausedAtMs?.let { entry.pausedTotalMs += now - it }
            entry.pausedAtMs = null
            armTimeout(entry)
        }
    }

    private fun updateWindows(registered: List<FeedbackWindow>) {
        val wasSuppressed = windows.value.lastOrNull()?.suppressToasts == true
        val suppressed = registered.lastOrNull()?.suppressToasts == true
        if (suppressed != wasSuppressed) {
            val now = scheduler.now()
            toasts.value.filter { it.onAction != null }.forEach { entry ->
                entry.suppressedByWindow = suppressed
                syncToastPauseState(entry, now)
            }
        }
        windowsState.value = registered
    }
}

/** 在 Activity 根部安装宿主后获取控制器。独立 Compose 预览中为 `null`。 */
val LocalDawnFeedback = staticCompositionLocalOf<DawnFeedbackController?> { null }

private const val TOAST_DEDUP_MS = 1500L

/** 以实例标识已登记的窗口；锚定菜单位于前台时暂停动作提示。 */
internal class FeedbackWindow(val suppressToasts: Boolean)

internal class ToastEntry(
    val id: Long,
    val message: String,
    val kind: FeedbackKind,
    val actionLabel: String?,
    val onAction: (() -> Unit)?,
    val actionKey: Any?,
    val createdAt: Long,
    val durationMs: Int,
    val completion: CompletableDeferred<Unit>,
    val handle: DawnToastHandle,
    val placement: DawnToastPlacement,
) {
    var cancelTimeout: (() -> Unit)? = null
    var effectiveDurationMs: Long = durationMs.toLong()
    var suppressedByWindow = false
    var pausedByInteraction = false
    var pausedAtMs: Long? = null
    var pausedTotalMs = 0L
    var presented = false

    /** 扣除前窗隐藏动作按钮的时间，供超时和点击共用。普通提示的暂停时长为零。 */
    fun elapsedVisibleMs(now: Long): Long = (pausedAtMs ?: now) - createdAt - pausedTotalMs
}

internal sealed interface ModalRequest {
    sealed class Decision : ModalRequest {
        val result = CompletableDeferred<Boolean>()
    }

    class Confirm(
        val title: String,
        val message: String,
        val confirmText: String?,
        val cancelText: String?,
        val destructive: Boolean,
    ) : Decision()

    class Hold(val title: String, val message: String, val holdLabel: String?) : Decision()

    class Error(
        val title: String,
        val summary: String,
        val diagnosticLog: String?,
        val onCopy: (() -> Unit)?,
        val onRetry: (() -> Unit)?,
        val extraActions: List<DawnFeedbackAction>,
    ) : ModalRequest
}

internal interface FeedbackScheduler {
    fun now(): Long
    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit
}

private class AndroidFeedbackScheduler : FeedbackScheduler {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun now(): Long = SystemClock.uptimeMillis()

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        val runnable = Runnable(action)
        handler.postDelayed(runnable, delayMs)
        return { handler.removeCallbacks(runnable) }
    }
}
