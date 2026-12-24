package com.dawncourse.feature.settings

import android.os.SystemClock
import android.webkit.URLUtil
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.domain.model.AppFontStyle
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.DividerType
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.SemesterRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.CredentialsRepository
import com.dawncourse.core.domain.repository.SyncSourceBindingRepository
import com.dawncourse.core.domain.repository.CredentialBindingMutationResult
import com.dawncourse.core.domain.repository.CredentialUnbindRevision
import com.dawncourse.core.domain.repository.SyncStateRepository
import com.dawncourse.core.domain.repository.WebDavCredentialsRepository
import com.dawncourse.core.domain.repository.WebDavSyncRepository
import com.dawncourse.core.domain.repository.WidgetUpdateRepository
import com.dawncourse.core.domain.repository.CalendarExportRepository
import com.dawncourse.core.domain.usecase.FetchWebDavRemoteInfoUseCase
import com.dawncourse.core.domain.usecase.UploadWebDavBackupUseCase
import com.dawncourse.core.domain.usecase.ExportLocalBackupUseCase
import com.dawncourse.core.domain.usecase.ImportLocalBackupUseCase
import com.dawncourse.core.domain.usecase.ReadLocalBackupPreviewUseCase
import com.dawncourse.core.domain.usecase.GenerateIcsUseCase
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.SyncCredentialType
import com.dawncourse.core.domain.model.SyncCredentials
import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.WebDavAutoSyncIntervalUnit
import com.dawncourse.core.domain.model.WebDavAutoSyncMode
import com.dawncourse.core.domain.model.WebDavBackupCatalog
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.model.WebDavUploadRequest
import com.dawncourse.core.domain.model.WebDavUploadRevision
import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.LocalBackupPreviewResult
import com.dawncourse.core.domain.model.LocalBackupResult
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperTextMode
import java.time.LocalDate
import java.time.ZoneId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onEach
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置页面的 ViewModel
 *
 * 负责管理和持久化应用程序的设置选项。
 * 通过 [SettingsRepository] 与数据层交互，使用 StateFlow 暴露当前的设置状态。
 *
 * @property settingsRepository 设置数据仓库，用于存取设置数据
 */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val courseRepository: CourseRepository,
    private val courseCalendarRepository: CourseCalendarRepository,
    private val semesterRepository: SemesterRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val credentialsRepository: CredentialsRepository,
    private val syncSourceBindingRepository: SyncSourceBindingRepository,
    private val syncStateRepository: SyncStateRepository,
    private val webDavCredentialsRepository: WebDavCredentialsRepository,
    private val fetchWebDavRemoteInfoUseCase: FetchWebDavRemoteInfoUseCase,
    private val uploadWebDavBackupUseCase: UploadWebDavBackupUseCase,
    private val webDavSyncRepository: WebDavSyncRepository,
    private val exportLocalBackupUseCase: ExportLocalBackupUseCase,
    private val importLocalBackupUseCase: ImportLocalBackupUseCase,
    private val readLocalBackupPreviewUseCase: ReadLocalBackupPreviewUseCase,
    private val widgetUpdateRepository: WidgetUpdateRepository,
    private val generateIcsUseCase: GenerateIcsUseCase,
    private val calendarExportRepository: CalendarExportRepository,
    private val autoMuteDndAvailabilityReader: AutoMuteDndAvailabilityReader,
    private val scheduleReliabilityAvailabilityReader: ScheduleReliabilityAvailabilityReader,
) : ViewModel() {

    private val _credentialBindingEvents = MutableSharedFlow<CredentialBindingUiEvent>(extraBufferCapacity = 1)
    val credentialBindingEvents: SharedFlow<CredentialBindingUiEvent> = _credentialBindingEvents.asSharedFlow()
    private val uiEventChannel = Channel<SettingsUiEvent>(Channel.BUFFERED)
    /** 普通写入和根流失败的独立事件，不能伪装成凭据绑定结果。 */
    val uiEvents = settingsUiEventFlow(uiEventChannel)
    private val appearanceSliderWrites = Mutex()
    private val wallpaperFramingWrite = Mutex()
    private val numericSettingWrites = Mutex()

    /** 普通设置写入统一收敛为语义失败事件，取消语义由 runSuspendCatching 保留。 */
    private fun launchSettingsOperation(operation: suspend () -> Unit) {
        viewModelScope.launch {
            if (runSuspendCatching(operation).isFailure) {
                uiEventChannel.send(SettingsUiEvent.OperationFailed)
            }
        }
    }

    /** 按提交顺序写入并回执对应草稿，沿用普通设置保存失败提示。 */
    internal fun saveAppearanceSlider(setting: AppearanceSlider, value: Float, onFinished: (Boolean) -> Unit) {
        saveSliderValue(appearanceSliderWrites, value, setting::persistedValue, onFinished) {
            when (setting) {
                AppearanceSlider.OVERLAY -> settingsRepository.setTransparency(value)
                AppearanceSlider.BLUR -> settingsRepository.setBackgroundBlur(value)
                AppearanceSlider.BRIGHTNESS -> settingsRepository.setBackgroundBrightness(value)
                AppearanceSlider.CARD_HEIGHT -> settingsRepository.setCourseItemHeight(value.toInt())
                AppearanceSlider.CARD_RADIUS -> settingsRepository.setCardCornerRadius(value.toInt())
                AppearanceSlider.CARD_ALPHA -> settingsRepository.setCardAlpha(value)
                AppearanceSlider.DIVIDER_WIDTH -> settingsRepository.setDividerWidth(value)
                AppearanceSlider.DIVIDER_ALPHA -> settingsRepository.setDividerAlpha(value)
            }
        }
    }

    internal fun saveMaxDailySections(count: Int, onFinished: (Boolean) -> Unit) {
        saveSliderValue(numericSettingWrites, count, AppSettings::maxDailySections, onFinished) {
            settingsRepository.setMaxDailySections(count)
        }
    }

    internal fun saveDefaultCourseDuration(duration: Int, onFinished: (Boolean) -> Unit) {
        saveSliderValue(numericSettingWrites, duration, AppSettings::defaultCourseDuration, onFinished) {
            settingsRepository.setDefaultCourseDuration(duration)
        }
    }

    internal fun saveReminderMinutes(minutes: Int, onFinished: (Boolean) -> Unit) {
        saveSliderValue(numericSettingWrites, minutes, AppSettings::reminderMinutes, onFinished) {
            settingsRepository.setReminderMinutes(minutes)
        }
    }

    private fun <T> saveSliderValue(
        writes: Mutex,
        value: T,
        persistedValue: (AppSettings) -> T,
        onFinished: (Boolean) -> Unit,
        write: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            var saved = false
            var observed = false
            try {
                writes.withLock {
                    saved = runSuspendCatching(write).isSuccess
                    if (saved) {
                        // 先让共享设置流追上本次已落盘的值，再允许下次写回旧值。
                        // 外部重置可能覆盖本次值，确认窗口必须有上限。
                        observed = withTimeoutOrNull(5_000L) {
                            settings.first { persistedValue(it) == value }
                        } != null
                    }
                }
            } finally {
                onFinished(observed)
            }
            if (!saved) uiEventChannel.send(SettingsUiEvent.OperationFailed)
        }
    }

    /**
     * 当前的应用设置状态流
     *
     * 包含所有个性化配置项（如动态取色、透明度、壁纸等）。
     * 初始值为默认配置，后续会根据 DataStore 中的数据自动更新。
     */
    val settings: StateFlow<AppSettings> = recoverSettingsFlow(
        upstream = settingsRepository.settings,
        fallback = AppSettings(),
        onFailure = { uiEventChannel.send(SettingsUiEvent.OperationFailed) },
    )
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AppSettings()
        )

    private val _autoMuteDndCapability = MutableStateFlow(
        autoMuteDndAvailabilityReader.readCapability(),
    )
    val autoMuteDndCapability: StateFlow<AutoMuteDndCapability> =
        _autoMuteDndCapability.asStateFlow()

    /** 系统设置返回前后以 ON_RESUME 实时权限为准，但绝不清除 enableAutoMute 期望。 */
    fun refreshAutoMuteDndAvailability() {
        _autoMuteDndCapability.value = autoMuteDndAvailabilityReader.readCapability()
    }

    private val _scheduleReliabilityAvailability = MutableStateFlow(
        scheduleReliabilityAvailabilityReader.read(),
    )
    val scheduleReliabilityAvailability: StateFlow<ScheduleReliabilityAvailability> =
        _scheduleReliabilityAvailability.asStateFlow()

    /** 返回设置页后重新读取系统调度能力；读取结果不覆盖任何用户偏好。 */
    fun refreshScheduleReliabilityAvailability() {
        _scheduleReliabilityAvailability.value = scheduleReliabilityAvailabilityReader.read()
    }

    /** Room 中由 selected_semester_id 指向的当前学期。 */
    val currentSemester: StateFlow<Semester?> = semesterRepository.getCurrentSemester()
        .catch { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) { uiEventChannel.send(SettingsUiEvent.OperationFailed); emit(null) } else throw failure
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    /** 当前 Profile 与其活动学期，供设置页顶部展示管理入口。 */
    val activeTimetableContext: StateFlow<ActiveTimetableContext?> =
        timetableProfileRepository.observeActiveContext()
            .catch { failure ->
                if (failure is CancellationException) throw failure
                if (failure is Exception) { uiEventChannel.send(SettingsUiEvent.OperationFailed); emit(null) } else throw failure
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = null,
            )

    /** 规则和目标同时发给 UI，避免切换课表时用旧规则编辑新学期。 */
    internal val activeCalendar = activeTimetableContext.flatMapLatest { context ->
        val semester = context?.semester
        if (context == null || semester == null) flowOf(null)
        else courseCalendarRepository.observeScopedPolicy(ScheduleScope(context.profile.uuid, semester.id)).map { snapshot ->
            snapshot?.takeIf { it.semester == semester }?.let {
                SettingsCalendarTarget(context.profile.id, context.profile.uuid, it.semester, it.policy, it.generation)
            }
        }
    }.catch { failure ->
        if (failure is CancellationException) throw failure
        if (failure is Exception) {
            uiEventChannel.send(SettingsUiEvent.OperationFailed)
            emit(null)
        } else throw failure
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 仅保存作息和生效区间，已有停课、调课与补课继续由课次规则管理。 */
    internal suspend fun saveCalendarTimes(
        target: SettingsCalendarTarget,
        defaults: List<SectionTime>?,
        dated: List<DatedSectionTimes>,
    ): Result<Unit> = runSuspendCatching {
        courseCalendarRepository.updatePolicyIfScopeActive(target.profileId, target.semester.id, target.profileUuid) { latest ->
            require(
                latest.defaultSectionTimes == target.policy.defaultSectionTimes &&
                    latest.datedSectionTimes == target.policy.datedSectionTimes,
            ) { "课表作息已变化，请重新打开设置" }
            latest.copy(defaultSectionTimes = defaults, datedSectionTimes = dated)
        }.getOrThrow()
    }.onSuccess { refreshWidgets() }

    private val _teachingDayEditor = MutableStateFlow<TeachingDayEditorState?>(null)
    internal val teachingDayEditor = _teachingDayEditor.asStateFlow()
    private val _teachingDaySaving = MutableStateFlow(false)
    internal val teachingDaySaving = _teachingDaySaving.asStateFlow()
    private val teachingDayReceiptChannel = Channel<TeachingDayChangeReceipt>(Channel.BUFFERED)
    internal val teachingDayReceipts = teachingDayReceiptChannel.receiveAsFlow()
    private val _teachingDayUndos = MutableStateFlow<List<TeachingDayUndo>>(emptyList())
    internal val teachingDayUndos = _teachingDayUndos.asStateFlow()
    private var teachingDayVisit: Long? = null

    /** 页面访问改变时消费旧动作。Activity 重建会重新登记同一次访问。 */
    internal fun trackTeachingDayVisit(visit: Long?) {
        teachingDayVisit = visit
        val now = SystemClock.elapsedRealtime()
        _teachingDayUndos.value = _teachingDayUndos.value.filter { it.visit == visit && it.remainingMillis(now) > 0L }
    }

    /** 打开指定访问的单条草稿，避免旋转时重新用最新规则替代用户原本编辑的记录。 */
    internal fun editTeachingDay(visit: Long, target: SettingsCalendarTarget, original: TeachingDayOverride? = null) {
        if (_teachingDaySaving.value || activeCalendar.value?.sameScope(target) != true) return
        val deviceZone = ZoneId.systemDefault()
        val fields = original?.editorFields() ?: TeachingDayRuleEdit(
            TeachingDayRuleKind.SINGLE_CANCEL, LocalDate.now(target.policy.resolveZone(deviceZone)),
        )
        _teachingDayEditor.value = TeachingDayEditorState(visit, target, original, fields, deviceZone)
    }

    internal fun updateTeachingDayFields(editor: TeachingDayEditorState, fields: TeachingDayRuleEdit) {
        val current = _teachingDayEditor.value
        if (!_teachingDaySaving.value && current != null && current.session === editor.session) {
            _teachingDayEditor.value = current.copy(fields = fields, error = null)
        }
    }

    internal fun closeTeachingDayEditor(editor: TeachingDayEditorState) {
        if (!_teachingDaySaving.value && _teachingDayEditor.value?.session === editor.session) _teachingDayEditor.value = null
    }

    internal fun saveTeachingDay(editor: TeachingDayEditorState) {
        val current = _teachingDayEditor.value ?: return
        if (current.session !== editor.session || _teachingDaySaving.value) return
        val (replacement, zone) = current.fields.resolve(current.target, current.deviceZone)
        replacement ?: return
        changeTeachingDay(current.target, zone, current.original, replacement) { result ->
            if (_teachingDayEditor.value === current) {
                _teachingDayEditor.value = result.exceptionOrNull()?.let { current.copy(error = it) }
            }
        }
    }

    /** 规则提交删除后才开始计算撤销期限。 */
    internal fun removeTeachingDay(
        visit: Long,
        target: SettingsCalendarTarget,
        original: TeachingDayOverride,
        undoDurationMillis: Long,
    ) {
        val zone = target.policy.resolveZone(ZoneId.systemDefault())
        changeTeachingDay(target, zone, original, replacement = null) { result ->
            val error = result.exceptionOrNull()
            if (error != null) {
                teachingDayReceiptChannel.trySend(TeachingDayChangeReceipt(visit, target, error))
            } else if (teachingDayVisit == visit) {
                val undo = TeachingDayUndo(visit, target, original, zone, SystemClock.elapsedRealtime() + undoDurationMillis)
                _teachingDayUndos.value = _teachingDayUndos.value + undo
                trackUndoExpiry(undo)
            }
        }
    }

    /** 每份撤销只恢复原学期中的原规则。失败时可在原期限内重试。 */
    internal fun restoreTeachingDay(undo: TeachingDayUndo) {
        if (undo !in _teachingDayUndos.value) return
        if (teachingDayVisit != undo.visit || undo.remainingMillis(SystemClock.elapsedRealtime()) == 0L) {
            consumeTeachingDayUndo(undo)
            return
        }
        changeTeachingDay(undo.target, undo.expectedZone, original = null, replacement = undo.removed, restoring = true) { result ->
            if (result.isSuccess) {
                consumeTeachingDayUndo(undo)
            } else {
                _teachingDayUndos.value = _teachingDayUndos.value.map {
                    if (it.token === undo.token) it.copy(presentation = it.presentation + 1) else it
                }
            }
            teachingDayReceiptChannel.trySend(TeachingDayChangeReceipt(undo.visit, undo.target, result.exceptionOrNull()))
        }
    }

    private fun consumeTeachingDayUndo(undo: TeachingDayUndo) {
        _teachingDayUndos.value = _teachingDayUndos.value.filterNot { it.token === undo.token }
    }

    /** 消费、访问离开及已提交的作用域变化均会结束等待，即使界面暂时停止收集。 */
    private fun trackUndoExpiry(undo: TeachingDayUndo) = viewModelScope.launch {
        withTimeoutOrNull(undo.remainingMillis(SystemClock.elapsedRealtime())) {
            combine(activeTimetableContext, activeCalendar, teachingDayUndos) { active, target, pending ->
                val noLongerPending = pending.none { it.token === undo.token }
                val scopeChanged = active != null && !undo.target.matchesActiveScope(active, active.semester)
                val policyContextChanged = target != null && target.matchesActiveScope(active, active?.semester) &&
                    undo.remainingForVisit(undo.visit, target, ZoneId.systemDefault(), SystemClock.elapsedRealtime()) == 0L
                noLongerPending || scopeChanged || policyContextChanged
            }.first { it }
        }
        consumeTeachingDayUndo(undo)
    }

    /** 作用域及原规则由事务检查。写入由 ViewModel 持有，窗口重建不会打断操作或丢失回执。 */
    private fun changeTeachingDay(
        target: SettingsCalendarTarget,
        expectedZone: ZoneId,
        original: TeachingDayOverride?,
        replacement: TeachingDayOverride?,
        restoring: Boolean = false,
        onResult: (Result<Unit>) -> Unit,
    ) {
        if (_teachingDaySaving.value) {
            onResult(Result.failure(TeachingDayRulesChanged()))
            return
        }
        _teachingDaySaving.value = true
        viewModelScope.launch {
            try {
                val result = courseCalendarRepository.updatePolicyIfScopeActive(
                    profileId = target.profileId,
                    semesterId = target.semester.id,
                    expectedProfileUuid = target.profileUuid,
                    expectedSemester = target.semester,
                    expectedGeneration = target.generation,
                ) { latest ->
                    if (latest.resolveZone(ZoneId.systemDefault()) != expectedZone) {
                        throw TeachingDayRulesChanged()
                    }
                    latest.changeTeachingDayRule(original, replacement, restoring)
                }
                if (result.isSuccess) refreshWidgets()
                onResult(result)
            } finally {
                _teachingDaySaving.value = false
            }
        }
    }

    fun refreshWidgets() {
        launchSettingsOperation { sendWidgetUpdateBroadcast() }
    }

    /**
     * 已绑定的自动更新来源（例如 正方教务）
     */
    val boundProvider: StateFlow<SyncProviderType?> = timetableProfileRepository
        .observeActiveContext()
        .flatMapLatest { context ->
            context?.profile?.id?.let(credentialsRepository::observeBoundProvider) ?: flowOf(null)
        }
        .catch { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) { uiEventChannel.send(SettingsUiEvent.OperationFailed); emit(null) } else throw failure
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    /** 档案和凭据代际一并交给解绑控件，点击时沿用已展示的快照。 */
    internal val eduUnbindTarget = activeTimetableContext
        .map { it?.profile?.let { profile -> profile.id to profile.uuid } }
        .distinctUntilChanged()
        .flatMapLatest { identity ->
            if (identity == null) flowOf(null)
            else {
                val (profileId, profileUuid) = identity
                credentialsRepository.observeCredentialBindingRevision(profileUuid)
                    .map { binding ->
                        binding?.takeIf { (_, revision) -> revision.profileUuid == profileUuid }
                            ?.let { (provider, revision) -> EduUnbindTarget(profileId, profileUuid, provider, revision) }
                    }
                    .onStart { emit(null) }
            }
        }
        .catch { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), null)

    /** 校验内存中的可见目标。持久层在选择锁内复核原始代际。 */
    internal fun canUnbindEduCredentials(target: EduUnbindTarget): Boolean =
        target.matches(activeTimetableContext.value, boundProvider.value) && eduUnbindTarget.value == target

    /**
     * 最近一次同步信息（格式化描述）
     */
    val lastSyncDescription: StateFlow<String> = syncStateRepository.lastSyncInfo
        .map { info ->
            if (info.timestamp <= 0L) return@map "尚未同步"
            val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(info.timestamp))
            val status = if (info.success) "成功" else "失败"
            "$dateStr · $status · ${info.message.ifBlank { "" }}"
        }
        .catch { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) { uiEventChannel.send(SettingsUiEvent.OperationFailed); emit("尚未同步") } else throw failure
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = "尚未同步"
        )

    /**
     * WebDAV 账号信息状态
     *
     * 用于控制 WebDAV 弹窗的“已绑定/未绑定”展示。
     */
    val webDavCredentials: StateFlow<WebDavCredentials?> = webDavCredentialsRepository.credentials
        .catch { failure ->
            if (failure is CancellationException) throw failure
            if (failure is Exception) { uiEventChannel.send(SettingsUiEvent.OperationFailed); emit(null) } else throw failure
        }
        .onEach(::updateWebDavAccount)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    /**
     * WebDAV 云端信息查询结果
     */
    private val _webDavPreview = MutableStateFlow(SettingsWebDavPreview(WebDavBackupSource.Latest))
    internal val webDavPreview = _webDavPreview.asStateFlow()
    private val _webDavLastArchivedId = MutableStateFlow<String?>(null)
    val webDavLastArchivedId: StateFlow<String?> = _webDavLastArchivedId.asStateFlow()
    private val _webDavBusy = MutableStateFlow(false)
    val webDavBusy: StateFlow<Boolean> = _webDavBusy.asStateFlow()
    private val _webDavBackupCatalog = MutableStateFlow<WebDavBackupCatalog?>(null)
    val webDavBackupCatalog: StateFlow<WebDavBackupCatalog?> = _webDavBackupCatalog.asStateFlow()
    private val _webDavConnectionState = MutableStateFlow(SettingsWebDavConnectionState.Unconfigured)
    internal val webDavConnectionState: StateFlow<SettingsWebDavConnectionState> = _webDavConnectionState.asStateFlow()
    private var webDavAccount: WebDavCredentials? = null
    private var webDavAccountRevision = 0L

    /**
     * WebDAV 上传/下载操作结果
     */
    private val _webDavActionResult = MutableStateFlow<WebDavSyncResult?>(null)
    val webDavActionResult: StateFlow<WebDavSyncResult?> = _webDavActionResult.asStateFlow()
    /** 用户操作提示逐次发出，与保留远端确认令牌的状态流独立。 */
    private val webDavMessageChannel = Channel<SettingsWebDavMessage>(Channel.BUFFERED)
    internal val webDavMessages = webDavMessageChannel.receiveAsFlow()

    private fun publishWebDavActionResult(result: WebDavSyncResult, uploadCompleted: Boolean = false) {
        _webDavActionResult.value = result
        if (result.message.isNotBlank()) webDavMessageChannel.trySend(SettingsWebDavMessage(result, uploadCompleted))
    }

    /**
     * 本地备份与还原状态
     *
     * 用于控制 UI 的进度遮罩与提示文案。
     */
    private val _localBackupState = MutableStateFlow(LocalBackupUiState())
    val localBackupState: StateFlow<LocalBackupUiState> = _localBackupState.asStateFlow()

    /**
     * 本地备份预览状态
     *
     * 用于在还原前展示备份元数据并确认操作。
     */
    private val _localBackupPreviewState = MutableStateFlow(LocalBackupPreviewUiState())
    val localBackupPreviewState: StateFlow<LocalBackupPreviewUiState> = _localBackupPreviewState.asStateFlow()

    /**
     * 日历导出状态
     */
    private val _calendarExportState = MutableStateFlow(CalendarExportUiState())
    val calendarExportState: StateFlow<CalendarExportUiState> = _calendarExportState.asStateFlow()

    /**
     * 绑定 WakeUp 口令作为自动更新凭据
     *
     * @param token WakeUp 分享口令
     */
    fun bindWakeUpToken(token: String) {
        viewModelScope.launch {
            val profileId = runSuspendCatching { activeProfileId() }.getOrElse {
                uiEventChannel.send(SettingsUiEvent.OperationFailed); return@launch
            } ?: return@launch
            // 仅保存口令，用户名留空
            val creds = SyncCredentials(
                provider = SyncProviderType.WAKEUP,
                type = SyncCredentialType.TOKEN,
                username = null,
                secret = token,
                endpointUrl = null
            )
            val result = runSuspendCatching { publishCredentialBindingResult(
                syncSourceBindingRepository.saveCredentialsAndRebindIfActive(profileId, creds),
                CredentialBindingUiEvent.Saved,
            ) }
            if (result.isFailure) uiEventChannel.send(SettingsUiEvent.OperationFailed)
        }
    }

    /**
     * 绑定启迪教务账号。
     *
     * @param endpoint 教务系统入口地址（形如 https://jw.example.edu.cn）
     * @param username 用户名
     * @param password 密码
     */
    fun bindQidiCredentials(endpoint: String, username: String, password: String) =
        bindSchoolCredentials(SyncProviderType.QIDI, endpoint, username, password)

    /**
     * 绑定正方教务账号（用户名+密码+入口地址）
     */
    fun bindZfCredentials(endpoint: String, username: String, password: String) =
        bindSchoolCredentials(SyncProviderType.ZF, endpoint, username, password)

    /** 绑定编辑器提交的是打开时选中的档案。结果仅投递给本次提交的表单。 */
    internal fun bindEduCredentials(
        provider: SyncProviderType,
        endpoint: String,
        username: String,
        password: String,
        expectedProfileId: Long,
        onResult: (CredentialBindingUiEvent) -> Unit,
    ) {
        if (provider != SyncProviderType.ZF && provider != SyncProviderType.QIDI) {
            onResult(CredentialBindingUiEvent.Rejected)
            return
        }
        bindSchoolCredentials(provider, endpoint, username, password, expectedProfileId, onResult)
    }

    /** 确认时原样提交控件显示的代际，账号即使按同一类型换绑也会使旧确认失效。 */
    internal fun unbindEduCredentials(
        target: EduUnbindTarget,
        onResult: (CredentialBindingUiEvent) -> Unit,
    ) {
        viewModelScope.launch {
            val event = runSuspendCatching {
                if (!canUnbindEduCredentials(target)) return@runSuspendCatching CredentialBindingUiEvent.Rejected
                val result = syncSourceBindingRepository.clearCredentialsAndUnbindIfActive(
                    target.profileId, target.provider, target.revision,
                )
                credentialBindingUiEvent(result, CredentialBindingUiEvent.Cleared)
            }.getOrDefault(CredentialBindingUiEvent.Rejected)
            onResult(event)
            _credentialBindingEvents.emit(event)
        }
    }

    private fun bindSchoolCredentials(
        provider: SyncProviderType,
        endpoint: String,
        username: String,
        password: String,
        expectedProfileId: Long? = null,
        onResult: (CredentialBindingUiEvent) -> Unit = {},
    ) {
        viewModelScope.launch {
            val profileId = expectedProfileId ?: runSuspendCatching { activeProfileId() }.getOrElse {
                uiEventChannel.send(SettingsUiEvent.OperationFailed); return@launch
            } ?: return@launch
            val normalized = normalizeEndpointInput(endpoint)
            val creds = SyncCredentials(
                provider = provider,
                type = SyncCredentialType.PASSWORD,
                username = username.trim(),
                secret = password,
                endpointUrl = normalized
            )
            val result = runSuspendCatching {
                syncSourceBindingRepository.saveCredentialsAndRebindIfActive(profileId, creds)
            }.getOrElse {
                onResult(CredentialBindingUiEvent.Rejected)
                uiEventChannel.send(SettingsUiEvent.OperationFailed)
                return@launch
            }
            val event = credentialBindingUiEvent(result, CredentialBindingUiEvent.Saved)
            onResult(event)
            _credentialBindingEvents.emit(event)
        }
    }

    /**
     * 重置本地备份 UI 状态
     */
    fun resetLocalBackupState() {
        _localBackupState.value = LocalBackupUiState()
        _localBackupPreviewState.value = LocalBackupPreviewUiState()
    }

    /**
     * 导出本地备份
     *
     * @param uri SAF 返回的文件 URI 字符串
     */
    fun exportLocalBackup(uri: String) {
        viewModelScope.launch {
            _localBackupState.value = LocalBackupUiState(isProcessing = true)
            _localBackupState.value = runSuspendCatching {
                exportLocalBackupUseCase(uri).toUiState()
            }.getOrElse {
                LocalBackupUiState(success = false, message = "备份导出未完成，请稍后重试")
            }
        }
    }

    /**
     * 导入本地备份
     *
     * @param uri SAF 返回的文件 URI 字符串
     */
    fun importLocalBackup(uri: String, mode: BackupRestoreMode = BackupRestoreMode.AllData) {
        if (_localBackupState.value.isProcessing) return
        val confirmed = _localBackupPreviewState.value
        val digest = confirmed.digest?.takeIf { confirmed.success == true && confirmed.pendingUri == uri }
        if (digest == null) {
            _localBackupState.value = LocalBackupUiState(success = false, message = "请先预览要还原的备份文件")
            return
        }
        _localBackupState.value = LocalBackupUiState(isProcessing = true)
        viewModelScope.launch {
            _localBackupState.value = runSuspendCatching {
                importLocalBackupUseCase(uri, mode, digest).toUiState()
            }.getOrElse {
                LocalBackupUiState(success = false, message = "备份还原未完成，请稍后重试")
            }
        }
    }

    /**
     * 导出课程为 ICS 日历文件
     *
     * @param uri SAF 返回的文件 URI
     */
    fun exportIcs(uri: String) {
        viewModelScope.launch {
            _calendarExportState.value = CalendarExportUiState(isProcessing = true)
            try {
                val currentSemester = semesterRepository.getCurrentSemester().first()
                if (currentSemester == null) {
                    _calendarExportState.value = CalendarExportUiState(success = false, message = "未找到当前学期")
                    return@launch
                }
                val courses = courseRepository.getCoursesBySemester(currentSemester.id).first()
                if (courses.isEmpty()) {
                    _calendarExportState.value = CalendarExportUiState(success = false, message = "当前学期没有课程")
                    return@launch
                }
                val appSettings = settingsRepository.settings.first()
                val policy = courseCalendarRepository.observePolicy(currentSemester.id).first()
                val icsContent = generateIcsUseCase.exportForDeviceCalendar(courses, currentSemester, appSettings.sectionTimes, policy)
                val success = calendarExportRepository.exportIcsToUri(uri, icsContent)
                
                _calendarExportState.value = CalendarExportUiState(
                    success = success,
                    message = if (success) "导出日历成功" else "导出日历失败"
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _calendarExportState.value = CalendarExportUiState(success = false, message = "导出日历未完成，请稍后重试")
            }
        }
    }

    /**
     * 重置日历导出状态
     */
    fun resetCalendarExportState() {
        _calendarExportState.value = CalendarExportUiState()
    }

    /**
     * 读取备份预览信息
     *
     * @param uri SAF 返回的文件 URI 字符串
     */
    fun loadLocalBackupPreview(uri: String) {
        val loading = LocalBackupPreviewUiState(isLoading = true, pendingUri = uri)
        if (_localBackupPreviewState.value == loading) return
        _localBackupPreviewState.value = loading
        viewModelScope.launch {
            val result = runSuspendCatching {
                readLocalBackupPreviewUseCase(uri).toUiState(uri)
            }.getOrElse {
                LocalBackupPreviewUiState(
                    success = false,
                    message = "备份预览未完成，请稍后重试",
                    pendingUri = uri,
                )
            }
            if (_localBackupPreviewState.value === loading) _localBackupPreviewState.value = result
        }
    }

    /**
     * 确认执行备份还原
     *
     * 依赖之前的预览结果保存的 URI。
     */
    fun confirmImportFromPreview(mode: BackupRestoreMode = BackupRestoreMode.AllData) {
        val pendingUri = _localBackupPreviewState.value.pendingUri
        if (pendingUri.isNullOrBlank()) {
            _localBackupState.value = LocalBackupUiState(
                isProcessing = false,
                success = false,
                message = "未选择备份文件"
            )
            return
        }
        importLocalBackup(pendingUri, mode)
    }

    /**
     * 设置是否启用动态取色 (Material You)
     *
     * @param enabled true 表示启用，false 表示禁用
     */
    fun setDynamicColor(enabled: Boolean) {
        launchSettingsOperation { settingsRepository.setDynamicColor(enabled) }
    }

    /**
     * 设置背景透明度
     *
     * @param value 透明度值，范围 0.0 - 1.0
     */
    fun setTransparency(value: Float) {
        launchSettingsOperation { settingsRepository.setTransparency(value) }
    }

    fun setBackgroundBlur(value: Float) {
        launchSettingsOperation { settingsRepository.setBackgroundBlur(value) }
    }

    fun setBackgroundBrightness(value: Float) {
        launchSettingsOperation { settingsRepository.setBackgroundBrightness(value) }
    }

    private fun normalizeEndpointInput(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        if (URLUtil.isNetworkUrl(withScheme)) {
            return withScheme
        }
        val guessed = URLUtil.guessUrl(withScheme)
        return if (URLUtil.isNetworkUrl(guessed)) guessed else ""
    }

    /**
     * 设置应用字体样式
     *
     * @param style 选定的字体样式枚举 [AppFontStyle]
     */
    fun setFontStyle(style: AppFontStyle) {
        launchSettingsOperation { settingsRepository.setFontStyle(style) }
    }

    /**
     * 设置自定义壁纸 URI
     *
     * @param uri 壁纸图片的 URI 字符串，若为 null 则清除壁纸
     */
    fun setWallpaperUri(uri: String?) {
        launchSettingsOperation {
            settingsRepository.setWallpaperUri(uri)
            settingsRepository.generateBlurredWallpaper(uri)
            if (uri != null) {
                settingsRepository.setBackgroundBlur(0f)
                settingsRepository.setTransparency(0f)
            }
        }
    }

    /**
     * 设置课表分割线样式
     *
     * @param type 分割线样式 [DividerType]
     */
    fun setDividerType(type: DividerType) {
        launchSettingsOperation { settingsRepository.setDividerType(type) }
    }

    /**
     * 设置课表分割线宽度
     *
     * @param width 宽度值 (dp)
     */
    fun setDividerWidth(width: Float) {
        launchSettingsOperation { settingsRepository.setDividerWidth(width) }
    }

    /**
     * 设置课表分割线颜色
     *
     * @param color 颜色 Hex 字符串
     */
    fun setDividerColor(color: String) {
        launchSettingsOperation { settingsRepository.setDividerColor(color) }
    }

    /**
     * 设置课表分割线不透明度
     *
     * @param alpha 不透明度 (0.0 - 1.0)
     */
    fun setDividerAlpha(alpha: Float) {
        launchSettingsOperation { settingsRepository.setDividerAlpha(alpha) }
    }

    /**
     * 设置每天最大节数
     *
     * @param count 节数 (8-16)
     */
    fun setMaxDailySections(count: Int) {
        launchSettingsOperation { settingsRepository.setMaxDailySections(count) }
    }

    fun setCourseItemHeight(height: Int) {
        launchSettingsOperation { settingsRepository.setCourseItemHeight(height) }
    }

    /**
     * 设置默认课程时长
     *
     * @param duration 节数 (1-4)
     */
    fun setDefaultCourseDuration(duration: Int) {
        launchSettingsOperation { settingsRepository.setDefaultCourseDuration(duration) }
    }

    /**
     * 批量更新所有课程的时长
     *
     * @param duration 新的时长（节数）
     */
    fun updateAllCoursesDuration(duration: Int) {
        launchSettingsOperation { courseRepository.updateAllCoursesDuration(duration) }
    }

    fun setSectionTimes(times: List<com.dawncourse.core.domain.model.SectionTime>) {
        launchSettingsOperation { settingsRepository.setSectionTimes(times) }
    }

    fun setCardCornerRadius(radius: Int) {
        launchSettingsOperation { settingsRepository.setCardCornerRadius(radius) }
    }

    fun setCardAlpha(alpha: Float) {
        launchSettingsOperation { settingsRepository.setCardAlpha(alpha) }
    }

    fun setShowCourseIcons(show: Boolean) {
        launchSettingsOperation { settingsRepository.setShowCourseIcons(show) }
    }

    fun setWallpaperMode(mode: com.dawncourse.core.domain.model.WallpaperMode) {
        launchSettingsOperation { settingsRepository.setWallpaperMode(mode) }
    }

    /** 同时提交取景的三个值，并等待设置流显示同一张壁纸的保存结果。 */
    internal fun saveWallpaperFraming(
        expectedUri: String,
        framing: WallpaperFraming,
        onFinished: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            if (!wallpaperFramingWrite.tryLock()) {
                onFinished(false)
                return@launch
            }
            var observed = false
            try {
                val saved = runSuspendCatching {
                    settingsRepository.setWallpaperFraming(expectedUri, framing)
                }.getOrDefault(false)
                if (saved) {
                    observed = withTimeoutOrNull(5_000L) {
                        settings.first { it.wallpaperUri != expectedUri || it.wallpaperFraming == framing }
                            .wallpaperUri == expectedUri
                    } ?: false
                }
            } finally {
                wallpaperFramingWrite.unlock()
                onFinished(observed)
            }
        }
    }

    internal fun setWallpaperTextMode(mode: WallpaperTextMode) {
        launchSettingsOperation { settingsRepository.setWallpaperTextMode(mode) }
    }

    fun setWallpaperBlurEffect(effect: com.dawncourse.core.domain.model.WallpaperBlurEffect) {
        launchSettingsOperation { settingsRepository.setWallpaperBlurEffect(effect) }
    }

    fun setThemeMode(mode: com.dawncourse.core.domain.model.AppThemeMode) {
        launchSettingsOperation { settingsRepository.setThemeMode(mode) }
    }

    fun setShowWeekend(show: Boolean) {
        launchSettingsOperation { settingsRepository.setShowWeekend(show) }
    }

    fun setShowSidebarTime(show: Boolean) {
        launchSettingsOperation { settingsRepository.setShowSidebarTime(show) }
    }

    fun setShowSidebarIndex(show: Boolean) {
        launchSettingsOperation { settingsRepository.setShowSidebarIndex(show) }
    }

    fun setHideNonThisWeek(hide: Boolean) {
        launchSettingsOperation { settingsRepository.setHideNonThisWeek(hide) }
    }

    fun setShowDateInHeader(show: Boolean) {
        launchSettingsOperation { settingsRepository.setShowDateInHeader(show) }
    }

    /** 兼容调用者也在发起请求时固定学期，进入协程后不重新选目标。 */
    fun updateCurrentSemester(name: String, weeks: Int, startDate: Long) {
        val target = currentSemester.value
        viewModelScope.launch {
            if (target == null) {
                uiEventChannel.send(SettingsUiEvent.OperationFailed)
            } else {
                saveSemesterMetadata(target, name, weeks, startDate)
            }
        }
    }

    /** 验证表单快照仍有效，再用固定 ID 和 Profile 提交元数据。 */
    internal suspend fun saveSemesterMetadata(
        target: Semester,
        name: String,
        weeks: Int,
        startDate: Long,
    ): Result<Unit> {
        val result = runSuspendCatching {
            requireCurrentSemester(target)
            semesterRepository.updateSemester(
                target.copy(name = name, weekCount = weeks, startDate = startDate, isCurrent = false),
            )
        }
        if (result.isSuccess) refreshWidgets()
        else uiEventChannel.send(SettingsUiEvent.OperationFailed)
        return result
    }

    /** 仅查询表单捕获的学期，查询失败由壳阻止打开表单。 */
    internal fun getMaxCourseWeek(target: Semester, onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val result = runSuspendCatching {
                requireCurrentSemester(target)
                courseRepository.getMaxWeekInSemester(target.id)
            }
            if (result.isFailure) uiEventChannel.send(SettingsUiEvent.OperationFailed)
            onResult(result)
        }
    }

    /** 数据库快照比对覆盖学期切换及已刷新元数据的旧表单。 */
    private suspend fun requireCurrentSemester(target: Semester) {
        check(semesterRepository.getCurrentSemester().first() == target) { "当前学期已变更" }
    }

    /**
     * 获取当前学期中课程的最大周次
     *
     * 用于在修改学期总周数时进行校验，防止课程被隐藏。
     * @param onResult 回调函数，参数为最大周次
     */
    fun getMaxCourseWeek(onResult: (Int) -> Unit) {
        viewModelScope.launch {
            val currentSemester = runSuspendCatching {
                semesterRepository.getCurrentSemester().first()
            }.getOrElse {
                uiEventChannel.send(SettingsUiEvent.OperationFailed)
                onResult(0)
                return@launch
            }
            if (currentSemester != null) {
                val maxWeek = runSuspendCatching {
                    courseRepository.getMaxWeekInSemester(currentSemester.id)
                }.getOrElse {
                    uiEventChannel.send(SettingsUiEvent.OperationFailed)
                    onResult(0)
                    return@launch
                }
                onResult(maxWeek)
            } else {
                onResult(0)
            }
        }
    }

    private fun sendWidgetUpdateBroadcast() {
        widgetUpdateRepository.triggerUpdate()
    }

    fun setEnableClassReminder(enable: Boolean) {
        launchSettingsOperation { settingsRepository.setEnableClassReminder(enable) }
    }

    fun setReminderMinutes(minutes: Int) {
        launchSettingsOperation { settingsRepository.setReminderMinutes(minutes) }
    }

    fun setEnablePersistentNotification(enable: Boolean) {
        launchSettingsOperation { settingsRepository.setEnablePersistentNotification(enable) }
    }

    fun setEnableAutoMute(enable: Boolean) {
        launchSettingsOperation { settingsRepository.setEnableAutoMute(enable) }
    }

    /**
     * 设置 WebDAV 自动同步开关
     */
    fun setEnableWebDavAutoSync(enable: Boolean) {
        launchSettingsOperation { settingsRepository.setEnableWebDavAutoSync(enable) }
    }

    fun setWebDavAutoSyncMode(mode: WebDavAutoSyncMode) {
        launchSettingsOperation { settingsRepository.setWebDavAutoSyncMode(mode) }
    }

    fun setWebDavAutoSyncFixedAt(timestamp: Long) {
        launchSettingsOperation { settingsRepository.setWebDavAutoSyncFixedAt(timestamp) }
    }

    fun setWebDavAutoSyncIntervalValue(value: Int) {
        launchSettingsOperation { settingsRepository.setWebDavAutoSyncIntervalValue(value) }
    }

    fun setWebDavAutoSyncIntervalUnit(unit: WebDavAutoSyncIntervalUnit) {
        launchSettingsOperation { settingsRepository.setWebDavAutoSyncIntervalUnit(unit) }
    }

    /** 将网络限制写入自动备份设置，供调度和 Worker 同时读取。 */
    fun setWebDavAutoSyncWifiOnly(wifiOnly: Boolean) {
        launchSettingsOperation { settingsRepository.setWebDavAutoSyncWifiOnly(wifiOnly) }
    }

    /**
     * 保存 WebDAV 账号信息
     *
     * 会先校验服务器地址与账号密码，再写入加密存储。
     */
    fun saveWebDavCredentials(serverUrl: String, username: String, password: String) {
        saveWebDavCredentials(serverUrl, username, password) {}
    }

    /** 编辑表单额外接收本次保存的成功回执。 */
    fun saveWebDavCredentials(serverUrl: String, username: String, password: String, onSaved: () -> Unit) {
        runWebDavOperation {
            if (serverUrl.isBlank()) {
                publishWebDavActionResult(
                    WebDavSyncResult(false, "服务器地址无效", SyncErrorCode.UNKNOWN)
                )
                return@runWebDavOperation
            }
            if (username.isBlank() || password.isBlank()) {
                publishWebDavActionResult(
                    WebDavSyncResult(false, "账号或密码不能为空", SyncErrorCode.UNKNOWN)
                )
                return@runWebDavOperation
            }
            val saved = runSuspendCatching {
                webDavCredentialsRepository.saveCredentials(
                    WebDavCredentials(serverUrl, username.trim(), password),
                )
            }
            if (saved.isSuccess) currentWebDavAccount()
            publishWebDavActionResult(
                when (saved.exceptionOrNull()) {
                    null -> WebDavSyncResult(true, "已保存 WebDAV 账号")
                    is IllegalArgumentException -> WebDavSyncResult(false, "服务器地址无效", SyncErrorCode.UNKNOWN)
                    else -> WebDavSyncResult(false, "未能保存 WebDAV 账号，请稍后重试", SyncErrorCode.UNKNOWN)
                },
            )
            if (saved.isSuccess) {
                // 只有本次写入加密存储成功才关闭对应表单，同值保存也会回执。
                onSaved()
                _webDavLastArchivedId.value = null
                loadWebDavPreview(WebDavBackupSource.Latest)
                checkWebDavConnection(report = false)
            }
        }
    }

    /**
     * 清除 WebDAV 账号信息
     */
    fun clearWebDavCredentials() {
        runWebDavOperation {
            val cleared = runSuspendCatching {
                webDavCredentialsRepository.clearCredentials()
            }.isSuccess
            if (cleared) updateWebDavAccount(null)
            publishWebDavActionResult(
                if (cleared) WebDavSyncResult(true, "已清除 WebDAV 账号") else webDavOperationFailureResult(),
            )
        }
    }

    /**
     * 刷新云端备份信息
     */
    fun refreshWebDavRemoteInfo() {
        runWebDavOperation { loadWebDavPreview(_webDavPreview.value.source) }
    }

    /** 连通性与备份可用性分别检查，探测结果只归属本次账号配置。 */
    fun refreshWebDavConnection() = checkWebDavConnection(report = true)

    private fun checkWebDavConnection(report: Boolean) {
        viewModelScope.launch {
            if (currentWebDavAccount() == null) return@launch
            if (_webDavConnectionState.value == SettingsWebDavConnectionState.Checking) return@launch
            val revision = webDavAccountRevision
            _webDavConnectionState.value = SettingsWebDavConnectionState.Checking
            val connected = runSuspendCatching { webDavSyncRepository.checkConnection() }.getOrDefault(false)
            if (isCurrentWebDavAccount(revision)) {
                _webDavConnectionState.value = if (connected) SettingsWebDavConnectionState.Connected
                else SettingsWebDavConnectionState.Disconnected
                if (report) webDavMessageChannel.trySend(
                    SettingsWebDavMessage(WebDavSyncResult(connected, if (connected) "WebDAV 连接正常" else "WebDAV 连接失败")),
                )
            }
        }
    }

    /** 目录负责列出候选，另由 Latest 预览按仓库的读取顺序验证可用的快照。 */
    fun loadWebDavBackupCatalog() = runWebDavOperation {
        currentWebDavAccount()
        val revision = webDavAccountRevision
        _webDavBackupCatalog.value = null
        _webDavPreview.value = SettingsWebDavPreview(WebDavBackupSource.Latest)
        val catalog = runSuspendCatching { webDavSyncRepository.loadBackupCatalog() }.getOrElse {
            WebDavBackupCatalog(false, emptyList(), "无法读取云端备份列表")
        }
        if (isCurrentWebDavAccount(revision)) {
            _webDavBackupCatalog.value = catalog
            loadWebDavPreview(WebDavBackupSource.Latest)
        }
    }

    fun previewWebDavBackup(source: WebDavBackupSource) = runWebDavOperation { loadWebDavPreview(source) }

    /** 只有显式切换目标才会把历史预览锁替换为当前备份。 */
    fun selectCurrentWebDavBackup() = runWebDavOperation { loadWebDavPreview(WebDavBackupSource.Latest) }

    fun previewWebDavVersion(version: Int) =
        runWebDavOperation { loadWebDavPreview(WebDavBackupSource.Version(version)) }

    fun previewWebDavHistory(historyId: String) {
        val id = historyId.trim().lowercase()
        if (!id.matches(Regex("[a-f0-9]{64}"))) {
            publishWebDavActionResult(WebDavSyncResult(false, "请输入完整的 64 位历史备份 ID"))
            return
        }
        runWebDavOperation { loadWebDavPreview(WebDavBackupSource.History(id)) }
    }

    private suspend fun loadWebDavPreview(source: WebDavBackupSource) {
        currentWebDavAccount()
        val revision = webDavAccountRevision
        _webDavPreview.value = SettingsWebDavPreview(source)
        val preview = runSuspendCatching {
            fetchWebDavRemoteInfoUseCase(source)
        }.getOrElse { webDavOperationFailureResult() }
        if (isCurrentWebDavAccount(revision)) _webDavPreview.value = SettingsWebDavPreview(source, preview)
    }

    /**
     * 上传本地备份到 WebDAV
     *
     * @param request 手动申请或弹窗捕获的确认版本
     */
    fun uploadWebDavBackup(request: WebDavUploadRequest) {
        runWebDavOperation {
            currentWebDavAccount()
            val revision = webDavAccountRevision
            if (request is WebDavUploadRequest.Confirm &&
                _webDavActionResult.value?.uploadRevision != request.revision
            ) return@runWebDavOperation
            _webDavPreview.value = SettingsWebDavPreview(_webDavPreview.value.source)
            val result = runSuspendCatching {
                uploadWebDavBackupUseCase(request)
            }.getOrElse { webDavOperationFailureResult() }
            if (isCurrentWebDavAccount(revision)) {
                if (result.success || result.historyId != null) _webDavBackupCatalog.value = null
                result.historyId?.let { _webDavLastArchivedId.value = it }
                publishWebDavActionResult(result, uploadCompleted = result.success && request != WebDavUploadRequest.Automatic)
            }
        }
    }

    fun dismissWebDavUpload(revision: WebDavUploadRevision) {
        if (_webDavActionResult.value?.uploadRevision == revision) _webDavActionResult.value = null
    }

    /**
     * 下载 WebDAV 备份并恢复
     */
    fun downloadWebDavBackup(confirmed: WebDavSyncResult, mode: BackupRestoreMode = BackupRestoreMode.AllData) {
        if (confirmed !== _webDavPreview.value.result || !confirmed.success || confirmed.preview == null) return
        val revision = confirmed.restoreRevision ?: return
        runWebDavOperation {
            currentWebDavAccount()
            val accountRevision = webDavAccountRevision
            if (confirmed !== _webDavPreview.value.result) return@runWebDavOperation
            _webDavPreview.value = SettingsWebDavPreview(_webDavPreview.value.source)
            val result = runSuspendCatching {
                webDavSyncRepository.downloadBackup(revision, mode)
            }.getOrElse { webDavOperationFailureResult() }
            if (isCurrentWebDavAccount(accountRevision) || result.code == SyncErrorCode.RECOVERY_REQUIRED) {
                publishWebDavActionResult(result)
            }
        }
    }

    private suspend fun currentWebDavAccount(): WebDavCredentials? =
        runSuspendCatching { webDavCredentialsRepository.getCredentials() }.getOrNull().also(::updateWebDavAccount)

    private suspend fun isCurrentWebDavAccount(revision: Long): Boolean {
        currentWebDavAccount()
        return webDavAccountRevision == revision
    }

    /** 即使新的配置指向同一 URL，也不可沿用旧账号的选项、确认和连通性。 */
    private fun updateWebDavAccount(account: WebDavCredentials?) {
        if (account == webDavAccount) return
        webDavAccount = account
        webDavAccountRevision++
        _webDavPreview.value = SettingsWebDavPreview(WebDavBackupSource.Latest)
        _webDavBackupCatalog.value = null
        _webDavLastArchivedId.value = null
        _webDavActionResult.value = null
        _webDavConnectionState.value = if (account == null) SettingsWebDavConnectionState.Unconfigured
        else SettingsWebDavConnectionState.Disconnected
    }

    /** 串行化预览和写入，避免同页操作替换用户正在确认的目标。 */
    private fun runWebDavOperation(action: suspend () -> Unit) {
        if (_webDavBusy.value) return
        _webDavBusy.value = true
        viewModelScope.launch {
            try {
                action()
            } finally {
                _webDavBusy.value = false
            }
        }
    }

    /**
     * 清空所有数据
     *
     * 包括：
     * 1. 删除所有课程
     * 2. 删除所有学期
     * 3. 清除所有绑定凭据
     * 4. 恢复所有设置到默认值
     */
    internal fun clearAllData() {
        if (_clearDataState.value != SettingsClearDataState.Idle) return
        _clearDataState.value = SettingsClearDataState.Clearing
        viewModelScope.launch {
            val result = runSuspendCatching {
                // 全应用重置必须逐个删除 Profile 作用域凭据，禁止遗留其他课表账号。
                timetableProfileRepository.observeProfiles().first().forEach { profile ->
                    credentialsRepository.clearCredentials(profile.id)
                }
                courseRepository.deleteAllCourses()
                semesterRepository.deleteAllSemesters()
                settingsRepository.clearAllSettings()
            }
            _clearDataState.value = if (result.isSuccess) SettingsClearDataState.Succeeded else SettingsClearDataState.Failed
        }
    }

    private val _clearDataState = MutableStateFlow(SettingsClearDataState.Idle)
    internal val clearDataState = _clearDataState.asStateFlow()

    internal fun consumeClearDataResult(result: SettingsClearDataState) {
        _clearDataState.compareAndSet(result, SettingsClearDataState.Idle)
    }

    /** 获取操作时刻的活动 Profile，避免把凭据写入旧的选择。 */
    private suspend fun activeProfileId(): Long? =
        timetableProfileRepository.getActiveContext()?.profile?.id

    /** WebDAV 外部 I/O 异常的固定安全结果，不携带服务器地址或异常消息。 */
    private fun webDavOperationFailureResult(): WebDavSyncResult = WebDavSyncResult(
        success = false,
        message = "操作未完成，请稍后重试",
        code = SyncErrorCode.UNKNOWN,
    )

    /** ViewModel 只发布语义事件，用户可见文案由 UI 资源层决定。 */
    private suspend fun publishCredentialBindingResult(
        result: CredentialBindingMutationResult,
        successEvent: CredentialBindingUiEvent,
    ) {
        _credentialBindingEvents.emit(credentialBindingUiEvent(result, successEvent))
    }
}

/** 独立于上传和恢复的当前账号连通状态。 */
internal enum class SettingsWebDavConnectionState {
    /** 尚未保存账号配置。 */
    Unconfigured,
    /** 正在探测已配置的 WebDAV 地址。 */
    Checking,
    /** 当前配置已通过只读访问检查。 */
    Connected,
    /** 当前配置尚未确认可访问。 */
    Disconnected,
}

/** 单消费者的 WebDAV 操作反馈，手动备份完成可使用底部提示。 */
internal data class SettingsWebDavMessage(
    /** 用户操作或连接探测的结果。 */
    val result: WebDavSyncResult,
    /** 仅手动上传真正成功时为 true。 */
    val uploadCompleted: Boolean = false,
)

/** 全应用清空的操作级状态，终态由可见界面消费一次。 */
/** 解绑按钮展示的档案与凭据身份。在同提供者换绑时，原快照保有旧代际。 */
internal data class EduUnbindTarget(
    val profileId: Long,
    val profileUuid: String,
    val provider: SyncProviderType,
    val revision: CredentialUnbindRevision,
) {
    fun matches(active: ActiveTimetableContext?, bound: SyncProviderType?): Boolean =
        active != null && active.profile.id == profileId && active.profile.uuid == profileUuid &&
            bound == provider && revision.profileUuid == profileUuid
}

/** 请求来源与预览同次发布，避免把显式版本的结果展示为 Latest。 */
internal data class SettingsWebDavPreview(
    val source: WebDavBackupSource,
    val result: WebDavSyncResult? = null,
)

internal enum class SettingsClearDataState {
    /** 等待用户确认或下一次操作。 */
    Idle,
    /** 正在执行原有清空步骤。 */
    Clearing,
    /** 所有步骤已返回成功。 */
    Succeeded,
    /** 至少一个步骤失败，界面显示失败回执。 */
    Failed,
}

/** 设置页凭据操作的语义结果；不携带硬编码用户文案。 */
enum class CredentialBindingUiEvent {
    Saved,
    Cleared,
    Rejected,
    Inconsistent,
}

/** 普通设置或根 Flow 的固定失败语义。 */
enum class SettingsUiEvent { OperationFailed }

/** 需要提交回执的外观滑杆。 */
internal enum class AppearanceSlider {
    OVERLAY, BLUR, BRIGHTNESS, CARD_HEIGHT, CARD_RADIUS, CARD_ALPHA, DIVIDER_WIDTH, DIVIDER_ALPHA;

    /** 读取持久化字段的滑杆表示，整数项也使用已提交的精确刻度。 */
    fun persistedValue(settings: AppSettings): Float = when (this) {
        OVERLAY -> settings.transparency
        BLUR -> settings.backgroundBlur
        BRIGHTNESS -> settings.backgroundBrightness
        CARD_HEIGHT -> settings.courseItemHeightDp.toFloat()
        CARD_RADIUS -> settings.cardCornerRadius.toFloat()
        CARD_ALPHA -> settings.cardAlpha
        DIVIDER_WIDTH -> settings.dividerWidthDp
        DIVIDER_ALPHA -> settings.dividerAlpha
    }
}

internal fun settingsUiEventFlow(channel: Channel<SettingsUiEvent>) = channel.receiveAsFlow()

internal fun <T> recoverSettingsFlow(
    upstream: kotlinx.coroutines.flow.Flow<T>,
    fallback: T,
    onFailure: suspend () -> Unit,
): kotlinx.coroutines.flow.Flow<T> = upstream.catch { failure ->
    if (failure is CancellationException) throw failure
    if (failure is Exception) { onFailure(); emit(fallback) } else throw failure
}

/** 纯映射便于验证失败与不一致状态不会被误报为保存成功。 */
internal fun credentialBindingUiEvent(
    result: CredentialBindingMutationResult,
    successEvent: CredentialBindingUiEvent,
): CredentialBindingUiEvent = when (result) {
    is CredentialBindingMutationResult.Success -> successEvent
    is CredentialBindingMutationResult.Rejected -> CredentialBindingUiEvent.Rejected
    is CredentialBindingMutationResult.Inconsistent -> CredentialBindingUiEvent.Inconsistent
}

/**
 * 本地备份 UI 状态
 *
 * @property isProcessing 是否正在执行导入/导出
 * @property success 结果是否成功（null 表示尚未执行）
 * @property message 当前提示文案
 * @property recoveryRequired 还原失败且补偿也失败，当前数据库内容已不一致，
 *   必须重启进入 Recovery 引导，不能继续使用
 */
data class LocalBackupUiState(
    val isProcessing: Boolean = false,
    val success: Boolean? = null,
    val message: String = "",
    val recoveryRequired: Boolean = false
)

/**
 * 本地备份预览 UI 状态
 *
 * @property isLoading 是否正在读取预览
 * @property success 结果是否成功（null 表示尚未读取）
 * @property message 当前提示文案
 * @property preview 预览数据
 * @property pendingUri 待还原文件 URI
 */
data class LocalBackupPreviewUiState(
    val isLoading: Boolean = false,
    val success: Boolean? = null,
    val message: String = "",
    val preview: LocalBackupPreview? = null,
    val pendingUri: String? = null,
    internal val digest: String? = null,
)

/**
 * 日历导出 UI 状态
 */
data class CalendarExportUiState(
    val isProcessing: Boolean = false,
    val success: Boolean? = null,
    val message: String = ""
)

/**
 * 将备份结果映射为 UI 状态
 */
private fun LocalBackupResult.toUiState(): LocalBackupUiState {
    return LocalBackupUiState(
        isProcessing = false,
        success = success,
        message = message,
        // 必须透传：补偿失败意味着数据库内容已不一致，UI 需明确要求用户立即重启进入
        // Recovery，而不是只显示一条普通错误文案后让用户继续使用。
        recoveryRequired = recoveryRequired
    )
}

/**
 * 将预览结果映射为 UI 状态
 */
private fun LocalBackupPreviewResult.toUiState(pendingUri: String): LocalBackupPreviewUiState {
    return LocalBackupPreviewUiState(
        isLoading = false,
        success = success,
        message = message,
        preview = preview,
        pendingUri = pendingUri,
        digest = digest,
    )
}
