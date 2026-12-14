package com.dawncourse.feature.widget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.feature.widget.worker.WidgetSyncManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 启动器创建或重新配置一个已绑定的 Glance 组件。 */
class WidgetConfigurationActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        val provider = ComponentName(this, DawnWidgetReceiver::class.java)
        fun belongsToProvider(): Boolean = AppWidgetManager.getInstance(this)
            .getAppWidgetInfo(id)?.provider == provider
        if (!belongsToProvider()) {
            finish()
            return
        }

        activityScope.launch {
            try {
                val glanceId = GlanceAppWidgetManager(this@WidgetConfigurationActivity).getGlanceIdBy(id)
                val previous = WidgetBinding.readFrom(getAppWidgetState(
                    this@WidgetConfigurationActivity, PreferencesGlanceStateDefinition, glanceId,
                ))
                val entryPoint = EntryPointAccessors.fromApplication(
                    applicationContext, DawnWidget.WidgetEntryPoint::class.java,
                )
                val choices = withTimeoutOrNull(1_500L) {
                    if (entryPoint.operationalDataGate().awaitReadiness(1_400L) == OperationalDataReadiness.READY) {
                        entryPoint.timetableProfileRepository().observeProfiles().first().map { it.id to it.name }
                    } else {
                        null
                    }
                }
                val options = buildList {
                    add(null to "跟随活动课表")
                    addAll(choices.orEmpty())
                    val fixed = previous.profileId
                    if (fixed != null && none { it.first == fixed }) {
                        add(fixed to if (choices == null) "保留当前绑定" else "原绑定课表已不可用")
                    }
                }
                showOptions(previous, options) { binding ->
                    if (!belongsToProvider()) {
                        finish()
                        return@showOptions
                    }
                    activityScope.launch {
                        try {
                            updateAppWidgetState(this@WidgetConfigurationActivity, glanceId) { binding.writeTo(it) }
                            // 先使旧解析失去发布资格，再安排可在 Activity 关闭后继续的全量桌面更新。
                            WidgetSyncManager.invalidateRefreshes()
                            DawnWidget().update(this@WidgetConfigurationActivity, glanceId)
                            WidgetSyncManager.enqueueImmediateWidgetUpdateAndAwait(applicationContext)
                            setResult(RESULT_OK, result)
                            finish()
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            showFailure()
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                showFailure()
            }
        }
    }

    /** 仅在用户点击保存后提交选择，取消保留已有实例的状态。 */
    private fun showOptions(
        current: WidgetBinding,
        profiles: List<Pair<Long?, String>>,
        onSave: (WidgetBinding) -> Unit,
    ) {
        fun spinner(labels: List<String>, selected: Int) = Spinner(this).apply {
            id = android.view.View.generateViewId()
            adapter = ArrayAdapter(this@WidgetConfigurationActivity, android.R.layout.simple_spinner_item, labels)
                .apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(selected.coerceAtLeast(0))
        }
        val profile = spinner(profiles.map { it.second }, profiles.indexOfFirst { it.first == current.profileId })
        val purposes = WidgetPurpose.entries
        val purpose = spinner(purposes.map { it.label }, current.purpose.ordinal)
        val padding = (resources.displayMetrics.density * 20).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextView(context).apply { text = "绑定课表"; labelFor = profile.id })
            addView(profile)
            addView(TextView(context).apply { text = "显示内容"; labelFor = purpose.id })
            addView(purpose)
        }
        AlertDialog.Builder(this)
            .setTitle("桌面课程表")
            .setView(content)
            .setNegativeButton("取消") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setPositiveButton("保存") { _, _ ->
                onSave(WidgetBinding(profiles[profile.selectedItemPosition].first, purposes[purpose.selectedItemPosition]))
            }.show()
    }

    private fun showFailure() {
        Toast.makeText(this, "暂时无法更新桌面课程表，请稍后重试", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    companion object {
        /** 显式请求当前实例的设置，每个实例使用独立的 PendingIntent 身份。 */
        fun intentFor(context: Context, id: Int): Intent = Intent(context, WidgetConfigurationActivity::class.java)
            .setData(Uri.parse("dawncourse://widget-config/$id"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
    }
}
