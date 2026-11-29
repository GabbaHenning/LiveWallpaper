package app.rekorder.conference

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
}
