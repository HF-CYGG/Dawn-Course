package com.dawncourse.feature.import_module

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportCommitResult
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.DiagnosticSampleRepository
import com.dawncourse.core.domain.repository.ImportCommitRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.usecase.GetEduFingerprintCatalogUseCase
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.import_module.engine.IncompleteQiangZhiWebTimetable
import com.dawncourse.feature.import_module.engine.QiangZhiApiEngine
import com.dawncourse.feature.import_module.engine.SmartTimetableCapture
import com.dawncourse.feature.import_module.engine.SmartTimetableCaptureBlock
import com.dawncourse.feature.import_module.engine.SmartTimetableRead
import com.dawncourse.feature.import_module.engine.SmartTimetableSelection
import com.dawncourse.feature.import_module.engine.hasQiangZhiPersonalRoute
import com.dawncourse.feature.import_module.engine.matchEduFingerprint
import com.dawncourse.feature.import_module.engine.preferredSmartProvider
import com.dawncourse.feature.import_module.engine.readGenericQiangZhiWebTimetable
import com.dawncourse.feature.import_module.engine.readQiangZhiWebPreviewCourses
import com.dawncourse.feature.import_module.engine.selectSmartTimetable
import com.dawncourse.feature.import_module.engine.smartFallbackProviders
import com.dawncourse.feature.import_module.engine.ParserSelectionPolicy
import com.dawncourse.feature.import_module.engine.ScriptEngine
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.SchoolAdapterAuthorizationLost
import com.dawncourse.feature.import_module.catalog.SchoolCatalogParser
import com.dawncourse.feature.import_module.catalog.SchoolCatalogPreview
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.catalogParserDependencies
import com.dawncourse.feature.import_module.catalog.schoolCaptureError
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.LocalImportException
import com.dawncourse.feature.import_module.model.LocalTimetableHtml
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import com.dawncourse.feature.import_module.model.findTimetableTerms
import com.dawncourse.feature.import_module.model.initialImportSectionTimeError
import com.dawncourse.feature.import_module.model.readLocalTimetableHtml
import com.dawncourse.feature.import_module.model.readLocalTimetablePreviewCourses
import com.dawncourse.feature.import_module.model.staticTimetableForParser
import com.dawncourse.feature.import_module.model.sourceTermMatchesDestination
import com.dawncourse.feature.import_module.model.MAX_IMPORT_BYTES
import com.dawncourse.feature.import_module.model.parseLocalCourseFile
import com.dawncourse.feature.import_module.model.parseWakeUpExport
import com.dawncourse.feature.import_module.model.readImportBytes
import com.dawncourse.feature.import_module.model.wakeUpShareKey
import com.dawncourse.feature.import_module.model.XiaoaiCourse
import com.dawncourse.feature.import_module.model.convertXiaoaiCoursesToParsedCourses
import com.dawncourse.feature.import_module.model.dedupeParsedCourses
import com.dawncourse.feature.import_module.model.parseParsedCoursesFromRaw
import com.dawncourse.feature.import_module.model.parseXiaoaiProviderResult
import com.dawncourse.feature.import_module.model.toDomainCourse
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject

enum class ImportStep {
    Input,      // 步骤一：输入源选择
    WebView,    // 步骤二：网页抓取
    Review      // 步骤三：预览与确认
}

/**
 * 导入页面的 UI 状态
 *
 * @property step 当前所处的步骤
 * @property webUrl 当前 WebView 加载的 URL
 * @property parsedCourses 已解析出的课程列表 (临时数据)
 * @property semesterStartDate 新建学期的本地日首 Unix 毫秒时间戳，无设置时沿用导入预览的兜底日期。
 * @property weekCount 学期总周数
 * @property detectedMaxSection 检测到的最大节次 (用于自动设置作息表)
 * @property courseDuration 单节课时长 (分钟)
 * @property breakDuration 小课间时长 (分钟)
 * @property bigBreakDuration 大课间时长 (分钟)
 * @property sectionsPerBigSection 每个大节包含的小节数
 * @property amStartTime 上午第一节开始时间
 * @property pmStartTime 下午第一节开始时间
 * @property pmStartSection 下午第一节的节次号
 * @property eveStartTime 晚上第一节开始时间
 * @property eveStartSection 晚上第一节的节次号
 * @property sectionTimes 生成的或用户修改的具体作息时间表
 * @property resultText 解析结果或错误提示文本
 * @property isLoading 是否正在进行耗时操作 (加载网页、执行解析)
 */
data class ImportUiState(
    val step: ImportStep = ImportStep.Input,
    val webUrl: String = "",
    val parsedCourses: List<ParsedCourse> = emptyList(),
    val schoolCatalog: SchoolCatalogSnapshot? = null,
    val recentSchoolIds: List<String> = emptyList(),
    val schoolDirectoryUnavailable: Boolean = false,
    val schoolDirectoryLoading: Boolean = false,
    /** 远程入口失效后，使用原有选校弹层重新选定入口。 */
    val reopenSchoolDirectory: Boolean = false,
    /** 导航参数绑定到选中快照，刷新撤回时按此判断当前会话归属。 */
    val webSchoolAdapter: SchoolCatalogAdapter? = null,
    val genericWebProvider: TimetableHtmlProvider? = null,
    val smartWebImport: Boolean = false,
    /** HTML 文件等待用户核对提供方；网页正文只在本次导入内存中保留。 */
    val htmlFileTerm: String? = null,
    val htmlFileProvider: TimetableHtmlProvider? = null,
    val htmlFileProviderLocked: Boolean = false,
    val htmlFileSchoolLabel: String? = null,
    val sourceAcademicTerm: String? = null,
    val sourceStartDateConfirmed: Boolean = false,
    
    // 学期设置
    val semesterStartDate: Long = System.currentTimeMillis(),
    val weekCount: Int = 20,
    
    // 时间与节次设置
    val detectedMaxSection: Int = 12,
    val courseDuration: Int = 45,
    val breakDuration: Int = 10,
    val bigBreakDuration: Int = 20, // 大课间 (如第2-3节之间) 的时长
    val sectionsPerBigSection: Int = 2, // 多少节课算一个大节 (通常为2)
    
    // 关键时间节点设置
    val amStartTime: LocalTime = LocalTime.of(8, 0),
    val pmStartTime: LocalTime = LocalTime.of(14, 0),
    val pmStartSection: Int = 5,
    val eveStartTime: LocalTime = LocalTime.of(19, 0),
    val eveStartSection: Int = 9,

    val sectionTimes: List<SectionTime> = emptyList(),
    val generatedSectionTimes: Boolean = false,
    val showWakeUpShareConsent: Boolean = false,

    val resultText: String = "",
    val isLoading: Boolean = false,
    /** 页面进入时捕获的默认 Profile，解析期间切换课表不会改变该值。 */
    val capturedProfileId: Long? = null,
    /** 当前提交落点；课程写入时由 ImportCommitRepository 再次强制校验。 */
    val destination: ImportDestination? = null,
    /** 可选 Profile/学期列表仅用于前台选择，不保存任何凭据。 */
    val profileTargets: List<ImportProfileTarget> = emptyList(),
    /** 新建 Profile 时的展示名称。 */
    val newProfileName: String = "",
    val applyMode: ImportApplyMode = ImportApplyMode.MERGE,
    /** 缺少完整来源证据的草稿只能新建学期或合并，不能按缺席课程生成删除。 */
    val reviewAllowsReplace: Boolean = true,
    val targetCourses: List<Course> = emptyList(),
    val targetSectionTimes: List<SectionTime> = emptyList(),
    val targetSemester: Semester? = null,
    val targetPolicy: CourseCalendarPolicy = CourseCalendarPolicy(),
    val targetReady: Boolean = true,
    val pendingChanges: ImportChangePreview? = null,
    val committedBatchId: String? = null,
    val commitFinished: Boolean = false,
    /** 草稿日期来自用户配置或来源提供的日期，独立于校历确认和预览兜底。 */
    val hasConfiguredDraftStartDate: Boolean = false,
) {
    /** 直达网页步骤时为无来源的会话补齐通用提供方选择。 */
    internal fun needsGenericTimetableChoice(): Boolean = webSchoolAdapter == null && genericWebProvider == null && !smartWebImport

    /** 学校、手选和智能入口各自绑定独立的捕获策略。 */
    internal fun canParseSmartTimetable(): Boolean = step == ImportStep.WebView && !isLoading &&
        webSchoolAdapter == null && genericWebProvider == null && smartWebImport

    /** 新建使用待保存配置，既有学期使用明确选中的实际周数。 */
    internal fun reviewWeekCount(): Int {
        return (targetSemester?.weekCount ?: weekCount).coerceIn(1, MAX_WEEKS)
    }

    /** 网格保留配置节次及所有有效候选占用节次。 */
    internal fun reviewSectionCount(): Int {
        val configured = if (destination is ImportDestination.OverwriteSemester) {
            maxOf(
                targetSectionTimes.size,
                targetPolicy.defaultSectionTimes?.size ?: 0,
                targetPolicy.datedSectionTimes.maxOfOrNull { it.sectionTimes.size } ?: 0,
            )
        }
            else detectedMaxSection
        val occupied = (parsedCourses.asSequence().map { it.startSection.toLong() + it.duration - 1 } +
            targetCourses.asSequence().map { it.startSection.toLong() + it.duration - 1 })
            .filter { it in 1..MAX_SECTIONS.toLong() }.maxOrNull()?.toInt() ?: 0
        return maxOf(1, configured, occupied).coerceAtMost(MAX_SECTIONS)
    }
}

/** 导入预览可选择的既有 Profile 与其学期，禁止 UI 直接访问 DAO。 */
data class ImportProfileTarget(
    val profileId: Long,
    val profileName: String,
    val semesters: List<ImportSemesterTarget>,
)

/** 明确覆盖目标需要同时携带 Profile 与 Semester，避免仅凭学期 ID 猜测归属。 */
data class ImportSemesterTarget(
    val semesterId: Long,
    val semesterName: String,
    val weekCount: Int,
)

/** 导入外部 I/O 失败时的固定用户提示，禁止拼接异常、URL 或凭据。 */
internal fun importOperationFailureText(): String = "导入失败，请稍后重试"

/**
 * 导入功能 ViewModel
 *
 * 负责处理课程导入的全流程业务逻辑：
 * 1. 网页源码获取与多策略解析 (支持 JSON/HTML/JS 脚本)
 * 2. 课程数据预览与编辑 (增删改)
 * 3. 学期与作息时间配置 (智能推断与手动调整)
 * 4. 最终数据入库 (同步更新 Room 数据库和 DataStore 设置)
 */
@HiltViewModel
class ImportViewModel @Inject constructor(
    private val application: Application,
    private val scriptEngine: ScriptEngine,
    private val qiangZhiApiEngine: QiangZhiApiEngine,
    private val diagnosticSampleRepository: DiagnosticSampleRepository,
    private val importCommitRepository: ImportCommitRepository,
    private val courseRepository: CourseRepository,
    private val calendarRepository: CourseCalendarRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val schoolCatalogRepository: SchoolCatalogRepository,
    private val schoolCatalogParser: SchoolCatalogParser,
    private val getEduFingerprintCatalog: GetEduFingerprintCatalogUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImportUiState().withReviewSourceDate())
    val uiState = _uiState.asStateFlow()
    private val batchAccess = importBatchAccess(application)
    internal val latestBatchId = batchAccess.latestBatchId
    private val _undoPreview = MutableStateFlow<ImportUndoPreview?>(null)
    internal val undoPreview = _undoPreview.asStateFlow()

    /** 只登记可取消的浏览器网络读取。持久提交和撤销从不进入此槽位。 */
    private class BrowserImportRead(val origin: ImportBrowserReadOrigin) {
        var loadingMessage: String? = null
        val busy get() = loadingMessage != null
        var job: Job? = null
    }

    private var browserImportRead: BrowserImportRead? = null

    internal fun isBrowserImportReading(session: Any): Boolean =
        browserImportRead?.let { it.origin.session === session && it.busy } == true

    internal fun cancelBrowserImportRead(session: Any) {
        val read = browserImportRead?.takeIf { it.origin.session === session } ?: return
        browserImportRead = null
        read.job?.cancel()
        if (read.busy && _uiState.value.step == ImportStep.WebView) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    resultText = it.resultText.takeUnless { text -> text == read.loadingMessage }.orEmpty(),
                )
            }
        }
    }

    private fun launchImportRead(
        browserOrigin: ImportBrowserReadOrigin?,
        run: suspend (isCurrent: () -> Boolean, markBusy: (String) -> Unit) -> Unit,
    ) {
        if (browserOrigin == null) {
            viewModelScope.launch { run({ true }, { _ -> }) }
            return
        }
        if (browserImportRead != null || _uiState.value.step != ImportStep.WebView || !browserOrigin.isCurrent()) return
        val read = BrowserImportRead(browserOrigin)
        browserImportRead = read
        read.job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            fun current() = browserImportRead === read && _uiState.value.step == ImportStep.WebView &&
                read.origin.isCurrent()
            try {
                if (current()) run(::current) { message -> read.loadingMessage = message }
            } finally {
                if (browserImportRead === read) {
                    browserImportRead = null
                    if (read.busy && _uiState.value.step == ImportStep.WebView && _uiState.value.isLoading) {
                        _uiState.update { it.copy(isLoading = false) }
                    }
                }
            }
        }
        read.job?.start()
    }

    /** 起迪同步持有独立本地解析任务，页面离开时只撤销同一令牌的消费权。 */
    private class QidiImportRead(val owner: QidiExtractionOwner) {
        var job: Job? = null
    }

    private var qidiImportRead: QidiImportRead? = null

    internal fun qidiParseState(owner: QidiExtractionOwner): ImportUiState? =
        _uiState.value.takeIf { owner.isActive && qidiImportRead?.owner === owner }

    internal fun cancelQidiParse(owner: QidiExtractionOwner) {
        owner.invalidate()
        val read = qidiImportRead?.takeIf { it.owner === owner } ?: return
        qidiImportRead = null
        read.job?.cancel()

        _uiState.update {
            it.copy(
                parsedCourses = emptyList(),
                isLoading = false,
                resultText = "",
            )
        }
    }

    private fun launchQidiImportRead(read: QidiImportRead, run: suspend (() -> Boolean) -> Unit) {
        if (read.job?.isActive == true || !read.owner.isActive) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            fun current() = qidiImportRead === read && read.owner.isActive
            if (current()) run(::current)
        }
        read.job = job
        job.start()
    }

    private var pendingWakeUpShareKey: String? = null
    private var pendingHtmlFile: LocalTimetableHtml? = null
    private var targetReadJob: Job? = null
    private var catalogReadJob: Job? = null
    private var schoolOpenJob: Job? = null
    // 本地解析的所有权只跨这次挂起调用，退出后的回执不能释放别的导入任务。
    private var visibleWebParseOwner: Any? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching { diagnosticSampleRepository.cleanupExpired() }
        }
        viewModelScope.launch {
            val undoAvailableOnStep = uiState.map { state ->
                !state.isLoading && (state.step == ImportStep.Input || state.step == ImportStep.Review && state.commitFinished)
            }.distinctUntilChanged()
            combine(latestBatchId, undoAvailableOnStep) { id, idle -> id.takeIf { idle } }
                .distinctUntilChanged().collectLatest { id ->
                    _undoPreview.value = null
                    if (id != null) {
                        val preview = batchAccess.previewLatestUndo(importCommitRepository).getOrNull()
                        if (preview?.batchId == id && latestBatchId.value == id) _undoPreview.value = preview
                    }
                }
        }
        viewModelScope.launch {
            val lastImportUrl = runSuspendCatching {
                settingsRepository.settings.first().lastImportUrl
            }.getOrNull()
            if (!lastImportUrl.isNullOrBlank()) {
                _uiState.update { if (it.step == ImportStep.Input && it.webUrl.isBlank()) it.copy(webUrl = lastImportUrl) else it }
            }
        }
    }

    /**
     * 设置当前导入步骤
     *
     * 切换步骤时会重置部分临时状态，如解析结果和错误信息，确保流程清晰。
     */
    fun setStep(step: ImportStep) {
        if (_uiState.value.isLoading) return
        visibleWebParseOwner = null

        pendingWakeUpShareKey = null
        pendingHtmlFile = null
        _uiState.update { 
            it.withReviewSourceDate().copy(
                step = step,
                webSchoolAdapter = null,
                reopenSchoolDirectory = false,

                genericWebProvider = null,
                smartWebImport = false,
                parsedCourses = emptyList(),
                commitFinished = false,
                committedBatchId = null,
                pendingChanges = null,
                reviewAllowsReplace = true,
                generatedSectionTimes = false,
                sectionTimes = emptyList(),
                showWakeUpShareConsent = false,
                htmlFileTerm = null,
                htmlFileProvider = null,
                htmlFileProviderLocked = false,
                htmlFileSchoolLabel = null,
                resultText = "",
                isLoading = false,

            )
        }
    }

    fun updateWebUrl(url: String) {
        _uiState.update { it.copy(webUrl = url) }
    }

    /** 默认本地读取；用户主动刷新时沿用仓库的验签、缓存和回退。 */
    fun loadSchoolDirectory(refresh: Boolean = false) {
        if (catalogReadJob?.isActive == true || !refresh && _uiState.value.schoolCatalog != null) return
        _uiState.update { it.copy(schoolDirectoryLoading = true) }
        catalogReadJob = viewModelScope.launch {
            if (refresh && _uiState.value.schoolCatalog == null) {
                schoolCatalogRepository.getCatalog().getOrNull()?.let { local ->
                    _uiState.update { it.copy(schoolCatalog = local, recentSchoolIds = recentSchoolIds()) }
                }
            }
            val catalog = schoolCatalogRepository.getCatalog(refresh)
            val recent = recentSchoolIds()
            _uiState.update { it.withRefreshedSchoolDirectory(catalog, recent) }
        }
    }

    internal fun consumeSchoolDirectoryReopen() {
        _uiState.update { it.copy(reopenSchoolDirectory = false) }
    }

    /** 进入导入时刷新公开目录。 */
    internal fun refreshImportSources() = loadSchoolDirectory(refresh = true)

    /** 只长期保存最近使用的目录 ID；登录仍由用户在现有 WebView 内完成。 */
    fun openSchool(id: String, isCurrent: () -> Boolean = { true }) {
        val state = _uiState.value
        if (state.isLoading || state.step != ImportStep.Input) return
        val catalog = state.schoolCatalog ?: return
        val adapter = catalog.adapters.firstOrNull { it.id == id } ?: return
        if (!canOpenSchoolAdapter(adapter, catalog)) return
        val loginUrl = adapter.loginUrl ?: return
        schoolOpenJob?.cancel()
        schoolOpenJob = viewModelScope.launch {
            val latest = schoolCatalogRepository.getCatalog().getOrNull()
            val live = _uiState.value
            if (!isCurrent() || live.step != ImportStep.Input || live.isLoading) return@launch
            if (latest == null || latest.adapters.firstOrNull { it.id == id } != adapter || !canOpenSchoolAdapter(adapter, latest)) {
                _uiState.update { it.copy(schoolCatalog = latest ?: it.schoolCatalog) }
                updateResultText(schoolCaptureError("entry_mismatch").message.orEmpty())
                return@launch
            }
            val recent = updateRecentSchool(adapter.schoolId)
            setStep(ImportStep.WebView)
            _uiState.update {
                it.copy(webUrl = loginUrl, webSchoolAdapter = adapter, recentSchoolIds = recent)
            }
        }
    }

    /** 通用网页会话从地址输入开始，不继承学校入口、签名 scope 或登录地址。 */
    fun openGenericTimetable(provider: TimetableHtmlProvider) {
        openGenericWeb(provider, smart = false)
    }

    fun openSmartTimetable() = openGenericWeb(null, smart = true)

    private fun openGenericWeb(provider: TimetableHtmlProvider?, smart: Boolean) {
        val state = _uiState.value
        if (state.isLoading || state.step !in setOf(ImportStep.Input, ImportStep.WebView)) return
        setStep(ImportStep.WebView)
        _uiState.update { it.copy(webUrl = "", genericWebProvider = provider, smartWebImport = smart) }
    }

    internal suspend fun verifySchoolCapture(adapter: SchoolCatalogAdapter, isCurrent: () -> Boolean): SchoolCatalogParserRef? {
        val state = _uiState.value
        if (state.step != ImportStep.WebView || state.webSchoolAdapter != adapter || state.isLoading || !isCurrent()) {
            throw schoolCaptureError("entry_mismatch")
        }
        return withSchoolAuthorization(adapter, isCurrent) { schoolCatalogParser.bindCurrentParser(adapter) }
    }

    private suspend fun <T> withSchoolAuthorization(
        adapter: SchoolCatalogAdapter,
        isCurrent: () -> Boolean,
        check: suspend () -> T,
    ): T = try {
        check()
    } catch (revoked: SchoolAdapterAuthorizationLost) {
        withContext(Dispatchers.Main.immediate) {
            val ownsSession = isCurrent()
            _uiState.update { it.closeRevokedSchoolSession(adapter, revoked.latest, ownsSession) }
        }
        throw revoked
    }

    private fun updateRecentSchool(id: String): List<String> {
        val recent = (listOf(id) + recentSchoolIds()).distinct().take(5)
        application.getSharedPreferences("school_directory", android.content.Context.MODE_PRIVATE)
            .edit().putString("recent_ids", recent.joinToString(",")).apply()
        return recent
    }

    private fun recentSchoolIds(): List<String> =
        application.getSharedPreferences("school_directory", android.content.Context.MODE_PRIVATE)
            .getString("recent_ids", "").orEmpty().split(',').filter(String::isNotBlank).take(5)

    /** SAF 与系统分享文件统一由有界文件读取流程处理。 */
    fun importLocalFile(uri: android.net.Uri) {
        readCourseFile(uri)
    }

    fun importSchoolFile(uri: android.net.Uri, adapterId: String) {
        val catalog = _uiState.value.schoolCatalog
        val adapter = catalog?.adapters?.firstOrNull { it.id == adapterId }
        val provider = adapter?.takeIf(::canImportSchoolFile)?.let { timetableProvider(it.provider) }
        if (adapter == null || provider == null) {
            updateResultText("学校文件入口已变更，请重新选择学校和文件")
            return
        }
        val school = catalog?.schools?.firstOrNull { it.id == adapter.schoolId }
        val label = listOfNotNull(school?.name, adapter.campus).joinToString(" · ")
        val recent = updateRecentSchool(adapter.schoolId)
        _uiState.update { it.copy(recentSchoolIds = recent) }
        readCourseFile(uri, provider, label)
    }

    private fun readCourseFile(
        uri: android.net.Uri,
        expectedProvider: TimetableHtmlProvider? = null,
        schoolLabel: String? = null,
    ) {
        if (_uiState.value.isLoading || _uiState.value.step != ImportStep.Input) return
        dismissHtmlFile()
        _uiState.update { it.copy(isLoading = true, resultText = "") }
        viewModelScope.launch {
            val result = runSuspendCatching {
                withContext(Dispatchers.IO) {
                    val (name, bytes) = readSelectedFile(uri)
                    val html = readLocalTimetableHtml(name, bytes, expectedProvider)
                    if (html == null) {
                        if (expectedProvider != null) throw LocalImportException("请选择从教务系统保存的 HTML 课表")
                        null to parseLocalCourseFile(name, bytes)
                    } else {
                        html to emptyList()
                    }
                }
            }
            result.fold(onSuccess = { (html, courses) ->
                if (html == null) {
                    showCourseReview(courses, "本地课表文件已解析，请核对课程", suggestTimes = false)
                } else {
                    pendingHtmlFile = html
                    _uiState.update {
                        it.copy(
                            isLoading = false, htmlFileTerm = html.term,
                            htmlFileProvider = expectedProvider ?: html.detectedProvider,
                            htmlFileProviderLocked = expectedProvider != null || html.detectedProvider != null,
                            htmlFileSchoolLabel = schoolLabel,
                        )
                    }
                }
            }, onFailure = ::showLocalFileFailure)
        }
    }

    private fun readSelectedFile(uri: android.net.Uri): Pair<String, ByteArray> {
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) {
            throw LocalImportException("请从文件选择器重新选择该课表")
        }
        val resolver = application.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }.orEmpty()
        }.getOrDefault("")
        val bytes = resolver.openInputStream(uri)?.use { it.readImportBytes() }
            ?: throw LocalImportException("无法读取课表文件，请重新选择")
        return name to bytes
    }

    /** 取消时释放文件，不影响其他导入路径。 */
    fun dismissHtmlFile() {
        pendingHtmlFile = null
        _uiState.update {
            it.copy(htmlFileTerm = null, htmlFileProvider = null, htmlFileProviderLocked = false, htmlFileSchoolLabel = null)
        }
    }

    /** 使用随包脚本和共享隔离执行器，整个文件流程保持离线。 */
    fun confirmHtmlFile(provider: TimetableHtmlProvider) {
        val draft = pendingHtmlFile ?: return
        if (_uiState.value.isLoading || _uiState.value.step != ImportStep.Input) return
        val state = _uiState.value
        if (state.htmlFileProviderLocked && state.htmlFileProvider != provider) return
        val source = listOfNotNull("本地 HTML", state.htmlFileSchoolLabel, provider.label, draft.term).joinToString(" · ")
        dismissHtmlFile()
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = runSuspendCatching {
                val courses = withContext(Dispatchers.IO) { parseBuiltInTimetable(draft, provider) }
                showCourseReview(
                    courses, "$source · 请核对课程及学期",
                    suggestTimes = false, sourceAcademicTerm = draft.term,
                )
            }
            result.exceptionOrNull()?.let(::showLocalFileFailure)
        }
    }

    private suspend fun parseBuiltInTimetable(
        draft: LocalTimetableHtml,
        provider: TimetableHtmlProvider,
        strictQiangZhiWeb: Boolean = false,
    ): List<ParsedCourse> {
        fun readAsset(path: String) = application.assets.open(path).use {
            it.readImportBytes().toString(Charsets.UTF_8)
        }
        val parser = readAsset("parsers/${provider.parser}")
        val script = if (strictQiangZhiWeb) {
            val guard = readAsset("school-catalog/qiangzhi-web-strict.js")
            "$parser\n;($guard)($MAX_WEEKS, $MAX_SECTIONS);"
        } else parser
        val execution = scriptEngine.parseHtml(
            script = script,
            html = staticTimetableForParser(draft, provider),
            harnessSource = readAsset("runtime/script_host.js"),
            dependencies = catalogParserDependencies(provider.parser).map(::readAsset),
        )
        return if (strictQiangZhiWeb) readQiangZhiWebPreviewCourses(draft.html, execution)
        else readLocalTimetablePreviewCourses(execution)
    }

    private suspend fun readGenericBuiltIn(
        html: String,
        provider: TimetableHtmlProvider,
        smartCapture: SmartTimetableCapture? = null,
    ): List<ParsedCourse> {
        val draft = LocalTimetableHtml(html, "", provider)
        if (provider != TimetableHtmlProvider.QIANGZHI) return parseBuiltInTimetable(draft, provider)
        return readGenericQiangZhiWebTimetable(
            html, qiangZhiApiEngine, smart = smartCapture != null,
            confirmedPersonalRoute = smartCapture?.hasQiangZhiPersonalRoute() == true,
        ) { scriptHtml ->
            parseBuiltInTimetable(draft.copy(html = scriptHtml), provider, strictQiangZhiWeb = true)
        }
    }

    /** 通用手动选择只运行对应的随包解析器，复用文件预览且不自动判定学校或学期。 */
    internal suspend fun parseGenericTimetable(
        html: String,
        provider: TimetableHtmlProvider,
        isCurrent: () -> Boolean = { true },
        sameCapture: suspend () -> Boolean = { true },
    ) {
        val state = _uiState.value
        if (state.step != ImportStep.WebView || state.isLoading || state.webSchoolAdapter != null ||
            state.genericWebProvider != provider || !isCurrent()
        ) return
        if (html.isBlank() || html.length > 250_000) {
            updateResultText("未找到可读取的课表，请打开个人课表页面，或改用文件导入")
            return
        }
        parseVisibleWebTimetable(isCurrent, sameCapture) { stillCurrent ->
            val courses = withContext(Dispatchers.IO) {
                readGenericBuiltIn(html, provider)
            }
            showCourseReview(
                courses, "${provider.label}通用课表 · 请核对课程及学期", suggestTimes = false,
                isCurrent = stillCurrent,
            )
        }
    }

    /** 手选正方和智能会话只将已核验投影交给随包正方解析器，直接进入本地预览。 */
    internal suspend fun parseZhengfangMobileTimetable(
        capture: ZhengfangMobilePageCapture.Ready,
        isCurrent: () -> Boolean,
        sameCapture: suspend () -> Boolean,
    ) {
        val state = _uiState.value
        if (state.webSchoolAdapter != null || !state.smartWebImport && state.genericWebProvider != TimetableHtmlProvider.ZHENGFANG) return
        parseVisibleWebTimetable(isCurrent, sameCapture, "正在本地解析正方课表") { stillCurrent ->
            val courses = withContext(Dispatchers.IO) {
                // 正方的静态输入入口原样传递已裁剪的 kbList JSON。
                readGenericBuiltIn(capture.input, TimetableHtmlProvider.ZHENGFANG)
            }
            showCourseReview(
                courses, "正方个人课表 · ${capture.contentTerm} · 请核对课程与学期",
                suggestTimes = false, sourceAcademicTerm = capture.contentTerm, allowReplace = false,
                isCurrent = stillCurrent,
            )
        }
    }

    /** 导航代数和当前正文在发布预览前均须有效，包含读取本地设置的挂起窗口。 */
    private suspend fun parseVisibleWebTimetable(
        isCurrent: () -> Boolean,
        sameCapture: suspend () -> Boolean,
        message: String? = null,
        readAndReview: suspend (suspend () -> Boolean) -> Boolean,
    ) {
        val state = _uiState.value
        if (state.step != ImportStep.WebView || state.isLoading || !isCurrent()) return
        val owner = Any()
        visibleWebParseOwner = owner
        _uiState.update {
            it.copy(isLoading = true, resultText = message ?: it.resultText)
        }
        fun current() = visibleWebParseOwner === owner && _uiState.value.step == ImportStep.WebView && isCurrent()
        try {
            val result = runSuspendCatching {
                readAndReview { current() && sameCapture() && current() }
            }
            if (current()) {
                result.exceptionOrNull()?.let(::showLocalFileFailure)
                if (result.getOrNull() == false) updateResultText("课表已切换，请重新提取")
            }
        } finally {
            if (visibleWebParseOwner === owner) {
                visibleWebParseOwner = null
                _uiState.update {
                    if (it.step == ImportStep.WebView) {
                        it.copy(
                            isLoading = false,
                            resultText = if (it.resultText == message) "" else it.resultText,
                        )
                    } else it
                }
            }
        }
    }

    /** 使用可见表格证据和本机解析结果，课程仍须经现有核对流程确认。 */
    internal suspend fun parseSmartTimetable(
        read: SmartTimetableRead,
        sameNavigation: () -> Boolean,
        sameCapture: suspend () -> Boolean,
    ) {
        if (!_uiState.value.canParseSmartTimetable() || !sameNavigation()) return
        parseVisibleWebTimetable(sameNavigation, sameCapture, "正在本地识别课表") { stillCurrent ->
            val capture = when (read) {
                is SmartTimetableCaptureBlock -> {
                    if (!stillCurrent()) return@parseVisibleWebTimetable false
                    val message = when (read) {
                        SmartTimetableCaptureBlock.ZHENGFANG_FRAME -> R.string.import_feedback_smart_zhengfang_frame
                        SmartTimetableCaptureBlock.FRAME_LIMIT -> R.string.import_feedback_smart_frame_limit
                    }
                    updateResultText(application.getString(message))
                    return@parseVisibleWebTimetable true
                }
                is SmartTimetableCapture -> read
            }
            if (capture.localHtml.isBlank()) return@parseVisibleWebTimetable false
            val catalog = getEduFingerprintCatalog()
            val match = catalog?.let { matchEduFingerprint(it, capture.probes, capture.isWebVpn) }
            val ranked = match?.ranked.orEmpty().map { it.system }
            val preferred = if (catalog != null && match != null) preferredSmartProvider(catalog, capture, match) else null
            val result = selectSmartTimetable(smartFallbackProviders(ranked), preferred) { provider ->
                if (!sameNavigation()) return@selectSmartTimetable emptyList()
                runSuspendCatching {
                    withContext(Dispatchers.IO) { readGenericBuiltIn(capture.localHtml, provider, smartCapture = capture) }
                }.getOrElse {
                    if (it is IncompleteQiangZhiWebTimetable) throw it
                    emptyList()
                }
            }
            when (result) {
                is SmartTimetableSelection.Ready -> showCourseReview(
                    result.courses, "智能识别课表 · 请核对课程及学期",
                    suggestTimes = false, isCurrent = stillCurrent,
                )
                SmartTimetableSelection.Conflict -> {
                    if (!stillCurrent()) return@parseVisibleWebTimetable false
                    updateResultText(application.getString(R.string.import_feedback_smart_parser_conflict))
                    true
                }
                SmartTimetableSelection.IncompleteQiangZhi -> {
                    if (!stillCurrent()) return@parseVisibleWebTimetable false
                    updateResultText(application.getString(R.string.import_feedback_smart_qiangzhi_incomplete))
                    true
                }
                SmartTimetableSelection.Empty -> {
                    if (!stillCurrent()) return@parseVisibleWebTimetable false
                    throw schoolCaptureError("no_courses")
                }
            }
        }
    }

    private fun showLocalFileFailure(failure: Throwable) {
        _uiState.update {
            it.copy(
                isLoading = false,
                resultText = when (failure) {
                    is LocalImportException, is SchoolCatalogImportException -> failure.message.orEmpty()
                    else -> "无法读取课表，请重新保存或选择其他格式"
                },
            )
        }
    }

    /** 目录会话固定当前采集授权、所选来源和解析正文。 */
    suspend fun parseSelectedSchool(
        capture: SchoolScheduleCapture,
        confirmedTerm: String,
        isCurrent: () -> Boolean,
        sameCapture: suspend () -> Boolean = { true },
    ) {
        val state = _uiState.value
        val adapter = state.webSchoolAdapter ?: return
        if (state.isLoading || state.step != ImportStep.WebView || !isCurrent()) return
        val term = findTimetableTerms(confirmedTerm).singleOrNull() ?: return
        if (capture.academicTerm?.let { it != term } == true) return
        parseVisibleWebTimetable(isCurrent, sameCapture, "正在本地解析学校课表") { stillCurrent ->
            val schoolName = state.schoolCatalog?.schools?.firstOrNull { it.id == adapter.schoolId }?.name
            val preview = withSchoolAuthorization(adapter, isCurrent) {
                schoolCatalogParser.parse(adapter, capture) {
                    withContext(Dispatchers.Main.immediate) { isCurrent() && _uiState.value.webSchoolAdapter == adapter }
                }.getOrThrow()
            }
            val source = listOfNotNull(schoolName, adapter.campus, adapter.name).joinToString(" · ")
            val parserLabel = application.getString(R.string.school_parser_generic)
            showCourseReview(
                preview.courses, application.getString(R.string.school_parser_review_source, source, term, parserLabel),
                suggestTimes = false, sourceAcademicTerm = term, schoolPreview = preview,
                allowReplace = capture.kind != SchoolScheduleCapture.Kind.ZHENGFANG_V9,
                isCurrent = {
                    stillCurrent() && runSuspendCatching {
                        withSchoolAuthorization(adapter, isCurrent) {
                            schoolCatalogParser.verifyCurrentPreview(adapter, preview.staticParser)
                        }
                    }.isSuccess && isCurrent() && _uiState.value.webSchoolAdapter == adapter
                },
            )
        }
    }

    /** 系统分享中的普通文本只尝试本地解析。手动进入 WakeUp 时允许直接填口令。 */
    fun importSharedText(text: String) = reviewExternalText(text, allowBareKey = false)

    fun importWakeUpText(text: String) = reviewExternalText(text, allowBareKey = true)

    private fun reviewExternalText(text: String, allowBareKey: Boolean) {
        if (_uiState.value.isLoading || _uiState.value.step != ImportStep.Input) return
        if (text.length > MAX_IMPORT_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
            updateResultText("分享文本过大，请拆分课表")
            return
        }
        val key = wakeUpShareKey(text, allowBareKey)
        if (key != null) {
            pendingWakeUpShareKey = key
            _uiState.update { it.copy(showWakeUpShareConsent = true) }
            return
        }
        runExternalImport("分享文本") {
            if (allowBareKey) parseWakeUpExport(text)
            else parseLocalCourseFile("分享文本", text.toByteArray(Charsets.UTF_8))
        }
    }

    fun dismissWakeUpShareConsent() {
        pendingWakeUpShareKey = null
        _uiState.update { it.copy(showWakeUpShareConsent = false) }
    }

    /** 只有用户确认后，才向 WakeUp 服务发送提取出的口令。 */
    fun confirmWakeUpShare() {
        val key = pendingWakeUpShareKey ?: return
        dismissWakeUpShareConsent()
        runExternalImport("WakeUp") {
            val url = java.net.URL("https://i.wakeup.fun/share_schedule/get?key=$key")
            val connection = url.openConnection() as java.net.HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "okhttp/3.14.9")
                connection.setRequestProperty("version", "243")
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                if (connection.responseCode != 200) {
                    throw LocalImportException("无法获取 WakeUp 分享，请检查网络或重新生成口令")
                }
                val response = connection.inputStream.use { it.readImportBytes() }.toString(Charsets.UTF_8)
                val wrapper = org.json.JSONObject(response)
                if (wrapper.optInt("code") != 200) throw LocalImportException("WakeUp 分享已失效，请重新分享")
                parseWakeUpExport(wrapper.getString("data"))
            } finally {
                connection.disconnect()
            }
        }
    }

    /** 文件和分享解析产生同一个检查页草稿。 */
    private fun runExternalImport(source: String, read: suspend () -> List<ParsedCourse>) {
        if (_uiState.value.isLoading || _uiState.value.step != ImportStep.Input) return
        _uiState.update { it.copy(isLoading = true, resultText = "") }
        viewModelScope.launch {
            val result = runSuspendCatching { withContext(Dispatchers.IO) { read() } }
            if (_uiState.value.step != ImportStep.Input) return@launch
            result.fold(
                onSuccess = { courses ->
                    if (courses.isEmpty()) {
                        _uiState.update { it.copy(isLoading = false, resultText = "未找到课程，请重新导出") }
                    } else {
                        showCourseReview(courses, "$source 解析出 ${courses.size} 条课程，请检查", suggestTimes = false)
                    }
                },
                onFailure = { failure ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            resultText = (failure as? LocalImportException)?.message ?: "读取$source 课表失败，请重新选择或导出",
                        )
                    }
                },
            )
        }
    }

    fun updateResultText(value: String) {
        _uiState.update { it.copy(resultText = value) }
    }
    
    /**
     * 更新新建学期的草稿设置。
     *
     * @param startDate 本地开学日开始时刻的 Unix 毫秒时间戳。
     * @param weeks 学期总周数
     * @param confirmedDate 用户是否显式确认开学日期。
     */
    fun updateSemesterSettings(startDate: Long, weeks: Int, confirmedDate: Boolean = false) {
        _uiState.update {
            if (it.destination is ImportDestination.OverwriteSemester) it else it.copy(
                semesterStartDate = startDate, weekCount = weeks,
                sourceStartDateConfirmed = it.sourceStartDateConfirmed || confirmedDate,
                hasConfiguredDraftStartDate = it.hasConfiguredDraftStartDate || confirmedDate,
            )
        }
    }

    /** 周数调整只更新草稿周数，日期及来源确认沿用原状态。 */
    internal fun updateReviewWeekCount(weeks: Int) {
        _uiState.update {
            if (it.destination is ImportDestination.OverwriteSemester) it else it.copy(weekCount = weeks)
        }
    }
    
    /**
     * 更新本次导入的作息草稿参数
     *
     * @param maxSection 最大节次
     * @param duration 单节时长
     * @param breakDuration 小课间
     * @param bigBreakDuration 大课间
     * @param sectionsPerBigSection 大节包含小节数
     */
    fun updateTimeSettings(maxSection: Int, duration: Int, breakDuration: Int, bigBreakDuration: Int, sectionsPerBigSection: Int) {
        _uiState.update { 
            it.copy(
                detectedMaxSection = maxSection, 
                courseDuration = duration, 
                breakDuration = breakDuration,
                bigBreakDuration = bigBreakDuration,
                sectionsPerBigSection = sectionsPerBigSection
            ) 
        }
    }
    
    /** 解析器和运行时只读取随包文件。 */
    private fun bundledImportScript(path: String): String =
        application.assets.open(path).use { it.readImportBytes().toString(Charsets.UTF_8) }

    /**
     * 更新作息时间节点设置 (上下午、晚上开始时间)
     */
    fun updateTimeNodeSettings(
        amStart: LocalTime,
        pmStart: LocalTime,
        pmStartSec: Int,
        eveStart: LocalTime,
        eveStartSec: Int
    ) {
        _uiState.update {
            it.copy(
                amStartTime = amStart,
                pmStartTime = pmStart,
                pmStartSection = pmStartSec,
                eveStartTime = eveStart,
                eveStartSection = eveStartSec
            )
        }
    }

    fun updateSectionTimes(times: List<SectionTime>) {
        _uiState.update { it.copy(sectionTimes = times, generatedSectionTimes = false) }
    }

    /**
     * 更新单节作息时间 (用户手动微调)
     */
    fun updateSectionTime(index: Int, time: SectionTime) {
        _uiState.update { state ->
            if (index < 0) return@update state
            val current = state.sectionTimes.toMutableList()
            if (index >= current.size) {
                return@update state
            }
            current[index] = time
            state.copy(sectionTimes = current, generatedSectionTimes = false)
        }
    }

    /**
     * 更新解析后的课程信息 (预览阶段编辑功能)
     */
    fun updateParsedCourse(index: Int, course: ParsedCourse) {
        _uiState.update { state ->
            val newCourses = state.parsedCourses.toMutableList()
            if (index in newCourses.indices) {
                newCourses[index] = course
            }
            state.copy(parsedCourses = newCourses)
        }
    }

    /**
     * 删除解析后的课程 (预览阶段删除功能)
     */
    fun deleteParsedCourse(index: Int) {
        _uiState.update { state ->
            val newCourses = state.parsedCourses.toMutableList()
            if (index in newCourses.indices) {
                newCourses.removeAt(index)
            }
            state.copy(parsedCourses = newCourses, resultText = "已删除 1 个课程")
        }
    }

    /**
     * 解析 WebView 返回的 JSON/HTML 结果
     *
     * 智能识别策略：
     * 1. 优先尝试作为 JSON 直接解析 (适配小爱课程表/内部格式)
     * 2. 如果失败，尝试作为 HTML 使用内置脚本逐个解析 (适配正方、青果等教务)
     */
    internal fun parseResultFromWebView(
        owner: QidiExtractionOwner,
        sourceUrl: String,
        raw: String,
    ): Boolean {
        val state = _uiState.value
        if (!owner.isActive || qidiImportRead != null || state.webSchoolAdapter != null || state.isLoading) return false
        val read = QidiImportRead(owner)
        qidiImportRead = read
        // 在订阅方轮询前清掉上次结果，避免主线程排队时消费旧课程。
        _uiState.update { it.copy(isLoading = true, resultText = "正在解析…", parsedCourses = emptyList()) }
        launchQidiImportRead(read) parse@{ current ->
            var droppedCount = 0
            try {
                val courses = withContext(Dispatchers.IO) {
                    if (qiangZhiApiEngine.isQiangZhiHost(sourceUrl)) {
                        val htmlCourses = qiangZhiApiEngine.parseHtmlWithJsoup(raw)
                        if (htmlCourses.isNotEmpty()) return@withContext htmlCourses
                    }
                    if (raw.contains("qiangzhi_direct")) return@withContext qiangZhiApiEngine.parseJson(raw)
                    val decoded = readExportedCourses(raw)
                    if (decoded.isNotEmpty()) return@withContext decoded

                    val host = bundledImportScript("runtime/${ScriptEngine.SCRIPT_HOST_NAME}")
                    for (entry in ParserSelectionPolicy.fallbackPlan()) {
                        if (!current()) break
                        val execution = runSuspendCatching {
                            scriptEngine.parseHtml(
                                script = bundledImportScript("parsers/${entry.scriptName}"),
                                html = raw,
                                harnessSource = host,
                                dependencies = entry.dependencies.map { bundledImportScript("${it.category}/${it.name}") },
                            )
                        }.getOrNull() ?: continue
                        droppedCount += execution.diagnostics.size
                        val result = readExportedCourses(execution.raw)
                        if (result.isNotEmpty()) {
                            return@withContext if (execution.errorCode == ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH) {
                                dedupeParsedCourses(result)
                            } else result
                        }
                    }
                    emptyList()
                }
                if (!current()) return@parse
                if (courses.isEmpty()) {
                    updateResultText("未识别到课程，请确认已登录并打开个人课表")
                    return@parse
                }
                if (sourceUrl.isNotBlank()) settingsRepository.setLastImportUrl(sourceUrl)
                val note = if (droppedCount == 0) "" else "\n另有 $droppedCount 条记录的周次或节次无法识别"
                showCourseReview(courses, "成功解析 ${courses.size} 个课程段$note", isCurrent = { current() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) updateResultText(importOperationFailureText())
            } finally {
                if (current()) _uiState.update { it.copy(isLoading = false) }
            }
        }
        return true
    }

    private fun readExportedCourses(raw: String): List<ParsedCourse> =
        parseParsedCoursesFromRaw(raw).ifEmpty {
            convertXiaoaiCoursesToParsedCourses(parseXiaoaiProviderResult(raw).courses)
        }

    fun beginImport(targetProfileId: Long? = null) {
        if (_uiState.value.destination != null) return
        viewModelScope.launch {
            val result = runSuspendCatching {
                val active = timetableProfileRepository.getActiveContext()
                    ?: run {
                        _uiState.update { it.copy(resultText = "无法确定导入目标课表") }
                        return@runSuspendCatching
                    }
                val profiles = timetableProfileRepository.observeProfiles().first()
                val capturedProfile = targetProfileId?.let { requestedId ->
                    profiles.firstOrNull { it.id == requestedId }
                } ?: active.profile
                if (targetProfileId != null && capturedProfile.id != targetProfileId) {
                    _uiState.update { it.copy(resultText = "指定课表不存在，无法导入") }
                    return@runSuspendCatching
                }
                val targets = profiles.map { profile ->
                    ImportProfileTarget(
                        profileId = profile.id,
                        profileName = profile.name,
                        semesters = timetableProfileRepository.observeSemesters(profile.id).first().map { semester ->
                            ImportSemesterTarget(semester.id, semester.name, semester.weekCount)
                        },
                    )
                }
                _uiState.update {
                    it.copy(
                        capturedProfileId = capturedProfile.id,
                        destination = ImportDestination.NewSemester(capturedProfile.id),
                        profileTargets = targets,
                    )
                }
            }
            if (result.isFailure) {
                _uiState.update {
                    it.copy(isLoading = false, resultText = importOperationFailureText())
                }
            }
        }
    }

    /** 新建目标清除既有学期的只读检查数据。 */
    fun selectNewSemesterDestination(profileId: Long) {
        if (_uiState.value.profileTargets.none { it.profileId == profileId }) return
        targetReadJob?.cancel()
        _uiState.update { it.copy(
            destination = ImportDestination.NewSemester(profileId), pendingChanges = null,
            targetSemester = null, targetCourses = emptyList(), targetPolicy = CourseCalendarPolicy(),
            targetSectionTimes = emptyList(), targetReady = true,
        ) }
    }

    fun selectNewProfileDestination() {
        targetReadJob?.cancel()
        _uiState.update { it.copy(
            destination = ImportDestination.NewProfile, pendingChanges = null,
            targetSemester = null, targetCourses = emptyList(), targetPolicy = CourseCalendarPolicy(),
            targetSectionTimes = emptyList(), targetReady = true,
        ) }
    }

    fun updateNewProfileName(name: String) {
        _uiState.update { it.copy(newProfileName = name) }
    }

    /** 指定既有学期后读取只读检查基线。最终冲突与写入边界由事务夹住的预览复核。 */
    fun selectExistingDestination(profileId: Long, semesterId: Long, mode: ImportApplyMode) {
        val state = _uiState.value
        if (!state.reviewAllowsReplace && mode == ImportApplyMode.REPLACE) return
        val target = state.profileTargets.firstOrNull { it.profileId == profileId }
            ?.semesters?.firstOrNull { it.semesterId == semesterId } ?: return
        val destination = ImportDestination.OverwriteSemester(profileId, target.semesterId)
        targetReadJob?.cancel()
        _uiState.update {
            it.copy(
                destination = destination, applyMode = mode, pendingChanges = null,
                targetSemester = null, targetPolicy = CourseCalendarPolicy(),
                targetCourses = emptyList(), targetSectionTimes = emptyList(), targetReady = false,
            )
        }
        targetReadJob = viewModelScope.launch {
            val info = runSuspendCatching {
                val semester = timetableProfileRepository.observeSemesters(profileId).first()
                    .first { it.id == semesterId }
                val courses = courseRepository.getCoursesBySemester(semesterId).first()
                val policy = calendarRepository.observePolicy(semesterId).first()
                val times = settingsRepository.settings.first().sectionTimes
                _uiState.update {
                    it.copy(
                        targetSemester = semester, targetCourses = courses,
                        targetPolicy = policy, targetSectionTimes = times, targetReady = true,
                    )
                }
            }
            if (info.isFailure) {
                _uiState.update { it.copy(resultText = "暂时无法读取目标课表，请重选目标") }
            }
        }
    }

    /** 既有目标先冻结实际差异；只有用户确认同一个预览快照才能写入。 */
    fun requestImportConfirmation() {
        val state = _uiState.value
        if (state.isLoading || !state.targetReady || state.commitFinished || state.pendingChanges != null) return
        val request = buildCommitRequest() ?: return
        if (request.destination !is ImportDestination.OverwriteSemester) {
            commitNewDestination(request)
            return
        }
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = runSuspendCatching {
                val preview = importCommitRepository.previewChanges(request, state.reviewApplyMode()).getOrThrow()
                require(state.acceptsReviewChanges(preview))
                preview
            }
            _uiState.update {
                result.fold(
                    onSuccess = { preview ->
                        it.copy(
                            isLoading = false,
                            pendingChanges = preview.takeIf { it.changes.isNotEmpty() },
                            resultText = if (preview.changes.isEmpty()) "目标学期无变化" else "",
                        )
                    },
                    onFailure = { _ -> it.copy(isLoading = false, resultText = "无法生成差异，请检查课程与目标学期后重试") },
                )
            }
        }
    }

    fun dismissImportChanges() {
        _uiState.update { it.copy(pendingChanges = null) }
    }

    fun confirmImportChanges(selectedIds: Set<Int>) {
        val state = _uiState.value
        val preview = state.pendingChanges ?: return
        if (state.isLoading || state.commitFinished) return
        if (!state.acceptsReviewChanges(preview)) {
            _uiState.update {
                it.copy(pendingChanges = null, resultText = application.getString(R.string.import_zhengfang_v9_merge_only))
            }
            return
        }
        _uiState.update { it.copy(isLoading = true, pendingChanges = null) }
        viewModelScope.launch {
            val result = runSuspendCatching { batchAccess.commitChanges(importCommitRepository, preview, selectedIds) }
                .getOrElse { ImportChangeResult.Rejected("导入失败，请重试") }
            when (result) {
                is ImportChangeResult.Committed -> finishImport(result.batchId, "已应用 ${result.changedCourseCount} 项变更")
                ImportChangeResult.NoChanges -> _uiState.update { it.copy(isLoading = false, resultText = "未应用任何变更") }
                is ImportChangeResult.Rejected -> _uiState.update {
                    it.copy(isLoading = false, resultText = "导入失败，请重新检查目标并预览差异")
                }
            }
        }
    }

    /** 读取确认前的最新资格，返回值必须与入口打开时的批次一致。 */
    internal suspend fun readUndoPreview(expectedBatchId: String): ImportUndoPreview? {
        if (latestBatchId.value != expectedBatchId) return null
        val preview = batchAccess.previewLatestUndo(importCommitRepository).getOrNull()
            ?.takeIf { it.batchId == expectedBatchId }
        if (latestBatchId.value != expectedBatchId) return null
        _undoPreview.value = preview
        return preview?.takeIf { it.canUndo }
    }

    /** 只撤销明确确认的批次，持久资格在仓库事务内再校验。 */
    internal fun undoLastImport(preview: ImportUndoPreview, step: ImportStep): Boolean {
        val state = _uiState.value
        if (!preview.canUndo || state.isLoading || state.step != step || latestBatchId.value != preview.batchId ||
            _undoPreview.value != preview ||
            (step != ImportStep.Input && !(step == ImportStep.Review && state.commitFinished && state.committedBatchId == preview.batchId))
        ) return false
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = runSuspendCatching { batchAccess.undoLatest(importCommitRepository, expectedBatchId = preview.batchId) }
                .getOrElse { ImportChangeResult.Rejected(application.getString(R.string.import_hub_undo_failed)) }
            val message = when (result) {
                is ImportChangeResult.Committed -> R.string.import_hub_undo_success
                ImportChangeResult.NoChanges -> R.string.import_hub_undo_unavailable
                is ImportChangeResult.Rejected -> R.string.import_hub_undo_failed
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    commitFinished = it.commitFinished && result !is ImportChangeResult.Committed,
                    committedBatchId = it.committedBatchId.takeUnless { result is ImportChangeResult.Committed },
                    resultText = application.getString(message),
                )
            }
            if (result is ImportChangeResult.Committed) broadcastImportChange(application)
        }
        return true
    }

    /** 已有作息直接进入预览。没有作息时，网页旧有模板仅作为可修改的建议。 */
    private suspend fun showCourseReview(
        courses: List<ParsedCourse>,
        message: String,
        suggestTimes: Boolean = true,
        sourceAcademicTerm: String? = null,
        schoolPreview: SchoolCatalogPreview? = null,
        allowReplace: Boolean = true,
        isCurrent: (suspend () -> Boolean)? = null,
    ): Boolean {
        val sectionCount = courses.maxOf {
            (it.startSection.toLong() + it.duration - 1).coerceIn(4, MAX_SECTIONS.toLong()).toInt()
        }
        val configured = runSuspendCatching { settingsRepository.settings.first().sectionTimes }
            .getOrDefault(emptyList()).take(MAX_SECTIONS)
        if (isCurrent?.invoke() == false) return false
        _uiState.update { state ->
            val suggestion = if (configured.isEmpty() && suggestTimes) {
                generateDefaultSectionTimes(state, sectionCount).takeIf { times ->
                    times.all { it.startTime < it.endTime } &&
                        times.zipWithNext().all { (earlier, later) -> earlier.endTime <= later.startTime }
                }.orEmpty()
            } else emptyList()
            val importedTimes = schoolPreview?.sectionTimes.orEmpty()
            val previewTimes = importedTimes.ifEmpty { configured.ifEmpty { suggestion } }
            state.withReviewSourceDate(sourceAcademicTerm, schoolPreview?.semesterStartDate).copy(
                isLoading = false, step = ImportStep.Review, parsedCourses = courses,
                detectedMaxSection = maxOf(sectionCount, previewTimes.size),
                weekCount = schoolPreview?.totalWeeks ?: courses.maxOf { it.endWeek.coerceIn(1, MAX_WEEKS) },
                sectionTimes = previewTimes,
                generatedSectionTimes = suggestion.isNotEmpty(),
                reviewAllowsReplace = allowReplace,
                applyMode = if (allowReplace) state.applyMode else ImportApplyMode.MERGE,
                pendingChanges = null,
                resultText = message,
            )
        }
        return true
    }

    /**
     * 根据当前设置生成默认作息时间表
     */
    private fun generateDefaultSectionTimes(state: ImportUiState, maxSection: Int): List<SectionTime> {
        val generatedTimes = mutableListOf<SectionTime>()
        val formatter = DateTimeFormatter.ofPattern("HH:mm")

        for (i in 1..maxSection) {
            val startTime = when (i) {
                1 -> state.amStartTime
                state.pmStartSection -> state.pmStartTime
                state.eveStartSection -> state.eveStartTime
                else -> {
                    // 计算当前节次的开始时间：上一节结束时间 + 课间休息
                    val prevEnd = if (generatedTimes.isNotEmpty()) {
                        LocalTime.parse(generatedTimes.last().endTime, formatter)
                    } else {
                        // 防御性代码，理论上不应发生（除非 maxSection < 1 但循环进来了，或者 i=1 没匹配到）
                        // 如果 i != 1 但 generatedTimes 为空，说明 pmStartSection/eveStartSection 设置有问题导致跳过了前面的节次？
                        // 简单起见，如果为空则回退到 amStartTime
                        state.amStartTime
                    }
                    
                    val prevSectionIndex = i - 1
                    // 判断是否为大课间 (例如第2节后、第4节后)
                    val isBigBreak = (prevSectionIndex % state.sectionsPerBigSection == 0)
                    val gap = if (isBigBreak) state.bigBreakDuration else state.breakDuration
                    prevEnd.plusMinutes(gap.toLong())
                }
            }
            val endTime = startTime.plusMinutes(state.courseDuration.toLong())
            generatedTimes.add(
                SectionTime(
                    startTime = startTime.format(formatter),
                    endTime = endTime.format(formatter)
                )
            )
        }
        return generatedTimes
    }

    /** 新学期、课程和预览接受的学期作息走同一事务及撤销批次。 */
    private fun commitNewDestination(request: ImportCommitRequest) {
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = runSuspendCatching { batchAccess.commit(importCommitRepository, request) }
                .getOrElse { ImportCommitResult.Rejected(importOperationFailureText()) }
            when (result) {
                is ImportCommitResult.Success -> {
                    val pendingTimes = if (request.initialSectionTimes.isNullOrEmpty()) "，学期作息待配置" else ""
                    val message = "已导入 ${result.committedCourseCount} 条课程$pendingTimes"
                    finishImport(result.batchId, message)
                }
                is ImportCommitResult.Rejected -> _uiState.update {
                    it.copy(isLoading = false, resultText = "导入失败，请检查目标与课程后重试")
                }
                is ImportCommitResult.Inconsistent -> _uiState.update {
                    it.copy(isLoading = false, resultText = "导入状态不一致，请从备份或 WebDAV 恢复后再继续")
                }
            }
        }
    }

    private fun finishImport(batchId: String?, message: String) {
        _uiState.update {
            it.copy(
                isLoading = false, pendingChanges = null, resultText = message,
                committedBatchId = batchId, commitFinished = true,
            )
        }
        broadcastImportChange(application)
    }

    /** 只提交有效的草稿，禁止用空预览替换已有学期。 */
    private fun buildCommitRequest(): ImportCommitRequest? {
        val state = _uiState.value
        val destination = state.destination
        val weeks = state.reviewWeekCount()
        val candidates = state.parsedCourses.map { it.toDomainCourse() }
        val error = when {
            destination == null -> "导入目标尚未准备完成"
            destination is ImportDestination.OverwriteSemester && state.sourceAcademicTerm != null &&
                !sourceTermMatchesDestination(state.sourceAcademicTerm, state.targetSemester?.name.orEmpty()) ->
                "来源学期为 ${state.sourceAcademicTerm}，与目标学期不一致或无法核对。请选择同一学期或新建学期"
            destination !is ImportDestination.OverwriteSemester && state.sourceAcademicTerm != null &&
                !state.sourceStartDateConfirmed -> "请核对校历并选择新学期开始日期"
            destination == ImportDestination.NewProfile && state.newProfileName.isBlank() -> "请输入新课表名称"
            candidates.isEmpty() -> "没有可导入的课程"
            candidates.any { it.importProblems(weeks, state.reviewSectionCount()).isNotEmpty() } ->
                "请先补齐或移除有问题的课程"
            else -> initialImportSectionTimeError(destination, state.sectionTimes)
        }
        if (error != null || destination == null) {
            _uiState.update { it.copy(resultText = error.orEmpty()) }
            return null
        }
        return ImportCommitRequest(
            destination = destination,
            semester = NewSemesterSpec(
                name = state.sourceAcademicTerm ?: "导入学期 ${LocalDate.now()}",
                startDate = state.targetSemester?.startDate ?: state.semesterStartDate,
                weekCount = weeks,
            ),
            courses = candidates.distinct(),
            newProfileName = state.newProfileName.trim(),
            initialSectionTimes = state.sectionTimes.toList().takeUnless { destination is ImportDestination.OverwriteSemester },
        )
    }

    /**
     * 运行强智 API 导入
     *
     * 使用学号与密码获取 token，再根据学年与周次拉取课表。
     *
     * @param baseUrl 教务系统基础地址，例如 https://jwxt.xxx.edu.cn
     * @param studentId 学号
     * @param password 密码
     * @param totalWeeks 学期总周数
     */
    fun runQiangZhiApiImport(
        baseUrl: String,
        studentId: String,
        password: String,
        totalWeeks: Int,
    ) = runQiangZhiApiImport(baseUrl, studentId, password, totalWeeks, browserOrigin = null)

    internal fun runQiangZhiApiImport(
        baseUrl: String,
        studentId: String,
        password: String,
        totalWeeks: Int,
        browserOrigin: ImportBrowserReadOrigin?,
    ) {
        if (_uiState.value.isLoading) return
        launchImportRead(browserOrigin) { current, markBusy ->
            if (!current() || _uiState.value.isLoading) return@launchImportRead
            val loadingMessage = "正在连接强智教务系统..."
            markBusy(loadingMessage)
            _uiState.update { it.copy(isLoading = true, resultText = loadingMessage) }
            try {
                var importSource = "API"
                val parsedCourses = withContext(Dispatchers.IO) {
                    val normalizedBaseUrl = qiangZhiApiEngine.normalizeBaseUrl(baseUrl)
                    if (normalizedBaseUrl.isBlank()) {
                        throw Exception("教务系统地址不正确")
                    }
                    if (studentId.isBlank() || password.isBlank()) {
                        throw Exception("学号或密码不能为空")
                    }

                    try {
                        // 1. 尝试标准 API 导入
                        val token = qiangZhiApiEngine.authUser(normalizedBaseUrl, studentId, password)
                        currentCoroutineContext().ensureActive()
                        val currentInfo = qiangZhiApiEngine.getCurrentTime(normalizedBaseUrl, token)
                        val xnxqh = currentInfo.optString("xnxqh")
                        if (xnxqh.isBlank()) {
                            throw Exception("无法获取学年学期信息")
                        }
                        val targetWeeks = totalWeeks.coerceIn(1, 30)
                        val allCourses = mutableListOf<XiaoaiCourse>()
                        for (week in 1..targetWeeks) {
                            currentCoroutineContext().ensureActive()
                            val weekArray = qiangZhiApiEngine.getCourseArray(
                                baseUrl = normalizedBaseUrl,
                                token = token,
                                studentId = studentId,
                                xnxqh = xnxqh,
                                week = week
                            )
                            allCourses.addAll(qiangZhiApiEngine.parseApiCourses(weekArray))
                        }
                        val merged = qiangZhiApiEngine.mergeCourses(allCourses)
                        convertXiaoaiCoursesToParsedCourses(merged)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (apiError: Exception) {
                        currentCoroutineContext().ensureActive()
                        // 2. API 失败时，尝试 Web 模拟登录兜底
                        val msg = apiError.message ?: ""
                        val shouldFallback = msg.contains("登录状态已过期") ||
                            msg.contains("API 接口返回了网页") ||
                            msg.contains("网页导入") ||
                            msg.contains("未开放移动端") ||
                            msg.contains("防火墙") ||
                            msg.contains("HTTP Error 404") ||
                            msg.contains("HTTP Error 500")
                        if (shouldFallback) {
                             // 仅在明确是 API 不可用或返回 HTML 时尝试 Web 导入
                             val cookie = qiangZhiApiEngine.loginWeb(normalizedBaseUrl, studentId, password)
                             currentCoroutineContext().ensureActive()
                             val html = qiangZhiApiEngine.fetchHtmlTimetable(normalizedBaseUrl, cookie)
                             // parseHtmlWithJsoup 直接返回 List<ParsedCourse>，无需转换
                             importSource = "Web"
                             return@withContext qiangZhiApiEngine.parseHtmlWithJsoup(html)
                        }
                        throw apiError // 如果不是特定错误，或者 Web 导入也未执行，抛出原异常
                    }
                }
                if (!current()) return@launchImportRead
                if (parsedCourses.isEmpty()) {
                    _uiState.update { it.copy(isLoading = false, resultText = "未找到课程数据") }
                } else {
                    showCourseReview(
                        parsedCourses, "强智 $importSource 导入成功: ${parsedCourses.size} 个课程段", isCurrent = { current() },
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (current()) _uiState.update { it.copy(isLoading = false, resultText = importOperationFailureText()) }
            }
        }
    }

}
