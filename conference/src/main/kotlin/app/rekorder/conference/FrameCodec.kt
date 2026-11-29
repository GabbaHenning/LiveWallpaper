package app.rekorder.conference

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Frame-Format auf einem Byte-Stream (big-endian):
 * - Header (8 Bytes): [u32 type][u32 payloadLen]
 * - Control-Frame (type=1): Payload = UTF-8 JSON einer [Msg]
 * - Audio-Frame (type=2): Payload = [u32 seq][u32 timestampMs][i16 PCM big-endian ...]
 */
object FrameCodec {
    const val TYPE_CONTROL = 1
    const val TYPE_AUDIO = 2
    private const val MAX_PAYLOAD = 4 * 1024 * 1024

    sealed class Frame {
        data class Control(val msg: Msg) : Frame()
        data class Audio(val seq: Int, val timestampMs: Int, val pcm: ShortArray) : Frame()
    }

    fun writeControl(out: OutputStream, msg: Msg) {
        writeFrame(out, TYPE_CONTROL, Protocol.encode(msg).toByteArray(Charsets.UTF_8))
    }

    fun writeAudio(out: OutputStream, seq: Int, timestampMs: Int, pcm: ShortArray, from: Int = 0, count: Int = pcm.size - from) {
        val payload = ByteBuffer.allocate(8 + count * 2).order(ByteOrder.BIG_ENDIAN)
        payload.putInt(seq).putInt(timestampMs)
        for (i in 0 until count) payload.putShort(pcm[from + i])
        writeFrame(out, TYPE_AUDIO, payload.array())
    }

    fun read(input: InputStream): Frame {
        val head = ByteBuffer.wrap(readFully(input, 8)).order(ByteOrder.BIG_ENDIAN)
        val type = head.int
        val len = head.int
        require(len in 0..MAX_PAYLOAD) { "Ungültige Payload-Länge: $len" }
        val payload = readFully(input, len)
        return when (type) {
            TYPE_CONTROL -> Frame.Control(Protocol.decode(String(payload, Charsets.UTF_8)))
            TYPE_AUDIO -> {
                require(len >= 8 && (len - 8) % 2 == 0) { "Ungültiges Audio-Frame (len=$len)" }
                val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
                val seq = bb.int
                val ts = bb.int
                val pcm = ShortArray((len - 8) / 2)
                for (i in pcm.indices) pcm[i] = bb.short
                Frame.Audio(seq, ts, pcm)
            }
            else -> throw ProtocolException("Unbekannter Frame-Typ: $type")
        }
    }

    private fun writeFrame(out: OutputStream, type: Int, payload: ByteArray) {
        // Header + Payload in EINEM write, damit parallele Schreibzugriffe keine zerlegten Frames erzeugen
        val frame = ByteArray(8 + payload.size)
        ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN).putInt(type).putInt(payload.size)
        System.arraycopy(payload, 0, frame, 8, payload.size)
        out.write(frame)
        out.flush()
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw EOFException("Stream endet mitten im Frame")
            off += r
        }
        return buf
    }
}
