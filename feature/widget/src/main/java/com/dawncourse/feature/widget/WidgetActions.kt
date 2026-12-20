package com.dawncourse.feature.widget

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import java.time.LocalDate

/** 每个实例记录日期和明确选择；跨日时旧选择自动失效。 */
private val widgetDayKey = stringPreferencesKey("widget_selected_day")
private val targetDayKey = ActionParameters.Key<String>("widget_target_day")
private val pageDateKey = ActionParameters.Key<String>("widget_page_date")

/** 明确选择今日或明日；未设置时由展示层按当前时间线自动选择。 */
internal enum class WidgetSelectedDay(val key: String) {
    TODAY("today"),
    TOMORROW("tomorrow"),
}

internal fun widgetSelectedDay(preferences: Preferences, date: LocalDate): WidgetSelectedDay? =
    WidgetSelectedDay.entries.firstOrNull { preferences[widgetDayKey] == "$date:${it.key}" }

internal fun selectWidgetDay(target: WidgetSelectedDay, pageDate: LocalDate) = actionRunCallback<SelectWidgetDayAction>(
    actionParametersOf(targetDayKey to target.key, pageDateKey to pageDate.toString()),
)

/** 将用户明确选择写入当前实例，不改动课表绑定。 */
class SelectWidgetDayAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val target = parameters[targetDayKey] ?: return
        val pageDate = parameters[pageDateKey] ?: return
        if (pageDate != LocalDate.now().toString() || WidgetSelectedDay.entries.none { it.key == target }) return
        updateAppWidgetState(context, glanceId) { preferences ->
            // 状态写入可能排队跨过午夜，提交时重新核对点击捕获的日期和实例用途。
            if (pageDate == LocalDate.now().toString() && WidgetBinding.readFrom(preferences).purpose == WidgetPurpose.REMAINING) {
                preferences[widgetDayKey] = "$pageDate:$target"
            }
        }
        DawnWidget().update(context, glanceId)
    }
}
