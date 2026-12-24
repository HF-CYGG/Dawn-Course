package com.dawncourse.feature.settings

import androidx.compose.runtime.saveable.listSaver
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import java.security.MessageDigest
import java.util.Base64

internal data class SettingsSemesterEditor(
    val target: Semester,
    val profileUuid: String,
    val maxCourseWeek: Int,
) {
    fun matches(active: ActiveTimetableContext?, currentSemester: Semester?): Boolean =
        active != null && active.profile.uuid == profileUuid && active.semester == target && currentSemester == target
}

internal val settingsSemesterEditorSaver = listSaver<SettingsSemesterEditor?, Any>(
    save = { editor ->
        editor?.let {
            val semester = it.target
            listOf(semester.id, semester.profileId, semester.name, semester.startDate, semester.weekCount,
                semester.isCurrent, it.profileUuid, it.maxCourseWeek)
        }.orEmpty()
    },
    restore = { values ->
        SettingsSemesterEditor(
            target = Semester(
                id = values[0] as Long,
                profileId = values[1] as Long,
                name = values[2] as String,
                startDate = values[3] as Long,
                weekCount = values[4] as Int,
                isCurrent = values[5] as Boolean,
            ),
            profileUuid = values[6] as String,
            maxCourseWeek = values[7] as Int,
        )
    },
)

internal val SettingsPage.editsCalendar: Boolean
    get() = this == SettingsPage.SemesterCalendar || this == SettingsPage.TeachingDayRules

/** 活动目标同一性用于隔离草稿和已提交的动态规则。 */
internal fun SettingsCalendarTarget.sameScope(other: SettingsCalendarTarget): Boolean =
    profileId == other.profileId && profileUuid == other.profileUuid &&
        semester.id == other.semester.id && generation == other.generation

internal fun SettingsCalendarTarget.matchesActiveScope(
    active: ActiveTimetableContext?,
    currentSemester: Semester?,
): Boolean =
    active != null && active.profile.id == profileId && active.profile.uuid == profileUuid &&
        active.semester == semester && currentSemester == semester

/** Activity 重建仅恢复完全相同的编辑范围和原规则。保存状态只持有摘要，避免缓存完整课表。 */
internal fun SettingsCalendarTarget.restorationKey(page: SettingsPage): String {
    val snapshot = buildString {
        fun add(field: Any?) {
            val value = field?.toString()
            append(value?.length ?: -1).append(':').append(value.orEmpty())
        }

        fun addTimes(times: List<SectionTime>?) {
            add(times?.size)
            times?.forEach { time ->
                add(time.startTime)
                add(time.endTime)
            }
        }

        add(profileId)
        add(profileUuid)
        add(semester.id)
        add(semester.profileId)
        add(semester.name)
        add(semester.startDate)
        add(semester.weekCount)
        add(semester.isCurrent)
        add(page.name)
        // 两类写操作在事务内各自核对原字段，并保留无关规则的最新值。
        when (page) {
            SettingsPage.SemesterCalendar -> {
                addTimes(policy.defaultSectionTimes)
                add(policy.datedSectionTimes.size)
                policy.datedSectionTimes.forEach { interval ->
                    add(interval.firstDate.toEpochDay())
                    add(interval.lastDate.toEpochDay())
                    addTimes(interval.sectionTimes)
                }
            }
            SettingsPage.TeachingDayRules -> {
                add(policy.teachingDayOverrides.size)
                policy.teachingDayOverrides.forEach { rule ->
                    add(rule.firstDate.toEpochDay())
                    add(rule.lastDate.toEpochDay())
                    add(rule.teachingDate?.toEpochDay())
                    add(rule.moveOriginal)
                }
            }
            else -> error("Only calendar editor pages have restoration keys")
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(snapshot.toByteArray(Charsets.UTF_8))
    return Base64.getEncoder().encodeToString(digest)
}
