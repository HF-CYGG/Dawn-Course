package com.dawncourse.feature.update

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/**
 * 更新检查 UI 状态
 * 描述更新检查过程中的各种状态
 */
sealed class UpdateUiState {
    /** 空闲状态，未开始检查或检查已结束 */
    data object Idle : UpdateUiState()
    /** 正在检查更新 */
    data object Checking : UpdateUiState()
    /** 发现新版本可用 */
    data class Available(val updateInfo: UpdateInfo, val isSheetVisible: Boolean = true) : UpdateUiState()
    /** 正在应用内下载更新包（支持用户将弹窗收起到后台继续下载） */
    data class Downloading(
        val updateInfo: UpdateInfo,
        val progressPercent: Int?,
        val isBackgrounded: Boolean = false,
        val bytesPerSecond: Long? = null,
        val sessionId: Long = 0L,
    ) : UpdateUiState()
    /** APK 已进入本地负载和身份校验。 */
    data class Verifying(
        val updateInfo: UpdateInfo,
        val isBackgrounded: Boolean = false,
        val sessionId: Long = 0L,
    ) : UpdateUiState()
    /** 更新包已完成全部校验，可以交给系统安装器 */
    data class ReadyToInstall(
        val updateInfo: UpdateInfo,
        val updatePackage: DownloadedUpdatePackage,
        val isBackgrounded: Boolean = false,
        val sessionId: Long = 0L,
    ) : UpdateUiState()
    /** APK 已交给未知来源授权页或系统安装器，防止配置变化重复拉起。 */
    data class InstallHandoff(
        val updateInfo: UpdateInfo,
        val updatePackage: DownloadedUpdatePackage,
        val attemptId: Long,
        val phase: InstallHandoffPhase,
        val sessionId: Long = 0L,
    ) : UpdateUiState()
    /** 已经是最新版本（仅在手动检查时显示详情）。 */
    data class VersionInfo(val updateInfo: UpdateInfo) : UpdateUiState()
    /** 无可用更新。 */
    data class NoUpdate(val currentVersion: String) : UpdateUiState()
    /** 检查或下载失败。 */
    data class Error(
        val message: String,
        val fallbackDownloadPageUrl: String? = null,
        val retry: UpdateErrorRetry? = null,
        val diagnosticLog: String? = null,
        val failedUpdate: UpdateInfo? = null,
        val presentationId: Long = 0L,
    ) : UpdateUiState()
}

/** 更新诊断允许发起的原业务操作。 */
sealed interface UpdateErrorRetry {
    /** 重新执行手动检查。 */
    data object Check : UpdateErrorRetry

    /** 在原下载和校验管线中重新处理同一版本。 */
    data class Download(val updateInfo: UpdateInfo) : UpdateErrorRetry
}

/** 外部安装流程阶段；由 attempt ID 保证过期回调不能推进新流程。 */
enum class InstallHandoffPhase {
    AWAITING_PERMISSION,
    INSTALLER_PROMPT_LAUNCHED
}

internal fun beginInstallHandoff(
    state: UpdateUiState,
    updatePackage: DownloadedUpdatePackage,
    attemptId: Long,
    phase: InstallHandoffPhase
): UpdateUiState.InstallHandoff? {
    val readyState = state as? UpdateUiState.ReadyToInstall ?: return null
    if (readyState.isBackgrounded || readyState.updatePackage != updatePackage) return null
    return UpdateUiState.InstallHandoff(
        updateInfo = readyState.updateInfo,
        updatePackage = updatePackage,
        attemptId = attemptId,
        phase = phase,
        sessionId = readyState.sessionId,
    )
}

internal fun markInstallerPromptLaunched(
    state: UpdateUiState,
    attemptId: Long
): UpdateUiState.InstallHandoff? {
    val handoff = state as? UpdateUiState.InstallHandoff ?: return null
    if (handoff.attemptId != attemptId ||
        handoff.phase != InstallHandoffPhase.AWAITING_PERMISSION
    ) {
        return null
    }
    return handoff.copy(phase = InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED)
}

/** 抢占授权返回时，仅当前已验证的待授权包可复位到手动安装入口。 */
internal fun restoreReadyAfterPermission(
    state: UpdateUiState,
    attemptId: Long,
    verifiedPackage: DownloadedUpdatePackage,
    expectedPhase: InstallHandoffPhase = InstallHandoffPhase.AWAITING_PERMISSION,
): UpdateUiState.ReadyToInstall? {
    val handoff = state as? UpdateUiState.InstallHandoff ?: return null
    if (handoff.attemptId != attemptId || handoff.phase != expectedPhase ||
        handoff.updatePackage != verifiedPackage
    ) return null
    return UpdateUiState.ReadyToInstall(
        handoff.updateInfo,
        handoff.updatePackage,
        isBackgrounded = !handoff.updateInfo.isForce,
        sessionId = handoff.sessionId,
    )
}

internal fun restoreAvailableUpdate(
    state: UpdateUiState,
    expectedAttemptId: Long?
): UpdateUiState.Available? {
    val updateInfo = when (state) {
        is UpdateUiState.ReadyToInstall -> {
            if (expectedAttemptId != null) return null
            state.updateInfo
        }
        is UpdateUiState.InstallHandoff -> {
            if (expectedAttemptId != state.attemptId) return null
            state.updateInfo
        }
        else -> return null
    }
    return UpdateUiState.Available(updateInfo)
}

/** 仅将仍在准备或待授权的同一次交接转为可重新检查的错误。 */
internal fun installAuthorizationLost(current: UpdateUiState, expected: UpdateUiState): UpdateUiState.Error? {
    if (current !== expected) return null
    if (current !is UpdateUiState.ReadyToInstall &&
        (current !is UpdateUiState.InstallHandoff || current.phase != InstallHandoffPhase.AWAITING_PERMISSION)
    ) return null
    return UpdateUiState.Error(UPDATE_AUTHORIZATION_CHANGED_MESSAGE, retry = UpdateErrorRetry.Check)
}

/** 由应用宿主映射为临时反馈的更新事件。 */
sealed interface UpdateEvent {
    /** 写入忽略版本的偏好失败。 */
    data class IgnoreVersionFailed(val message: String) : UpdateEvent

    /** 下载已切换到后台继续。 */
    data class DownloadBackgrounded(val message: String) : UpdateEvent
}

/**
 * 根据入口决定更新检查失败后的安全 UI 状态。
 * 自动检查不能阻塞首页，手动检查只显示固定文案，避免泄露网络异常细节。
 */
internal fun updateFailureState(isManual: Boolean, diagnosticLog: String? = null): UpdateUiState =
    if (isManual) {
        UpdateUiState.Error(
            UPDATE_CHECK_FAILURE_MESSAGE,
            retry = UpdateErrorRetry.Check,
            diagnosticLog = diagnosticLog,
        )
    } else {
        UpdateUiState.Idle
    }

/** 更新检查失败的通用文案，不携带 Throwable、地址或凭据。 */
private const val UPDATE_CHECK_FAILURE_MESSAGE = "检查更新失败，请检查网络或稍后重试"

/** 忽略版本设置写入失败的通用提示。 */
private const val IGNORE_VERSION_FAILURE_MESSAGE = "忽略版本设置未保存，请稍后重试"

/** 在真实下载阶段间切换，从当前状态继承后台标记。 */
internal fun applyDownloadStatus(
    state: UpdateUiState,
    updateInfo: UpdateInfo,
    status: UpdateDownloadStatus,
): UpdateUiState? {
    val backgrounded = activeDownloadBackground(state, updateInfo) ?: return null
    val sessionId = state.downloadSessionId() ?: return null
    return when (status) {
        is UpdateDownloadStatus.Transfer -> UpdateUiState.Downloading(
            updateInfo, status.percent, backgrounded, status.bytesPerSecond, sessionId,
        )
        UpdateDownloadStatus.Verifying -> UpdateUiState.Verifying(updateInfo, backgrounded, sessionId)
    }
}

/** 非当前下载状态的迟到回调无权恢复抽屉或覆盖其余流程。 */
internal fun activeDownloadBackground(state: UpdateUiState, updateInfo: UpdateInfo): Boolean? =
    when (state) {
        is UpdateUiState.Downloading -> state.isBackgrounded.takeIf { state.updateInfo === updateInfo }
        is UpdateUiState.Verifying -> state.isBackgrounded.takeIf { state.updateInfo === updateInfo }
        else -> null
    }

/** 同一个版本重复下载时，关闭动画仍须匹配原下载会话。 */
internal fun UpdateUiState.downloadSessionId(): Long? = when (this) {
    is UpdateUiState.Downloading -> sessionId
    is UpdateUiState.Verifying -> sessionId
    is UpdateUiState.ReadyToInstall -> sessionId
    else -> null
}

private fun UpdateUiState.downloadInfo(): UpdateInfo? = when (this) {
    is UpdateUiState.Downloading -> updateInfo
    is UpdateUiState.Verifying -> updateInfo
    is UpdateUiState.ReadyToInstall -> updateInfo
    else -> null
}

/** 后台关闭可以跨真实传输阶段，无法消费另一次同版本下载。 */
internal fun backgroundUpdateAfterClose(
    current: UpdateUiState,
    expected: UpdateUiState,
): UpdateUiState? {
    val info = expected.downloadInfo() ?: return null
    if (current.downloadSessionId() != expected.downloadSessionId()) return null
    return updateDownloadVisibility(current, info, backgrounded = true)?.takeUnless { it == current }
}

/** 校验延迟执行的发布或错误关闭，成功值将移除相应窗口。 */
internal fun dismissUpdateAfterClose(current: UpdateUiState, expected: UpdateUiState): UpdateUiState? {
    if (expected.downloadSessionId() != null) return backgroundUpdateAfterClose(current, expected)
    if (current !== expected) return null
    return when (current) {
        is UpdateUiState.VersionInfo -> UpdateUiState.Idle
        is UpdateUiState.Available -> current.takeIf { it.isSheetVisible && !it.updateInfo.isForce }
            ?.copy(isSheetVisible = false)
        is UpdateUiState.Error -> current.failedUpdate?.takeIf(UpdateInfo::isForce)
            ?.let { UpdateUiState.Available(it) } ?: UpdateUiState.Idle
        else -> null
    }
}

/** 只接受当前错误实例的重试，重复出现的同类诊断属于不同窗口。 */
internal fun currentErrorRetry(current: UpdateUiState, expected: UpdateUiState.Error): UpdateErrorRetry? =
    expected.retry.takeIf { current === expected }

/** 前后台切换只影响相同版本的下载、校验或就绪展示。 */
internal fun updateDownloadVisibility(
    state: UpdateUiState,
    updateInfo: UpdateInfo,
    backgrounded: Boolean,
): UpdateUiState? {
    if (backgrounded && updateInfo.isForce) return null
    return when (state) {
        is UpdateUiState.Downloading -> state.copy(isBackgrounded = backgrounded).takeIf { state.updateInfo === updateInfo }
        is UpdateUiState.Verifying -> state.copy(isBackgrounded = backgrounded).takeIf { state.updateInfo === updateInfo }
        is UpdateUiState.ReadyToInstall -> state.copy(isBackgrounded = backgrounded).takeIf { state.updateInfo === updateInfo }
        else -> null
    }
}

/** 与工作线程共享实时阶段，防止主线程尚未显示校验时仍允许取消。 */
private enum class DownloadPhase {
    /** 正在等待下载器接管缓存目录，尚未进入传输。 */
    PENDING,
    /** 下载任务正在请求响应或写入数据。 */
    TRANSFER,
    /** 正在校验本地负载与身份。 */
    VERIFYING,
    /** 已接受取消请求，等待下载器结束并保存断点。 */
    CANCELLED,
}

/**
 * 更新模块 ViewModel
 * 负责管理更新检查的逻辑和 UI 状态
 *
 * 主要职责：
 * 1. 调用 Repository 检查更新
 * 2. 结合本地版本号和配置（忽略版本），判断是否显示更新弹窗
 * 3. 处理手动检查和自动检查的不同逻辑
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val repository: UpdateRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    /** 当前下载任务；用于阻止重复下载并支持用户取消。 */
    private var downloadJob: Job? = null
    private var downloadPhase: AtomicReference<DownloadPhase>? = null
    private var isIgnoringVersion = false

    /** 单调递增的外部安装交接 ID；只在 ViewModel 主线程访问。 */
    private var nextInstallAttemptId = 1L
    private var nextDownloadSessionId = 1L
    private var nextErrorPresentationId = 1L

    // UI 状态流
    private val _uiState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    private fun publishCheckOrDownloadOutcome(state: UpdateUiState) {
        _uiState.value = if (state is UpdateUiState.Error) {
            state.copy(presentationId = nextErrorPresentationId++)
        } else state
    }

    // 一次性事件流
    private val _eventFlow = MutableSharedFlow<UpdateEvent>()
    val eventFlow = _eventFlow.asSharedFlow()

    /**
     * 检查更新
     * @param isManual 是否为手动触发检查（手动触发时，即使无更新也会提示）
     * @param currentVersionCode 当前应用版本号
     */
    fun checkUpdate(isManual: Boolean = false, currentVersionCode: Long): Boolean {
        if (isIgnoringVersion) return false
        val current = _uiState.value
        val canCheck = when (current) {
            UpdateUiState.Idle -> true
            is UpdateUiState.VersionInfo -> isManual
            is UpdateUiState.Error -> isManual && current.retry == UpdateErrorRetry.Check
            else -> false
        }
        if (!canCheck) return false
        _uiState.value = UpdateUiState.Checking
        viewModelScope.launch {
            val result = runSuspendCatching {
                repository.checkUpdate(currentVersionCode = currentVersionCode)
            }.getOrElse { failure ->
                publishCheckOrDownloadOutcome(updateFailureState(isManual, safeUpdateCheckDiagnostic(failure)))
                return@launch
            }
            val settings = runSuspendCatching { settingsRepository.settings.first() }.getOrElse {
                publishCheckOrDownloadOutcome(updateFailureState(isManual, "检查更新 · 设置读取"))
                return@launch
            }
            val ignoredVersion = settings.ignoredUpdateVersion

            result.onSuccess { rawInfo ->
                val effectiveForce = rawInfo.isForceRequiredFor(currentVersionCode)
                val info = if (effectiveForce == rawInfo.isForce) rawInfo else rawInfo.copy(isForce = true)
                // 判定逻辑：
                // 1. 远程版本 > 本地版本
                // 2. 且 (是手动检查 OR (不是手动检查 且 没被用户跳过))
                // 3. 强制更新（含 minSupportedVersionCode 精准强更）会无视跳过逻辑
                val shouldShow = info.versionCode > currentVersionCode &&
                    (isManual || info.isForce || info.versionCode != ignoredVersion)

                if (shouldShow) {
                    // 发现新版本，显示更新弹窗
                    _uiState.value = UpdateUiState.Available(info)
                } else if (isManual) {
                    // 手动检查但没更新，显示版本详情弹窗
                    _uiState.value = UpdateUiState.VersionInfo(info)
                } else {
                    // 自动检查且无更新（或已忽略），保持空闲
                    _uiState.value = UpdateUiState.Idle
                }
            }.onFailure { failure ->
                // 摘要保持固定文案，诊断只使用受控分类。
                publishCheckOrDownloadOutcome(updateFailureState(isManual, safeUpdateCheckDiagnostic(failure)))
            }
        }
        return true
    }

    /** 用户可通过更新入口重新打开已收起的发现、下载、校验和安装抽屉。 */
    fun openUpdateOrCheck(currentVersionCode: Long): Boolean {
        val current = _uiState.value
        if (current is UpdateUiState.Available && !current.isSheetVisible) {
            _uiState.value = current.copy(isSheetVisible = true)
            return true
        }
        return restoreForegroundDownload(current) || checkUpdate(true, currentVersionCode)
    }

    /** 仅当前发布抽屉可以忽略其非强制版本。 */
    fun ignoreVersion(available: UpdateUiState.Available): Boolean {
        if (_uiState.value !== available || !available.isSheetVisible ||
            available.updateInfo.isForce || isIgnoringVersion
        ) return false
        isIgnoringVersion = true
        _uiState.value = UpdateUiState.Idle
        viewModelScope.launch {
            val result = try {
                runSuspendCatching { settingsRepository.setIgnoredUpdateVersion(available.updateInfo.versionCode) }
            } finally {
                isIgnoringVersion = false
            }
            if (result.isFailure) _eventFlow.emit(UpdateEvent.IgnoreVersionFailed(IGNORE_VERSION_FAILURE_MESSAGE))
        }
        return true
    }

    /** 当前发布抽屉显式启动下载；安装授权使用独立的 Ready 操作。 */
    fun downloadUpdate(available: UpdateUiState.Available) {
        if (_uiState.value === available && available.isSheetVisible) startDownload(available.updateInfo)
    }

    private fun startDownload(updateInfo: UpdateInfo): Boolean {
        if (downloadPhase != null) return false
        val sessionId = nextDownloadSessionId++
        val phase = AtomicReference(DownloadPhase.PENDING)
        downloadPhase = phase
        _uiState.value = UpdateUiState.Downloading(updateInfo, progressPercent = null, sessionId = sessionId)
        val job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val owner = coroutineContext[Job]
            try {
                repository.downloadUpdateWithStatus(updateInfo, onStatus = { status ->
                    val nextPhase = when (status) {
                        is UpdateDownloadStatus.Transfer -> DownloadPhase.TRANSFER
                        UpdateDownloadStatus.Verifying -> DownloadPhase.VERIFYING
                    }
                    phase.updateAndGet { previous ->
                        if (previous == DownloadPhase.CANCELLED) previous else nextPhase
                    }
                    // 下载回调可以来自 OkHttp 或 IO 线程，只有当前任务能在主线程投递。
                    viewModelScope.launch {
                        if (downloadPhase === phase && owner?.isActive == true) {
                            applyDownloadStatus(_uiState.value, updateInfo, status)?.let { _uiState.value = it }
                        }
                    }
                }).onSuccess { updatePackage ->
                    val backgrounded = activeDownloadBackground(_uiState.value, updateInfo)
                    if (downloadPhase === phase && owner?.isActive == true && backgrounded != null) {
                        _uiState.value = UpdateUiState.ReadyToInstall(updateInfo, updatePackage, backgrounded, sessionId)
                    }
                }.onFailure { failure ->
                    if (downloadPhase === phase && owner?.isActive == true) {
                        val packageException = failure as? UpdatePackageException
                        publishCheckOrDownloadOutcome(UpdateUiState.Error(
                            message = packageException?.userMessage ?: "安装包下载失败，请稍后重试",
                            fallbackDownloadPageUrl = (packageException?.fallbackDownloadPageUrl
                                ?: updateInfo.downloadPageUrl)?.takeIf(::isValidUpdateDownloadUrl),
                            retry = updateInfo.toApkDownloadRequest(Build.SUPPORTED_ABIS.orEmpty().toList())
                                ?.let { UpdateErrorRetry.Download(updateInfo) },
                            diagnosticLog = safeUpdateFailureCategory(failure),
                            failedUpdate = updateInfo,
                        ))
                    }
                }
            } finally {
                if (downloadPhase === phase) {
                    downloadJob = null
                    downloadPhase = null
                    if (phase.get() == DownloadPhase.CANCELLED) {
                        val backgrounded = activeDownloadBackground(_uiState.value, updateInfo)
                        if (backgrounded != null) {
                            _uiState.value = UpdateUiState.Available(updateInfo, isSheetVisible = !backgrounded)
                        }
                    }
                }
            }
        }
        if (downloadPhase === phase) downloadJob = job
        return true
    }

    /** 仅当前错误可以重试，避免旧抽屉回调覆盖新状态。 */
    fun retryError(error: UpdateUiState.Error, currentVersionCode: Long): Boolean {
        return when (val retry = currentErrorRetry(_uiState.value, error)) {
            UpdateErrorRetry.Check -> checkUpdate(true, currentVersionCode)
            is UpdateErrorRetry.Download -> startDownload(retry.updateInfo)
            null -> false
        }
    }

    /** 由宿主在文件校验和前台恢复后读取现有清单授权。协程取消继续向上传播。 */
    suspend fun hasCurrentInstallAuthorization(updatePackage: DownloadedUpdatePackage): Boolean =
        repository.isInstallAuthorized(updatePackage)

    /** 撤下过期安装入口，等待用户主动重查。旧交接的结果不改变当前界面。 */
    fun requireInstallRecheck(expected: UpdateUiState) {
        val error = installAuthorizationLost(_uiState.value, expected) ?: return
        publishCheckOrDownloadOutcome(error)
    }

    /** 在启动外部授权页或安装器前原子消费 Ready 状态，避免重组或旋转重复启动。 */
    fun markInstallHandoffStarted(
        updatePackage: DownloadedUpdatePackage,
        phase: InstallHandoffPhase
    ): Long? {
        val attemptId = nextInstallAttemptId
        val handoff = beginInstallHandoff(
            state = _uiState.value,
            updatePackage = updatePackage,
            attemptId = attemptId,
            phase = phase
        ) ?: return null
        nextInstallAttemptId += 1L
        _uiState.value = handoff
        return attemptId
    }

    /** 未知来源授权成功后，仅允许当前 attempt 进入系统安装页。 */
    fun markInstallerPromptLaunched(attemptId: Long): Boolean {
        val nextState = markInstallerPromptLaunched(_uiState.value, attemptId) ?: return false
        _uiState.value = nextState
        return true
    }

    /** 未取得安装授权或未能打开安装器时，恢复可重试的更新弹窗。 */
    fun restoreAvailableUpdate(expectedAttemptId: Long? = null) {
        val availableState = restoreAvailableUpdate(
            state = _uiState.value,
            expectedAttemptId = expectedAttemptId
        ) ?: return
        _uiState.value = availableState
    }

    /** 恢复任务抢占授权结果时，保留同一已验证包并等待用户再次点击安装。 */
    fun deferUnlaunchedInstall(
        attemptId: Long,
        verifiedPackage: DownloadedUpdatePackage,
        expectedPhase: InstallHandoffPhase = InstallHandoffPhase.AWAITING_PERMISSION,
    ): Boolean {
        val ready = restoreReadyAfterPermission(_uiState.value, attemptId, verifiedPackage, expectedPhase) ?: return false
        _uiState.value = ready
        return true
    }

    /** 首次安装准备被抢占，非强制包收起等待用户恢复。 */
    fun deferReadyInstall(expected: UpdateUiState.ReadyToInstall) {
        if (_uiState.value === expected && !expected.updateInfo.isForce) {
            _uiState.value = expected.copy(isBackgrounded = true)
        }
    }

    /** 仅当前前台的非强制传输可取消，原任务完成断点清理后才开放重试。 */
    fun cancelDownload(expected: UpdateUiState.Downloading) {
        val current = _uiState.value as? UpdateUiState.Downloading ?: return
        if (current.sessionId != expected.sessionId || current.updateInfo !== expected.updateInfo ||
            current.isBackgrounded || current.updateInfo.isForce
        ) return
        if (downloadPhase?.compareAndSet(DownloadPhase.TRANSFER, DownloadPhase.CANCELLED) == true) {
            downloadJob?.cancel()
        }
    }

    /** 延迟到关闭完成后消费动作，下载状态允许在同一次会话中推进。 */
    fun minimizeDownloadToBackground(expected: UpdateUiState): Boolean {
        val current = _uiState.value
        val minimized = backgroundUpdateAfterClose(current, expected) ?: return false
        _uiState.value = minimized
        if (current !is UpdateUiState.ReadyToInstall) {
            viewModelScope.launch {
                _eventFlow.emit(UpdateEvent.DownloadBackgrounded("已转入后台下载，可通过顶部胶囊查看"))
            }
        }
        return true
    }

    /** 胶囊只可恢复所示会话；阶段推进不使同一胶囊失效。 */
    fun restoreForegroundDownload(expected: UpdateUiState): Boolean {
        val current = _uiState.value
        val info = expected.downloadInfo() ?: return false
        if (current.downloadSessionId() != expected.downloadSessionId()) return false
        val foreground = updateDownloadVisibility(current, info, backgrounded = false) ?: return false
        if (foreground == current) return false
        _uiState.value = foreground
        return true
    }

    /** 成功时移除原窗口，失败时由抽屉恢复交互和底页深度。 */
    fun dismissDialog(expected: UpdateUiState): Boolean {
        if (expected.downloadSessionId() != null) return minimizeDownloadToBackground(expected)
        val next = dismissUpdateAfterClose(_uiState.value, expected) ?: return false
        _uiState.value = next
        return true
    }
}
