package app.rekorder.dsp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConferenceMixTest {

    @Test
    fun singleTrackIsUnchanged() {
        val s = shortArrayOf(1, 2, 3, 4)
        val out = ConferenceMix.mix(listOf(ConferenceMix.Track(s, 0)))
        assertEquals(s.toList(), out.toList())
    }

    @Test
    fun trackOffsetShiftsStartAndExtendsLength() {
        val a = ShortArray(10) { 1000 }
        val b = ShortArray(5) { 2000 }
        val out = ConferenceMix.mix(
            listOf(ConferenceMix.Track(a, 0), ConferenceMix.Track(b, 8)),
        )
        assertEquals(13, out.size)
        assertEquals(1000, out[0].toInt())
        // Überlappung bei 8 und 9: beide Spuren, geteilt durch Wurzel aus 2
        assertEquals((3000 / Math.sqrt(2.0)).toInt(), out[8].toInt())
        assertEquals(2000, out[12].toInt())
    }

    @Test
    fun negativeOffsetIsShiftedToStartAtZero() {
        val a = ShortArray(4) { 500 }
        val out = ConferenceMix.mix(
            listOf(ConferenceMix.Track(a, 0), ConferenceMix.Track(a, -3)),
        )
        assertEquals(7, out.size)
        // Index 0: nur die um -3 versetzte Spur liegt hier
        assertEquals(500, out[0].toInt())
        // Index 3: beide Spuren überlappen
        assertEquals((1000 / Math.sqrt(2.0)).toInt(), out[3].toInt())
    }

    @Test
    fun overlappingLoudTracksDoNotWrap() {
        val loud = ShortArray(100) { 30000 }
        val out = ConferenceMix.mix(
            listOf(ConferenceMix.Track(loud, 0), ConferenceMix.Track(loud, 0), ConferenceMix.Track(loud, 0)),
        )
        assertTrue(out.all { it > 0 }, "Übersteuerung ließ das Signal kippen")
    }

    @Test
    fun emptyListGivesEmptyResult() {
        assertEquals(0, ConferenceMix.mix(emptyList()).size)
    }
}

class ClockSyncTest {

    @Test
    fun symmetricDelayGivesExactOffset() {
        // Uhr des Clients läuft 100 ms hinter dem Master, Netzlaufzeit je 10 ms
        val s = ClockSync.sample(t0 = 0, t1 = 110, t2 = 111, t3 = 21)
        assertEquals(100.0, s.offsetMs, 1e-9)
        assertEquals(20.0, s.delayMs, 1e-9)
    }

    @Test
    fun bestSampleHasSmallestDelay() {
        val samples = listOf(
            ClockSync.Sample(offsetMs = 5.0, delayMs = 40.0),
            ClockSync.Sample(offsetMs = 3.0, delayMs = 4.0),
            ClockSync.Sample(offsetMs = 9.0, delayMs = 12.0),
        )
        assertEquals(3.0, ClockSync.best(samples)!!.offsetMs, 1e-9)
    }
}
