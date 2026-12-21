package com.dawncourse.feature.transfer.transport.nfc

import android.app.KeyguardManager
import android.content.Context
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.MainThread

/** 服务和传输页共用主线程。同一进程只允许一个前台控制器占用 NFC。 */
internal object DawnNfcRoute {
    private var owner: NfcTransferController? = null
    val occupied: Boolean get() = owner != null

    var offer: NfcOffer? = null
        private set

    @MainThread
    fun claimActivation(controller: NfcTransferController): Boolean {
        if (occupied) return false
        owner = controller
        return true
    }

    @MainThread
    fun releaseActivation(controller: NfcTransferController) {
        if (owner === controller) owner = null
    }

    @MainThread
    fun claim(candidate: NfcOffer): Boolean {
        if (offer != null) return false
        offer = candidate
        return true
    }

    @MainThread
    fun release(candidate: NfcOffer): Boolean {
        if (offer !== candidate) return false
        offer = null
        candidate.close()
        return true
    }
}

/** 由 NFC 系统绑定的非支付 HCE 入口。后台、锁屏和过期时拒绝提供传输数据。 */
class DawnNfcService : HostApduService() {
    private val main = Handler(Looper.getMainLooper())

    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val offer = DawnNfcRoute.offer
        if (offer == null) {
            if (NfcType4.selectsApplication(commandApdu)) {
                // 残留路由先拒绝本次 APDU，再查询并恢复系统注册，避免阻塞射频回复。
                main.post { recoverDawnNfcCandidateAids(applicationContext) }
            }
            return NfcApdu.status(NfcApdu.UNAVAILABLE)
        }
        if (!isNfcScreenReady()) {
            offer.close()
            return NfcApdu.status(NfcApdu.UNAVAILABLE)
        }
        return offer.process(commandApdu, SystemClock.elapsedRealtime())
    }

    override fun onDeactivated(reason: Int) {
        DawnNfcRoute.offer?.deselect()
    }
}

internal fun Context.isNfcScreenReady(): Boolean =
    getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
