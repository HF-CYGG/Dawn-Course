package com.dawncourse.feature.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 承接升级前可能仍在系统中的一次性显式 Widget 刷新广播。 */
class DawnWidgetForceUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FORCE_UPDATE) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        receiverScope.launch {
            try {
                val confirmed = withTimeoutOrNull(5_000L) {
                    if (WidgetSyncManager.widgetPresence(appContext) == false) {
                        WidgetSyncManager.cancelUpdateAndAwait(appContext)
                    } else {
                        WidgetSyncManager.enqueueBoundaryDelivery(appContext)
                    }
                    true
                } == true
                if (!confirmed) Log.w(TAG, "旧 Widget 刷新交接超时")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "旧 Widget 刷新交接失败: ${failure.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_FORCE_UPDATE = "com.dawncourse.widget.FORCE_UPDATE"
        private const val TAG = "DawnWidgetForceReceiver"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
