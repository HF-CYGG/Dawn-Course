package com.dawncourse.feature.update

private val dawnBetaVersion = Regex(
    """^v?(\d+\.\d+)\.0\.(\d{2})_beta[_.](\d+)$""",
    RegexOption.IGNORE_CASE,
)

/** 将 Dawn 自有四段 Beta 版本缩短供画报与小胶囊显示，其他版本保留原始标识。 */
fun formatUpdateShortVersion(versionName: String): String {
    val version = versionName.trim()
    val match = dawnBetaVersion.matchEntire(version) ?: return version
    return "${match.groupValues[1]} Beta ${match.groupValues[3]}"
}

/** 复用实际下载请求的包选择。选中包未公布大小时省略尺寸。 */
internal fun UpdateInfo.updateDisplayPackageSize(supportedAbis: List<String>): Long? =
    toApkDownloadRequest(supportedAbis)?.expectedFileSize?.takeIf { it > 0L }

/** 发布日志标签由已知行首决定，其他日志使用通用标签。 */
internal enum class UpdateNoteKind {
    /** 新功能。 */
    FEATURE,
    /** 体验与性能改进。 */
    IMPROVEMENT,
    /** 缺陷修复。 */
    FIX,
    /** 无已知分类的常规日志。 */
    UPDATE,
}

internal data class UpdateNote(val kind: UpdateNoteKind, val text: String)

private val bullet = Regex("""^(?:[-*•]\s+|\d+[.)、]\s*)""")
private val category = Regex(
    """^(?:\*\*)?(新增|优化|修复|feat|imp|fix)(?:\*\*)?(?:[：:]\s*|\s+)(?:\*\*(?=\s))?\s*""",
    RegexOption.IGNORE_CASE,
)

/** 兼容现有编号文本和普通 Markdown 列表，保留各行正文与内联粗体标记。 */
internal fun parseUpdateNotes(content: String?): List<UpdateNote> =
    content.orEmpty().lineSequence().map(String::trim).filter(String::isNotEmpty).map { line ->
        val item = line.replaceFirst(bullet, "")
        val prefix = category.find(item)
        val text = prefix?.let { item.substring(it.range.last + 1).trim() }.orEmpty()
        if (prefix == null || text.isEmpty()) {
            UpdateNote(UpdateNoteKind.UPDATE, item)
        } else {
            val kind = when (prefix.groupValues[1].lowercase()) {
                "新增", "feat" -> UpdateNoteKind.FEATURE
                "优化", "imp" -> UpdateNoteKind.IMPROVEMENT
                else -> UpdateNoteKind.FIX
            }
            UpdateNote(kind, text)
        }
    }.toList()
