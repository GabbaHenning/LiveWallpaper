package app.rekorder.conference

import android.content.Context
import app.rekorder.AppLog
import app.rekorder.dsp.Wav
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Selbsttest ohne zweites Gerät: Master-Server und Client laufen auf 127.0.0.1 im selben
 * Prozess – aber mit echtem TLS über die Android-Runtime (Conscrypt), Fingerabdruck-Pinning,
 * ClockSync, Audio-Streaming und Block-Mix. Prüft, ob der Konferenz-Stack auf dem Gerät läuft.
 */
object ConferenceSelfTest {

    fun run(context: Context): String {
        val dir = File(context.cacheDir, "selftest_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            val server = ConferenceServer(room = "selbsttest", code = "123456", sampleRate = 16000, spoolDir = dir)
            val info = server.start().copy(host = "127.0.0.1")

            // Negativtest: falscher Fingerabdruck darf nicht durchgehen
            var pinningOk = false
            try {
                ConferenceClient("selbsttest", "123456", "00".repeat(32), "boese").connect(info)
            } catch (_: Exception) {
                pinningOk = true
            }

            val client = ConferenceClient("selbsttest", "123456", info.fp, "selbsttest-client")
            try {
                client.connect(info)
                client.syncClock()
                val frames = 10
                val block = 1600 // 100 ms bei 16 kHz
                for (i in 0 until frames) {
                    val pcm = ShortArray(block) { k ->
                        (sin(2 * PI * 440.0 * (i * block + k) / 16000.0) * 12000).toInt().toShort()
                    }
                    client.sendAudio(i, i * 100, pcm)
                }
                val mixed = server.stopAll()
                if (mixed == null) return "FEHLER: stopAll lieferte kein Mix-Ergebnis"
                val data = Wav.read(mixed)
                val peak = data.samples.maxOfOrNull { abs(it.toInt()) } ?: 0
                if (data.samples.isEmpty() || peak == 0) {
                    return "FEHLER: Mix ist leer (${data.samples.size} Samples, Peak $peak)"
                }
                AppLog.log("CONF", "Selbsttest OK: ${data.samples.size} Samples, Peak $peak")
                "OK: TLS+Pinning (Negativtest: ${if (pinningOk) "falscher Fingerabdruck abgelehnt" else "NEGATIVTEST FEHLGESCHLAGEN"}), " +
                    "ClockSync-Offset ${"%.1f".format(client.offsetMs)} ms, $frames Frames à 100 ms (Sinus 440 Hz) gestreamt, " +
                    "Mix = ${data.samples.size} Samples (Peak $peak)"
            } finally {
                client.close()
            }
        } catch (e: Exception) {
            AppLog.error("CONF", "Selbsttest fehlgeschlagen", e)
            "FEHLER: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            dir.deleteRecursively()
        }
    }
}
