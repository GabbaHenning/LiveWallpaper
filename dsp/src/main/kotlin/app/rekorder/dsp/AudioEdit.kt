package app.rekorder.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Einfache, verlustarme Bearbeitung auf PCM-Samples. Alle Funktionen liefern neue Arrays,
 * die Eingabe bleibt unverändert. Bereiche [from, to) werden auf die Länge begrenzt.
 */
object AudioEdit {

    fun dbToGain(db: Double): Double = 10.0.pow(db / 20.0)

    private fun clip(v: Double): Short = v.roundToInt().coerceIn(-32768, 32767).toShort()

    private fun clamp(size: Int, from: Int, to: Int): Pair<Int, Int> {
        val a = from.coerceIn(0, size)
        val b = to.coerceIn(a, size)
        return Pair(a, b)
    }

    /** Entfernt den Bereich [from, to) und behält den Rest. */
    fun removeRange(s: ShortArray, from: Int, to: Int): ShortArray {
        val (a, b) = clamp(s.size, from, to)
        val out = ShortArray(s.size - (b - a))
        s.copyInto(out, 0, 0, a)
        s.copyInto(out, a, b, s.size)
        return out
    }

    /** Behält nur den Bereich [from, to). */
    fun keepRange(s: ShortArray, from: Int, to: Int): ShortArray {
        val (a, b) = clamp(s.size, from, to)
        return s.copyOfRange(a, b)
    }

    /** Lautstärke des Bereichs um [db] ändern. Übersteuerung wird hart begrenzt. */
    fun gain(s: ShortArray, from: Int, to: Int, db: Double): ShortArray {
        val out = s.copyOf()
        val (a, b) = clamp(s.size, from, to)
        val g = dbToGain(db)
        for (i in a until b) out[i] = clip(out[i] * g)
        return out
    }

    /** Linear ein- oder ausblenden über den Bereich [from, to). */
    fun fade(s: ShortArray, from: Int, to: Int, fadeIn: Boolean): ShortArray {
        val out = s.copyOf()
        val (a, b) = clamp(s.size, from, to)
        val len = b - a
        if (len < 2) return out
        for (i in a until b) {
            val t = (i - a).toDouble() / (len - 1)
            val f = if (fadeIn) t else 1.0 - t
            out[i] = clip(out[i] * f)
        }
        return out
    }

    /** Spitzenpegel auf [targetPeak] (0..1, Standard ca. -1 dBFS) anheben oder absenken. */
    fun normalize(s: ShortArray, targetPeak: Double = 0.89): ShortArray {
        val max = peak(s)
        if (max == 0) return s.copyOf()
        val g = targetPeak * 32767.0 / max
        return ShortArray(s.size) { clip(s[it] * g) }
    }

    /** Hochpass (2. Ordnung, RBJ-Biquad): entfernt Rumpeln und Gleichanteil unterhalb [cutoffHz]. */
    fun highPass(s: ShortArray, cutoffHz: Double, sampleRate: Int): ShortArray {
        require(cutoffHz > 0 && cutoffHz < sampleRate / 2.0) { "Grenzfrequenz außerhalb des Bereichs" }
        val w0 = 2 * PI * cutoffHz / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2 * 0.7071)
        val a0 = 1 + alpha
        val b0 = (1 + cosW) / 2 / a0
        val b1 = -(1 + cosW) / a0
        val b2 = b0
        val a1 = -2 * cosW / a0
        val a2 = (1 - alpha) / a0
        val out = ShortArray(s.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in s.indices) {
            val x = s[i].toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            out[i] = clip(y)
        }
        return out
    }

    /** Spitzenwerte je Abschnitt (0..1) für die Wellenform-Anzeige. */
    fun waveform(s: ShortArray, buckets: Int): FloatArray {
        val out = FloatArray(buckets)
        if (s.isEmpty() || buckets <= 0) return out
        for (i in 0 until buckets) {
            val start = (i.toLong() * s.size / buckets).toInt()
            val end = maxOf(start + 1, ((i + 1).toLong() * s.size / buckets).toInt()).coerceAtMost(s.size)
            var m = 0
            for (j in start until end) {
                val a = abs(s[j].toInt())
                if (a > m) m = a
            }
            out[i] = m / 32768f
        }
        return out
    }

    /** Effektivwert (RMS) von [from, to) in PCM-Einheiten. */
    fun rms(s: ShortArray, from: Int, to: Int): Double {
        val (a, b) = clamp(s.size, from, to)
        if (b <= a) return 0.0
        var acc = 0.0
        for (i in a until b) acc += s[i].toDouble() * s[i]
        return kotlin.math.sqrt(acc / (b - a))
    }

    fun peak(s: ShortArray): Int {
        var m = 0
        for (v in s) {
            val a = abs(v.toInt())
            if (a > m) m = a
        }
        return m
    }
}
