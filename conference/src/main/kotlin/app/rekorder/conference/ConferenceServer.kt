package app.rekorder.conference

import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Master-Seite des Konferenzmodus: TLS-Server im LAN, nimmt Teilnehmer auf, spoolt deren Audio
 * in Dateien (siehe [SpoolWriter]) und mischt beim Stopp blockweise zu einer WAV (siehe [BlockMixer]).
 *
 * Maximale Dauer: [MAX_DURATION_MS] (2 h) – danach wird automatisch gestoppt.
 */
class ConferenceServer(
    val room: String,
    val code: String,
    val sampleRate: Int = 16000,
    val spoolDir: File,
    val maxDurationMs: Long = MAX_DURATION_MS,
    val onEvent: (String) -> Unit = {},
) {
    companion object {
        const val MAX_DURATION_MS = 2L * 3600 * 1000
    }

    private val cert = Tls.generateRoomCert()
    private var sslServer: SSLServerSocket? = null
    private val sessions = ConcurrentHashMap<Int, Session>()
    private val handlers = java.util.concurrent.CopyOnWriteArrayList<Thread>()
    private var acceptThread: Thread? = null
    private var nextId = 1
    private val idLock = Any()

    @Volatile
    var running = false
        private set

    private var startedAt = 0L

    val fingerprint: String get() = cert.fingerprint

    inner class Session(val id: Int, val name: String, val socket: SSLSocket, val out: OutputStream) {
        val spool = SpoolWriter(File(spoolDir, "track_$id.pcm"), sampleRate)
        @Volatile
        var offsetMs = 0.0
    }

    /** Startet den Server auf einem freien Port; liefert die RoomInfo fürs QR-Code. */
    fun start(): RoomInfo {
        spoolDir.mkdirs()
        val ss = Tls.serverSocket(Tls.serverContext(cert), 0)
        sslServer = ss
        running = true
        startedAt = System.currentTimeMillis()
        acceptThread = thread(name = "conf-accept") { acceptLoop(ss) }
        return RoomInfo(hostAddress(), ss.localPort, room, code, cert.fingerprint)
    }

    private fun hostAddress(): String {
        val nis = NetworkInterface.getNetworkInterfaces()
        while (nis.hasMoreElements()) {
            val n = nis.nextElement()
            if (!n.isUp || n.isLoopback) continue
            val addrs = n.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                if (a is Inet4Address && a.isSiteLocalAddress) return a.hostAddress
            }
        }
        return "127.0.0.1"
    }

    private fun acceptLoop(ss: SSLServerSocket) {
        while (running) {
            try {
                val s = ss.accept() as SSLSocket
                thread(name = "conf-client") { handle(s) }.also { handlers.add(it) }
            } catch (e: Exception) {
                if (running) onEvent("accept-Fehler: ${e.message}")
            }
        }
    }

    private fun handle(socket: SSLSocket) {
        var session: Session? = null
        try {
            socket.startHandshake()
            val inp = socket.getInputStream()
            val out = socket.getOutputStream()
            val hello = (FrameCodec.read(inp) as? FrameCodec.Frame.Control)?.msg as? Msg.Hello
            if (hello == null) {
                runCatching { socket.close() }
                return
            }
            if (hello.room != room || hello.code != code) {
                FrameCodec.writeControl(out, Msg.Reject("falscher Raum oder Code"))
                runCatching { socket.close() }
                return
            }
            val id = synchronized(idLock) { nextId++ }
            session = Session(id, hello.clientName, socket, out)
            sessions[id] = session
            FrameCodec.writeControl(out, Msg.Welcome(sampleRate, id))
            onEvent("Teilnehmer $id (${hello.clientName}) beigetreten")
            while (running) {
                when (val f = FrameCodec.read(inp)) {
                    is FrameCodec.Frame.Control -> when (val m = f.msg) {
                        is Msg.Ping -> FrameCodec.writeControl(out, Msg.Pong(m.t, System.currentTimeMillis()))
                        is Msg.Sync -> session.offsetMs = m.offsetMs
                        is Msg.Bye -> return
                        else -> {}
                    }
                    is FrameCodec.Frame.Audio -> {
                        if (System.currentTimeMillis() - startedAt < maxDurationMs) {
                            session.spool.writeFrame(f.timestampMs, f.pcm)
                        }
                    }
                }
            }
        } catch (_: EOFException) {
            // Teilnehmer hat getrennt.
        } catch (e: Exception) {
            onEvent("Verbindungsfehler: ${e.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Aktuelle Teilnehmer als (id, Name), sortiert nach Beitrittsreihenfolge. */
    fun participants(): List<Pair<Int, String>> =
        sessions.values.sortedBy { it.id }.map { it.id to it.name }

    /** Sendet START an alle verbundenen Teilnehmer. */
    fun broadcastStart(t0: Long) {
        sessions.values.forEach { s ->
            runCatching { FrameCodec.writeControl(s.out, Msg.Start(t0)) }
        }
    }

    /**
     * Stoppt alle Verbindungen und mischt die gespoolten Spuren zu einer WAV-Datei.
     * [extraTracks] sind zusätzliche Spuren (z. B. die eigene Aufnahme des Masters).
     * Liefert die Datei oder null, wenn keine Spuren vorhanden sind.
     */
    fun stopAll(extraTracks: List<BlockMixer.TrackFile> = emptyList()): File? {
        sessions.values.forEach { s ->
            runCatching { FrameCodec.writeControl(s.out, Msg.Stop(System.currentTimeMillis())) }
        }
        // Erst Handler joinen, damit bereits gesendete Audio-Frames noch gelesen und gespoolt werden
        // (sofortiges Schließen der Sockets würde ungelesene Daten per RST verwerfen).
        handlers.forEach { it.join(2000) }
        running = false
        sessions.values.forEach { s -> runCatching { s.socket.close() } }
        runCatching { sslServer?.close() }
        acceptThread?.join(2000)

        val tracks = sessions.values.map { s ->
            s.spool.close()
            BlockMixer.TrackFile(s.spool.file, Sync.offsetSamples(s.offsetMs, sampleRate))
        }.filter { it.samples > 0 } + extraTracks.filter { it.samples > 0 }
        if (tracks.isEmpty()) return null

        val shift = -tracks.minOf { it.offsetSamples }.coerceAtMost(0)
        val shifted = tracks.map { BlockMixer.TrackFile(it.file, it.offsetSamples + shift) }
        val out = File(spoolDir, "mix_${System.currentTimeMillis()}.wav")
        BlockMixer.mixToWav(shifted, sampleRate, out)
        onEvent("Gemischt: ${out.name}")
        return out
    }
}
