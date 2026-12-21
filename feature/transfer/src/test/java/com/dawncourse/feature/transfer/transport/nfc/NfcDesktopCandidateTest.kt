package com.dawncourse.feature.transfer.transport.nfc

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcDesktopCandidateTest {
    private val session = ByteArray(NfcApdu.SESSION_SIZE) { it.toByte() }
    private val selectNdef = apdu(0, 0xA4, 4, 0, 7, 0xD2, 0x76, 0, 0, 0x85, 1, 1, 0)
    private val selectCc = apdu(0, 0xA4, 0, 0x0C, 2, 0xE1, 3)
    private val selectNdefFile = apdu(0, 0xA4, 0, 0, 2, 0xE1, 4)

    @Test
    fun `调试启用前私有 AID 正常 标准 AID 不可用`() {
        val offer = NfcOffer(apdu(8, 9), session, 100) {}
        assertStatus(NfcApdu.BAD_AID, offer.process(selectNdef, 0))
        assertArrayEquals(session, NfcApdu.readIdentity(offer.process(NfcApdu.select(), 0), 1024).session)
    }

    @Test
    fun `Type 4 只读标记可在同次接触切换为私有传输`() {
        val bytes = apdu(200, 201, 202)
        var acknowledgements = 0
        val offer = NfcOffer(bytes.copyOf(), session, 100) { acknowledgements++ }
        offer.enableDiscovery()
        assertStatus(NfcApdu.OK, offer.process(selectNdef, 0))
        assertStatus(NfcApdu.UNAVAILABLE, offer.process(readBinary(0, 2), 0))
        assertStatus(NfcApdu.OK, offer.process(selectCc, 0))
        val cc = responseData(offer.process(readBinary(0, 15), 0))
        assertArrayEquals(apdu(0, 15, 0x20, 0, 255, 0, 255, 4, 6, 0xE1, 4), cc.copyOfRange(0, 11))
        assertEquals(0, cc[13].toInt())
        assertEquals(255, cc[14].toInt() and 0xFF)

        assertStatus(NfcApdu.OK, offer.process(selectNdefFile, 0))
        assertStatus(0x6982, offer.process(apdu(0, 0xD6, 0, 0, 1, 0), 0))
        val ndefLength = responseData(offer.process(readBinary(0, 2), 0))[1].toInt()
        assertEquals(ndefLength + 2, cc[12].toInt())
        val record = responseData(offer.process(readBinary(2, ndefLength), 0))
        val mime = NfcDiscoveryMarker.MIME.toByteArray()
        assertArrayEquals(apdu(0xD2, mime.size, 1 + session.size) + mime + apdu(1) + session, record)

        val received = NfcDownload(1024).read(258, { offer.process(it, 0) }, expectedSession = session)
        assertArrayEquals(bytes, received)
        assertEquals(1, acknowledgements)
        assertStatus(NfcApdu.BAD_AID, offer.process(selectNdef, 0))
    }

    @Test
    fun `拆离清除文件选择 会话到期不再提供标记`() {
        val offer = NfcOffer(apdu(1), session, 10) {}
        offer.enableDiscovery()
        assertStatus(NfcApdu.OK, offer.process(selectNdef, 0))
        assertStatus(NfcApdu.OK, offer.process(selectNdefFile, 0))
        offer.deselect()
        assertStatus(NfcApdu.UNAVAILABLE, offer.process(readBinary(0, 2), 1))
        assertStatus(NfcApdu.OK, offer.process(selectNdef.copyOf(selectNdef.size - 1), 1))
        assertStatus(NfcApdu.UNAVAILABLE, offer.process(readBinary(0, 2), 1))
        assertStatus(NfcApdu.UNAVAILABLE, offer.process(selectNdef, 10))
    }

    @Test
    fun `桌面重碰拒绝不同发送端并保留同一会话进度`() {
        val bytes = ByteArray(500) { it.toByte() }
        val sender = NfcOffer(bytes.copyOf(), session.copyOf(), 100) {}
        val other = NfcOffer(apdu(99), ByteArray(session.size) { 77 }, 100) {}
        val receiver = NfcDownload(1024)
        var commands = 0
        assertThrows(IOException::class.java) {
            receiver.read(258, {
                if (++commands == 3) throw IOException()
                sender.process(it, 0)
            }, expectedSession = session)
        }
        val retained = receiver.offset
        assertTrue(retained in 1 until bytes.size)
        sender.deselect()
        val invalid = assertThrows(NfcFrameException::class.java) {
            receiver.read(258, { other.process(it, 1) }, expectedSession = session)
        }
        assertEquals(NfcApdu.BAD_AID, invalid.status)
        assertEquals(retained, receiver.offset)
        assertArrayEquals(bytes, receiver.read(258, { sender.process(it, 2) }, expectedSession = session))
    }

    @Test
    fun `只接受精确的记录类型和协议标记`() {
        val mime = NfcDiscoveryMarker.MIME.toByteArray()
        val payload = apdu(1) + session
        assertArrayEquals(session, NfcDiscoveryMarker.parse(2, mime, apdu(), payload))
        assertNull(NfcDiscoveryMarker.parse(2, mime + apdu(32), apdu(), payload))
        assertNull(NfcDiscoveryMarker.parse(1, mime, apdu(), payload))
        assertNull(NfcDiscoveryMarker.parse(2, mime, apdu(1), payload))
        assertNull(NfcDiscoveryMarker.parse(2, mime, apdu(), apdu(2) + session))
        assertNull(NfcDiscoveryMarker.parse(2, mime, apdu(), payload + apdu(0)))
    }

    @Test
    fun `忙碌和过期允许同一会话重碰 实际领取后才去重`() {
        val gate = NfcArrivalGate()
        val busy = Any()
        val expired = Any()
        val retry = Any()
        val next = Any()
        val nextId = ByteArray(session.size) { 88 }
        assertTrue(gate.offer(busy, session, 100))
        assertFalse(gate.offer(next, nextId, 101))
        assertTrue(gate.discard(busy))
        assertTrue(gate.offer(expired, session.copyOf(), 102))
        assertFalse(gate.discard(busy))
        assertEquals(NfcArrivalClaim.EXPIRED, gate.take(expired, 30_102))

        assertTrue(gate.offer(retry, session.copyOf(), 30_103))
        assertEquals(NfcArrivalClaim.MISSING, gate.take(expired, 30_104))
        assertEquals(NfcArrivalClaim.ACCEPTED, gate.take(retry, 30_104))
        assertFalse(gate.offer(Any(), session, 30_105))
        assertTrue(gate.offer(next, nextId, 30_106))
        assertFalse(gate.discard(retry))
        assertEquals(NfcArrivalClaim.ACCEPTED, gate.take(next, 30_107))
        assertTrue(gate.offer(Any(), session, 30_103 + NFC_ACTIVATION_MILLIS))
    }

    @Test
    fun `撤销须经确认 重启可恢复候选且保留其他动态组`() {
        val owned = listOf(NfcApdu.AID, NfcType4.AID)
        val residual = owned.reversed().map { it.lowercase() }
        var group: List<String>? = residual
        var groupVisible = true
        var removeResult = false
        var removeTakesEffect = false
        var removals = 0
        var installs = 0
        var unconfirmed = 0
        fun registration() = NfcCandidateAidRegistration(
            getAids = { group.takeIf { groupVisible } },
            registerAids = { aids ->
                installs++
                group = aids
                true
            },
            removeAids = {
                removals++
                if (removeTakesEffect) group = null
                removeResult
            },
            onUnconfirmedReclaim = { unconfirmed++ },
        )

        assertEquals(NfcCandidateAidRegistration.Reclaim.UNCONFIRMED, registration().reclaim())
        assertEquals(residual, group)
        removeResult = true
        val restarted = registration()
        assertFalse(restarted.tryRegister())
        assertEquals(2, unconfirmed)
        assertEquals(0, installs)

        removeTakesEffect = true
        assertEquals(NfcCandidateAidRegistration.Reclaim.CLEAR, restarted.reclaim())
        assertNull(group)
        assertEquals(NfcCandidateAidRegistration.Reclaim.CLEAR, restarted.reclaim())
        assertEquals(3, removals)
        assertTrue(restarted.tryRegister())
        assertEquals(owned, group)

        groupVisible = false
        assertEquals(NfcCandidateAidRegistration.Reclaim.UNCONFIRMED, restarted.reclaim())
        assertEquals(3, unconfirmed)
        assertEquals(owned, group)
        groupVisible = true

        val mixed = owned + "F012345678"
        group = mixed
        assertEquals(NfcCandidateAidRegistration.Reclaim.PRESERVED, restarted.reclaim())
        assertFalse(restarted.tryRegister())
        assertEquals(mixed, group)
        assertEquals(3, removals)
        assertEquals(1, installs)
    }

    private fun readBinary(offset: Int, count: Int) = apdu(0, 0xB0, offset shr 8, offset and 0xFF, count)

    private fun apdu(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun assertStatus(status: Int, response: ByteArray) = assertArrayEquals(NfcApdu.status(status), response)

    private fun responseData(response: ByteArray): ByteArray {
        assertStatus(NfcApdu.OK, response.takeLast(2).toByteArray())
        return response.copyOf(response.size - 2)
    }
}
