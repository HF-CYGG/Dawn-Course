package com.dawncourse.app.schedule

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.dawncourse.app.MainActivity
import com.dawncourse.app.R
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.feature.edusync.EduSyncCommitListener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.util.UUID
import javax.inject.Inject

/** 只有真实写入且仍有待确认效果的教务运行进入同一持久对账管道。 */
class EduSyncAppEffects @Inject constructor(@ApplicationContext private val context: Context) : EduSyncCommitListener {
    override suspend fun onCommitted(run: EduSyncRun) {
        if (run.state != EduSyncState.NOTIFYING || run.committedRevision == null || run.appliedCount <= 0) return
        val request = OneTimeWorkRequestBuilder<CommittedScheduleWorker>()
            .setInputData(workDataOf(INPUT_RUN_ID to run.id))
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("dawn-edu-effects:${run.id}", ExistingWorkPolicy.KEEP, request)
            .await()
    }

    companion object { internal const val INPUT_RUN_ID = "dawn_edu_run_id" }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class EduSyncAppEffectsModule {
    @Binds
    @IntoSet
    abstract fun bindAppEffects(effects: EduSyncAppEffects): EduSyncCommitListener
}

/** 通知仅携带经校验的本地运行 ID。读取真实结果需要恢复门禁，入口不触发联网或写入。 */
internal object EduSyncNoticeLink {
    private const val ACTION = "com.dawncourse.app.OPEN_EDU_SYNC_RESULT"
    private const val CHANNEL = "dawn_edu_changes"
    private const val SUMMARY_ID = 0x44420001

    fun read(intent: Intent?): String? {
        if (intent?.action != ACTION) return null
        val uri = intent.data ?: return null
        if (uri.scheme != "dawn-local" || uri.authority != "edu-sync" || uri.pathSegments.size != 1) return null
        return uri.pathSegments.single().takeIf(::isRunId)
    }

    fun isRunId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun publish(context: Context, run: EduSyncRun): Boolean {
        check(run.state == EduSyncState.NOTIFYING && run.appliedCount > 0 && isRunId(run.id))
        val manager = context.getSystemService(NotificationManager::class.java)
        fun canNotify() = manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        if (!canNotify()) return false
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.next_stage_edu_changes), NotificationManager.IMPORTANCE_DEFAULT,
        ))
        if (!canNotify()) return false
        val uri = Uri.Builder().scheme("dawn-local").authority("edu-sync").appendPath(run.id).build()
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION).setData(uri)
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.notify(run.id, SUMMARY_ID, Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(context.getString(R.string.next_stage_edu_changes))
                .setContentText(context.getString(R.string.next_stage_edu_changed_count, run.appliedCount))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build())
        } catch (denied: SecurityException) {
            if (!canNotify()) return false
            throw denied
        }
        return canNotify()
    }
}
