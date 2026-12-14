package com.dawncourse.feature.import_module.model

import java.net.URI
import java.time.LocalDate
import java.util.Locale
import org.json.JSONObject

/** 随应用发布的学校入口。目录不指定可执行脚本，导入仍由现有签名与回退策略决定。 */
data class SchoolDirectoryEntry(
    val id: String,
    val name: String,
    val aliases: List<String>,
    val system: String,
    val loginUrl: String,
    val entryCheckedOn: LocalDate,
    val parserCheckedOn: LocalDate?,
    val parserScope: String,
)

/** 状态与日期只反映有记录的核对范围。损坏目录由调用方降级到手动输入。 */
internal fun readSchoolDirectory(raw: String): List<SchoolDirectoryEntry> {
    val root = JSONObject(raw)
    require(root.getInt("version") == 1)
    val schools = root.getJSONArray("schools")
    require(schools.length() <= 500)
    val ids = mutableSetOf<String>()
    return List(schools.length()) { index ->
        val school = schools.getJSONObject(index)
        val id = school.getString("id")
        require(id.matches(Regex("[a-z0-9-]{1,80}")) && ids.add(id))
        val url = school.getString("loginUrl")
        require(isDirectoryHttpsUrl(url) && isDirectoryHttpsUrl(school.getString("evidenceUrl")))
        val aliases = school.getJSONArray("aliases")
        val entryDate = LocalDate.parse(school.getString("entryCheckedOn"))
        val status = school.getString("parserStatus")
        require(status == "pending" || status == "replayed")
        val replayDate = if (status == "replayed") LocalDate.parse(school.getString("parserCheckedOn")) else null
        val scope = if (replayDate != null) school.getString("parserScope").also { require(it.isNotBlank()) } else ""
        SchoolDirectoryEntry(
            id, school.getString("name"), List(aliases.length()) { aliases.getString(it) },
            school.getString("system"), url, entryDate, replayDate, scope,
        )
    }
}

private fun isDirectoryHttpsUrl(value: String): Boolean {
    val uri = URI(value)
    return uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && uri.port == -1
}

/** 空搜索时最近选择置顶，输入时按学校全名、别名或入口域名筛选。 */
internal fun filterSchoolDirectory(
    schools: List<SchoolDirectoryEntry>,
    recentIds: List<String>,
    query: String,
): List<SchoolDirectoryEntry> {
    val terms = query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank)
    return schools.filter { school ->
        val fields = (school.aliases + school.name + URI(school.loginUrl).host).map { it.lowercase(Locale.ROOT) }
        terms.all { term -> fields.any { it.contains(term) } }
    }.sortedWith(compareBy<SchoolDirectoryEntry> { recentIds.indexOf(it.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }
        .thenBy { it.name })
}
