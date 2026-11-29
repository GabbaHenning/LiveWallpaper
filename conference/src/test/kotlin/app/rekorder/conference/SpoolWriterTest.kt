package app.rekorder.conference

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpoolWriterTest {

    private fun tempFile(): File = createTempDirectory("spool").toFile().resolve("track.pcm")

    private fun readSamples(f: File): ShortArray {
        // Rohes PCM (little-endian) direkt lesen
        val bytes = f.readBytes()
        return ShortArray(bytes.size / 2) { i ->
            ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort()
        }
    }

    @Test
    fun singleGapUpToMaxIsFilledWithSilence() {
        val f = tempFile()
        val w = SpoolWriter(f, 16000)
        w.writeFrame(0, ShortArray(1600) { 7 })
        w.writeFrame(10_000, ShortArray(1600) { 9 }) // 10 s Lücke
        w.close()
        val s = readSamples(f)
        assertEquals(160_000 + 1600, s.size)
        assertEquals(7.toShort(), s[0])
        assertEquals(0.toShort(), s[1600])
        assertEquals(9.toShort(), s[160_000])
    }

    @Test
    fun totalSilenceIsBoundedEvenWithRepeatedHugeJumps() {
        val f = tempFile()
        val notified = mutableListOf<Long>()
        val w = SpoolWriter(f, 16000) { notified += it }
        w.writeFrame(0, ShortArray(1600) { 1 })
        // 200 Frames, jeder mit 2 min Zeitsprung – ohne Begrenzung wären das 200 × 2 min Stille
        for (i in 1..200) w.writeFrame(i * 120_000, ShortArray(1600) { 1 })
        w.close()
        val maxSamples = 1600L + SpoolWriter.MAX_TOTAL_FILL_MS * 16000 / 1000 + 200L * 1600
        assertTrue(f.length() / 2 <= maxSamples, "Datei zu groß: ${f.length() / 2} > $maxSamples Samples")
        assertEquals(1, notified.size, "Kürzung soll nur einmal gemeldet werden")
    }

    @Test
    fun lateAndDuplicateFramesAreCutNotDuplicated() {
        val f = tempFile()
        val w = SpoolWriter(f, 16000)
        w.writeFrame(0, ShortArray(1600) { 1 })
        w.writeFrame(0, ShortArray(1600) { 2 }) // Duplikat
        w.close()
        assertEquals(1600, f.length().toInt() / 2)
    }

    @Test
    fun spoolDoesNotKeepOldContentFromExistingFile() {
        val f = tempFile()
        f.writeBytes(ByteArray(10_000) { 5 }) // Restbestand
        val w = SpoolWriter(f, 16000)
        w.writeFrame(0, ShortArray(10) { 3 })
        w.close()
        assertEquals(10, f.length().toInt() / 2)
    }
}
