package com.dawncourse.feature.transfer.transport.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** 共享 ZXing 二维码编解码。无网包的分片与会话管理由 [QrTransferFrames] 处理。 */
internal object QrSymbols {
    /** 配对文本字符数上限。编码后超过二维码容量时，由展示端提示改用其他方式。 */
    const val MAX_PAIRING_CHARS = 2_048

    fun encode(text: String): BitMatrix = QRCodeWriter().encode(
        text,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(
            EncodeHintType.CHARACTER_SET to Charsets.UTF_8.name(),
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        ),
    )

    /** 从相机亮度或测试图像解码 QR 格式，普通无结果帧不产生错误事件。 */
    fun decode(source: LuminanceSource): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    }
}
