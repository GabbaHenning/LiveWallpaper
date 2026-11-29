package app.rekorder.dsp

import kotlin.math.sqrt

/**
 * Führt die Spuren mehrerer Geräte zu einer Aufnahme zusammen ("mehrspurig wird einspurig").
 *
 * Jede Spur bekommt einen Startversatz in Samples relativ zum Start des Masters.
 * Überlappende Stellen werden addiert. Damit die Summe nicht übersteuert, wird jede
 * Stelle durch die Wurzel der Anzahl gleichzeitig sprechender Spuren geteilt.
 */
object ConferenceMix {

    class Track(val samples: ShortArray, val offsetSamples: Int)

    fun mix(tracks: List<Track>): ShortArray {
        if (tracks.isEmpty()) return ShortArray(0)
        // Negative Versätze verschieben die ganze Aufnahme nach hinten, damit der früheste Start bei 0 liegt.
        val shift = -tracks.minOf { it.offsetSamples }.coerceAtMost(0)
        val length = tracks.maxOf { it.offsetSamples + shift + it.samples.size }
        val sum = DoubleArray(length)
        val count = IntArray(length)

        for (t in tracks) {
            val start = t.offsetSamples + shift
            for (i in t.samples.indices) {
                sum[start + i] += t.samples[i].toDouble()
                count[start + i]++
            }
        }

        return ShortArray(length) { i ->
            if (count[i] == 0) 0
            else {
                val v = sum[i] / sqrt(count[i].toDouble())
                v.coerceIn(-32768.0, 32767.0).toInt().toShort()
            }
        }
    }
}

/**
 * Zeitabgleich nach dem NTP-Prinzip. Ein Client sendet zum Zeitpunkt t0, der Master
 * empfängt bei t1 und antwortet bei t2, der Client empfängt bei t3 (alle in Millisekunden).
 */
object ClockSync {

    class Sample(val offsetMs: Double, val delayMs: Double)

    fun sample(t0: Long, t1: Long, t2: Long, t3: Long): Sample {
        val offset = ((t1 - t0) + (t2 - t3)) / 2.0
        val delay = (t3 - t0) - (t2 - t1)
        return Sample(offset, delay.toDouble())
    }

    /**
     * Bester Schätzwert: die Messung mit der kleinsten Laufzeit ist am genauesten,
     * weil Verzögerungen im Netz die Messung verfälschen.
     */
    fun best(samples: List<Sample>): Sample? = samples.minByOrNull { it.delayMs }
}
