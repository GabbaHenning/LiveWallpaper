package app.rekorder.conference

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FrameCodecTest {

    @Test
    fun controlFrameRoundTrip() {
        val baos = ByteArrayOutputStream()
        FrameCodec.writeControl(baos, Msg.Hello("r", "c", "fp", "n"))
        val frame = FrameCodec.read(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(FrameCodec.Frame.Control(Msg.Hello("r", "c", "fp", "n")), frame)
    }

    @Test
    fun audioFrameRoundTripEvenWithTricklingStream() {
        val pcm = shortArrayOf(0, 1, -1, 32767, -32768, 12345)
        val baos = ByteArrayOutputStream()
        FrameCodec.writeAudio(baos, 42, 4200, pcm)
        val frame = FrameCodec.read(TrickleInputStream(baos.toByteArray())) as FrameCodec.Frame.Audio
        assertEquals(42, frame.seq)
        assertEquals(4200, frame.timestampMs)
        assertContentEquals(pcm, frame.pcm)
    }

    @Test
    fun multipleFramesInSequence() {
        val baos = ByteArrayOutputStream()
        FrameCodec.writeControl(baos, Msg.Start(5L))
        FrameCodec.writeAudio(baos, 1, 100, shortArrayOf(7, 8))
        FrameCodec.writeControl(baos, Msg.Bye)
        val input = ByteArrayInputStream(baos.toByteArray())
        assertEquals(FrameCodec.Frame.Control(Msg.Start(5L)), FrameCodec.read(input))
        val audio = FrameCodec.read(input) as FrameCodec.Frame.Audio
        assertContentEquals(shortArrayOf(7, 8), audio.pcm)
        assertEquals(FrameCodec.Frame.Control(Msg.Bye), FrameCodec.read(input))
    }

    @Test
    fun truncatedStreamThrowsEof() {
        assertFailsWith<EOFException> { FrameCodec.read(ByteArrayInputStream(byteArrayOf(0, 0, 0))) }
    }

    @Test
    fun unknownFrameTypeThrows() {
        val baos = ByteArrayOutputStream()
        baos.write(byteArrayOf(0, 0, 0, 99, 0, 0, 0, 0))
        assertFailsWith<ProtocolException> { FrameCodec.read(ByteArrayInputStream(baos.toByteArray())) }
    }

    @Test
    fun loopbackSocketExchange() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val received = LinkedBlockingQueue<FrameCodec.Frame>()
        val serverThread = thread {
            server.accept().use { s ->
                val inp = s.getInputStream()
                repeat(3) { received.add(FrameCodec.read(inp)) }
            }
        }
        Socket("127.0.0.1", server.localPort).use { c ->
            val out = c.getOutputStream()
            FrameCodec.writeControl(out, Msg.Hello("raum", "code", "fp", "client"))
            FrameCodec.writeControl(out, Msg.Welcome(16000, 1))
            FrameCodec.writeAudio(out, 7, 700, shortArrayOf(1, -2, 32767, -32768))
        }
        val f1 = received.poll(5, TimeUnit.SECONDS)
        val f2 = received.poll(5, TimeUnit.SECONDS)
        val f3 = received.poll(5, TimeUnit.SECONDS)
        serverThread.join(5000)
        server.close()
        assertEquals(FrameCodec.Frame.Control(Msg.Hello("raum", "code", "fp", "client")), f1)
        assertEquals(FrameCodec.Frame.Control(Msg.Welcome(16000, 1)), f2)
        val audio = f3 as? FrameCodec.Frame.Audio
        assertTrue(audio != null, "drittes Frame muss Audio sein")
        assertEquals(7, audio!!.seq)
        assertContentEquals(shortArrayOf(1, -2, 32767, -32768), audio.pcm)
    }

    private class TrickleInputStream(private val data: ByteArray) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            b[off] = data[pos++]
            return 1
        }
    }
}
