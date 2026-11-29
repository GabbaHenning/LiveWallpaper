package app.rekorder

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Alle Einstellungen der App. Standardwerte gelten bei der ersten Nutzung. */
data class RecorderSettings(
    /** Taschenlampe während der Aufnahme langsam blinken lassen. */
    val torchBlink: Boolean = false,
    /** Abstand zwischen zwei Blinks in Sekunden. */
    val torchIntervalSec: Float = 3f,
    /** Farbiger Ring am oberen Bildschirmrand (Position der Frontkamera) während der Aufnahme. */
    val statusRing: Boolean = false,
    val ringColor: Int = 0xFFE53935.toInt(),
    val ringSizeDp: Float = 56f,
    /** Abstand des Rings vom oberen Bildschirmrand in dp. */
    val ringTopDp: Float = 10f,
    /** Abtastrate: 44100 für Musik, 16000 für Sprache (kleinere Dateien). */
    val sampleRate: Int = 44100,
)

/** Speichert Einstellungen lokal auf dem Gerät. Die App braucht dafür kein Internet. */
object SettingsStore {
    private const val PREFS = "rekorder_settings"

    private val _settings = MutableStateFlow(RecorderSettings())
    val settings: StateFlow<RecorderSettings> = _settings.asStateFlow()

    @Volatile
    private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val p = prefs(context)
        val d = RecorderSettings()
        _settings.value = RecorderSettings(
            torchBlink = p.getBoolean("torchBlink", d.torchBlink),
            torchIntervalSec = p.getFloat("torchIntervalSec", d.torchIntervalSec),
            statusRing = p.getBoolean("statusRing", d.statusRing),
            ringColor = p.getInt("ringColor", d.ringColor),
            ringSizeDp = p.getFloat("ringSizeDp", d.ringSizeDp),
            ringTopDp = p.getFloat("ringTopDp", d.ringTopDp),
            sampleRate = p.getInt("sampleRate", d.sampleRate),
        )
        loaded = true
    }

    fun update(context: Context, transform: (RecorderSettings) -> RecorderSettings) {
        val s = transform(_settings.value)
        _settings.value = s
        prefs(context).edit()
            .putBoolean("torchBlink", s.torchBlink)
            .putFloat("torchIntervalSec", s.torchIntervalSec)
            .putBoolean("statusRing", s.statusRing)
            .putInt("ringColor", s.ringColor)
            .putFloat("ringSizeDp", s.ringSizeDp)
            .putFloat("ringTopDp", s.ringTopDp)
            .putInt("sampleRate", s.sampleRate)
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
