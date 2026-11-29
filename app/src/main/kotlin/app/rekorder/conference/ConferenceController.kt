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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Orchestriert den Konferenzmodus in der App: Raum erstellen/beitreten, Aufnahme starten/stoppen,
 * Mischen. Status läuft über StateFlows, die Screens beobachten.
 *
 * Ablauf: Master erstellt Raum (QR mit host/port/room/code/fp) → Teilnehmer joinen per Link →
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
    private var seq = 0
    private var sentSamples = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Zeigt eine Nachricht im Konferenz-Hub an (z. B. Beitrittsfehler nach QR-Scan). */
    fun notify(msg: String) {
        _message.value = msg
    }

    fun createRoom() {
        val ctx = appContext ?: return
        val room = "Raum ${(1000..9999).random()}"
        val code = (100000..999999).random().toString()
        val dir = File(ctx.cacheDir, "conference_${System.currentTimeMillis()}").apply { mkdirs() }
        val s = ConferenceServer(room, code, SAMPLE_RATE, dir) { ev ->
            AppLog.log("CONF", ev)
            _message.value = ev
            server?.let { sv -> scope.launch { _participants.value = sv.participants().map { it.second } } }
        }
        val info = s.start()
        server = s
        _roomInfo.value = info
        _role.value = Role.MASTER
        _status.value = Status.IN_ROOM
        AppLog.log("CONF", "Raum erstellt: $room auf Port ${info.port}")
    }

    /** Wirft ProtocolException (Reject) oder SSLHandshakeException (falscher Fingerabdruck). */
    fun join(uri: String) {
        val info = RoomInfo.fromUri(uri.trim())
        val c = ConferenceClient(info.room, info.code, info.fp, Build.MODEL ?: "Gerät")
        c.connect(info)
        c.syncClock()
        client = c
        _roomInfo.value = info
        _role.value = Role.CLIENT
        _status.value = Status.IN_ROOM
        c.listen { msg ->
            when (msg) {
                is Msg.Start -> startClientCapture()
                is Msg.Stop -> stopClientCapture()
                else -> {}
            }
        }
        AppLog.log("CONF", " beigetreten: ${info.room} als #${c.assignedId}, Offset ${c.offsetMs} ms")
    }

    fun startRecording() {
        if (_role.value == Role.MASTER) {
            server?.broadcastStart(System.currentTimeMillis())
            startMasterCapture()
        }
        _status.value = Status.RECORDING
        _elapsedMs.value = 0L
    }

    fun stopRecording() {
        runCatching { capture?.stop() }
        capture = null
        if (_role.value == Role.MASTER) {
            val mixed = server?.stopAll(listOfNotNull(masterTrackFile()))
            if (mixed != null) {
                val ctx = appContext ?: return
                val target = Recordings.newFile(ctx)
                mixed.copyTo(target, overwrite = true)
                _resultFile.value = target
                AppLog.log("CONF", "Konferenz-Mix gespeichert: ${target.name}")
            }
        }
        _status.value = Status.IN_ROOM
        _elapsedMs.value = 0L
    }

    fun leave() {
        runCatching { capture?.stop() }
        capture = null
        runCatching { client?.bye() }
        client = null
        if (_role.value == Role.MASTER) {
            runCatching { server?.stopAll() }
        }
        server = null
        _role.value = Role.NONE
        _status.value = Status.IDLE
        _roomInfo.value = null
        _participants.value = emptyList()
        _resultFile.value = null
        _elapsedMs.value = 0L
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

    /** Eigene Master-Aufnahme (WAV) als Roh-PCM-Spur mit Offset 0 fürs Mischen. */
    private fun masterTrackFile(): BlockMixer.TrackFile? {
        val ctx = appContext ?: return null
        val wav = File(ctx.cacheDir, "conf_master.wav")
        if (!wav.exists()) return null
        val data = Wav.read(wav)
        val pcm = File(ctx.cacheDir, "track_master.pcm")
        val bb = ByteBuffer.allocate(data.samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in data.samples) bb.putShort(s)
        pcm.writeBytes(bb.array())
        return BlockMixer.TrackFile(pcm, 0)
    }
}
