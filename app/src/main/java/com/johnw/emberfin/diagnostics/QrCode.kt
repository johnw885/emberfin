package com.johnw.emberfin.diagnostics

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Text as a QR code: one matrix cell per module, with the white margin scanners need. */
object QrCode {
    /** The lowest error correction gives the biggest modules, and a TV screen has no dirt or folds. */
    fun encode(text: String): BitMatrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 4),
    )
}
