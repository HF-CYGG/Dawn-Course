package com.dawncourse.feature.import_module

import android.icu.text.AlphabeticIndex
import android.icu.util.ULocale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.feature.import_module.catalog.PilotCapturePolicy
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogSchool
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.DawnSheetHeader
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.feedback.DawnFeedbackWindowSlot
import com.dawncourse.core.ui.theme.*
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 仅供单测校核状态映射的纯函数；界面渲染统一读取本地化字符串资源。 */
internal fun schoolAdapterStatus(status: SchoolCatalogStatus): String = when (status) {
    SchoolCatalogStatus.UNAVAILABLE -> "不可用"
    SchoolCatalogStatus.PENDING -> "待验证"
    SchoolCatalogStatus.TRIAL -> "可试用 · 未实测"
    SchoolCatalogStatus.VERIFIED -> "已实测"
}

/** 只用于展示的分组；不改变目录中的学校身份和名称。 */
internal data class SchoolDirectoryGroup(val letter: String, val schools: List<SchoolCatalogSchool>)

/** 数字开头和没有字母索引的校名放在最后一组。 */
private const val OTHER_SCHOOL_GROUP = "#"

private val DirectoryIndexTouchSize = 48.dp
private val DirectoryIndexLabelWidth = 20.dp
private val DirectoryIndexBubbleSize = 40.dp
private const val DIRECTORY_INDEX_FEEDBACK_MS = 600L

/** 使用同一套简体中文拼音规则分组与排序，复用不可变 ICU 索引。 */
private object SchoolDirectoryPinyin {
    private val alphabet = AlphabeticIndex<Unit>(ULocale("zh_Hans_CN@collation=pinyin"))
    private val buckets = alphabet.buildImmutableIndex()
    val collator = alphabet.collator.freeze()

    /** 只有能落入 A–Z 的校名才使用字母标题。 */
    fun groupFor(name: String): String {
        if (name.isEmpty() || !Character.isLetter(name.codePointAt(0))) return OTHER_SCHOOL_GROUP
        val bucket = buckets.getBucket(buckets.getBucketIndex(name))
        return bucket?.label?.takeIf { it.length == 1 && it[0] in 'A'..'Z' } ?: OTHER_SCHOOL_GROUP
    }
}

/** 校名按拼音排序，同名时按学校 ID 排序。 */
internal fun groupDirectorySchools(schools: List<SchoolCatalogSchool>): List<SchoolDirectoryGroup> {
    if (schools.isEmpty()) return emptyList()
    val byPinyin = Comparator<Pair<SchoolCatalogSchool, String>> { left, right ->
        SchoolDirectoryPinyin.collator.compare(left.second, right.second)
    }.thenBy { it.first.id }
    return schools
        // 排序键用同音汉字校正“重庆”，让它与其他汉字走同一套拼音权重。
        .map { school -> school to school.name.trim().replace("重庆", "崇庆") }
        .sortedWith(byPinyin)
        .groupBy { (_, name) -> SchoolDirectoryPinyin.groupFor(name) }
        .toSortedMap(compareBy<String> { it == OTHER_SCHOOL_GROUP }.thenBy { it })
        .map { (letter, entries) -> SchoolDirectoryGroup(letter, entries.map { it.first }) }
}

/** 标题和学校共用一个列表，每组占一行标题及该组的学校行。 */
internal fun directoryGroupHeaderIndices(groups: List<SchoolDirectoryGroup>): Map<String, Int> {
    var nextHeaderIndex = 0
    return groups.associate { group ->
        val headerIndex = nextHeaderIndex
        nextHeaderIndex += 1 + group.schools.size
        group.letter to headerIndex
    }
}

/** 所有搜索词均可匹配学校名、别名或该学校入口网址。 */
internal fun searchDirectorySchools(catalog: SchoolCatalogSnapshot?, query: String): List<SchoolCatalogSchool> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    val urls = catalog?.adapters.orEmpty().groupBy { it.schoolId }
    return catalog?.schools.orEmpty().filter { school ->
        val fields = school.aliases + school.name + urls[school.id].orEmpty().mapNotNull { it.loginUrl }
        terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
    }
}

/** 仅过滤已按拼音排好序的分组列表，避免输入搜索词时重复调用 ICU 排序器。 */
internal fun filterDirectoryGroups(
    groups: List<SchoolDirectoryGroup>,
    schoolUrls: Map<String, List<String>>,
    query: String,
): List<SchoolDirectoryGroup> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    if (terms.isEmpty()) return groups
    return groups.mapNotNull { group ->
        val matched = group.schools.filter { school ->
            val fields = school.aliases + school.name + schoolUrls[school.id].orEmpty()
            terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
        }
        matched.takeIf { it.isNotEmpty() }?.let { SchoolDirectoryGroup(group.letter, it) }
    }
}

/** 搜索学校后选择具体校区和身份，保留目录列表的滚动位置。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SchoolDirectoryDialog(
    state: ImportUiState,
    onDismiss: () -> Unit,
    onGenericWeb: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (String) -> Unit,
    onFile: (String) -> Unit,
    onGenericFile: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedSchoolId by rememberSaveable { mutableStateOf<String?>(null) }
    // 学校列表只使用这一份状态，切到适配器时不重新创建，也不把适配器位置写入学校列表。
    val schoolListState = rememberLazyListState()
    val catalog = state.schoolCatalog
    val latestCatalog by rememberUpdatedState(catalog)
    val allGroups = remember(catalog) { groupDirectorySchools(catalog?.schools.orEmpty()) }
    val schoolUrls = remember(catalog) {
        catalog?.adapters.orEmpty()
            .groupBy({ it.schoolId }, { it.loginUrl })
            .mapValues { (_, urls) -> urls.filterNotNull() }
    }
    val groups = remember(allGroups, schoolUrls, query) {
        filterDirectoryGroups(allGroups, schoolUrls, query)
    }
    val groupIndices = remember(groups) { directoryGroupHeaderIndices(groups) }
    var previousQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query != previousQuery) {
            previousQuery = query
            schoolListState.scrollToItem(0)
        }
    }
    val selectedSchool = catalog?.schools?.firstOrNull { it.id == selectedSchoolId }
    // 同一过渡驱动标题、返回和正文；目录刷新同一个学校时仍使用原有页面键。
    val pageTransition = updateTransition(targetState = selectedSchool, label = "schoolDirectoryPage")
    val reduced = LocalReducedMotion.current
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    LaunchedEffect(catalog, state.schoolDirectoryLoading, selectedSchoolId) {
        if (catalog != null && !state.schoolDirectoryLoading && selectedSchoolId != null && selectedSchool == null) {
            selectedSchoolId = null
        } else if (catalog != null && !state.schoolDirectoryLoading) {
        }
    }
    val goBack: () -> Unit = { if (selectedSchoolId != null) selectedSchoolId = null else onDismiss() }

    val palette = rememberDawnSettingsSurfacePalette()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = selectedSchool == null),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = palette.block,
        contentColor = palette.onSurface,
        tonalElevation = 0.dp,
        dragHandle = { DirectorySheetHandle() },
        scrimColor = MaterialTheme.colorScheme.scrim.copy(
            alpha = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) 0.48f else 0.20f,
        ),
    ) {
        DawnFeedbackWindowSlot()
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            BackHandler(enabled = selectedSchool != null, onBack = goBack)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pageTransition.AnimatedContent(
                    modifier = Modifier.weight(1f).clipToBounds(),
                    contentKey = { it?.id },
                    transitionSpec = {
                        DawnMotionTokens.cardStepTransform((targetState != null) == leftToRight, reduced)
                    },
                ) { shown ->
                    val active = shown?.id == selectedSchool?.id
                    // 旧标题继续绘制退场，但不暴露标题或返回按钮的无障碍节点。
                    val accessibility = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                    Row(
                        modifier = Modifier.fillMaxWidth().then(accessibility),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (shown != null) {
                            IconButton(
                                onClick = { if (selectedSchoolId == shown.id) goBack() },
                                enabled = active,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.import_school_directory_back))
                            }
                        }
                        DawnSheetHeader(
                            title = shown?.name ?: stringResource(R.string.import_school_directory_title),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                IconButton(onClick = onRefresh, enabled = !state.schoolDirectoryLoading) {
                    if (state.schoolDirectoryLoading) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, stringResource(R.string.import_school_directory_refresh))
                    }
                }
            }
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            pageTransition.AnimatedContent(
                contentKey = { it?.id },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform((targetState != null) == leftToRight, reduced)
                },
            ) { shown ->
                val active = shown?.id == selectedSchool?.id
                val pageModifier = if (active) Modifier else Modifier.semantics { hideFromAccessibility() }
                if (shown == null) {
                    SchoolDirectoryList(
                        state, query, groups, groupIndices, schoolListState, reduced, active, pageModifier,
                        showIndex = !imeVisible && query.isBlank(),
                        onGenericWeb = onGenericWeb,
                        onQuery = { if (selectedSchoolId == null && active) query = it },
                        onSchool = { id -> if (selectedSchoolId == null && active) selectedSchoolId = id },
                    )
                } else {
                    val adapters = remember(catalog, shown.id) { catalog?.adapters.orEmpty().filter { it.schoolId == shown.id } }
                    val repositories = remember(adapters) { adapters.flatMap { it.sourceRepositories }.distinct() }
                    // 详情列表使用独立滚动位置；实际进入入口前用最新目录重新核对授权。
                    key(shown.id) {
                        var repository by rememberSaveable { mutableStateOf<String?>(null) }
                        val selectedRepository = repository?.takeIf { it in repositories }
                        val visibleAdapters = if (selectedRepository == null) adapters
                            else adapters.filter { selectedRepository in it.sourceRepositories }
                        LazyColumn(
                            modifier = pageModifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            userScrollEnabled = active,
                        ) {
                            directoryStatusLabel(state, noMatches = false)?.let { label ->
                                item(key = "directoryStatus") { DirectoryStatus(label) }
                            }
                            if (repositories.isNotEmpty()) {
                                item(key = "schoolRepositories") {
                                    SchoolRepositoryMenu(repositories, selectedRepository, active) { repository = it }
                                }
                            }
                            items(visibleAdapters, key = { it.id }) { adapter ->
                                val allowed = catalog?.let { canOpenSchoolAdapter(adapter, it) } == true || canImportSchoolFile(adapter)
                                SchoolAdapterChoice(
                                    adapter = adapter,


                                    available = allowed,
                                    active = active,
                                    modifier = if (reduced) Modifier else Modifier.animateItem(),
                                    onClick = {
                                        if (selectedSchoolId == shown.id && active) {
                                            val snapshot = latestCatalog
                                            val current = snapshot?.adapters?.firstOrNull { it.id == adapter.id && it.schoolId == shown.id }
                                            if (current != null && snapshot != null) {
                                                if (current.mode == SchoolCatalogMode.FILE && canImportSchoolFile(current)) {
                                                    onFile(current.id)
                                                } else if (current.mode != SchoolCatalogMode.FILE && canOpenSchoolAdapter(current, snapshot)) {
                                                    onOpen(current.id)
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                            if (visibleAdapters.none { adapter ->
                                    catalog?.let { canOpenSchoolAdapter(adapter, it) } == true || canImportSchoolFile(adapter)
                                }) {
                                item(key = "directoryFileFallback") {
                                    TextButton(onClick = onGenericFile, enabled = active) {
                                        Text(stringResource(R.string.import_school_directory_generic_file))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            ImportGroupDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.import_school_missing),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ImportPillButton(stringResource(R.string.import_school_directory_generic_web), onGenericWeb)
            }
        }
    }
}

/** 搜索状态和目录缓存仍受原有优先顺序约束。 */
private fun directoryStatusLabel(state: ImportUiState, noMatches: Boolean): Int? {
    val catalog = state.schoolCatalog
    return when {
        state.schoolDirectoryLoading && catalog == null -> R.string.import_school_directory_loading
        catalog == null && state.schoolDirectoryUnavailable -> R.string.import_school_directory_unavailable
        catalog?.refreshIssue != null || state.schoolDirectoryUnavailable -> R.string.import_school_directory_cached
        catalog?.isStale == true -> R.string.import_school_directory_stale
        noMatches && !state.schoolDirectoryLoading -> R.string.import_school_directory_no_results
        else -> null
    }
}

/** 缓存、加载和空结果提示随列表滚动，给窄屏留出学校行空间。 */
@Composable
private fun DirectoryStatus(label: Int) {
    Text(
        stringResource(label),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** 搜索、缓存提示及字母索引共用列表数据源。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SchoolDirectoryList(
    state: ImportUiState,
    query: String,
    groups: List<SchoolDirectoryGroup>,
    groupIndices: Map<String, Int>,
    schoolListState: LazyListState,
    reduced: Boolean,
    active: Boolean,
    modifier: Modifier,
    showIndex: Boolean,
    onGenericWeb: () -> Unit,
    onQuery: (String) -> Unit,
    onSchool: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val labels = remember(groups) { groups.map { it.letter } }
    val canJumpByLetter = active && showIndex && labels.isNotEmpty()
    val density = LocalDensity.current
    val indexTouchSizePx = with(density) { DirectoryIndexTouchSize.roundToPx() }
    var indexMenuInSearch by remember { mutableStateOf(false) }
    val statusLabel = directoryStatusLabel(state, noMatches = groups.isEmpty() && query.isBlank())
    val recent = remember(state.schoolCatalog, state.recentSchoolIds, query) {
        if (query.isNotBlank()) null else state.recentSchoolIds.firstNotNullOfOrNull { id ->
            state.schoolCatalog?.schools?.firstOrNull { it.id == id }
        }
    }
    val headerOffset = (if (statusLabel != null) 1 else 0) + (if (recent != null) 2 else 0)
    val visibleLetter = remember(groupIndices, schoolListState, headerOffset) {
        derivedStateOf {
            groupIndices.entries.lastOrNull { it.value + headerOffset <= schoolListState.firstVisibleItemIndex }?.key
        }
    }
    val jumpToLetter: (String) -> Unit = { letter ->
        if (active) {
            groupIndices[letter]?.let { index ->
                scope.launch { schoolListState.scrollToItem(index + headerOffset) }
            }
        }
    }
    val stopBottomFling = remember(schoolListState) {
        object : NestedScrollConnection {
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                // 展开态的抽屉会带着收到的余速回弹。只截住列表触底后的向上余速。
                return if (!schoolListState.canScrollForward && available.y < 0f) {
                    Velocity(x = 0f, y = available.y)
                } else {
                    Velocity.Zero
                }
            }
        }
    }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextField(
            value = query,
            onValueChange = { onQuery(it.take(80)) },
            placeholder = { Text(stringResource(R.string.directory_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            enabled = active,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = when {
                query.isNotEmpty() -> {
                    {
                        IconButton(onClick = { onQuery("") }, enabled = active) {
                            Icon(Icons.Rounded.Clear, stringResource(R.string.review_v2_clear_search))
                        }
                    }
                }
                canJumpByLetter && indexMenuInSearch -> {
                    { DirectoryIndexMenu(labels, onSelect = jumpToLetter) }
                }
                else -> null
            },
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedContainerColor = rememberDawnSettingsSurfacePalette().inset,
                unfocusedContainerColor = rememberDawnSettingsSurfacePalette().inset,
                disabledContainerColor = rememberDawnSettingsSurfacePalette().inset,
            ),
        )
        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f).onSizeChanged {
                // 列表留不下完整热区时，索引入口借用搜索栏尾部。
                indexMenuInSearch = it.height < indexTouchSizePx
            },
        ) {
            val canPlaceIndex = canJumpByLetter && constraints.maxHeight >= indexTouchSizePx
            val indexLabelStyle = MaterialTheme.typography.labelSmall
            val railFits = if (canPlaceIndex) {
                val textMeasurer = rememberTextMeasurer()
                val largestLabel = remember(labels, textMeasurer, indexLabelStyle) {
                    labels.fold(IntSize.Zero) { largest, label ->
                        val measured = textMeasurer.measure(
                            label,
                            style = indexLabelStyle,
                            maxLines = 1,
                            softWrap = false,
                        ).size
                        IntSize(maxOf(largest.width, measured.width), maxOf(largest.height, measured.height))
                    }
                }
                // 给每个字母留出实测单行高度，随当前字号、字体与密度变化。
                largestLabel.height <= constraints.maxHeight / labels.size &&
                    largestLabel.width <= with(density) { DirectoryIndexLabelWidth.roundToPx() }
            } else false
            Row(Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.weight(1f).fillMaxHeight()
                        .nestedScroll(stopBottomFling)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(0f to Color.White, 0.86f to Color.White, 1f to Color.Transparent),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                    state = schoolListState,
                    contentPadding = PaddingValues(start = 14.dp, end = 4.dp, bottom = 88.dp),
                    userScrollEnabled = active,
                    // 边缘拉伸会使渐隐遮罩内的学校行在触底时变形回弹。
                    overscrollEffect = null,
                ) {
                    if (statusLabel != null) item(key = "directoryStatus") { DirectoryStatus(statusLabel) }
                    if (recent != null) {
                        item(key = "recentHeader") {
                            Text(stringResource(R.string.directory_recent), Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium)
                        }
                        item(key = "recentSchool") {
                            DirectorySchoolRow(
                                name = recent.name,
                                first = true,
                                last = true,
                                active = active,
                                modifier = if (reduced) Modifier else Modifier.animateItem(),
                            ) { onSchool(recent.id) }
                        }
                    }
                    groups.forEach { group ->
                        stickyHeader(key = "group:${group.letter}") {
                            Text(
                                group.letter,
                                Modifier.fillMaxWidth().background(rememberDawnSettingsSurfacePalette().block)
                                    .padding(start = 8.dp, top = 8.dp, bottom = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        items(group.schools.size, key = { "school:${group.schools[it].id}" }) { index ->
                            val school = group.schools[index]
                            DirectorySchoolRow(
                                name = school.name,
                                first = index == 0,
                                last = index == group.schools.lastIndex,
                                active = active,
                                modifier = if (reduced) Modifier else Modifier.animateItem(),
                            ) { onSchool(school.id) }
                        }
                    }
                    if (groups.isEmpty() && query.isNotBlank() && !state.schoolDirectoryLoading) {
                        item(key = "emptyAction") {
                            Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.directory_no_match, query), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.directory_try_generic), style = MaterialTheme.typography.bodySmall)
                                ImportPillButton(stringResource(R.string.import_school_directory_generic_web), onGenericWeb, enabled = active)
                            }
                        }
                    }
                }
                if (railFits) {
                    DirectoryIndex(
                        labels = labels,
                        labelStyle = indexLabelStyle,
                        visibleLetter = visibleLetter,
                        reduced = reduced,
                        onSelect = jumpToLetter,
                    )
                } else if (canPlaceIndex) {
                    DirectoryIndexMenu(labels, onSelect = jumpToLetter)
                }
            }
        }
    }
}

/** 列表按行懒加载，首尾圆角拼成分组，避免整组学校同时组合。 */
@Composable
private fun DirectorySchoolRow(
    name: String,
    first: Boolean,
    last: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val radius = DawnDesignTokens.RadiusMedium
    val shape = RoundedCornerShape(
        topStart = if (first) radius else 0.dp, topEnd = if (first) radius else 0.dp,
        bottomStart = if (last) radius else 0.dp, bottomEnd = if (last) radius else 0.dp,
    )
    Column(modifier.fillMaxWidth().clip(shape).background(rememberDawnSettingsSurfacePalette().inset)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).dawnSettingsClickable(onClick = onClick, enabled = active)
            .padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
        }
        if (!last) ImportGroupDivider(start = 14.dp)
    }
}

@Composable
private fun DirectorySheetHandle() {
    Box(Modifier.padding(vertical = 10.dp).size(width = 36.dp, height = 4.dp)
        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape))
}

/** 紧凑模式列出所有实际分组，菜单可滚动，学校列表仍按行懒加载。 */
@Composable
private fun DirectoryIndexMenu(labels: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(DirectoryIndexTouchSize)) {
            Icon(Icons.Rounded.SortByAlpha, stringResource(R.string.directory_index_jump))
        }
        AnimatedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 288.dp),
        ) {
            labels.forEach { label ->
                val jumpLabel = if (label == OTHER_SCHOOL_GROUP) {
                    stringResource(R.string.import_school_directory_jump_other)
                } else {
                    stringResource(R.string.import_school_directory_jump_group, label)
                }
                DropdownMenuItem(
                    text = { Text(jumpLabel) },
                    onClick = {
                        expanded = false
                        onSelect(label)
                    },
                    enabled = expanded,
                    modifier = Modifier.heightIn(min = DirectoryIndexTouchSize),
                )
            }
        }
    }
}

/** 整条索引作为可调节控件，触摸连续拖选，键盘与无障碍按字母调整。 */
@Composable
private fun DirectoryIndex(
    labels: List<String>,
    labelStyle: TextStyle,
    visibleLetter: State<String?>,
    reduced: Boolean,
    onSelect: (String) -> Unit,
) {
    val currentOnSelect by rememberUpdatedState(onSelect)
    val feedbackScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    var bubbleLabel by remember(labels) { mutableStateOf("") }
    var bubbleVisible by remember(labels) { mutableStateOf(false) }
    var hideBubbleJob by remember(labels) { mutableStateOf<Job?>(null) }
    val activeLetter = if (bubbleVisible) bubbleLabel else visibleLetter.value
    val selectedIndex = labels.indexOf(activeLetter).coerceAtLeast(0)
    val label = stringResource(R.string.directory_index_label)

    fun hideBubbleAfterPause() {
        hideBubbleJob?.cancel()
        hideBubbleJob = feedbackScope.launch {
            delay(DIRECTORY_INDEX_FEEDBACK_MS)
            // 退场时保留字母，让最后一帧与可见状态一致。
            bubbleVisible = false
        }
    }

    fun choose(index: Int, held: Boolean = false) {
        val letter = labels[index.coerceIn(labels.indices)]
        bubbleLabel = letter
        bubbleVisible = true
        currentOnSelect(letter)
        if (held) hideBubbleJob?.cancel() else hideBubbleAfterPause()
    }

    fun indexAt(y: Float, height: Int): Int =
        (y / height.coerceAtLeast(1) * labels.size).toInt().coerceIn(labels.indices)

    Box(Modifier.width(DirectoryIndexTouchSize).fillMaxHeight()) {
        Column(
            Modifier.fillMaxSize()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        when (event.key) {
                            Key.DirectionDown, Key.DirectionRight -> {
                                choose(selectedIndex + 1)
                                true
                            }
                            Key.DirectionUp, Key.DirectionLeft -> {
                                choose(selectedIndex - 1)
                                true
                            }
                            Key.Enter, Key.Spacebar, Key.DirectionCenter -> {
                                choose(selectedIndex)
                                true
                            }
                            else -> false
                        }
                    }
                }
                .focusable()
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = labels[selectedIndex]
                    if (labels.size > 1) {
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = selectedIndex.toFloat(),
                            range = 0f..labels.lastIndex.toFloat(),
                            steps = labels.size - 2,
                        )
                        setProgress { value ->
                            choose(value.roundToInt())
                            true
                        }
                    } else {
                        onClick {
                            choose(0)
                            true
                        }
                    }
                }
                .pointerInput(labels) {
                    detectTapGestures { offset ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        choose(indexAt(offset.y, size.height))
                    }
                }
                .pointerInput(labels) {
                    var lastIndex: Int? = null
                    fun selectAt(y: Float) {
                        val index = indexAt(y, size.height)
                        if (lastIndex == index) return
                        if (lastIndex == null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        lastIndex = index
                        choose(index, held = true)
                    }
                    fun finishDrag() {
                        if (lastIndex == null) return
                        lastIndex = null
                        hideBubbleAfterPause()
                    }
                    try {
                        detectDragGestures(
                            onDragStart = { selectAt(it.y) },
                            onDragEnd = ::finishDrag,
                            onDragCancel = ::finishDrag,
                            onDrag = { change, _ ->
                                selectAt(change.position.y)
                                change.consume()
                            },
                        )
                    } finally {
                        finishDrag()
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            labels.forEach { letter ->
                val isCurrent = letter == activeLetter
                Box(
                    Modifier.weight(1f).width(DirectoryIndexLabelWidth),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        letter,
                        modifier = Modifier.background(
                            if (isCurrent) scheme.primaryContainer else Color.Transparent,
                            CircleShape,
                        ),
                        color = if (isCurrent) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        style = labelStyle,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        val bubbleMotion = DawnMotionTokens.cardMicroFadeTransform(reduced)
        androidx.compose.animation.AnimatedVisibility(
            visible = bubbleVisible,
            modifier = Modifier.align(Alignment.CenterStart).offset(x = -DirectoryIndexBubbleSize)
                .semantics { hideFromAccessibility() },
            enter = bubbleMotion.targetContentEnter,
            exit = bubbleMotion.initialContentExit,
        ) {
            Box(
                Modifier.size(DirectoryIndexBubbleSize).background(scheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(bubbleLabel, color = scheme.onPrimaryContainer, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** 通用入口只提供现有解析器；树维入口复用智能识别。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GenericTimetableDialog(
    onDismiss: () -> Unit,
    onChoose: (TimetableHtmlProvider) -> Unit,
    onSmart: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = rememberDawnSettingsSurfacePalette()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        dragHandle = null,
        scrimColor = scheme.scrim.copy(
            alpha = if (scheme.background.luminance() < 0.5f) 0.48f else 0.20f,
        ),
    ) {
        DawnFeedbackWindowSlot()
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(32.dp)).background(palette.block)
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 14.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DirectorySheetHandle() }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.review_v2_choose_system),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.onSurface,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Clear, stringResource(R.string.directory_close), tint = palette.onSurface)
                }
            }
            Surface(
                onClick = onSmart,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusLarge),
                color = palette.inset,
                contentColor = palette.onSurface,
            ) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.TipsAndUpdates, null, Modifier.size(36.dp), tint = scheme.primary)
                    Column(Modifier.weight(1f)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.directory_smart),
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.onSurface,
                            )
                            ImportRecommendation()
                        }
                        Text(stringResource(R.string.directory_smart_hint), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(DawnDesignTokens.RadiusLarge)).background(palette.inset)) {
                TimetableHtmlProvider.entries.forEach { provider ->
                    val title = when (provider) {
                        TimetableHtmlProvider.ZHENGFANG -> R.string.directory_zhengfang
                        TimetableHtmlProvider.QIANGZHI -> R.string.directory_qiangzhi
                        TimetableHtmlProvider.KINGOSOFT -> R.string.directory_kingosoft
                    }
                    DirectoryProviderRow(
                        stringResource(title), stringResource(R.string.directory_provider_hint), palette.onSurface,
                    ) { onChoose(provider) }
                    ImportGroupDivider(start = 14.dp)
                }
                DirectoryProviderRow(
                    stringResource(R.string.directory_shuwei), stringResource(R.string.directory_shuwei_hint),
                    palette.onSurface, onSmart,
                )
            }
        }
    }
}

@Composable
private fun DirectoryProviderRow(title: String, subtitle: String, contentColor: Color, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, color = contentColor)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 仅展示目录中实际声明的状态、身份和支持字段，不为入口生成额外能力。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SchoolAdapterChoice(
    adapter: SchoolCatalogAdapter,
    available: Boolean,
    active: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val (label, container, content) = when (adapter.status) {
        SchoolCatalogStatus.UNAVAILABLE -> Triple(R.string.review_v2_unavailable, scheme.errorContainer, scheme.onErrorContainer)
        SchoolCatalogStatus.PENDING -> Triple(R.string.review_v2_pending, scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
        SchoolCatalogStatus.TRIAL -> Triple(R.string.review_v2_trial, scheme.tertiaryContainer, scheme.onTertiaryContainer)
        SchoolCatalogStatus.VERIFIED -> Triple(R.string.review_v2_verified, scheme.primaryContainer, scheme.onPrimaryContainer)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = rememberDawnSettingsSurfacePalette().inset,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(adapter.name, style = MaterialTheme.typography.titleMedium)
            DawnStatusPill(stringResource(label), container, content)
            val identity = when (adapter.studentType) {
                "undergraduate" -> stringResource(R.string.review_v2_undergraduate)
                "postgraduate" -> stringResource(R.string.review_v2_postgraduate)
                "unspecified" -> stringResource(R.string.review_v2_student)
                else -> adapter.studentType
            }
            val provider = timetableProvider(adapter.provider)?.label ?: adapter.provider
            val metadata = listOfNotNull(adapter.campus, identity, provider)
                .filter(String::isNotBlank).joinToString(" · ")
            if (metadata.isNotEmpty()) Text(metadata, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            adapter.loginUrl?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            adapter.entryCheckedOn?.let {
                Text(stringResource(R.string.review_v2_checked_on, it.toString()), style = MaterialTheme.typography.bodySmall.tabularNumbers())
            }
            if (PilotCapturePolicy.requiresRecipe(adapter)) {
                Text(stringResource(R.string.import_support_pilot_unavailable), style = MaterialTheme.typography.bodySmall)
            }
            adapter.supportNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val repositories = adapter.sourceRepositories.map { repository ->
                stringResource(schoolRepositoryLabel(repository))
            }.joinToString(" · ")
            if (repositories.isNotEmpty()) {
                val repositoryText = listOfNotNull(
                    repositories, adapter.sourceRevision?.take(12), adapter.sourceMaintainer,
                ).joinToString(" · ")
                Text(repositoryText, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            if (adapter.supports.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    adapter.supports.forEach { field ->
                        DawnStatusPill(schoolSupportLabel(field), scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
                    }
                }
            }
            if (available) {
                Button(onClick = onClick, enabled = active, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(
                        if (adapter.mode == SchoolCatalogMode.FILE) R.string.import_school_directory_generic_file
                        else R.string.review_v2_open_portal,
                    ))
                }
            }
        }
    }
}

private fun schoolRepositoryLabel(repository: String): Int =
    if (repository == "ShiGuangSchedule/shiguang_warehouse") R.string.school_parser_shiguang
    else R.string.school_parser_qingyu

@Composable
private fun SchoolRepositoryMenu(
    repositories: List<String>,
    selected: String?,
    active: Boolean,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = active, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(selected?.let(::schoolRepositoryLabel) ?: R.string.school_repository_all))
        }
        AnimatedDropdownMenu(expanded = expanded && active, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.school_repository_all)) },
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
            )
            repositories.forEach { repository ->
                DropdownMenuItem(
                    text = { Text(stringResource(schoolRepositoryLabel(repository))) },
                    onClick = {
                        expanded = false
                        onSelect(repository)
                    },
                )
            }
        }
    }
}

/** 只本地化已有字段名，未知字段仍原样展示。 */
@Composable
private fun schoolSupportLabel(field: String): String = when (field) {
    "name" -> stringResource(R.string.review_v2_name)
    "day" -> stringResource(R.string.review_v2_day)
    "weeks" -> stringResource(R.string.review_v2_weeks)
    "sections" -> stringResource(R.string.review_v2_periods)
    "teacher" -> stringResource(R.string.review_v2_teacher_name)
    "location" -> stringResource(R.string.review_v2_location_name)
    else -> field
}
