package app.rekorder.conference

import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Dekodiert QR-Codes aus CameraX-Frames (YUV-Y-Ebene genügt als Luminanz). */
object QrDecoder {
    private val reader = QRCodeReader()

    fun decode(image: ImageProxy): String? {
        val buffer = image.planes[0].buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        var source: LuminanceSource = PlanarYUVLuminanceSource(
            data, image.width, image.height,
            0, 0, image.width, image.height, false,
        )
        // Kameradrehung ausgleichen: alle 4 Drehungen probieren (billig bei KEEP_ONLY_LATEST)
        repeat(4) {
            try {
                return reader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: NotFoundException) {
                source = source.rotateCounterClockwise()
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }
}
