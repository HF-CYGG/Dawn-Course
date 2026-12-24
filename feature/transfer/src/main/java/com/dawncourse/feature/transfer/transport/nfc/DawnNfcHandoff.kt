package com.dawncourse.feature.transfer.transport.nfc

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationStartInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PermissionInfo
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.core.content.IntentCompat
import com.dawncourse.feature.transfer.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val NFC_DISPATCH_PERMISSION = "android.permission.DISPATCH_NFC_MESSAGE"
internal const val NFC_ACTIVATION_MILLIS = 120_000L
private const val ARRIVAL_MILLIS = 30_000L
private const val INITIAL_TAG_MILLIS = 4_000L

/** 进程内一次性交接对象。系统标签不会进入导航参数或已保存状态。 */
class DawnNfcArrival internal constructor(
    internal val sessionId: ByteArray,
    internal val issuedAt: Long,
    internal var initialTag: Tag?,
)

/** 调试系统入口向 App 导航发布请求，收件页进入前台后领取。所有操作在主线程执行。 */
@MainThread
object DawnNfcHandoff {
    private val pending = MutableStateFlow<DawnNfcArrival?>(null)
    val arrivals = pending.asStateFlow()
    private val gate = NfcArrivalGate()
    private val main = Handler(Looper.getMainLooper())

    internal fun publish(sessionId: ByteArray, tag: Tag): DawnNfcArrival? {
        if (DawnNfcRoute.occupied) return null
        val now = SystemClock.elapsedRealtime()
        // 计时回调可能在休眠期间延后，新碰触仍可替换实际已经过期的请求。
        pending.value?.takeIf { now - it.issuedAt >= ARRIVAL_MILLIS }?.let(::discard)
        val arrival = DawnNfcArrival(sessionId, now, tag)
        if (!gate.offer(arrival, sessionId, now)) return null
        pending.value = arrival
        main.postDelayed({ arrival.initialTag = null }, INITIAL_TAG_MILLIS)
        main.postDelayed({ discard(arrival) }, ARRIVAL_MILLIS)
        return arrival
    }

    internal fun take(arrival: DawnNfcArrival): Boolean {
        if (DawnNfcRoute.occupied) {
            discard(arrival)
            return false
        }
        val now = SystemClock.elapsedRealtime()
        val result = gate.take(arrival, now)
        if (result == NfcArrivalClaim.MISSING) return false
        pending.value = null
        if (now - arrival.issuedAt >= INITIAL_TAG_MILLIS) arrival.initialTag = null
        return result == NfcArrivalClaim.ACCEPTED
    }

    /** 导航忙碌或无法接纳时释放此请求，重复或迟到的调用不会影响其他请求。 */
    fun discard(arrival: DawnNfcArrival) {
        if (!gate.discard(arrival)) return
        arrival.initialTag = null
        pending.value = null
    }
}

/** 领取只对同一个仍在队列中的对象生效。 */
internal enum class NfcArrivalClaim {
    /** 该对象已释放或已由新请求替换。 */
    MISSING,

    /** 等待导航超时，释放请求以允许发送会话重碰。 */
    EXPIRED,

    /** 收件页已领取，发送会话在有效期内进入去重记录。 */
    ACCEPTED,
}

/** 单一待交接请求。拒绝或过期只释放队列，只有收件页实际领取才消耗发送会话。 */
internal class NfcArrivalGate {
    private data class Pending(val ticket: Any, val sessionId: ByteArray, val issuedAt: Long)

    private var pending: Pending? = null
    private val recent = mutableListOf<Pair<ByteArray, Long>>()

    fun offer(ticket: Any, sessionId: ByteArray, now: Long): Boolean {
        if (pending != null) return false
        recent.removeAll { (_, until) -> now >= until }
        if (recent.size >= 32 || recent.any { (id, _) -> id.contentEquals(sessionId) }) return false
        pending = Pending(ticket, sessionId.copyOf(), now)
        return true
    }

    fun take(ticket: Any, now: Long): NfcArrivalClaim {
        val candidate = release(ticket) ?: return NfcArrivalClaim.MISSING
        if (now - candidate.issuedAt >= ARRIVAL_MILLIS) return NfcArrivalClaim.EXPIRED
        recent.add(candidate.sessionId to candidate.issuedAt + NFC_ACTIVATION_MILLIS)
        return NfcArrivalClaim.ACCEPTED
    }

    fun discard(ticket: Any): Boolean = release(ticket) != null

    private fun release(ticket: Any): Pending? {
        val candidate = pending ?: return null
        if (candidate.ticket !== ticket) return null
        pending = null
        return candidate
    }
}

/** 仅调试 Manifest 注册。系统到此处只交接 NFC 标签，课程包仍由前台收件页读取。 */
class DawnNfcDispatchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (Build.VERSION.SDK_INT < 36 || savedInstanceState != null ||
                !resources.getBoolean(R.bool.transfer_nfc_desktop_candidate) || !hasProtectedDispatch() ||
                !isNfcScreenReady() || !canOpenAfterProcessStart()
            ) return
            val adapter = getSystemService(NfcManager::class.java)?.defaultAdapter ?: return
            if (!adapter.isEnabled || !runCatching { adapter.isTagIntentAllowed }.getOrDefault(false)) return
            val incoming = intent ?: return
            if (incoming.action != NfcAdapter.ACTION_NDEF_DISCOVERED ||
                incoming.type != NfcDiscoveryMarker.MIME || incoming.data != null
            ) return
            val (sessionId, tag) = runCatching { readMarker(incoming) }.getOrNull() ?: return
            val launcher = packageManager.getLaunchIntentForPackage(packageName) ?: return
            val arrival = DawnNfcHandoff.publish(sessionId, tag) ?: return
            if (runCatching { startActivity(launcher) }.isFailure) DawnNfcHandoff.discard(arrival)
        } finally {
            finish()
        }
    }

    private fun readMarker(incoming: Intent): Pair<ByteArray, Tag>? {
        val message = IntentCompat.getParcelableArrayExtra(
            incoming, NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java,
        )?.singleOrNull() as? NdefMessage ?: return null
        val record = message.records.singleOrNull() ?: return null
        val sessionId = NfcDiscoveryMarker.parse(record.tnf, record.type, record.id, record.payload) ?: return null
        val tag = IntentCompat.getParcelableExtra(incoming, NfcAdapter.EXTRA_TAG, Tag::class.java) ?: return null
        if (IsoDep.get(tag) == null) return null
        return sessionId to tag
    }
}

@RequiresApi(36)
private fun Context.canOpenAfterProcessStart(): Boolean = runCatching {
    // API 36 的分发不能当作强停证明。冷启动若源自强停，只接受用户已从桌面启动的进程。
    val info = getSystemService(ActivityManager::class.java)?.getHistoricalProcessStartReasons(0)
        ?.firstOrNull { it.pid == Process.myPid() } ?: return@runCatching false
    !info.wasForceStopped() || info.reason == ApplicationStartInfo.START_REASON_LAUNCHER
}.getOrDefault(false)

@Suppress("DEPRECATION")
private fun Context.hasProtectedDispatch(): Boolean = runCatching {
    // 旧版厂商系统缺少此权限或声明不同就关闭候选，权限的调用方验证始终由系统执行。
    val permission = packageManager.getPermissionInfo(NFC_DISPATCH_PERMISSION, 0)
    permission.packageName == "android" &&
        (permission.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE) == PermissionInfo.PROTECTION_SIGNATURE
}.getOrDefault(false)
