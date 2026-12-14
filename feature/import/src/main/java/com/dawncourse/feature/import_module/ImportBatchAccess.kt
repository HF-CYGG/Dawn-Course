package com.dawncourse.feature.import_module

import android.app.Application
import android.content.Context
import android.content.Intent

/** 导入页与手动教务同步共用最近一个可撤销的实际批次入口。 */
private fun importBatchPreferences(application: Application) =
    application.getSharedPreferences("import_review", Context.MODE_PRIVATE)

internal fun lastImportBatch(application: Application): String? =
    importBatchPreferences(application).getString("last_batch_id", null)

internal fun saveLastImportBatch(application: Application, batchId: String) {
    importBatchPreferences(application).edit().putString("last_batch_id", batchId).apply()
}

internal fun clearLastImportBatch(application: Application, batchId: String) {
    if (lastImportBatch(application) == batchId) {
        importBatchPreferences(application).edit().remove("last_batch_id").apply()
    }
}

/** 写入和撤销后刷新现有小组件。 */
internal fun broadcastImportChange(application: Application) {
    val intent = Intent("com.dawncourse.widget.FORCE_UPDATE")
    intent.setPackage(application.packageName)
    application.sendBroadcast(intent)
}
