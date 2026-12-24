package com.dawncourse.feature.transfer.transport.nfc

/** 调试候选标记。会话标识用于与私有 SELECT 结果绑定，标记不承载课程包。 */
internal object NfcDiscoveryMarker {
    const val MIME = "application/vnd.dawncourse.nfc-transfer"
    private const val VERSION: Byte = 1
    private const val MIME_TNF = 2
    private val type = MIME.toByteArray(Charsets.US_ASCII)

    fun encode(session: ByteArray): ByteArray {
        require(session.size == NfcApdu.SESSION_SIZE)
        val payload = byteArrayOf(VERSION) + session
        // 单条短 NDEF 记录，MB、ME、SR 置位，无记录 ID。
        return byteArrayOf((0xD0 or MIME_TNF).toByte(), type.size.toByte(), payload.size.toByte()) + type + payload
    }

    fun parse(tnf: Short, recordType: ByteArray, recordId: ByteArray, payload: ByteArray): ByteArray? {
        if (tnf.toInt() != MIME_TNF || !recordType.contentEquals(type) || recordId.isNotEmpty() ||
            payload.size != 1 + NfcApdu.SESSION_SIZE || payload[0] != VERSION
        ) return null
        return payload.copyOfRange(1, payload.size)
    }
}

/** 只读 Type 4 Tag Mapping 2.0。文件选择状态只对当前射频连接有效。 */
internal class NfcType4(session: ByteArray) {
    private enum class File { CAPABILITIES, NDEF }

    private val ndefFile = NfcDiscoveryMarker.encode(session).let { byteArrayOf(0, it.size.toByte()) + it }
    private val capabilities = byteArrayOf(
        0, 15, 0x20, // CCLEN、Mapping Version
        0, 0xFF.toByte(), 0, 0xFF.toByte(), // MLe、MLc
        0x04, 0x06, 0xE1.toByte(), 0x04, // NDEF File Control TLV、文件标识
        0, ndefFile.size.toByte(), 0, 0xFF.toByte(), // 最大文件长度、允许读、禁止写
    )
    private var file: File? = null

    fun process(command: ByteArray): ByteArray = try {
        requireFrame(command.size >= 4, NfcApdu.BAD_LENGTH)
        requireFrame(command[0] == 0.toByte(), NfcApdu.BAD_COMMAND)
        when (command[1].toInt() and 0xFF) {
            0xA4 -> selectFile(command)
            0xB0 -> readBinary(command)
            0xD6 -> throw NfcFrameException(0x6982) // 只读文件拒绝 UPDATE BINARY。
            else -> throw NfcFrameException(NfcApdu.BAD_COMMAND)
        }
    } catch (invalid: NfcFrameException) {
        NfcApdu.status(invalid.status)
    }

    private fun selectFile(command: ByteArray): ByteArray {
        file = null
        val control = command[3].toInt()
        requireFrame(command[2] == 0.toByte() && (control == 0 || control == 0x0C), NfcApdu.BAD_SEQUENCE)
        requireFrame(command.size == 7 && command[4] == 2.toByte(), NfcApdu.BAD_LENGTH)
        requireFrame(command[5] == 0xE1.toByte(), NfcApdu.BAD_AID)
        file = when (command[6].toInt()) {
            3 -> File.CAPABILITIES
            4 -> File.NDEF
            else -> throw NfcFrameException(NfcApdu.BAD_AID)
        }
        return NfcApdu.status(NfcApdu.OK)
    }

    private fun readBinary(command: ByteArray): ByteArray {
        requireFrame(command.size == 5, NfcApdu.BAD_LENGTH)
        val data = when (file) {
            File.CAPABILITIES -> capabilities
            File.NDEF -> ndefFile
            null -> throw NfcFrameException(NfcApdu.UNAVAILABLE)
        }
        val offset = ((command[2].toInt() and 0xFF) shl 8) or (command[3].toInt() and 0xFF)
        val count = command[4].toInt() and 0xFF
        requireFrame(count != 0, NfcApdu.BAD_LENGTH) // 本卡的 MLe 为 255，Le=00 请求 256 字节。
        requireFrame(offset < data.size, NfcApdu.BAD_SEQUENCE)
        val end = minOf(offset + count, data.size)
        val status = if (end - offset == count) NfcApdu.OK else 0x6282 // 到达文件末尾。
        return data.copyOfRange(offset, end) + NfcApdu.status(status)
    }

    fun deselect() {
        file = null
    }

    companion object {
        const val AID = "D2760000850101"
        private val select = byteArrayOf(0, 0xA4.toByte(), 4, 0, 7, 0xD2.toByte(), 0x76, 0, 0, 0x85.toByte(), 1, 1)

        fun selectsApplication(command: ByteArray): Boolean = command.contentEquals(select) ||
            (command.size == select.size + 1 && command.last() == 0.toByte() &&
                select.indices.all { command[it] == select[it] })
    }
}
