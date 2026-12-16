package com.dawncourse.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update

/** 与启动器交互，并以系统实际分配给 DawnWidgetReceiver 的 ID 为准。 */
object WidgetLauncher {
    private const val TAG = "WidgetLauncher"
    private val instanceChanges = MutableStateFlow(0L)

    enum class PinRequestResult { REQUESTED, UNSUPPORTED, FAILED }

    /** 每次开始收集以及收到实例变化通知时，重新读取平台状态。 */
    fun observePresence(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext
        return observePresence {
            try {
                getWidgetIds(appContext).isNotEmpty()
            } catch (failure: RuntimeException) {
                Log.w(TAG, "query DawnWidget instances failed", failure)
                null
            }
        }.flowOn(Dispatchers.IO)
    }

    /** 查询失败时保留最近一次已确认的显示状态。 */
    internal fun observePresence(queryPresence: () -> Boolean?): Flow<Boolean> = instanceChanges
        .mapNotNull { queryPresence() }
        .distinctUntilChanged()

    /** 广播只通知重新查询，不能当作创建或删除已完成的证据。 */
    internal fun notifyInstancesChanged() {
        instanceChanges.update { it + 1 }
    }

    /** 请求启动器显示系统确认，返回结果仅表示请求是否发出。 */
    fun requestPin(context: Context): PinRequestResult = try {
        val manager = context.getSystemService(AppWidgetManager::class.java)
        when {
            manager == null || !manager.isRequestPinAppWidgetSupported -> PinRequestResult.UNSUPPORTED
            manager.requestPinAppWidget(provider(context), null, null) -> PinRequestResult.REQUESTED
            else -> PinRequestResult.FAILED
        }
    } catch (failure: RuntimeException) {
        Log.w(TAG, "request DawnWidget pin failed", failure)
        PinRequestResult.FAILED
    }

    /** 查询与添加共用 Manifest 注册的同一个 provider。 */
    internal fun getWidgetIds(context: Context): IntArray =
        checkNotNull(context.getSystemService(AppWidgetManager::class.java)) { "Widget 实例服务不可用" }
            .getAppWidgetIds(provider(context))

    private fun provider(context: Context) = ComponentName(context, DawnWidgetReceiver::class.java)
}
