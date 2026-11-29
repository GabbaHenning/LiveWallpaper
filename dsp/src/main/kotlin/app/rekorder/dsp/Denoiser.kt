package app.rekorder.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Rauschunterdrückung per spektraler Subtraktion mit Hann-Fenstern und Overlap-Add.
 *
 * Das Rauschprofil wird aus dem Abschnitt [noiseFrom, noiseTo) gemittelt, idealerweise
 * eine stille Passage. Danach wird die ganze Spur bearbeitet.
 */
object Denoiser {
    private const val N = 1024
    private const val HOP = N / 4
    private const val MAX_PROFILE_SAMPLES = 8192

    /**
     * @param strength 0 = sanft, 1 = kräftig (stärkere Übersubtraktion, tieferer Restpegel).
     */
    fun reduce(s: ShortArray, noiseFrom: Int, noiseTo: Int, strength: Double): ShortArray {
        if (s.size < N) return s.copyOf()
        val st = strength.coerceIn(0.0, 1.0)
        val alpha = 1.0 + 2.0 * st          // Übersubtraktionsfaktor 1..3
        val floorGain = 0.1 - 0.08 * st     // Restdämpfung -20 dB .. -34 dB
        val floorPow = floorGain * floorGain

        val window = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / N) }
        val fft = Fft(N)
        val re = DoubleArray(N)
        val im = DoubleArray(N)

        // 1) Mittleres Rauschspektrum bestimmen
        var nFrom = noiseFrom.coerceIn(0, s.size)
        var nTo = noiseTo.coerceIn(nFrom, s.size)
        if (nTo - nFrom < N) {
            nFrom = 0
            nTo = min(s.size, MAX_PROFILE_SAMPLES)
        }
        val noise = DoubleArray(N)
        var frames = 0
        var p = nFrom
        while (p + N <= nTo) {
            for (n in 0 until N) {
                re[n] = s[p + n] * window[n]
                im[n] = 0.0
            }
            fft.forward(re, im)
            for (k in 0 until N) noise[k] += re[k] * re[k] + im[k] * im[k]
            frames++
            p += HOP
        }
        if (frames == 0) return s.copyOf()
        for (k in 0 until N) noise[k] /= frames

        // 2) Spur frame für Frame bearbeiten. Start bei -(N-HOP), damit jeder Sample voll überlappt ist.
        val acc = DoubleArray(s.size)
        val wsum = DoubleArray(s.size)
        p = -(N - HOP)
        while (p < s.size) {
            for (n in 0 until N) {
                val idx = p + n
                re[n] = (if (idx in s.indices) s[idx].toDouble() else 0.0) * window[n]
                im[n] = 0.0
            }
            fft.forward(re, im)
            for (k in 0..N / 2) {
                val power = re[k] * re[k] + im[k] * im[k]
                val sub = power - alpha * noise[k]
                val gainPow = max(sub, floorPow * power)
                val g = if (power > 1e-12) sqrt(gainPow / power) else floorGain
                re[k] *= g
                im[k] *= g
                if (k in 1 until N / 2) {
                    re[N - k] *= g
                    im[N - k] *= g
                }
            }
            fft.inverse(re, im)
            for (n in 0 until N) {
                val idx = p + n
                if (idx in s.indices) {
                    acc[idx] += re[n] * window[n]
                    wsum[idx] += window[n] * window[n]
                }
            }
            p += HOP
        }

        val out = ShortArray(s.size)
        for (i in s.indices) {
            val v = if (wsum[i] > 1e-9) acc[i] / wsum[i] else s[i].toDouble()
            out[i] = v.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
