package app.rekorder.conference

import androidx.camera.core.ImageProxy

/** Dekodiert QR-Codes aus CameraX-Frames über die Y-Ebene (Luminanz). */
object QrDecoder {

    fun decode(image: ImageProxy): String? {
        val w = image.width
        val h = image.height
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        // Zeilenabstand der Kamera berücksichtigen (rowStride kann größer als width sein)
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val rowStart = y * rowStride
            for (x in 0 until w) {
                out[y * w + x] = buf.get(rowStart + x * pixelStride)
            }
        }
        return QrLuma.decode(out, w, h)
    }
}
