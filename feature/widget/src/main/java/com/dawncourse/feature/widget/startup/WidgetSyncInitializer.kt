package com.dawncourse.feature.widget.startup

import android.content.Context
import androidx.startup.Initializer

/**
 * 保留原 AndroidX Startup 标识。系统恢复由应用接收器处理，
 * Widget 内容和开库由真实实例的生命周期入口触发。
 */
class WidgetSyncInitializer : Initializer<Unit> {
    override fun create(context: Context) = Unit

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
