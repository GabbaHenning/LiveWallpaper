package app.rekorder.conference

import app.rekorder.dsp.ConferenceMix
import app.rekorder.dsp.Wav
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BlockMixerTest {

    @Test
    fun fileBasedMixMatchesConferenceMixExactly() {
        val sr = 16000
        val a = ShortArray(1000) { (it * 13 % 30000 - 15000).toShort() }
        val b = ShortArray(800) { (it * 7 % 20000 - 10000).toShort() }
        val dir = createTempDirectory("conf").toFile()
        val fa = File(dir, "a.pcm").apply { writeShorts(a) }
        val fb = File(dir, "b.pcm").apply { writeShorts(b) }

        val expected = ConferenceMix.mix(listOf(ConferenceMix.Track(a, 100), ConferenceMix.Track(b, 300)))

        val out = File(dir, "mix.wav")
        BlockMixer.mixToWav(
            listOf(BlockMixer.TrackFile(fa, 100), BlockMixer.TrackFile(fb, 300)),
            sr,
            out,
        )
        val got = Wav.read(out)
        assertEquals(sr, got.sampleRate)
        assertEquals(expected.size, got.samples.size)
        assertContentEquals(expected, got.samples)
        dir.deleteRecursively()
    }

    @Test
    fun gapBeforeOffsetStaysSilent() {
        val sr = 16000
        val dir = createTempDirectory("conf").toFile()
        val fa = File(dir, "a.pcm").apply { writeShorts(shortArrayOf(1000, 1000, 1000)) }
        val out = File(dir, "mix.wav")
        BlockMixer.mixToWav(listOf(BlockMixer.TrackFile(fa, 10)), sr, out)
        val got = Wav.read(out).samples
        assertEquals(13, got.size)
        assertContentEquals(shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1000, 1000, 1000), got)
        dir.deleteRecursively()
    }

    private fun File.writeShorts(s: ShortArray) {
        val bb = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (x in s) bb.putShort(x)
        writeBytes(bb.array())
    }
}
