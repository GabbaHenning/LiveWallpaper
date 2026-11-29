package app.rekorder.conference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RoomInfoTest {

    @Test
    fun uriRoundTrip() {
        val info = RoomInfo("192.168.1.10", 51234, "Raum 1", "code mit leer", "ab".repeat(32))
        assertEquals(info, RoomInfo.fromUri(info.toUri()))
    }

    @Test
    fun rejectsForeignUri() {
        assertFailsWith<IllegalArgumentException> { RoomInfo.fromUri("https://example.com") }
    }

    @Test
    fun rejectsIncompleteUri() {
        assertFailsWith<ProtocolException> { RoomInfo.fromUri("rekorder-conf://join?host=1.2.3.4&port=1") }
    }
}
