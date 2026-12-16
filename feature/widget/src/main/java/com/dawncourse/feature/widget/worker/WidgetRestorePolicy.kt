package com.dawncourse.feature.widget.worker

/** 最后一个实例的清理需要确定的系统拓扑。 */
internal enum class WidgetRestorePlan { REFRESH, CLEANUP, RETRY_QUERY }

/**
 * Widget 系统事件恢复策略。
 */
internal object WidgetRestorePolicy {

    /**
     * 根据 Widget 实例存在性生成唯一的恢复动作计划。
     *
     * @param hasWidget 系统已确认的实例存在性；null 表示查询失败。
     */
    fun planFor(hasWidget: Boolean?): WidgetRestorePlan = when (hasWidget) {
        true -> WidgetRestorePlan.REFRESH
        false -> WidgetRestorePlan.CLEANUP
        null -> WidgetRestorePlan.RETRY_QUERY
    }
}
