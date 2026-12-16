package com.dawncourse.feature.import_module

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import android.icu.text.AlphabeticIndex
import android.icu.util.ULocale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.dawncourse.core.domain.model.SchoolCatalogSchool
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnSheetHeader
import com.dawncourse.core.ui.theme.*
import kotlinx.coroutines.launch

internal fun schoolAdapterStatus(status: SchoolCatalogStatus): String = when (status) {
    SchoolCatalogStatus.UNAVAILABLE -> "不可用"
    SchoolCatalogStatus.PENDING -> "待验证"
    SchoolCatalogStatus.TRIAL -> "可试用 · 未实测"
    SchoolCatalogStatus.VERIFIED -> "已实测"
}

private fun studentTypeLabel(studentType: String): String = when (studentType) {
    "undergraduate" -> "本科生"
    "postgraduate" -> "研究生"
    "unspecified" -> "学生"
    else -> studentType
}

private fun supportLabel(field: String): String = when (field) {
    "name" -> "课名"
    "day" -> "星期"
    "weeks" -> "教学周"
    "sections" -> "节次"
    "teacher" -> "教师"
    "location" -> "地点"
    else -> field
}

/** 搜索学校后选择具体的校区和学生身份。试用范围和单独的本地文件入口可见。 */
/** 只用于展示的分组；不改变目录中的学校身份和名称。 */
internal data class SchoolDirectoryGroup(val letter: String, val schools: List<SchoolCatalogSchool>)

/** 数字开头和没有字母索引的校名放在最后一组。 */
private const val OTHER_SCHOOL_GROUP = "#"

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

/** 搜索学校后选择具体校区和身份，保留目录列表的滚动位置。 */
@OptIn(ExperimentalLayoutApi::class)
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
    var query by remember { mutableStateOf("") }
    var selectedSchoolId by remember { mutableStateOf<String?>(null) }
    val catalog = state.schoolCatalog
    // 学校列表只使用这一份状态，切到适配器时不重新创建，也不把适配器位置写入学校列表。
    val schoolListState = rememberLazyListState()
    val groups = remember(catalog, query) { groupDirectorySchools(searchDirectorySchools(catalog, query)) }
    val groupIndices = remember(groups) { directoryGroupHeaderIndices(groups) }
    val reduced = LocalReducedMotion.current
    val selectedSchool = catalog?.schools?.firstOrNull { it.id == selectedSchoolId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(selectedSchool?.name ?: "选择学校") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    state.schoolDirectoryLoading -> Text("正在读取学校目录")
                    catalog == null && state.schoolDirectoryUnavailable ->
                        Text("学校目录暂不可用，可选择通用教务系统或导入文件。")
                    catalog?.refreshIssue != null || state.schoolDirectoryUnavailable ->
                        Text("目录更新失败，当前显示上次可用目录。")
                    catalog?.isStale == true -> Text("目录已过有效日期，可刷新查看最新入口。")
                    selectedSchool == null && groups.isEmpty() -> Text("未找到学校。")
                }
                if (selectedSchool == null) {
                    Box(Modifier.heightIn(max = 320.dp)) {
                        SchoolDirectoryList(
                            state, query, groups, groupIndices, schoolListState, reduced, true, Modifier,
                            showIndex = query.isBlank(), fallbackActions = null,
                            onQuery = { query = it }, onSchool = { selectedSchoolId = it },
                        )
                    }
                } else {
                    TextButton(onClick = { selectedSchoolId = null }) { Text("返回学校列表") }
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(catalog?.adapters.orEmpty().filter { it.schoolId == selectedSchool.id }, key = { it.id }) { adapter ->
                            SchoolAdapterChoice(
                                adapter = adapter,
                                available = catalog?.let { canOpenSchoolAdapter(adapter, it) } == true || canImportSchoolFile(adapter),
                                onClick = {
                                    if (adapter.mode == SchoolCatalogMode.FILE) onFile(adapter.id) else onOpen(adapter.id)
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = onRefresh, enabled = !state.schoolDirectoryLoading) { Text("刷新目录") }
            }
        },
        confirmButton = { TextButton(onClick = onGenericWeb) { Text("通用教务导入") } },
        dismissButton = { TextButton(onClick = onGenericFile) { Text("选择课表文件") } },
    )
}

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
    fallbackActions: (@Composable () -> Unit)?,
    onQuery: (String) -> Unit,
    onSchool: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var draggingLetter by remember { mutableStateOf<String?>(null) }
    var requestedLetter by remember(groups) { mutableStateOf<String?>(null) }
    val statusLabel = directoryStatusLabel(state, noMatches = groups.isEmpty())
    val headerOffset = if (statusLabel != null) 1 else 0
    val visibleLetter by remember(groupIndices, schoolListState, headerOffset) {
        derivedStateOf {
            groupIndices.entries.lastOrNull { it.value + headerOffset <= schoolListState.firstVisibleItemIndex }?.key
        }
    }
    val activeLetter = draggingLetter ?: requestedLetter ?: visibleLetter
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextField(
            value = query,
            onValueChange = { onQuery(it.take(80)) },
            label = { Text(stringResource(R.string.import_school_directory_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            enabled = active,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQuery("") }, enabled = active) {
                        Icon(Icons.Rounded.Clear, stringResource(R.string.review_v2_clear_search))
                    }
                }
            } else null,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val labelLineHeight = MaterialTheme.typography.labelSmall.lineHeight
            val lineHeight = with(LocalDensity.current) { labelLineHeight.toDp() }
            val indexFits = showIndex && groups.isNotEmpty() && maxHeight >= maxOf(15.dp, lineHeight) * groups.size
            Row(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = schoolListState, userScrollEnabled = active) {
                    if (statusLabel != null) item(key = "directoryStatus") { DirectoryStatus(statusLabel) }
                    groups.forEach { group ->
                        item(key = "group:${group.letter}") {
                            val row = if (reduced) Modifier else Modifier.animateItem()
                            Text(
                                group.letter, row.padding(start = 8.dp, top = 8.dp, bottom = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        items(group.schools, key = { "school:${it.id}" }) { school ->
                            val row = if (reduced) Modifier else Modifier.animateItem()
                            TextButton(
                                onClick = { onSchool(school.id) },
                                enabled = active,
                                modifier = row.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                val label = if (school.id in state.recentSchoolIds) {
                                    stringResource(R.string.import_school_directory_recent, school.name)
                                } else school.name
                                Text(label, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (fallbackActions != null) item(key = "directoryFallback") { fallbackActions() }
                }
                if (indexFits) DirectoryIndex(
                    letters = groups.map { it.letter },
                    activeLetter = activeLetter,
                    active = active,
                    onDragLetter = { draggingLetter = it },
                    onSelect = { letter ->
                        if (active) groupIndices[letter]?.let { index ->
                            requestedLetter = letter
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch {
                                try {
                                    schoolListState.scrollToItem(index + headerOffset)
                                } finally {
                                    if (requestedLetter == letter) requestedLetter = null
                                }
                            }
                        }
                    },
                )
            }
            // 气泡不拦截列表手势，退场时保留最后一个字母完成淡出。
            var bubbleLabel by remember { mutableStateOf<String?>(null) }
            SideEffect { if (draggingLetter != null) bubbleLabel = draggingLetter }
            androidx.compose.animation.AnimatedVisibility(
                visible = draggingLetter != null && active && indexFits,
                modifier = Modifier.align(Alignment.Center).semantics { hideFromAccessibility() },
                enter = fadeIn(tween(if (reduced) DawnMotionTokens.DURATION_REDUCED_MS else 160)),
                exit = fadeOut(tween(if (reduced) DawnMotionTokens.DURATION_REDUCED_MS else 120)),
            ) {
                Box(
                    Modifier.size(48.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        draggingLetter ?: bubbleLabel.orEmpty(),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
        }
    }
}

/** 字母逐项提供无障碍点击，同时支持在整条索引上滑动。 */
@Composable
private fun DirectoryIndex(
    letters: List<String>,
    activeLetter: String?,
    active: Boolean,
    onDragLetter: (String?) -> Unit,
    onSelect: (String) -> Unit,
) {
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnDrag by rememberUpdatedState(onDragLetter)
    var height by remember { mutableIntStateOf(0) }
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.width(40.dp).fillMaxHeight().onSizeChanged { height = it.height }
            .pointerInput(letters, height, active) {
                if (!active || letters.isEmpty()) return@pointerInput
                var lastLetter: String? = null
                fun selectAt(y: Float) {
                    val index = (y / height.coerceAtLeast(1) * letters.size).toInt().coerceIn(letters.indices)
                    val letter = letters[index]
                    if (lastLetter != letter) {
                        lastLetter = letter
                        currentOnDrag(letter)
                        currentOnSelect(letter)
                    }
                }
                try {
                    detectDragGestures(
                        onDragStart = { offset -> selectAt(offset.y) },
                        onDragEnd = {
                            lastLetter = null
                            currentOnDrag(null)
                        },
                        onDragCancel = {
                            lastLetter = null
                            currentOnDrag(null)
                        },
                        onDrag = { change, _ ->
                            selectAt(change.position.y)
                            change.consume()
                        },
                    )
                } finally {
                    currentOnDrag(null)
                }
            },
    ) {
        letters.forEach { letter ->
            val isCurrent = letter == activeLetter
            val description = if (letter == OTHER_SCHOOL_GROUP) {
                stringResource(R.string.import_school_directory_jump_other)
            } else {
                stringResource(R.string.import_school_directory_jump_group, letter)
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().clickable(enabled = active, role = Role.Button) { currentOnSelect(letter) }
                    .semantics {
                        contentDescription = description
                        selected = isCurrent
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    letter, maxLines = 1, textAlign = TextAlign.Center,
                    modifier = Modifier
                        .background(if (isCurrent) scheme.primaryContainer else Color.Transparent, CircleShape)
                        .padding(horizontal = 5.dp),
                    color = if (isCurrent) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

/** 通用入口由用户选择随包提供方，直接进入手动网址和本地解析流程。 */
@Composable
internal fun GenericTimetableDialog(
    onDismiss: () -> Unit,
    onChoose: (TimetableHtmlProvider) -> Unit,
    onSmart: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择通用教务系统") },
        text = {
            Column {
                TextButton(onClick = onSmart, modifier = Modifier.fillMaxWidth()) {
                    Text("智能识别", modifier = Modifier.fillMaxWidth())
                }
                TimetableHtmlProvider.entries.forEach { provider ->
                    TextButton(onClick = { onChoose(provider) }, modifier = Modifier.fillMaxWidth()) {
                        Text(provider.label, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

@Composable
private fun SchoolAdapterChoice(adapter: SchoolCatalogAdapter, available: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(adapter.name, style = MaterialTheme.typography.titleSmall)
        Text(
            listOfNotNull(adapter.campus, studentTypeLabel(adapter.studentType), timetableProvider(adapter.provider)?.label)
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(schoolAdapterStatus(adapter.status), style = MaterialTheme.typography.bodySmall)
        adapter.loginUrl?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        adapter.entryCheckedOn?.let { Text("公开资料核对 $it", style = MaterialTheme.typography.bodySmall) }
        adapter.supportNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (adapter.supports.isNotEmpty()) {
            Text("支持字段 " + adapter.supports.joinToString("、", transform = ::supportLabel),
                style = MaterialTheme.typography.bodySmall)
        }
        if (available) {
            TextButton(onClick = onClick) {
                Text(if (adapter.mode == SchoolCatalogMode.FILE) "选择课表文件" else "打开教务入口")
            }
        }
    }
}
