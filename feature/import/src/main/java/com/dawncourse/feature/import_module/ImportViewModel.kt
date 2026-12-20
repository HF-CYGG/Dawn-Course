package com.dawncourse.feature.import_module

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.model.EduSchoolIdentity
import com.dawncourse.core.domain.model.ImportSourceType
import com.dawncourse.core.domain.model.ParseFailureType
import com.dawncourse.core.domain.model.ParseReportPayload
import com.dawncourse.core.domain.model.ParseSessionContext
import com.dawncourse.core.domain.model.ParserAttemptReport
import com.dawncourse.core.domain.model.SanitizedSample
import com.dawncourse.core.domain.model.SanitizedDiagnosticSample
import com.dawncourse.core.domain.model.SchoolSystemType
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
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.DiagnosticSampleRepository
import com.dawncourse.core.domain.repository.ImportCommitRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.ScriptSyncRepository
import com.dawncourse.core.domain.repository.ScriptFetchResult
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.usecase.FetchLlmParseStatusUseCase
import com.dawncourse.core.domain.usecase.GetEduFingerprintCatalogUseCase
import com.dawncourse.core.domain.usecase.ReportParseResultUseCase
import com.dawncourse.core.domain.usecase.SubmitLlmParseTaskUseCase
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.import_module.engine.QiangZhiApiEngine
import com.dawncourse.feature.import_module.engine.EduFingerprintMatch
import com.dawncourse.feature.import_module.engine.SmartTimetableCapture
import com.dawncourse.feature.import_module.engine.matchEduFingerprint
import com.dawncourse.feature.import_module.engine.readGenericQiangZhiWebTimetable
import com.dawncourse.feature.import_module.engine.smartFallbackProviders
import com.dawncourse.feature.import_module.engine.ParserPlanEntry
import com.dawncourse.feature.import_module.engine.ParserSelectionPolicy
import com.dawncourse.feature.import_module.engine.ScriptEngine
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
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
import com.dawncourse.feature.import_module.model.SectionRange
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject

enum class ImportStep {
    Input,      // 步骤一：输入源选择
    WebView,    // 步骤二：网页抓取
    Review      // 步骤三：预览与确认
}

enum class ParsePipelineStage {
    IDLE,
    LOCAL_PARSING,
    WAITING_USER_CONSENT,
    CLOUD_PARSING,
    CLOUD_SUCCESS,
    CLOUD_FAILED
}

/** 云端已处理请求，但没有可用课程结果。 */
internal const val CLOUD_EMPTY_RESULT = "cloud_empty_result"

/**
 * 导入页面的 UI 状态
 *
 * @property step 当前所处的步骤
 * @property htmlContent 解析的 HTML 原始内容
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
 * @property showLlmConsentDialog 是否展示云端解析上传确认弹窗
 * @property llmConsentPreview 将上传内容的预览文本
 * @property llmConsentLength 将上传内容的总长度
 * @property llmConsentChecked 用户是否勾选“已知情并同意”
 * @property llmConsentSourceUrl 本次上传对应的网页来源
 * @property llmConsentSchoolName 用户填写的学校名称（用于归类队列）
 */
data class ImportUiState(
    val step: ImportStep = ImportStep.Input,
    val htmlContent: String = "",
    val webUrl: String = "",
    val parsedCourses: List<ParsedCourse> = emptyList(),
    val schoolCatalog: SchoolCatalogSnapshot? = null,
    val recentSchoolIds: List<String> = emptyList(),
    val schoolDirectoryUnavailable: Boolean = false,
    val schoolDirectoryLoading: Boolean = false,
    /** 导航参数绑定到选中快照。刷新目录和站外登录均不会替换解析身份。 */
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
    val parsePipelineStage: ParsePipelineStage = ParsePipelineStage.IDLE,
    val parseFailureType: String = "",
    val latestLlmTaskId: String = "",
    val showLlmConsentDialog: Boolean = false,
    val llmConsentPreview: String = "",
    val llmConsentLength: Int = 0,
    val llmConsentChecked: Boolean = false,
    val llmConsentSourceUrl: String = "",
    val llmConsentSchoolName: String = "",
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
    val lastBatchId: String? = null,
    val commitFinished: Boolean = false,
    /** 草稿日期来自用户配置或来源提供的日期，独立于校历确认和预览兜底。 */
    val hasConfiguredDraftStartDate: Boolean = false,
) {
    /** 直达网页步骤时为无来源的会话补齐通用提供方选择。 */
    internal fun needsGenericTimetableChoice(): Boolean = webSchoolAdapter == null && genericWebProvider == null && !smartWebImport

    /** 学校、手选和智能入口各自绑定独立的捕获策略。 */
    internal fun canParseSmartTimetable(): Boolean = step == ImportStep.WebView && !isLoading &&
        !showLlmConsentDialog && webSchoolAdapter == null && genericWebProvider == null && smartWebImport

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

private data class LlmRepairContext(
    val scriptName: String = "",
    val scriptVersion: Int = 0,
    val scriptSource: String = "",
    val failureType: String = "unsupported_format",
    val attemptedParsers: List<String> = emptyList(),
    val forceCloudRepair: Boolean = false,
    val sourcePathPattern: String? = null,
    val schoolSystemType: String = "",
    val eduFingerprint: EduFingerprintMatch? = null,
    val eduSchool: EduSchoolIdentity? = null,
    val isWebVpn: Boolean? = null,
)

private data class LlmFallbackResult(
    val courses: List<ParsedCourse> = emptyList(),
    val taskId: String = "",
    val failureReason: String = ""
)

/** 保留普通导入的失败文案，同时给需要本地化的调用方保留可重试终态。 */
internal fun ImportUiState.finishCloudParseFailure(failureReason: String, taskId: String): ImportUiState {
    val presentation = buildCloudParseFailurePresentation(failureReason.ifBlank { "请确认页面数据完整或稍后重试" })
    val failureType = when {
        presentation.isRetryable -> CLOUD_EMPTY_RESULT
        parseFailureType == CLOUD_EMPTY_RESULT -> ""
        else -> parseFailureType
    }
    return copy(
        isLoading = false,
        parsePipelineStage = ParsePipelineStage.CLOUD_FAILED,
        parseFailureType = failureType,
        latestLlmTaskId = taskId,
        resultText = presentation.userMessage,
    )
}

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
    private val scriptSyncRepository: ScriptSyncRepository,
    private val schoolCatalogRepository: SchoolCatalogRepository,
    private val schoolCatalogParser: SchoolCatalogParser,
    private val submitLlmParseTaskUseCase: SubmitLlmParseTaskUseCase,
    private val fetchLlmParseStatusUseCase: FetchLlmParseStatusUseCase,
    private val reportParseResultUseCase: ReportParseResultUseCase,
    private val getEduFingerprintCatalog: GetEduFingerprintCatalogUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImportUiState(
        lastBatchId = lastImportBatch(application),
    ).withReviewSourceDate())
    val uiState = _uiState.asStateFlow()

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

    // 暂存与弹窗展示相同的课表内容，用于用户确认后的实际提交。
    private var pendingLlmSample: SanitizedHtmlResult? = null
    private var pendingLlmRepairContext: LlmRepairContext = LlmRepairContext()
    private var pendingWakeUpShareKey: String? = null
    private var pendingHtmlFile: LocalTimetableHtml? = null
    // 本地解析的所有权只跨这次挂起调用，退出后的回执不能释放别的导入任务。
    private var visibleWebParseOwner: Any? = null
    private var targetReadJob: Job? = null
    private var catalogReadJob: Job? = null
    // 本地脚本降级提示节流时间，避免一次提取触发多次相同提示
    private var lastLocalScriptHintAt: Long = 0L
    // 当前脚本拉取任务 ID（用于“按任务去重统计”）
    private var currentScriptPullTaskId: String = ""
    private var currentParseSessionId: String = ""
    private var currentParseStartedAt: Long = 0L
    private val clientVersion by lazy { buildClientVersion() }
    
    init {
        viewModelScope.launch {
            val lastImportUrl = runSuspendCatching {
                settingsRepository.settings.first().lastImportUrl
            }.getOrNull()
            if (!lastImportUrl.isNullOrBlank()) {
                _uiState.update { if (it.step == ImportStep.Input && it.webUrl.isBlank()) it.copy(webUrl = lastImportUrl) else it }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching { diagnosticSampleRepository.cleanupExpired() }
        }
    }

    /**
     * 设置当前导入步骤
     *
     * 切换步骤时会重置部分临时状态，如解析结果和错误信息，确保流程清晰。
     */
    fun setStep(step: ImportStep) {
        if (_uiState.value.isLoading) return
        pendingLlmSample = null
        pendingLlmRepairContext = LlmRepairContext()
        pendingWakeUpShareKey = null
        pendingHtmlFile = null
        val leavingSessionId = currentParseSessionId.takeIf { it.isNotBlank() }
        currentParseSessionId = ""
        if (leavingSessionId != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runSuspendCatching { diagnosticSampleRepository.clearRawForSession(leavingSessionId) }
            }
        }
        _uiState.update { 
            it.withReviewSourceDate().copy(
                step = step,
                webSchoolAdapter = null,
                genericWebProvider = null,
                smartWebImport = false,
                parsedCourses = emptyList(),
                reviewAllowsReplace = true,
                commitFinished = false,
                pendingChanges = null,
                generatedSectionTimes = false,
                sectionTimes = emptyList(),
                showWakeUpShareConsent = false,
                htmlFileTerm = null,
                htmlFileProvider = null,
                htmlFileProviderLocked = false,
                htmlFileSchoolLabel = null,
                htmlContent = "",
                resultText = "",
                isLoading = false,
                parsePipelineStage = ParsePipelineStage.IDLE,
                parseFailureType = "",
                latestLlmTaskId = "",
                showLlmConsentDialog = false,
                llmConsentPreview = "",
                llmConsentLength = 0,
                llmConsentChecked = false,
                llmConsentSourceUrl = "",
                llmConsentSchoolName = ""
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
            val catalog = schoolCatalogRepository.getCatalog(refresh)
            _uiState.update { state ->
                state.copy(
                    schoolCatalog = catalog.getOrNull() ?: state.schoolCatalog,
                    recentSchoolIds = recentSchoolIds(),
                    schoolDirectoryUnavailable = catalog.isFailure,
                    schoolDirectoryLoading = false,
                )
            }
        }
    }

    /** 只长期保存最近使用的目录 ID；登录仍由用户在现有 WebView 内完成。 */
    fun openSchool(id: String) {
        val state = _uiState.value
        if (state.isLoading || state.step != ImportStep.Input) return
        val catalog = state.schoolCatalog ?: return
        val adapter = catalog.adapters.firstOrNull { it.id == id } ?: return
        if (!canOpenSchoolAdapter(adapter, catalog)) return
        val loginUrl = adapter.loginUrl ?: return
        val recent = updateRecentSchool(adapter.schoolId)
        setStep(ImportStep.WebView)
        _uiState.update { it.copy(webUrl = loginUrl, webSchoolAdapter = adapter, recentSchoolIds = recent) }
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

    internal suspend fun verifySchoolCapture(adapter: SchoolCatalogAdapter) {
        val state = _uiState.value
        if (state.step != ImportStep.WebView || state.webSchoolAdapter != adapter || state.isLoading) {
            throw schoolCaptureError("entry_mismatch")
        }
        schoolCatalogParser.verifyCurrentAdapter(adapter)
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
        _uiState.update { it.copy(isLoading = true, parsePipelineStage = ParsePipelineStage.LOCAL_PARSING) }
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
        return readLocalTimetablePreviewCourses(execution)
    }

    private suspend fun readGenericBuiltIn(html: String, provider: TimetableHtmlProvider): List<ParsedCourse> {
        val draft = LocalTimetableHtml(html, "", provider)
        if (provider != TimetableHtmlProvider.QIANGZHI) return parseBuiltInTimetable(draft, provider)
        return readGenericQiangZhiWebTimetable(html, qiangZhiApiEngine) { scriptHtml ->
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

    /** 指纹只决定 APK 解析器的尝试顺序，采集内容留在本次导入。 */
    internal suspend fun parseSmartTimetable(
        capture: SmartTimetableCapture,
        sameNavigation: () -> Boolean,
        sameCapture: suspend () -> Boolean,
    ) {
        if (!_uiState.value.canParseSmartTimetable() || capture.localHtml.isBlank() || !sameNavigation()) return
        parseVisibleWebTimetable(sameNavigation, sameCapture, "正在本地识别课表") { stillCurrent ->
            val catalog = getEduFingerprintCatalog()
            val ranked = catalog?.let { matchEduFingerprint(it, capture.probes, capture.isWebVpn) }
                ?.ranked.orEmpty().map { it.system }
            for (provider in smartFallbackProviders(ranked)) {
                if (!sameNavigation()) return@parseVisibleWebTimetable false
                val courses = runSuspendCatching {
                    withContext(Dispatchers.IO) { readGenericBuiltIn(capture.localHtml, provider) }
                }.getOrNull().orEmpty()
                if (courses.isNotEmpty()) {
                    return@parseVisibleWebTimetable showCourseReview(
                        courses, "智能识别课表 · 请核对课程及学期",
                        suggestTimes = false, isCurrent = stillCurrent,
                    )
                }
            }
            if (!stillCurrent()) return@parseVisibleWebTimetable false
            throw schoolCaptureError("no_courses")
        }
    }

    /** 导航、重载和 WebView 释放时主动销毁等待授权的旧快照。 */
    internal fun invalidateSmartTimetableConsent() {
        if (_uiState.value.smartWebImport && _uiState.value.showLlmConsentDialog) cancelLlmConsent()
    }

    private fun showLocalFileFailure(failure: Throwable) {
        _uiState.update {
            it.copy(
                isLoading = false, parsePipelineStage = ParsePipelineStage.IDLE,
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
        isCurrent: () -> Boolean = { true },
        sameCapture: suspend () -> Boolean = { true },
    ) {
        val state = _uiState.value
        val adapter = state.webSchoolAdapter ?: return
        if (state.isLoading || state.step != ImportStep.WebView || !isCurrent()) return
        val term = findTimetableTerms(confirmedTerm).singleOrNull() ?: return
        if (capture.academicTerm?.let { it != term } == true) return
        parseVisibleWebTimetable(isCurrent, sameCapture, "正在本地解析学校课表") { stillCurrent ->
            val preview = schoolCatalogParser.parse(adapter, capture).getOrThrow()
            val schoolName = state.schoolCatalog?.schools?.firstOrNull { it.id == adapter.schoolId }?.name
            val source = listOfNotNull(schoolName, adapter.campus, adapter.name).joinToString(" · ")
            showCourseReview(
                preview.courses, "$source · $term · 请核对课程与学期",
                suggestTimes = false, sourceAcademicTerm = term, schoolPreview = preview,
                allowReplace = capture.kind != SchoolScheduleCapture.Kind.ZHENGFANG_V9,
                isCurrent = {
                    stillCurrent() && runSuspendCatching { schoolCatalogParser.verifyCurrentAdapter(adapter) }.isSuccess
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

    fun updateHtmlContent(value: String) {
        _uiState.update { it.copy(htmlContent = value) }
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
    
    /**
     * 开始一次脚本拉取任务
     *
     * 每次用户点击“一键提取”都会生成新的任务 ID，
     * 该 ID 会随脚本拉取上报到服务端，用于按任务去重统计。
     */
    fun beginScriptPullTask() {
        currentScriptPullTaskId = "pull_${System.currentTimeMillis()}_${(0..9999).random()}"
    }

    /**
     * 解析当前设备应使用的解析器执行计划
     *
     * 优先使用云端 manifest 下发的候选（含学校专属脚本），失败时回落到内置列表，
     * 以守住「核心功能离线可用」这一项目底线。
     */
    private suspend fun resolveParserPlan(sourceUrl: String): List<ParserPlanEntry> {
        return try {
            val context = directorySchoolFor(sourceUrl)
            val schoolId = context?.let { (school, system) ->
                ScriptSchoolContext.buildSchoolId(school, system, sourceUrl)
            }.orEmpty()
            ParserSelectionPolicy.buildPlan(
                candidates = scriptSyncRepository.listParserCandidates(schoolSystemType = context?.second.orEmpty(), schoolId = schoolId),
                supportedParserApiVersion = ScriptEngine.SUPPORTED_PARSER_API_VERSION,
                supportedContractVersion = ScriptEngine.SUPPORTED_CONTRACT_VERSION
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            ParserSelectionPolicy.fallbackPlan()
        }
    }

    /**
     * 按 manifest 声明的依赖顺序拉取依赖脚本内容
     *
     * 单个依赖拉取失败不阻断解析：解析器可能本就不依赖它，或已内联所需函数。
     */
    private suspend fun loadDependencyScripts(
        dependencies: List<com.dawncourse.core.domain.model.ScriptDependency>
    ): List<String> {
        return dependencies.mapNotNull { dependency ->
            try {
                scriptSyncRepository.getScript(
                    scriptName = dependency.name,
                    category = dependency.category,
                    pullTaskId = currentScriptPullTaskId
                ).takeIf { it.isNotBlank() }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 隔离失败 staging；若失败的是 active V2 release，则回滚 previous stable。 */
    private suspend fun handlePreparedScriptFailure(
        result: com.dawncourse.core.domain.repository.ScriptFetchResult,
        reason: String
    ) {
        if (!scriptSyncRepository.quarantinePreparedScript(result, reason)) {
            scriptSyncRepository.rollbackActiveScript(result, reason)
        }
    }

    /**
     * 获取共享执行契约（script_host.js）源码
     *
     * 与解析器脚本走同一条「云端 → 本地缓存 → assets 兜底」链路，
     * 因此可以独立热更，且在断网时仍有内置副本可用。
     */
    private suspend fun getScriptHostSource(): String {
        return try {
            scriptSyncRepository.getScript(
                scriptName = ScriptEngine.SCRIPT_HOST_NAME,
                category = ScriptEngine.SCRIPT_HOST_CATEGORY,
                pullTaskId = currentScriptPullTaskId
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun getScriptContent(scriptName: String, category: String = "js"): String {
        val fetchResult = scriptSyncRepository.getScriptWithInfo(
            scriptName = scriptName,
            category = category,
            pullTaskId = currentScriptPullTaskId
        )
        if (!fetchResult.fromCloud && fetchResult.content.isNotBlank()) {
            val now = System.currentTimeMillis()
            if (now - lastLocalScriptHintAt > 5000) {
                lastLocalScriptHintAt = now
                _uiState.update {
                    it.copy(
                        resultText = "云端脚本拉取失败，正在使用本地脚本（可能不是最新版本）"
                    )
                }
            }
        }
        return fetchResult.content
    }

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

    /** 解析器和运行时只读取随包文件。 */
    private fun bundledImportScript(path: String): String =
        application.assets.open(path).use { it.readImportBytes().toString(Charsets.UTF_8) }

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

    /**
     * 解析 WebView 返回的 JSON/HTML 结果
     *
     * 智能识别策略：
     * 1. 优先尝试作为 JSON 直接解析 (适配小爱课程表/内部格式)
     * 2. 如果失败，尝试作为 HTML 使用内置脚本逐个解析 (适配正方、青果等教务)
     */
    fun parseResultFromWebView(
        raw: String,
        allowDiagnosticsUpload: Boolean = true,
        failureTypeHint: String? = null,
        forceCloudRepair: Boolean = false,
        visibleTimetableHtml: String = "",
        isWebVpn: Boolean? = null,
    ) {
        val state = _uiState.value
        if (state.webSchoolAdapter != null) return
        val sourceUrl = state.webUrl
        viewModelScope.launch {
            currentParseSessionId = UUID.randomUUID().toString()
            currentParseStartedAt = System.currentTimeMillis()
            _uiState.update {
                it.copy(
                    isLoading = true,
                    resultText = "正在解析...",
                    parsedCourses = emptyList(),
                    parsePipelineStage = ParsePipelineStage.LOCAL_PARSING,
                    parseFailureType = "",
                    latestLlmTaskId = ""
                )
            }
            // 每个 parser 都在隔离运行时中执行；诊断随执行结果返回并在本次导入内累积，
            // 避免后续 parser 覆盖前一个 parser 的丢弃记录。
            val allDiagnostics = mutableListOf<String>()
            try {
                var repairContext: LlmRepairContext? = null
                val parsed = withContext(Dispatchers.IO) {
                    var hasParserCrash = false
                    var hasAnyParserAttempt = false
                    val attemptedParsers = mutableListOf<String>()
                    var lastScriptName = ""
                    var lastScriptVersion = 0
                    var lastScriptSource = ""
                    var successfulScriptName = ""
                    val currentUrl = sourceUrl
                    if (qiangZhiApiEngine.isQiangZhiHost(currentUrl)) {
                        val qiangZhiCourses = qiangZhiApiEngine.parseHtmlWithJsoup(raw)
                        if (qiangZhiCourses.isNotEmpty()) {
                            return@withContext qiangZhiCourses
                        }
                    }
                    if (raw.contains("qiangzhi_direct")) {
                        return@withContext qiangZhiApiEngine.parseJson(raw)
                    }
                    var courses = parseParsedCoursesFromRaw(raw)
                    if (courses.isEmpty()) {
                        val xiaoai = parseXiaoaiProviderResult(raw)
                        courses = convertXiaoaiCoursesToParsedCourses(xiaoai.courses)
                    }
                    if (courses.isEmpty()) {
                        // 解析器候选由云端 manifest 驱动，使服务端按 schoolId 发布的
                        // 学校专属脚本能够被真正执行；manifest 不可用时回落到内置列表
                        val parserPlan = resolveParserPlan(currentUrl)
                        val runParserRound: suspend (Boolean) -> List<ParsedCourse> = runParserRound@{ _ ->
                            val scriptHostSource = getScriptHostSource()
                            for (planEntry in parserPlan) {
                                val parserName = planEntry.scriptName
                                var preparedResult: com.dawncourse.core.domain.repository.ScriptFetchResult? = null
                                hasAnyParserAttempt = true
                                if (!attemptedParsers.contains(parserName)) {
                                    attemptedParsers.add(parserName)
                                }
                                try {
                                    val fetchResult = planEntry.descriptor?.let { descriptor ->
                                        scriptSyncRepository.prepareScriptCandidate(
                                            descriptor = descriptor,
                                            pullTaskId = currentScriptPullTaskId
                                        )
                                    } ?: scriptSyncRepository.getScriptWithInfo(
                                            scriptName = parserName,
                                            category = "parsers",
                                            pullTaskId = currentScriptPullTaskId
                                        )
                                    preparedResult = fetchResult
                                    val script = fetchResult.content
                                    lastScriptName = parserName
                                    lastScriptSource = fetchResult.source
                                    lastScriptVersion = fetchResult.version.takeIf { it > 0 }
                                        ?: scriptSyncRepository.getScriptVersion(parserName, "parsers")
                                        ?: 0
                                    val dependencyScripts = fetchResult.dependencyContents.ifEmpty {
                                        loadDependencyScripts(planEntry.dependencies)
                                    }
                                    val execution = scriptEngine.parseHtml(
                                        script = script,
                                        html = raw,
                                        harnessSource = scriptHostSource,
                                        dependencies = dependencyScripts
                                    )
                                    allDiagnostics.addAll(execution.diagnostics)
                                    val jsonResult = execution.raw
                                    // 契约判出「重复率过高」时不静默采纳：先在客户端按业务键二次去重补救本次导入，
                                    // 同时仍以 success = false + duplicate_ratio_high 上报——这条反馈是服务端
                                    // 自愈流水线的输入，此前因为提前 return 成功而被吞掉。
                                    val duplicateRatioHigh =
                                        execution.errorCode == ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH
                                    fun acceptParsed(list: List<ParsedCourse>): List<ParsedCourse> =
                                        if (duplicateRatioHigh) dedupeParsedCourses(list) else list
                                    val parsedDirect = acceptParsed(parseParsedCoursesFromRaw(jsonResult))
                                    if (parsedDirect.isNotEmpty()) {
                                        scriptSyncRepository.activatePreparedScript(fetchResult)
                                        successfulScriptName = parserName
                                        reportParserParseFeedback(
                                            parserName,
                                            !duplicateRatioHigh,
                                            if (duplicateRatioHigh) ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH else null,
                                            currentUrl,
                                            isWebVpn,
                                        )
                                        return@runParserRound parsedDirect
                                    }
                                    val xiaoai = parseXiaoaiProviderResult(jsonResult)
                                    val parsedFromXiaoai =
                                        acceptParsed(convertXiaoaiCoursesToParsedCourses(xiaoai.courses))
                                    if (parsedFromXiaoai.isNotEmpty()) {
                                        scriptSyncRepository.activatePreparedScript(fetchResult)
                                        successfulScriptName = parserName
                                        reportParserParseFeedback(
                                            parserName,
                                            !duplicateRatioHigh,
                                            if (duplicateRatioHigh) ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH else null,
                                            currentUrl,
                                            isWebVpn,
                                        )
                                        return@runParserRound parsedFromXiaoai
                                    }
                                    // 使用契约给出的结构化错误码上报，便于服务端按 empty_result /
                                    // schema_invalid / duplicate_ratio_high 分别归类失败原因
                                    reportParserParseFeedback(
                                        parserName,
                                        false,
                                        execution.errorCode.ifBlank { ScriptEngine.ERROR_EMPTY_RESULT },
                                        currentUrl,
                                        isWebVpn,
                                    )
                                    handlePreparedScriptFailure(
                                        fetchResult,
                                        execution.errorCode.ifBlank { ScriptEngine.ERROR_EMPTY_RESULT }
                                    )
                                } catch (e: ScriptEngine.ScriptExecutionException) {
                                    preparedResult?.let { result ->
                                        handlePreparedScriptFailure(result, e.errorCode)
                                    }
                                    reportParserParseFeedback(
                                        parserName,
                                        false,
                                        e.errorCode,
                                        currentUrl,
                                        isWebVpn,
                                    )
                                    hasParserCrash = true
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (_: Exception) {
                                    val errorCode = ScriptEngine.ERROR_SCRIPT_EXCEPTION
                                    preparedResult?.let { result -> handlePreparedScriptFailure(result, errorCode) }
                                    reportParserParseFeedback(parserName, false, errorCode, currentUrl, isWebVpn)
                                    hasParserCrash = true
                                }
                            }
                            emptyList()
                        }
                        courses = runParserRound(false)
                        if (courses.isEmpty() && hasAnyParserAttempt) {
                            courses = runParserRound(true)
                        }
                    }
                    if (courses.isNotEmpty() && successfulScriptName.isNotBlank()) {
                        reportParseSessionFeedback(
                            scriptName = successfulScriptName,
                            success = true,
                            failureType = null,
                            schoolSystemType = detectSchoolSystemTypeForLlm(raw, currentUrl),
                            attemptedParsers = attemptedParsers.toList(),
                            sourceUrl = currentUrl,
                            allowDiagnosticsUpload = allowDiagnosticsUpload,
                            raw = raw,
                            isWebVpn = isWebVpn,
                        )
                    }
                    if (courses.isEmpty()) {
                        val hintedFailureType = normalizeRepairFailureHint(failureTypeHint)
                        val failureType = when {
                            hintedFailureType.isNotBlank() -> hintedFailureType
                            hasParserCrash -> "parser_crash"
                            hasAnyParserAttempt && isRepairableTimetableContent(raw, currentUrl) -> "parser_empty"
                            raw.isBlank() -> "extractor_empty"
                            else -> "unsupported_format"
                        }
                        val selectedScript = selectParserForRepair(
                            currentUrl = currentUrl,
                            content = raw,
                            attemptedParsers = attemptedParsers,
                            fallback = lastScriptName
                        )
                        repairContext = LlmRepairContext(
                            scriptName = selectedScript,
                            scriptVersion = if (selectedScript == lastScriptName) lastScriptVersion else 0,
                            scriptSource = lastScriptSource,
                            failureType = failureType,
                            attemptedParsers = attemptedParsers.toList(),
                            forceCloudRepair = forceCloudRepair,
                            isWebVpn = isWebVpn,
                        )
                        if (selectedScript.isNotBlank()) {
                            reportParseSessionFeedback(
                                scriptName = selectedScript,
                                success = false,
                                failureType = failureType,
                                schoolSystemType = detectSchoolSystemTypeForLlm(raw, currentUrl),
                                attemptedParsers = attemptedParsers.toList(),
                                sourceUrl = currentUrl,
                                allowDiagnosticsUpload = allowDiagnosticsUpload,
                                raw = raw,
                                isWebVpn = isWebVpn,
                            )
                        }
                    }
                    courses
                }

                val droppedCount = allDiagnostics.size
                val droppedNote = if (droppedCount > 0) {
                    "\n（另有 $droppedCount 条记录因周次/节次识别失败被跳过；如有课程缺失，请在 issue 中附上脱敏后的页面结构）"
                } else {
                    ""
                }

                if (parsed.isEmpty()) {
                    val context = repairContext
                    if (context != null && shouldOfferCloudRepair(
                            failureType = context.failureType,
                            raw = raw,
                            sourceUrl = sourceUrl,
                            forceOffer = context.forceCloudRepair
                        )
                    ) {
                        requestLlmConsent(visibleTimetableHtml, context, sourceUrl)
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            parsePipelineStage = ParsePipelineStage.IDLE,
                            parseFailureType = context?.failureType ?: "",
                            resultText = "未识别到课程数据。请确认：\n1. 已登录教务系统\n2. 位于个人课表页面\n3. 页面已完全加载$droppedNote"
                        )
                    }
                } else {
                    val lastUrl = _uiState.value.webUrl
                    if (lastUrl.isNotBlank()) {
                        settingsRepository.setLastImportUrl(lastUrl)
                    }
                    showCourseReview(parsed, "成功解析 ${parsed.size} 个课程段$droppedNote")
                }
            } catch (_: ScriptEngine.ScriptExecutionException) {
                val selectedScript = selectParserForRepair(sourceUrl, raw, emptyList(), "")
                if (selectedScript.isNotBlank()) {
                    reportParseSessionFeedback(
                        scriptName = selectedScript,
                        success = false,
                        failureType = "parser_crash",
                        schoolSystemType = detectSchoolSystemTypeForLlm(raw, sourceUrl),
                        attemptedParsers = emptyList(),
                        sourceUrl = sourceUrl,
                        allowDiagnosticsUpload = allowDiagnosticsUpload,
                        raw = raw,
                        isWebVpn = isWebVpn,
                    )
                }
                requestLlmConsent(
                    visibleTimetableHtml,
                    LlmRepairContext(
                        scriptName = selectedScript,
                        failureType = "parser_crash",
                        isWebVpn = isWebVpn,
                    ),
                    sourceUrl,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // 兜底：避免把异常细节直接展示给用户
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        parsePipelineStage = ParsePipelineStage.IDLE,
                        parseFailureType = "unsupported_format",
                        resultText = "解析失败：数据格式不支持或解析过程发生异常。\n请重试；若仍失败，请确认已登录且位于课表页面。"
                    )
                }
            } finally {
                // 结束本次拉取任务，避免后续无关操作串到同一任务统计中
                currentScriptPullTaskId = ""
            }
        }
    }

    /**
     * LLM 异步兜底解析入口
     *
     * 仅在解析器运行失败时触发，避免影响主链路。
     */
    private suspend fun tryLlmFallback(
        projection: SanitizedHtmlResult,
        schoolId: String,
        schoolName: String,
        schoolSystemType: String,
        sourceUrl: String,
        repairContext: LlmRepairContext
    ): LlmFallbackResult {
        if (projection.content.isBlank()) return LlmFallbackResult(failureReason = "content_blank")
        val importSessionId = currentParseSessionId.takeIf { it.isNotBlank() }
            ?: return LlmFallbackResult(failureReason = "import_session_missing")
        val submitResult = submitLlmParseTaskUseCase(
            sample = SanitizedDiagnosticSample(
                importSessionId = importSessionId,
                sanitizerVersion = projection.sanitizerVersion,
                contentSha256 = projection.contentSha256,
                content = projection.content
            ),
            schoolId = schoolId,
            schoolName = schoolName,
            schoolSystemType = schoolSystemType,
            sourceUrl = extractSourceOrigin(sourceUrl),
            scriptName = repairContext.scriptName,
            scriptVersion = repairContext.scriptVersion.takeIf { it > 0 },
            scriptSource = repairContext.scriptSource,
            failureType = repairContext.failureType,
            clientVersion = clientVersion,
            attemptedParsers = repairContext.attemptedParsers,
            consentAt = System.currentTimeMillis(),
            isWebVpn = repairContext.isWebVpn,
        )
        val taskId = submitResult.taskId
        if (!submitResult.success || taskId.isNullOrBlank()) {
            return LlmFallbackResult(
                taskId = taskId.orEmpty(),
                failureReason = submitResult.message?.ifBlank { "submit_failed" } ?: "submit_failed"
            )
        }
        val maxAttempts = if (submitResult.message == "accepted_pending_model_key") 24 else 12
        var continuousRequestFailures = 0
        repeat(maxAttempts) { attempt ->
            val statusResult = fetchLlmParseStatusUseCase(taskId)
            if (!statusResult.success) {
                continuousRequestFailures += 1
                if (continuousRequestFailures >= 3) {
                    return LlmFallbackResult(
                        taskId = taskId,
                        failureReason = statusResult.message?.ifBlank { "status_fetch_failed" } ?: "status_fetch_failed"
                    )
                }
                if (attempt < maxAttempts - 1) {
                    kotlinx.coroutines.delay(2000)
                }
                return@repeat
            }
            continuousRequestFailures = 0
            when (statusResult.status) {
                com.dawncourse.core.domain.model.LlmParseStatus.PENDING -> {
                    if (attempt < maxAttempts - 1) {
                        kotlinx.coroutines.delay(5000)
                    }
                }
                com.dawncourse.core.domain.model.LlmParseStatus.SUCCESS -> {
                    val jsonResult = statusResult.resultText.orEmpty()
                    val parsed = parseLlmFallbackResult(jsonResult)
                    if (parsed.isNotEmpty()) {
                        return LlmFallbackResult(courses = parsed, taskId = taskId)
                    }
                    return LlmFallbackResult(taskId = taskId, failureReason = CLOUD_EMPTY_RESULT)
                }
                com.dawncourse.core.domain.model.LlmParseStatus.FAILED -> {
                    return LlmFallbackResult(
                        taskId = taskId,
                        failureReason = statusResult.message?.ifBlank { "cloud_failed" } ?: "cloud_failed"
                    )
                }
                com.dawncourse.core.domain.model.LlmParseStatus.PROCESSING -> {
                    if (attempt < maxAttempts - 1) {
                        kotlinx.coroutines.delay(2500)
                    }
                }
            }
        }
        return LlmFallbackResult(taskId = taskId, failureReason = "cloud_timeout")
    }

    private fun parseLlmFallbackResult(raw: String): List<ParsedCourse> {
        val parsedDirect = parseParsedCoursesFromRaw(raw)
        if (parsedDirect.isNotEmpty()) return parsedDirect
        val parsedXiaoai = convertXiaoaiCoursesToParsedCourses(parseXiaoaiProviderResult(raw).courses)
        if (parsedXiaoai.isNotEmpty()) return parsedXiaoai
        return emptyList()
    }

    private fun reportParserParseFeedback(
        parserName: String,
        success: Boolean,
        errorMessage: String?,
        sourceUrl: String,
        isWebVpn: Boolean?,
    ) {
        val parseSessionId = currentParseSessionId.takeIf { it.isNotBlank() }
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching {
                scriptSyncRepository.reportScriptParseFeedback(
                    scriptName = parserName,
                    category = "parsers",
                    success = success,
                    errorMessage = errorMessage?.take(500),
                    sourceUrl = sourceUrl,
                    parseSessionId = parseSessionId,
                    isWebVpn = isWebVpn,
                )
            }
        }
    }

    private fun reportParseSessionFeedback(
        scriptName: String,
        success: Boolean,
        failureType: String?,
        schoolSystemType: String,
        attemptedParsers: List<String>,
        sourceUrl: String,
        allowDiagnosticsUpload: Boolean,
        raw: String = "",
        eduFingerprint: EduFingerprintMatch? = null,
        isWebVpn: Boolean? = null,
    ) {
        val parseSessionId = currentParseSessionId.takeIf { it.isNotBlank() } ?: return
        if (scriptName.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching {
                scriptSyncRepository.reportScriptParseFeedback(
                    scriptName = scriptName,
                    category = "parsers",
                    success = success,
                    errorMessage = failureType?.take(120),
                    sourceUrl = sourceUrl,
                    parseSessionId = parseSessionId,
                    isSessionFinal = true,
                    finalResult = if (success) "success" else "failed",
                    failureType = failureType,
                    schoolSystemType = schoolSystemType,
                    attemptedParsers = attemptedParsers,
                    isWebVpn = isWebVpn,
                )
                if (allowDiagnosticsUpload) {
                    reportParseResultUseCase(
                        buildParseReportPayload(
                            importSessionId = parseSessionId,
                            scriptName = scriptName,
                            success = success,
                            failureType = failureType,
                            schoolSystemType = schoolSystemType,
                            attemptedParsers = attemptedParsers,
                            sourceUrl = sourceUrl,
                            raw = raw,
                            eduFingerprint = eduFingerprint,
                            isWebVpn = isWebVpn,
                            sanitizedSample = null
                        )
                    )
                }
            }
        }
    }

    private suspend fun reportSanitizedParseSample(
        projection: SanitizedHtmlResult,
        schoolId: String,
        schoolName: String,
        schoolSystemType: String,
        sourceUrl: String,
        repairContext: LlmRepairContext
    ) {
        val parseSessionId = currentParseSessionId.takeIf { it.isNotBlank() } ?: return
        val scriptName = repairContext.scriptName.ifBlank {
            repairContext.attemptedParsers.firstOrNull().orEmpty()
        }
        if (scriptName.isBlank()) return
        val sample = SanitizedSample(
            hasUserConsent = true,
            sanitizerVersion = projection.sanitizerVersion,
            contentSha256 = projection.contentSha256,
            content = projection.content
        )
        val localDiagnosticSample = SanitizedDiagnosticSample(
            importSessionId = parseSessionId,
            sanitizerVersion = projection.sanitizerVersion,
            contentSha256 = projection.contentSha256,
            content = projection.content
        )
        diagnosticSampleRepository.saveSanitized(localDiagnosticSample)
        reportParseResultUseCase(
            buildParseReportPayload(
                importSessionId = parseSessionId,
                scriptName = scriptName,
                success = false,
                failureType = repairContext.failureType,
                schoolSystemType = schoolSystemType,
                attemptedParsers = repairContext.attemptedParsers,
                sourceUrl = sourceUrl,
                raw = projection.content,
                pathPattern = repairContext.sourcePathPattern,
                schoolId = schoolId,
                schoolName = schoolName,
                eduFingerprint = repairContext.eduFingerprint,
                isWebVpn = repairContext.isWebVpn,
                sanitizedSample = sample
            )
        )
    }

    private suspend fun buildParseReportPayload(
        importSessionId: String,
        scriptName: String,
        success: Boolean,
        failureType: String?,
        schoolSystemType: String,
        attemptedParsers: List<String>,
        sourceUrl: String,
        raw: String,
        pathPattern: String? = diagnosticPathPattern(sourceUrl),
        schoolId: String? = null,
        schoolName: String? = null,
        eduFingerprint: EduFingerprintMatch? = null,
        isWebVpn: Boolean? = null,
        sanitizedSample: SanitizedSample?
    ): ParseReportPayload {
        val origin = extractSourceOrigin(sourceUrl)
        val baseFingerprint = buildDiagnosticPageFingerprint(raw, origin, pathPattern).copy(isWebVpn = isWebVpn)
        val fingerprint = eduFingerprint?.annotate(baseFingerprint) ?: baseFingerprint
        val finalFailureType = if (success) null else mapParseFailureType(failureType)
        val failureStage = if (success) null else inferFailureStage(failureType, sourceUrl, raw)
        val repairDomain = failureStage?.let(::repairDomainForStage)
        val targetType = failureStage?.let(::targetTypeForStage)
        val parserNames = (if (attemptedParsers.isNotEmpty()) attemptedParsers else listOf(scriptName)).distinct()
        val attempts = parserNames.map { parserName ->
            val parserVersion = runSuspendCatching {
                scriptSyncRepository.getScriptVersion(parserName, "parsers")
            }.getOrNull() ?: 0
            ParserAttemptReport(
                parserName = parserName,
                category = "parsers",
                parserVersion = parserVersion,
                releaseId = null,
                scriptSource = if (parserName == scriptName) "client_selected" else "client_attempted",
                scriptSha256 = null,
                durationMs = 0L,
                success = success && parserName == scriptName,
                resultCount = if (success && parserName == scriptName) 1 else 0,
                failureType = if (success && parserName == scriptName) null else finalFailureType,
                safeErrorCode = failureType,
                schemaValid = success && parserName == scriptName,
                confidence = if (success && parserName == scriptName) 1.0f else 0.0f
            )
        }
        return ParseReportPayload(
            session = ParseSessionContext(
                importSessionId = importSessionId,
                appVersionCode = getAppVersionCode(),
                appVersionName = getAppVersionName(),
                importSource = ImportSourceType.WEBVIEW,
                schoolId = schoolId,
                schoolName = schoolName,
                schoolSystemType = mapSchoolSystemType(schoolSystemType),
                sourceUrlHost = fingerprint.host,
                startedAt = currentParseStartedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            ),
            pageFingerprint = fingerprint,
            attempts = attempts,
            finalSuccess = success,
            finalFailureType = finalFailureType,
            failureStage = failureStage,
            repairDomain = repairDomain,
            targetType = targetType,
            sourceUrl = extractSourceOrigin(sourceUrl),
            classificationHint = buildMap {
                put("scriptName", scriptName)
                put("schoolSystemType", schoolSystemType)
                put("failureType", failureType.orEmpty())
            },
            consentAt = sanitizedSample?.takeIf { it.hasUserConsent }?.let { System.currentTimeMillis() },
            sanitizedSample = sanitizedSample
        )
    }

    private fun detectSchoolSystemTypeForLlm(content: String, sourceUrl: String): String {
        val text = "${sourceUrl}\n$content".lowercase()
        return when {
            text.contains("jwglxt") || text.contains("zhengfang") || text.contains("正方") -> "zhengfang"
            text.contains("qiangzhi") || text.contains("强智") -> "qiangzhi"
            text.contains("kingosoft") || text.contains("青果") -> "kingosoft"
            text.contains("chaoxing") || text.contains("学习通") || text.contains("超星") -> "chaoxing"
            else -> ""
        }
    }

    private fun selectParserForRepair(
        currentUrl: String,
        content: String,
        attemptedParsers: List<String>,
        fallback: String
    ): String {
        val systemType = detectSchoolSystemTypeForLlm(content, currentUrl)
        val mapped = when (systemType) {
            "zhengfang" -> "zhengfang.js"
            "qiangzhi" -> "qiangzhi.js"
            "kingosoft" -> "kingosoft.js"
            else -> ""
        }
        return when {
            mapped.isNotBlank() && (attemptedParsers.isEmpty() || attemptedParsers.contains(mapped)) -> mapped
            fallback.isNotBlank() -> fallback
            attemptedParsers.isNotEmpty() -> attemptedParsers.first()
            else -> ""
        }
    }

    private fun normalizeRepairFailureHint(value: String?): String {
        return when (value?.trim()?.lowercase()) {
            "parser_crash" -> "parser_crash"
            "parser_empty" -> "parser_empty"
            "extractor_empty" -> "extractor_empty"
            "unsupported_format" -> "unsupported_format"
            else -> ""
        }
    }

    private fun shouldOfferCloudRepair(
        failureType: String,
        raw: String,
        sourceUrl: String,
        forceOffer: Boolean = false
    ): Boolean {
        if (raw.isBlank()) return false
        if (forceOffer) return true
        if (failureType == "parser_crash" || failureType == "parser_empty") return true
        return failureType == "extractor_empty" && isRepairableTimetableContent(raw, sourceUrl)
    }

    private fun isRepairableTimetableContent(raw: String, sourceUrl: String): Boolean {
        val text = "$sourceUrl\n$raw".lowercase()
        val looksLikeTimetable = listOf(
            "课表", "课程表", "上课", "节次", "星期", "周次", "教师", "教室",
            "timetable", "schedule", "kbcx", "xskbcx", "kbtable", "kbgrid", "pkSchedule"
        ).any { text.contains(it.lowercase()) }
        val looksLikeLoginOnly = listOf(
            "验证码", "密码", "登录", "login", "captcha", "password"
        ).any { text.contains(it.lowercase()) } && !looksLikeTimetable
        return looksLikeTimetable && !looksLikeLoginOnly
    }

    /**
     * 请求用户确认云端解析上传
     *
     * 缺少可上传的可见课表时，统一结束加载并允许用户返回重试。
     */
    private fun requestLlmConsent(
        visibleHtml: String,
        repairContext: LlmRepairContext,
        sourceUrl: String,
        smartImport: Boolean = false,
    ) {
        val projection = runCatching { DiagnosticHtmlSanitizer.sanitizeTimetable(visibleHtml) }
        val sample = projection.getOrNull()
        if (sample == null || sample.content.isBlank()) {
            pendingLlmSample = null
            pendingLlmRepairContext = LlmRepairContext()
            _uiState.update { it.finishWithoutCloudProjection(repairContext.failureType, projection.isFailure) }
            return
        }
        pendingLlmSample = sample
        val sanitized = sample.content
        val school = directorySchoolFor(sourceUrl)
        pendingLlmRepairContext = repairContext.copy(
            sourcePathPattern = diagnosticPathPattern(sourceUrl),
            schoolSystemType = repairContext.schoolSystemType.takeIf { smartImport }
                ?: school?.second?.lowercase()
                ?: detectSchoolSystemTypeForLlm(sanitized, sourceUrl),
        )
        val guessedSchoolName = (repairContext.eduSchool?.name ?: school?.first).orEmpty()
        _uiState.update {
            it.copy(
                isLoading = false,
                parsePipelineStage = ParsePipelineStage.WAITING_USER_CONSENT,
                parseFailureType = repairContext.failureType,
                showLlmConsentDialog = true,
                llmConsentPreview = sanitized,
                llmConsentLength = sanitized.length,
                llmConsentChecked = false,
                llmConsentSourceUrl = extractSourceOrigin(sourceUrl).orEmpty(),
                llmConsentSchoolName = if (smartImport) guessedSchoolName else it.llmConsentSchoolName.ifBlank { guessedSchoolName }
            )
        }
    }

    /**
     * 更新用户是否勾选了“已知情并同意”
     */
    private fun saveScriptSchoolContext(
        schoolId: String,
        schoolName: String,
        schoolSystemType: String
    ) {
        val preferences = application.getSharedPreferences(
            ScriptSchoolContext.PREFERENCES_NAME,
            android.content.Context.MODE_PRIVATE
        )
        preferences.edit()
            .putString(ScriptSchoolContext.KEY_SCHOOL_ID, schoolId)
            .putString(ScriptSchoolContext.KEY_SCHOOL_NAME, schoolName)
            .putString(
                ScriptSchoolContext.KEY_SCHOOL_SYSTEM_TYPE,
                ScriptSchoolContext.normalizeSystemType(schoolSystemType)
            )
            .apply()
    }

    fun updateLlmConsentChecked(checked: Boolean) {
        _uiState.update { it.copy(llmConsentChecked = checked) }
    }

    fun updateLlmConsentSchoolName(value: String) {
        _uiState.update { it.copy(llmConsentSchoolName = value.take(80), llmConsentChecked = false) }
    }

    /**
     * 用户确认云端解析上传后执行解析
     */
    fun confirmLlmConsent() = confirmLlmConsent(null)

    internal fun confirmLlmConsent(smartPageCheck: (suspend () -> Boolean)?) {
        if (_uiState.value.isLoading) return
        if (_uiState.value.smartWebImport != (smartPageCheck != null)) return
        val projection = pendingLlmSample
        val repairContext = pendingLlmRepairContext
        if (projection == null || projection.content.isBlank()) {
            _uiState.update { it.copy(showLlmConsentDialog = false, llmConsentChecked = false) }
            return
        }
        if (!_uiState.value.llmConsentChecked) {
            _uiState.update { it.copy(resultText = "请先勾选同意后再上传") }
            return
        }
        val schoolNameInput = _uiState.value.llmConsentSchoolName.trim()
        val sourceUrl = _uiState.value.llmConsentSourceUrl
        val schoolSystemType = repairContext.schoolSystemType
        val schoolName = schoolNameInput
        val schoolId = repairContext.eduSchool?.takeIf { schoolName == it.name.orEmpty() }?.id
            ?: ScriptSchoolContext.buildSchoolId(
                schoolName = schoolName,
                schoolSystemType = schoolSystemType,
                sourceUrl = sourceUrl,
            )
        viewModelScope.launch {
            if (smartPageCheck != null) {
                if (!smartPageCheck() || pendingLlmSample !== projection || _uiState.value.isLoading || !_uiState.value.llmConsentChecked ||
                    _uiState.value.llmConsentSchoolName.trim() != schoolNameInput
                ) {
                    if (pendingLlmSample === projection && !_uiState.value.isLoading) cancelLlmConsent()
                    return@launch
                }
            }
            saveScriptSchoolContext(schoolId, schoolName, schoolSystemType)
            _uiState.update {
                it.copy(
                    showLlmConsentDialog = false,
                    llmConsentChecked = false,
                    isLoading = true,
                    parsePipelineStage = ParsePipelineStage.CLOUD_PARSING,
                    parseFailureType = repairContext.failureType,
                    resultText = "已获得授权，正在进行云端解析..."
                )
            }
            val fallbackResult = runSuspendCatching {
                withContext(Dispatchers.IO) {
                    reportSanitizedParseSample(
                        projection = projection,
                        schoolId = schoolId,
                        schoolName = schoolName,
                        schoolSystemType = schoolSystemType,
                        sourceUrl = sourceUrl,
                        repairContext = repairContext
                    )
                    tryLlmFallback(projection, schoolId, schoolName, schoolSystemType, sourceUrl, repairContext)
                }
            }.getOrElse {
                pendingLlmSample = null
                pendingLlmRepairContext = LlmRepairContext()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        parsePipelineStage = ParsePipelineStage.CLOUD_FAILED,
                        resultText = importOperationFailureText(),
                    )
                }
                return@launch
            }
            pendingLlmSample = null
            pendingLlmRepairContext = LlmRepairContext()
            if (fallbackResult.courses.isNotEmpty()) {
                val lastUrl = _uiState.value.webUrl.takeIf { smartPageCheck == null }.orEmpty()
                if (lastUrl.isNotBlank()) {
                    // 记忆入口失败不应推翻已经完成的课程解析。
                    runSuspendCatching { settingsRepository.setLastImportUrl(lastUrl) }
                }
                val shown = showCourseReview(
                    fallbackResult.courses,
                    "已启用云端解析兜底，成功解析 ${fallbackResult.courses.size} 个课程段",
                    cloudTaskId = fallbackResult.taskId,
                    isCurrent = smartPageCheck,
                )
                if (!shown) _uiState.update {
                    it.copy(isLoading = false, parsePipelineStage = ParsePipelineStage.IDLE, resultText = "课表已切换，请重新提取")
                }
            } else {
                _uiState.update {
                    it.finishCloudParseFailure(fallbackResult.failureReason, fallbackResult.taskId)
                }
            }
        }
    }

    /**
     * 用户取消云端解析上传
     */
    fun cancelLlmConsent() {
        val leavingSessionId = currentParseSessionId.takeIf { it.isNotBlank() }
        pendingLlmSample = null
        pendingLlmRepairContext = LlmRepairContext()
        if (leavingSessionId != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runSuspendCatching { diagnosticSampleRepository.clearRawForSession(leavingSessionId) }
            }
        }
        _uiState.update {
            it.copy(
                showLlmConsentDialog = false,
                llmConsentChecked = false,
                parsePipelineStage = ParsePipelineStage.IDLE,
                resultText = "已取消云端解析上传，可继续尝试其他导入方式。"
            )
        }
    }

    private fun buildClientVersion(): String {
        return runCatching {
            val packageInfo = application.packageManager.getPackageInfo(application.packageName, 0)
            val versionName = packageInfo.versionName?.ifBlank { "unknown" } ?: "unknown"
            @Suppress("DEPRECATION")
            val versionCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode.toLong()
            }
            "android/$versionName($versionCode)"
        }.getOrElse { "android/unknown" }
    }

    private fun getAppVersionCode(): Long {
        return runCatching {
            val packageInfo = application.packageManager.getPackageInfo(application.packageName, 0)
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode.toLong()
            }
        }.getOrDefault(0L)
    }

    private fun getAppVersionName(): String {
        return runCatching {
            application.packageManager.getPackageInfo(application.packageName, 0)
                .versionName
                ?.ifBlank { "unknown" }
                ?: "unknown"
        }.getOrDefault("unknown")
    }

    /** 学校范围跟随实际网页主机，改输其他教务地址时回到现有选择策略。 */
    private fun directorySchoolFor(url: String): Pair<String, String>? {
        val origin = SchoolCatalogUrls.httpsOrigin(url) ?: return null
        val snapshot = _uiState.value.schoolCatalog ?: return null
        val adapters = snapshot.adapters.filter { origin in it.captureOrigins }
        val schoolId = adapters.map { it.schoolId }.distinct().singleOrNull() ?: return null
        val system = adapters.map { ScriptSchoolContext.normalizeSystemType(it.provider) }.distinct().singleOrNull()
            ?: return null
        return snapshot.schools.firstOrNull { it.id == schoolId }?.let { it.name to system }
    }

    /**
     * 捕获本次导入默认落点。该函数由页面首次进入调用，之后 Profile 切换不会重定向已开始的导入。
     */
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
            val result = runSuspendCatching { importCommitRepository.commitChanges(preview, selectedIds) }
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

    /** 读取最近的实际批次，撤销时复用仓库的修订检查。 */
    fun undoLastImport() {
        val state = _uiState.value
        val batch = state.lastBatchId ?: return
        if (state.isLoading) return
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            when (runSuspendCatching { importCommitRepository.undo(batch) }
                .getOrElse { ImportChangeResult.Rejected("撤销失败") }) {
                is ImportChangeResult.Committed -> {
                    clearLastImportBatch(application, batch)
                    _uiState.update { it.copy(
                        isLoading = false, lastBatchId = null, commitFinished = false, resultText = "已撤销上次导入",
                    ) }
                    broadcastImportChange(application)
                }
                ImportChangeResult.NoChanges -> {
                    clearLastImportBatch(application, batch)
                    _uiState.update { it.copy(isLoading = false, lastBatchId = null, resultText = "此导入批次已不可用") }
                }
                is ImportChangeResult.Rejected -> _uiState.update {
                    it.copy(isLoading = false, resultText = "无法撤销上次导入，课表可能已有后续修改")
                }
            }
        }
    }

    /** 诊断上传仅保留来源 origin，移除可能含账号或 token 的路径与查询参数。 */
    private fun extractSourceOrigin(sourceUrl: String): String? {
        return runCatching {
            val uri = URI(sourceUrl)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            require((scheme == "http" || scheme == "https") && host.isNotBlank())
            val isDefaultPort = (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)
            val port = uri.port.takeIf { value -> value > 0 && !isDefaultPort }?.let { value -> ":$value" }.orEmpty()
            "$scheme://$host$port"
        }.getOrNull()
    }

    private fun mapSchoolSystemType(value: String): SchoolSystemType {
        return when (value.lowercase()) {
            "zhengfang", "zf" -> SchoolSystemType.ZF
            "qiangzhi" -> SchoolSystemType.QIANGZHI
            "kingosoft" -> SchoolSystemType.KINGOSOFT
            "qidi" -> SchoolSystemType.QIDI
            "chaoxing" -> SchoolSystemType.CHAOXING
            else -> SchoolSystemType.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SchoolSystemType.UNKNOWN
        }
    }

    private fun mapParseFailureType(value: String?): ParseFailureType {
        return when (value?.lowercase()) {
            "parser_crash" -> ParseFailureType.SCRIPT_EXECUTION_EXCEPTION
            "parser_empty" -> ParseFailureType.PARSER_EMPTY_RESULT
            "extractor_empty" -> ParseFailureType.PAGE_NOT_LOADED
            "unsupported_format" -> ParseFailureType.UNSUPPORTED_PAGE
            "cloud_failed" -> ParseFailureType.CLOUD_TASK_FAILED
            else -> ParseFailureType.UNKNOWN
        }
    }

    private fun inferFailureStage(failureType: String?, sourceUrl: String, raw: String): String {
        val text = "${failureType.orEmpty()}\n$sourceUrl\n${raw.take(4000)}".lowercase()
        return when {
            text.contains("captcha") || text.contains("verifycode") || text.contains("login") || text.contains("password") -> "LOGIN_OR_CAPTCHA"
            text.contains("term") || text.contains("semester") || text.contains("xnxq") || text.contains("学期") || text.contains("学年") || text.contains("extractor_empty") -> "TERM_EXTRACT"
            text.contains("nav") || text.contains("menu") || text.contains("mmgl") || text.contains("xtgl") || text.contains("jwglxt/xtgl") -> "NAVIGATION"
            text.contains("cloud") -> "CLOUD_PARSE"
            text.contains("unsupported_format") -> "NON_TIMETABLE_PAGE"
            else -> "PARSER"
        }
    }

    private fun repairDomainForStage(stage: String): String {
        return when (stage) {
            "TERM_EXTRACT" -> "TERM_EXTRACT_FAILURE"
            "NAVIGATION" -> "NAVIGATION_FAILURE"
            "LOGIN_OR_CAPTCHA" -> "LOGIN_OR_CAPTCHA"
            "NON_TIMETABLE_PAGE" -> "NON_TIMETABLE_PAGE"
            "CLOUD_PARSE" -> "CLOUD_PARSE_FAILURE"
            else -> "PARSER_FAILURE"
        }
    }

    private fun targetTypeForStage(stage: String): String {
        return when (stage) {
            "TERM_EXTRACT" -> "term_extractor"
            "NAVIGATION" -> "navigation"
            "CLOUD_PARSE" -> "cloud_parse"
            "LOGIN_OR_CAPTCHA", "NON_TIMETABLE_PAGE" -> "none"
            else -> "parser"
        }
    }

    /**
     * 从 WebView 提取 HTML 并使用指定脚本解析 (旧版手动测试入口)
     */
    fun parseHtmlFromWebView(html: String, script: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, resultText = "") }
            try {
                val scriptHostSource = getScriptHostSource()
                val parsed = withContext(Dispatchers.IO) {
                    // 1. 运行 JS 脚本提取数据
                    val execution = scriptEngine.parseHtml(
                        script = script,
                        html = html,
                        harnessSource = scriptHostSource
                    )
                    val jsonResult = execution.raw
                    val duplicateRatioHigh =
                        execution.errorCode == ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH

                    // 2. 解析 JSON 结果
                    val xiaoaiResult = parseXiaoaiProviderResult(jsonResult)

                    // 3. 转换为领域模型
                    val parsedFromXiaoai = convertXiaoaiCoursesToParsedCourses(xiaoaiResult.courses)
                    val result = if (parsedFromXiaoai.isNotEmpty()) {
                        parsedFromXiaoai
                    } else {
                        parseParsedCoursesFromRaw(jsonResult)
                    }
                    // 契约判出「重复率过高」时按业务键二次去重，避免手动测试入口也把 2× 重复当结果展示
                    if (duplicateRatioHigh) dedupeParsedCourses(result) else result
                }
                
                if (parsed.isEmpty()) {
                    _uiState.update { it.copy(isLoading = false, resultText = "解析完成，但未发现课程。请确认页面是否正确。") }
                } else {
                    val lastUrl = _uiState.value.webUrl
                    if (lastUrl.isNotBlank()) {
                        settingsRepository.setLastImportUrl(lastUrl)
                    }
                    showCourseReview(parsed, "成功解析 ${parsed.size} 个课程段")
                }
            } catch (_: ScriptEngine.ScriptExecutionException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        resultText = "解析失败：解析器运行异常。\n请重试；若仍失败，建议更换导入方式。"
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        resultText = "解析失败：解析过程发生异常。\n请重试。"
                    )
                }
            }
        }
    }

    /** 已有作息直接进入预览。没有作息时，网页旧有模板仅作为可修改的建议。 */
    private suspend fun showCourseReview(
        courses: List<ParsedCourse>,
        message: String,
        suggestTimes: Boolean = true,
        cloudTaskId: String? = null,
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
                parsePipelineStage = if (cloudTaskId == null) ParsePipelineStage.IDLE else ParsePipelineStage.CLOUD_SUCCESS,
                parseFailureType = "", latestLlmTaskId = cloudTaskId.orEmpty(), resultText = message,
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
            val result = runSuspendCatching { importCommitRepository.commit(request) }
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
        if (batchId != null) saveLastImportBatch(application, batchId)
        _uiState.update {
            it.copy(
                isLoading = false, pendingChanges = null, resultText = message,
                lastBatchId = batchId, commitFinished = true,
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

    // 保留旧版入口以供手动文本测试
    fun runImport(script: String) {
        parseHtmlFromWebView(_uiState.value.htmlContent, script)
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
        totalWeeks: Int
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, resultText = "正在连接强智教务系统...") }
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
                        val currentInfo = qiangZhiApiEngine.getCurrentTime(normalizedBaseUrl, token)
                        val xnxqh = currentInfo.optString("xnxqh")
                        if (xnxqh.isBlank()) {
                            throw Exception("无法获取学年学期信息")
                        }
                        val targetWeeks = totalWeeks.coerceIn(1, 30)
                        val allCourses = mutableListOf<XiaoaiCourse>()
                        for (week in 1..targetWeeks) {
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
                    } catch (apiError: Exception) {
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
                             val html = qiangZhiApiEngine.fetchHtmlTimetable(normalizedBaseUrl, cookie)
                             // parseHtmlWithJsoup 直接返回 List<ParsedCourse>，无需转换
                             importSource = "Web"
                             return@withContext qiangZhiApiEngine.parseHtmlWithJsoup(html)
                        }
                        throw apiError // 如果不是特定错误，或者 Web 导入也未执行，抛出原异常
                    }
                }
                if (parsedCourses.isEmpty()) {
                    _uiState.update { it.copy(isLoading = false, resultText = "未找到课程数据") }
                } else {
                    showCourseReview(parsedCourses, "强智 $importSource 导入成功: ${parsedCourses.size} 个课程段")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false, resultText = importOperationFailureText()) }
            }
        }
    }

}
