package com.dawncourse.feature.transfer.transport.nfc

import android.app.KeyguardManager
import android.content.Context
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.MainThread

/** 服务和传输页共用主线程。系统静态注册 AID，只有前台页面授权的租约能提供包。 */
internal object DawnNfcRoute {
    var offer: NfcOffer? = null
        private set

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
    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val offer = DawnNfcRoute.offer ?: return NfcApdu.status(NfcApdu.UNAVAILABLE)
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
