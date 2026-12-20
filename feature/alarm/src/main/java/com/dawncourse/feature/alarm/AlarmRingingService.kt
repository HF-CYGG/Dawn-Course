package com.dawncourse.feature.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.dawncourse.core.domain.model.ScheduleScope
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull


/** 同时交付的多个计划分别保留通知和关闭操作，共用一个有界闹钟音源。 */
class AlarmRingingService : Service() {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = linkedMapOf<AlarmRef, Session>()
    private var observation: Job? = null
    private var permissionCheck: Job? = null
    private var playbackCheck: Job? = null
    private var playbackQueued = false
    private var foregroundId: Int? = null
    private var nextNotificationId = 0x44410001
    private var pendingStarts = 0

    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val sound by lazy { AlarmSound(this, ::requestGuardedPlayback) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ref = intent?.takeIf { it.action == ALARM_TRIGGER }?.alarmRef()
        if (ref == null) {
            if (sessions.isEmpty() && pendingStarts == 0) stopSelf(startId)
            return START_NOT_STICKY
        }
        pendingStarts++
        work.launch {
            var claimed: AlarmDay? = null
            try {
                val runtime = withContext(Dispatchers.IO) { AlarmRuntime.get(applicationContext) }
                val host = application as? SmartAlarmHost
                val scope = runtime.candidateScope(ref, Instant.now()) ?: return@launch
                val verified = try {
                    withTimeoutOrNull(2_500) {
                        if (host == null) return@withTimeoutOrNull false
                        val proof = withContext(Dispatchers.IO) {
                            verifyThenStartAlarm(host, scope, ref.date, { runtime.hasEvidence(ref, it) }) {
                                claimed = runtime.claim(ref, Instant.now())
                            }
                        } ?: return@withTimeoutOrNull false
                        val ringingDay = claimed ?: return@withTimeoutOrNull false
                        // 领取在 IO 完成，发布留在主线程。两个提交点之间的旧修订不能发布。
                        val publish = { publishRingingSession(runtime, ref, ringingDay) }
                        if (host.withCurrentAlarmSnapshot(proof, publish)) {
                            true
                        } else {
                            verifyThenStartAlarm(host, scope, ref.date, { runtime.hasEvidence(ref, it) }, publish) != null
                        }
                    } == true
                } catch (failure: Exception) {
                    if (failure is CancellationException || claimed != null) throw failure
                    AlarmRuntime.logFailure("verify current course", failure)
                    false
                }
                if (!verified && ref !in sessions && readAlarmPermissions(this@AlarmRingingService).canArm) {
                    withContext(Dispatchers.IO) {
                        if (runtime.rejectUnverified(ref, Instant.now(), claimed != null)) {
                            withTimeoutOrNull(600) { host?.requestAlarmReconciliation(scope) }
                        }
                    }
                }
                if (ref !in sessions) {
                    if (claimed != null || !readAlarmPermissions(this@AlarmRingingService).canArm) recordFailure(runtime, ref)
                    return@launch
                }
                sound.prepare()
                monitorPermissions(runtime)
                if (observation == null) {
                    observation = work.launch {
                        runtime.state.collect { ledger ->
                            sessions.keys.toList().forEach { active ->
                                if (ledger.profiles[active.profileUuid]?.matching(active)?.phase != AlarmPhase.RINGING) {
                                    removeSession(active)
                                }
                            }
                        }
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                AlarmRuntime.logFailure("ring start", failure)
                if (claimed != null) recordFailure(AlarmRuntime.get(applicationContext), ref)
            } finally {
                pendingStarts--
                if (pendingStarts == 0 && sessions.isEmpty()) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** 准备完成和焦点恢复都重新验证真实课次，播放器回调不直接启动音轨。 */
    private fun requestGuardedPlayback() {
        if (!sound.readyForPlayback) return
        if (playbackCheck?.isActive == true) {
            playbackQueued = true
            return
        }
        playbackCheck = work.launch {
            try {
                val host = application as? SmartAlarmHost ?: return@launch
                val runtime = withContext(Dispatchers.IO) { AlarmRuntime.get(applicationContext) }
                playCurrentSession(host, runtime)
            } finally {
                val queued = playbackQueued
                playbackQueued = false
                playbackCheck = null
                if (queued && work.isActive) requestGuardedPlayback()
            }
        }
    }

    private suspend fun playCurrentSession(host: SmartAlarmHost, runtime: AlarmRuntime) {
        for (ref in sessions.keys.toList()) {
            if (!sound.readyForPlayback) return
            val scope = runtime.ringingScope(ref, Instant.now())
            if (scope == null) {
                removeSession(ref)
                continue
            }
            try {
                var started = false
                val proof = withTimeoutOrNull(2_500) {
                    verifyThenStartAlarm(host, scope, ref.date, { runtime.hasEvidence(ref, it) }) {
                        if (ref in sessions && work.isActive) {
                            started = runtime.startWhileRinging(ref, Instant.now(), sound::startIfReady)
                        }
                    }
                }
                if (started || !sound.readyForPlayback) return
                if (proof == null) {
                    withContext(Dispatchers.IO) {
                        if (runtime.rejectUnverified(ref, Instant.now(), claimed = true)) {
                            requestPlaybackReconciliation(host, scope)
                        }
                    }
                    removeSession(ref)
                } else if (runtime.ringingScope(ref, Instant.now()) == null) {
                    removeSession(ref)
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                AlarmRuntime.logFailure("play current alarm", failure)
                recordFailure(runtime, ref)
                removeSession(ref)
                requestPlaybackReconciliation(host, scope)
            }
        }
    }

    private suspend fun requestPlaybackReconciliation(host: SmartAlarmHost, scope: ScheduleScope) {
        try {
            withContext(Dispatchers.IO) { withTimeoutOrNull(600) { host.requestAlarmReconciliation(scope) } }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            AlarmRuntime.logFailure("playback reconciliation", failure)
        }
    }

    private fun publishRingingSession(runtime: AlarmRuntime, ref: AlarmRef, detail: AlarmDay) {
        if (!work.isActive || runtime.state.value.profiles[ref.profileUuid]?.matching(ref)?.phase != AlarmPhase.RINGING) return
        if (!readAlarmPermissions(this).canArm) return
        ensureAlarmChannel(this)
        val id = nextNotificationId++
        val message = ringingNotification(ref, detail, fullScreen = sessions.isEmpty())
        if (foregroundId == null) enterForeground(id, message) else postNotification(id, message)
        val timeout = work.launch {
            delay(RING_WINDOW.toMillis())
            try {
                withContext(Dispatchers.IO) { runtime.stop(ref, snooze = false, now = Instant.now()) }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                AlarmRuntime.logFailure("ring timeout", failure)
            } finally {
                removeSession(ref)
            }
        }
        sessions[ref] = Session(id, timeout)
    }

    private suspend fun recordFailure(runtime: AlarmRuntime, ref: AlarmRef) {
        try {
            if (withContext(Dispatchers.IO) { runtime.failDelivery(ref, Instant.now()) }) {
                showAlarmDeliveryFailure(this, ref)
            }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            AlarmRuntime.logFailure("visible ringing failure", failure)
        }
    }

    /** 精确权限关闭通常由系统结束进程。进程仍存活时，权限失效后主动终止声音。 */
    private fun monitorPermissions(runtime: AlarmRuntime) {
        if (permissionCheck?.isActive == true) return
        permissionCheck = work.launch {
            while (sessions.isNotEmpty()) {
                delay(1_000)
                if (!readAlarmPermissions(this@AlarmRingingService).canArm) {
                    sound.stop()
                    pendingStarts++
                    try {
                        sessions.keys.toList().forEach { ref ->
                            recordFailure(runtime, ref)
                            removeSession(ref)
                        }
                    } finally {
                        pendingStarts--
                        if (pendingStarts == 0 && sessions.isEmpty()) stopSelf()
                    }
                    break
                }
            }
        }
    }

    private fun removeSession(ref: AlarmRef) {
        val previous = sessions.remove(ref) ?: return
        previous.timeout.cancel()
        if (foregroundId == previous.id) {
            val next = sessions.entries.firstOrNull()
            if (next == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundId = null
            } else {
                try {
                    enterForeground(next.value.id, ringingNotification(next.key, null, fullScreen = false))
                } catch (failure: Exception) {
                    AlarmRuntime.logFailure("foreground notification", failure)
                    // 无法维持可见的停止入口时，立即停止所有音频。
                    sessions.values.forEach { session ->
                        session.timeout.cancel()
                        notifications.cancel(session.id)
                    }
                    sessions.clear()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    foregroundId = null
                }
            }
        }
        notifications.cancel(previous.id)
        if (sessions.isEmpty()) {
            sound.stop()
            if (pendingStarts == 0) stopSelf()
        }
    }

    private fun enterForeground(id: Int, message: Notification) {
        check(readAlarmPermissions(this).canArm)
        when {
            Build.VERSION.SDK_INT >= 34 -> {
                check(checkSelfPermission(android.Manifest.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)
                startForeground(id, message, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            }
            Build.VERSION.SDK_INT >= 29 -> startForeground(id, message, ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE)
            else -> startForeground(id, message)
        }
        foregroundId = id
    }

    @android.annotation.SuppressLint("MissingPermission") // 包括权限、应用级开关和通知渠道守卫。
    private fun postNotification(id: Int, message: Notification) {
        check(readAlarmPermissions(this).notifications)
        notifications.notify(id, message)
    }

    private fun ringingNotification(ref: AlarmRef, detail: AlarmDay?, fullScreen: Boolean): Notification {
        val show = PendingIntent.getActivity(this, 0, alarmShowIntent(this, ref), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_smart_alarm)
            .setContentTitle(getString(R.string.smart_alarm_title))
            .setContentText(detail?.target?.title ?: getString(R.string.smart_alarm_ringing))
            .setContentIntent(show)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(action(ref, ALARM_DISMISS, R.string.smart_alarm_dismiss))
            .addAction(action(ref, ALARM_SNOOZE, R.string.smart_alarm_snooze))
        if (fullScreen && readAlarmPermissions(this).fullScreen) builder.setFullScreenIntent(show, true)
        return builder.build()
    }

    private fun action(ref: AlarmRef, verb: String, title: Int): Notification.Action {
        val pending = PendingIntent.getBroadcast(this, 0, alarmActionIntent(this, ref, verb), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null as android.graphics.drawable.Icon?, getString(title), pending).build()
    }

    override fun onDestroy() {
        work.cancel()
        sound.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        sessions.values.forEach { notifications.cancel(it.id) }
        super.onDestroy()
    }

    private data class Session(val id: Int, val timeout: Job)
}

/** 使用系统闹钟声音和闹钟音频属性。应用音量及系统 DND 由平台保持。 */
private class AlarmSound(private val context: Context, private val onReadyToPlay: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private var player: MediaPlayer? = null
    private var prepared = false
    private var focused = false
    private var playing = false
    val readyForPlayback: Boolean get() = player != null && prepared && focused && !playing
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener({ change ->
            focused = change == AudioManager.AUDIOFOCUS_GAIN
            if (focused) {
                if (readyForPlayback) onReadyToPlay()
            } else if (playing) {
                player?.pause()
                playing = false
            }
        }, Handler(Looper.getMainLooper())).build()

    fun prepare() {
        if (player != null) return
        try {
            val focus = audio.requestAudioFocus(focusRequest)
            if (focus == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return
            focused = focus == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            val ringtone = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(attributes)
            media.setDataSource(context, ringtone)
            media.isLooping = true
            media.setOnPreparedListener {
                if (player === it) {
                    prepared = true
                    if (readyForPlayback) onReadyToPlay()
                }
            }
            media.setOnErrorListener { failed, _, _ ->
                if (player === failed) stop()
                true
            }
            media.prepareAsync()
        } catch (failure: Exception) {
            AlarmRuntime.logFailure("alarm audio", failure)
            stop()
        }
    }

    fun startIfReady(): Boolean {
        if (!readyForPlayback) return false
        requireNotNull(player).start()
        playing = true
        return true
    }

    fun stop() {
        val current = player
        player = null
        prepared = false
        focused = false
        playing = false
        current?.release()
        audio.abandonAudioFocusRequest(focusRequest)
    }
}
