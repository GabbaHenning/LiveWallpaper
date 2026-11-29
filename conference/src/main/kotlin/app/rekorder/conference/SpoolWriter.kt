package app.rekorder.conference

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schreibt empfangene Audio-Frames direkt in eine Datei (Roh-PCM, 16 Bit little-endian, mono) –
 * nicht in den Speicher. Lücken zwischen Frames (Paketverlust) werden mit Stille gefüllt,
 * zu spät oder doppelt ankommende Frames werden abgeschnitten.
 */
class SpoolWriter(val file: File, private val sampleRate: Int) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private var written = 0L

    fun writeFrame(timestampMs: Int, pcm: ShortArray) {
        var start = timestampMs.toLong() * sampleRate / 1000
        var data = pcm
        if (start < written) {
            val skip = (written - start).toInt()
            if (skip >= pcm.size) return
            start = written
            data = pcm.copyOfRange(skip, pcm.size)
        }
        if (start > written) writeZeros((start - written).toInt())
        raf.seek(written * 2)
        val bb = ByteBuffer.allocate(data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in data) bb.putShort(s)
        raf.write(bb.array())
        written = start + data.size
    }

    private fun writeZeros(n: Int) {
        raf.seek(written * 2)
        val z = ByteArray(8192)
        var left = n * 2
        while (left > 0) {
            val c = minOf(left, z.size)
            raf.write(z, 0, c)
            left -= c
        }
        written += n
    }

    fun samplesWritten(): Long = written

    override fun close() = raf.close()
}
