package com.dawncourse.feature.transfer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class IncomingTransferReceiptTest {
    @Test
    fun dismissalClosesImmediatelyAndIgnoresLaterEvents() = runBlocking {
        listOf(TransferReceiptStage.LOCKED, TransferReceiptStage.VERIFIED).forEach { lastStage ->
            val owner = IncomingTransferReceipt(this)
            val receipt = RecordingReceipt()
            owner.attach(receipt)
            owner.report(lastStage)

            owner.close()
            owner.report(TransferReceiptStage.IMPORTED)
            owner.close()

            assertEquals(listOf(TransferReceiptStage.RECEIVED, lastStage), receipt.stages)
            assertEquals(1, receipt.closeCalls)
        }
    }

    @Test
    fun terminalEventKeepsTransportOpenToFinishWriting() = runBlocking {
        listOf(TransferReceiptStage.IMPORTED, TransferReceiptStage.REJECTED).forEach { terminal ->
            val owner = IncomingTransferReceipt(this)
            val receipt = RecordingReceipt()
            owner.attach(receipt)
            if (terminal == TransferReceiptStage.IMPORTED) owner.report(TransferReceiptStage.VERIFIED)

            owner.report(terminal)
            owner.close()

            assertEquals(
                if (terminal == TransferReceiptStage.IMPORTED) {
                    listOf(TransferReceiptStage.RECEIVED, TransferReceiptStage.VERIFIED, terminal)
                } else listOf(TransferReceiptStage.RECEIVED, terminal),
                receipt.stages,
            )
            assertEquals(0, receipt.closeCalls)
        }
    }

    private class RecordingReceipt : TransferReceiptSink {
        val stages = mutableListOf<TransferReceiptStage>()
        var closeCalls = 0

        override fun onStage(stage: TransferReceiptStage) {
            stages += stage
        }

        override fun close() {
            closeCalls++
        }
    }
}
