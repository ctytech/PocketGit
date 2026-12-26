package com.pocketgit.host.backup

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.EnumMap

/** Renders a QR code (used for backup pairing) as a Bitmap for Compose. */
object QrCode {
    fun encode(content: String, sizePx: Int = 512): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            // Spec quiet zone: 4 modules; a 1-module margin can make the
            // code hard or impossible for another phone's camera to decode.
            put(EncodeHintType.MARGIN, 4)
        }
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        // One bulk write: setPixel per point is a JNI call each, a quarter of a million for a code.
        val pixels = IntArray(sizePx * sizePx) { index ->
            if (matrix.get(index % sizePx, index / sizePx)) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }
}
