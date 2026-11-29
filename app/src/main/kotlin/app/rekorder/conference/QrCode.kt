package app.rekorder.conference

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Erzeugt ein QR-Code-Bitmap für den Beitritts-Link (Anzeige auf dem Master-Gerät). */
object QrCode {
    fun bitmap(text: String, size: Int = 512): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }
}
