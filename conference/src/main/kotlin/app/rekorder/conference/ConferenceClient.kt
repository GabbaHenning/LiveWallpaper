package app.rekorder.conference

import app.rekorder.dsp.ClockSync
import java.io.InputStream
import java.io.OutputStream
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Teilnehmer-Seite des Konferenzmodus: verbindet sich per TLS (Fingerabdruck-Pinning), macht den
 * Handshake (Hello/Welcome), synchronisiert die Uhr (Ping/Pong + [ClockSync]) und streamt Audio-Frames.
 */
class ConferenceClient(
    private val room: String,
    private val code: String,
    private val expectedFp: String,
    private val clientName: String,
) {
    private var socket: SSLSocket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    private val writeLock = Any() // Audio-Thread und Bye/Stop dürfen nicht parallel schreiben

    var assignedId = -1
        private set

    @Volatile
    var offsetMs = 0.0
        private set

    /** Verbindet und führt den Handshake aus; wirft bei Reject oder falschem Fingerabdruck. */
    fun connect(info: RoomInfo) {
        val s = Tls.clientSocket(Tls.clientContext(expectedFp), info.host, info.port)
        socket = s
        inp = s.getInputStream()
        out = s.getOutputStream()
        synchronized(writeLock) {
            FrameCodec.writeControl(out!!, Msg.Hello(room, code, expectedFp, clientName))
        }
        when (val resp = (FrameCodec.read(inp!!) as FrameCodec.Frame.Control).msg) {
            is Msg.Welcome -> assignedId = resp.assignedId
            is Msg.Reject -> {
                close()
                throw ProtocolException("Beitritt abgelehnt: ${resp.reason}")
            }
            else -> {
                close()
                throw ProtocolException("Unerwartete Antwort vom Server: $resp")
            }
        }
    }

    /**
     * Misst die Laufzeit zum Master (NTP-artig, [rounds] Messungen, beste gewinnt) und meldet die
     * halbe Round-Trip-Zeit als Startverzögerung per [Msg.Sync]. Der Client zählt seine Audio-Zeitstempel
     * ab dem eigenen Aufnahmestart (nach Eingang von START) – deshalb ist der nötige Versatz die
     * START-Latenz ≈ delay/2, NICHT der Uhrenversatz (der fällt heraus).
     */
    fun syncClock(rounds: Int = 3) {
        val samples = (1..rounds).map {
            val t0 = System.currentTimeMillis()
            synchronized(writeLock) { FrameCodec.writeControl(out!!, Msg.Ping(t0)) }
            val pong = (FrameCodec.read(inp!!) as FrameCodec.Frame.Control).msg as Msg.Pong
            val t3 = System.currentTimeMillis()
            Sync.sample(t0, pong.t1, pong.t1, t3)
        }
        offsetMs = Sync.startLatencyMs(samples)
        synchronized(writeLock) { FrameCodec.writeControl(out!!, Msg.Sync(offsetMs)) }
    }

    /**
     * Hintergrund-Thread, der eingehende Control-Nachrichten (z. B. START/STOP vom Master) meldet.
     * Muss nach [syncClock] gestartet werden, damit nicht zwei Threads vom selben Stream lesen.
     */
    fun listen(onControl: (Msg) -> Unit) {
        thread(name = "conf-listen") {
            try {
                while (true) {
                    val f = FrameCodec.read(inp!!)
                    if (f is FrameCodec.Frame.Control) onControl(f.msg)
                }
            } catch (_: Exception) {
                // Verbindung beendet.
            }
        }
    }

    fun sendAudio(seq: Int, timestampMs: Int, pcm: ShortArray) {
        synchronized(writeLock) { FrameCodec.writeAudio(out!!, seq, timestampMs, pcm) }
    }

    /** Sendet einen Ping (Antwort-Pong landet im [listen]-Callback). */
    fun ping(t: Long) {
        synchronized(writeLock) { FrameCodec.writeControl(out!!, Msg.Ping(t)) }
    }

    fun start(t0: Long) = synchronized(writeLock) { FrameCodec.writeControl(out!!, Msg.Start(t0)) }

    fun stop(t0: Long) = synchronized(writeLock) { FrameCodec.writeControl(out!!, Msg.Stop(t0)) }

    fun bye() {
        synchronized(writeLock) { runCatching { FrameCodec.writeControl(out!!, Msg.Bye) } }
        close()
    }

    fun close() {
        runCatching { socket?.close() }
    }
}
