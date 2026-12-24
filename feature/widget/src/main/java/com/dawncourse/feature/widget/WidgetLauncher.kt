package com.dawncourse.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import kotlinx.coroutines.CancellationException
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

    /** 在应用内手动触发一次桌面小组件强制刷新。 */
    fun refreshNow(context: Context) {
        WidgetSyncManager.enqueueImmediateWidgetUpdate(context.applicationContext)
    }

    /** 打开首个已添加到桌面的小组件配置页；无实例或启动失败时返回 false。 */
    fun openConfiguration(context: Context): Boolean = try {
        val id = getWidgetIds(context).firstOrNull() ?: return false
        context.startActivity(WidgetConfigurationActivity.intentFor(context, id))
        true
    } catch (failure: RuntimeException) {
        Log.w(TAG, "open DawnWidget configuration failed", failure)
        false
    }

    /** 查询与添加共用 Manifest 注册的同一个 provider。 */
    internal fun getWidgetIds(context: Context): IntArray =
        checkNotNull(context.getSystemService(AppWidgetManager::class.java)) { "Widget 实例服务不可用" }
            .getAppWidgetIds(provider(context))

    /**
     * 覆盖升级时沿用平台绑定的实例 ID，Glance 的类名注册表可能仍保存旧包的混淆名。
     * 暂时无法确认的实例保留为 null，交付方继续处理其余实例并安排复核。
     */
    internal fun getBoundGlanceIds(context: Context): Map<Int, GlanceId?> {
        val platform = AppWidgetManager.getInstance(context)
        val component = provider(context)
        val glance = GlanceAppWidgetManager(context)
        return platform.getAppWidgetIds(component).associateWith { id ->
            try {
                if (platform.getAppWidgetInfo(id)?.provider == component) glance.getGlanceIdBy(id) else null
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: RuntimeException) {
                Log.w(TAG, "resolve bound Widget failed type=${failure.javaClass.simpleName}")
                null
            }
        }
    }

    private fun provider(context: Context) = ComponentName(context, DawnWidgetReceiver::class.java)
}
