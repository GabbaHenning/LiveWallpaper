package app.rekorder.conference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProtocolTest {

    @Test
    fun allMessageTypesRoundTrip() {
        val msgs = listOf(
            Msg.Hello("raum", "code", "fp", "name"),
            Msg.Welcome(16000, 3),
            Msg.Reject("falscher code"),
            Msg.Ping(123456789L),
            Msg.Pong(1L, 2L),
            Msg.Sync(1.5),
            Msg.Start(99L),
            Msg.Stop(100L),
            Msg.Bye,
        )
        for (m in msgs) {
            assertEquals(m, Protocol.decode(Protocol.encode(m)), "Roundtrip für $m")
        }
    }

    @Test
    fun unknownTypeThrows() {
        assertFailsWith<ProtocolException> { Protocol.decode("""{"type":"wat"}""") }
    }

    @Test
    fun missingFieldThrows() {
        assertFailsWith<ProtocolException> { Protocol.decode("""{"type":"hello","room":"r"}""") }
    }
}
