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
    val matches = remember(catalog, state.recentSchoolIds, query) {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        catalog?.schools.orEmpty().filter { school ->
            val fields = school.aliases + school.name + catalog?.adapters.orEmpty()
                .filter { it.schoolId == school.id }.mapNotNull { it.loginUrl }
            terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
        }.sortedBy { school -> state.recentSchoolIds.indexOf(school.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    }
    val selectedSchool = catalog?.schools?.firstOrNull { it.id == selectedSchoolId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(selectedSchool?.name ?: "选择学校") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (selectedSchool == null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(80) },
                        label = { Text("搜索学校名称或别名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    TextButton(onClick = { selectedSchoolId = null }) { Text("返回学校列表") }
                }
                when {
                    state.schoolDirectoryLoading -> Text("正在读取学校目录")
                    catalog == null && state.schoolDirectoryUnavailable ->
                        Text("学校目录暂不可用，可选择通用教务系统或导入文件。")
                    catalog?.refreshIssue != null || state.schoolDirectoryUnavailable ->
                        Text("目录更新失败，当前显示上次可用目录。")
                    catalog?.isStale == true -> Text("目录已过有效日期，可刷新查看最新入口。")
                    selectedSchool == null && matches.isEmpty() -> Text("未找到学校。")
                }
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    if (selectedSchool == null) {
                        items(matches, key = { it.id }) { school ->
                            TextButton(
                                onClick = { selectedSchoolId = school.id },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                val recent = if (school.id in state.recentSchoolIds) " · 最近使用" else ""
                                Text(school.name + recent, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    } else {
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
