package app.rekorder.conference

import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Master-Seite des Konferenzmodus: TLS-Server im LAN, nimmt Teilnehmer auf, spoolt deren Audio
 * in Dateien (siehe [SpoolWriter]) und mischt beim Stopp blockweise zu einer WAV (siehe [BlockMixer]).
 *
 * Zeitstempel: Clients senden ms relativ zum eigenen Aufnahmestart (nach START); der Server rechnet
 * beim Spoolen in die Master-Zeit um (ts + Startverzögerung ≈ RTT/2 aus [Msg.Sync]). Der reine
 * Uhrenversatz (ClockSync offset) darf NICHT addiert werden – der fällt heraus. Beim Mix haben
 * daher alle Spuren Offset 0.
 *
 * Maximale Dauer: [MAX_DURATION_MS] (2 h) ab Aufnahmestart – danach ruft der Watchdog [onMaxDuration]
 * auf (der Controller stoppt dann die Aufnahme inkl. eigener Master-Spur via [stopAll]).
 * Eine Aufnahme pro Raum: [stopAll] ist idempotent und liefert bei erneutem Aufruf dasselbe Ergebnis.
 */
class ConferenceServer(
    val room: String,
    val code: String,
    val sampleRate: Int = 16000,
    val spoolDir: File,
    val maxDurationMs: Long = MAX_DURATION_MS,
    val onEvent: (String) -> Unit = {},
    val onMaxDuration: (() -> Unit)? = null,
    val onGapClamped: ((skippedMs: Long) -> Unit)? = null,
    val handshakeTimeoutMs: Int = HANDSHAKE_TIMEOUT_MS,
) {
    companion object {
        const val MAX_DURATION_MS = 2L * 3600 * 1000
        const val HANDSHAKE_TIMEOUT_MS = 15_000
    }

    private val cert = Tls.generateRoomCert()
    private var sslServer: SSLServerSocket? = null
    private val sessions = ConcurrentHashMap<Int, Session>()
    private val handlers = CopyOnWriteArrayList<Thread>()
    private var acceptThread: Thread? = null
    private var watchdogThread: Thread? = null
    private var nextId = 1
    private val idLock = Any()

    @Volatile
    var running = false
        private set

    @Volatile
    private var recordingStartedAtMs = 0L

    @Volatile
    private var lastMix: File? = null

    val fingerprint: String get() = cert.fingerprint

    inner class Session(val id: Int, val name: String, val socket: SSLSocket, val out: OutputStream) {
        val writeLock = Any() // alle Schreibzugriffe auf diesen Socket laufen darüber
        val spool = SpoolWriter(File(spoolDir, "track_$id.pcm"), sampleRate, onGapClamped = onGapClamped)
        @Volatile
        var offsetMs = 0.0
    }

    /** Startet den Server auf einem freien Port; liefert die RoomInfo fürs QR-Code. */
    fun start(): RoomInfo {
        spoolDir.mkdirs()
        val ss = Tls.serverSocket(Tls.serverContext(cert), 0)
        sslServer = ss
        running = true
        acceptThread = thread(name = "conf-accept") { acceptLoop(ss) }
        watchdogThread = thread(name = "conf-watchdog") { watchdogLoop() }
        return RoomInfo(hostAddress(), ss.localPort, room, code, cert.fingerprint)
    }

    /** Bevorzugt das WLAN-Interface, sonst erste Site-Local-IPv4, sonst Loopback. */
    private fun hostAddress(): String {
        data class Cand(val ifName: String, val addr: String)
        val cands = mutableListOf<Cand>()
        val nis = NetworkInterface.getNetworkInterfaces()
        while (nis.hasMoreElements()) {
            val n = nis.nextElement()
            if (!n.isUp || n.isLoopback) continue
            val addrs = n.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                if (a is Inet4Address && a.isSiteLocalAddress) cands.add(Cand(n.name, a.hostAddress))
            }
        }
        return cands.firstOrNull { it.ifName.startsWith("wlan") || it.ifName.startsWith("ap") }?.addr
            ?: cands.firstOrNull()?.addr
            ?: "127.0.0.1"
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

    /** Meldet nach [maxDurationMs] ab Aufnahmestart [onMaxDuration] (läuft nicht in einem Handler-Thread). */
    private fun watchdogLoop() {
        while (running) {
            val started = recordingStartedAtMs
            if (started > 0 && System.currentTimeMillis() - started > maxDurationMs) {
                onEvent("Maximale Dauer erreicht – stoppe automatisch")
                runCatching { onMaxDuration?.invoke() }
                break
            }
            Thread.sleep(1000)
        }
    }

    private fun handle(socket: SSLSocket) {
        var session: Session? = null
        try {
            socket.soTimeout = handshakeTimeoutMs // tote Gegenstellen ohne Hello hängen nicht ewig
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
            synchronized(session.writeLock) {
                FrameCodec.writeControl(out, Msg.Welcome(sampleRate, id))
            }
            socket.soTimeout = 0
            onEvent("Teilnehmer $id (${hello.clientName}) beigetreten")
            while (running) {
                when (val f = FrameCodec.read(inp)) {
                    is FrameCodec.Frame.Control -> when (val m = f.msg) {
                        is Msg.Ping -> synchronized(session.writeLock) {
                            FrameCodec.writeControl(out, Msg.Pong(m.t, System.currentTimeMillis()))
                        }
                        is Msg.Sync -> session.offsetMs = m.offsetMs
                        is Msg.Bye -> return
                        else -> {}
                    }
                    is FrameCodec.Frame.Audio -> {
                        // Client-Zeitstempel (relativ zu seinem Start) in Master-Zeit umrechnen
                        val tsMaster = (f.timestampMs + session.offsetMs.roundToInt()).coerceAtLeast(0)
                        session.spool.writeFrame(tsMaster, f.pcm)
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

    /** Sendet START an alle verbundenen Teilnehmer und merken wir uns den Aufnahmestart. */
    fun broadcastStart(t0: Long) {
        recordingStartedAtMs = System.currentTimeMillis()
        sessions.values.forEach { s ->
            synchronized(s.writeLock) {
                runCatching { FrameCodec.writeControl(s.out, Msg.Start(t0)) }
            }
        }
    }

    /**
     * Stoppt alle Verbindungen und mischt die gespoolten Spuren zu einer WAV-Datei.
     * Idempotent und gegen gleichzeitige Aufrufe (Watchdog vs. Stopp-Taste) gesichert:
     * erneuter/paralleler Aufruf liefert dasselbe Ergebnis. [extraTracks] = eigene Master-Spur (Offset 0).
     */
    @Synchronized
    fun stopAll(extraTracks: List<BlockMixer.TrackFile> = emptyList()): File? {
        if (!running && lastMix != null) return lastMix
        sessions.values.forEach { s ->
            synchronized(s.writeLock) {
                runCatching { FrameCodec.writeControl(s.out, Msg.Stop(System.currentTimeMillis())) }
            }
        }
        // Erst Handler joinen (Drain: Client antwortet auf STOP mit BYE und schließt),
        // dann Sockets schließen – sonst gehen ungelesene Frames per RST verloren.
        handlers.forEach { it.join(2000) }
        running = false
        sessions.values.forEach { s -> runCatching { s.socket.close() } }
        runCatching { sslServer?.close() }
        acceptThread?.join(2000)

        val tracks = sessions.values.map { s ->
            s.spool.close()
            BlockMixer.TrackFile(s.spool.file, 0) // Zeitstempel liegen bereits in Master-Zeit vor
        }.filter { it.samples > 0 } + extraTracks.filter { it.samples > 0 }
        if (tracks.isEmpty()) return null

        val out = File(spoolDir, "mix_${System.currentTimeMillis()}.wav")
        BlockMixer.mixToWav(tracks, sampleRate, out)
        lastMix = out
        onEvent("Gemischt: ${out.name}")
        return out
    }
}
