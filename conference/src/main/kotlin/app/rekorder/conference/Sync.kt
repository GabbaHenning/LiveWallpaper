package app.rekorder.conference

import app.rekorder.dsp.ClockSync
import app.rekorder.dsp.ConferenceMix
import kotlin.math.roundToInt

/** Hilfsfunktionen für den Uhr-Abgleich zwischen Master und Teilnehmern. */
object Sync {

    /** Rechnet einen ClockSync-Versatz in Millisekunden in Samples um. */
    fun offsetSamples(offsetMs: Double, sampleRate: Int): Int =
        (offsetMs * sampleRate / 1000.0).roundToInt()

    /** Baut eine [ConferenceMix.Track] aus Rohsamples und einem ClockSync-Versatz. */
    fun track(samples: ShortArray, offsetMs: Double, sampleRate: Int): ConferenceMix.Track =
        ConferenceMix.Track(samples, offsetSamples(offsetMs, sampleRate))

    /**
     * Startverzögerung des Clients gegenüber dem Master in ms: RTT/2 der besten Messung.
     * Bewusst NICHT der Uhrenversatz: Client-Zeitstempel zählen ab dem eigenen Aufnahmestart,
     * der Uhrenversatz fällt dabei heraus (sonst entstünde genau dieser Versatz als Fehler).
     */
    fun startLatencyMs(samples: List<ClockSync.Sample>): Double =
        ((ClockSync.best(samples)?.delayMs ?: 0.0) / 2.0).coerceAtLeast(0.0)

    /** NTP-artige Messung aus vier Zeitstempeln (ms) des Clients. */
    fun sample(t0: Long, t1: Long, t2: Long, t3: Long): ClockSync.Sample =
        ClockSync.sample(t0, t1, t2, t3)
}
