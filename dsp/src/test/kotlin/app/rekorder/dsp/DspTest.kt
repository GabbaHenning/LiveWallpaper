package app.rekorder.dsp

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WavTest {
    @Test
    fun roundTripKeepsSamplesAndDuration() {
        val f = File.createTempFile("roundtrip", ".wav").apply { deleteOnExit() }
        val src = ShortArray(1000) { (it * 37 % 65536 - 32768).toShort() }
        Wav.write(f, 16000, src)

        val d = Wav.read(f)
        assertEquals(16000, d.sampleRate)
        assertContentEquals(src, d.samples)
        assertEquals(1000L * 1000 / 16000, Wav.info(f).durationMs)
    }

    @Test
    fun writerPatchesHeaderLengthOnClose() {
        val f = File.createTempFile("writer", ".wav").apply { deleteOnExit() }
        WavWriter(f, 44100).use { w ->
            w.write(ShortArray(4410) { 100 })
            w.write(ShortArray(4410) { -100 })
        }
        assertEquals(Wav.HEADER_SIZE + 8820 * 2, f.length().toInt())
        assertEquals(8820, Wav.read(f).samples.size)
    }
}

class FftTest {
    @Test
    fun sinePeaksAtItsBin() {
        val n = 64
        val re = DoubleArray(n) { cos(2 * PI * 8 * it / n) }
        val im = DoubleArray(n)
        Fft(n).forward(re, im)
        val mag8 = sqrt(re[8] * re[8] + im[8] * im[8])
        val mag3 = sqrt(re[3] * re[3] + im[3] * im[3])
        assertEquals(n / 2.0, mag8, 1e-9)
        assertTrue(mag3 < 1e-9)
    }

    @Test
    fun inverseRestoresInput() {
        val n = 256
        val rnd = Random(1)
        val re0 = DoubleArray(n) { rnd.nextDouble() }
        val im0 = DoubleArray(n) { rnd.nextDouble() }
        val re = re0.copyOf()
        val im = im0.copyOf()
        val fft = Fft(n)
        fft.forward(re, im)
        fft.inverse(re, im)
        for (i in 0 until n) {
            assertEquals(re0[i], re[i], 1e-9)
            assertEquals(im0[i], im[i], 1e-9)
        }
    }
}

class AudioEditTest {
    @Test
    fun removeRangeCutsOut() {
        val s = ShortArray(10) { it.toShort() }
        val out = AudioEdit.removeRange(s, 3, 6)
        assertContentEquals(shortArrayOf(0, 1, 2, 6, 7, 8, 9), out)
    }

    @Test
    fun keepRangeKeepsOnlySelection() {
        val s = ShortArray(10) { it.toShort() }
        assertContentEquals(shortArrayOf(2, 3, 4), AudioEdit.keepRange(s, 2, 5))
    }

    @Test
    fun minusSixDbHalvesAmplitude() {
        val s = ShortArray(100) { 10000 }
        val out = AudioEdit.gain(s, 0, 50, -6.0)
        assertEquals(5012.0, out[0].toDouble(), 3.0)
        assertEquals(10000, out[60].toInt())
    }

    @Test
    fun gainClipsInsteadOfWrapping() {
        val s = ShortArray(4) { 30000 }
        val out = AudioEdit.gain(s, 0, 4, 6.0)
        assertTrue(out.all { it == Short.MAX_VALUE })
    }

    @Test
    fun fadeInStartsSilentAndFadeOutEndsSilent() {
        val s = ShortArray(1000) { 10000 }
        val fi = AudioEdit.fade(s, 0, 1000, fadeIn = true)
        val fo = AudioEdit.fade(s, 0, 1000, fadeIn = false)
        assertEquals(0, fi[0].toInt())
        assertEquals(10000, fi[999].toInt())
        assertEquals(10000, fo[0].toInt())
        assertEquals(0, fo[999].toInt())
    }

    @Test
    fun normalizeSetsPeak() {
        val s = ShortArray(100) { if (it == 50) 1000 else 0 }
        val out = AudioEdit.normalize(s, 0.89)
        assertEquals(0.89 * 32767, AudioEdit.peak(out).toDouble(), 2.0)
    }

    @Test
    fun highPassRemovesDcOffset() {
        val s = ShortArray(44100) { 10000 }
        val out = AudioEdit.highPass(s, 100.0, 44100)
        for (i in 40000 until 44100) assertTrue(kotlin.math.abs(out[i].toInt()) < 50, "Sample $i: ${out[i]}")
    }

    @Test
    fun waveformHasRequestedBucketsAndFindsPeak() {
        val s = ShortArray(1000) { if (it == 999) 16384 else 0 }
        val w = AudioEdit.waveform(s, 10)
        assertEquals(10, w.size)
        assertEquals(0.5f, w[9], 1e-6f)
        assertEquals(0f, w[0])
    }

    @Test
    fun rmsOfSineIsAmplitudeOverSqrtTwo() {
        val sr = 8000
        val s = ShortArray(sr) { (10000 * sin(2 * PI * 100 * it / sr)).roundToInt().toShort() }
        assertEquals(10000 / sqrt(2.0), AudioEdit.rms(s, 0, sr), 30.0)
    }
}

class DenoiserTest {
    private fun rms(s: ShortArray, from: Int, to: Int) = AudioEdit.rms(s, from, to)

    @Test
    fun reducesNoiseWithoutDestroyingTone() {
        val sr = 16000
        val total = sr * 2
        val rnd = Random(42)
        val src = ShortArray(total) { i ->
            val noise = (rnd.nextDouble() * 2 - 1) * 1500
            val tone = if (i >= sr) 8000 * sin(2 * PI * 440 * i / sr) else 0.0
            (noise + tone).roundToInt().toShort()
        }

        // Rauschprofil aus der ersten Sekunde (nur Rauschen)
        val out = Denoiser.reduce(src, 0, sr, strength = 0.8)

        val noiseIn = rms(src, 0, sr)
        val noiseOut = rms(out, 0, sr)
        assertTrue(noiseOut < noiseIn * 0.4, "Rauschen nur auf $noiseOut von $noiseIn gesunken")

        val toneIn = rms(src, sr + sr / 4, total - sr / 4)
        val toneOut = rms(out, sr + sr / 4, total - sr / 4)
        assertTrue(toneOut > toneIn * 0.8, "Ton zu stark gedämpft: $toneOut von $toneIn")
    }

    @Test
    fun outputLengthMatchesInput() {
        val s = ShortArray(5000) { (it % 200 - 100).toShort() }
        assertEquals(s.size, Denoiser.reduce(s, 0, 1000, 0.5).size)
    }
}
