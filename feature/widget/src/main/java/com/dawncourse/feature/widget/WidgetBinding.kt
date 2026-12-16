package com.dawncourse.feature.widget

import androidx.annotation.StringRes
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dawncourse.core.domain.model.Course
import java.time.Instant
import java.time.LocalDate

/** 每个桌面实例独立选择展示范围。默认继续使用旧组件的今日剩余课程。 */
internal enum class WidgetPurpose(@StringRes val labelRes: Int) {
    REMAINING(R.string.widget_purpose_remaining),
    CURRENT(R.string.widget_purpose_current),
    NEXT(R.string.widget_purpose_next),
    TODAY(R.string.widget_purpose_today),
    TWO_DAYS(R.string.widget_purpose_two_days),
    WEEK(R.string.widget_purpose_week),
}

/** 空课表 ID 表示跟随活动课表，固定 ID 表示该课表自己的活动学期。 */
internal data class WidgetBinding(
    val profileId: Long? = null,
    val purpose: WidgetPurpose = WidgetPurpose.REMAINING,
) {
    /** 只有活动快照的身份与固定目标一致时，才允许渲染其课程。 */
    fun acceptsSnapshot(profileId: Long): Boolean = this.profileId == null || this.profileId == profileId

    /** 持久化到当前 Glance 实例的状态。 */
    fun writeTo(preferences: MutablePreferences) {
        if (profileId == null) preferences.remove(PROFILE_ID) else preferences[PROFILE_ID] = profileId
        preferences[PURPOSE] = purpose.name
    }

    companion object {
        private val PROFILE_ID = longPreferencesKey("bound_profile_id")
        private val PURPOSE = stringPreferencesKey("display_purpose")

        /** 旧版本未保存实例状态，保持原有显示行为。 */
        fun readFrom(preferences: Preferences): WidgetBinding = WidgetBinding(
            profileId = preferences[PROFILE_ID],
            purpose = WidgetPurpose.entries.firstOrNull { it.name == preferences[PURPOSE] }
                ?: WidgetPurpose.REMAINING,
        )
    }
}

/** 桌面上的课程行带实际日期，日期和课表范围会随点击一起传给详情入口。 */
data class WidgetCourseRow(
    val course: Course,
    val date: LocalDate,
    val originalDate: LocalDate = date,
    val variant: String? = null,
    val startAt: Instant? = null,
    val endAt: Instant? = null,
    val displayName: String = course.name,
)
