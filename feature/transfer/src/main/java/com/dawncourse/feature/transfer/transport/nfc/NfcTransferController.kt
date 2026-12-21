package com.dawncourse.feature.transfer.transport.nfc

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferTransportSession
import java.io.IOException
import java.security.SecureRandom
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 与传输页的可操作状态对应，读取进度与提示文字分别渲染。 */
internal enum class NfcPhase {
    IDLE, UNSUPPORTED, DISABLED, LOCKED, PREPARING, WAITING_SEND, WAITING_RECEIVE,
    READING, INTERRUPTED, OTHER_TAG, INVALID, FAILED, EXPIRED, RECEIVED,
}

internal data class NfcStatus(
    val phase: NfcPhase,
    val active: Boolean = false,
    val received: Int = 0,
    val total: Int = 0,
)

/** 通道只在当前目的地前台有效。主线程持有系统路由，单个 IO 协程读卡。 */
@MainThread
internal class NfcTransferController(
    private val activity: Activity?,
    private val lifecycle: Lifecycle,
    private val session: TransferTransportSession,
    private val scope: CoroutineScope,
) {
    private val adapter = activity?.getSystemService(NfcManager::class.java)?.defaultAdapter
    private val sending = session.outgoing != null
    private val mutableStatus = MutableStateFlow(NfcStatus(blocker() ?: NfcPhase.IDLE))
    val status = mutableStatus.asStateFlow()
    private var active: Activation? = null

    private sealed class Activation(val deadline: Long) {
        var timer: Job? = null
        @Volatile var closed = false

        class Send(deadline: Long) : Activation(deadline) {
            var prepare: Job? = null
            var offer: NfcOffer? = null
            var cardEmulation: CardEmulation? = null
            var candidateAids: NfcCandidateAidRegistration? = null
        }

        class Receive(deadline: Long, val expectedSession: ByteArray?) : Activation(deadline) {
            val download = NfcDownload(TransferPayload.MAX_BYTES)
            var readerEnabled = false
            var link: IsoDep? = null
            var worker: Job? = null
        }
    }

    fun refresh() {
        val reason = blocker()
        if (reason != null) {
            finish(reason)
        } else {
            when (mutableStatus.value.phase) {
                NfcPhase.UNSUPPORTED, NfcPhase.DISABLED, NfcPhase.LOCKED -> publish(NfcPhase.IDLE)
                else -> Unit
            }
        }
    }

    fun start() = startWithTag(null, null)

    fun startRequested(arrival: DawnNfcArrival?) {
        if (sending || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (arrival != null && DawnNfcHandoff.take(arrival)) {
            val tag = arrival.initialTag
            arrival.initialTag = null
            startWithTag(tag, arrival)
        } else if (session.takeReceiveStartRequest()) {
            start()
        }
    }

    private fun startWithTag(tag: Tag?, arrival: DawnNfcArrival?) {
        if (active != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val reason = blocker()
        if (reason != null) {
            publish(reason)
            return
        }
        val device = activity ?: return
        val nfc = adapter ?: return
        val now = SystemClock.elapsedRealtime()
        val deadline = (arrival?.issuedAt ?: now) + NFC_ACTIVATION_MILLIS
        val payload = session.outgoing
        if (!DawnNfcRoute.claimActivation(this)) {
            publish(NfcPhase.FAILED)
            return
        }
        val run = if (payload != null) Activation.Send(deadline) else Activation.Receive(deadline, arrival?.sessionId)
        active = run
        run.timer = scope.launch {
            delay(deadline - now)
            if (active === run) {
                finish(if (mutableStatus.value.phase == NfcPhase.RECEIVED) NfcPhase.RECEIVED else NfcPhase.EXPIRED)
            }
        }
        if (run is Activation.Send && payload != null) {
            prepareSend(run, device, nfc, payload)
        } else if (run is Activation.Receive) {
            if (tag != null) {
                // 先使用系统交付的连接。切换 reader mode 会重新配置轮询，可能丢失该 Tag。
                publish(NfcPhase.WAITING_RECEIVE)
                onTag(run, tag)
            } else {
                startReader(run, if (arrival != null) NfcPhase.INTERRUPTED else NfcPhase.WAITING_RECEIVE)
            }
        }
    }

    fun stop() {
        finish(blocker() ?: NfcPhase.IDLE)
    }

    fun close() {
        release()
    }

    private fun blocker(): NfcPhase? {
        val device = activity ?: return NfcPhase.UNSUPPORTED
        val nfc = adapter ?: return NfcPhase.UNSUPPORTED
        val features = device.packageManager
        return when {
            !features.hasSystemFeature(PackageManager.FEATURE_NFC) ||
                (sending && !features.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) ->
                NfcPhase.UNSUPPORTED
            !nfc.isEnabled -> NfcPhase.DISABLED
            !device.isNfcScreenReady() -> NfcPhase.LOCKED
            else -> null
        }
    }

    private fun prepareSend(run: Activation.Send, device: Activity, nfc: NfcAdapter, payload: TransferPayload) {
        if (payload.size !in 1..TransferPayload.MAX_BYTES) {
            finish(NfcPhase.INVALID)
            return
        }
        publish(NfcPhase.PREPARING)
        run.prepare = scope.launch(Dispatchers.IO) {
            val bytes = payload.copyBytes()
            var adopted = false
            var prepared: NfcOffer? = null
            try {
                val id = ByteArray(NfcApdu.SESSION_SIZE).also(SecureRandom()::nextBytes)
                val offer = NfcOffer(bytes, id, run.deadline) {
                    if (active === run) publish(NfcPhase.RECEIVED)
                }
                prepared = offer
                withContext(Dispatchers.Main.immediate) {
                    if (active !== run) return@withContext
                    if (!canUse(run)) {
                        finish(blocker() ?: NfcPhase.EXPIRED)
                        return@withContext
                    }
                    val emulation = runCatching { CardEmulation.getInstance(nfc) }.getOrNull()
                    if (emulation == null || !DawnNfcRoute.claim(offer)) {
                        finish(NfcPhase.FAILED)
                        return@withContext
                    }
                    run.offer = offer
                    run.cardEmulation = emulation
                    adopted = true
                    val component = ComponentName(device, DawnNfcService::class.java)
                    val candidateAids = if (device.resources.getBoolean(R.bool.transfer_nfc_desktop_candidate)) {
                        emulation.dawnCandidateAids(device)
                    } else null
                    run.candidateAids = candidateAids
                    var discoveryRegistered = candidateAids?.tryRegister() == true
                    var preferred = runCatching { emulation.setPreferredService(device, component) }.getOrDefault(false)
                    if (!preferred && discoveryRegistered) {
                        // 标准 AID 参与冲突判定，系统拒绝优先选择时先恢复私有静态路由。
                        discoveryRegistered = false
                        if (candidateAids?.reclaim() == NfcCandidateAidRegistration.Reclaim.CLEAR) {
                            preferred = runCatching { emulation.setPreferredService(device, component) }.getOrDefault(false)
                        }
                    }
                    if (preferred) {
                        if (discoveryRegistered) offer.enableDiscovery()
                        publish(NfcPhase.WAITING_SEND)
                    } else {
                        finish(NfcPhase.FAILED)
                    }
                }
            } finally {
                if (!adopted) {
                    prepared?.close()
                    bytes.fill(0)
                }
            }
        }
    }

    private fun startReader(run: Activation.Receive, phase: NfcPhase) {
        val device = activity ?: return
        val nfc = adapter ?: return
        val enabled = runCatching {
            nfc.enableReaderMode(
                device,
                { tag -> scope.launch { onTag(run, tag) } },
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null,
            )
        }.isSuccess
        if (enabled) {
            run.readerEnabled = true
            publish(phase, run.download.offset, run.download.total)
        } else {
            finish(NfcPhase.FAILED)
        }
    }

    private fun onTag(run: Activation.Receive, tag: Tag) {
        if (!canUse(run) || run.worker != null) return
        val link = IsoDep.get(tag)
        if (link == null) {
            waitForAnotherTag(run, NfcPhase.OTHER_TAG)
            return
        }
        run.link = link
        run.worker = scope.launch(Dispatchers.IO) { readTag(run, link) }
    }

    private suspend fun readTag(run: Activation.Receive, link: IsoDep) {
        var bytes: ByteArray? = null
        var failure = NfcPhase.FAILED
        try {
            try {
                ensureLinkActive(run)
                link.connect()
                link.timeout = 2_000
                var nextProgress = 0L
                bytes = run.download.read(
                    link.maxTransceiveLength,
                    transceive = { command ->
                        ensureLinkActive(run)
                        link.transceive(command)
                    },
                    expectedSession = run.expectedSession,
                ) { offset, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now >= nextProgress) {
                        nextProgress = now + 150L
                        val progress = NfcStatus(NfcPhase.READING, active = true, received = offset, total = total)
                        // 停止前后可交错，主线程需核对当前租约和碰触。
                        scope.launch {
                            if (canUse(run) && run.link === link) mutableStatus.value = progress
                        }
                    }
                }
            } catch (interrupted: IOException) {
                failure = NfcPhase.INTERRUPTED
            } catch (invalid: NfcFrameException) {
                failure = if (invalid.status == NfcApdu.BAD_AID) NfcPhase.OTHER_TAG else NfcPhase.INVALID
            } catch (_: SecurityException) {
                failure = NfcPhase.INTERRUPTED
            } catch (_: IllegalStateException) {
                failure = NfcPhase.INTERRUPTED
            } finally {
                runCatching { link.close() }
            }
            withContext(Dispatchers.Main.immediate) {
                if (active !== run) return@withContext
                run.link = null
                run.worker = null
                if (!canUse(run)) {
                    finish(blocker() ?: NfcPhase.EXPIRED)
                    return@withContext
                }
                val complete = bytes
                when {
                    complete != null -> {
                        // NFC 链路已释放，共同路由同步接管副本后独立处理解锁与导入。
                        val accepted = session.submitReceivedPackage(complete)
                        finish(if (accepted) NfcPhase.RECEIVED else NfcPhase.FAILED)
                    }
                    failure == NfcPhase.INTERRUPTED || failure == NfcPhase.OTHER_TAG ->
                        waitForAnotherTag(run, failure)
                    else -> finish(failure)
                }
            }
        } finally {
            bytes?.fill(0)
        }
    }

    private fun waitForAnotherTag(run: Activation.Receive, phase: NfcPhase) {
        if (run.readerEnabled) publish(phase, run.download.offset, run.download.total)
        else startReader(run, phase)
    }

    private fun ensureLinkActive(run: Activation.Receive) {
        if (run.closed || SystemClock.elapsedRealtime() >= run.deadline) throw IOException()
    }

    private fun canUse(run: Activation): Boolean =
        active === run && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            SystemClock.elapsedRealtime() < run.deadline && blocker() == null

    private fun publish(phase: NfcPhase, received: Int = 0, total: Int = 0) {
        mutableStatus.value = NfcStatus(phase, active != null, received, total)
    }

    private fun finish(phase: NfcPhase) {
        release()
        publish(phase)
    }

    private fun release() {
        val run = active ?: return
        active = null
        run.closed = true
        run.timer?.cancel()
        when (run) {
            is Activation.Send -> {
                run.prepare?.cancel()
                if (run.offer?.let(DawnNfcRoute::release) == true) {
                    run.candidateAids?.reclaim()
                    runCatching { activity?.let { run.cardEmulation?.unsetPreferredService(it) } }
                }
            }
            is Activation.Receive -> {
                if (run.readerEnabled) runCatching { activity?.let { adapter?.disableReaderMode(it) } }
                val link = run.link
                if (link != null) onIo { runCatching { link.close() } }
                // 清理独立于组合协程的取消，且不得擦除工作协程正在写入的缓冲区。
                val worker = run.worker
                if (worker != null) {
                    worker.invokeOnCompletion { onIo { run.download.clear() } }
                    worker.cancel()
                } else {
                    onIo { run.download.clear() }
                }
            }
        }
        DawnNfcRoute.releaseActivation(this)
    }

    private fun onIo(block: () -> Unit) {
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable(block))
    }
}
