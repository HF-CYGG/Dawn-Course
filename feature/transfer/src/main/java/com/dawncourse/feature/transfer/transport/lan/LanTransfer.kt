package com.dawncourse.feature.transfer.transport.lan

import android.content.Context
import android.os.SystemClock
import androidx.annotation.MainThread
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferReceiptSink
import com.dawncourse.feature.transfer.TransferReceiptStage
import com.dawncourse.feature.transfer.TransferTransportSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PAIRING_MILLIS = 90_000L
private const val HANDSHAKE_MILLIS = 5_000L
private const val PAYLOAD_MILLIS = 40_000L
private const val CONCURRENT_CLIENTS = 3
private const val MAX_CLIENT_ATTEMPTS = 24

internal sealed interface LanStatus {
    data object Starting : LanStatus
    class Pairing(val text: String) : LanStatus
    data object Connecting : LanStatus
    data class Moving(val progress: Float) : LanStatus
    data class Receipt(val stage: TransferReceiptStage?, val ended: Boolean = false) : LanStatus
    data class Failed(val reason: LanFailure) : LanStatus
}

internal class LanProgressState {
    private val mutable = MutableStateFlow<LanStatus>(LanStatus.Starting)
    val status = mutable.asStateFlow()

    fun update(status: LanStatus) { mutable.value = status }
}

internal suspend fun sendLan(context: Context, payload: TransferPayload, status: (LanStatus) -> Unit) {
    if (payload.size !in 1..TransferPayload.MAX_BYTES) throw LanException(LanFailure.INVALID_PACKAGE)
    withContext(Dispatchers.IO) {
        withLanLinks(context) { links ->
            val link = links.current().firstOrNull() ?: throw LanException(LanFailure.NO_LINK)
            val random = SecureRandom()
            val tls = LanTlsIdentity(random, link.address)
            val bytes = payload.copyBytes()
            try {
                val digest = LanWire.sha256(bytes)
                ServerSocket().use { server ->
                    server.bind(InetSocketAddress(link.address, 0), CONCURRENT_CLIENTS)
                    server.soTimeout = 500
                    val pairing = LanPairing.create(link.address, server.localPort, tls.fingerprint, random)
                    try {
                        serveLan(context, server, tls, bytes, digest, links, link, pairing, status)
                    } finally {
                        pairing.erase()
                    }
                }
            } finally {
                bytes.fill(0)
            }
        }
    }
}

private suspend fun serveLan(
    context: Context,
    server: ServerSocket,
    tls: LanTlsIdentity,
    bytes: ByteArray,
    digest: ByteArray,
    links: LanLinks,
    link: LanLink,
    pairing: LanPairing,
    status: (LanStatus) -> Unit,
) = coroutineScope {
    val admission = LanAdmission()
    val clients = ConcurrentHashMap.newKeySet<Socket>()
    val slots = Semaphore(CONCURRENT_CLIENTS)
    val workers = mutableListOf<Job>()
    val expiresAt = SystemClock.elapsedRealtime() + PAIRING_MILLIS
    val timeout = launch {
        delay(PAIRING_MILLIS)
        if (admission.expire()) {
            server.abort()
            clients.forEach { it.abort() }
        }
    }
    var attempts = 0
    status(LanStatus.Pairing(pairing.encode()))
    try {
        advertiseLan(context, link, pairing).use {
            while (admission.isOpen && attempts < MAX_CLIENT_ATTEMPTS) {
                currentCoroutineContext().ensureActive()
                val raw = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    if (link !in links.current()) throw LanException(LanFailure.NO_LINK)
                    continue
                } catch (failure: IOException) {
                    if (!admission.isOpen) break
                    throw failure
                }
                if (!link.admits(raw.inetAddress) || !slots.tryAcquire()) {
                    raw.abort()
                    continue
                }
                attempts += 1
                clients.add(raw)
                workers += launch {
                    try {
                        if (admission.isOpen && link in links.current()) {
                            serveLanClient(raw, tls, pairing, bytes, digest, status) {
                                val claimed = SystemClock.elapsedRealtime() < expiresAt && admission.claim()
                                if (claimed) {
                                    server.abort()
                                    clients.filter { it !== raw }.forEach { it.abort() }
                                }
                                claimed
                            }
                        }
                    } finally {
                        raw.abort()
                        clients.remove(raw)
                        slots.release()
                    }
                }
            }
            server.abort()
        }
        workers.forEach { it.join() }
        if (admission.expire() || admission.isExpired) {
            status(LanStatus.Failed(LanFailure.EXPIRED))
        }
    } finally {
        timeout.cancel()
        server.abort()
        clients.forEach { it.abort() }
    }
}

private suspend fun serveLanClient(
    raw: Socket,
    identity: LanTlsIdentity,
    pairing: LanPairing,
    bytes: ByteArray,
    digest: ByteArray,
    status: (LanStatus) -> Unit,
    claim: () -> Boolean,
) {
    var tls: SSLSocket? = null
    var claimed = false
    var waitingForReceipt = false
    var lastStage: TransferReceiptStage? = null
    try {
        val socket = lanTlsSocket(identity.context, raw, client = false).also { tls = it }
        val authorized = withLanDeadline(raw, HANDSHAKE_MILLIS) {
            socket.startHandshake()
            LanWire.isAuthorized(DataInputStream(socket.inputStream), pairing.token)
        }
        if (!authorized || !claim()) return
        claimed = true
        status(LanStatus.Moving(0f))
        val output = DataOutputStream(socket.outputStream)
        withLanDeadline(raw, PAYLOAD_MILLIS) {
            LanWire.acknowledge(output)
            LanWire.send(output, bytes, digest) { status(LanStatus.Moving(it)) }
        }
        waitingForReceipt = true
        status(LanStatus.Receipt(null))
        val input = DataInputStream(socket.inputStream)
        withLanDeadline(raw, TransferTransportSession.RECEIPT_TIMEOUT_MILLIS + HANDSHAKE_MILLIS) {
            while (true) {
                val stage = LanWire.readStage(input, lastStage) ?: break
                lastStage = stage
                status(LanStatus.Receipt(stage))
                if (LanWire.terminal(stage)) break
            }
        }
    } catch (_: IOException) {
        if (claimed && !waitingForReceipt) status(LanStatus.Failed(LanFailure.CONNECTION))
    } finally {
        if (waitingForReceipt) status(LanStatus.Receipt(lastStage, ended = true))
        raw.abort()
        tls?.abort()
    }
}

@MainThread
internal suspend fun receiveLan(
    context: Context,
    text: String,
    session: TransferTransportSession,
    status: (LanStatus) -> Unit,
) {
    val pairing = LanPairing.parse(text)
    try {
        withLanLinks(context) { linkSource ->
            val links = withContext(Dispatchers.IO) { linkSource.current() }
            if (links.isEmpty()) throw LanException(LanFailure.NO_LINK)
            if (links.none { it.admits(pairing.address) }) throw LanException(LanFailure.WRONG_NETWORK)
            val discovered = discoverLan(context, pairing, links)
            val candidates = listOfNotNull(discovered, pairing.address).distinct()
            var connectionFailure: IOException? = null
            for (address in candidates) {
                val link = links.filter { it.admits(address) }.maxByOrNull { it.prefix } ?: continue
                val raw = Socket(Proxy.NO_PROXY)
                var tls: SSLSocket? = null
                var bytes: ByteArray? = null
                var transferred = false
                try {
                    try {
                        withLanDeadline(raw, HANDSHAKE_MILLIS) {
                            if (link !in linkSource.current()) throw LanException(LanFailure.NO_LINK)
                            link.connect(raw, address, pairing.port)
                            val socket = lanTlsSocket(pinnedLanContext(pairing.pin), raw, client = true)
                            tls = socket
                            socket.startHandshake()
                        }
                    } catch (failure: IOException) {
                        // 只有认证请求发送之前允许换地址，避免同一次配对被重复投递。
                        if (connectionFailure !is SSLException) connectionFailure = failure
                        continue
                    }
                    val connection = checkNotNull(tls)
                    val output = DataOutputStream(connection.outputStream)
                    val input = DataInputStream(connection.inputStream)
                    withLanDeadline(raw, HANDSHAKE_MILLIS) {
                        LanWire.request(output, pairing.token)
                        LanWire.requireAcknowledgement(input)
                    }
                    withLanDeadline(raw, PAYLOAD_MILLIS) {
                        bytes = LanWire.receive(input, TransferPayload.MAX_BYTES) { status(LanStatus.Moving(it)) }
                    }
                    val receipt = LanReceipt(raw, connection, output)
                    try {
                        if (!session.submitReceivedPackage(checkNotNull(bytes), receipt)) throw LanException(LanFailure.BUSY)
                        transferred = true
                    } finally {
                        if (!transferred) receipt.close()
                    }
                    return@withLanLinks
                } finally {
                    bytes?.fill(0)
                    if (!transferred) withContext(NonCancellable + Dispatchers.IO) {
                        raw.abort()
                        tls?.abort()
                    }
                }
            }
            throw connectionFailure ?: LanException(LanFailure.WRONG_NETWORK)
        }
    } finally {
        pairing.erase()
    }
}

/** 回执不能向返回后的组合写状态。路由关闭时立即关闭连接，后台只写有限的实际事件。 */
private class LanReceipt(raw: Socket, socket: SSLSocket, output: DataOutputStream) : TransferReceiptSink {
    private val connection = raw
    private val stages = Channel<TransferReceiptStage>(capacity = 4)
    private val worker = CoroutineScope(Dispatchers.IO).launch {
        try {
            withLanDeadline(raw, TransferTransportSession.RECEIPT_TIMEOUT_MILLIS) {
                for (stage in stages) {
                    LanWire.writeStage(output, stage)
                    if (LanWire.terminal(stage)) break
                }
            }
        } catch (_: IOException) {
            // 回执连接中断不会影响本地预览和导入。
        } finally {
            stages.cancel()
            raw.abort()
            socket.abort()
        }
    }

    override fun onStage(stage: TransferReceiptStage) { stages.trySend(stage) }

    override fun close() {
        connection.abort()
        stages.cancel()
        worker.cancel()
    }
}

/** Socket 读写本身不会随协程取消。独立协程在截止或取消时主动关闭底层连接。 */
internal suspend fun <T : Any> withLanDeadline(raw: Socket, millis: Long, operation: suspend () -> T): T =
    withTimeoutOrNull(millis) {
        coroutineScope {
            val finished = AtomicBoolean()
            val abort = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.get()) raw.abort()
                }
            }
            try {
                withContext(Dispatchers.IO) { operation() }.also { finished.set(true) }
            } finally {
                abort.cancel()
            }
        }
    } ?: throw LanException(LanFailure.CONNECTION)

private fun AutoCloseable.abort() { runCatching { close() } }

internal suspend fun runLan(status: (LanStatus) -> Unit, operation: suspend () -> Unit) {
    try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: LanException) {
        status(LanStatus.Failed(failure.failure))
    } catch (_: SecurityException) {
        status(LanStatus.Failed(LanFailure.PERMISSION))
    } catch (_: SSLException) {
        status(LanStatus.Failed(LanFailure.IDENTITY))
    } catch (_: IOException) {
        status(LanStatus.Failed(LanFailure.CONNECTION))
    } catch (_: GeneralSecurityException) {
        status(LanStatus.Failed(LanFailure.IDENTITY))
    }
}
