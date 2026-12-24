package com.dawncourse.feature.import_module.model

import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.SectionTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private val sectionClock = DateTimeFormatter.ofPattern("H:m", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

/** 仅检查会写入新学期的作息。空作息保留待配置状态，已有学期继续使用原配置。 */
internal fun initialImportSectionTimeError(destination: ImportDestination, times: List<SectionTime>): String? {
    if (destination is ImportDestination.OverwriteSemester) return null
    val zeroDurationIndex = times.indexOfFirst { time ->
        val start = runCatching { LocalTime.parse(time.startTime, sectionClock) }.getOrNull()
        val end = runCatching { LocalTime.parse(time.endTime, sectionClock) }.getOrNull()
        // 缺失时刻、跨午夜和历史结束时刻 24:00 沿用现有业务解释。
        start != null && start == end
    }
    return zeroDurationIndex.takeIf { it >= 0 }?.let { "第 ${it + 1} 节开始和结束时间相同，请重新配置作息" }
}
