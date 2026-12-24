package com.dawncourse.feature.transfer.transport.nfc

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcApduTest {
    @Test
    fun reassemblesShortApdusWithinDeviceBudget() {
        val expected = payload(913)
        val source = expected.copyOf()
        var receipts = 0
        val offer = NfcOffer(source, session(1), 100) { receipts++ }
        val download = NfcDownload(1_024)
        val received = download.read(129, transceive = { command ->
            assertTrue(command.size <= 129)
            offer.process(command, 10).also { assertTrue(it.size <= 129) }
        })

        assertArrayEquals(expected, received)
        assertEquals(1, receipts)
        assertArrayEquals(ByteArray(source.size), source)
        assertEquals(0, download.offset)
    }

    @Test
    fun repeatsOnlyLostShortBlockAfterRetap() {
        val expected = payload(1_100)
        var receipts = 0
        val offer = NfcOffer(expected.copyOf(), session(2), 100) { receipts++ }
        val download = NfcDownload(1_200)
        var reads = 0
        var lost: ByteArray? = null

        expectFailure<IOException> {
            download.read(258, transceive = { command ->
                val response = offer.process(command, 10)
                if (command.isRead() && ++reads == 2) {
                    lost = command
                    throw IOException()
                }
                response
            })
        }
        assertEquals(NfcApdu.chunkLimit(258), download.offset)
        assertEquals(0, receipts)
        offer.deselect()
        reads = 0
        val received = download.read(258, transceive = { command ->
            if (command.isRead() && ++reads == 1) assertArrayEquals(lost, command)
            offer.process(command, 20)
        })
        assertArrayEquals(expected, received)
        assertEquals(1, receipts)
    }

    @Test
    fun replacesPartialBytesAndRejectsAckFromPreviousOffer() {
        val previous = NfcOffer(payload(480), session(3), 100) { error("旧包未收齐") }
        val download = NfcDownload(1_024)
        val oldIdentity = NfcApdu.readIdentity(previous.process(NfcApdu.select(), 10), 1_024)
        expectFailure<IOException> {
            download.read(180, transceive = { command ->
                if (download.offset != 0) throw IOException()
                previous.process(command, 10)
            })
        }
        assertTrue(download.offset > 0)
        previous.close()

        // 两份包长度与摘要相同，新的随机会话仍应从第一个块开始。
        val expected = payload(480)
        val current = NfcOffer(expected.copyOf(), session(4), 100) {}
        current.process(NfcApdu.select(), 15)
        assertStatus(NfcApdu.UNAVAILABLE, current.process(NfcApdu.ack(oldIdentity, 3), 15))
        val received = download.read(180, transceive = { current.process(it, 15) })
        assertArrayEquals(expected, received)
        assertStatus(NfcApdu.UNAVAILABLE, previous.process(NfcApdu.select(), 15))
    }

    @Test
    fun rejectsMalformedOrOutOfOrderRequestsWithoutAdvancing() {
        val offer = NfcOffer(payload(600), session(5), 100) { error("包未收齐") }
        val identity = NfcApdu.readIdentity(offer.process(NfcApdu.select(), 10), 1_024)
        val first = NfcApdu.read(identity, NfcApdu.Window(0, 0, 200))
        val limitExceeded = NfcApdu.read(identity, NfcApdu.Window(0, 0, 249))
        val wrongVersion = first.copyOf().apply { this[5] = 2 }
        val wrongLe = first.copyOf().apply { this[lastIndex] = 1 }
        val skipped = NfcApdu.read(identity, NfcApdu.Window(1, 200, 200))
        assertStatus(NfcApdu.BAD_DATA, offer.process(limitExceeded, 10))
        assertStatus(NfcApdu.BAD_DATA, offer.process(wrongVersion, 10))
        assertStatus(NfcApdu.BAD_LENGTH, offer.process(wrongLe, 10))
        assertStatus(NfcApdu.BAD_LENGTH, offer.process(first.copyOf(first.size - 1), 10))
        assertStatus(NfcApdu.BAD_SEQUENCE, offer.process(skipped, 10))
        assertStatus(NfcApdu.BAD_SEQUENCE, offer.process(NfcApdu.ack(identity, 0), 10))

        val response = offer.process(first, 10)
        assertTrue(response.size > 2)
        assertArrayEquals(response, offer.process(first, 10))
        assertTrue(offer.process(skipped, 10).size > 2)
        assertStatus(NfcApdu.BAD_SEQUENCE, offer.process(first, 10))
        assertStatus(NfcApdu.UNAVAILABLE, offer.process(NfcApdu.select(), 100))
    }

    @Test
    fun refusesOversizeMalformedAndCorruptResponsesWithoutAcknowledging() {
        val oversized = NfcOffer(payload(500), session(6), 100) { error("超限包收到回执") }
        val failure = expectFailure<NfcFrameException> {
            NfcDownload(499).read(258, transceive = { oversized.process(it, 10) })
        }
        assertEquals(NfcApdu.BAD_DATA, failure.status)

        val corrupt = NfcOffer(payload(500), session(7), 100) { error("损坏包收到回执") }
        val download = NfcDownload(500)
        expectFailure<NfcFrameException> {
            download.read(258, transceive = { command ->
                val response = corrupt.process(command, 10)
                if (command.isRead()) response[8] = (response[8].toInt() xor 1).toByte()
                response
            })
        }
        assertEquals(0, download.offset)

        val malformed = NfcOffer(payload(500), session(8), 100) { error("错误短块收到回执") }
        val malformedFailure = expectFailure<NfcFrameException> {
            download.read(258, transceive = { command ->
                val response = malformed.process(command, 10)
                if (command.isRead()) response[3] = 1
                response
            })
        }
        assertEquals(NfcApdu.BAD_SEQUENCE, malformedFailure.status)
        assertEquals(0, download.offset)
    }

    @Test
    fun keepsVerifiedBytesIfLinkDropsBeforeByteReceipt() {
        val expected = payload(670)
        var acknowledged = false
        val offer = NfcOffer(expected.copyOf(), session(9), 100) { acknowledged = true }
        val received = NfcDownload(1_024).read(258, transceive = { command ->
            if (command.getOrNull(1)?.toInt() == NfcApdu.ACK) throw IOException()
            offer.process(command, 10)
        })
        assertArrayEquals(expected, received)
        assertFalse(acknowledged)
    }

    private fun ByteArray.isRead(): Boolean = getOrNull(1)?.toInt() == NfcApdu.READ

    private fun session(value: Byte): ByteArray = ByteArray(NfcApdu.SESSION_SIZE) { value }

    private fun payload(size: Int): ByteArray = ByteArray(size) { (it * 23).toByte() }

    private fun assertStatus(expected: Int, response: ByteArray) =
        assertArrayEquals(NfcApdu.status(expected), response)

    private inline fun <reified T : Throwable> expectFailure(block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        throw AssertionError(T::class.java.simpleName)
    }
}
