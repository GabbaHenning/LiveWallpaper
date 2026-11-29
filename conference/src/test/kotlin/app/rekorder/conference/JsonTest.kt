package app.rekorder.conference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonTest {

    @Test
    fun flatObjectRoundTrip() {
        val m = linkedMapOf<String, Any?>(
            "s" to "x\"y\\z\n",
            "l" to 42L,
            "d" to 2.5,
            "b" to true,
            "n" to null,
        )
        assertEquals(m, Json.parseObject(Json.encode(m)))
    }

    @Test
    fun parsesWhitespaceAndEscapes() {
        val o = Json.parseObject("""{ "a" : "x\u0041\n", "b" : -7 }""")
        assertEquals("xA\n", o["a"])
        assertEquals(-7L, o["b"])
    }

    @Test
    fun invalidJsonThrows() {
        assertFailsWith<Exception> { Json.parseObject("{ \"a\": }") }
        assertFailsWith<Exception> { Json.parseObject("[1,2]") }
    }
}
