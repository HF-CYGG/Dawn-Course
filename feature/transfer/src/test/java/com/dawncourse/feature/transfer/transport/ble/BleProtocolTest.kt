package com.dawncourse.feature.transfer.transport.ble

import java.security.KeyPair
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BleProtocolTest {
    @Test
    fun ticketRoundTripsAcrossBothEntryPointsAndPinsSender() {
        val sender = bleKeyPair()
        val ticket = BleTicket.create(sender)
        val manual = requireNotNull(BleTicket.parse(ticket.text().chunked(5).joinToString(" ")))
        val qr = requireNotNull(BleTicket.parse(BleTicket.QR_PREFIX + ticket.text()))
        assertEquals(ticket.text(), manual.text())
        assertArrayEquals(ticket.discovery, qr.discovery)
        assertTrue(qr.matches(sender.public.encoded))
        assertFalse(qr.matches(bleKeyPair().public.encoded))
        assertNull(BleTicket.parse("123456"))
    }

    @Test
    fun distinctReceiversAndReconnectsCannotReuseProofOrCiphertext() {
        val sender = bleKeyPair()
        val ticket = BleTicket.create(sender)
        val receiver = bleKeyPair()
        val first = handshake(ticket, sender, receiver)
        val second = handshake(ticket, sender, bleKeyPair())
        val resumed = handshake(ticket, sender, receiver)
        val digest = bleHash(byteArrayOf(9, 8, 7))
        val receipt = byteArrayOf(BleReceipt.RECEIVED.wire)
        val encrypted = first.client.seal(receipt, digest)

        assertTrue(bleEqual(first.client.proof, first.server.proof))
        assertFalse(bleEqual(first.client.proof, second.server.proof))
        assertFalse(bleEqual(first.client.proof, resumed.server.proof))
        assertThrows(BleProtocolException::class.java) { second.server.open(encrypted, digest) }
        assertThrows(BleProtocolException::class.java) { resumed.server.open(encrypted, digest) }
        assertThrows(BleProtocolException::class.java) { first.client.open(encrypted, digest) }
        assertThrows(BleProtocolException::class.java) { first.server.open(encrypted, bleHash(byteArrayOf(0))) }
        val changedCiphertext = encrypted.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(BleProtocolException::class.java) { first.server.open(changedCiphertext, digest) }
        assertArrayEquals(receipt, first.server.open(encrypted, digest))
        assertThrows(BleProtocolException::class.java) { first.server.open(encrypted, digest) }
    }

    @Test
    fun wrongTicketSecretCannotAuthenticateEvenWithMatchingDiscovery() {
        val sender = bleKeyPair()
        val ticket = BleTicket.create(sender)
        val altered = requireNotNull(BleTicket.parse(ticket.text()))
        altered.secret[0] = (altered.secret[0].toInt() xor 1).toByte()
        val receiver = bleKeyPair()
        val clientHello = BleHello.create(receiver)
        val serverHello = BleHello.create(sender)
        val client = BleKeys.derive(altered, receiver, clientHello, serverHello, receiving = true)
        val server = BleKeys.derive(ticket, sender, clientHello, serverHello, receiving = false)
        assertArrayEquals(ticket.discovery, altered.discovery)
        assertFalse(bleEqual(client.proof, server.proof))
        val control = server.seal(byteArrayOf(BleWire.WAIT) + bleInt(1))
        assertThrows(BleProtocolException::class.java) { client.open(control) }
    }

    @Test
    fun framesReassembleAtDefaultAndLargeMtuAndRejectBounds() {
        val payload = ByteArray(BLE_FRAME_MAX) { (it % 251).toByte() }
        for (mtu in listOf(23, 185, 247, 517)) {
            val reader = BleFrameReader(payload.size)
            val framed = bleFrame(payload)
            var offset = 0
            var completed: ByteArray? = null
            while (offset < framed.size) {
                val end = minOf(offset + BleWire.readLimit(mtu), framed.size)
                completed = reader.append(framed.copyOfRange(offset, end))
                assertEquals(end == framed.size, completed != null)
                offset = end
            }
            assertArrayEquals(payload, completed)
            assertTrue(BleWire.readLimit(mtu) < mtu - 1)
            assertTrue(BleWire.writeLimit(mtu) <= minOf(mtu - 3, 512))
        }
        assertThrows(BleProtocolException::class.java) { BleFrameReader(32).append(bleInt(-1)) }
        assertThrows(BleProtocolException::class.java) { BleFrameReader(32).append(bleInt(33)) }
        assertThrows(BleProtocolException::class.java) { BleFrameReader(32).append(bleInt(1) + byteArrayOf(1, 2)) }
        assertThrows(BleProtocolException::class.java) { BleFrameReader(32).append(byteArrayOf()) }
    }

    @Test
    fun twoReceiversDownloadTogetherAndQueuePromotesInOrder() {
        val send = BleAdmissions()
        val first = send.join("one")
        val second = send.join("two")
        assertNotEquals(first, second)
        assertEquals(0, send.position("one"))
        assertEquals(0, send.position("two"))
        assertNull(send.join("one"))
        repeat(4) { index ->
            val name = "waiting-$index"
            requireNotNull(send.join(name))
            assertEquals(index + 1, send.position(name))
        }
        assertNull(send.join("queue-full"))
        assertFalse(send.canResume("one", BLE_BLOCK_BYTES))
        send.sent("one", BLE_BLOCK_BYTES)
        send.leave("one")
        assertEquals(0, send.position("waiting-0"))
        assertEquals(1, send.position("waiting-1"))
        assertEquals(first, send.join("one"))
        assertFalse(send.canResume("one", BLE_BLOCK_BYTES))
        send.received("two")
        assertNull(send.join("two"))
        assertEquals(0, send.position("waiting-1"))
        for (name in listOf("waiting-0", "waiting-1", "waiting-2", "waiting-3")) send.leave(name)
        assertTrue(send.canResume("one", BLE_BLOCK_BYTES))
        assertFalse(send.canResume("one", 2 * BLE_BLOCK_BYTES))
    }

    @Test
    fun authenticatedDownloadResumesFromCompleteBlockAndVerifiesPackage() {
        val sender = bleKeyPair()
        val receiver = bleKeyPair()
        val ticket = BleTicket.create(sender)
        val bytes = ByteArray(2 * BLE_BLOCK_BYTES + 7) { (it % 13).toByte() }
        val digest = bleHash(bytes)
        val state = BleDownload(bytes.size)
        val first = handshake(ticket, sender, receiver)
        state.manifest(bytes.size, digest)
        state.append(first.client.open(first.server.seal(BleWire.block(bytes, 0), digest), digest))
        assertEquals(BLE_BLOCK_BYTES, state.offset)
        assertThrows(BleProtocolException::class.java) { state.verifiedBytes() }

        val retry = handshake(ticket, sender, receiver)
        assertThrows(BleProtocolException::class.java) { state.manifest(bytes.size, bleHash(byteArrayOf(1))) }
        state.manifest(bytes.size, digest)
        val repeated = BleWire.block(bytes, 0)
        assertThrows(BleProtocolException::class.java) { state.append(repeated) }
        while (state.offset < state.size) {
            val ciphertext = retry.server.seal(BleWire.block(bytes, state.offset), digest)
            state.append(retry.client.open(ciphertext, digest))
        }
        assertArrayEquals(bytes, state.verifiedBytes())
        state.clear()
        assertEquals(0, state.offset)
        assertEquals(0, state.size)
    }

    @Test
    fun downloadRejectsOversizeAndMismatchedFinalDigest() {
        val state = BleDownload(64)
        val bytes = byteArrayOf(1, 2)
        val digest = bleHash(bytes)
        assertThrows(BleProtocolException::class.java) { state.manifest(65, digest) }
        state.manifest(bytes.size, digest)
        assertThrows(BleProtocolException::class.java) { state.append(bleInt(0) + byteArrayOf(1)) }
        state.append(bleInt(0) + byteArrayOf(2, 1))
        assertThrows(BleProtocolException::class.java) { state.verifiedBytes() }
    }

    @Test
    fun importAndVerificationRequireActualPrecedingStages() {
        assertFalse(BleReceipt.VERIFIED.follows(null))
        assertFalse(BleReceipt.IMPORTED.follows(BleReceipt.RECEIVED))
        assertFalse(BleReceipt.IMPORTED.follows(BleReceipt.LOCKED))
        assertFalse(BleReceipt.VERIFIED.follows(BleReceipt.IMPORTED))
        assertTrue(BleReceipt.RECEIVED.follows(null))
        assertTrue(BleReceipt.LOCKED.follows(BleReceipt.RECEIVED))
        assertTrue(BleReceipt.VERIFIED.follows(BleReceipt.RECEIVED))
        assertTrue(BleReceipt.VERIFIED.follows(BleReceipt.LOCKED))
        assertTrue(BleReceipt.IMPORTED.follows(BleReceipt.VERIFIED))
        assertTrue(BleReceipt.REJECTED.follows(BleReceipt.LOCKED))
    }

    private data class Peers(val client: BleKeys, val server: BleKeys)

    private fun handshake(ticket: BleTicket, server: KeyPair, client: KeyPair): Peers {
        val hello = BleHello.create(client)
        val challenge = BleHello.create(server)
        return Peers(
            BleKeys.derive(ticket, client, hello, challenge, receiving = true),
            BleKeys.derive(ticket, server, hello, challenge, receiving = false),
        )
    }
}
