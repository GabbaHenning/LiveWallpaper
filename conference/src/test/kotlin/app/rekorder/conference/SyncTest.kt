package app.rekorder.conference

import app.rekorder.dsp.ClockSync
import kotlin.test.Test
import kotlin.test.assertEquals

class SyncTest {

    @Test
    fun offsetSamplesConvertsMilliseconds() {
        assertEquals(160, Sync.offsetSamples(10.0, 16000))
        assertEquals(441, Sync.offsetSamples(10.0, 44100))
        assertEquals(-160, Sync.offsetSamples(-10.0, 16000))
        assertEquals(0, Sync.offsetSamples(0.0, 16000))
    }

    @Test
    fun clockSyncSampleMath() {
        val s = Sync.sample(t0 = 0, t1 = 10, t2 = 12, t3 = 20)
        assertEquals(1.0, s.offsetMs)
        assertEquals(18.0, s.delayMs)
    }

    @Test
    fun trackCarriesSamplesAndOffset() {
        val t = Sync.track(ShortArray(100) { 1 }, 10.0, 16000)
        assertEquals(160, t.offsetSamples)
        assertEquals(100, t.samples.size)
    }

    /** Regression: Der Uhrenversatz (hier 500 ms) darf NICHT in die Startverzögerung eingehen. */
    @Test
    fun startLatencyIsHalfRttNotClockOffset() {
        val samples = listOf(
            ClockSync.Sample(offsetMs = 500.0, delayMs = 40.0),
            ClockSync.Sample(offsetMs = 510.0, delayMs = 22.0),
            ClockSync.Sample(offsetMs = 495.0, delayMs = 30.0),
        )
        assertEquals(11.0, Sync.startLatencyMs(samples))
    }

    @Test
    fun startLatencyIsNeverNegative() {
        assertEquals(0.0, Sync.startLatencyMs(listOf(ClockSync.Sample(0.0, -4.0))))
        assertEquals(0.0, Sync.startLatencyMs(emptyList()))
    }
}
