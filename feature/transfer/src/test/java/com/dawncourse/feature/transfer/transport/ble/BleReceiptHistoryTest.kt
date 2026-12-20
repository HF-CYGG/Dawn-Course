package com.dawncourse.feature.transfer.transport.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class BleReceiptHistoryTest {
    @Test
    fun closingReceiptWaitPreservesTheLastAuthenticatedStageOfEachPeer() {
        val history = BleReceiptHistory()
        val sent = 1_024
        val locked = BlePeerStatus(1, sent, receipt = BleReceipt.LOCKED)
        val verified = BlePeerStatus(2, sent, receipt = BleReceipt.VERIFIED)
        val received = BlePeerStatus(3, sent, receipt = BleReceipt.RECEIVED)
        val imported = BlePeerStatus(4, sent, receipt = BleReceipt.IMPORTED)
        val rejected = BlePeerStatus(5, sent, receipt = BleReceipt.REJECTED)
        val connected = listOf(locked, verified, received, imported, rejected)
        connected.forEach { history.record(it.number, it.sent, requireNotNull(it.receipt)) }

        history.endWait(locked.number)
        assertEquals(
            listOf(locked.copy(receiptWaitEnded = true), verified, received, imported, rejected),
            history.statuses.toList(),
        )

        connected.forEach { history.endWait(it.number) }
        history.endWait(6)
        assertEquals(
            listOf(locked, verified, received).map { it.copy(receiptWaitEnded = true) } + listOf(imported, rejected),
            history.statuses.toList(),
        )
    }
}
