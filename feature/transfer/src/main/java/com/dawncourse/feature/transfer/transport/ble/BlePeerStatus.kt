package com.dawncourse.feature.transfer.transport.ble

internal data class BlePeerStatus(
    val number: Int,
    val sent: Int = 0,
    val queue: Int = 0,
    val receipt: BleReceipt? = null,
    /** 连接结束时保留此前已认证的阶段，供发送页停止等待。 */
    val receiptWaitEnded: Boolean = false,
)

/** 发送服务线程维护的认证回执历史。收齐回执前的进度仍由下载链路管理。 */
internal class BleReceiptHistory {
    private val receipts = linkedMapOf<Int, BlePeerStatus>()

    val statuses: Collection<BlePeerStatus> get() = receipts.values

    fun record(number: Int, sent: Int, stage: BleReceipt) {
        receipts[number] = BlePeerStatus(number, sent, receipt = stage)
    }

    fun endWait(number: Int) {
        val previous = receipts[number] ?: return
        if (previous.receipt?.terminal == false) {
            receipts[number] = previous.copy(receiptWaitEnded = true)
        }
    }
}
