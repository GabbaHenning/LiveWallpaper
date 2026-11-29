package app.rekorder.conference

import app.rekorder.dsp.Wav
import java.io.File
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests aus dem Review-Testplan (PR #2, Kommentar von Claude):
 * B1 zweite Aufnahme pro Raum blockiert, B2 Watchdog feuert genau einmal,
 * B3 parallele stopAll() liefern genau einen Mix, B4 parallele Socket-Writes bleiben lesbar,
 * B5 Handshake-Timeout, B6 Gap-Grenzen (60 s gefüllt / 60 s+1 ms gekürzt, einmal geloggt),
 * B7 Track-Obergrenze.
 */
class ReviewTest {

    private fun newServer(dir: File, configure: ConferenceServer.() -> Unit = {}): ConferenceServer {
        val events = CopyOnWriteArrayList<String>()
        val s = ConferenceServer("raum", "code", 16000, dir, onEvent = { events.add(it) })
        s.configure()
        return s
    }

    private fun connectClient(server: ConferenceServer): Pair<ConferenceClient, RoomInfo> {
        val info = server.start().copy(host = "127.0.0.1")
        val client = ConferenceClient("raum", "code", info.fp, "tester")
        client.connect(info)
        client.syncClock()
        return client to info
    }

    @Test
    fun `B1 - nach stopAll erzeugt broadcastStart keine neue Spur und Mix bleibt derselbe`() {
        val dir = createTempDirectory("b1").toFile()
        try {
            val server = newServer(dir)
            val (client, _) = connectClient(server)
            client.sendAudio(0, 0, shortArrayOf(111, 222))
            val mix1 = server.stopAll()
            assertNotNull(mix1)
            val bytes1 = mix1!!.readBytes()
            val tracksAfterFirst = dir.listFiles { f -> f.name.startsWith("track_") }?.size ?: 0
            assertEquals(1, tracksAfterFirst)

            // "Zweite Aufnahme" versuchen: Server läuft nicht mehr, broadcastStart darf nichts erzeugen
            server.broadcastStart(System.currentTimeMillis())
            runCatching { client.sendAudio(1, 0, shortArrayOf(999)) } // Socket ist zu – egal
            val mix2 = server.stopAll()
            assertSame(mix1, mix2)
            assertEquals(bytes1.size, mix2!!.readBytes().size)
            assertEquals(1, dir.listFiles { f -> f.name.startsWith("track_") }?.size)
            assertEquals(1, dir.listFiles { f -> f.name.startsWith("mix_") }?.size)
            client.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B2 - Watchdog ruft onMaxDuration genau einmal auf`() {
        val dir = createTempDirectory("b2").toFile()
        try {
            val count = AtomicInteger(0)
            val latch = CountDownLatch(1)
            val server = ConferenceServer(
                "raum", "code", 16000, dir,
                maxDurationMs = 1500,
                onMaxDuration = { count.incrementAndGet(); latch.countDown() },
            )
            server.start()
            server.broadcastStart(System.currentTimeMillis())
            assertTrue(latch.await(6, TimeUnit.SECONDS), "onMaxDuration wurde nicht aufgerufen")
            Thread.sleep(2500) // Watchdog darf nicht erneut feuern
            assertEquals(1, count.get())
            server.stopAll()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B3 - parallele stopAll-Aufrufe liefern genau eine Mix-Datei und dasselbe Ergebnis`() {
        val dir = createTempDirectory("b3").toFile()
        try {
            val server = newServer(dir)
            val (client, _) = connectClient(server)
            client.sendAudio(0, 0, shortArrayOf(42, 43, 44))
            val results = arrayOfNulls<File?>(2)
            val threads = (0..1).map { i ->
                thread { results[i] = server.stopAll() }
            }
            threads.forEach { it.join(10000) }
            assertNotNull(results[0])
            assertSame(results[0], results[1])
            assertEquals(1, dir.listFiles { f -> f.name.startsWith("mix_") }?.size)
            client.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B4 - Ping-Antworten und START gleichzeitig bleiben alle lesbar`() {
        val dir = createTempDirectory("b4").toFile()
        try {
            val server = newServer(dir)
            val (client, _) = connectClient(server)
            val pongs = AtomicInteger(0)
            val starts = AtomicInteger(0)
            val error = AtomicReference<Throwable?>(null)
            client.listen { msg ->
                when (msg.type) {
                    "pong" -> pongs.incrementAndGet()
                    "start" -> starts.incrementAndGet()
                    else -> if (error.get() == null) error.set(AssertionError("unerwartet: $msg"))
                }
            }
            val pings = 50
            thread {
                repeat(pings) {
                    try {
                        client.ping(System.currentTimeMillis())
                    } catch (_: Exception) {
                    }
                }
            }
            thread { server.broadcastStart(System.currentTimeMillis()) }
            val deadline = System.currentTimeMillis() + 8000
            while (System.currentTimeMillis() < deadline) {
                if (pongs.get() >= pings && starts.get() >= 1) break
                Thread.sleep(20)
            }
            assertEquals(null, error.get())
            assertTrue(pongs.get() >= pings, "nicht alle Pongs angekommen: ${pongs.get()}")
            assertTrue(starts.get() >= 1, "START fehlt")
            server.stopAll()
            client.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B5 - Verbindung ohne Hello wird nach handshakeTimeoutMs beendet`() {
        val dir = createTempDirectory("b5").toFile()
        try {
            val latch = CountDownLatch(1)
            val server = ConferenceServer(
                "raum", "code", 16000, dir,
                onEvent = { if (it.startsWith("Verbindungsfehler")) latch.countDown() },
                handshakeTimeoutMs = 300,
            )
            val info = server.start()
            Socket("127.0.0.1", info.port).use { raw ->
                // nichts senden, Socket offen halten -> Server muss per soTimeout abbrechen
                assertTrue(latch.await(4, TimeUnit.SECONDS), "Handler wurde nicht per Timeout beendet")
            }
            server.stopAll()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B6 - Lücke genau 60 s wird gefüllt, 60 s + 1 ms wird gekürzt und nur einmal geloggt`() {
        val dir = createTempDirectory("b6").toFile()
        try {
            val clamped = mutableListOf<Long>()
            // sampleRate 1000 -> 1 ms = 1 Sample, Rechnen trivial
            val w = SpoolWriter(File(dir, "t.pcm"), sampleRate = 1000, onGapClamped = { clamped.add(it) })
            w.writeFrame(0, shortArrayOf(1)) // written = 1
            w.writeFrame(60_000, shortArrayOf(2)) // gap 59.999 <= 60.000 -> gefüllt
            assertEquals(60_001, w.samplesWritten())
            assertTrue(clamped.isEmpty())
            w.writeFrame(120_002, shortArrayOf(3)) // gap 60.001 > 60.000 -> gekürzt, geloggt
            assertEquals(1, clamped.size)
            assertEquals(60_001, clamped[0])
            w.writeFrame(999_999, shortArrayOf(4)) // weiterer Riesensprung -> gekürzt, aber nicht erneut geloggt
            assertEquals(1, clamped.size)
            w.close()
            // nach frame3 written=120002; frame4 (ts=999999) wird auf written+60000=180002 gekürzt + 1 Sample
            assertEquals(180_003, File(dir, "t.pcm").length() / 2)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `B7 - Spur wird bei maxTrackMs abgeschnitten`() {
        val dir = createTempDirectory("b7").toFile()
        try {
            val w = SpoolWriter(File(dir, "t.pcm"), sampleRate = 1000, maxTrackMs = 100)
            w.writeFrame(0, ShortArray(80) { 7 })
            w.writeFrame(80, ShortArray(80) { 9 }) // nur 20 passen noch
            assertEquals(100, w.samplesWritten())
            w.writeFrame(100, ShortArray(50) { 1 }) // komplett jenseits der Grenze -> verworfen
            assertEquals(100, w.samplesWritten())
            w.close()
            val data = File(dir, "t.pcm").readBytes()
            assertEquals(200, data.size)
            assertEquals(7, (data[0].toInt() and 0xFF or (data[1].toInt() shl 8)).toShort())
            assertEquals(9, (data[198].toInt() and 0xFF or (data[199].toInt() shl 8)).toShort())
        } finally {
            dir.deleteRecursively()
        }
    }
}
