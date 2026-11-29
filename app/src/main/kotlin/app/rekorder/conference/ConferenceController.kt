package app.rekorder.conference

import android.content.Context
import android.os.Build
import app.rekorder.AppLog
import app.rekorder.Recordings
import app.rekorder.audio.AudioCapture
import app.rekorder.dsp.Wav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Orchestriert den Konferenzmodus in der App: Raum erstellen/beitreten, Aufnahme starten/stoppen,
 * Mischen. Alle Funktionen laufen auf Dispatchers.IO (nie auf dem Hauptthread).
 *
 * Lebenszyklus: **eine Aufnahme pro Raum** – nach stopRecording() ist der Raum fertig (Ergebnis +
 * Verlassen in der UI), Server/Sessions/Spools werden nicht wiederverwendet.
 *
 * Ablauf: Master erstellt Raum (QR mit host/port/room/code/fp) → Teilnehmer joinen per QR/Link →
 * Master startet Aufnahme (broadcast START) → Teilnehmer streamen PCM-Frames (16 kHz mono) →
 * Master stoppt (stopAll) → gemischte WAV landet in recordings/.
 */
object ConferenceController {
    enum class Role { NONE, MASTER, CLIENT }
    enum class Status { IDLE, CONNECTING, IN_ROOM, RECORDING }

    const val SAMPLE_RATE = 16000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _role = MutableStateFlow(Role.NONE)
    val role: StateFlow<Role> = _role.asStateFlow()
    private val _status = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = _status.asStateFlow()
    private val _roomInfo = MutableStateFlow<RoomInfo?>(null)
    val roomInfo: StateFlow<RoomInfo?> = _roomInfo.asStateFlow()
    private val _participants = MutableStateFlow<List<String>>(emptyList())
    val participants: StateFlow<List<String>> = _participants.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()
    private val _resultFile = MutableStateFlow<File?>(null)
    val resultFile: StateFlow<File?> = _resultFile.asStateFlow()

    private var appContext: Context? = null
    private var server: ConferenceServer? = null
    private var client: ConferenceClient? = null
    private var capture: AudioCapture? = null
    private var spoolDir: File? = null
    private var seq = 0
    private var sentSamples = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Zeigt eine Nachricht im Konferenz-Hub an (z. B. Beitrittsfehler nach QR-Scan). */
    fun notify(msg: String) {
        _message.value = msg
    }

    suspend fun createRoom() = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext
        runCatching { server?.stopAll() } // Doppelklick auf „Raum erstellen" räumt alten Server auf
        spoolDir?.deleteRecursively()
        val room = "Raum ${(1000..9999).random()}"
        val code = (100000..999999).random().toString()
        val dir = File(ctx.cacheDir, "conference_${System.currentTimeMillis()}").apply { mkdirs() }
        val s = ConferenceServer(
            room = room,
            code = code,
            sampleRate = SAMPLE_RATE,
            spoolDir = dir,
            onEvent = { ev ->
                AppLog.log("CONF", ev)
                _message.value = ev
                server?.let { sv -> scope.launch { _participants.value = sv.participants().map { it.second } } }
            },
            onMaxDuration = { scope.launch { stopRecording() } }, // Watchdog: Master-Aufnahme mitstoppen
            onGapClamped = { ms -> AppLog.log("CONF", "Zeitsprung ${ms} ms gekürzt (Loglücke)") },
        )
        val info = s.start()
        server = s
        spoolDir = dir
        _roomInfo.value = info
        _role.value = Role.MASTER
        _status.value = Status.IN_ROOM
        _resultFile.value = null
        AppLog.log("CONF", "Raum erstellt: $room auf Port ${info.port}")
    }

    /** Wirft nichts; liefert false und setzt eine Fehlermeldung, wenn der Beitritt fehlschlägt. */
    suspend fun join(uri: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val info = RoomInfo.fromUri(uri.trim())
            val c = ConferenceClient(info.room, info.code, info.fp, Build.MODEL ?: "Gerät")
            try {
                c.connect(info)
                c.syncClock()
            } catch (e: Exception) {
                c.close() // Socket schließen, auch wenn syncClock fehlschlägt
                throw e
            }
            client = c
            _roomInfo.value = info
            _role.value = Role.CLIENT
            _status.value = Status.IN_ROOM
            _resultFile.value = null
            c.listen { msg ->
                when (msg) {
                    is Msg.Start -> startClientCapture()
                    is Msg.Stop -> stopClientCapture()
                    else -> {}
                }
            }
            AppLog.log("CONF", "Beigetreten: ${info.room} als #${c.assignedId}, Offset ${c.offsetMs} ms")
            true
        } catch (e: Exception) {
            AppLog.error("CONF", "Beitritt fehlgeschlagen", e)
            _message.value = "Beitritt fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
            false
        }
    }

    /** Nur im Master, nur wenn noch keine Aufnahme fertig ist (eine Aufnahme pro Raum). */
    suspend fun startRecording() = withContext(Dispatchers.IO) {
        if (_role.value != Role.MASTER) return@withContext
        if (_status.value != Status.IN_ROOM || _resultFile.value != null) return@withContext
        server?.broadcastStart(System.currentTimeMillis())
        startMasterCapture()
        _status.value = Status.RECORDING
        _elapsedMs.value = 0L
    }

    suspend fun stopRecording() = withContext(Dispatchers.IO) {
        runCatching { capture?.stop() }
        capture = null
        if (_role.value == Role.MASTER) {
            val mixed = server?.stopAll(listOfNotNull(masterTrackFile()))
            if (mixed != null) {
                val ctx = appContext ?: return@withContext
                val target = Recordings.newFile(ctx)
                mixed.copyTo(target, overwrite = true)
                _resultFile.value = target
                AppLog.log("CONF", "Konferenz-Mix gespeichert: ${target.name}")
            }
        }
        _status.value = Status.IN_ROOM
        _elapsedMs.value = 0L
    }

    /** Verlässt den Raum. Master mit laufender Aufnahme: speichert vorher (nicht verwerfen). */
    suspend fun leave() = withContext(Dispatchers.IO) {
        if (_role.value == Role.MASTER && _status.value == Status.RECORDING) {
            stopRecording()
        }
        runCatching { capture?.stop() }
        capture = null
        runCatching { client?.bye() }
        client = null
        if (_role.value == Role.MASTER) {
            runCatching { server?.stopAll() }
        }
        server = null
        cleanupCache()
        _role.value = Role.NONE
        _status.value = Status.IDLE
        _roomInfo.value = null
        _participants.value = emptyList()
        _resultFile.value = null
        _elapsedMs.value = 0L
    }

    /** Löscht Spool-/Mix-/Master-Dateien aus dem Cache. */
    private fun cleanupCache() {
        val ctx = appContext ?: return
        spoolDir?.deleteRecursively()
        spoolDir = null
        File(ctx.cacheDir, "conf_master.wav").delete()
        File(ctx.cacheDir, "conf_client.wav").delete()
        File(ctx.cacheDir, "track_master.pcm").delete()
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("selftest_") }?.forEach { it.deleteRecursively() }
    }

    private fun startMasterCapture() {
        val ctx = appContext ?: return
        val f = File(ctx.cacheDir, "conf_master.wav")
        val cap = AudioCapture(f, SAMPLE_RATE, onLevel = {}, onElapsed = { _elapsedMs.value = it })
        cap.start()
        capture = cap
    }

    private fun startClientCapture() {
        val ctx = appContext ?: return
        val c = client ?: return
        seq = 0
        sentSamples = 0L
        _status.value = Status.RECORDING
        _elapsedMs.value = 0L
        val f = File(ctx.cacheDir, "conf_client.wav")
        val cap = AudioCapture(
            file = f,
            sampleRate = SAMPLE_RATE,
            onLevel = {},
            onElapsed = { _elapsedMs.value = it },
            onPcm = { buf, n ->
                val copy = buf.copyOf(n)
                val ts = (sentSamples * 1000 / SAMPLE_RATE).toInt()
                sentSamples += n
                try {
                    c.sendAudio(seq++, ts, copy)
                } catch (e: Exception) {
                    AppLog.error("CONF", "Audio-Frame senden fehlgeschlagen", e)
                }
            },
        )
        cap.start()
        capture = cap
    }

    private fun stopClientCapture() {
        runCatching { capture?.stop() }
        capture = null
        runCatching { client?.bye() }
        _status.value = Status.IN_ROOM
        _elapsedMs.value = 0L
    }

    /** Eigene Master-Aufnahme (WAV) per Stream in eine Roh-PCM-Spur kopieren (nicht komplett laden). */
    private fun masterTrackFile(): BlockMixer.TrackFile? {
        val ctx = appContext ?: return null
        val wav = File(ctx.cacheDir, "conf_master.wav")
        if (!wav.exists() || wav.length() <= Wav.HEADER_SIZE) return null
        val pcm = File(ctx.cacheDir, "track_master.pcm")
        RandomAccessFile(wav, "r").use { src ->
            src.seek(Wav.HEADER_SIZE.toLong()) // WavWriter schreibt immer den 44-Byte-Standard-Header
            pcm.outputStream().use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        return BlockMixer.TrackFile(pcm, 0)
    }
}
