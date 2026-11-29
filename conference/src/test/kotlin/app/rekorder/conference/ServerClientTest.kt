package app.rekorder.conference

import app.rekorder.dsp.Wav
import java.io.File
import javax.net.ssl.SSLHandshakeException
import kotlin.io.path.createTempDirectory
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ServerClientTest {

    @Test
    fun fullSessionOverLoopbackTls() {
        val dir = createTempDirectory("conf").toFile()
        try {
            val server = ConferenceServer(room = "raum", code = "geheim", spoolDir = dir)
            val info = server.start()
            assertTrue(info.port > 0)
            assertEquals(64, info.fp.length)
            assertEquals(info, RoomInfo.fromUri(info.toUri()))

            val loopback = info.copy(host = "127.0.0.1")
            val client = ConferenceClient("raum", "geheim", info.fp, "client1")
            client.connect(loopback)
            assertTrue(client.assignedId > 0)

            client.syncClock()
            client.sendAudio(1, 0, shortArrayOf(1000, -1000, 500))
            client.sendAudio(2, 100, shortArrayOf(200, 300))

            val mixed = server.stopAll()
            assertNotNull(mixed)
            val data = Wav.read(mixed!!)
            assertEquals(16000, data.sampleRate)
            // Exakt: Versatz ist die Startverzögerung (RTT/2, >= 0); Länge und Position müssen stimmen
            val offSamples = (client.offsetMs.roundToInt().toLong() * 16000 / 1000).toInt()
            assertEquals(1602 + offSamples, data.samples.size)
            assertContentEquals(
                shortArrayOf(1000, -1000, 500),
                data.samples.copyOfRange(offSamples, offSamples + 3),
            )
            client.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun wrongCodeIsRejected() {
        val dir = createTempDirectory("conf").toFile()
        try {
            val server = ConferenceServer(room = "raum", code = "geheim", spoolDir = dir)
            val info = server.start()
            val client = ConferenceClient("raum", "falsch", info.fp, "x")
            assertFailsWith<ProtocolException> { client.connect(info.copy(host = "127.0.0.1")) }
            server.stopAll()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun wrongFingerprintFailsTlsHandshake() {
        val dir = createTempDirectory("conf").toFile()
        try {
            val server = ConferenceServer(room = "raum", code = "geheim", spoolDir = dir)
            val info = server.start()
            val client = ConferenceClient("raum", "geheim", "00".repeat(32), "x")
            assertFailsWith<SSLHandshakeException> { client.connect(info.copy(host = "127.0.0.1")) }
            server.stopAll()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun containsSubarray(haystack: ShortArray, needle: ShortArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
