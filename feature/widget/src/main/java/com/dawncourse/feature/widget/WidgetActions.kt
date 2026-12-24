package com.dawncourse.feature.widget

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 每个实例记录日期和明确选择；跨日时旧选择自动失效。 */
private val widgetDayKey = stringPreferencesKey("widget_selected_day")
private val targetDayKey = ActionParameters.Key<String>("widget_target_day")
private val dayScopeKey = ActionParameters.Key<String>("widget_day_scope")

/** 明确选择今日或明日；未设置时由展示层按当前时间线自动选择。 */
internal enum class WidgetSelectedDay(val key: String) {
    /** 显示设备本地今天尚未结束的课次，空列表也可显式选中。 */
    TODAY("today"),
    /** 显示设备本地明天的预告。 */
    TOMORROW("tomorrow"),
}

internal fun widgetSelectedDay(preferences: Preferences, date: LocalDate): WidgetSelectedDay? =
    WidgetSelectedDay.entries.firstOrNull { preferences[widgetDayKey] == "$date:${it.key}" }

internal fun widgetDayActionScope(date: LocalDate, zone: ZoneId): String = "$date@${zone.id}"

internal fun selectWidgetDay(target: WidgetSelectedDay, actionScope: String) = actionRunCallback<SelectWidgetDayAction>(
    actionParametersOf(targetDayKey to target.key, dayScopeKey to actionScope),
)

/** 在实例状态事务内校验渲染时的本地日期和时区，再记录目标页。 */
internal fun MutablePreferences.applyWidgetDaySelection(
    target: WidgetSelectedDay,
    actionScope: String,
    now: Instant,
    zone: ZoneId,
) {
    val date = now.atZone(zone).toLocalDate()
    if (actionScope != widgetDayActionScope(date, zone) || WidgetBinding.readFrom(this).purpose != WidgetPurpose.REMAINING) return
    this[widgetDayKey] = "$date:${target.key}"
}

/** 将用户明确选择写入当前实例，不改动课表绑定。 */
class SelectWidgetDayAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val targetKey = parameters[targetDayKey] ?: return
        val target = WidgetSelectedDay.entries.firstOrNull { it.key == targetKey } ?: return
        val actionScope = parameters[dayScopeKey] ?: return
        updateAppWidgetState(context, glanceId) { preferences ->
            // 排队写入可能跨午夜或系统改时区，按事务执行时的设备本地日校验。
            preferences.applyWidgetDaySelection(target, actionScope, Instant.now(), ZoneId.systemDefault())
        }
        DawnWidget().update(context, glanceId)
    }
}
