package app.rekorder.conference

import app.rekorder.dsp.WavWriter
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Mischt PCM-Spool-Dateien blockweise zu einer WAV-Datei, ohne alle Spuren komplett in den
 * Speicher zu laden (256 kbit/s pro Spur wären sonst ~115 MB pro Stunde und Spur im RAM).
 * Rechenregel identisch zu [app.rekorder.dsp.ConferenceMix.mix]: Summe / Wurzel(Anzahl Spuren).
 */
object BlockMixer {
    const val BLOCK = 4096

    data class TrackFile(val file: File, val offsetSamples: Int) {
        val samples: Long get() = file.length() / 2
    }

    fun mixToWav(tracks: List<TrackFile>, sampleRate: Int, outFile: File) {
        require(tracks.isNotEmpty()) { "Keine Spuren zum Mischen" }
        val total = tracks.maxOf { it.offsetSamples.toLong() + it.samples }
        val rafs = tracks.map { RandomAccessFile(it.file, "r") }
        try {
            WavWriter(outFile, sampleRate).use { w ->
                var pos = 0L
                val buf = ByteArray(BLOCK * 2)
                while (pos < total) {
                    val n = min(BLOCK.toLong(), total - pos).toInt()
                    val acc = DoubleArray(n)
                    val count = IntArray(n)
                    tracks.forEachIndexed { i, t ->
                        // Überlappung von Block [pos, pos+n) mit Spur [offset, offset+samples)
                        val from = maxOf(pos, t.offsetSamples.toLong())
                        val to = minOf(pos + n, t.offsetSamples.toLong() + t.samples)
                        if (from >= to) return@forEachIndexed
                        val len = (to - from).toInt()
                        val raf = rafs[i]
                        raf.seek((from - t.offsetSamples) * 2)
                        raf.readFully(buf, 0, len * 2)
                        val bb = ByteBuffer.wrap(buf, 0, len * 2).order(ByteOrder.LITTLE_ENDIAN)
                        val base = (from - pos).toInt()
                        for (k in 0 until len) {
                            acc[base + k] += bb.short.toDouble()
                            count[base + k]++
                        }
                    }
                    val out = ShortArray(n) { k ->
                        if (count[k] == 0) {
                            0
                        } else {
                            (acc[k] / sqrt(count[k].toDouble()))
                                .coerceIn(-32768.0, 32767.0)
                                .toInt()
                                .toShort()
                        }
                    }
                    w.write(out)
                    pos += n
                }
            }
        } finally {
            rafs.forEach { it.close() }
        }
    }
}
