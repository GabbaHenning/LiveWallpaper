package app.rekorder.conference

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schreibt empfangene Audio-Frames direkt in eine Datei (Roh-PCM, 16 Bit little-endian, mono) –
 * nicht in den Speicher. Lücken zwischen Frames (Paketverlust) werden mit Stille gefüllt,
 * zu spät/doppelte Frames abgeschnitten. Riesige Zeitsprung-Lücken werden begrenzt (sonst ~68 GB Nullen).
 * Alle Zugriffe sind synchronisiert (Server-Handler und stopAll können parallel schreiben/schließen).
 */
class SpoolWriter(
    val file: File,
    private val sampleRate: Int,
    private val onGapClamped: ((skippedMs: Long) -> Unit)? = null,
) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private val lock = Any()
    private var written = 0L

    init {
        raf.setLength(0) // Datei sicher leer starten (kein "rw"-Restbestand)
    }

    fun writeFrame(timestampMs: Int, pcm: ShortArray) = synchronized(lock) {
        if (pcm.isEmpty()) return
        var start = timestampMs.coerceAtLeast(0).toLong() * sampleRate / 1000
        var data = pcm
        if (start < written) {
            val skip = (written - start).toInt()
            if (skip >= pcm.size) return
            start = written
            data = pcm.copyOfRange(skip, pcm.size)
        }
        val gapMs = (start - written) * 1000 / sampleRate
        if (gapMs > MAX_GAP_MS) {
            // Lücke wird mit Stille aufgefüllt, bis MAX_GAP_MS; erst darüber wird gekürzt
            // (sonst entsteht bei einem riesigen Zeitsprung eine Datei mit zig GB Nullen).
            onGapClamped?.invoke(gapMs)
            start = written + MAX_GAP_MS * sampleRate / 1000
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

    fun samplesWritten(): Long = synchronized(lock) { written }

    override fun close() = synchronized(lock) { raf.close() }

    companion object {
        /** Lücken bis zu dieser Dauer (ms) werden mit Stille aufgefüllt; darüber wird gekürzt + geloggt. */
        const val MAX_GAP_MS = 60_000L
    }
}
