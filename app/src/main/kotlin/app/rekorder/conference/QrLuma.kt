package app.rekorder.conference

import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * QR-Dekodierung aus einer Graustufen-Fläche (w*h Bytes, Zeile für Zeile, ohne Zeilenabstand).
 * Ohne Kamera-Abhängigkeit, damit sie auch auf dem JVM testbar ist.
 *
 * Hinweis: ZXing kann eine PlanarYUVLuminanceSource NICHT drehen (UnsupportedOperationException).
 * Deshalb wird die Fläche hier selbst gedreht und jede Drehung neu dekodiert.
 */
object QrLuma {

    /** Liefert den Text des ersten erkannten QR-Codes oder null. Wirft nicht. */
    fun decode(luma: ByteArray, width: Int, height: Int): String? {
        require(luma.size >= width * height) { "Fläche zu klein" }
        var data = luma
        var w = width
        var h = height
        repeat(4) {
            try {
                val src = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
                return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src))).text
            } catch (_: ReaderException) {
                // kein Code in dieser Drehung, nächste versuchen
            }
            data = rotate90(data, w, h)
            val t = w
            w = h
            h = t
        }
        return null
    }

    /** Dreht eine w*h-Fläche um 90° im Uhrzeigersinn. Ergebnis hat die Größe h*w. */
    internal fun rotate90(src: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                out[x * h + (h - 1 - y)] = src[y * w + x]
            }
        }
        return out
    }
}
