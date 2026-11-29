package app.rekorder.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.rekorder.dsp.WavWriter
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Nimmt Mikrofon-Audio als 16-Bit-Mono auf und schreibt es direkt in eine WAV-Datei.
 * Während [paused] wird weiter gelesen (kein Pufferüberlauf), aber nichts gespeichert.
 */
class AudioCapture(
    private val file: File,
    private val sampleRate: Int,
    private val onLevel: (Float) -> Unit,
    private val onElapsed: (Long) -> Unit,
    private val onPcm: ((ShortArray, Int) -> Unit)? = null,
) {
    @Volatile
    var paused = false

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var writer: WavWriter? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        require(minBuf > 0) { "Abtastrate $sampleRate Hz wird nicht unterstützt" }
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            max(minBuf * 2, sampleRate / 2),
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon ist nicht verfügbar" }

        val w = WavWriter(file, sampleRate)
        try {
            record.startRecording()
        } catch (e: Exception) {
            record.release()
            w.close()
            throw e
        }
        writer = w
        running = true
        thread = Thread({ loop(record, w) }, "rekorder-capture").also { it.start() }
    }

    private fun loop(record: AudioRecord, w: WavWriter) {
        val buf = ShortArray(sampleRate / 10) // 100 ms pro Block
        var total = 0L
        try {
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) break
                var peak = 0
                for (i in 0 until n) {
                    val a = abs(buf[i].toInt())
                    if (a > peak) peak = a
                }
                onLevel(peak / 32768f)
                if (!paused) {
                    w.write(buf, 0, n)
                    total += n
                    onElapsed(total * 1000 / sampleRate)
                    // Achtung: buf wird wiederverwendet – wer onPcm nutzt, muss kopieren.
                    onPcm?.invoke(buf, n)
                }
            }
        } catch (e: Throwable) {
            app.rekorder.AppLog.error("AUDIO", "Fehler in der Aufnahmeschleife", e)
            throw e
        } finally {
            runCatching { record.stop() }
            record.release()
            app.rekorder.AppLog.log("AUDIO", "Aufnahmeschleife beendet, $total Samples")
        }
    }

    /** Beendet die Aufnahme und schreibt den WAV-Header mit der echten Länge. */
    fun stop() {
        running = false
        thread?.join(3000)
        thread = null
        writer?.close()
        writer = null
    }
}
