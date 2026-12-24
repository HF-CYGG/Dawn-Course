package com.dawncourse.feature.transfer.transport.lan

import com.dawncourse.feature.transfer.TransferReceiptStage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanTransferTest {
    private val random = SecureRandom()
    private val loopback = address(127, 0, 0, 1)

    @Test fun pairingAcceptsOnlyFixedCanonicalLocalEndpoint() {
        val pairing = LanPairing.create(address(192, 168, 50, 3), 51024, ByteArray(32) { 7 }, random)
        val text = pairing.encode()
        val decoded = LanPairing.parse(text)
        assertEquals(pairing.address, decoded.address)
        assertEquals(pairing.port, decoded.port)
        assertEquals(pairing.serviceName, decoded.serviceName)
        assertArrayEquals(pairing.pin, decoded.pin)
        assertArrayEquals(pairing.token, decoded.token)

        val fields = Base64.getUrlDecoder().decode(text.substringAfter(':'))
        fields[13] = 8
        val publicAddress = "dawn-lan:" + Base64.getUrlEncoder().withoutPadding().encodeToString(fields)
        for (invalid in listOf("dawn-lan:example.org:443", "$text=", text.dropLast(1), publicAddress)) {
            assertEquals(LanFailure.INVALID_PAIRING,
                assertThrows(LanException::class.java) { LanPairing.parse(invalid) }.failure)
        }
    }

    @Test fun localPeerExcludesOtherSubnetsInterfacesAndAddressFamilies() {
        val local = address(192, 168, 50, 63)
        assertTrue(isLanPeer(local, 24, address(192, 168, 50, 2)))
        for (other in listOf(local, address(192, 168, 51, 2), address(192, 168, 50, 0),
            address(192, 168, 50, 255), address(8, 8, 8, 8), loopback, InetAddress.getByAddress(ByteArray(16)))) {
            assertFalse(isLanPeer(local, 24, other))
        }
        assertFalse(isLanPeer(local, 0, address(192, 168, 50, 2)))
    }

    @Test fun rejectsLengthBeforeDigestAndRejectsCorruptionAndTruncation() {
        for (invalid in listOf(Int.MIN_VALUE, 0, 5, Int.MAX_VALUE)) {
            val prefix = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(invalid) }.toByteArray()
            assertEquals(LanFailure.INVALID_PACKAGE, assertThrows(LanException::class.java) {
                LanWire.receive(input(prefix), 4) {}
            }.failure)
        }
        val bytes = byteArrayOf(1, 2, 3, 4)
        val frame = ByteArrayOutputStream().also { LanWire.send(DataOutputStream(it), bytes, LanWire.sha256(bytes)) {} }
            .toByteArray()
        assertArrayEquals(bytes, LanWire.receive(input(frame), bytes.size) {})
        assertThrows(EOFException::class.java) { LanWire.receive(input(frame.copyOf(frame.size - 1)), bytes.size) {} }
        frame[frame.lastIndex] = 9
        assertEquals(LanFailure.INVALID_PACKAGE, assertThrows(LanException::class.java) {
            LanWire.receive(input(frame), bytes.size) {}
        }.failure)
    }

    @Test fun receiptRequiresRealOrderedStagesAndEofDoesNotCreateASuccess() {
        assertNull(LanWire.readStage(input(byteArrayOf()), TransferReceiptStage.VERIFIED))
        assertThrows(LanException::class.java) { LanWire.readStage(input(byteArrayOf(4)), null) }
        assertThrows(LanException::class.java) { LanWire.readStage(input(byteArrayOf(2)), TransferReceiptStage.VERIFIED) }
        assertThrows(LanException::class.java) { LanWire.readStage(input(byteArrayOf(127)), null) }
        assertEquals(TransferReceiptStage.REJECTED, LanWire.readStage(input(byteArrayOf(5)), TransferReceiptStage.RECEIVED))
        val expired = LanAdmission()
        assertTrue(expired.expire())
        assertFalse(expired.claim())
    }

    @Test(timeout = 10_000) fun tls12AndTls13CarryChunkedPayloadAndRouteReceipt() {
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            val identity = LanTlsIdentity(random)
            val token = ByteArray(LanPairing.TOKEN_BYTES).also(random::nextBytes)
            val payload = ByteArray(180_000).also(random::nextBytes)
            val expectedStages = listOf(TransferReceiptStage.RECEIVED, TransferReceiptStage.LOCKED,
                TransferReceiptStage.VERIFIED, TransferReceiptStage.IMPORTED)
            withServer({ server ->
                acceptTls(server, identity, version) { tls ->
                    assertTrue(LanWire.isAuthorized(DataInputStream(tls.inputStream), token))
                    val output = DataOutputStream(tls.outputStream)
                    LanWire.acknowledge(output)
                    LanWire.send(output, payload, LanWire.sha256(payload)) {}
                    val input = DataInputStream(tls.inputStream)
                    var previous: TransferReceiptStage? = null
                    expectedStages.map { LanWire.readStage(input, previous).also { previous = it } }
                }
            }) { port ->
                connectTls(port, identity.fingerprint, version) { tls ->
                    assertEquals(version, tls.session.protocol)
                    val output = DataOutputStream(tls.outputStream)
                    val input = DataInputStream(tls.inputStream)
                    LanWire.request(output, token)
                    LanWire.requireAcknowledgement(input)
                    val progress = mutableListOf<Float>()
                    assertArrayEquals(payload, LanWire.receive(input, payload.size, progress::add))
                    assertTrue(progress.size > 1)
                    assertEquals(1f, progress.last())
                    expectedStages.forEach { LanWire.writeStage(output, it) }
                }
                expectedStages
            }
        }
    }

    @Test(timeout = 10_000) fun wrongFingerprintFailsBeforeTokenIsWritten() {
        val identity = LanTlsIdentity(random)
        val otherIdentity = LanTlsIdentity(random)
        val token = ByteArray(LanPairing.TOKEN_BYTES).also(random::nextBytes)
        withServer({ server ->
            runCatching {
                acceptTls(server, identity, "TLSv1.2") { LanWire.isAuthorized(DataInputStream(it.inputStream), token) }
            }.getOrDefault(false)
        }) { port ->
            assertThrows(SSLException::class.java) {
                connectTls(port, otherIdentity.fingerprint, "TLSv1.2") {
                    LanWire.request(DataOutputStream(it.outputStream), token)
                }
            }
            false
        }
    }

    @Test(timeout = 10_000) fun rejectsBadTokenAndReplayOverSeparateTlsConnections() {
        val identity = LanTlsIdentity(random)
        val token = ByteArray(LanPairing.TOKEN_BYTES).also(random::nextBytes)
        val badToken = token.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        val gate = LanAdmission()
        val expected = listOf(false, true, false)
        withServer({ server ->
            List(expected.size) {
                acceptTls(server, identity, "TLSv1.2") { tls ->
                    val allowed = LanWire.isAuthorized(DataInputStream(tls.inputStream), token) && gate.claim()
                    if (allowed) LanWire.acknowledge(DataOutputStream(tls.outputStream))
                    allowed
                }
            }
        }) { port ->
            listOf(badToken, token, token).map { presented ->
                connectTls(port, identity.fingerprint, "TLSv1.2") { tls ->
                    LanWire.request(DataOutputStream(tls.outputStream), presented)
                    runCatching { LanWire.requireAcknowledgement(DataInputStream(tls.inputStream)) }.isSuccess
                }
            }.also { assertEquals(expected, it) }
        }
    }

    @Test(timeout = 5_000) fun absoluteDeadlineClosesAStalledSocket() {
        withServer({ server ->
            server.accept().use { peer ->
                peer.soTimeout = 3_000
                peer.getInputStream().read()
            }
        }) { port ->
            Socket(loopback, port).use { raw ->
                assertThrows(IOException::class.java) {
                    runBlocking { withLanDeadline(raw, 250L) { raw.getInputStream().read() } }
                }
                assertTrue(raw.isClosed)
            }
            -1
        }
    }

    private fun <R> withServer(serverWork: (ServerSocket) -> R, clientWork: (Int) -> R) {
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 3_000
                val serverResult = executor.submit<R> { serverWork(server) }
                val clientResult = clientWork(server.localPort)
                assertEquals(clientResult, serverResult.get(5, TimeUnit.SECONDS))
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun <R> acceptTls(server: ServerSocket, identity: LanTlsIdentity, version: String, body: (SSLSocket) -> R): R =
        server.accept().use { raw ->
            raw.soTimeout = 3_000
            lanTlsSocket(identity.context, raw, client = false).use { tls ->
                tls.enabledProtocols = arrayOf(version)
                tls.startHandshake()
                body(tls)
            }
        }

    private fun <R> connectTls(port: Int, fingerprint: ByteArray, version: String, body: (SSLSocket) -> R): R =
        Socket(loopback, port).use { raw ->
            raw.soTimeout = 3_000
            lanTlsSocket(pinnedLanContext(fingerprint), raw, client = true).use { tls ->
                tls.enabledProtocols = arrayOf(version)
                tls.startHandshake()
                body(tls)
            }
        }

    private fun input(bytes: ByteArray) = DataInputStream(ByteArrayInputStream(bytes))

    private fun address(a: Int, b: Int, c: Int, d: Int): Inet4Address =
        InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())) as Inet4Address
}
