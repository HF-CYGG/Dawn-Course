package com.dawncourse.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context

/** 与启动器交互，并以系统实际分配给 DawnWidgetReceiver 的 ID 为准。 */
object WidgetLauncher {
    /** 查询与添加共用 Manifest 注册的同一个 provider。 */
    internal fun getWidgetIds(context: Context): IntArray =
        checkNotNull(context.getSystemService(AppWidgetManager::class.java)) { "Widget 实例服务不可用" }
            .getAppWidgetIds(provider(context))


    private fun provider(context: Context) = ComponentName(context, DawnWidgetReceiver::class.java)
}
