package com.shilapi.xcertplay.ui.home

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Generates iPhone-scannable Wi-Fi join URIs (`WIFI:T:WPA;S:...;P:...;H:false;;`)
 * and crisp QR bitmaps without relying on closed-source helpers.
 */
object WifiQrHelper {

    fun escapeWifiQrField(value: String): String {
        val sb = StringBuilder(value.length + 4)
        for (ch in value) {
            if (ch == '\\' || ch == ';' || ch == ',' || ch == ':' || ch == '"') {
                sb.append('\\')
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    fun buildWifiQrUri(
        ssid: String,
        passphrase: String,
        open: Boolean = false,
    ): String {
        val trimmedSsid = ssid.trim()
        val isOpen = open || passphrase.isEmpty()
        return if (isOpen) {
            "WIFI:T:nopass;S:${escapeWifiQrField(trimmedSsid)};P:;H:false;;"
        } else {
            "WIFI:T:WPA;S:${escapeWifiQrField(trimmedSsid)};P:${escapeWifiQrField(passphrase)};H:false;;"
        }
    }

    /** Encodes [content] into a square Boolean matrix (width == height == result.first). */
    fun encodeQrMatrix(content: String, targetSizePx: Int = 360): Pair<Int, BooleanArray>? {
        if (content.isBlank() || targetSizePx <= 0) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1,
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, targetSizePx, targetSizePx, hints)
            val size = minOf(matrix.width, matrix.height)
            val bits = BooleanArray(size * size)
            for (y in 0 until size) {
                val rowOffset = y * size
                for (x in 0 until size) {
                    bits[rowOffset + x] = matrix[x, y]
                }
            }
            size to bits
        }.getOrNull()
    }

    fun renderQrBitmap(content: String, sizePx: Int = 360): Bitmap? {
        val (size, bits) = encodeQrMatrix(content, sizePx) ?: return null
        return runCatching {
            val pixels = IntArray(size * size) { idx ->
                if (bits[idx]) Color.BLACK else Color.WHITE
            }
            Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
}
