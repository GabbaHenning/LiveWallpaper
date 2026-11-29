package app.rekorder.dsp

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Eingelesene Datei: Abtastrate und Mono-Samples (16 Bit). */
class WavData(val sampleRate: Int, val samples: ShortArray)

/** Kennzahlen einer WAV-Datei, ohne die Samples vollständig einzulesen. */
class WavInfo(val sampleRate: Int, val durationMs: Long)

/** Lesen und Schreiben von 16-Bit-PCM-WAV-Dateien. Geschrieben wird immer Mono. */
object Wav {
    /** Länge des Standard-Headers (RIFF + fmt + data) in Bytes. */
    const val HEADER_SIZE = 44

    fun write(file: File, sampleRate: Int, samples: ShortArray) {
        WavWriter(file, sampleRate).use { it.write(samples) }
    }

    fun read(file: File): WavData {
        val bytes = file.readBytes()
        val h = parse(bytes)
        val frames = h.dataSize / (2 * h.channels)
        val bb = ByteBuffer.wrap(bytes, h.dataOffset, frames * 2 * h.channels).order(ByteOrder.LITTLE_ENDIAN)
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            repeat(h.channels) { sum += bb.short }
            out[i] = (sum / h.channels).toShort()
        }
        return WavData(h.sampleRate, out)
    }

    fun info(file: File): WavInfo {
        val head = ByteArray(minOf(file.length(), 4096L).toInt())
        RandomAccessFile(file, "r").use { it.readFully(head) }
        val h = parse(head)
        val frames = (file.length() - h.dataOffset) / (2 * h.channels)
        return WavInfo(h.sampleRate, frames * 1000L / h.sampleRate)
    }

    private class Header(val sampleRate: Int, val channels: Int, val dataOffset: Int, val dataSize: Int)

    private fun parse(b: ByteArray): Header {
        require(b.size >= 12 && ascii(b, 0) == "RIFF" && ascii(b, 8) == "WAVE") { "Keine WAV-Datei" }
        var pos = 12
        var format = 0
        var channels = 0
        var rate = 0
        var bits = 0
        while (pos + 8 <= b.size) {
            val id = ascii(b, pos)
            val size = le32(b, pos + 4)
            val body = pos + 8
            if (id == "fmt ") {
                format = le16(b, body)
                channels = le16(b, body + 2)
                rate = le32(b, body + 4)
                bits = le16(b, body + 14)
            } else if (id == "data") {
                require(rate > 0 && channels > 0) { "fmt-Chunk fehlt" }
                require(bits == 16 && (format == 1 || format == 0xFFFE)) { "Nur 16-Bit-PCM wird unterstützt" }
                val avail = b.size - body
                val declared = if (size < 0 || size > avail) avail else size
                return Header(rate, channels, body, declared - declared % (2 * channels))
            }
            if (size < 0) break
            pos = body + size + (size and 1)
        }
        throw IllegalArgumentException("Kein data-Chunk gefunden")
    }

    private fun ascii(b: ByteArray, off: Int) = String(b, off, 4, Charsets.US_ASCII)

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int) = le16(b, o) or (le16(b, o + 2) shl 16)
}

/** Schreibt Mono-16-Bit-WAV streamend; der Header wird beim [close] mit der echten Länge ergänzt. */
class WavWriter(file: File, private val sampleRate: Int) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes = 0L
    private val chunk = ByteArray(16384)
    private val bb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)

    init {
        raf.setLength(0)
        raf.write(header(sampleRate, 0))
    }

    fun write(samples: ShortArray, from: Int = 0, count: Int = samples.size - from) {
        var i = from
        var left = count
        while (left > 0) {
            val n = minOf(left, chunk.size / 2)
            bb.clear()
            for (k in 0 until n) bb.putShort(samples[i + k])
            raf.write(chunk, 0, n * 2)
            i += n
            left -= n
            dataBytes += n * 2L
        }
    }

    override fun close() {
        raf.seek(0)
        raf.write(header(sampleRate, dataBytes))
        raf.close()
    }

    private companion object {
        fun header(sampleRate: Int, dataBytes: Long): ByteArray {
            val bb = ByteBuffer.allocate(Wav.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt((36 + dataBytes).toInt())
            bb.put("WAVE".toByteArray(Charsets.US_ASCII))
            bb.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            bb.putShort(1).putShort(1)                       // PCM, Mono
            bb.putInt(sampleRate).putInt(sampleRate * 2)     // Abtastrate, Byterate
            bb.putShort(2).putShort(16)                      // Blockalign, Bits
            bb.put("data".toByteArray(Charsets.US_ASCII)).putInt(dataBytes.toInt())
            return bb.array()
        }
    }
}
