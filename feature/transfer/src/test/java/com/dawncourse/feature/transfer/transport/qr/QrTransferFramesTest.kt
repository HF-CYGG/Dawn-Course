package com.dawncourse.feature.transfer.transport.qr

import com.google.zxing.PlanarYUVLuminanceSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

/** 使用生产 ZXing 读写路径覆盖传输行为与二维码可解码性。 */
class QrTransferFramesTest {
    @Test
    fun staticFrameRoundTripsBinaryPayloadOnlyOnce() {
        val payload = bytes(384)
        val scanned = scanQr(QrTransferFrames.encode(payload).single())
        val receiver = QrTransferFrames.Assembler()

        val complete = receiver.add(scanned) as QrTransferFrames.Scan.Complete

        assertArrayEquals(payload, complete.bytes)
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(scanned))
    }

    @Test
    fun middleStartCanFinishAfterWraparoundWithRepeatedFrames() {
        val payload = bytes(384 * 3 + 9)
        val frames = QrTransferFrames.encode(payload).map { scanQr(it) }
        val receiver = QrTransferFrames.Assembler()

        assertEquals(QrTransferFrames.Scan.Progress(1, 4), receiver.add(frames[2]))
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(frames[2]))
        val conflictingRepeat = changeFrame(frames[2]) { it[it.lastIndex] = 0 }
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(scanQr(conflictingRepeat)))
        assertEquals(QrTransferFrames.Scan.Progress(2, 4), receiver.add(frames[3]))
        assertEquals(QrTransferFrames.Scan.Progress(3, 4), receiver.add(frames[0]))
        val complete = receiver.add(frames[1]) as QrTransferFrames.Scan.Complete
        assertArrayEquals(payload, complete.bytes)
    }

    @Test
    fun foreignSessionAndConflictingHeaderCannotAdvanceActivePackage() {
        val payload = bytes(385)
        val frames = QrTransferFrames.encode(payload)
        val foreign = QrTransferFrames.encode(payload)
        val receiver = QrTransferFrames.Assembler()

        assertEquals(QrTransferFrames.Scan.Progress(1, 2), receiver.add(scanQr(frames[0])))
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(scanQr(foreign[1])))
        assertEquals(
            QrTransferFrames.Scan.Ignored,
            receiver.add(scanQr(changeFrame(frames[1]) { it[23] = (it[23].toInt() xor 1).toByte() })),
        )
        val complete = receiver.add(scanQr(frames[1])) as QrTransferFrames.Scan.Complete
        assertArrayEquals(payload, complete.bytes)
    }

    @Test
    fun alteredPayloadScansButFailsIntegrityAndRequiresRestart() {
        val payload = bytes(385)
        val frames = QrTransferFrames.encode(payload)
        val altered = changeFrame(frames[1]) { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val receiver = QrTransferFrames.Assembler()

        assertEquals(QrTransferFrames.Scan.Progress(1, 2), receiver.add(scanQr(frames[0])))
        assertEquals(QrTransferFrames.Scan.Corrupt, receiver.add(scanQr(altered)))
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(scanQr(frames[1])))
        receiver.reset()
        assertEquals(QrTransferFrames.Scan.Progress(1, 2), receiver.add(scanQr(frames[1])))
        val complete = receiver.add(scanQr(frames[0])) as QrTransferFrames.Scan.Complete
        assertArrayEquals(payload, complete.bytes)
    }

    @Test
    fun invalidFrameHeadersAreRejectedBeforeTheyCanClaimASession() {
        val payload = bytes(385)
        val frames = QrTransferFrames.encode(payload)
        val first = frames.first()
        val receiver = QrTransferFrames.Assembler()
        val invalid = listOf(
            "https://example.test/",
            "DCQR:***",
            "DCQR:AA",
            changeFrame(first) { it[0] = 2 },
            changeFrame(first) { ByteBuffer.wrap(it).putInt(17, Int.MAX_VALUE) },
            changeFrame(first) { it[21] = 33 },
            changeFrame(first) { it[22] = 2 },
            changeFrame(first) { ByteBuffer.wrap(it).putInt(17, 1) },
        )

        invalid.forEach { assertEquals(QrTransferFrames.Scan.Ignored, receiver.add(scanQr(it))) }
        assertEquals(QrTransferFrames.Scan.Ignored, receiver.add("DCQR:" + "a".repeat(900)))
        assertEquals(QrTransferFrames.Scan.Progress(1, 2), receiver.add(scanQr(frames[1])))
        val complete = receiver.add(scanQr(first)) as QrTransferFrames.Scan.Complete
        assertArrayEquals(payload, complete.bytes)
    }

    @Test
    fun maximumPackageFitsExactlyAndExtraBytesCannotBeEncodedOrReceived() {
        val payload = bytes(QrTransferFrames.MAX_BYTES)
        val frames = QrTransferFrames.encode(payload).map { scanQr(it) }
        val receiver = QrTransferFrames.Assembler()
        val limitedReceiver = QrTransferFrames.Assembler(maxBytes = payload.size - 1)

        assertEquals(32, frames.size)
        assertEquals(QrTransferFrames.Scan.Ignored, limitedReceiver.add(frames.first()))
        for ((index, frame) in frames.dropLast(1).withIndex()) {
            assertEquals(QrTransferFrames.Scan.Progress(index + 1, 32), receiver.add(frame))
        }
        assertArrayEquals(payload, (receiver.add(frames.last()) as QrTransferFrames.Scan.Complete).bytes)
        assertThrows(IllegalArgumentException::class.java) { QrTransferFrames.encode(bytes(payload.size + 1)) }
        assertThrows(IllegalArgumentException::class.java) { QrTransferFrames.encode(byteArrayOf()) }
    }

    @Test
    fun pairingTextPreservesUtf8AfterRotation() {
        val text = "dawn:test/配对?token=示例"

        assertEquals(text, scanQr(text, rotate = true))
    }

    private fun bytes(size: Int) = ByteArray(size) { (it * 37 + 3).toByte() }

    private fun changeFrame(text: String, change: (ByteArray) -> Unit): String {
        val bytes = Base64.getUrlDecoder().decode(text.removePrefix("DCQR:"))
        change(bytes)
        return "DCQR:" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun scanQr(text: String, rotate: Boolean = false): String {
        val matrix = QrSymbols.encode(text)
        val pixelsPerModule = 5
        val size = matrix.width * pixelsPerModule
        val pixels = ByteArray(size * size) { index ->
            val x = (index % size) / pixelsPerModule
            val y = (index / size) / pixelsPerModule
            val dark = if (rotate) matrix[y, matrix.height - 1 - x] else matrix[x, y]
            if (dark) 0 else 0xFF.toByte()
        }
        return checkNotNull(QrSymbols.decode(PlanarYUVLuminanceSource(pixels, size, size, 0, 0, size, size, false)))
    }
}
