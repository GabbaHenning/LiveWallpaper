package app.rekorder.conference

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schreibt empfangene Audio-Frames direkt in eine Datei (Roh-PCM, 16 Bit little-endian, mono) –
 * nicht in den Speicher. Zeitlücken zwischen Frames werden mit Stille gefüllt, zu späte oder doppelte
 * Frames abgeschnitten. Die Füllung ist mehrfach begrenzt, damit ein fehlerhafter oder böswilliger
 * Teilnehmer die Datei nicht beliebig wachsen lassen kann:
 * - pro Lücke höchstens [MAX_GAP_MS] Stille,
 * - insgesamt höchstens [MAX_TOTAL_FILL_MS] Stille pro Spur,
 * - die Spur selbst höchstens [MAX_TRACK_MS] lang.
 * Alle Zugriffe sind synchronisiert (Server-Handler und stopAll können parallel schreiben/schließen).
 */
class SpoolWriter(
    val file: File,
    private val sampleRate: Int,
    private val maxTrackMs: Long = MAX_TRACK_MS,
    private val onGapClamped: ((skippedMs: Long) -> Unit)? = null, // letzter Param, damit Trailing-Lambda weiter klappt
) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private val lock = Any()
    private var written = 0L
    private var filledSamples = 0L
    private var clampNotified = false

    init {
        raf.setLength(0) // Datei sicher leer starten (kein "rw"-Restbestand)
    }

    fun writeFrame(timestampMs: Int, pcm: ShortArray) {
        synchronized(lock) {
            if (pcm.isEmpty()) return@synchronized
            var start = timestampMs.coerceAtLeast(0).toLong() * sampleRate / 1000
            var data = pcm
            if (start < written) {
                val skip = (written - start).toInt()
                if (skip >= pcm.size) return@synchronized
                start = written
                data = pcm.copyOfRange(skip, pcm.size)
            }

            // 1) Eine einzelne Lücke begrenzen (unplausibler Zeitsprung).
            val maxGap = msToSamples(MAX_GAP_MS)
            if (start - written > maxGap) {
                notifyClamped(start - written)
                start = written + maxGap
            }
            // 2) Die Summe aller Füllungen dieser Spur begrenzen.
            val fillLeft = (msToSamples(MAX_TOTAL_FILL_MS) - filledSamples).coerceAtLeast(0)
            if (start - written > fillLeft) {
                notifyClamped(start - written)
                start = written + fillLeft
            }
            if (start > written) {
                filledSamples += start - written
                writeZeros((start - written).toInt())
            }

            // 3) Die Spur selbst auf maxTrackMs begrenzen.
            val room = msToSamples(maxTrackMs) - start
            if (room <= 0) return@synchronized
            if (data.size > room) data = data.copyOf(room.toInt())

            raf.seek(written * 2)
            val bb = ByteBuffer.allocate(data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in data) bb.putShort(s)
            raf.write(bb.array())
            written = start + data.size
        }
    }

    private fun msToSamples(ms: Long): Long = ms * sampleRate / 1000

    /** Meldet die erste Kürzung dieser Spur (danach nicht mehr, sonst flutet das Protokoll). */
    private fun notifyClamped(skippedSamples: Long) {
        if (clampNotified) return
        clampNotified = true
        onGapClamped?.invoke(skippedSamples * 1000 / sampleRate)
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
        /** Größte Einzellücke (ms), die mit Stille gefüllt wird; darüber wird gekürzt. */
        const val MAX_GAP_MS = 60_000L

        /** Summe aller Stille-Füllungen pro Spur (ms). */
        const val MAX_TOTAL_FILL_MS = 10L * 60 * 1000

        /** Längste Spur (ms) – entspricht der maximalen Aufnahmedauer. */
        const val MAX_TRACK_MS = 2L * 3600 * 1000
    }
}
